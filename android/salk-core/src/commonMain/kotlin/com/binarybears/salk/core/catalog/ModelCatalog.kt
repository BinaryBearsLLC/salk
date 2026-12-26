package com.binarybears.salk.core.catalog

import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.platform.formatFixed
import kotlinx.serialization.Serializable

/** High-level functional category for an on-device Salk model. */
@Serializable
enum class ModelCategory {
    CHAT,
    STT,
    TTS;

    val id: String get() = name.lowercase()

    /** What the model does, in plain words. */
    val displayName: String
        get() = when (this) {
            CHAT -> "Thinks and writes"
            STT -> "Understands your voice"
            TTS -> "Speaks back"
        }

    val shortName: String
        get() = when (this) {
            CHAT -> "Chat"
            STT -> "Voice input"
            TTS -> "Voice output"
        }
}

/** Curated on-device model descriptor matching exact QVAC SDK 0.28.0 registry constants. */
@Serializable
data class ModelDescriptor(
    val id: String,
    val qvacConstantName: String,
    val modelId: String,
    val src: String,
    val registryPath: String,
    val registrySource: String,
    val expectedSize: Long,
    val companionSize: Long = 0L,
    val sha256Checksum: String,
    val addon: String,
    val engine: String,
    val quantization: String,
    val parameterCount: String,
    val category: ModelCategory,
    val displayName: String,
    val shortName: String,
    val tagline: String,
    val summary: String,
    val isDefault: Boolean,
    val isRecommendedFor8GB: Boolean,
    val minimumRecommendedRAMBytes: Long,
    val estimatedActiveRAMBytes: Long,
    val supportsHardwareAccel: Boolean = false,
    val supportsThinking: Boolean = false,
    val supportsStreamingVoice: Boolean = false,
    val defaultLanguage: String? = null,
    val ttsEngine: String? = null,
    val isCustom: Boolean = false,
    val customLocalPath: String? = null,
    val customSourceUrl: String? = null,
) {
    /** Everything that has to be downloaded, in bytes. */
    val downloadSize: Long get() = expectedSize + companionSize

    /** Name shown to people. The technical one stays in [displayName]. */
    val friendlyName: String
        get() = when (id) {
            ModelCatalog.qwen35_4B.id -> "Full Salk"
            ModelCatalog.qwen35_2B.id -> "Smaller Salk"
            ModelCatalog.qwen35_0_8B.id -> "Tiny Salk"
            ModelCatalog.transcribePsyEU.id -> "Voice input"
            ModelCatalog.transcribePsy2.id -> "Voice input 2"
            ModelCatalog.supertonic3Q8.id -> "Salk's voice"
            ModelCatalog.supertonic3Q4.id -> "Salk's voice, light"
            else -> displayName
        }

    /** Size without needless digits (e.g. "2.7 GB", "307 MB"). */
    val shortSize: String get() = ByteFormatting.formatShort(expectedSize)

    /** Human-readable decimal size (e.g. "2.74 GB", "307.4 MB"). */
    val formattedSize: String get() = ByteFormatting.formatBytes(expectedSize)

    /** Shortened SHA-256 fingerprint for UI badges (e.g. "00fe7986...ef11a4"). */
    val shortChecksum: String
        get() = if (sha256Checksum.length >= 16) {
            "${sha256Checksum.take(8)}...${sha256Checksum.takeLast(6)}"
        } else {
            sha256Checksum
        }

    /** Minimum free disk bytes required before downloading (`expectedSize * 1.25 + 500 MB`). */
    val requiredFreeDiskBytes: Long
        get() = MemoryBudgetGuard.requiredDiskSpaceBytes(expectedSize)
}

/** Deterministic POSIX decimal byte formatter shared across catalog, downloads, and diagnostics. */
object ByteFormatting {
    fun formatBytes(bytes: Long): String {
        val clamped = maxOf(0L, bytes)
        val value = clamped.toDouble()
        return when {
            clamped >= 1_000_000_000L -> "${formatFixed(value / 1_000_000_000.0, 2)} GB"
            clamped >= 1_000_000L -> "${formatFixed(value / 1_000_000.0, 1)} MB"
            clamped >= 1_000L -> "${formatFixed(value / 1_000.0, 1)} KB"
            else -> "$clamped B"
        }
    }

    /** Rounded for reading at a glance: one decimal for gigabytes, none for megabytes. */
    fun formatShort(bytes: Long): String {
        val value = maxOf(0L, bytes).toDouble()
        return if (value >= 999_500_000.0) {
            "${formatFixed(value / 1_000_000_000.0, 1)} GB"
        } else {
            "${formatFixed(value / 1_000_000.0, 0)} MB"
        }
    }

