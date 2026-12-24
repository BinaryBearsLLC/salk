package com.binarybears.salk.core.downloads

import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.protocols.InstalledModelRecord
import com.binarybears.salk.core.protocols.ModelDownloadProgress
import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest
import kotlin.math.roundToInt

/** Lifecycle state for an individual on-device model asset download. */
@Serializable
sealed class DownloadState {
    @Serializable
    data object NotInstalled : DownloadState()

    @Serializable
    data object Queued : DownloadState()

    @Serializable
    data class Downloading(
        override val bytesDownloaded: Long,
        override val totalBytes: Long,
        val speedBytesPerSecond: Double,
    ) : DownloadState()

    @Serializable
    data class Paused(
        override val bytesDownloaded: Long,
        override val totalBytes: Long,
    ) : DownloadState()

    @Serializable
    data class Verifying(
        override val totalBytes: Long,
    ) : DownloadState() {
        override val bytesDownloaded: Long get() = totalBytes
    }

    @Serializable
    data class Installed(
        val sizeBytes: Long,
        val sha256Verified: Boolean,
        val installedAtEpochMs: Long,
    ) : DownloadState() {
        override val bytesDownloaded: Long get() = sizeBytes
        override val totalBytes: Long get() = sizeBytes
    }

    @Serializable
    data class Failed(
        val message: String,
        val resumableBytes: Long,
        override val totalBytes: Long,
    ) : DownloadState() {
        override val bytesDownloaded: Long get() = resumableBytes
    }

    val isInstalled: Boolean get() = this is Installed

    val isActive: Boolean
        get() = this is Queued || this is Downloading || this is Verifying

    val isPaused: Boolean get() = this is Paused

    val canStart: Boolean get() = this is NotInstalled || this is Failed

    val canPause: Boolean get() = this is Queued || this is Downloading

    val canResume: Boolean
        get() = when (this) {
            is Paused -> true
            is Failed -> resumableBytes > 0L
            else -> false
        }

    val canCancel: Boolean get() = this is Queued || this is Downloading || this is Paused

    val canDelete: Boolean get() = isInstalled

    open val bytesDownloaded: Long get() = 0L

    open val totalBytes: Long get() = 0L

    val fractionCompleted: Double
        get() = when (this) {
            is NotInstalled, is Queued -> 0.0
            is Downloading -> if (totalBytes > 0L) (bytesDownloaded.toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0) else 0.0
            is Paused -> if (totalBytes > 0L) (bytesDownloaded.toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0) else 0.0
            is Failed -> if (totalBytes > 0L) (resumableBytes.toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0) else 0.0
            is Verifying, is Installed -> 1.0
        }

    val percentCompleted: Int get() = (fractionCompleted * 100.0).roundToInt()

    val bytesPerSecond: Double?
        get() = (this as? Downloading)?.speedBytesPerSecond?.takeIf { it > 0.0 }

    val formattedSpeed: String?
        get() = bytesPerSecond?.let { ByteFormatting.formatRate(it) }

    val estimatedSecondsRemaining: Double?
        get() {
            val d = this as? Downloading ?: return null
            if (d.speedBytesPerSecond <= 0.0 || d.totalBytes <= d.bytesDownloaded) return null
            return (d.totalBytes - d.bytesDownloaded).toDouble() / d.speedBytesPerSecond
        }

    val formattedETA: String?
        get() = estimatedSecondsRemaining?.let { DownloadFormatting.formatETA(it) }

    val formattedProgressSummary: String
        get() = when (this) {
            is NotInstalled -> "Not Downloaded"
            is Queued -> "Queued…"
            is Downloading -> {
                val bytesPart = if (totalBytes > 0L) {
                    "${ByteFormatting.formatBytes(bytesDownloaded)} / ${ByteFormatting.formatBytes(totalBytes)}"
                } else {
                    ByteFormatting.formatBytes(bytesDownloaded)
                }
                if (speedBytesPerSecond > 0.0) {
                    val speedPart = ByteFormatting.formatRate(speedBytesPerSecond)
                    val eta = formattedETA
                    if (eta != null) "$bytesPart · $speedPart · $eta" else "$bytesPart · $speedPart"
                } else {
                    bytesPart
                }
            }
            is Paused -> if (totalBytes > 0L) {
                "Paused · ${ByteFormatting.formatBytes(bytesDownloaded)} / ${ByteFormatting.formatBytes(totalBytes)} ($percentCompleted%)"
            } else {
                "Paused"
            }
            is Verifying -> "Verifying SHA-256…"
            is Installed -> {
                val badge = if (sha256Verified) "SHA-256 Verified" else "Installed"
                "${ByteFormatting.formatBytes(sizeBytes)} · $badge"
            }
            is Failed -> message
        }
}

