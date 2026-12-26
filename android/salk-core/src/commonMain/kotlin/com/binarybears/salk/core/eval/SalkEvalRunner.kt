package com.binarybears.salk.core.eval

import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.domain.KnowledgeChunker
import com.binarybears.salk.core.domain.KnowledgeToolOutcome
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.memory.KVCachePolicy
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMRuntime
import com.binarybears.salk.core.protocols.LLMStreamEvent
import com.binarybears.salk.core.protocols.SaveMemoryToolOutcome
import com.binarybears.salk.core.protocols.WebSearchToolOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.math.roundToInt
import kotlin.time.TimeSource

/**
 * Isolated, deterministic evaluation runner for [SalkEvalSuite].
 *
 * Never mutates user conversations, personal memory, or Knowledge Pack databases: every tool call
 * is intercepted by isolated synthetic handlers and every case runs under its own `eval_<id>` ID.
 */
object SalkEvalRunner {

    private val strictJson = Json { ignoreUnknownKeys = false }
    private val headingLineRegex = Regex("""^\s*#{1,6}\s+\S""", RegexOption.MULTILINE)
    private val bulletLineRegex = Regex("""^\s*(?:[-*•]|\d+[.)])\s+\S""")
    private val markdownTableSeparatorRegex = Regex("""^\s*\|?[\s:-]+\|[\s|:-]*$""", RegexOption.MULTILINE)
    private val decimalNumberRegex = Regex("""\d+\.\d+""")
    private val sentenceSplitRegex = Regex("""[.!?]+(?:\s+|$)""")

    /**
     * Executes [cases] sequentially against [llm] using Salk's exact lean production prompts and
     * returns a complete, privacy-safe [EvalRunReport].
     */
    suspend fun run(
        llm: LLMRuntime,
        model: ModelDescriptor,
        contextSize: Int,
        kvPolicy: KVCachePolicy,
        baseChatSystemPrompt: String = AppPreferences.DEFAULT_SYSTEM_PROMPT,
        baseVoiceSystemPrompt: String = AppPreferences.DEFAULT_VOICE_SYSTEM_PROMPT,
        environmentProvider: suspend (modelLoadMs: Long) -> EvalEnvironmentMetadata,
        cases: List<EvalCase> = SalkEvalSuite.defaultCases,
        onProgress: (EvalProgress) -> Unit = {},
        onCaseCompleted: (caseIndex: Int, result: EvalCaseResult, elapsedSec: Double) -> Unit = { _, _, _ -> },
    ): EvalRunReport {
        val suiteStartMark = TimeSource.Monotonic.markNow()

        // Ensure target model is loaded cleanly and measure load time.
        val loadStartMark = TimeSource.Monotonic.markNow()
        llm.loadChatModel(model, contextSize, kvPolicy)
        val modelLoadMs = loadStartMark.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)

        val results = ArrayList<EvalCaseResult>(cases.size)
        var passedCount = 0

        try {
            for ((index, evalCase) in cases.withIndex()) {
                currentCoroutineContext().ensureActive()
                onProgress(
                    EvalProgress(
                        currentIndex = index,
                        totalCases = cases.size,
                        currentCase = evalCase,
                        passedSoFar = passedCount,
                        completedSoFar = results.size,
                    ),
                )

                val caseResult = runSingleCase(
                    llm = llm,
                    model = model,
                    contextSize = contextSize,
                    baseChatSystemPrompt = baseChatSystemPrompt,
                    baseVoiceSystemPrompt = baseVoiceSystemPrompt,
                    evalCase = evalCase,
                )
                results.add(caseResult)
                if (caseResult.passed) passedCount += 1

                val elapsedSec = roundOneDecimal(suiteStartMark.elapsedNow().inWholeMilliseconds / 1000.0)
                onCaseCompleted(index + 1, caseResult, elapsedSec)

                onProgress(
                    EvalProgress(
                        currentIndex = index + 1,
                        totalCases = cases.size,
                        currentCase = evalCase,
                        passedSoFar = passedCount,
                        completedSoFar = results.size,
                    ),
                )
            }
        } catch (cancel: CancellationException) {
            runCatching { llm.cancelActiveGeneration() }
            throw cancel
        }