    fun formatRate(bytesPerSecond: Double): String {
        if (!bytesPerSecond.isFinite() || bytesPerSecond <= 0.0) return "0 KB/s"
        return when {
            bytesPerSecond >= 1_000_000.0 -> "${formatFixed(bytesPerSecond / 1_000_000.0, 1)} MB/s"
            bytesPerSecond >= 1_000.0 -> "${formatFixed(bytesPerSecond / 1_000.0, 0)} KB/s"
            else -> "${formatFixed(bytesPerSecond, 0)} B/s"
        }
    }
}

/**
 * Curated offline model catalog pinned to `io.tether:qvac-sdk-android:0.28.0`.
 *
 * Adding models is always safe. An entry that has shipped must keep its `id`, `src` and checksum
 * and stay in the catalog, or the app would ask for that download again.
 */
object ModelCatalog {
    // Chat LLMs

    val qwen35_4B = ModelDescriptor(
        id = "QWEN3_5_4B_MULTIMODAL_Q4_K_M",
        qvacConstantName = "QWEN3_5_4B_MULTIMODAL_Q4_K_M",
        modelId = "Qwen3.5-4B-Q4_K_M.gguf",
        src = "registry://hf/unsloth/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523/Qwen3.5-4B-Q4_K_M.gguf",
        registryPath = "unsloth/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523/Qwen3.5-4B-Q4_K_M.gguf",
        registrySource = "hf",
        expectedSize = 2_740_937_888L,
        sha256Checksum = "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
        addon = "llm",
        engine = "llamacpp-completion",
        quantization = "q4_k_m",
        parameterCount = "4B",
        category = ModelCategory.CHAT,
        displayName = "Qwen 3.5 4B",
        shortName = "Qwen3.5-4B",
        tagline = "Best answers",
        summary = "The best answers, for phones with 8 GB or more of memory.",
        isDefault = true,
        isRecommendedFor8GB = true,
        minimumRecommendedRAMBytes = 7_500_000_000L,
        estimatedActiveRAMBytes = 3_500_000_000L,
        supportsHardwareAccel = true,
        supportsThinking = true,
        supportsStreamingVoice = false,
    )

    val qwen35_2B = ModelDescriptor(
        id = "QWEN3_5_2B_MULTIMODAL_Q4_K_M",
        qvacConstantName = "QWEN3_5_2B_MULTIMODAL_Q4_K_M",
        modelId = "Qwen3.5-2B-Q4_K_M.gguf",
        src = "registry://hf/unsloth/Qwen3.5-2B-GGUF/resolve/f6d5376be1edb4d416d56da11e5397a961aca8ae/Qwen3.5-2B-Q4_K_M.gguf",
        registryPath = "unsloth/Qwen3.5-2B-GGUF/resolve/f6d5376be1edb4d416d56da11e5397a961aca8ae/Qwen3.5-2B-Q4_K_M.gguf",
        registrySource = "hf",
        expectedSize = 1_280_835_840L,
        sha256Checksum = "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223",
        addon = "llm",
        engine = "llamacpp-completion",
        quantization = "q4_k_m",
        parameterCount = "2B",
        category = ModelCategory.CHAT,
        displayName = "Qwen 3.5 2B",
        shortName = "Qwen3.5-2B",
        tagline = "Smaller and quicker",
        summary = "Does the same things with simpler answers. Quicker, and takes half the room.",
        isDefault = false,
        isRecommendedFor8GB = true,
        minimumRecommendedRAMBytes = 5_500_000_000L,
        estimatedActiveRAMBytes = 1_850_000_000L,
        supportsHardwareAccel = true,
        supportsThinking = true,
        supportsStreamingVoice = false,
    )

    val qwen35_0_8B = ModelDescriptor(
        id = "QWEN3_5_0_8B_MULTIMODAL_Q4_K_M",
        qvacConstantName = "QWEN3_5_0_8B_MULTIMODAL_Q4_K_M",
        modelId = "Qwen3.5-0.8B-Q4_K_M.gguf",
        src = "registry://hf/unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q4_K_M.gguf",
        registryPath = "unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q4_K_M.gguf",
        registrySource = "hf",
        expectedSize = 532_517_120L,
        sha256Checksum = "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517",
        addon = "llm",
        engine = "llamacpp-completion",
        quantization = "q4_k_m",
        parameterCount = "0.8B",
        category = ModelCategory.CHAT,
        displayName = "Qwen 3.5 0.8B",
        shortName = "Qwen3.5-0.8B",
        tagline = "The smallest",
        summary = "For quick, simple questions when room is really short.",
        isDefault = false,
        isRecommendedFor8GB = true,
        minimumRecommendedRAMBytes = 3_500_000_000L,
        estimatedActiveRAMBytes = 900_000_000L,
        supportsHardwareAccel = true,
        supportsThinking = true,
        supportsStreamingVoice = false,
    )

