package com.binarybears.salk

import android.app.Application
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.CustomModelCompatibility
import com.binarybears.salk.core.domain.CustomModelEntry
import com.binarybears.salk.core.domain.CustomModelPrecheckResult
import com.binarybears.salk.core.domain.HardwareBackendMode
import com.binarybears.salk.core.domain.KnowledgeChunk
import com.binarybears.salk.core.domain.KnowledgePack
import com.binarybears.salk.core.domain.KnowledgeSearchResponse
import com.binarybears.salk.core.domain.VoicePacePreset
import com.binarybears.salk.core.domain.VoicePauseTolerance
import com.binarybears.salk.core.eval.EvalCaseResult
import com.binarybears.salk.core.eval.EvalCategory
import com.binarybears.salk.core.eval.EvalCategorySummary
import com.binarybears.salk.core.eval.EvalEnvironmentMetadata
import com.binarybears.salk.core.eval.EvalRunReport
import com.binarybears.salk.core.eval.EvalSpeedSummary
import com.binarybears.salk.core.eval.SALK_EVAL_SCHEMA_VERSION
import com.binarybears.salk.core.eval.SALK_EVAL_SUITE_VERSION
import com.binarybears.salk.core.protocols.KnowledgeRuntime
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.persistence.InMemoryPreferencesStore
import com.binarybears.salk.runtime.EvalRunUiState
import com.binarybears.salk.ui.RootScreen
import com.binarybears.salk.ui.models.ModelManagerScreen
import com.binarybears.salk.ui.settings.CustomModelSheetContent
import com.binarybears.salk.ui.settings.DiagnosticsScreen
import com.binarybears.salk.ui.settings.KnowledgePacksScreen
import com.binarybears.salk.ui.settings.SalkEvalSheet
import com.binarybears.salk.ui.settings.SettingsScreen
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.voice.VoiceLoopScreen
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi", application = Application::class)
class SolarUiComposeTest {