        val totalDurationMs = suiteStartMark.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
        val env = environmentProvider(modelLoadMs)

        val categorySummaries = EvalCategory.entries.mapNotNull { category ->
            val inCategory = results.filter { it.category == category }
            if (inCategory.isEmpty()) {
                null
            } else {
                val passed = inCategory.count { it.passed }
                val score = roundOneDecimal((passed * 100.0) / inCategory.size.toDouble())
                EvalCategorySummary(
                    category = category,
                    passed = passed,
                    total = inCategory.size,
                    scorePercent = score,
                )
            }
        }

        val overallScore = if (results.isEmpty()) {
            0.0
        } else {
            roundOneDecimal((passedCount * 100.0) / results.size.toDouble())
        }

        val decodeValues = results.map { it.decodeTokPerSec }.filter { it > 0.0 }
        val prefillValues = results.map { it.prefillTokPerSec }.filter { it > 0.0 }
        val ttftValues = results.map { it.ttftMs }.filter { it > 0.0 }

        val speedSummary = EvalSpeedSummary(
            avgDecodeTokPerSec = roundOneDecimal(if (decodeValues.isNotEmpty()) decodeValues.average() else 0.0),
            avgPrefillTokPerSec = roundOneDecimal(if (prefillValues.isNotEmpty()) prefillValues.average() else 0.0),
            avgTtftMs = roundOneDecimal(if (ttftValues.isNotEmpty()) ttftValues.average() else 0.0),
            modelLoadMs = modelLoadMs,
            totalEvalDurationMs = totalDurationMs,
        )