/** Events driving [DownloadStateMachine]. */
sealed class DownloadEvent {
    data class Enqueue(val totalBytes: Long) : DownloadEvent()
    data class Progress(val progress: ModelDownloadProgress) : DownloadEvent()
    data object Pause : DownloadEvent()
    data class Resume(val totalBytes: Long) : DownloadEvent()
    data class BeginVerification(val totalBytes: Long) : DownloadEvent()
    data class Complete(
        val sizeBytes: Long,
        val sha256Verified: Boolean,
        val installedAtEpochMs: Long = System.currentTimeMillis(),
    ) : DownloadEvent()
    data class Fail(val message: String) : DownloadEvent()
    data class Cancel(val clearPartialData: Boolean) : DownloadEvent()
    data object Delete : DownloadEvent()
    data class HydrateInstalled(val record: InstalledModelRecord) : DownloadEvent()
}

/** Pure, deterministic state machine managing model download lifecycles across the catalog. */
data class DownloadStateMachine(
    val states: Map<String, DownloadState> = emptyMap(),
) {
    fun state(modelID: String): DownloadState = states[modelID] ?: DownloadState.NotInstalled

    fun apply(event: DownloadEvent, modelID: String): Pair<DownloadStateMachine, DownloadState> {
        val current = state(modelID)
        val next = reduce(current, event)
        return copy(states = states + (modelID to next)) to next
    }

    fun syncInstalledRecords(records: Map<String, InstalledModelRecord>): DownloadStateMachine {
        val updated = states.toMutableMap()
        for ((modelID, record) in records) {
            val current = updated[modelID] ?: DownloadState.NotInstalled
            if (!current.isActive) {
                updated[modelID] = DownloadState.Installed(
                    sizeBytes = record.installedSizeBytes,
                    sha256Verified = record.sha256Verified,
                    installedAtEpochMs = record.installedAtEpochMs,
                )
            }
        }
        for ((modelID, current) in updated.toList()) {
            if (current.isInstalled && records[modelID] == null) {
                updated[modelID] = DownloadState.NotInstalled
            }
        }
        return copy(states = updated)
    }

    companion object {
        fun reduce(state: DownloadState, event: DownloadEvent): DownloadState = when (event) {
            is DownloadEvent.Enqueue -> when (state) {
                is DownloadState.Installed -> state
                is DownloadState.Paused -> DownloadState.Downloading(
                    bytesDownloaded = state.bytesDownloaded,
                    totalBytes = maxOf(state.totalBytes, event.totalBytes),
                    speedBytesPerSecond = 0.0,
                )
                is DownloadState.Failed if state.resumableBytes > 0L -> DownloadState.Downloading(
                    bytesDownloaded = state.resumableBytes,
                    totalBytes = maxOf(state.totalBytes, event.totalBytes),
                    speedBytesPerSecond = 0.0,
                )
                else -> DownloadState.Queued
            }

            is DownloadEvent.Progress -> {
                val p = event.progress
                if (p.isVerifying) {
                    DownloadState.Verifying(totalBytes = maxOf(p.totalBytes, p.bytesDownloaded))
                } else {
                    DownloadState.Downloading(
                        bytesDownloaded = p.bytesDownloaded,
                        totalBytes = p.totalBytes,
                        speedBytesPerSecond = p.bytesPerSecond,
                    )
                }
            }

            is DownloadEvent.Pause -> when (state) {
                is DownloadState.Queued -> DownloadState.Paused(0L, 0L)
                is DownloadState.Downloading -> DownloadState.Paused(state.bytesDownloaded, state.totalBytes)
                else -> state
            }

            is DownloadEvent.Resume -> when (state) {
                is DownloadState.Paused -> DownloadState.Downloading(
                    bytesDownloaded = state.bytesDownloaded,
                    totalBytes = maxOf(state.totalBytes, event.totalBytes),
                    speedBytesPerSecond = 0.0,
                )
                is DownloadState.Failed -> DownloadState.Downloading(
                    bytesDownloaded = state.resumableBytes,
                    totalBytes = maxOf(state.totalBytes, event.totalBytes),
                    speedBytesPerSecond = 0.0,
                )
                is DownloadState.NotInstalled -> DownloadState.Queued
                else -> state
            }

            is DownloadEvent.BeginVerification -> DownloadState.Verifying(
                totalBytes = maxOf(event.totalBytes, state.totalBytes),
            )

            is DownloadEvent.Complete -> DownloadState.Installed(
                sizeBytes = maxOf(0L, event.sizeBytes),
                sha256Verified = event.sha256Verified,
                installedAtEpochMs = event.installedAtEpochMs,
            )

            is DownloadEvent.Fail -> {
                val (resumable, total) = when (state) {
                    is DownloadState.Downloading -> state.bytesDownloaded to state.totalBytes
                    is DownloadState.Paused -> state.bytesDownloaded to state.totalBytes
                    is DownloadState.Verifying -> 0L to state.totalBytes
                    is DownloadState.Failed -> state.resumableBytes to state.totalBytes
                    else -> 0L to 0L
                }
                DownloadState.Failed(
                    message = event.message,
                    resumableBytes = resumable,
                    totalBytes = total,
                )
            }

            is DownloadEvent.Cancel -> {
                if (event.clearPartialData) {
                    DownloadState.NotInstalled
                } else {
                    when (state) {
                        is DownloadState.Downloading if state.bytesDownloaded > 0L ->
                            DownloadState.Paused(state.bytesDownloaded, state.totalBytes)
                        is DownloadState.Paused -> state
                        else -> DownloadState.NotInstalled
                    }
                }
            }

            is DownloadEvent.Delete -> DownloadState.NotInstalled

            is DownloadEvent.HydrateInstalled -> DownloadState.Installed(
                sizeBytes = event.record.installedSizeBytes,
                sha256Verified = event.record.sha256Verified,
                installedAtEpochMs = event.record.installedAtEpochMs,
            )
        }
    }
}

