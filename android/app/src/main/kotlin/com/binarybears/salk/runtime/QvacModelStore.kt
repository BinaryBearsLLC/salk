package com.binarybears.salk.runtime

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.downloads.DownloadSpeedEstimator
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.protocols.InstalledModelManifest
import com.binarybears.salk.core.protocols.InstalledModelRecord
import com.binarybears.salk.core.protocols.ModelDownloadProgress
import com.binarybears.salk.core.protocols.ModelDownloadRuntime
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.core.protocols.StorageSummary
import io.tether.qvac.sdk.qvacRequestId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

sealed class ModelFetchEvent {
    data class Progress(val downloaded: Long, val total: Long) : ModelFetchEvent()
    data object Finished : ModelFetchEvent()
}

/** What downloads need from the engine. */
interface ModelFetching {
    val homeDirectory: File
    val checkpointDirectory: File

    fun fetch(model: ModelDescriptor, requestID: String): Flow<ModelFetchEvent>
    suspend fun stopFetch(requestID: String, clearCache: Boolean)
    suspend fun reconnect()
    suspend fun removeFiles(model: ModelDescriptor)
    suspend fun removeUnfinishedFiles()
    suspend fun clearConversationCaches()
}

/**
 * Downloads models, pauses and carries on, deletes them, and knows which ones are really on this phone.
 *
 * A model counts as installed only while its files are on the disk with their exact sizes.
 * The list saved in `salk-installed-models.json` only adds details, and is corrected whenever
 * it disagrees with the disk.
 */
