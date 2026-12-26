package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.CustomModelCompatibility
import com.binarybears.salk.core.domain.CustomModelValidator
import com.binarybears.salk.core.domain.SalkPackCodec
import com.binarybears.salk.core.domain.VoicePacePreset
import com.binarybears.salk.core.domain.VoicePauseTolerance
import com.binarybears.salk.core.eval.RawThermalSnapshot
import com.binarybears.salk.core.eval.SalkEvalExporter
import com.binarybears.salk.core.eval.SalkEvalSuite
import com.binarybears.salk.core.protocols.InstalledModelRecord
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.persistence.InMemoryKnowledgeStore
import com.binarybears.salk.persistence.InMemoryPreferencesStore
import com.binarybears.salk.runtime.CustomModelManager
import com.binarybears.salk.runtime.EvalRunUiState
import com.binarybears.salk.runtime.KnowledgeService
import com.binarybears.salk.runtime.QvacLLMService
import com.binarybears.salk.runtime.SalkEvalController
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * End-to-end JVM verification covering:
 * - ALL built-in catalog models (Qwen3.5-0.8B, 2B, 4B, Parakeet STT, Supertonic 3 TTS)
 * - Experimental Custom GGUF model pre-check, local import, selection, chat generation, and delete
 * - `.salkpack` export -> file -> re-import round-trip
 * - VoicePacePreset & VoicePauseTolerance ViewModel wiring
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AllModelsAndCustomModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun allBuiltInCatalogModelsCanInstallSelectLoadAndSwitch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val runtime = MockSalkRuntime()
        val convStore = InMemoryConversationStore()
        val prefsStore = InMemoryPreferencesStore()

        val appVm = AppViewModel(
            scope = scope,
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            conversationStore = convStore,
            preferencesStore = prefsStore,
        )

        // Install every single catalog model (0.8B, 2B, 4B, Parakeet EU & 2, Supertonic Q8 & Q4)
        for (model in ModelCatalog.all) {
            runtime.installModelImmediately(model)
        }
        appVm.modelManagerViewModel.refresh()
        advanceUntilIdle()

        assertEquals(ModelCatalog.all.size, appVm.modelManagerViewModel.uiState.value.installedModels.size)

        // Verify switching & generating across ALL 3 Chat LLMs: 0.8B, 2B, 4B
        for (chatModel in listOf(ModelCatalog.qwen35_0_8B, ModelCatalog.qwen35_2B, ModelCatalog.qwen35_4B)) {
            appVm.modelManagerViewModel.selectModel(chatModel)
            advanceUntilIdle()
            assertEquals(chatModel.id, appVm.uiState.value.preferences.selectedChatModelID)
            assertEquals(chatModel.id, appVm.resolvedChatModel().id)

            appVm.chatViewModel.createNewConversation()
            appVm.chatViewModel.sendMessage("Ping ${chatModel.shortName}")
            advanceUntilIdle()
            assertEquals(chatModel.id, runtime.loadedChatModelID())
            assertTrue(appVm.chatViewModel.uiState.value.messages.size >= 2)
        }

        // Verify ALL Parakeet STT models
        for (sttModel in listOf(ModelCatalog.transcribePsyEU, ModelCatalog.transcribePsy2)) {
            appVm.modelManagerViewModel.selectModel(sttModel)
            advanceUntilIdle()
            assertEquals(sttModel.id, appVm.uiState.value.preferences.selectedSTTModelID)
            runtime.loadSTTModel(sttModel)
            assertEquals(sttModel.id, runtime.loadedSTTModelID())
        }

        // Verify ALL Supertonic 3 TTS models
        for (ttsModel in listOf(ModelCatalog.supertonic3Q8, ModelCatalog.supertonic3Q4)) {
            appVm.modelManagerViewModel.selectModel(ttsModel)
            advanceUntilIdle()
            assertEquals(ttsModel.id, appVm.uiState.value.preferences.selectedTTSModelID)
            runtime.loadTTSModel(ttsModel, appVm.uiState.value.preferences.selectedVoice)
            assertEquals(ttsModel.id, runtime.loadedTTSModelID())
        }
    }

    @Test
    fun customGgufModelPrecheckImportSelectChatAndDeleteLifecycle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val baseDir = tempFolder.newFolder("salk-sandbox")
        val customManager = CustomModelManager(
            baseDir = baseDir,
            physicalRamProvider = { 12_000_000_000L },
            availableRamProvider = { 6_000_000_000L },
            freeDiskProvider = { 40_000_000_000L },
        )

        // 1. Reject invalid non-GGUF file BEFORE import
        val invalidFile = File(tempFolder.root, "fake-page.gguf").apply {
            writeText("<html>Not a GGUF binary</html>")
        }
        val badPrecheck = customManager.precheckLocalJavaFile(invalidFile)
        assertEquals(CustomModelCompatibility.INCOMPATIBLE, badPrecheck.compatibility)
        assertFalse(badPrecheck.hasGgufHeader)
        assertFalse(badPrecheck.isAllowedToInstall)

        // 2. Accept valid GGUF header file (using 2 MB dummy payload with GGUF magic header)
        val validFile = File(tempFolder.root, "TinyLlama-1.1B-Chat-Q4_K_M.gguf").apply {
            outputStream().use { out ->
                out.write(CustomModelValidator.GGUF_MAGIC_BYTES)
                out.write(ByteArray(2 * 1024 * 1024))
            }
        }
        val goodPrecheck = customManager.precheckLocalJavaFile(validFile)
        assertEquals(CustomModelCompatibility.COMPATIBLE, goodPrecheck.compatibility)
        assertTrue(goodPrecheck.hasGgufHeader)
        assertEquals("Q4_K_M", goodPrecheck.quantization)
        assertEquals("1.1B", goodPrecheck.parameterEstimate)

        // 3. Import into CustomModelManager and verify registry + descriptor
        val entry = customManager.importLocalJavaFile(validFile, customDisplayName = "TinyLlama Experimental")
        assertEquals("TinyLlama Experimental", entry.displayName)
        assertTrue(customManager.localFileFor(entry).isFile)
        val customDescriptor: ModelDescriptor = requireNotNull(customManager.descriptorFor(entry.id))
        assertTrue(customDescriptor.isCustom)
        assertNotNull(customDescriptor.customLocalPath)

        // 4. Wire into AppViewModel + MockSalkRuntime and verify selection, chat generation, and delete
        val runtime = MockSalkRuntime()
        runtime.installModelImmediately(ModelCatalog.qwen35_4B)
        runtime.installModelImmediately(customDescriptor, verified = false)
        val appVm = AppViewModel(
            scope = scope,
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(),
            customModelManager = customManager,
        )

        appVm.refreshCustomModels()
        appVm.modelManagerViewModel.refresh()
        advanceUntilIdle()

        assertEquals(1, appVm.uiState.value.customModels.size)
        assertTrue(appVm.modelManagerViewModel.uiState.value.allChatModels.any { it.id == entry.id })

        appVm.selectCustomModel(entry.id)
        advanceUntilIdle()
        assertEquals(entry.id, appVm.uiState.value.preferences.selectedChatModelID)
        assertEquals(entry.id, appVm.resolvedChatModel().id)

        appVm.chatViewModel.sendMessage("Hello custom model")
        advanceUntilIdle()
        assertEquals(entry.id, runtime.loadedChatModelID())

        // 5. Delete cleanly and verify fallback to built-in model
        appVm.deleteCustomModel(entry.id)
        advanceUntilIdle()
        assertTrue(customManager.listCustomModels().isEmpty())
        assertFalse(customManager.localFileFor(entry).exists())
        assertEquals(ModelCatalog.qwen35_4B.id, appVm.uiState.value.preferences.selectedChatModelID)
    }

    @Test
    fun salkPackExportFileAndReimportRoundTripAndVoicePresets() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val runtime = MockSalkRuntime()
        val knowledgeStore = InMemoryKnowledgeStore()
        val knowledgeService = KnowledgeService(store = knowledgeStore)

        val appVm = AppViewModel(
            scope = scope,
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            knowledgeRuntime = knowledgeService,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(AppPreferences()),
        )

        // Voice pace & pause tolerance wiring
        appVm.setVoicePace(VoicePacePreset.BRISK)
        assertEquals(VoicePacePreset.BRISK, appVm.uiState.value.preferences.voicePace)
        assertEquals(1.15, appVm.uiState.value.preferences.ttsSpeed, 0.0001)

        appVm.setVoicePace(VoicePacePreset.RELAXED)
        assertEquals(0.88, appVm.uiState.value.preferences.ttsSpeed, 0.0001)

        appVm.setVoicePauseTolerance(VoicePauseTolerance.QUICK)
        assertEquals(750L, appVm.uiState.value.preferences.voicePauseTolerance.silenceMs)

        appVm.setVoicePauseTolerance(VoicePauseTolerance.PATIENT)
        assertEquals(1750L, appVm.uiState.value.preferences.voicePauseTolerance.silenceMs)

        // Knowledge Pack -> export `.salkpack` file -> decode -> re-import
        val imported = appVm.importKnowledgeText(
            title = "Trail Water Guide",
            rawText = "# Boiling\nBring clear water to a rolling boil for 1 minute.\n\n# Filtering\nUse a 0.1 micron filter.",
            sourceType = "md",
        )
        assertNotNull(imported)

        val cacheDir = tempFolder.newFolder("cache")
        val exportedFile = appVm.exportKnowledgePackFile(imported!!.id, cacheDir).getOrThrow()
        assertTrue(exportedFile.isFile)
        assertTrue(exportedFile.name.endsWith(".salkpack"))

        val decoded = SalkPackCodec.decode(exportedFile.readText(Charsets.UTF_8))
        assertEquals("Trail Water Guide", decoded.title)
        assertTrue(decoded.sections.size >= 2)
    }

    @Test
    fun phoneCheckAutoCalibratesBudgetsAndRespectsManualOverrides() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val runtime = MockSalkRuntime()

        val appVm = AppViewModel(
            scope = scope,
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            isNpuHardwareAvailable = true,
            physicalMemoryBytes = 12_000_000_000L,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(AppPreferences()),
        )

        // Fresh Phone Check auto-applies calibrated budgets (1536 / 2560 for 12 GB AI Chip)
        val result = appVm.runDeviceCheck(applyRecommendations = true)
        assertEquals(1536, result.recommendedReasoningBudget)
        assertEquals(2560, result.recommendedMaxResponseTokens)
        assertEquals(1536, appVm.uiState.value.preferences.reasoningBudget)
        assertEquals(2560, appVm.uiState.value.preferences.maxResponseTokens)
        assertFalse(appVm.uiState.value.preferences.hasUserCustomizedBudgets)

        // Manual override in Advanced sets hasUserCustomizedBudgets = true
        appVm.setCustomReasoningBudget(768)
        appVm.setCustomMaxResponseTokens(1536)
        assertTrue(appVm.uiState.value.preferences.hasUserCustomizedBudgets)
        assertEquals(768, appVm.uiState.value.preferences.reasoningBudget)
        assertEquals(1536, appVm.uiState.value.preferences.maxResponseTokens)

        // Subsequent Phone Check preserves manual overrides unless reset
        appVm.runDeviceCheck(applyRecommendations = true)
        assertEquals(768, appVm.uiState.value.preferences.reasoningBudget)
        assertEquals(1536, appVm.uiState.value.preferences.maxResponseTokens)
        assertTrue(appVm.uiState.value.preferences.hasUserCustomizedBudgets)

        // Reset restores Phone Check calibrated defaults cleanly
        appVm.resetBudgetsToPhoneCheckDefaults()
        assertFalse(appVm.uiState.value.preferences.hasUserCustomizedBudgets)
        assertEquals(1536, appVm.uiState.value.preferences.reasoningBudget)
        assertEquals(2560, appVm.uiState.value.preferences.maxResponseTokens)
    }

    @Test
    fun evalControllerCapturesPerCaseThermalEnergyTelemetryInSchemaV12() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val runtime = MockSalkRuntime()
        runtime.installModelImmediately(ModelCatalog.qwen35_4B)

        val evalsDir = tempFolder.newFolder("evals-v12")
        var sampleIndex = 0
        val controller = SalkEvalController(
            scope = scope,
            llmRuntime = runtime,
            downloadRuntime = runtime,
            evalsDir = evalsDir,
            preferencesProvider = { AppPreferences() },
            resolvedContextTokensProvider = { 8192 },
            backendDeviceProvider = { "Hexagon NPU (HTP)" },
            onRoutingOverride = { _, _ -> },
            physicalMemoryBytesProvider = { 12_000_000_000L },
            cases = SalkEvalSuite.defaultCases.take(3),
            workerDispatcher = dispatcher,
            kvCacheFormatProvider = { "NPU Q4_K_M (GenieX)" },
            telemetrySampler = {
                val step = sampleIndex++
                RawThermalSnapshot(
                    batteryPercent = 85 - step,
                    isCharging = false,
                    batteryTempC = 32.0 + step * 0.5,
                    powerWatts = 4.2 + step * 0.2,
                    chargeCounterUah = 4_000_000L - step * 5_000L,
                    voltageMv = 4000,
                    thermalState = if (step < 2) "NONE" else "LIGHT",
                )
            },
        )

        controller.startEval()
        advanceUntilIdle()

        val state = controller.uiState.value as EvalRunUiState.Completed
        assertEquals("1.2", state.report.schemaVersion)
        assertEquals("NPU Q4_K_M (GenieX)", state.report.environment.kvCacheFormat)
        val te = requireNotNull(state.report.thermalEnergy)
        assertEquals(3, te.samples.size)
        assertEquals(85, te.batteryStartPercent)
        assertEquals(false, te.isCharging)
        assertEquals("NONE", te.thermalStateStart)
        assertEquals("LIGHT", te.thermalStatePeak)
        assertNotNull(te.avgPowerWatts)
        assertNotNull(te.estimatedEnergyMwh)

        val jsonText = requireNotNull(controller.latestReportJson())
        val parsed = SalkEvalExporter.fromJson(jsonText)
        assertEquals("1.2", parsed.schemaVersion)
        assertEquals(3, parsed.thermalEnergy?.samples?.size)

        val mdText = requireNotNull(controller.latestReportMarkdown())
        assertTrue(mdText.contains("## Thermal, Power & Sustained Performance"))
    }

    @Test
    fun eightGbAntiCrashGuardDisablesVoicePreloadAndDetectsWorkerDisconnect() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val runtime = MockSalkRuntime()

        // 8 GB phone (~7.25 GiB usable) -> disables automatic TTS/STT startup preload, keeps LLM preload
        val appVm8Gb = AppViewModel(
            scope = scope,
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            isNpuHardwareAvailable = false,
            physicalMemoryBytes = 7_788_982_272L,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(AppPreferences()),
        )
        val res8Gb = appVm8Gb.runDeviceCheck(applyRecommendations = true)
        assertFalse(res8Gb.recommendedPreloadVoiceOnLaunch)
        assertFalse(appVm8Gb.uiState.value.preferences.preloadTTSOnLaunch)
        assertFalse(appVm8Gb.uiState.value.preferences.preloadSTTOnLaunch)
        assertTrue(appVm8Gb.uiState.value.preferences.preloadLLMOnLaunch)

        // 12 GB phone -> safe to preload LLM + TTS + STT together
        val appVm12Gb = AppViewModel(
            scope = scope,
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            isNpuHardwareAvailable = true,
            physicalMemoryBytes = 12_000_000_000L,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(AppPreferences()),
        )
        val res12Gb = appVm12Gb.runDeviceCheck(applyRecommendations = true)
        assertTrue(res12Gb.recommendedPreloadVoiceOnLaunch)
        assertTrue(appVm12Gb.uiState.value.preferences.preloadTTSOnLaunch)
        assertTrue(appVm12Gb.uiState.value.preferences.preloadSTTOnLaunch)
        assertTrue(appVm12Gb.uiState.value.preferences.preloadLLMOnLaunch)

        // Worker disconnect detection used by QvacLLMService reconnect retry
        assertTrue(QvacLLMService.isWorkerDisconnectedError(IllegalStateException("QVAC worker stopped. Return to the assistant and reconnect.")))
        assertTrue(QvacLLMService.isWorkerDisconnectedError(RuntimeException("IPC transport connection closed")))
        assertFalse(QvacLLMService.isWorkerDisconnectedError(IllegalArgumentException("TurboQuant not supported on OpenCL")))
    }
}