    @Suppress("DEPRECATION")
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun enableReduceMotionForDeterministicComposeIdling() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }

    private fun makeApp(
        preinstalled: Boolean = true,
        onboardingDone: Boolean = true,
        isNpuHardwareAvailable: Boolean = false,
        diskAssistedContext: Boolean = false,
        knowledgeRuntime: KnowledgeRuntime? = null,
        replyTokens: List<String> = listOf(
            "## Offline Result\n\n",
            "Salk works **100% locally**.\n\n",
            "```kotlin\nval private = true\n```\n\n",
            "| Item | Local |\n| --- | --- |\n| Chat | Yes |\n",
        ),
    ): AppViewModel {
        val runtime = MockSalkRuntime(
            preinstalledModels = if (preinstalled) ModelCatalog.fullPack else emptyList(),
            scriptedReplyTokens = replyTokens,
            tokenDelayMs = 0L,
            downloadStepDelayMs = 0L,
            downloadSteps = 2,
        )
        val app = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(
                AppPreferences(
                    hasCompletedOnboarding = onboardingDone,
                    hasSeenFeatureTour = onboardingDone,
                    diskAssistedContext = diskAssistedContext,
                ),
            ),
            knowledgeRuntime = knowledgeRuntime,
            isNpuHardwareAvailable = isNpuHardwareAvailable,
        )
        runBlocking { app.bootstrap() }
        return app
    }

    @Test
    fun onboardingWalkthroughNavigatesWelcomeMoveAndReadyOfflineProof() {
        val app = makeApp(preinstalled = false, onboardingDone = false)
        composeRule.setContent {
            SalkTheme(darkTheme = true) {
                RootScreen(appViewModel = app)
            }
        }

        // Step 1: Welcome
        composeRule.onNodeWithText("Salk").assertIsDisplayed()
        composeRule.onNodeWithText("Begin").assertIsDisplayed()

        // Open "Why is it free?" sheet and dismiss
        composeRule.onNodeWithText("Why is it free?").performClick()
        composeRule.onNodeWithText("Why is Salk free?").assertIsDisplayed()
        composeRule.onNodeWithText("Got it").performClick()

        // Step 2: Automatic Phone Check
        composeRule.onNodeWithText("Begin").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            app.uiState.value.deviceBenchmark != null && !app.uiState.value.isRunningDeviceCheck
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Fast & responsive").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Continue").performClick()

        // Step 3: Move
        composeRule.onNodeWithText("Move Salk onto your phone").assertIsDisplayed()

        // Check "What's inside this download?" sheet
        composeRule.onNodeWithText("What's inside this download?").performScrollTo().performClick()
        composeRule.onNodeWithText("What Salk downloads").assertIsDisplayed()
        composeRule.onNodeWithText("Done").performClick()

        // Skip onboarding -> opens Feature Tour once -> skip tour -> lands on main chat empty state
        composeRule.onNodeWithText("Skip for now").performClick()
        composeRule.onNodeWithText("QUICK TOUR").assertIsDisplayed()
        composeRule.onNodeWithText("Skip").performClick()
        composeRule.onNodeWithText("Salk isn't on this phone yet").assertIsDisplayed()
    }

    @Test
    fun chatScreenStreamsMarkdownCodeAndTableInBothThemes() {
        val app = makeApp(preinstalled = true, onboardingDone = true)
        composeRule.setContent {
            SalkTheme(darkTheme = false) {
                RootScreen(appViewModel = app)
            }
        }

        composeRule.onNodeWithText("What's on your mind?").assertIsDisplayed()
        composeRule.onNodeWithText("Ask anything").assertIsDisplayed()

        // Type & send a message
        composeRule.onNodeWithContentDescription("Message input").performClick()
        composeRule.onNodeWithContentDescription("Message input").performTextInput("Test markdown")
        composeRule.onNodeWithContentDescription("Send").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            app.chatViewModel.uiState.value.messages.size >= 2 &&
                !app.chatViewModel.uiState.value.isGenerating
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("Test markdown").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Offline Result").assertIsDisplayed()
        composeRule.onAllNodesWithText("Copy").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Read aloud").assertIsDisplayed()
    }

    @Test
    fun modelManagerRendersAllCategoriesAndStorageSummary() {
        val app = makeApp(preinstalled = true, onboardingDone = true)
        composeRule.setContent {
            SalkTheme(darkTheme = true) {
                ModelManagerScreen(appViewModel = app, onClose = {})
            }
        }

        composeRule.onNodeWithText("Models").assertIsDisplayed()
        composeRule.onNodeWithText("Models on this phone").assertIsDisplayed()
        composeRule.onNodeWithText("Full Salk").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Smaller Salk").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun settingsAndDiagnosticsRenderPrivacyAuditAndControls() {
        val app = makeApp(preinstalled = true, onboardingDone = true)
        composeRule.setContent {
            SalkTheme(darkTheme = true) {
                SettingsScreen(
                    appViewModel = app,
                    onClose = {},
                    onOpenModels = {},
                )
            }
        }

        composeRule.onNodeWithText("Settings").assertIsDisplayed()
        composeRule.onNodeWithText("AI & Speed").assertIsDisplayed()
        composeRule.onNodeWithText("Voice & Speech").assertIsDisplayed()
        composeRule.onNodeWithText("Memory & Manuals").assertIsDisplayed()
        composeRule.onNodeWithText("Privacy & Connections").assertIsDisplayed()
        composeRule.onNodeWithText("App tour").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Advanced").performScrollTo().assertIsDisplayed()

        // Navigate into AI & Speed -> run phone check -> back
        composeRule.onNodeWithText("AI & Speed").performScrollTo().performClick()
        composeRule.onNodeWithText("Chat speed & length").assertIsDisplayed()
        composeRule.onNodeWithText("Ready on launch").assertIsDisplayed()
        composeRule.onNodeWithText("Run phone check").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            app.uiState.value.deviceBenchmark != null && !app.uiState.value.isRunningDeviceCheck
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Apply recommended settings").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Back").performClick()

        // Navigate into Voice & Speech -> open voice picker & verify PlayArrow preview button -> back
        composeRule.onNodeWithText("Voice & Speech").performScrollTo().performClick()
        composeRule.onNodeWithText("Salk's voice").assertIsDisplayed()
        composeRule.onNodeWithText("Salk's voice").performClick()
        composeRule.onNodeWithContentDescription("Preview Clara").assertIsDisplayed()
        composeRule.onNodeWithText("Clara (F1)").performClick()
        composeRule.onNodeWithContentDescription("Back").performClick()

        // Navigate into Memory & Manuals -> back
        composeRule.onNodeWithText("Memory & Manuals").performScrollTo().performClick()
        composeRule.onNodeWithText("What Salk remembers").assertIsDisplayed()
        composeRule.onNodeWithText("My manuals & guides").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Back").performClick()

        // Navigate into Privacy & Connections -> back
        composeRule.onNodeWithText("Privacy & Connections").performScrollTo().performClick()
        composeRule.onNodeWithText("Internet lookup").assertIsDisplayed()
        composeRule.onNodeWithText("Why is Salk free?").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Back").performClick()

        // Open Advanced & open Diagnostics
        composeRule.onNodeWithText("Advanced").performScrollTo().performClick()
        composeRule.onNodeWithText("Diagnostics").assertIsDisplayed()
        composeRule.onNodeWithText("Show answer speed (tok/s)").assertIsDisplayed()
        composeRule.onNodeWithText("Diagnostics").performClick()

        composeRule.onNodeWithText("Cloud inference endpoints").assertIsDisplayed()
        composeRule.onNodeWithText("0 (100% on-device)").assertIsDisplayed()
        composeRule.onNodeWithText("Disabled (allowBackup=false)").assertIsDisplayed()
    }

    @Test
    fun voiceLoopScreenStartsListeningAndTogglesMuteControls() {
        val app = makeApp(preinstalled = true, onboardingDone = true)
        composeRule.setContent {
            SalkTheme(darkTheme = true) {
                VoiceLoopScreen(appViewModel = app, onClose = {})
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            app.voiceLoopViewModel.uiState.value.state.isListening
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Listening").assertIsDisplayed()

        // Toggle mic mute
        composeRule.onNodeWithContentDescription("Mute microphone").performClick()
        composeRule.onNodeWithText("Mic muted").assertIsDisplayed()

        // Toggle speaker mute
        composeRule.onNodeWithContentDescription("Mute Salk's voice").performClick()
        composeRule.onNodeWithContentDescription("Unmute Salk's voice").assertIsDisplayed()

        // Clean close
        composeRule.onNodeWithContentDescription("End voice chat").performClick()
    }

    @Test
    fun processingEngineSelectorShowsNpuWhenAvailableAndUpdatesMode() {
        val app = makeApp(
            preinstalled = true,
            onboardingDone = true,
            isNpuHardwareAvailable = true,
            diskAssistedContext = true,
        )
        composeRule.setContent {
            SalkTheme(darkTheme = true) {
                SettingsScreen(
                    appViewModel = app,
                    onClose = {},
                    onOpenModels = {},
                )
            }
        }

        composeRule.onNodeWithText("AI & Speed").performClick()
        composeRule.onNodeWithText("Processing engine").assertIsDisplayed()
        composeRule.onNodeWithText("Processing engine").performClick()

        composeRule.onNodeWithText("Automatic").assertIsDisplayed()
        composeRule.onNodeWithText("AI Chip (NPU)").assertIsDisplayed()
        composeRule.onNodeWithText("Graphics (GPU)").assertIsDisplayed()
        composeRule.onNodeWithText("Processor (CPU)").assertIsDisplayed()

        // Selecting AI Chip (NPU) with Extended (SSD) active shows inline RAM-only notice
        composeRule.onNodeWithText("AI Chip (NPU)").performClick()
        assertEquals(HardwareBackendMode.NPU, app.uiState.value.preferences.hardwareBackendMode)
        composeRule.onNodeWithText("AI Chip stays in fast memory").performScrollTo().assertIsDisplayed()

        // Quick-switch action returns cleanly to Automatic
        composeRule.onNodeWithText("Switch to Automatic").performScrollTo().performClick()
        assertEquals(HardwareBackendMode.AUTO, app.uiState.value.preferences.hardwareBackendMode)

        // Switching explicitly to GPU and CPU works
        composeRule.onNodeWithText("Processing engine").performScrollTo().performClick()
        composeRule.onNodeWithText("Graphics (GPU)").performClick()
        assertEquals(HardwareBackendMode.GPU, app.uiState.value.preferences.hardwareBackendMode)

        composeRule.onNodeWithText("Processing engine").performScrollTo().performClick()
        composeRule.onNodeWithText("Processor (CPU)").performClick()
        assertEquals(HardwareBackendMode.CPU, app.uiState.value.preferences.hardwareBackendMode)
    }

    @Test
    fun processingEngineSelectorHidesNpuOnNonSnapdragonDevices() {
        val app = makeApp(
            preinstalled = true,
            onboardingDone = true,
            isNpuHardwareAvailable = false,
        )
        composeRule.setContent {
            SalkTheme(darkTheme = false) {
                SettingsScreen(
                    appViewModel = app,
                    onClose = {},
                    onOpenModels = {},
                )
            }
        }

        composeRule.onNodeWithText("AI & Speed").performClick()
        composeRule.onNodeWithText("Processing engine").performClick()

        composeRule.onNodeWithText("Uses the fastest processor available on your phone.").assertIsDisplayed()
        composeRule.onNodeWithText("Graphics (GPU)").assertIsDisplayed()
        composeRule.onNodeWithText("Processor (CPU)").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("AI Chip (NPU)").fetchSemanticsNodes().size)

        composeRule.onNodeWithText("Graphics (GPU)").performClick()
        assertEquals(HardwareBackendMode.GPU, app.uiState.value.preferences.hardwareBackendMode)
    }

    @Test
    fun advancedSettingsOpensQualityBenchmarkEvalSheet() {
        val app = makeApp(
            preinstalled = true,
            onboardingDone = true,
            isNpuHardwareAvailable = true,
        )
        composeRule.setContent {
            SalkTheme(darkTheme = true) {
                SettingsScreen(
                    appViewModel = app,
                    onClose = {},
                    onOpenModels = {},
                )
            }
        }

        composeRule.onNodeWithText("Advanced").performScrollTo().performClick()
        composeRule.onNodeWithText("Quality benchmark (Eval Suite)").assertIsDisplayed()
        composeRule.onNodeWithText("Quality benchmark (Eval Suite)").performClick()

        composeRule.onNodeWithText("Quality benchmark").assertIsDisplayed()
        composeRule.onNodeWithText("Salk Eval Suite v$SALK_EVAL_SUITE_VERSION · 28 tests").assertIsDisplayed()
        composeRule.onNodeWithText("Run Eval Suite").assertIsDisplayed()
        composeRule.onNodeWithText("NPU").assertIsDisplayed()
    }

    @Test
    fun evalSheetRendersRunningStateAndCancelTrigger() {
        var cancelled = false
        composeRule.setContent {
            SalkTheme(darkTheme = true) {
                SalkEvalSheet(
                    evalState = EvalRunUiState.Running(
                        currentIndex = 12,
                        totalCases = 28,
                        currentTitle = "Alpine beacon frequency lookup",
                        currentCategory = EvalCategory.RAG_GROUNDING,
                        partialPassed = 10,
                        completedCases = 11,
                    ),
                    activeEngineLabel = "Automatic · AI Chip (NPU)",
                    isNpuHardwareAvailable = true,
                    onStartEval = {},
                    onCancelEval = { cancelled = true },
                    onShareJson = {},
                    onCopyMarkdown = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("12 / 28 · RAG Grounding & Isolation").assertIsDisplayed()
        composeRule.onNodeWithText("Alpine beacon frequency lookup").assertIsDisplayed()
        composeRule.onNodeWithText("10 passed").assertIsDisplayed()
        composeRule.onNodeWithText("Stop").performClick()
        assertTrue(cancelled)
    }

    @Test
    fun evalSheetRendersCompletedReportCategoryBarsCaseDetailsAndExports() {
        var sharedJson: String? = null
        var copiedMarkdown: String? = null
        val sampleReport = EvalRunReport(
            schemaVersion = SALK_EVAL_SCHEMA_VERSION,
            suiteVersion = SALK_EVAL_SUITE_VERSION,
            environment = EvalEnvironmentMetadata(
                platform = "android",
                appVersion = "1.0.0",
                suiteVersion = SALK_EVAL_SUITE_VERSION,
                schemaVersion = SALK_EVAL_SCHEMA_VERSION,
                timestampUtcIso = "2026-12-26T00:00:00Z",
                acceleratorClass = "AI_CHIP",
                backendDevice = "Hexagon NPU (HTP)",
                modelId = ModelCatalog.qwen35_4B.id,
                modelDisplayName = ModelCatalog.qwen35_4B.displayName,
                quantization = ModelCatalog.qwen35_4B.quantization,
                contextTokens = 8192,
                ramTierGb = 12,
                cpuCores = 8,
                osVersionLabel = "Android 15 (API 35)",
            ),
            overallScorePercent = 85.7,
            passedCases = 24,
            totalCases = 28,
            categories = listOf(
                EvalCategorySummary(EvalCategory.TOOL_PRECISION, passed = 6, total = 6, scorePercent = 100.0),
                EvalCategorySummary(EvalCategory.RAG_GROUNDING, passed = 5, total = 6, scorePercent = 83.3),
                EvalCategorySummary(EvalCategory.MEMORY_RECALL, passed = 5, total = 5, scorePercent = 100.0),
                EvalCategorySummary(EvalCategory.REASONING_HONESTY, passed = 4, total = 6, scorePercent = 66.7),
                EvalCategorySummary(EvalCategory.VOICE_CONCISENESS, passed = 4, total = 5, scorePercent = 80.0),
            ),
            speed = EvalSpeedSummary(
                avgDecodeTokPerSec = 19.6,
                avgPrefillTokPerSec = 2150.0,
                avgTtftMs = 165.0,
                modelLoadMs = 4850L,
                totalEvalDurationMs = 95_000L,
            ),
            cases = listOf(
                EvalCaseResult(
                    caseId = "rag_01",
                    category = EvalCategory.RAG_GROUNDING,
                    title = "Alpine safety channel lookup",
                    passed = true,
                    failureReasons = emptyList(),
                    responseExcerpt = "Channel 7B on 156.35 MHz.",
                    toolCalls = emptyList(),
                    decodeTokPerSec = 19.7,
                    prefillTokPerSec = 2100.0,
                    ttftMs = 150.0,
                    completionTokens = 28,
                    durationMs = 1500L,
                ),
                EvalCaseResult(
                    caseId = "voice_03",
                    category = EvalCategory.VOICE_CONCISENESS,
                    title = "No raw markdown in voice reply",
                    passed = false,
                    failureReasons = listOf("Response contained raw Markdown formatting."),
                    responseExcerpt = "**Bold** bullet",
                    toolCalls = emptyList(),
                    decodeTokPerSec = 19.4,
                    prefillTokPerSec = 2200.0,
                    ttftMs = 180.0,
                    completionTokens = 16,
                    durationMs = 1000L,
                ),
            ),
        )

        composeRule.setContent {
            SalkTheme(darkTheme = false) {
                SalkEvalSheet(
                    evalState = EvalRunUiState.Completed(
                        report = sampleReport,
                        jsonPath = "/mock/latest.json",
                        markdownPath = "/mock/latest.md",
                    ),
                    activeEngineLabel = "Automatic · AI Chip (NPU)",
                    isNpuHardwareAvailable = true,
                    onStartEval = {},
                    onCancelEval = {},
                    onShareJson = { sharedJson = it },
                    onCopyMarkdown = { copiedMarkdown = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("85.7%").assertIsDisplayed()
        composeRule.onNodeWithText("24 / 28 passed").assertIsDisplayed()
        composeRule.onNodeWithText("Tool Precision & Abstention").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("19.6 tok/s").performScrollTo().assertIsDisplayed()

        // Test export actions
        composeRule.onNodeWithText("Share JSON").performScrollTo().performClick()
        assertTrue(sharedJson?.contains("\"suiteVersion\"") == true)

        composeRule.onNodeWithText("Copy Markdown").performScrollTo().performClick()
        assertTrue(copiedMarkdown?.contains("Salk Eval Suite") == true)
        composeRule.onNodeWithText("Copied!").assertIsDisplayed()

        // Expand per-case details and verify failure reason is displayed
        composeRule.onNodeWithText("PER-CASE DETAILS (24/28)").performScrollTo().performClick()
        composeRule.onNodeWithText("Alpine safety channel lookup").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("• Response contained raw Markdown formatting.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun voiceSettingsSpeakingSpeedAndListeningPauseUpdatePreferences() {
        val app = makeApp(preinstalled = true, onboardingDone = true)
        composeRule.setContent {
            SalkTheme(darkTheme = true) {
                SettingsScreen(
                    appViewModel = app,
                    onClose = {},
                    onOpenModels = {},
                )
            }
        }

        composeRule.onNodeWithText("Voice & Speech").performClick()
        composeRule.onNodeWithText("Speaking speed").assertIsDisplayed()
        composeRule.onNodeWithText("Listening pause").assertIsDisplayed()

        // Pick Brisk speaking speed
        composeRule.onNodeWithText("Speaking speed").performClick()
        composeRule.onNodeWithText("Relaxed").assertIsDisplayed()
        composeRule.onNodeWithText("Normal").assertIsDisplayed()
        composeRule.onNodeWithText("Brisk").performClick()
        assertEquals(VoicePacePreset.BRISK, app.uiState.value.preferences.voicePace)

        // Pick Patient listening pause
        composeRule.onNodeWithText("Listening pause").performClick()
        composeRule.onNodeWithText("Quick").assertIsDisplayed()
        composeRule.onNodeWithText("Balanced").assertIsDisplayed()
        composeRule.onNodeWithText("Patient").performClick()
        assertEquals(VoicePauseTolerance.PATIENT, app.uiState.value.preferences.voicePauseTolerance)
    }

    @Test
    fun knowledgePacksScreenShowsShareSalkPackButton() {
        val stubKnowledge = object : KnowledgeRuntime {
            private val pack = KnowledgePack(
                id = "pack-1",
                title = "Alpine Field Guide",
                sourceType = "pdf",
                enabled = true,
                chunkCount = 4,
                sizeBytes = 4096L,
                sectionTitles = listOf("Fire Starting", "Shelter"),
            )

            override suspend fun listPacks(): List<KnowledgePack> = listOf(pack)
            override suspend fun listChunks(packId: String): List<KnowledgeChunk> = emptyList()
            override suspend fun importTextDocument(
                title: String,
                rawText: String,
                sourceType: String,
                description: String,
            ): KnowledgePack = pack

            override suspend fun setPackEnabled(packId: String, enabled: Boolean) = Unit
            override suspend fun deletePack(packId: String) = Unit
            override suspend fun search(
                query: String,
                packTitleFilter: String?,
                maxResults: Int,
            ): KnowledgeSearchResponse = KnowledgeSearchResponse(query = query, hits = emptyList())
        }
        val app = makeApp(preinstalled = true, onboardingDone = true, knowledgeRuntime = stubKnowledge)
        composeRule.setContent {
            SalkTheme(darkTheme = true) {
                KnowledgePacksScreen(appViewModel = app, onBack = {})
            }
        }

        composeRule.onNodeWithText("Alpine Field Guide").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Share Alpine Field Guide").assertIsDisplayed()
    }

    @Test
    fun customModelRequiresExperimentalWarningBeforeOpeningSheet() {
        val app = makeApp(preinstalled = true, onboardingDone = true)
        composeRule.setContent {
            SalkTheme(darkTheme = true) {
                SettingsScreen(
                    appViewModel = app,
                    onClose = {},
                    onOpenModels = {},
                )
            }
        }

        composeRule.onNodeWithText("Advanced").performScrollTo().performClick()
        composeRule.onNodeWithText("Custom model (Experimental)").performScrollTo().performClick()

        // Mandatory warning popup appears first; Cancel blocks access to the Custom Model sheet
        composeRule.onNodeWithText("Experimental feature").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        assertEquals(0, composeRule.onAllNodesWithText("From link (URL)").fetchSemanticsNodes().size)

        // Confirming "I understand, continue" opens the Custom Model sheet
        composeRule.onNodeWithText("Custom model (Experimental)").performScrollTo().performClick()
        composeRule.onNodeWithText("I understand, continue").performClick()
        composeRule.onNodeWithText("From link (URL)").assertIsDisplayed()
        composeRule.onNodeWithText("Local file (.gguf)").assertIsDisplayed()
    }

    @Test
    fun customModelSheetRendersIncompatiblePrecheckDisabledAndCustomModelsList() {
        val incompatible = CustomModelPrecheckResult(
            compatibility = CustomModelCompatibility.INCOMPATIBLE,
            normalizedUrl = "https://huggingface.co/example/huge-q4.gguf",
            fileName = "huge-q4.gguf",
            suggestedName = "Huge Model 70B",
            quantization = "Q4_K_M",
            parameterEstimate = "70B",
            fileSizeBytes = 40_000_000_000L,
            estimatedActiveRamBytes = 46_000_000_000L,
            requiredFreeDiskBytes = 42_000_000_000L,
            hasGgufHeader = true,
            freeDiskOk = false,
            ramSummary = "Exceeds device RAM",
            blockingReasons = listOf("Model is too large for this phone's memory."),
        )
        val installedCustom = CustomModelEntry(
            id = "custom-tiny",
            displayName = "Tiny Field Model",
            localFileName = "tiny.gguf",
            fileSizeBytes = 650_000_000L,
            quantization = "Q4_K_M",
            parameterEstimate = "1B",
        )
        composeRule.setContent {
            SalkTheme(darkTheme = false) {
                CustomModelSheetContent(
                    customModels = listOf(installedCustom),
                    selectedModelId = ModelCatalog.qwen35_4B.id,
                    precheck = incompatible,
                    isPrechecking = false,
                    downloadProgress = null,
                    isImporting = false,
                    errorMessage = null,
                    hasSelectedLocalFile = false,
                    onCheckUrl = {},
                    onPickLocalFile = {},
                    onDownloadPrechecked = { _, _ -> },
                    onImportLocalFile = {},
                    onCancelDownload = {},
                    onSelectModel = {},
                    onDeleteModel = {},
                    onClearPrecheck = {},
                    onDismissError = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("Too large / Incompatible").assertIsDisplayed()
        composeRule.onNodeWithText("Download & add model").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("Tiny Field Model").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Experimental").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun advancedSettingsShowsAutoTunedBudgetsAndResetToPhoneCheckDefaults() {
        val app = makeApp(preinstalled = true, onboardingDone = true)
        composeRule.setContent {
            SalkTheme(darkTheme = true) {
                SettingsScreen(
                    appViewModel = app,
                    onClose = {},
                    onOpenModels = {},
                )
            }
        }

        composeRule.onNodeWithText("Advanced").performScrollTo().performClick()
        composeRule.onNodeWithText("Reasoning budget").performScrollTo().assertIsDisplayed()
        assertEquals(2, composeRule.onAllNodesWithText("Auto-tuned by Phone Check").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Reset to Phone Check defaults").fetchSemanticsNodes().size)

        composeRule.onNodeWithContentDescription("Increase Reasoning budget").performScrollTo().performClick()
        assertTrue(app.uiState.value.preferences.hasUserCustomizedBudgets)
        assertEquals(2, composeRule.onAllNodesWithText("Custom").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Reset to Phone Check defaults").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Reset to Phone Check defaults").performClick()
        assertTrue(!app.uiState.value.preferences.hasUserCustomizedBudgets)
        assertEquals(2, composeRule.onAllNodesWithText("Auto-tuned by Phone Check").fetchSemanticsNodes().size)
    }

    @Test
    fun diagnosticsStandaloneScreenRendersWorkerMetrics() {
        val app = makeApp(preinstalled = true, onboardingDone = true)
        composeRule.setContent {
            SalkTheme(darkTheme = false) {
                DiagnosticsScreen(appViewModel = app, onBack = {})
            }
        }

        composeRule.onNodeWithText("Diagnostics").assertIsDisplayed()
        composeRule.onNodeWithText("Physical RAM").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Worker process (:qvac_worker)").performScrollTo().assertIsDisplayed()
    }
}
