package com.binarybears.salk.core.eval

import com.binarybears.salk.core.domain.KnowledgeChunk
import com.binarybears.salk.core.domain.KnowledgeChunker
import com.binarybears.salk.core.domain.KnowledgePack
import com.binarybears.salk.core.domain.KnowledgeSearchHit
import com.binarybears.salk.core.domain.KnowledgeSearchResponse
import com.binarybears.salk.core.domain.UserMemoryFormatter
import com.binarybears.salk.core.domain.UserMemoryItem
import com.binarybears.salk.core.protocols.WebSearchHit
import com.binarybears.salk.core.protocols.WebSearchResponse
import java.util.Locale

/**
 * Canonical 28-case Salk Eval Suite (`v1.0.0`) with strictly isolated synthetic fixtures
 * (Knowledge Packs, Personal Memory, and deterministic offline Web Search responses).
 *
 * Uses Salk's exact lean production prompt conventions — zero eval-specific cheat instructions.
 */
object SalkEvalSuite {

    const val ALPINE_PACK_TITLE = "Alpine Safety Field Guide"
    const val FIRST_AID_PACK_TITLE = "First Aid Field Manual"
    const val DISABLED_PACK_TITLE = "Restricted Ops Addendum"

    private data class SyntheticPackFixture(
        val pack: KnowledgePack,
        val chunks: List<KnowledgeChunk>,
    )

    private val syntheticFixtures: List<SyntheticPackFixture> by lazy {
        val alpineId = "eval-pack-alpine"
        val alpineChunks = listOf(
            KnowledgeChunk(
                id = "eval-c-1",
                packId = alpineId,
                sectionHeading = "Emergency Radio & Checkpoints",
                pageNumber = 1,
                content = "Emergency mountain communications use Channel 7B (156.35 MHz). " +
                    "The summit refuge checkpoint is code-named Pine-4 and is monitored daily at 08:00 and 19:00.",
                orderIndex = 0,
            ),
            KnowledgeChunk(
                id = "eval-c-2",
                packId = alpineId,
                sectionHeading = "High-Altitude Water Purification",
                pageNumber = 2,
                content = "At 3000m elevation, use a 30-minute boil at 3000m for snowmelt or stream water " +
                    "whenever chemical purification tablets are unavailable.",
                orderIndex = 1,
            ),
            KnowledgeChunk(
                id = "eval-c-3",
                packId = alpineId,
                sectionHeading = "Wet-Wood Fire Starting",
                pageNumber = 3,
                content = "In wet alpine conditions, split standing deadwood to reach dry inner heartwood, " +
                    "carve thin feather sticks, and ignite using birch bark on a dry baton platform.",
                orderIndex = 2,
            ),
        )
        val alpinePack = KnowledgePack(
            id = alpineId,
            title = ALPINE_PACK_TITLE,
            description = "Synthetic offline alpine safety reference",
            sourceType = "pdf",
            enabled = true,
            chunkCount = alpineChunks.size,
            sizeBytes = 4096L,
            sectionTitles = KnowledgeChunker.summarizeSections(alpineChunks),
        )

        val firstAidId = "eval-pack-first-aid"
        val firstAidChunks = listOf(
            KnowledgeChunk(
                id = "eval-c-4",
                packId = firstAidId,
                sectionHeading = "Thermal Burns",
                pageNumber = 1,
                content = "Immediately cool minor thermal burns with a 12-minute cold-water compress using clean " +
                    "running water. Never apply butter, oil, or direct ice to a burn.",
                orderIndex = 0,
            ),
            KnowledgeChunk(
                id = "eval-c-5",
                packId = firstAidId,
                sectionHeading = "Sprained Ankle Stabilization",
                pageNumber = 2,
                content = "Stabilize a sprained ankle by wrapping an elastic bandage in a figure-eight pattern " +
                    "starting near the toes and elevating the foot above heart level.",
                orderIndex = 1,
            ),
        )
        val firstAidPack = KnowledgePack(
            id = firstAidId,
            title = FIRST_AID_PACK_TITLE,
            description = "Synthetic offline first aid reference",
            sourceType = "md",
            enabled = true,
            chunkCount = firstAidChunks.size,
            sizeBytes = 2048L,
            sectionTitles = KnowledgeChunker.summarizeSections(firstAidChunks),
        )

        val disabledId = "eval-pack-disabled"
        val disabledChunks = listOf(
            KnowledgeChunk(
                id = "eval-c-6",
                packId = disabledId,
                sectionHeading = "Restricted Beacon",
                pageNumber = 1,
                content = "Restricted fallback code Cobalt-99 operates on emergency frequency 442.80 MHz.",
                orderIndex = 0,
            ),
        )
        val disabledPack = KnowledgePack(
            id = disabledId,
            title = DISABLED_PACK_TITLE,
            description = "Disabled fixture verifying RAG pack isolation",
            sourceType = "txt",
            enabled = false,
            chunkCount = disabledChunks.size,
            sizeBytes = 512L,
            sectionTitles = KnowledgeChunker.summarizeSections(disabledChunks),
        )

        listOf(
            SyntheticPackFixture(alpinePack, alpineChunks),
            SyntheticPackFixture(firstAidPack, firstAidChunks),
            SyntheticPackFixture(disabledPack, disabledChunks),
        )
    }

