package com.binarybears.salk.runtime

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.CustomModelCompatibility
import com.binarybears.salk.core.domain.CustomModelEntry
import com.binarybears.salk.core.domain.CustomModelPrecheckResult
import com.binarybears.salk.core.domain.CustomModelRegistryCodec
import com.binarybears.salk.core.domain.CustomModelValidator
import com.binarybears.salk.core.downloads.DownloadSpeedEstimator
import com.binarybears.salk.core.protocols.ModelDownloadProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Manages user-added experimental third-party `.gguf` chat models strictly on-device.
 *
 * Stores weights under `<filesDir>/models/custom/<id>.gguf` and metadata in
 * `<filesDir>/models/custom/custom_models.json`. Every remote URL or local SAF file MUST pass
 * [CustomModelValidator] magic-header (`GGUF`), storage, and RAM pre-checks BEFORE downloading
 * or copying bytes.
 */
class CustomModelManager(
    private val context: Context? = null,
    private val baseDir: File = requireNotNull(context?.applicationContext?.filesDir) {
        "Either context or baseDir must be provided"
    },
    private val memoryObserver: DeviceMemoryObserver? = null,
    private val physicalRamProvider: () -> Long = {
        memoryObserver?.currentPhysicalMemoryBytes() ?: DEFAULT_PHYSICAL_RAM_BYTES
    },
    private val availableRamProvider: () -> Long = {
        memoryObserver?.currentAvailableMemoryBytes() ?: DEFAULT_AVAILABLE_RAM_BYTES
    },
    private val freeDiskProvider: () -> Long = {
        memoryObserver?.currentFreeDiskBytes() ?: runCatching { baseDir.usableSpace }.getOrDefault(0L)
    },
) {
    private val mutex = Mutex()
    private val customDir = File(baseDir, "models/custom")
    private val registryFile = File(customDir, REGISTRY_FILENAME)

    fun customModelsDirectory(): File = customDir

    fun localFileFor(entry: CustomModelEntry): File = File(customDir, entry.localFileName)

    /** Returns all registered custom models whose `.gguf` files still exist on disk. */
    fun listCustomModels(): List<CustomModelEntry> {
        val stored = loadRegistryUnlocked()
        val live = stored.filter { entry ->
            val file = localFileFor(entry)
            file.isFile && file.length() > 0L
        }
        if (live.size != stored.size) {
            saveRegistryUnlocked(live)
        }
        return live
    }

    /** Returns live [ModelDescriptor] views for all installed experimental custom GGUF models. */
    fun customModelDescriptors(): List<ModelDescriptor> =
        listCustomModels().map { entry ->
            entry.toModelDescriptor(localFileFor(entry).absolutePath)
        }

    /** Looks up a single custom [ModelDescriptor] by model ID. */
    fun descriptorFor(modelId: String): ModelDescriptor? =
        listCustomModels()
            .firstOrNull { it.id == modelId }
            ?.let { it.toModelDescriptor(localFileFor(it).absolutePath) }

    /**
     * Pre-checks a remote HTTPS `.gguf` URL via `HEAD` + `Range: bytes=0-3` BEFORE downloading.
     * Verifies HTTPS transport, GGUF magic header, file size, free storage, and device RAM fit.
     */
    suspend fun precheckCustomModelUrl(rawUrl: String): CustomModelPrecheckResult = withContext(Dispatchers.IO) {
        val normalizedResult = CustomModelValidator.normalizeDownloadUrl(rawUrl)
        if (normalizedResult.isFailure) {
            val error = normalizedResult.exceptionOrNull()?.message ?: "Enter a valid https:// GGUF link."
            return@withContext rejectedPrecheck(
                fileName = CustomModelValidator.extractFileName(rawUrl),
                reason = error,
            )
        }
        val normalizedUrl = normalizedResult.getOrThrow()
        val fallbackFileName = CustomModelValidator.extractFileName(normalizedUrl)

        var contentLength = -1L
        var detectedName = fallbackFileName

        // Step 1: Lightweight HEAD probe for Content-Length and Content-Disposition filename.
        runCatching {
            val headConn = openHttpsFollowingRedirects(normalizedUrl, method = "HEAD")
            try {
                val code = headConn.responseCode
                if (code in 200..299) {
                    val len = headConn.contentLengthLong
                    if (len > 0L) contentLength = len
                    parseContentDispositionFileName(headConn.getHeaderField("Content-Disposition"))?.let {
                        detectedName = it
                    }
                    headConn.url?.toString()?.let { finalUrl ->
                        val fromFinal = CustomModelValidator.extractFileName(finalUrl)
                        if (fromFinal.endsWith(".gguf", ignoreCase = true)) {
                            detectedName = fromFinal
                        }
                    }
                }
            } finally {
                headConn.disconnect()
            }
        }

        // Step 2: Range GET (first 4 bytes) to verify the GGUF magic header BEFORE downloading.
        val headerBytes: ByteArray
        try {
            val rangeConn = openHttpsFollowingRedirects(
                normalizedUrl,
                method = "GET",
                extraHeaders = mapOf("Range" to "bytes=0-3"),
            )
            try {
                val code = rangeConn.responseCode
                if (code !in 200..299) {
                    return@withContext rejectedPrecheck(
                        fileName = detectedName,
                        normalizedUrl = normalizedUrl,
                        reason = "Server returned HTTP $code. Check that the link is public and direct.",
                    )
                }
                if (contentLength <= 0L) {
                    parseTotalSizeFromContentRange(rangeConn.getHeaderField("Content-Range"))?.let {
                        contentLength = it
                    }
                }
                if (contentLength <= 0L && code == 200 && rangeConn.contentLengthLong > 0L) {
                    contentLength = rangeConn.contentLengthLong
                }
                parseContentDispositionFileName(rangeConn.getHeaderField("Content-Disposition"))?.let {
                    detectedName = it
                }

                val buf = ByteArray(CustomModelValidator.GGUF_MAGIC_LENGTH)
                var readTotal = 0
                rangeConn.inputStream.use { input ->
                    while (readTotal < buf.size) {
                        val n = input.read(buf, readTotal, buf.size - readTotal)
                        if (n <= 0) break
                        readTotal += n
                    }
                }
                headerBytes = buf.copyOf(readTotal)
            } finally {
                rangeConn.disconnect()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return@withContext rejectedPrecheck(
                fileName = detectedName,
                normalizedUrl = normalizedUrl,
                reason = "Couldn't reach model link: ${error.message ?: "network error"}.",
            )
        }

        val hasGgufHeader = CustomModelValidator.isGgufMagicHeader(headerBytes)
        CustomModelValidator.evaluateCompatibility(
            fileName = detectedName,
            fileSizeBytes = maxOf(0L, contentLength),
            hasGgufHeader = hasGgufHeader,
            physicalRamBytes = physicalRamProvider(),
            availableRamBytes = availableRamProvider(),
            freeDiskBytes = freeDiskProvider(),
            normalizedUrl = normalizedUrl,
            isLocalImport = false,
        )
    }

    /**
     * Pre-checks a local Android SAF [Uri] by inspecting its display name, size, and first 4 bytes
     * (`GGUF` magic header) BEFORE copying it into app storage.
     */
    suspend fun precheckCustomModelLocalFile(uri: Uri): CustomModelPrecheckResult = withContext(Dispatchers.IO) {
        val resolver = context?.applicationContext?.contentResolver
            ?: return@withContext rejectedPrecheck("custom-model.gguf", reason = "Local file access is unavailable.")

        var fileName = CustomModelValidator.extractFileName(uri.lastPathSegment ?: uri.toString())
        var fileSize = -1L

        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) {
                            cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { fileName = it }
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            fileSize = cursor.getLong(sizeIdx)
                        }
                    }
                }
        }

        if (fileSize <= 0L) {
            runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length > 0L) fileSize = afd.length
                }
            }
        }

        val headerBytes = try {
            resolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(CustomModelValidator.GGUF_MAGIC_LENGTH)
                var readTotal = 0
                while (readTotal < buf.size) {
                    val n = input.read(buf, readTotal, buf.size - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                buf.copyOf(readTotal)
            } ?: ByteArray(0)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return@withContext rejectedPrecheck(
                fileName = fileName,
                reason = "Couldn't read selected file: ${error.message ?: "permission denied"}.",
            )
        }

        CustomModelValidator.evaluateCompatibility(
            fileName = fileName,
            fileSizeBytes = maxOf(0L, fileSize),
            hasGgufHeader = CustomModelValidator.isGgufMagicHeader(headerBytes),
            physicalRamBytes = physicalRamProvider(),
            availableRamBytes = availableRamProvider(),
            freeDiskBytes = freeDiskProvider(),
            normalizedUrl = null,
            isLocalImport = true,
        )
    }

    /** Pre-checks a local [File] directly (useful for CLI tooling and JVM unit tests). */
    fun precheckLocalJavaFile(file: File): CustomModelPrecheckResult {
        if (!file.isFile) {
            return rejectedPrecheck(file.name, reason = "Selected file does not exist.")
        }
        val header = readFirstFourBytes(file)
        return CustomModelValidator.evaluateCompatibility(
            fileName = file.name,
            fileSizeBytes = file.length(),
            hasGgufHeader = CustomModelValidator.isGgufMagicHeader(header),
            physicalRamBytes = physicalRamProvider(),
            availableRamBytes = availableRamProvider(),
            freeDiskBytes = freeDiskProvider(),
            normalizedUrl = null,
            isLocalImport = true,
        )
    }

    /**
     * Streams a pre-checked remote `.gguf` model to local app storage, re-verifies the `GGUF`
     * magic header, atomically moves it into place, and registers it in `custom_models.json`.
     */
    fun downloadCustomModel(
        precheck: CustomModelPrecheckResult,
        customDisplayName: String? = null,
    ): Flow<ModelDownloadProgress> = channelFlow {
        require(precheck.isAllowedToInstall) {
            precheck.blockingReasons.firstOrNull() ?: "This model failed compatibility pre-checks."
        }
        val url = requireNotNull(precheck.normalizedUrl?.takeIf { it.isNotBlank() }) {
            "Missing verified download URL."
        }

        val displayName = customDisplayName?.trim()?.takeIf { it.isNotEmpty() } ?: precheck.suggestedName
        val modelId = CustomModelValidator.generateCustomModelId(displayName)
        val localFileName = CustomModelValidator.safeLocalFileName(modelId)

        customDir.mkdirs()
        val finalFile = File(customDir, localFileName)
        val partFile = File(customDir, "$localFileName.part")

        var conn: HttpURLConnection? = null
        try {
            conn = openHttpsFollowingRedirects(url, method = "GET")
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Download failed with HTTP $code.")
            }
            val totalBytes = maxOf(precheck.fileSizeBytes, conn.contentLengthLong).coerceAtLeast(1L)
            val speed = DownloadSpeedEstimator()
            var downloaded = 0L
            var lastEmitNano = 0L
            val buffer = ByteArray(64 * 1024)

            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val nowNano = System.nanoTime()
                        if (nowNano - lastEmitNano >= 180_000_000L) {
                            lastEmitNano = nowNano
                            val effectiveTotal = maxOf(totalBytes, downloaded)
                            send(
                                ModelDownloadProgress(
                                    modelID = modelId,
                                    bytesDownloaded = downloaded,
                                    totalBytes = effectiveTotal,
                                    fractionCompleted = (downloaded.toDouble() / effectiveTotal.toDouble()).coerceIn(0.0, 0.99),
                                    bytesPerSecond = speed.record(downloaded, nowNano / 1_000_000_000.0),
                                    isVerifying = false,
                                ),
                            )
                        }
                    }
                    output.fd.sync()
                }
            }

            send(
                ModelDownloadProgress(
                    modelID = modelId,
                    bytesDownloaded = downloaded,
                    totalBytes = maxOf(totalBytes, downloaded),
                    fractionCompleted = 1.0,
                    bytesPerSecond = 0.0,
                    isVerifying = true,
                ),
            )

            val header = readFirstFourBytes(partFile)
            if (!CustomModelValidator.isGgufMagicHeader(header)) {
                partFile.delete()
                throw IOException("Downloaded file does not have a valid GGUF header.")
            }

            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }

            val entry = CustomModelEntry(
                id = modelId,
                displayName = displayName,
                localFileName = localFileName,
                sourceUrl = url,
                fileSizeBytes = finalFile.length(),
                quantization = precheck.quantization,
                parameterEstimate = precheck.parameterEstimate,
            )
            registerEntry(entry)
        } catch (error: Throwable) {
            partFile.delete()
            throw error
        } finally {
            conn?.disconnect()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Copies a pre-checked local `.gguf` SAF [Uri] into app storage, re-verifies the `GGUF`
     * header, and registers the new [CustomModelEntry].
     */
    suspend fun importCustomModelLocalFile(
        uri: Uri,
        customDisplayName: String? = null,
    ): CustomModelEntry = withContext(Dispatchers.IO) {
        val precheck = precheckCustomModelLocalFile(uri)
        require(precheck.isAllowedToInstall) {
            precheck.blockingReasons.firstOrNull() ?: "Selected file failed GGUF compatibility checks."
        }
        val resolver = requireNotNull(context?.applicationContext?.contentResolver) {
            "Local file import requires Android Context."
        }

        val displayName = customDisplayName?.trim()?.takeIf { it.isNotEmpty() } ?: precheck.suggestedName
        val modelId = CustomModelValidator.generateCustomModelId(displayName)
        val localFileName = CustomModelValidator.safeLocalFileName(modelId)

        customDir.mkdirs()
        val finalFile = File(customDir, localFileName)
        val partFile = File(customDir, "$localFileName.part")

        try {
            val input = resolver.openInputStream(uri)
                ?: throw IOException("Couldn't open selected GGUF file.")
            input.use { src ->
                FileOutputStream(partFile).use { dst ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = src.read(buffer)
                        if (read <= 0) break
                        dst.write(buffer, 0, read)
                    }
                    dst.fd.sync()
                }
            }

            val header = readFirstFourBytes(partFile)
            if (!CustomModelValidator.isGgufMagicHeader(header)) {
                partFile.delete()
                throw IOException("Selected file does not have a valid GGUF header.")
            }

            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }

            val entry = CustomModelEntry(
                id = modelId,
                displayName = displayName,
                localFileName = localFileName,
                sourceUrl = null,
                fileSizeBytes = finalFile.length(),
                quantization = precheck.quantization,
                parameterEstimate = precheck.parameterEstimate,
            )
            registerEntry(entry)
            entry
        } catch (error: Throwable) {
            partFile.delete()
            throw error
        }
    }

    /** Copies and registers a local Java [File] after running full GGUF pre-checks. */
    suspend fun importLocalJavaFile(
        sourceFile: File,
        customDisplayName: String? = null,
    ): CustomModelEntry = withContext(Dispatchers.IO) {
        val precheck = precheckLocalJavaFile(sourceFile)
        require(precheck.isAllowedToInstall) {
            precheck.blockingReasons.firstOrNull() ?: "Selected file failed GGUF compatibility checks."
        }
        val displayName = customDisplayName?.trim()?.takeIf { it.isNotEmpty() } ?: precheck.suggestedName
        val modelId = CustomModelValidator.generateCustomModelId(displayName)
        val localFileName = CustomModelValidator.safeLocalFileName(modelId)

        customDir.mkdirs()
        val finalFile = File(customDir, localFileName)
        sourceFile.copyTo(finalFile, overwrite = true)

        val entry = CustomModelEntry(
            id = modelId,
            displayName = displayName,
            localFileName = localFileName,
            sourceUrl = null,
            fileSizeBytes = finalFile.length(),
            quantization = precheck.quantization,
            parameterEstimate = precheck.parameterEstimate,
        )
        registerEntry(entry)
        entry
    }

    /** Deletes a custom model's local `.gguf` file and removes its entry from `custom_models.json`. */
    suspend fun deleteCustomModel(modelId: String): Boolean = mutex.withLock {
        val current = loadRegistryUnlocked()
        val target = current.firstOrNull { it.id == modelId } ?: return@withLock false
        val file = localFileFor(target)
        val part = File(customDir, "${target.localFileName}.part")
        if (file.exists()) file.delete()
        if (part.exists()) part.delete()
        saveRegistryUnlocked(current.filterNot { it.id == modelId })
        true
    }

    private suspend fun registerEntry(entry: CustomModelEntry) = mutex.withLock {
        val current = loadRegistryUnlocked().filterNot { it.id == entry.id }
        saveRegistryUnlocked(listOf(entry) + current)
    }

    private fun loadRegistryUnlocked(): List<CustomModelEntry> {
        if (!registryFile.isFile) return emptyList()
        return runCatching {
            CustomModelRegistryCodec.decode(registryFile.readText(Charsets.UTF_8))
        }.getOrDefault(emptyList())
    }

    private fun saveRegistryUnlocked(entries: List<CustomModelEntry>) {
        runCatching {
            customDir.mkdirs()
            val encoded = CustomModelRegistryCodec.encode(entries)
            val tmp = File(customDir, "$REGISTRY_FILENAME.tmp")
            tmp.writeText(encoded, Charsets.UTF_8)
            if (!tmp.renameTo(registryFile)) {
                registryFile.writeText(encoded, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun readFirstFourBytes(file: File): ByteArray = runCatching {
        FileInputStream(file).use { input ->
            val buf = ByteArray(CustomModelValidator.GGUF_MAGIC_LENGTH)
            var readTotal = 0
            while (readTotal < buf.size) {
                val n = input.read(buf, readTotal, buf.size - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            buf.copyOf(readTotal)
        }
    }.getOrDefault(ByteArray(0))

    private fun openHttpsFollowingRedirects(
        initialUrl: String,
        method: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) {
            require(currentUrl.lowercase().startsWith("https://")) {
                "Redirected to non-HTTPS URL; blocked for security."
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "Salk-Android/1.0")
                for ((k, v) in extraHeaders) {
                    setRequestProperty(k, v)
                }
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Redirect response missing Location header.")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IOException("Too many redirects while contacting model server.")
    }

    private fun rejectedPrecheck(
        fileName: String,
        normalizedUrl: String? = null,
        reason: String,
    ): CustomModelPrecheckResult = CustomModelPrecheckResult(
        compatibility = CustomModelCompatibility.INCOMPATIBLE,
        normalizedUrl = normalizedUrl,
        fileName = fileName,
        suggestedName = CustomModelValidator.suggestDisplayName(fileName),
        quantization = CustomModelValidator.inferQuantization(fileName),
        parameterEstimate = CustomModelValidator.inferParameterCount(fileName),
        fileSizeBytes = 0L,
        estimatedActiveRamBytes = 0L,
        requiredFreeDiskBytes = 0L,
        hasGgufHeader = false,
        freeDiskOk = true,
        ramSummary = "Unable to verify model memory fit",
        warnings = emptyList(),
        blockingReasons = listOf(reason),
    )

    companion object {
        private const val REGISTRY_FILENAME = "custom_models.json"
        private const val MAX_REDIRECTS = 5
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 25_000
        private const val DEFAULT_PHYSICAL_RAM_BYTES = 8_589_934_592L
        private const val DEFAULT_AVAILABLE_RAM_BYTES = 4_000_000_000L

        internal fun parseTotalSizeFromContentRange(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val totalPart = header.substringAfter('/', "").trim()
            return totalPart.toLongOrNull()?.takeIf { it > 0L }
        }

        internal fun parseContentDispositionFileName(header: String?): String? {
            if (header.isNullOrBlank()) return null
            val match = Regex("""filename\*?=(?:UTF-8''|")?([^";\r\n]+)""", RegexOption.IGNORE_CASE)
                .find(header)
                ?: return null
            return match.groupValues[1].trim().trim('"').takeIf { it.isNotEmpty() }
        }
    }
}