/** Exponential moving-average throughput estimator for smooth download speed and ETA readouts. */
class DownloadSpeedEstimator(smoothingFactor: Double = 0.3) {
    private val alpha: Double = smoothingFactor.coerceIn(0.05, 1.0)
    private var lastBytes: Long? = null
    private var lastTimestampSeconds: Double? = null
    var smoothedBytesPerSecond: Double = 0.0
        private set

    fun record(bytesDownloaded: Long, timestampSeconds: Double): Double {
        val prevBytes = lastBytes
        val prevTime = lastTimestampSeconds
        lastBytes = bytesDownloaded
        lastTimestampSeconds = timestampSeconds

        if (prevBytes == null || prevTime == null) return smoothedBytesPerSecond
        val dt = timestampSeconds - prevTime
        val dBytes = bytesDownloaded - prevBytes
        if (dt <= 0.001 || dBytes < 0L) return smoothedBytesPerSecond

        val instantRate = dBytes.toDouble() / dt
        smoothedBytesPerSecond = if (smoothedBytesPerSecond <= 0.0) {
            instantRate
        } else {
            alpha * instantRate + (1.0 - alpha) * smoothedBytesPerSecond
        }
        return smoothedBytesPerSecond
    }

    fun reset() {
        lastBytes = null
        lastTimestampSeconds = null
        smoothedBytesPerSecond = 0.0
    }
}

/** Deterministic ETA formatting helpers for download progress views. */
object DownloadFormatting {
    fun formatETA(seconds: Double): String {
        if (!seconds.isFinite() || seconds < 0.0) return "Calculating…"
        val total = seconds.roundToInt()
        if (total < 60) return "${maxOf(1, total)}s left"
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val secs = total % 60
        if (hours > 0) return "${hours}h ${minutes}m left"
        if (secs == 0) return "${minutes}m left"
        return "${minutes}m ${secs}s left"
    }
}

/** Pure local SHA-256 verification helper using JVM MessageDigest. */
object Sha256Verifier {
    fun isValidSha256Hex(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.length != 64) return false
        return trimmed.all { c ->
            c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
        }
    }

    fun hexDigest(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.toHexString()
    }

    fun hexDigest(file: File, chunkSize: Int = 1_048_576): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(maxOf(4_096, chunkSize))
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHexString()
    }

    fun verify(data: ByteArray, expectedHex: String): Boolean {
        val normalized = expectedHex.trim().lowercase()
        if (!isValidSha256Hex(normalized)) return false
        return hexDigest(data) == normalized
    }

    fun verify(file: File, expectedHex: String): Boolean {
        val normalized = expectedHex.trim().lowercase()
        if (!isValidSha256Hex(normalized)) return false
        return hexDigest(file) == normalized
    }

    private fun ByteArray.toHexString(): String {
        val hexChars = "0123456789abcdef"
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(hexChars[v ushr 4])
            sb.append(hexChars[v and 0x0F])
        }
        return sb.toString()
    }
}
