package com.binarybears.salk.core.domain

import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.platform.randomUuidString

/**
 * Pure Kotlin Multiplatform pre-check validator for experimental third-party GGUF models.
 *
 * Shared across Android and iOS (`SalkShared.xcframework`) to guarantee identical URL
 * normalization, GGUF magic-header checks, quantization/parameter inference, and RAM/storage
 * fit verdicts BEFORE downloading or importing any bytes.
 */
object CustomModelValidator {

    const val GGUF_MAGIC_LENGTH: Int = 4

    /** Standard 4-byte ASCII magic header (`"GGUF"`: `0x47 0x47 0x55 0x46`). */
    val GGUF_MAGIC_BYTES: ByteArray = byteArrayOf(0x47, 0x47, 0x55, 0x46)

    private val quantRegex = Regex(
        pattern = "(?<![A-Za-z0-9])(IQ[1-4]_(?:XXS|XS|S|M|NL)|Q[2-8]_(?:K_(?:S|M|L|XL)|K|0|1)|BF16|F16|F32|FP16|FP32|MXFP4)(?![A-Za-z0-9])",
        option = RegexOption.IGNORE_CASE,
    )

    private val paramRegex = Regex(
        pattern = "(?<![A-Za-z0-9.])(\\d+(?:\\.\\d+)?[BM])(?![A-Za-z0-9])",
        option = RegexOption.IGNORE_CASE,
    )

    private val hfBlobRegex = Regex(
        pattern = "^(https://(?:www\\.)?huggingface\\.co/[^/\\s]+/[^/\\s]+)/blob/(.+)$",
        option = RegexOption.IGNORE_CASE,
    )

    private val unsafeSlugChars = Regex("[^A-Za-z0-9]+")

    /** Returns true when [bytes] starts with the 4-byte ASCII `"GGUF"` magic header. */
    fun isGgufMagicHeader(bytes: ByteArray): Boolean {
        if (bytes.size < GGUF_MAGIC_LENGTH) return false
        return bytes[0] == GGUF_MAGIC_BYTES[0] &&
            bytes[1] == GGUF_MAGIC_BYTES[1] &&
            bytes[2] == GGUF_MAGIC_BYTES[2] &&
            bytes[3] == GGUF_MAGIC_BYTES[3]
    }

    /** Byte-integer overload for frictionless Swift interop without `NSData` marshaling. */
    fun isGgufMagicHeader(b0: Int, b1: Int, b2: Int, b3: Int): Boolean =
        (b0 and 0xFF) == 0x47 &&
            (b1 and 0xFF) == 0x47 &&
            (b2 and 0xFF) == 0x55 &&
            (b3 and 0xFF) == 0x46