class QvacModelStore(
    private val engine: ModelFetching,
    private val memoryObserver: DeviceMemoryObserver,
    private val stallTimeoutMs: Long = 40_000L,
    private val catalog: List<ModelDescriptor> = ModelCatalog.all,
    private val customModelsProvider: () -> List<ModelDescriptor> = { emptyList() },
    private val onDeleteCustomModel: (suspend (String) -> Boolean)? = null,
) : ModelDownloadRuntime {

    private data class ActiveDownload(
        val token: String = UUID.randomUUID().toString(),
        var requestID: String? = null,
        var lastBytes: Long = -1L,
        var lastMovedNano: Long = System.nanoTime(),
        var isVerifying: Boolean = false,
    )

    private enum class FetchResult { FINISHED, STALLED }

    private val mutex = Mutex()
    private val disk = ModelFiles(engine.homeDirectory)
    private val manifestFile = File(engine.homeDirectory, "salk-installed-models.json")
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val records: MutableMap<String, InstalledModelRecord> = loadManifest().toMutableMap()
    private val downloads: MutableMap<String, ActiveDownload> = HashMap()
    private val partialModelIDs: MutableSet<String> = HashSet()

    @Volatile
    private var beforeDeleteHandler: (suspend (ModelDescriptor) -> Unit)? = null

    fun setBeforeDeleteHandler(handler: (suspend (ModelDescriptor) -> Unit)?) {
        beforeDeleteHandler = handler
    }

    override suspend fun installedModels(): Map<String, InstalledModelRecord> = mutex.withLock {
        checkDiskLocked()
        records.toMap()
    }

    override suspend fun isInstalled(modelID: String): Boolean = mutex.withLock {
        checkDiskLocked()
        records.containsKey(modelID)
    }

    private fun checkDiskLocked() {
        val before = records.toMap()
        val catalogIds = catalog.mapTo(HashSet()) { it.id }
        for (model in catalog) {
            val existing = records[model.id]
            if (existing != null && !disk.hold(existing, model)) {
                records.remove(model.id)
            }
            if (records[model.id] == null && downloads[model.id] == null) {
                val files = disk.completeFiles(model)
                if (files != null) {
                    records[model.id] = buildRecord(model, files)
                }
            }
        }
        val customModels = customModelsProvider()
        val activeCustomIds = customModels.mapTo(HashSet()) { it.id }
        for (model in customModels) {
            val localFile = model.customLocalPath?.let(::File)
            if (localFile != null && localFile.isFile && localFile.length() > 0L) {
                val size = localFile.length()
                val existing = records[model.id]
                if (existing == null || existing.installedSizeBytes != size) {
                    records[model.id] = InstalledModelRecord(
                        modelID = model.id,
                        installedSizeBytes = size,
                        sha256Verified = false,
                        installedAtEpochMs = existing?.installedAtEpochMs ?: System.currentTimeMillis(),
                        files = mapOf(localFile.name to size),
                    )
                }
            } else {
                records.remove(model.id)
            }
        }
        val staleIds = records.keys.filter { it !in catalogIds && it !in activeCustomIds }
        for (stale in staleIds) {
            records.remove(stale)
        }
        if (records != before) saveManifestLocked()
    }

    private fun buildRecord(model: ModelDescriptor, files: Map<String, Long>): InstalledModelRecord =
        InstalledModelRecord(
            modelID = model.id,
            installedSizeBytes = files.values.sum(),
            sha256Verified = model.sha256Checksum.isNotEmpty(),
            installedAtEpochMs = System.currentTimeMillis(),
            files = files,
        )

    override fun download(model: ModelDescriptor): Flow<ModelDownloadProgress> = channelFlow {
        val room = MemoryBudgetGuard.assessDiskSpace(model, memoryObserver.currentFreeDiskBytes())
        if (!room.hasSufficientSpace && disk.completeFiles(model) == null) {
            throw SalkRuntimeError.InsufficientDiskSpace(room.requiredFreeBytes, room.availableFreeBytes)
        }

        val (download, olderRequestID) = mutex.withLock {
            val older = downloads[model.id]?.requestID
            val next = ActiveDownload()
            downloads[model.id] = next
            partialModelIDs.add(model.id)
            next to older
        }
        if (olderRequestID != null) {
            engine.stopFetch(olderRequestID, clearCache = false)
        }

        try {
            runDownload(model, download.token) { progress -> send(progress) }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (downloads[model.id]?.token == download.token) {
                        downloads.remove(model.id)
                    }
                }
            }
        }
    }

    private suspend fun runDownload(
        model: ModelDescriptor,
        token: String,
        emitProgress: suspend (ModelDownloadProgress) -> Unit,
    ) {
        var reconnections = 0
        while (true) {
            checkIsCurrent(model.id, token)
            val alreadyComplete = disk.completeFiles(model)
            if (alreadyComplete != null) {
                install(model, alreadyComplete)
                return
            }

            var problem: Throwable? = null
            try {
                if (fetchOnce(model, token, emitProgress) == FetchResult.FINISHED) {
                    val found = disk.files(model)
                    if (found != null) {
                        install(model, found)
                        return
                    }
                }
            } catch (error: SalkRuntimeError) {
                checkIsCurrent(model.id, token)
                when (error) {
                    is SalkRuntimeError.DownloadFailed,
                    is SalkRuntimeError.DownloadCancelled,
                    is SalkRuntimeError.Cancelled,
                    -> problem = error
                    else -> throw error
                }
            }

            checkIsCurrent(model.id, token)
            reconnections += 1
            if (reconnections > MAX_RECONNECTIONS) {
                if (problem is SalkRuntimeError.DownloadFailed) throw problem
                throw SalkRuntimeError.DownloadFailed(
                    modelID = model.id,
                    reason = "Nothing is arriving. Check the connection.",
                )
            }
            engine.reconnect()
        }
    }

    private suspend fun fetchOnce(
        model: ModelDescriptor,
        token: String,
        emitProgress: suspend (ModelDownloadProgress) -> Unit,
    ): FetchResult {
        val requestID = qvacRequestId()
        mutex.withLock {
            downloads[model.id]?.let {
                if (it.token == token) {
                    it.requestID = requestID
                    it.lastMovedNano = System.nanoTime()
                    it.isVerifying = false
                }
            }
        }
        try {
            val result = coroutineScope {
                val followJob = async {
                    followEvents(model, requestID, token, emitProgress)
                }
                val stallJob = async {
                    waitForStall(model.id, token)
                }
                val winner = select<FetchResult> {
                    followJob.onAwait { it }
                    stallJob.onAwait { it }
                }
                followJob.cancel()
                stallJob.cancel()
                winner
            }
            if (result != FetchResult.FINISHED) {
                stopRequest(requestID)
            }
            return result
        } catch (error: Throwable) {
            stopRequest(requestID)
            throw error
        }
    }

    private suspend fun followEvents(
        model: ModelDescriptor,
        requestID: String,
        token: String,
        emitProgress: suspend (ModelDownloadProgress) -> Unit,
    ): FetchResult {
        val speed = DownloadSpeedEstimator()
        var lastReportSec = 0.0
        var finished = false
        engine.fetch(model, requestID).collect { event ->
            checkIsCurrent(model.id, token)
            when (event) {
                is ModelFetchEvent.Finished -> {
                    finished = true
                }
                is ModelFetchEvent.Progress -> {
                    val downloaded = event.downloaded
                    val engineTotal = event.total
                    val isVerifying = engineTotal > 0L && downloaded >= engineTotal
                    mutex.withLock {
                        downloads[model.id]?.let { dl ->
                            if (dl.token == token) {
                                if (downloaded != dl.lastBytes) {
                                    dl.lastBytes = downloaded
                                    dl.lastMovedNano = System.nanoTime()
                                }
                                dl.isVerifying = isVerifying
                            }
                        }
                    }
                    val nowSec = System.nanoTime() / 1_000_000_000.0
                    if (isVerifying || nowSec - lastReportSec >= 0.2) {
                        lastReportSec = nowSec
                        val total = maxOf(model.downloadSize, engineTotal)
                        val clamped = minOf(downloaded, total)
                        emitProgress(
                            ModelDownloadProgress(
                                modelID = model.id,
                                bytesDownloaded = clamped,
                                totalBytes = total,
                                fractionCompleted = clamped.toDouble() / maxOf(1L, total).toDouble(),
                                bytesPerSecond = speed.record(downloaded, nowSec),
                                isVerifying = isVerifying,
                            ),
                        )
                    }
                }
            }
        }
        return if (finished) FetchResult.FINISHED else FetchResult.STALLED
    }

    private suspend fun waitForStall(modelID: String, token: String): FetchResult {
        val stepMs = maxOf(100L, stallTimeoutMs / 8L)
        while (true) {
            delay(stepMs)
            checkIsCurrent(modelID, token)
            val snapshot = mutex.withLock { downloads[modelID] } ?: throw CancellationException("Download ended")
            val limitMs = if (snapshot.isVerifying) stallTimeoutMs * 5L else stallTimeoutMs
            val elapsedMs = (System.nanoTime() - snapshot.lastMovedNano) / 1_000_000L
            if (elapsedMs > limitMs) return FetchResult.STALLED
        }
    }

    private suspend fun checkIsCurrent(modelID: String, token: String) {
        val current = mutex.withLock { downloads[modelID]?.token == token }
        if (!current) throw CancellationException("Superseded download")
    }

    private suspend fun stopRequest(requestID: String) {
        withContext(NonCancellable) {
            engine.stopFetch(requestID, clearCache = false)
        }
    }

    private suspend fun install(model: ModelDescriptor, files: Map<String, Long>) = mutex.withLock {
        records[model.id] = buildRecord(model, files)
        partialModelIDs.remove(model.id)
        saveManifestLocked()
    }

    override suspend fun pauseDownload(modelID: String) {
        val requestID = mutex.withLock { downloads.remove(modelID)?.requestID }
        if (requestID != null) {
            engine.stopFetch(requestID, clearCache = false)
        }
    }

    override suspend fun cancelDownload(modelID: String, clearPartialData: Boolean) {
        val requestID = mutex.withLock { downloads.remove(modelID)?.requestID }
        if (requestID != null) {
            engine.stopFetch(requestID, clearCache = clearPartialData)
        }
        if (clearPartialData) {
            val shouldCleanup = mutex.withLock {
                partialModelIDs.remove(modelID)
                partialModelIDs.isEmpty()
            }
            if (shouldCleanup) engine.removeUnfinishedFiles()
        }
    }

    override suspend fun deleteModel(model: ModelDescriptor) {
        beforeDeleteHandler?.invoke(model)
        cancelDownload(model.id, clearPartialData = true)

        if (model.isCustom) {
            val deleted = onDeleteCustomModel?.invoke(model.id) ?: run {
                val file = model.customLocalPath?.let(::File)
                file == null || !file.exists() || file.delete()
            }
            if (!deleted && model.customLocalPath?.let(::File)?.exists() == true) {
                throw SalkRuntimeError.DeletionFailed(model.id)
            }
            mutex.withLock {
                records.remove(model.id)
                saveManifestLocked()
            }
            return
        }

        if (disk.containAnything(model)) {
            engine.removeFiles(model)
            if (disk.containAnything(model)) disk.remove(model)
            if (disk.containAnything(model)) {
                throw SalkRuntimeError.DeletionFailed(model.id)
            }
        }
        mutex.withLock {
            records.remove(model.id)
            saveManifestLocked()
        }
    }

    override suspend fun clearCaches() {
        engine.clearConversationCaches()
        val shouldCleanup = mutex.withLock { partialModelIDs.isEmpty() }
        if (shouldCleanup) engine.removeUnfinishedFiles()
        clearDirectoryContents(engine.checkpointDirectory)
    }

    override suspend fun storageSummary(): StorageSummary = mutex.withLock {
        checkDiskLocked()
        val perModel = records.mapValues { it.value.installedSizeBytes }
        StorageSummary(
            modelsBytes = perModel.values.sum(),
            kvCacheBytes = directorySizeBytes(engine.checkpointDirectory),
            freeDiskBytes = memoryObserver.currentFreeDiskBytes(),
            perModelBytes = perModel,
        )
    }

    private fun clearDirectoryContents(dir: File) {
        dir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun saveManifestLocked() {
        runCatching {
            manifestFile.parentFile?.mkdirs()
            val encoded = json.encodeToString(
                InstalledModelManifest.serializer(),
                InstalledModelManifest(records = records.toMap()),
            )
            val tmp = File(manifestFile.parentFile, "${manifestFile.name}.tmp")
            tmp.writeText(encoded)
            if (!tmp.renameTo(manifestFile)) {
                manifestFile.writeText(encoded)
                tmp.delete()
            }
        }
    }

    private fun loadManifest(): Map<String, InstalledModelRecord> {
        if (!manifestFile.isFile) return emptyMap()
        return runCatching {
            json.decodeFromString<InstalledModelManifest>(manifestFile.readText()).records
        }.getOrDefault(emptyMap())
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists() || !dir.isDirectory) return 0L
        var total = 0L
        dir.walkTopDown().forEach { file ->
            if (file.isFile) total += file.length()
        }
        return total
    }

    companion object {
        private const val MAX_RECONNECTIONS = 3
    }
}
