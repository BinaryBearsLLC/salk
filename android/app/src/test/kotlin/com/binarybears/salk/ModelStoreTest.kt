package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.runtime.DeviceMemoryObserver
import com.binarybears.salk.runtime.ModelFetchEvent
import com.binarybears.salk.runtime.ModelFetching
import com.binarybears.salk.runtime.ModelFiles
import com.binarybears.salk.runtime.QvacModelStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class ModelStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeMemoryObserver(
        private val freeDisk: Long,
        dir: File,
    ) : DeviceMemoryObserver(context = null, storageProbeDir = dir) {
        override fun currentFreeDiskBytes(): Long = freeDisk
    }

    private class FakeModelFetcher(
        override val homeDirectory: File,
        override val checkpointDirectory: File,
        private val behavior: suspend (attempt: Int, model: ModelDescriptor, emit: suspend (ModelFetchEvent) -> Unit) -> Unit,
    ) : ModelFetching {
        var attempts = 0
        var reconnectCount = 0
        var stoppedRequests = mutableListOf<String>()
        var removedModels = mutableListOf<String>()
        var removedPartialsCount = 0
        var clearedConversationCachesCount = 0

        override fun fetch(model: ModelDescriptor, requestID: String): Flow<ModelFetchEvent> = flow {
            val currentAttempt = ++attempts
            behavior(currentAttempt, model) { emit(it) }
        }

        override suspend fun stopFetch(requestID: String, clearCache: Boolean) {
            stoppedRequests.add(requestID)
        }

        override suspend fun reconnect() {
            reconnectCount += 1
        }

        override suspend fun removeFiles(model: ModelDescriptor) {
            removedModels.add(model.id)
        }

        override suspend fun removeUnfinishedFiles() {
            removedPartialsCount += 1
        }

        override suspend fun clearConversationCaches() {
            clearedConversationCachesCount += 1
        }
    }

    private fun writeSizedFile(file: File, size: Long) {
        file.parentFile?.mkdirs()
        RandomAccessFile(file, "rw").use { it.setLength(size) }
    }

    @Test
    fun modelFilesDiscoversExactSizedFileAndRejectsTruncatedFile() {
        val home = tempFolder.newFolder("home")
        val model = ModelCatalog.supertonic3Q4.copy(expectedSize = 4096L, companionSize = 0L)
        val scanner = ModelFiles(home)

        val partial = File(home, "models/${model.modelId}")
        writeSizedFile(partial, 1024L)
        assertNull(scanner.files(model))
        assertTrue(scanner.containAnything(model))

        writeSizedFile(partial, 4096L)
        val found = scanner.completeFiles(model)
        assertNotNull(found)
        assertEquals(4096L, found!!.values.sum())

        scanner.remove(model)
        assertFalse(scanner.containAnything(model))
    }

    @Test
    fun stalledDownloadReconnectsAndCompletes() = runBlocking {
        val home = tempFolder.newFolder("home_stall")
        val checkpoints = tempFolder.newFolder("checkpoints")
        val smallModel = ModelCatalog.supertonic3Q4.copy(expectedSize = 2048L, companionSize = 0L)

        val fetcher = FakeModelFetcher(home, checkpoints) { attempt, model, emit ->
            if (attempt == 1) {
                emit(ModelFetchEvent.Progress(512L, 2048L))
                // Stall until watchdog fires
                delay(5_000L)
            } else {
                emit(ModelFetchEvent.Progress(1024L, 2048L))
                writeSizedFile(File(home, "models/${model.modelId}"), 2048L)
                emit(ModelFetchEvent.Progress(2048L, 2048L))
                emit(ModelFetchEvent.Finished)
            }
        }

        val store = QvacModelStore(
            engine = fetcher,
            memoryObserver = FakeMemoryObserver(10_000_000_000L, home),
            stallTimeoutMs = 120L,
            catalog = listOf(smallModel),
        )

        store.download(smallModel).collect()

        assertEquals(2, fetcher.attempts)
        assertEquals(1, fetcher.reconnectCount)
        assertTrue(fetcher.stoppedRequests.isNotEmpty())
        assertTrue(store.isInstalled(smallModel.id))
    }

    @Test
    fun repeatedDownloadFailuresThrowAfterMaxReconnections() = runBlocking {
        val home = tempFolder.newFolder("home_fail")
        val checkpoints = tempFolder.newFolder("checkpoints_fail")
        val smallModel = ModelCatalog.supertonic3Q4.copy(expectedSize = 2048L, companionSize = 0L)

        val fetcher = FakeModelFetcher(home, checkpoints) { _, model, _ ->
            throw SalkRuntimeError.DownloadFailed(model.id, "socket reset")
        }

        val store = QvacModelStore(
            engine = fetcher,
            memoryObserver = FakeMemoryObserver(10_000_000_000L, home),
            stallTimeoutMs = 200L,
        )

        var caught: Throwable? = null
        try {
            store.download(smallModel).collect()
        } catch (t: Throwable) {
            caught = t
        }

        assertTrue(caught is SalkRuntimeError.DownloadFailed)
        assertEquals(4, fetcher.attempts) // 1 initial + 3 reconnect retries
        assertEquals(3, fetcher.reconnectCount)
    }
}