    /**
     * Validates and normalizes a custom model download URL.
     *
     * - Requires `https://` transport (rejects `http://`, `file://`, local paths, or blank input).
     * - Automatically converts Hugging Face `/blob/` page links to direct `/resolve/` links.
     */
    fun normalizeDownloadUrl(raw: String): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter an HTTPS link to a .gguf file."))
        }
        if (trimmed.contains(" ") || trimmed.contains("\n") || trimmed.contains("\r")) {
            return Result.failure(IllegalArgumentException("URL cannot contain spaces or line breaks."))
        }
        val lower = trimmed.lowercase()
        if (!lower.startsWith("https://")) {
            return Result.failure(
                IllegalArgumentException("Only secure https:// model links are allowed."),
            )
        }

        val afterScheme = trimmed.substring("https://".length)
        val slashIndex = afterScheme.indexOf('/')
        if (slashIndex <= 0) {
            return Result.failure(
                IllegalArgumentException("Enter a full https:// URL pointing to a .gguf file."),
            )
        }
        val host = afterScheme.substring(0, slashIndex)
        val path = afterScheme.substring(slashIndex)
        if (!host.contains('.') || path.length <= 1) {
            return Result.failure(
                IllegalArgumentException("Enter a valid https:// host and file path."),
            )
        }

        val hfMatch = hfBlobRegex.matchEntire(trimmed)
        val normalized = if (hfMatch != null) {
            "${hfMatch.groupValues[1]}/resolve/${hfMatch.groupValues[2]}"
        } else {
            trimmed
        }
        return Result.success(normalized)
    }

    /** Extracts a clean file name from a URL or file path, stripping query strings and fragments. */
    fun extractFileName(urlOrPath: String): String {
        val withoutQuery = urlOrPath
            .substringBefore('#')
            .substringBefore('?')
            .trimEnd('/', '\\')
        val rawName = withoutQuery
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()
        if (rawName.isEmpty()) return "custom-model.gguf"
        return decodeSimplePercentEncoding(rawName)
    }

    /** Infers the quantization tag (e.g. `Q4_K_M`, `Q8_0`, `IQ4_XS`) from [fileName]. */
    fun inferQuantization(fileName: String): String {
        val match = quantRegex.find(fileName) ?: return "GGUF"
        val normalized = match.groupValues[1].uppercase()
        return when (normalized) {
            "FP16" -> "F16"
            "FP32" -> "F32"
            else -> normalized
        }
    }

    /** Infers approximate parameter count (e.g. `4B`, `1.5B`, `500M`) from [fileName]. */
    fun inferParameterCount(fileName: String): String {
        val match = paramRegex.find(fileName) ?: return ""
        return match.groupValues[1].uppercase()
    }

    /** Generates a clean, readable display name from a `.gguf` file name. */
    fun suggestDisplayName(fileName: String): String {
        val base = extractFileName(fileName)
            .let { if (it.endsWith(".gguf", ignoreCase = true)) it.dropLast(5) else it }
            .trim()
        if (base.isEmpty()) return "Custom Model"

        // Strip trailing quantization suffix if present (e.g. "-Q4_K_M" or "_q8_0")
        val quantMatch = quantRegex.findAll(base).lastOrNull()
        val stripped = if (quantMatch != null && quantMatch.range.last >= base.length - 1) {
            base.substring(0, quantMatch.range.first).trimEnd('-', '_', '.', ' ')
        } else {
            base
        }
        val readable = (if (stripped.isNotBlank()) stripped else base)
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        return readable.take(48).ifEmpty { "Custom Model" }
    }

    /** Heuristic for whether a custom GGUF likely supports `<think>` reasoning tags. */
    fun likelySupportsThinking(displayName: String, fileName: String): Boolean {
        val combined = "$displayName $fileName".lowercase()
        return combined.contains("qwen3") ||
            combined.contains("qwen-3") ||
            combined.contains("qwen_3") ||
            combined.contains("deepseek-r1") ||
            combined.contains("deepseek_r1") ||
            combined.contains("thinking") ||
            combined.contains("reason")
    }

    /** Conservative estimate of active runtime RAM (weights + KV cache + compute buffers). */
    fun estimateActiveRamBytes(fileSizeBytes: Long): Long {
        if (fileSizeBytes <= 0L) return 512_000_000L
        return maxOf(256_000_000L, (fileSizeBytes.toDouble() * 1.25).toLong() + 350_000_000L)
    }

    /** Conservative minimum physical RAM recommendation for comfortable operation. */
    fun estimateMinimumRamBytes(fileSizeBytes: Long): Long {
        if (fileSizeBytes <= 0L) return 3_000_000_000L
        return maxOf(2_500_000_000L, (fileSizeBytes.toDouble() * 2.1).toLong() + 1_200_000_000L)
    }

    /** Generates a unique, safe model ID for a custom GGUF entry. */
    fun generateCustomModelId(displayName: String): String {
        val slug = unsafeSlugChars
            .replace(displayName.trim(), "_")
            .trim('_')
            .uppercase()
            .take(24)
            .ifEmpty { "MODEL" }
        val suffix = randomUuidString().replace("-", "").take(8).uppercase()
        return "CUSTOM_${slug}_$suffix"
    }

    /** Generates a filesystem-safe local `.gguf` filename inside the app's custom-models directory. */
    fun safeLocalFileName(modelId: String): String {
        val safe = unsafeSlugChars
            .replace(modelId.trim(), "-")
            .trim('-')
            .lowercase()
            .take(48)
            .ifEmpty { "custom-model" }
        return "$safe.gguf"
    }

    /**
     * Evaluates compatibility of a candidate GGUF file or URL against live device RAM & storage.
     *
     * Always run BEFORE downloading a remote URL or copying a local file.
     */
    fun evaluateCompatibility(
        fileName: String,
        fileSizeBytes: Long,
        hasGgufHeader: Boolean,
        physicalRamBytes: Long,
        availableRamBytes: Long,
        freeDiskBytes: Long,
        normalizedUrl: String? = null,
        isLocalImport: Boolean = false,
    ): CustomModelPrecheckResult {
        val cleanName = extractFileName(fileName)
        val suggestedName = suggestDisplayName(cleanName)
        val quant = inferQuantization(cleanName)
        val params = inferParameterCount(cleanName)
        val estimatedRam = estimateActiveRamBytes(fileSizeBytes)
        val requiredDisk = if (fileSizeBytes <= 0L) {
            0L
        } else if (isLocalImport) {
            (fileSizeBytes.toDouble() * 1.15).toLong() + 250_000_000L
        } else {
            MemoryBudgetGuard.requiredDiskSpaceBytes(fileSizeBytes)
        }

        val blocking = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (!hasGgufHeader) {
            blocking.add("Not a valid GGUF file (missing GGUF magic header).")
        }
        if (!cleanName.endsWith(".gguf", ignoreCase = true)) {
            if (hasGgufHeader) {
                warnings.add("Filename does not end in .gguf, though the GGUF header is valid.")
            } else {
                blocking.add("File does not have a .gguf extension.")
            }
        }
        if (fileSizeBytes <= 0L) {
            blocking.add("File size could not be verified or is empty.")
        } else if (fileSizeBytes < 1_000_000L) {
            warnings.add("File is unusually small (${ByteFormatting.formatBytes(fileSizeBytes)}) for a chat model.")
        }

        val freeDiskOk = if (freeDiskBytes > 0L && requiredDisk > 0L) {
            freeDiskBytes >= requiredDisk
        } else {
            true
        }
        if (!freeDiskOk) {
            blocking.add(
                "Not enough free storage (needs ${ByteFormatting.formatShort(requiredDisk)}, " +
                    "${ByteFormatting.formatShort(freeDiskBytes)} available).",
            )
        }

        val ramSummary = if (physicalRamBytes > 0L) {
            "~${ByteFormatting.formatShort(estimatedRam)} active RAM on ${ByteFormatting.formatShort(physicalRamBytes)} device"
        } else {
            "~${ByteFormatting.formatShort(estimatedRam)} estimated active RAM"
        }

        if (physicalRamBytes > 0L && fileSizeBytes > 0L) {
            val hardRamLimit = (physicalRamBytes.toDouble() * 0.78).toLong()
            val tightPhysicalLimit = (physicalRamBytes.toDouble() * 0.58).toLong()
            val tightAvailableLimit = if (availableRamBytes > 0L) {
                (availableRamBytes.toDouble() * 0.90).toLong()
            } else {
                Long.MAX_VALUE
            }

            if (estimatedRam > hardRamLimit) {
                blocking.add(
                    "Too large for this device's RAM (needs ~${ByteFormatting.formatShort(estimatedRam)}, " +
                        "device has ${ByteFormatting.formatShort(physicalRamBytes)} total).",
                )
            } else if (estimatedRam > tightPhysicalLimit || estimatedRam > tightAvailableLimit) {
                warnings.add(
                    "Memory will be tight (~${ByteFormatting.formatShort(estimatedRam)} needed). " +
                        "Generation may be slow or fall back to a smaller context window.",
                )
            }
        }

        if (quant == "F16" || quant == "BF16" || quant == "F32") {
            warnings.add("Unquantized $quant weights use much more RAM than Q4_K_M or Q8_0.")
        }

        val compatibility = when {
            blocking.isNotEmpty() -> CustomModelCompatibility.INCOMPATIBLE
            warnings.isNotEmpty() -> CustomModelCompatibility.TIGHT_WARNING
            else -> CustomModelCompatibility.COMPATIBLE
        }

        return CustomModelPrecheckResult(
            compatibility = compatibility,
            normalizedUrl = normalizedUrl,
            fileName = cleanName,
            suggestedName = suggestedName,
            quantization = quant,
            parameterEstimate = params,
            fileSizeBytes = fileSizeBytes,
            estimatedActiveRamBytes = estimatedRam,
            requiredFreeDiskBytes = requiredDisk,
            hasGgufHeader = hasGgufHeader,
            freeDiskOk = freeDiskOk,
            ramSummary = ramSummary,
            warnings = warnings,
            blockingReasons = blocking,
        )
    }

    private fun decodeSimplePercentEncoding(input: String): String {
        if (!input.contains('%')) return input
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '%' && i + 2 < input.length) {
                val hex = input.substring(i + 1, i + 3)
                val code = hex.toIntOrNull(16)
                if (code != null && code in 0x20..0x7E) {
                    out.append(code.toChar())
                    i += 3
                    continue
                }
            }
            out.append(ch)
            i += 1
        }
        return out.toString()
    }
}
