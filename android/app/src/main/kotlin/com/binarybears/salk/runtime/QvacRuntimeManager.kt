package com.binarybears.salk.runtime

import android.content.Context
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.protocols.SalkRuntimeError
import io.tether.qvac.sdk.QvacClient
import io.tether.qvac.sdk.QvacCompletionCancelledException
import io.tether.qvac.sdk.QvacException
import io.tether.qvac.sdk.QvacFeatureException
import io.tether.qvac.sdk.QvacProgressEvent
import io.tether.qvac.sdk.QvacWorkerStartException
import io.tether.qvac.sdk.barekit.AndroidServiceTransport
import io.tether.qvac.sdk.barekit.QvacWorkerRemoteException
import io.tether.qvac.sdk.generated.ErrorCodes
import io.tether.qvac.sdk.generated.schema.CancelRequest
import io.tether.qvac.sdk.generated.schema.CancelRequestRequest
import io.tether.qvac.sdk.generated.schema.CleanupStorageRemoveModelRequest
import io.tether.qvac.sdk.generated.schema.CleanupStorageRemovePartialsRequest
import io.tether.qvac.sdk.generated.schema.CleanupStorageRequest
import io.tether.qvac.sdk.generated.schema.CleanupStorageResponse
import io.tether.qvac.sdk.generated.schema.DeleteCacheAutoRequest
import io.tether.qvac.sdk.generated.schema.DeleteCacheKvEntryRequest
import io.tether.qvac.sdk.generated.schema.DeleteCacheModelRequest
import io.tether.qvac.sdk.generated.schema.DeleteCacheRequest
import io.tether.qvac.sdk.generated.schema.DownloadAssetRequest
import io.tether.qvac.sdk.generated.schema.GetSystemResourcesResponse
import io.tether.qvac.sdk.generated.schema.StateResponseState
import io.tether.qvac.sdk.cancel
import io.tether.qvac.sdk.cleanupStorage
import io.tether.qvac.sdk.deleteCache
import io.tether.qvac.sdk.downloadAssetWithProgress
import io.tether.qvac.sdk.system
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.UnknownHostException

/**
 * Manages Salk's single isolated QVAC BareKit worker hosted in Android's private `:qvac_worker`
 * service process (`AndroidServiceTransport`).
 *
 * Isolating the native C++ inference addons in `:qvac_worker` keeps the Compose UI process
 * immune to native OOM/LMK kills and guarantees clean recovery if Android reclaims the worker.
 */
