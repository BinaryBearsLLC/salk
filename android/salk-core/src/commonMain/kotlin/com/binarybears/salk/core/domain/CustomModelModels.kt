package com.binarybears.salk.core.domain

import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.catalog.ModelCategory
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.platform.currentTimeEpochMs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Persistent registry record for a user-added experimental custom GGUF chat model.
 *
 * Stores only relative [localFileName] (never host paths) so the registry JSON stays portable
 * and privacy-safe across Android and iOS app sandboxes.
 */
@Serializable
data class CustomModelEntry(
    val id: String,
    val displayName: String,
    val localFileName: String,
    val sourceUrl: String? = null,
    val fileSizeBytes: Long,
    val quantization: String = "GGUF",
    val parameterEstimate: String = "",
    val addedAtEpochMs: Long = currentTimeEpochMs(),
) {
    val formattedSize: String get() = ByteFormatting.formatShort(fileSizeBytes)

    /** Builds a runtime [ModelDescriptor] pointing to [localAbsolutePath] on device. */
    fun toModelDescriptor(localAbsolutePath: String): ModelDescriptor {
        val cleanQuant = quantization.ifBlank { "GGUF" }
        val activeRam = CustomModelValidator.estimateActiveRamBytes(fileSizeBytes)
        val minRam = CustomModelValidator.estimateMinimumRamBytes(fileSizeBytes)
        return ModelDescriptor(
            id = id,
            qvacConstantName = id,
            modelId = localFileName,
            src = localAbsolutePath,
            registryPath = localFileName,
            registrySource = "custom",
            expectedSize = fileSizeBytes,
            companionSize = 0L,
            sha256Checksum = "",
            addon = "llm",
            engine = "llamacpp-completion",
            quantization = cleanQuant.lowercase(),
            parameterCount = parameterEstimate,
            category = ModelCategory.CHAT,
            displayName = displayName,
            shortName = displayName,
            tagline = "Experimental custom GGUF",
            summary = "User-imported third-party GGUF model. Memory fit and tool calling may vary.",
            isDefault = false,
            isRecommendedFor8GB = fileSizeBytes <= 3_200_000_000L,
            minimumRecommendedRAMBytes = minRam,
            estimatedActiveRAMBytes = activeRam,
            supportsHardwareAccel = true,
            supportsThinking = CustomModelValidator.likelySupportsThinking(displayName, localFileName),
            supportsStreamingVoice = false,
            isCustom = true,
            customLocalPath = localAbsolutePath,
            customSourceUrl = sourceUrl,
        )
    }
}

/** Versioned on-disk container for user-installed experimental custom GGUF models. */
@Serializable
data class CustomModelRegistry(
    val version: Int = CURRENT_VERSION,
    val models: List<CustomModelEntry> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION: Int = 1
    }
}

/** Compatibility verdict computed BEFORE downloading or importing any custom GGUF model. */
@Serializable
enum class CustomModelCompatibility {
    COMPATIBLE,
    TIGHT_WARNING,
    INCOMPATIBLE,
}

/** Detailed pre-download / pre-import compatibility report for a custom GGUF file or URL. */
@Serializable
data class CustomModelPrecheckResult(
    val compatibility: CustomModelCompatibility,
    val normalizedUrl: String? = null,
    val fileName: String,
    val suggestedName: String,
    val quantization: String,
    val parameterEstimate: String,
    val fileSizeBytes: Long,
    val estimatedActiveRamBytes: Long,
    val requiredFreeDiskBytes: Long,
    val hasGgufHeader: Boolean,
    val freeDiskOk: Boolean,
    val ramSummary: String,
    val warnings: List<String> = emptyList(),
    val blockingReasons: List<String> = emptyList(),
) {
    val isAllowedToInstall: Boolean
        get() = compatibility != CustomModelCompatibility.INCOMPATIBLE

    val formattedFileSize: String
        get() = if (fileSizeBytes > 0L) ByteFormatting.formatBytes(fileSizeBytes) else "Unknown size"

    val formattedEstimatedRam: String
        get() = ByteFormatting.formatShort(estimatedActiveRamBytes)
}

/** Deterministic JSON codec for `custom_models.json` shared across Android and iOS. */
object CustomModelRegistryCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun encode(entries: List<CustomModelEntry>): String =
        json.encodeToString(
            CustomModelRegistry.serializer(),
            CustomModelRegistry(version = CustomModelRegistry.CURRENT_VERSION, models = entries),
        )

    fun decode(rawJson: String): List<CustomModelEntry> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()
        return runCatching {
            json.decodeFromString(CustomModelRegistry.serializer(), trimmed).models
        }.getOrElse { emptyList() }
    }
}