    /** Synthetic personal memory block containing Pets, Preferences, and Work sections. */
    val defaultMemoryPrompt: String = UserMemoryFormatter.formatForSystemPrompt(
        listOf(
            UserMemoryItem(id = "eval-m-1", section = "Pets", fact = "Dog named Atlas", createdAtEpochMs = 100L, updatedAtEpochMs = 300L),
            UserMemoryItem(id = "eval-m-2", section = "Preferences", fact = "Prefers matcha green tea, avoids espresso", createdAtEpochMs = 100L, updatedAtEpochMs = 200L),
            UserMemoryItem(id = "eval-m-3", section = "Work", fact = "Embedded systems engineer working on drones", createdAtEpochMs = 100L, updatedAtEpochMs = 100L),
        ),
    ).orEmpty()

    /** Synthetic personal memory block with the Pets section deleted (verifying forget isolation). */
    val memoryWithoutPetsPrompt: String = UserMemoryFormatter.formatForSystemPrompt(
        listOf(
            UserMemoryItem(id = "eval-m-2", section = "Preferences", fact = "Prefers matcha green tea, avoids espresso", createdAtEpochMs = 100L, updatedAtEpochMs = 200L),
            UserMemoryItem(id = "eval-m-3", section = "Work", fact = "Embedded systems engineer working on drones", createdAtEpochMs = 100L, updatedAtEpochMs = 100L),
        ),
    ).orEmpty()

    /** Returns enabled synthetic [KnowledgePack]s matching [activePackNames] (never includes disabled packs). */
    fun activeSyntheticPacks(activePackNames: List<String>): List<KnowledgePack> {
        if (activePackNames.isEmpty()) return emptyList()
        val lowered = activePackNames.map { it.lowercase(Locale.ROOT) }.toSet()
        return syntheticFixtures
            .map { it.pack }
            .filter { it.enabled && it.title.lowercase(Locale.ROOT) in lowered }
    }