class QvacRuntimeManager(
    context: Context,
    override val homeDirectory: File = context.applicationContext.filesDir,
    override val checkpointDirectory: File = File(context.applicationContext.cacheDir, "qvac-checkpoints"),
    val openclCacheDirectory: File = File(context.applicationContext.cacheDir, "qvac-opencl-cache"),
    val vulkanCacheDirectory: File = File(context.applicationContext.cacheDir, "qvac-vulkan-cache"),
) : ModelFetching {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private var client: QvacClient? = null
    private var transport: AndroidServiceTransport? = null
    private var startupDeferred: CompletableDeferred<QvacClient>? = null
    private var paused = false
    private var isInBackground = false
    private val waiters = mutableListOf<CompletableDeferred<Unit>>()

    @Volatile
    private var lastErrorMessage: String? = null

    @Volatile
    private var onWorkerLostCallback: (suspend () -> Unit)? = null

    fun setOnWorkerLostCallback(callback: (suspend () -> Unit)?) {
        onWorkerLostCallback = callback
    }

    suspend fun startIfNeeded() {
        ensureClient()
    }

    suspend fun ensureClient(): QvacClient {
        while (true) {
            val gate = mutex.withLock {
                if (paused || isInBackground) {
                    CompletableDeferred<Unit>().also { waiters.add(it) }
                } else {
                    null
                }
            }
            if (gate != null) {
                gate.await()
                continue
            }

            val existingOrPending = mutex.withLock {
                client?.let { return@withLock Pair(it, null) }
                startupDeferred?.let { return@withLock Pair(null, it) }
                val deferred = CompletableDeferred<QvacClient>()
                startupDeferred = deferred
                Pair(null, deferred)
            }

            existingOrPending.first?.let { return it }
            val deferred = existingOrPending.second!!

            // Check if we are the starter or a joiner
            val isStarter = mutex.withLock { startupDeferred === deferred && client == null }
            if (!isStarter) {
                return deferred.await()
            }

            try {
                homeDirectory.mkdirs()
                checkpointDirectory.mkdirs()
                openclCacheDirectory.mkdirs()
                vulkanCacheDirectory.mkdirs()

                val newTransport = AndroidServiceTransport.connect(appContext)
                val newClient = QvacClient(newTransport)
                // Verify worker responds cleanly before publishing
                newClient.heartbeat()

                mutex.withLock {
                    transport = newTransport
                    client = newClient
                    startupDeferred = null
                    paused = false
                    lastErrorMessage = null
                }
                watchTransportLoss(newTransport, newClient)
                deferred.complete(newClient)
                return newClient
            } catch (error: Throwable) {
                mutex.withLock {
                    if (startupDeferred === deferred) startupDeferred = null
                }
                val mapped = QvacErrorMapper.map(error, QvacOperationContext.WorkerStartup)
                lastErrorMessage = mapped.message
                deferred.completeExceptionally(mapped)
                throw mapped
            }
        }
    }

    private fun watchTransportLoss(watchedTransport: AndroidServiceTransport, watchedClient: QvacClient) {
        scope.launch {
            runCatching { watchedTransport.lost.await() }
            val wasActive = mutex.withLock {
                if (client === watchedClient) {
                    client = null
                    transport = null
                    paused = false
                    true
                } else {
                    false
                }
            }
            if (wasActive) {
                onWorkerLostCallback?.invoke()
            }
        }
    }

    suspend fun currentClientIfRunning(): QvacClient? = mutex.withLock { client }
    suspend fun isRunning(): Boolean = mutex.withLock { client != null }
    suspend fun isPaused(): Boolean = mutex.withLock { paused }
    fun recentErrorMessage(): String? = lastErrorMessage
    fun recordError(message: String?) { lastErrorMessage = message }

    suspend fun pause() {
        val pending = mutex.withLock {
            isInBackground = true
            startupDeferred
        }
        runCatching { pending?.await() }
        suspendWorker()
    }

    /** Returns false if the worker had to be closed because it didn't wake up. */
    suspend fun resume(): Boolean {
        mutex.withLock { isInBackground = false }
        return wakeWorker()
    }

    override suspend fun reconnect() {
        val canReconnect = mutex.withLock { client != null && !isInBackground && !paused }
        if (!canReconnect) return
        suspendWorker()
        val stillForeground = mutex.withLock { !isInBackground }
        if (stillForeground) wakeWorker()
    }

    private suspend fun suspendWorker() {
        val activeClient = mutex.withLock {
            val c = client
            if (c == null || paused) return
            paused = true
            c
        }
        try {
            activeClient.system.pause()
        } catch (error: Throwable) {
            lastErrorMessage = QvacErrorMapper.map(error, QvacOperationContext.Inference).message
        }
    }

    private suspend fun wakeWorker(): Boolean {
        try {
            val activeClient = mutex.withLock {
                val c = client
                if (c == null || !paused) return true
                c
            }
            for (attempt in 1..2) {
                try {
                    activeClient.system.resume()
                    val shouldReSuspend = mutex.withLock {
                        paused = false
                        isInBackground
                    }
                    if (shouldReSuspend) suspendWorker()
                    return true
                } catch (error: Throwable) {
                    lastErrorMessage = QvacErrorMapper.map(error, QvacOperationContext.Inference).message
                    if (attempt == 1) delay(500L)
                }
            }
            close()
            return false
        } finally {
            releaseWaiters()
        }
    }

    private suspend fun releaseWaiters() {
        val toRelease = mutex.withLock {
            val copy = waiters.toList()
            waiters.clear()
            copy
        }
        toRelease.forEach { it.complete(Unit) }
    }

    suspend fun close() {
        val activeClient = mutex.withLock {
            startupDeferred?.cancel()
            startupDeferred = null
            paused = false
            val c = client
            client = null
            transport = null
            c
        }
        releaseWaiters()
        if (activeClient != null) {
            runCatching { activeClient.close() }
        }
    }

    suspend fun systemResources(includeUsageSnapshot: Boolean = false): GetSystemResourcesResponse {
        val activeClient = ensureClient()
        return try {
            activeClient.system.resources(includeUsageSnapshot = includeUsageSnapshot)
        } catch (error: Throwable) {
            throw QvacErrorMapper.map(error, QvacOperationContext.Inference)
        }
    }

    suspend fun workerState(): StateResponseState {
        val activeClient = ensureClient()
        return try {
            activeClient.system.state().state
        } catch (error: Throwable) {
            throw QvacErrorMapper.map(error, QvacOperationContext.Inference)
        }
    }

    suspend fun deleteCache(request: DeleteCacheRequest) {
        val activeClient = ensureClient()
        try {
            activeClient.deleteCache(request)
        } catch (error: Throwable) {
            throw QvacErrorMapper.map(error, QvacOperationContext.Storage)
        }
    }

    suspend fun cleanupStorage(request: CleanupStorageRequest): CleanupStorageResponse {
        val activeClient = ensureClient()
        return try {
            activeClient.cleanupStorage(request)
        } catch (error: Throwable) {
            throw QvacErrorMapper.map(error, QvacOperationContext.Storage)
        }
    }

    suspend fun cancel(requestId: String, clearCache: Boolean = false): Boolean {
        val activeClient = currentClientIfRunning() ?: return false
        return try {
            val response = activeClient.cancel(
                CancelRequest.Request(
                    CancelRequestRequest(requestId = requestId, clearCache = clearCache),
                ),
            )
            response.success && (response.cancelled ?: 0L) > 0L
        } catch (error: Throwable) {
            throw QvacErrorMapper.map(error, QvacOperationContext.Inference)
        }
    }

    // MARK: - ModelFetching

    override fun fetch(model: ModelDescriptor, requestID: String): Flow<ModelFetchEvent> = flow {
        val activeClient = ensureClient()
        val request = DownloadAssetRequest(
            assetSrc = model.src,
            withProgress = true,
            sha256Checksum = model.sha256Checksum.ifEmpty { null },
            requireSecureTransport = true,
            requestId = requestID,
        )
        activeClient.downloadAssetWithProgress(request).collect { event ->
            when (event) {
                is QvacProgressEvent.Progress -> {
                    val progress = event.value
                    val fileSet = progress.fileSetInfo
                    if (fileSet != null && fileSet.overallTotal > 0.0) {
                        emit(
                            ModelFetchEvent.Progress(
                                downloaded = fileSet.overallDownloaded.toLong(),
                                total = fileSet.overallTotal.toLong(),
                            ),
                        )
                    } else {
                        emit(
                            ModelFetchEvent.Progress(
                                downloaded = progress.downloaded.toLong(),
                                total = progress.total.toLong(),
                            ),
                        )
                    }
                }
                is QvacProgressEvent.Result -> {
                    val response = event.value
                    if (!response.success) {
                        throw SalkRuntimeError.DownloadFailed(
                            modelID = model.id,
                            reason = response.error ?: "The engine gave no reason.",
                        )
                    }
                    emit(ModelFetchEvent.Finished)
                }
            }
        }
    }.catch { error ->
        throw QvacErrorMapper.map(
            error,
            QvacOperationContext.Download(modelID = model.id, expectedChecksum = model.sha256Checksum),
        )
    }

    override suspend fun stopFetch(requestID: String, clearCache: Boolean) {
        runCatching { cancel(requestId = requestID, clearCache = clearCache) }
    }

    override suspend fun removeFiles(model: ModelDescriptor) {
        runCatching {
            deleteCache(DeleteCacheRequest.DeleteCacheModelRequest(DeleteCacheModelRequest(modelSrc = model.src)))
        }
        runCatching {
            cleanupStorage(
                CleanupStorageRequest.CleanupStorageRemoveModelRequest(
                    CleanupStorageRemoveModelRequest(model = model.modelId, force = true),
                ),
            )
        }
    }

    override suspend fun removeUnfinishedFiles() {
        if (!isRunning()) return
        runCatching {
            cleanupStorage(
                CleanupStorageRequest.CleanupStorageRemovePartialsRequest(
                    CleanupStorageRemovePartialsRequest(),
                ),
            )
        }
    }

    override suspend fun clearConversationCaches() {
        if (!isRunning()) return
        deleteCache(DeleteCacheRequest.DeleteCacheAutoRequest(DeleteCacheAutoRequest()))
    }

    suspend fun deleteKvEntry(conversationID: String, runtimeModelID: String?) {
        if (!isRunning()) return
        runCatching {
            deleteCache(
                DeleteCacheRequest.DeleteCacheKvEntryRequest(
                    DeleteCacheKvEntryRequest(
                        kvCacheKey = conversationID,
                        modelId = runtimeModelID,
                    ),
                ),
            )
        }
    }
}

