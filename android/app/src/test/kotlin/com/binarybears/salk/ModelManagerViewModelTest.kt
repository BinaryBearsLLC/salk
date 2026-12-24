package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.downloads.DownloadState
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.viewmodel.ModelManagerViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelManagerViewModelTest {

    private fun makeVM(
        runtime: MockSalkRuntime = MockSalkRuntime(downloadStepDelayMs = 5L, downloadSteps = 4),
    ): ModelManagerViewModel = ModelManagerViewModel(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        downloadRuntime = runtime,
        llmRuntime = runtime,
        sttRuntime = runtime,
        ttsRuntime = runtime,
    )

    @Test
    fun downloadCompletesAndAutoSelectsInstalledModel() = runBlocking {
        val runtime = MockSalkRuntime(downloadStepDelayMs = 2L, downloadSteps = 3)
        val vm = makeVM(runtime)
        vm.refresh()

        vm.startDownload(ModelCatalog.qwen35_2B)
        vm.waitForDownload(ModelCatalog.qwen35_2B.id)

        val state = vm.uiState.value
        assertTrue(state.isInstalled(ModelCatalog.qwen35_2B))
        assertEquals(ModelCatalog.qwen35_2B.id, state.activeChatModelID)
        assertTrue(state.pendingDownloadIDs.isEmpty())
    }

    @Test
    fun mobileDataPausesUntilUserAllowsMobileData() = runBlocking {
        val runtime = MockSalkRuntime(downloadStepDelayMs = 2L, downloadSteps = 3)
        val vm = makeVM(runtime)
        vm.refresh()
        vm.connectionChanged(isOffline = false, isOnMobileData = true)

        vm.requestDownloads(listOf(ModelCatalog.supertonic3Q8), allowMobileData = false)
        assertTrue(vm.uiState.value.isWaitingForWiFi)
        assertFalse(vm.uiState.value.isInstalled(ModelCatalog.supertonic3Q8))

        vm.requestDownloads(listOf(ModelCatalog.supertonic3Q8), allowMobileData = true)
        vm.waitForDownload(ModelCatalog.supertonic3Q8.id)

        assertTrue(vm.uiState.value.isInstalled(ModelCatalog.supertonic3Q8))
        assertFalse(vm.uiState.value.isWaitingForWiFi)
    }

    @Test
    fun insufficientDiskSpaceBlocksDownloadWithWarning() = runBlocking {
        val runtime = MockSalkRuntime(simulatedFreeDiskBytes = 100_000_000L)
        val vm = makeVM(runtime)
        vm.refresh()

        vm.startDownload(ModelCatalog.qwen35_4B)
        assertNotNull(vm.uiState.value.diskWarningMessage)
        assertTrue(vm.uiState.value.state(ModelCatalog.qwen35_4B) is DownloadState.Failed)
    }

    @Test
    fun pauseAndResumeCompleteDownload() = runBlocking {
        val runtime = MockSalkRuntime(downloadStepDelayMs = 25L, downloadSteps = 8)
        val vm = makeVM(runtime)
        vm.refresh()

        vm.startDownload(ModelCatalog.supertonic3Q4)
        delay(40L)
        vm.pauseDownload(ModelCatalog.supertonic3Q4)
        assertTrue(vm.uiState.value.state(ModelCatalog.supertonic3Q4).isPaused)

        vm.resumeDownload(ModelCatalog.supertonic3Q4)
        vm.waitForDownload(ModelCatalog.supertonic3Q4.id)
        assertTrue(vm.uiState.value.isInstalled(ModelCatalog.supertonic3Q4))
    }

    @Test
    fun deleteSelectedModelSwitchesToRemainingInstalledModel() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = listOf(ModelCatalog.qwen35_4B, ModelCatalog.qwen35_2B),
        )
        val vm = makeVM(runtime)
        vm.refresh()
        assertEquals(ModelCatalog.qwen35_4B.id, vm.uiState.value.activeChatModelID)

        vm.deleteModel(ModelCatalog.qwen35_4B)
        assertFalse(vm.uiState.value.isInstalled(ModelCatalog.qwen35_4B))
        assertEquals(ModelCatalog.qwen35_2B.id, vm.uiState.value.activeChatModelID)
    }
}