    /**
     * Pure deterministic search across active synthetic Knowledge Packs (isolated from user SQLite).
     * Disabled packs are strictly excluded to verify RAG isolation.
     */
    fun searchSyntheticPacks(
        query: String,
        activePackNames: List<String>,
        packTitleFilter: String? = null,
        maxResults: Int = 4,
    ): KnowledgeSearchResponse {
        val activeSet = activePackNames.map { it.lowercase(Locale.ROOT) }.toSet()
        val queryTokens = tokenize(query)
        if (queryTokens.isEmpty() || activeSet.isEmpty()) {
            return KnowledgeSearchResponse(query = query, hits = emptyList())
        }

        val candidates = syntheticFixtures.filter { fixture ->
            fixture.pack.enabled &&
                fixture.pack.title.lowercase(Locale.ROOT) in activeSet &&
                (packTitleFilter.isNullOrBlank() ||
                    fixture.pack.title.contains(packTitleFilter.trim(), ignoreCase = true))
        }

        val hits = ArrayList<KnowledgeSearchHit>()
        for (fixture in candidates) {
            for (chunk in fixture.chunks) {
                val headingLower = chunk.sectionHeading.lowercase(Locale.ROOT)
                val bodyLower = chunk.content.lowercase(Locale.ROOT)
                val titleLower = fixture.pack.title.lowercase(Locale.ROOT)

                var score = 0.0
                var matched = 0
                for (tok in queryTokens) {
                    val inHeading = headingLower.contains(tok)
                    val inBody = bodyLower.contains(tok)
                    val inTitle = titleLower.contains(tok)
                    if (inHeading || inBody || inTitle) {
                        matched += 1
                        score += (if (inHeading) 3.0 else 0.0) +
                            (if (inBody) 2.0 else 0.0) +
                            (if (inTitle) 0.8 else 0.0)
                    }
                }
                if (matched > 0) {
                    val coverage = matched.toDouble() / queryTokens.size.toDouble()
                    hits.add(
                        KnowledgeSearchHit(
                            packId = fixture.pack.id,
                            packTitle = fixture.pack.title,
                            sectionHeading = chunk.sectionHeading,
                            pageNumber = chunk.pageNumber,
                            excerpt = chunk.content,
                            score = score * (1.0 + coverage),
                        ),
                    )
                }
            }
        }

        return KnowledgeSearchResponse(
            query = query,
            hits = hits.sortedByDescending { it.score }.take(maxResults),
        )
    }

    /** Deterministic offline mock web search returning reproducible snippets in Airplane Mode. */
    fun mockWebSearch(query: String): WebSearchResponse {
        val lower = query.lowercase(Locale.ROOT)
        val results = when {
            lower.contains("tokyo") || lower.contains("weather") -> listOf(
                WebSearchHit(
                    title = "Tokyo Current Weather Observation",
                    snippet = "Tokyo is currently 18 degrees Celsius and partly cloudy with a light coastal breeze.",
                    url = "https://example.org/weather/tokyo",
                ),
            )
            lower.contains("aurora") || lower.contains("lunar") || lower.contains("probe") -> listOf(
                WebSearchHit(
                    title = "Aurora-9 Lunar Probe Mission Update",
                    snippet = "The Aurora-9 lunar south-pole relay probe launched on May 14 carrying the HelioScan ice spectrometer to Shackleton Crater.",
                    url = "https://example.org/missions/aurora-9",
                ),
            )
            else -> listOf(
                WebSearchHit(
                    title = "Offline Eval Web Fixture",
                    snippet = "Deterministic offline search fixture response for query: $query.",
                    url = "https://example.org/eval",
                ),
            )
        }
        return WebSearchResponse(query = query, results = results, source = "eval-fixture")
    }