sealed class QvacOperationContext {
    data object WorkerStartup : QvacOperationContext()
    data class ModelLoad(val modelID: String) : QvacOperationContext()
    data class Download(val modelID: String, val expectedChecksum: String) : QvacOperationContext()
    data object Inference : QvacOperationContext()
    data object Transcription : QvacOperationContext()
    data object Synthesis : QvacOperationContext()
    data object Storage : QvacOperationContext()
}

object QvacErrorMapper {
    fun map(error: Throwable, context: QvacOperationContext): SalkRuntimeError {
        if (error is SalkRuntimeError) return error
        if (error is CancellationException || error is QvacCompletionCancelledException) {
            return if (context is QvacOperationContext.Download) {
                SalkRuntimeError.DownloadCancelled(context.modelID)
            } else {
                SalkRuntimeError.Cancelled
            }
        }
        if (error is QvacException) return mapQvacException(error, context)
        if (error is QvacFeatureException) return fallback(error.message ?: "Feature error", context)
        if (error is QvacWorkerStartException) return fallback(error.message ?: "Worker start failed", context)
        if (error is QvacWorkerRemoteException) return fallback(error.message ?: "Worker stopped", context)
        if (error is UnknownHostException || error is ConnectException || error is SocketException) {
            if (context is QvacOperationContext.Download) return SalkRuntimeError.OfflineDownloadUnavailable
        }
        if (error is IOException && context is QvacOperationContext.Download) {
            val lowered = (error.message ?: "").lowercase()
            if ("offline" in lowered || "network" in lowered || "unreachable" in lowered) {
                return SalkRuntimeError.OfflineDownloadUnavailable
            }
        }
        return fallback(error.message ?: error.javaClass.simpleName, context)
    }