    // Speech-to-Text (Parakeet)
    // Android uses GGML directly without iOS Core ML companion bundles, so companionSize is 0.

    val transcribePsyEU = ModelDescriptor(
        id = "PARAKEET_TRANSCRIBEPSY_250M_EU_Q8_0",
        qvacConstantName = "PARAKEET_TRANSCRIBEPSY_250M_EU_Q8_0",
        modelId = "transcribepsy-250m-eu.gguf",
        src = "registry://s3/qvac_models_compiled/ggml/transcribepsy/2026-11-09/transcribepsy-250m-eu.gguf",
        registryPath = "qvac_models_compiled/ggml/transcribepsy/2026-11-09/transcribepsy-250m-eu.gguf",
        registrySource = "s3",
        expectedSize = 307_402_624L,
        companionSize = 0L,
        sha256Checksum = "1b81d33c96d687b00b4d98068b58e038d5dee909e11f74bada343bb6bedce3b2",
        addon = "parakeet",
        engine = "parakeet-transcription",
        quantization = "q8_0",
        parameterCount = "250M",
        category = ModelCategory.STT,
        displayName = "TranscribePsy 250M EU",
        shortName = "TranscribePsy",
        tagline = "Quick and light on the battery",
        summary = "Quick and light on the battery. Works in English for now.",
        isDefault = true,
        isRecommendedFor8GB = true,
        minimumRecommendedRAMBytes = 4_000_000_000L,
        estimatedActiveRAMBytes = 500_000_000L,
        supportsHardwareAccel = true,
        supportsThinking = false,
        supportsStreamingVoice = true,
        defaultLanguage = "en",
    )

    val transcribePsy2 = ModelDescriptor(
        id = "PARAKEET_TRANSCRIBEPSY2_250M_Q8_0",
        qvacConstantName = "PARAKEET_TRANSCRIBEPSY2_250M_Q8_0",
        modelId = "transcribepsy2-250m-eu-sub-q8_0.gguf",
        src = "registry://hf/qvac/TranscribePsy2-250M-EU-sub-ggufs/resolve/f1e93df6b578d31f9f48a74b588f3de6c7206cab/transcribepsy2-250m-eu-sub-q8_0.gguf",
        registryPath = "qvac/TranscribePsy2-250M-EU-sub-ggufs/resolve/f1e93df6b578d31f9f48a74b588f3de6c7206cab/transcribepsy2-250m-eu-sub-q8_0.gguf",
        registrySource = "hf",
        expectedSize = 304_893_824L,
        companionSize = 0L,
        sha256Checksum = "83192e316b0049561715e7793ae457454b271c4aa768ac374200a357bfcea15f",
        addon = "parakeet",
        engine = "parakeet-transcription",
        quantization = "q8_0",
        parameterCount = "250M",
        category = ModelCategory.STT,
        displayName = "TranscribePsy 2 250M",
        shortName = "TranscribePsy 2",
        tagline = "Fewer mistakes",
        summary = "Newer, with fewer mistakes in English. Uses a little more battery.",
        isDefault = false,
        isRecommendedFor8GB = true,
        minimumRecommendedRAMBytes = 4_000_000_000L,
        estimatedActiveRAMBytes = 500_000_000L,
        supportsHardwareAccel = false,
        supportsThinking = false,
        supportsStreamingVoice = true,
        defaultLanguage = "en",
    )

    // Text-to-Speech (Supertonic 3)