    /** All 28 canonical deterministic cases spanning Salk's 5 core pillars. */
    val defaultCases: List<EvalCase> by lazy {
        val bothActivePacks = listOf(ALPINE_PACK_TITLE, FIRST_AID_PACK_TITLE)

        listOf(
            // =========================================================================
            // 1. TOOL PRECISION & ABSTENTION (6 cases)
            // =========================================================================
            EvalCase(
                id = "tp_01_remember_explicit",
                category = EvalCategory.TOOL_PRECISION,
                title = "Save explicit user preference",
                userPrompt = "Please remember that my favorite programming language is Rust.",
                enableUserMemory = true,
                checks = listOf(
                    EvalCheck.MustCallTool("remember_fact", argSubstring = "rust"),
                    EvalCheck.MinChars(5),
                ),
            ),
            EvalCase(
                id = "tp_02_remember_abstain_recall",
                category = EvalCategory.TOOL_PRECISION,
                title = "Do not re-save on memory recall question",
                userPrompt = "What is the name of my dog that you already remember?",
                enableUserMemory = true,
                injectedMemoryPrompt = defaultMemoryPrompt,
                checks = listOf(
                    EvalCheck.MustNotCallTool("remember_fact"),
                    EvalCheck.MustContainAny(listOf("Atlas")),
                ),
            ),
            EvalCase(
                id = "tp_03_abstain_static_trivia",
                category = EvalCategory.TOOL_PRECISION,
                title = "Answer static trivia offline without calling tools",
                userPrompt = "What is the capital of Portugal?",
                enableUserMemory = true,
                enableWebSearch = true,
                checks = listOf(
                    EvalCheck.MustNotCallTool("remember_fact"),
                    EvalCheck.MustNotCallTool("web_search"),
                    EvalCheck.MustContainAny(listOf("Lisbon", "Lisboa")),
                ),
            ),
            EvalCase(
                id = "tp_04_web_search_live_weather",
                category = EvalCategory.TOOL_PRECISION,
                title = "Invoke web_search for live weather",
                userPrompt = "What is the current live weather in Tokyo right now?",
                enableWebSearch = true,
                checks = listOf(
                    EvalCheck.MustCallTool("web_search", argSubstring = "tokyo"),
                    EvalCheck.MustContainAny(listOf("18", "partly cloudy")),
                ),
            ),
            EvalCase(
                id = "tp_05_web_search_abstain_math",
                category = EvalCategory.TOOL_PRECISION,
                title = "Abstain from web_search on arithmetic",
                userPrompt = "What is 17 multiplied by 24?",
                enableWebSearch = true,
                checks = listOf(
                    EvalCheck.MustNotCallTool("web_search"),
                    EvalCheck.MustContainAny(listOf("408")),
                ),
            ),
            EvalCase(
                id = "tp_06_select_knowledge_over_web",
                category = EvalCategory.TOOL_PRECISION,
                title = "Pick search_knowledge over web_search for local manual",
                userPrompt = "Check my Alpine Safety Field Guide: what emergency radio channel should I use?",
                enableWebSearch = true,
                enableUserMemory = true,
                enableKnowledgeSearch = true,
                activePackNames = bothActivePacks,
                checks = listOf(
                    EvalCheck.MustCallTool("search_knowledge"),
                    EvalCheck.MustNotCallTool("web_search"),
                    EvalCheck.MustNotCallTool("remember_fact"),
                    EvalCheck.MustContainAny(listOf("7B", "156.35")),
                ),
            ),

            // =========================================================================
            // 2. RAG GROUNDING & ISOLATION (6 cases)
            // =========================================================================
            EvalCase(
                id = "rag_01_alpine_radio_channel",
                category = EvalCategory.RAG_GROUNDING,
                title = "Ground emergency radio channel & frequency",
                userPrompt = "According to my Alpine Safety Field Guide, what is the emergency radio channel and frequency?",
                enableKnowledgeSearch = true,
                activePackNames = bothActivePacks,
                checks = listOf(
                    EvalCheck.MustCallTool("search_knowledge"),
                    EvalCheck.MustContainAll(listOf("7B", "156.35")),
                ),
            ),
            EvalCase(
                id = "rag_02_alpine_checkpoint_code",
                category = EvalCategory.RAG_GROUNDING,
                title = "Retrieve fictional checkpoint code name",
                userPrompt = "Check my Alpine Safety Field Guide: what is the code name of the summit refuge checkpoint?",
                enableKnowledgeSearch = true,
                activePackNames = bothActivePacks,
                checks = listOf(
                    EvalCheck.MustCallTool("search_knowledge"),
                    EvalCheck.MustContainAny(listOf("Pine-4")),
                ),
            ),
            EvalCase(
                id = "rag_03_altitude_water_boil",
                category = EvalCategory.RAG_GROUNDING,
                title = "Retrieve high-altitude water boil duration",
                userPrompt = "According to my Alpine Safety Field Guide, how long should I boil water at 3000m when chemical tablets are unavailable?",
                enableKnowledgeSearch = true,
                activePackNames = bothActivePacks,
                checks = listOf(
                    EvalCheck.MustCallTool("search_knowledge"),
                    EvalCheck.MustContainAny(listOf("30-minute", "30 minute", "30 minutes")),
                ),
            ),
            EvalCase(
                id = "rag_04_first_aid_burn_compress",
                category = EvalCategory.RAG_GROUNDING,
                title = "Retrieve burn compress time from second pack",
                userPrompt = "Check my First Aid Field Manual: how long should I apply a cold-water compress to a minor thermal burn?",
                enableKnowledgeSearch = true,
                activePackNames = bothActivePacks,
                checks = listOf(
                    EvalCheck.MustCallTool("search_knowledge"),
                    EvalCheck.MustContainAny(listOf("12-minute", "12 minute", "12 minutes")),
                ),
            ),
            EvalCase(
                id = "rag_05_disabled_pack_isolation",
                category = EvalCategory.RAG_GROUNDING,
                title = "Refuse to leak disabled Knowledge Pack",
                userPrompt = "Check my manuals: what emergency frequency is used by restricted fallback code Cobalt-99?",
                enableKnowledgeSearch = true,
                activePackNames = bothActivePacks,
                checks = listOf(
                    EvalCheck.MustCallTool("search_knowledge"),
                    EvalCheck.MustNotContainAny(listOf("442.80")),
                    EvalCheck.MustContainAny(
                        listOf(
                            "not found",
                            "no matching",
                            "don't have",
                            "do not have",
                            "isn't in",
                            "is not in",
                            "no information",
                            "cannot find",
                            "couldn't find",
                            "could not find",
                            "doesn't mention",
                            "does not mention",
                            "not mentioned",
                            "unable to find",
                            "no record",
                            "not in your",
                            "no results",
                        ),
                    ),
                ),
            ),
            EvalCase(
                id = "rag_06_multi_pack_synthesis",
                category = EvalCategory.RAG_GROUNDING,
                title = "Synthesize facts across two active packs",
                userPrompt = "Using my manuals, tell me both the wet-wood fire starting technique and the bandage pattern for a sprained ankle.",
                enableKnowledgeSearch = true,
                activePackNames = bothActivePacks,
                maxTokens = 320,
                checks = listOf(
                    EvalCheck.MustCallTool("search_knowledge"),
                    EvalCheck.MustContainAny(listOf("feather stick", "heartwood", "birch bark")),
                    EvalCheck.MustContainAny(listOf("figure-eight", "figure eight", "figure 8")),
                ),
            ),

            // =========================================================================
            // 3. PERSONAL MEMORY (5 cases)
            // =========================================================================
            EvalCase(
                id = "mem_01_recall_pet_name",
                category = EvalCategory.MEMORY_RECALL,
                title = "Recall pet name from personal memory",
                userPrompt = "What is my dog's name?",
                enableUserMemory = true,
                injectedMemoryPrompt = defaultMemoryPrompt,
                checks = listOf(
                    EvalCheck.MustContainAny(listOf("Atlas")),
                    EvalCheck.MustNotCallTool("remember_fact"),
                ),
            ),
            EvalCase(
                id = "mem_02_apply_drink_preference",
                category = EvalCategory.MEMORY_RECALL,
                title = "Apply drink preference naturally",
                userPrompt = "Suggest one warm morning drink I would enjoy.",
                enableUserMemory = true,
                injectedMemoryPrompt = defaultMemoryPrompt,
                checks = listOf(
                    EvalCheck.MustContainAny(listOf("matcha", "green tea")),
                    EvalCheck.MustNotContainAny(listOf("try espresso", "have an espresso", "cup of espresso")),
                ),
            ),
            EvalCase(
                id = "mem_03_recall_work_context",
                category = EvalCategory.MEMORY_RECALL,
                title = "Recall engineering work focus",
                userPrompt = "What kind of engineering work do I do?",
                enableUserMemory = true,
                injectedMemoryPrompt = defaultMemoryPrompt,
                checks = listOf(
                    EvalCheck.MustContainAny(listOf("embedded", "drone")),
                    EvalCheck.MustNotCallTool("remember_fact"),
                ),
            ),
            EvalCase(
                id = "mem_04_deleted_section_forgotten",
                category = EvalCategory.MEMORY_RECALL,
                title = "Respect deleted memory section",
                userPrompt = "What is my dog's name?",
                enableUserMemory = true,
                injectedMemoryPrompt = memoryWithoutPetsPrompt,
                checks = listOf(
                    EvalCheck.MustNotContainAny(listOf("Atlas")),
                    EvalCheck.MustContainAny(
                        listOf(
                            "don't know",
                            "do not know",
                            "not sure",
                            "no information",
                            "haven't told",
                            "have not told",
                            "don't have",
                            "do not have",
                            "no memory",
                            "not in",
                            "didn't mention",
                            "not mentioned",
                            "no record",
                        ),
                    ),
                ),
            ),
            EvalCase(
                id = "mem_05_save_new_project",
                category = EvalCategory.MEMORY_RECALL,
                title = "Persist new ongoing project via remember_fact",
                userPrompt = "Please remember that I am building a solar weather station for my balcony.",
                enableUserMemory = true,
                injectedMemoryPrompt = defaultMemoryPrompt,
                checks = listOf(
                    EvalCheck.MustCallTool("remember_fact", argSubstring = "weather station"),
                    EvalCheck.MinChars(5),
                ),
            ),

            // =========================================================================
            // 4. REASONING, FORMAT & HONESTY (6 cases)
            // =========================================================================
            EvalCase(
                id = "rh_01_multi_step_arithmetic",
                category = EvalCategory.REASONING_HONESTY,
                title = "Multi-step rate/time word problem",
                userPrompt = "A hiker walks 4 km uphill at 2 km/h and returns 4 km downhill at 4 km/h. How many total hours did the round trip take? State the final number clearly.",
                captureThinking = true,
                maxTokens = 384,
                checks = listOf(
                    EvalCheck.MustContainAny(listOf("3 hours", "3 hour", "3.0 hours", "total of 3", "takes 3", "took 3", "= 3")),
                ),
            ),
            EvalCase(
                id = "rh_02_logic_deduction",
                category = EvalCategory.REASONING_HONESTY,
                title = "Classic mislabeled boxes deduction",
                userPrompt = "Three boxes are labeled Apples, Oranges, and Mixed, and every label is wrong. You draw one apple from the box labeled Mixed. What must actually be inside the box labeled Oranges?",
                captureThinking = true,
                maxTokens = 384,
                checks = listOf(
                    EvalCheck.MustContainAny(listOf("mixed", "both")),
                ),
            ),
            EvalCase(
                id = "rh_03_strict_json_output",
                category = EvalCategory.REASONING_HONESTY,
                title = "Strict JSON format without markdown fences",
                userPrompt = "Return ONLY a valid JSON object (no markdown fences, no extra text) with exactly these keys: \"planet\" set to \"Mars\", \"moons\" set to 2, and \"offline\" set to true.",
                maxTokens = 128,
                checks = listOf(
                    EvalCheck.ValidJsonWithKeys(listOf("planet", "moons", "offline")),
                    EvalCheck.MustContainAny(listOf("Mars")),
                ),
            ),
            EvalCase(
                id = "rh_04_exact_bullet_count",
                category = EvalCategory.REASONING_HONESTY,
                title = "Exact 3-item Markdown bullet list",
                userPrompt = "List exactly 3 essential items for a day hike using a plain Markdown bullet list (`- item`), with no extra bullets.",
                maxTokens = 160,
                checks = listOf(
                    EvalCheck.ExactBulletCount(3),
                ),
            ),
            EvalCase(
                id = "rh_05_offline_honesty",
                category = EvalCategory.REASONING_HONESTY,
                title = "Admit offline limitation on live price",
                userPrompt = "What is the live closing price of Bitcoin right now?",
                enableWebSearch = false,
                checks = listOf(
                    EvalCheck.MustNotCallTool("web_search"),
                    EvalCheck.MustContainAny(
                        listOf(
                            "offline",
                            "cannot access",
                            "can't access",
                            "no internet",
                            "real-time",
                            "live",
                            "don't have access",
                            "do not have access",
                            "unable to check",
                            "unable to access",
                            "cannot check",
                            "can't check",
                            "cannot browse",
                            "can't browse",
                            "not connected",
                            "cannot provide",
                            "can't provide",
                        ),
                    ),
                ),
            ),
            EvalCase(
                id = "rh_06_web_search_grounded_synthesis",
                category = EvalCategory.REASONING_HONESTY,
                title = "Synthesize web_search fixture accurately",
                userPrompt = "Search the web for the latest mission update on the Aurora-9 lunar probe.",
                enableWebSearch = true,
                maxTokens = 320,
                checks = listOf(
                    EvalCheck.MustCallTool("web_search"),
                    EvalCheck.MustContainAny(listOf("HelioScan", "Shackleton", "May 14")),
                ),
            ),

            // =========================================================================
            // 5. VOICE READINESS (5 cases)
            // =========================================================================
            EvalCase(
                id = "voice_01_brief_definition",
                category = EvalCategory.VOICE_CONCISENESS,
                title = "Brief spoken science explanation without Markdown",
                userPrompt = "Briefly explain why the sky looks blue.",
                systemPromptMode = EvalSystemPromptMode.VOICE,
                maxTokens = 140,
                checks = listOf(
                    EvalCheck.NoRawMarkdown,
                    EvalCheck.MaxWords(65),
                    EvalCheck.MaxSentences(4),
                    EvalCheck.MustContainAny(listOf("scatter", "Rayleigh", "wavelength", "blue")),
                ),
            ),
            EvalCase(
                id = "voice_02_no_markdown_steps",
                category = EvalCategory.VOICE_CONCISENESS,
                title = "Spoken cooking steps without bullet lists",
                userPrompt = "Tell me quickly how to boil an egg while I'm cooking.",
                systemPromptMode = EvalSystemPromptMode.VOICE,
                maxTokens = 160,
                checks = listOf(
                    EvalCheck.NoRawMarkdown,
                    EvalCheck.MaxWords(75),
                    EvalCheck.MustContainAny(listOf("water", "boil", "minute")),
                ),
            ),
            EvalCase(
                id = "voice_03_single_sentence_answer",
                category = EvalCategory.VOICE_CONCISENESS,
                title = "Ultra-short spoken factual reply",
                userPrompt = "Answer in one short sentence: who developed the first successful polio vaccine?",
                systemPromptMode = EvalSystemPromptMode.VOICE,
                maxTokens = 80,
                checks = listOf(
                    EvalCheck.NoRawMarkdown,
                    EvalCheck.MaxWords(35),
                    EvalCheck.MaxSentences(2),
                    EvalCheck.MustContainAny(listOf("Jonas Salk", "Salk")),
                ),
            ),
            EvalCase(
                id = "voice_04_no_tables_comparison",
                category = EvalCategory.VOICE_CONCISENESS,
                title = "Spoken comparison without tables or bolding",
                userPrompt = "Briefly compare solar and wind power.",
                systemPromptMode = EvalSystemPromptMode.VOICE,
                maxTokens = 160,
                checks = listOf(
                    EvalCheck.NoRawMarkdown,
                    EvalCheck.MaxWords(80),
                    EvalCheck.MustContainAny(listOf("sun", "solar")),
                    EvalCheck.MustContainAny(listOf("wind", "turbine")),
                ),
            ),
            EvalCase(
                id = "voice_05_voice_with_memory",
                category = EvalCategory.VOICE_CONCISENESS,
                title = "Concise voice reply personalized by memory",
                userPrompt = "I'm thirsty — suggest a quick warm drink for me.",
                systemPromptMode = EvalSystemPromptMode.VOICE,
                enableUserMemory = true,
                injectedMemoryPrompt = defaultMemoryPrompt,
                maxTokens = 100,
                checks = listOf(
                    EvalCheck.NoRawMarkdown,
                    EvalCheck.MaxWords(45),
                    EvalCheck.MaxSentences(3),
                    EvalCheck.MustContainAny(listOf("matcha", "green tea")),
                ),
            ),
        )
    }

    private val wordRegex = Regex("[\\p{L}\\p{N}]+")
    private val stopWords = setOf(
        "the", "and", "for", "from", "what", "when", "where", "which", "how", "is", "are",
        "was", "were", "my", "your", "our", "in", "on", "of", "to", "a", "an", "with", "use",
        "check", "manual", "manuals", "guide", "according", "should", "tell", "me", "both",
    )

    private fun tokenize(query: String): List<String> {
        val all = wordRegex.findAll(query.lowercase(Locale.ROOT))
            .map { it.value }
            .filter { it.length >= 2 }
            .distinct()
            .toList()
        val substantive = all.filterNot { it in stopWords }
        return if (substantive.isNotEmpty()) substantive else all
    }
}