    private fun mapQvacException(error: QvacException, context: QvacOperationContext): SalkRuntimeError {
        val message = error.message
        return when (error.knownCode ?: error.code) {
            ErrorCodes.SERVER_CONTEXT_OVERFLOW -> SalkRuntimeError.ContextOverflow(0, 0)
            ErrorCodes.SERVER_DOWNLOAD_CANCELLED ->
                if (context is QvacOperationContext.Download) SalkRuntimeError.DownloadCancelled(context.modelID)
                else SalkRuntimeError.Cancelled
            ErrorCodes.SERVER_INFERENCE_CANCELLED -> SalkRuntimeError.Cancelled
            ErrorCodes.SERVER_CHECKSUM_VALIDATION_FAILED,
            ErrorCodes.SERVER_CHECKSUM_CONFLICT,
            ErrorCodes.SERVER_CHECKSUM_INVALID,
            -> if (context is QvacOperationContext.Download) {
                SalkRuntimeError.ChecksumMismatch(context.modelID, context.expectedChecksum, "mismatch")
            } else {
                fallback(message, context)
            }
            ErrorCodes.SERVER_PARTIAL_DOWNLOAD_OFFLINE -> SalkRuntimeError.OfflineDownloadUnavailable
            ErrorCodes.SERVER_MODEL_FIT_REFUSED,
            ErrorCodes.SERVER_MODEL_FIT_REJECTED,
            -> SalkRuntimeError.InsufficientMemory(message)
            ErrorCodes.SERVER_MODEL_NOT_FOUND,
            ErrorCodes.SERVER_MODEL_FILE_NOT_FOUND,
            ErrorCodes.SERVER_MODEL_FILE_NOT_FOUND_IN_DIR,
            -> if (context is QvacOperationContext.ModelLoad) {
                SalkRuntimeError.ModelNotInstalled(context.modelID)
            } else {
                fallback(message, context)
            }
            ErrorCodes.SERVER_MODEL_LOAD_FAILED ->
                if (context is QvacOperationContext.ModelLoad) {
                    SalkRuntimeError.ModelLoadFailed(context.modelID, message)
                } else {
                    fallback(message, context)
                }
            ErrorCodes.SERVER_HTTP_ERROR,
            ErrorCodes.SERVER_REGISTRY_DOWNLOAD_FAILED,
            ErrorCodes.SERVER_HYPERDRIVE_DOWNLOAD_FAILED,
            -> if (context is QvacOperationContext.Download) {
                val lowered = message.lowercase()
                if ("offline" in lowered || "network" in lowered || "enotfound" in lowered || "eai_again" in lowered) {
                    SalkRuntimeError.OfflineDownloadUnavailable
                } else {
                    SalkRuntimeError.DownloadFailed(context.modelID, message)
                }
            } else {
                fallback(message, context)
            }
            else -> fallback(message, context)
        }
    }

    private fun fallback(message: String, context: QvacOperationContext): SalkRuntimeError = when (context) {
        is QvacOperationContext.WorkerStartup ->
            SalkRuntimeError.InferenceFailed("Local AI worker failed to start: $message")
        is QvacOperationContext.ModelLoad ->
            SalkRuntimeError.ModelLoadFailed(context.modelID, message)
        is QvacOperationContext.Download -> {
            val lowered = message.lowercase()
            if ("offline" in lowered || "not connected" in lowered || "network is unreachable" in lowered) {
                SalkRuntimeError.OfflineDownloadUnavailable
            } else {
                SalkRuntimeError.DownloadFailed(context.modelID, message)
            }
        }
        is QvacOperationContext.Inference -> SalkRuntimeError.InferenceFailed(message)
        is QvacOperationContext.Transcription -> SalkRuntimeError.TranscriptionFailed(message)
        is QvacOperationContext.Synthesis -> SalkRuntimeError.SynthesisFailed(message)
        is QvacOperationContext.Storage -> SalkRuntimeError.InferenceFailed("Local storage operation failed: $message")
    }
}