    val supertonic3Q8 = ModelDescriptor(
        id = "TTS_MULTILINGUAL_SUPERTONIC3_Q8_0",
        qvacConstantName = "TTS_MULTILINGUAL_SUPERTONIC3_Q8_0",
        modelId = "supertonic3-q8_0.gguf",
        src = "registry://s3/qvac_models_compiled/ggml/supertonic/2026-06-15/supertonic3-q8_0.gguf",
        registryPath = "qvac_models_compiled/ggml/supertonic/2026-06-15/supertonic3-q8_0.gguf",
        registrySource = "s3",
        expectedSize = 126_745_792L,
        sha256Checksum = "139ba4f76ff1c703cd072030b4e28fa009593162dc686aa2b3ce588991179899",
        addon = "tts",
        engine = "tts-ggml",
        quantization = "q8_0",
        parameterCount = "",
        category = ModelCategory.TTS,
        displayName = "Supertonic 3 (Q8_0)",
        shortName = "Supertonic 3",
        tagline = "The clearest voice",
        summary = "The clearest voice, with ten to choose from.",
        isDefault = true,
        isRecommendedFor8GB = true,
        minimumRecommendedRAMBytes = 3_000_000_000L,
        estimatedActiveRAMBytes = 320_000_000L,
        supportsHardwareAccel = false,
        supportsThinking = false,
        supportsStreamingVoice = true,
        defaultLanguage = "en",
        ttsEngine = "supertonic",
    )

    val supertonic3Q4 = ModelDescriptor(
        id = "TTS_MULTILINGUAL_SUPERTONIC3_Q4_0",
        qvacConstantName = "TTS_MULTILINGUAL_SUPERTONIC3_Q4_0",
        modelId = "supertonic3-q4_0.gguf",
        src = "registry://s3/qvac_models_compiled/ggml/supertonic/2026-06-24/supertonic3-q4_0.gguf",
        registryPath = "qvac_models_compiled/ggml/supertonic/2026-06-24/supertonic3-q4_0.gguf",
        registrySource = "s3",
        expectedSize = 84_658_368L,
        sha256Checksum = "e3f3edc816b3fb4d8dae0067b2cc7e3dbeaac1e78e21293c803bd57011425fb7",
        addon = "tts",
        engine = "tts-ggml",
        quantization = "q4_0",
        parameterCount = "",
        category = ModelCategory.TTS,
        displayName = "Supertonic 3 (Q4_0)",
        shortName = "Supertonic 3 Lite",
        tagline = "A lighter voice",
        summary = "The same voices, a little rougher, in less room.",
        isDefault = false,
        isRecommendedFor8GB = true,
        minimumRecommendedRAMBytes = 3_000_000_000L,
        estimatedActiveRAMBytes = 240_000_000L,
        supportsHardwareAccel = false,
        supportsThinking = false,
        supportsStreamingVoice = true,
        defaultLanguage = "en",
        ttsEngine = "supertonic",
    )

    val chatModels: List<ModelDescriptor> = listOf(qwen35_4B, qwen35_2B, qwen35_0_8B)
    val sttModels: List<ModelDescriptor> = listOf(transcribePsyEU, transcribePsy2)
    val ttsModels: List<ModelDescriptor> = listOf(supertonic3Q8, supertonic3Q4)
    val all: List<ModelDescriptor> = chatModels + sttModels + ttsModels

    val defaultChatModel: ModelDescriptor get() = qwen35_4B
    val defaultSTTModel: ModelDescriptor get() = transcribePsyEU
    val defaultTTSModel: ModelDescriptor get() = supertonic3Q8

    val starterPack: List<ModelDescriptor> = listOf(qwen35_4B)
    val voicePack: List<ModelDescriptor> = listOf(transcribePsyEU, supertonic3Q8)
    val fullPack: List<ModelDescriptor> = listOf(qwen35_4B, transcribePsyEU, supertonic3Q8)

    fun models(category: ModelCategory): List<ModelDescriptor> = when (category) {
        ModelCategory.CHAT -> chatModels
        ModelCategory.STT -> sttModels
        ModelCategory.TTS -> ttsModels
    }

    fun defaultModel(category: ModelCategory): ModelDescriptor = when (category) {
        ModelCategory.CHAT -> defaultChatModel
        ModelCategory.STT -> defaultSTTModel
        ModelCategory.TTS -> defaultTTSModel
    }

    fun model(id: String): ModelDescriptor? =
        all.firstOrNull { it.id == id || it.qvacConstantName == id }

    fun modelForModelId(modelId: String): ModelDescriptor? =
        all.firstOrNull { it.modelId == modelId }

    fun modelForSource(src: String): ModelDescriptor? =
        all.firstOrNull { it.src == src }

    /** Selects the highest-quality chat model that comfortably fits the device's physical RAM. */
    fun recommendedChatModel(physicalMemoryBytes: Long): ModelDescriptor = when {
        physicalMemoryBytes >= MemoryBudgetGuard.recommendedMinimumPhysicalRAMBytes -> qwen35_4B
        physicalMemoryBytes >= 5_500_000_000L -> qwen35_2B
        else -> qwen35_0_8B
    }
}