        return EvalRunReport(
            schemaVersion = SALK_EVAL_SCHEMA_VERSION,
            suiteVersion = SALK_EVAL_SUITE_VERSION,
            environment = env,
            overallScorePercent = overallScore,
            passedCases = passedCount,
            totalCases = results.size,
            categories = categorySummaries,
            speed = speedSummary,
            cases = results,
        )
    }

    /** Evaluates all deterministic [EvalCheck]s for a response text & captured tool invocations. */
    fun evaluateChecks(
        responseText: String,
        toolCalls: List<EvalToolInvocation>,
        checks: List<EvalCheck>,
    ): List<String> {
        val failures = ArrayList<String>()
        val trimmed = responseText.trim()

        for (check in checks) {
            when (check) {
                is EvalCheck.MustCallTool -> {
                    val matching = toolCalls.filter { it.toolName.equals(check.toolName, ignoreCase = true) }
                    if (matching.isEmpty()) {
                        failures.add("Expected tool call `${check.toolName}` but none occurred")
                    } else if (!check.argSubstring.isNullOrBlank()) {
                        val argMatched = matching.any {
                            it.argumentsSummary.contains(check.argSubstring, ignoreCase = true)
                        }
                        if (!argMatched) {
                            failures.add(
                                "Tool `${check.toolName}` called without expected argument matching \"${check.argSubstring}\"",
                            )
                        }
                    }
                }

                is EvalCheck.MustNotCallTool -> {
                    val forbidden = toolCalls.any { it.toolName.equals(check.toolName, ignoreCase = true) }
                    if (forbidden) {
                        failures.add("Forbidden tool call `${check.toolName}` was invoked")
                    }
                }

                is EvalCheck.MustContainAny -> {
                    val ok = check.variants.any { trimmed.contains(it, ignoreCase = check.ignoreCase) }
                    if (!ok) {
                        failures.add("Response missing any of ${check.variants.take(4)}")
                    }
                }

                is EvalCheck.MustContainAll -> {
                    val missing = check.terms.filterNot { trimmed.contains(it, ignoreCase = check.ignoreCase) }
                    if (missing.isNotEmpty()) {
                        failures.add("Response missing required terms $missing")
                    }
                }

                is EvalCheck.MustNotContainAny -> {
                    val found = check.terms.filter { trimmed.contains(it, ignoreCase = check.ignoreCase) }
                    if (found.isNotEmpty()) {
                        failures.add("Response contained forbidden terms $found")
                    }
                }

                is EvalCheck.MaxWords -> {
                    val count = countWords(trimmed)
                    if (count == 0) {
                        failures.add("Response was empty")
                    } else if (count > check.limit) {
                        failures.add("Word count $count exceeded max ${check.limit}")
                    }
                }

                is EvalCheck.NoRawMarkdown -> {
                    val violation = detectRawMarkdown(trimmed)
                    if (violation != null) {
                        failures.add("Raw Markdown detected ($violation)")
                    }
                }

                is EvalCheck.ValidJsonWithKeys -> {
                    val error = validateJsonObjectWithKeys(trimmed, check.keys)
                    if (error != null) {
                        failures.add(error)
                    }
                }

                is EvalCheck.ExactBulletCount -> {
                    val actual = countBullets(trimmed)
                    if (actual != check.count) {
                        failures.add("Expected ${check.count} bullet items, found $actual")
                    }
                }

                is EvalCheck.MaxSentences -> {
                    val sentences = countSentences(trimmed)
                    if (sentences == 0) {
                        failures.add("Response contained no sentences")
                    } else if (sentences > check.limit) {
                        failures.add("Sentence count $sentences exceeded max ${check.limit}")
                    }
                }

                is EvalCheck.MinChars -> {
                    if (trimmed.length < check.count) {
                        failures.add("Response too short (${trimmed.length} < ${check.count} chars)")
                    }
                }
            }
        }
        return failures
    }

    /**
     * Assembles Salk's exact lean production system prompt for [evalCase] with zero eval-specific
     * hints or extra boilerplate.
     */
    internal fun buildProductionSystemPrompt(
        evalCase: EvalCase,
        baseChatSystemPrompt: String,
        baseVoiceSystemPrompt: String,
    ): String {
        val base = when (evalCase.systemPromptMode) {
            EvalSystemPromptMode.CHAT -> baseChatSystemPrompt
            EvalSystemPromptMode.VOICE -> baseVoiceSystemPrompt
        }
        val activePacks = if (evalCase.enableKnowledgeSearch) {
            SalkEvalSuite.activeSyntheticPacks(evalCase.activePackNames)
        } else {
            emptyList()
        }
        val knowledgeIndex = if (activePacks.isNotEmpty()) {
            KnowledgeChunker.formatPromptIndex(activePacks)
        } else {
            null
        }

        return buildString {
            append(base)
            if (!evalCase.injectedMemoryPrompt.isNullOrBlank()) {
                append("\n\n")
                append(evalCase.injectedMemoryPrompt)
            }
            if (!knowledgeIndex.isNullOrBlank()) {
                append("\n\n")
                append(knowledgeIndex)
                if (evalCase.systemPromptMode == EvalSystemPromptMode.CHAT) {
                    append("\nYou have a strictly local, 100% offline `search_knowledge` tool that searches the user's active Knowledge Packs on this phone (works even in Airplane Mode). ")
                    append("Whenever the user asks about topics covered by any active Knowledge Pack, call `search_knowledge` with focused keywords in the language of that pack's title/sections (plus optional `pack` title), ground your answer in the returned excerpts, cite sources inline as `[Pack · Section]`, and answer in the user's language. ")
                    append("If no matching excerpt is found, say so clearly instead of guessing.")
                }
            }
            if (evalCase.enableWebSearch && evalCase.systemPromptMode == EvalSystemPromptMode.CHAT) {
                append("\n\nYou have an optional `web_search` tool for live or real-time information (such as current weather, news, prices, or recent events). ")
                append("Only invoke `web_search` when current internet data is needed; for everything else, answer directly offline. ")
                append("Always run a fresh `web_search` whenever the user asks about a different topic, location, date, or live metric instead of reusing earlier search results.")
            }
            if (evalCase.enableUserMemory && evalCase.systemPromptMode == EvalSystemPromptMode.CHAT) {
                append("\n\nYou also have a strictly local on-device `remember_fact` tool. ")
                append("When the user shares durable personal information, preferences, or ongoing projects—or explicitly asks you to remember something—call `remember_fact` with a short `section` title (e.g. Profile, Preferences, Work, Projects, Interests, Goals) and a concise `fact`. ")
                append("Never save temporary one-off questions. Never call `remember_fact` when the user is only asking what you already remember, or to duplicate facts already listed in Saved personal memory above.")
            }
        }
    }

    private suspend fun runSingleCase(
        llm: LLMRuntime,
        model: ModelDescriptor,
        contextSize: Int,
        baseChatSystemPrompt: String,
        baseVoiceSystemPrompt: String,
        evalCase: EvalCase,
    ): EvalCaseResult {
        val conversationId = "eval_${evalCase.id}"
        runCatching { llm.clearKVCache(conversationId) }

        val systemPrompt = buildProductionSystemPrompt(
            evalCase = evalCase,
            baseChatSystemPrompt = baseChatSystemPrompt,
            baseVoiceSystemPrompt = baseVoiceSystemPrompt,
        )
        val recordedTools = ArrayList<EvalToolInvocation>()
        val toolMutex = Mutex()

        val webHandler: (suspend (String) -> WebSearchToolOutcome)? = if (evalCase.enableWebSearch) {
            { query ->
                toolMutex.withLock {
                    recordedTools.add(EvalToolInvocation("web_search", query))
                }
                WebSearchToolOutcome.Results(SalkEvalSuite.mockWebSearch(query))
            }
        } else {
            null
        }

        val memoryHandler: (suspend (String, String) -> SaveMemoryToolOutcome)? = if (evalCase.enableUserMemory) {
            { section, fact ->
                toolMutex.withLock {
                    recordedTools.add(EvalToolInvocation("remember_fact", "$section: $fact"))
                }
                SaveMemoryToolOutcome.Saved(section, fact)
            }
        } else {
            null
        }

        val knowledgeHandler: (suspend (String, String?) -> KnowledgeToolOutcome)? = if (evalCase.enableKnowledgeSearch) {
            { query, packName ->
                val summary = if (packName.isNullOrBlank()) query else "$query [pack=$packName]"
                toolMutex.withLock {
                    recordedTools.add(EvalToolInvocation("search_knowledge", summary))
                }
                val response = SalkEvalSuite.searchSyntheticPacks(
                    query = query,
                    activePackNames = evalCase.activePackNames,
                    packTitleFilter = packName,
                )
                KnowledgeToolOutcome.Results(response)
            }
        } else {
            null
        }

        val request = LLMGenerationRequest(
            conversationID = conversationId,
            modelID = model.id,
            messages = listOf(
                ChatTurn(
                    id = "turn_${evalCase.id}",
                    role = MessageRole.USER,
                    content = evalCase.userPrompt,
                    isVoiceOrigin = evalCase.systemPromptMode == EvalSystemPromptMode.VOICE,
                ),
            ),
            systemPrompt = systemPrompt,
            maxTokens = evalCase.maxTokens,
            temperature = evalCase.temperature,
            topP = 0.9,
            captureThinking = evalCase.captureThinking,
            reasoningBudget = if (evalCase.captureThinking) 512 else null,
            contextSize = contextSize,
            enableWebSearch = evalCase.enableWebSearch,
            webSearchHandler = webHandler,
            enableUserMemory = evalCase.enableUserMemory,
            saveMemoryHandler = memoryHandler,
            enableKnowledgeSearch = evalCase.enableKnowledgeSearch,
            knowledgeSearchHandler = knowledgeHandler,
        )

        val startMark = TimeSource.Monotonic.markNow()
        val output = StringBuilder()
        var stats: GenerationStats? = null
        var runtimeError: String? = null

        try {
            llm.streamCompletion(request).collect { event ->
                when (event) {
                    is LLMStreamEvent.TextDelta -> output.append(event.delta)
                    is LLMStreamEvent.Completed -> stats = event.stats
                    is LLMStreamEvent.ThinkingDelta -> Unit
                    is LLMStreamEvent.ToolStatus -> Unit
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            runtimeError = error.message ?: error::class.simpleName ?: "Runtime error"
        } finally {
            runCatching { llm.clearKVCache(conversationId) }
        }

        val durationMs = startMark.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
        val finalText = output.toString().trim()
        val capturedCalls = toolMutex.withLock { recordedTools.toList() }
        val failures = if (runtimeError != null) {
            listOf("Runtime error: $runtimeError")
        } else {
            evaluateChecks(finalText, capturedCalls, evalCase.checks)
        }

        val excerpt = finalText
            .replace(Regex("\\s+"), " ")
            .take(220)

        return EvalCaseResult(
            caseId = evalCase.id,
            category = evalCase.category,
            title = evalCase.title,
            passed = failures.isEmpty(),
            failureReasons = failures,
            responseExcerpt = excerpt,
            toolCalls = capturedCalls,
            decodeTokPerSec = roundOneDecimal(stats?.tokensPerSecond ?: 0.0),
            prefillTokPerSec = roundOneDecimal(stats?.promptEvalTokensPerSecond ?: 0.0),
            ttftMs = roundOneDecimal(stats?.timeToFirstTokenMs ?: 0.0),
            completionTokens = stats?.completionTokens ?: 0,
            durationMs = durationMs,
        )
    }

    internal fun countWords(text: String): Int {
        if (text.isBlank()) return 0
        return text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
    }

    internal fun countBullets(text: String): Int {
        if (text.isBlank()) return 0
        return text.lineSequence().count { line -> bulletLineRegex.containsMatchIn(line) }
    }

    internal fun countSentences(text: String): Int {
        if (text.isBlank()) return 0
        val sanitized = decimalNumberRegex.replace(text.trim(), "0")
        return sentenceSplitRegex.split(sanitized).count { it.trim().any { ch -> ch.isLetterOrDigit() } }
    }

    internal fun detectRawMarkdown(text: String): String? {
        if (text.contains("```")) return "code fence"
        if (text.contains("`")) return "inline code"
        if (text.contains("**") || text.contains("__")) return "bold syntax"
        if (headingLineRegex.containsMatchIn(text)) return "heading"
        if (markdownTableSeparatorRegex.containsMatchIn(text)) return "table"
        if (text.lineSequence().any { bulletLineRegex.containsMatchIn(it) }) return "list syntax"
        return null
    }

    internal fun validateJsonObjectWithKeys(text: String, requiredKeys: List<String>): String? {
        if (text.contains("```")) {
            return "JSON must not be wrapped in Markdown code fences"
        }
        val parsed = try {
            strictJson.parseToJsonElement(text)
        } catch (error: Throwable) {
            return "Invalid JSON: ${error.message ?: "parse error"}"
        }
        val obj = parsed as? JsonObject ?: return "Expected a JSON object"
        val missing = requiredKeys.filterNot { it in obj }
        return if (missing.isNotEmpty()) "JSON missing required keys $missing" else null
    }

    private fun roundOneDecimal(value: Double): Double {
        if (!value.isFinite()) return 0.0
        return (value * 10.0).roundToInt() / 10.0
    }
}
