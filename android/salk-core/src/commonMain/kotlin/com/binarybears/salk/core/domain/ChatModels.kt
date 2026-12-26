package com.binarybears.salk.core.domain

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.HybridCheckpointConfig
import com.binarybears.salk.core.memory.KVCacheCompressionMode
import com.binarybears.salk.core.memory.KVCachePolicy
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.memory.MemoryPressureLevel
import com.binarybears.salk.core.memory.MemoryTier
import com.binarybears.salk.core.platform.currentTimeEpochMs
import com.binarybears.salk.core.platform.formatFixed
import com.binarybears.salk.core.platform.randomUuidString
import kotlinx.serialization.Serializable

/** Role of a turn within a local conversation transcript. */
@Serializable
enum class MessageRole {
    SYSTEM,
    USER,
    ASSISTANT;

    val rawValue: String get() = name.lowercase()

    companion object {
        fun fromRaw(raw: String): MessageRole = when (raw.lowercase()) {
            "system" -> SYSTEM
            "user" -> USER
            else -> ASSISTANT
        }
    }
}

/** Performance and runtime telemetry attached to a completed assistant generation. */
@Serializable
data class GenerationStats(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    val tokensPerSecond: Double = 0.0,
    val promptEvalTokensPerSecond: Double = 0.0,
    val timeToFirstTokenMs: Double = 0.0,
    val totalDurationMs: Double = 0.0,
    val backendDevice: String = "Auto",
    val activeKVFormat: String? = null,
) {
    val totalTokens: Int get() = promptTokens + completionTokens

    val formattedSpeed: String
        get() = "${formatFixed(tokensPerSecond, 1)} tok/s"
}

/** Pure-value domain model representing one chat message turn. */
@Serializable
data class ChatTurn(
    val id: String = randomUuidString(),
    val role: MessageRole,
    val content: String,
    val thinkingContent: String? = null,
    /** Seconds spent reasoning before the first word of the answer. */
    val thinkingDuration: Double? = null,
    val createdAtEpochMs: Long = currentTimeEpochMs(),
    val stats: GenerationStats? = null,
    val isVoiceOrigin: Boolean = false,
    val isStreaming: Boolean = false,
    val errorMessage: String? = null,
)

/** Lightweight summary used for conversation sidebars and search lists. */
@Serializable
data class ConversationSummary(
    val id: String = randomUuidString(),
    val title: String = "New Chat",
    val preview: String = "",
    val createdAtEpochMs: Long = currentTimeEpochMs(),
    val updatedAtEpochMs: Long = currentTimeEpochMs(),
    val messageCount: Int = 0,
    val modelID: String = ModelCatalog.defaultChatModel.id,
)

/** Built-in English voices bundled inside the Supertonic 3 `tts-ggml` model. */
@Serializable
enum class SupertonicVoice(
    val voiceCode: String,
    val displayName: String,
    val toneDescription: String,
) {
    F1("F1", "Clara (F1)", "Warm & balanced"),
    F2("F2", "Maya (F2)", "Bright & conversational"),
    F3("F3", "Nora (F3)", "Calm & clear"),
    F4("F4", "Elena (F4)", "Crisp & studio"),
    F5("F5", "Iris (F5)", "Soft & expressive"),
    M1("M1", "Jonas (M1)", "Calm & steady"),
    M2("M2", "Liam (M2)", "Clear & friendly"),
    M3("M3", "Owen (M3)", "Deep & composed"),
    M4("M4", "Theo (M4)", "Energetic & direct"),
    M5("M5", "Arthur (M5)", "Warm & measured");

    val id: String get() = voiceCode

    /** Just the name, without the technical code. */
    val firstName: String get() = displayName.substringBefore(" ")
}

/** Persistent user policy for opt-in live web search tool calls from the on-device LLM. */
/** Subtle Solar-aligned color accents for organizing chats in the sidebar. */
@Serializable
enum class ChatTagColor(val displayName: String, val rawValue: String) {
    NONE("None", "none"),
    SOLAR("Solar", "solar"),
    AMBER("Amber", "amber"),
    SAGE("Sage", "sage"),
    SLATE("Slate", "slate"),
    PLUM("Plum", "plum");

    companion object {
        fun fromRaw(raw: String?): ChatTagColor =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: NONE
    }
}

/** Lightweight simple icon set for organizing chats into categories or projects. */
@Serializable
enum class ChatTagIcon(val displayName: String, val rawValue: String) {
    NONE("None", "none"),
    FOLDER("Project", "folder"),
    WORK("Work", "work"),
    CODE("Code", "code"),
    IDEA("Idea", "idea"),
    STUDY("Study", "study"),
    HOME("Personal", "home"),
    STAR("Pinned", "star");

    companion object {
        fun fromRaw(raw: String?): ChatTagIcon =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: NONE
    }
}

/**
 * A single durable fact remembered locally about the user, grouped into an LLM-created section.
 * Stored strictly on-device; users inspect sections and can delete individual facts or whole sections.
 */
@Serializable
data class UserMemoryItem(
    val id: String = randomUuidString(),
    val section: String,
    val fact: String,
    val createdAtEpochMs: Long = currentTimeEpochMs(),
    val updatedAtEpochMs: Long = currentTimeEpochMs(),
)

/** Grouped section of remembered user facts displayed in the Memory Inspector. */
@Serializable
data class UserMemorySection(
    val title: String,
    val items: List<UserMemoryItem>,
) {
    val latestUpdatedAtEpochMs: Long
        get() = items.maxOfOrNull { it.updatedAtEpochMs } ?: 0L
}

/** Grouping and system-prompt formatting helpers for strictly local user memory. */
object UserMemoryFormatter {
    const val MAX_SECTION_CHARS = 48
    const val MAX_FACT_CHARS = 220
    const val MAX_PROMPT_ITEMS = 40
    const val MAX_PROMPT_CHARS = 2400

    fun normalizeSection(raw: String): String =
        raw.trim()
            .replace(Regex("\\s+"), " ")
            .trim('[', ']', ':', '-', '"', '\'')
            .take(MAX_SECTION_CHARS)
            .ifEmpty { "General" }

    fun normalizeFact(raw: String): String =
        raw.trim()
            .replace(Regex("\\s+"), " ")
            .removePrefix("- ")
            .removePrefix("• ")
            .take(MAX_FACT_CHARS)

    /** Groups items by case-insensitive section title, newest section & newest facts first. */
    fun groupBySection(items: List<UserMemoryItem>): List<UserMemorySection> {
        if (items.isEmpty()) return emptyList()
        val buckets = LinkedHashMap<String, MutableList<UserMemoryItem>>()
        val sorted = items.sortedByDescending { it.updatedAtEpochMs }
        for (item in sorted) {
            val key = normalizeSection(item.section).lowercase()
            buckets.getOrPut(key) { mutableListOf() }.add(item)
        }
        return buckets.values
            .map { group ->
                val canonicalTitle = normalizeSection(group.first().section)
                UserMemorySection(
                    title = canonicalTitle,
                    items = group.sortedByDescending { it.updatedAtEpochMs },
                )
            }
            .sortedByDescending { it.latestUpdatedAtEpochMs }
    }

    /** Formats remembered sections into a compact prompt block within a safe character budget. */
    fun formatForSystemPrompt(items: List<UserMemoryItem>): String? {
        val sections = groupBySection(items)
        if (sections.isEmpty()) return null

        val sb = StringBuilder()
        sb.append("Saved personal memory about the user (100% local on this phone; apply naturally without awkwardly repeating it):\n")
        var itemCount = 0
        for (section in sections) {
            if (itemCount >= MAX_PROMPT_ITEMS || sb.length >= MAX_PROMPT_CHARS) break
            val header = "[${section.title}]\n"
            if (sb.length + header.length > MAX_PROMPT_CHARS) break
            sb.append(header)
            for (item in section.items) {
                if (itemCount >= MAX_PROMPT_ITEMS) break
                val line = "- ${normalizeFact(item.fact)}\n"
                if (sb.length + line.length > MAX_PROMPT_CHARS) break
                sb.append(line)
                itemCount += 1
            }
        }
        return if (itemCount > 0) sb.toString().trimEnd() else null
    }
}

/** User-selectable on-device AI compute backend preference. */
@Serializable
enum class HardwareBackendMode(
    val displayName: String,
    val shortLabel: String,
) {
    AUTO("Automatic", "Auto"),
    NPU("AI Chip (NPU)", "AI Chip"),
    GPU("Graphics (GPU)", "GPU"),
    CPU("Processor (CPU)", "CPU");

    companion object {
        /**
         * Resolves the concrete compute engine for [mode] given NPU availability and whether
         * Extended (SSD) context mode is active.
         *
         * In [AUTO] mode, Extended (SSD) context routes to [ResolvedComputeEngine.GPU] so
         * 16K–64K disk checkpoints work seamlessly, while Fast (RAM) mode uses [ResolvedComputeEngine.NPU]
         * when available.
         */
        fun resolveTarget(
            mode: HardwareBackendMode,
            isNpuAvailable: Boolean,
            isExtendedSsdContext: Boolean,
        ): ResolvedComputeEngine = when (mode) {
            AUTO -> when {
                isExtendedSsdContext -> ResolvedComputeEngine.GPU
                isNpuAvailable -> ResolvedComputeEngine.NPU
                else -> ResolvedComputeEngine.GPU
            }
            NPU -> if (isNpuAvailable) ResolvedComputeEngine.NPU else ResolvedComputeEngine.GPU
            GPU -> ResolvedComputeEngine.GPU
            CPU -> ResolvedComputeEngine.CPU
        }
    }
}

/** Concrete on-device LLM engine selected by [HardwareBackendMode.resolveTarget]. */
@Serializable
enum class ResolvedComputeEngine {
    NPU,
    GPU,
    CPU,
}

/** Friendly speaking pace presets for Supertonic 3 TTS playback. */
@Serializable
enum class VoicePacePreset(
    val speedMultiplier: Double,
    val displayName: String,
) {
    RELAXED(0.88, "Relaxed"),
    NORMAL(1.0, "Normal"),
    BRISK(1.15, "Brisk");

    companion object {
        fun fromSpeed(speed: Double): VoicePacePreset = when {
            speed <= 0.94 -> RELAXED
            speed >= 1.08 -> BRISK
            else -> NORMAL
        }
    }
}

/** Friendly end-of-turn pause tolerance presets for Hands-Free Voice Loop listening. */
@Serializable
enum class VoicePauseTolerance(
    val silenceMs: Long,
    val displayName: String,
) {
    QUICK(750L, "Quick"),
    BALANCED(1150L, "Balanced"),
    PATIENT(1750L, "Patient");
}

@Serializable
enum class WebSearchPermissionMode(
    val displayName: String,
    val subtitle: String,
) {
    ASK(
        displayName = "Ask each time",
        subtitle = "Show a confirmation pop-up before sending any search query",
    ),
    ALWAYS_ALLOW(
        displayName = "Always allow",
        subtitle = "Run live web searches automatically when real-time info is needed",
    ),
    OFF(
        displayName = "Off (strictly offline)",
        subtitle = "Never allow internet lookups; answer only from on-device models",
    );
}

/** Persistent user preferences stored strictly on-device. */
@Serializable
data class AppPreferences(
    val selectedChatModelID: String = ModelCatalog.defaultChatModel.id,
    val selectedSTTModelID: String = ModelCatalog.defaultSTTModel.id,
    val selectedTTSModelID: String = ModelCatalog.defaultTTSModel.id,
    val contextWindow: ContextWindowPreset = ContextWindowPreset.STANDARD_8K,
    /** When true, Salk measures available RAM and picks the largest safe context window automatically. */
    val contextWindowAuto: Boolean = true,
    /** When true and free SSD/flash storage is available, unlocks longer contexts via disk-backed checkpoints & mmap. */
    val diskAssistedContext: Boolean = false,
    /** Preferred on-device compute engine (AUTO picks AI Chip in Fast RAM mode and GPU in Extended SSD mode). */
    val hardwareBackendMode: HardwareBackendMode = HardwareBackendMode.AUTO,
    val kvCacheMode: KVCacheCompressionMode = KVCacheCompressionMode.AUTO,
    val enableThinking: Boolean = false,
    val reasoningBudget: Int = 1024,
    val temperature: Double = 0.7,
    val topP: Double = 0.9,
    val maxResponseTokens: Int = 2048,
    /** Tracks whether the user manually customized thinking budget or max response tokens in Advanced settings. */
    val hasUserCustomizedBudgets: Boolean = false,
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val voiceSystemPrompt: String = DEFAULT_VOICE_SYSTEM_PROMPT,
    val selectedVoice: SupertonicVoice = SupertonicVoice.F1,
    val ttsSpeed: Double = 1.0,
    /** Friendly speaking speed preset kept in sync with [ttsSpeed]. */
    val voicePace: VoicePacePreset = VoicePacePreset.NORMAL,
    /** End-of-turn silence tolerance for hands-free Voice Loop listening. */
    val voicePauseTolerance: VoicePauseTolerance = VoicePauseTolerance.BALANCED,
    val lowMemoryVoiceMode: Boolean = false,
    val voiceIdleUnloadSeconds: Double = 300.0,
    /** Sum up the oldest messages when a chat gets long. */
    val autoTrimContext: Boolean = true,
    /** Persistent policy for opt-in live web search tool calls. */
    val webSearchMode: WebSearchPermissionMode = WebSearchPermissionMode.ASK,
    /** Remember durable user facts locally across chats, organized into inspectable sections. */
    val enableUserMemory: Boolean = true,
    /** Preload lightweight Supertonic TTS on app launch so Read Aloud and Voice Chat start immediately. */
    val preloadTTSOnLaunch: Boolean = true,
    /** Preload Parakeet STT on app launch so dictation and Voice Chat start immediately. */
    val preloadSTTOnLaunch: Boolean = true,
    /** Preload the selected Chat LLM on app launch (skipped automatically on <8 GB phones or critical RAM). */
    val preloadLLMOnLaunch: Boolean = true,
    /** Tracks whether the user explicitly customized startup preload toggles in Settings. */
    val hasCustomizedStartupPreload: Boolean = false,
    /** Show how fast each answer was written. */
    val showsSpeed: Boolean = false,
    /** Downloads the person asked for that haven't finished yet. They carry on by themselves. */
    val pendingDownloadIDs: List<String> = emptyList(),
    val hasCompletedOnboarding: Boolean = false,
    /** Whether the user has completed Salk's quick on-device phone check. */
    val hasRunDeviceCheck: Boolean = false,
    /** Whether the user has already viewed the interactive animated feature tour. */
    val hasSeenFeatureTour: Boolean = false,
    /** Keep generating an in-flight reply in background and post a local notification when ready. */
    val backgroundRepliesEnabled: Boolean = true,
) {
    val resolvedChatModel: ModelDescriptor
        get() = ModelCatalog.model(selectedChatModelID) ?: ModelCatalog.defaultChatModel

    fun resolvedChatModel(customModels: List<ModelDescriptor>): ModelDescriptor =
        ModelCatalog.model(selectedChatModelID)
            ?: customModels.firstOrNull { it.id == selectedChatModelID }
            ?: ModelCatalog.defaultChatModel

    val resolvedSTTModel: ModelDescriptor
        get() = ModelCatalog.model(selectedSTTModelID) ?: ModelCatalog.defaultSTTModel

    val resolvedTTSModel: ModelDescriptor
        get() = ModelCatalog.model(selectedTTSModelID) ?: ModelCatalog.defaultTTSModel

    val kvCachePolicy: KVCachePolicy
        get() = KVCachePolicy(
            mode = kvCacheMode,
            checkpointConfig = if (diskAssistedContext) {
                HybridCheckpointConfig.diskExtended
            } else {
                HybridCheckpointConfig.diskBackedDefault
            },
        )

    companion object {
        const val DEFAULT_SYSTEM_PROMPT: String =
            "You are Salk, a private, 100% offline AI assistant running directly on the user's device. " +
                "Be clear, accurate, direct, and helpful. Format code and structured answers cleanly in Markdown."

        const val DEFAULT_VOICE_SYSTEM_PROMPT: String =
            "You are Salk, a private offline voice assistant running on the user's device. " +
                "Respond naturally in concise spoken English—avoid Markdown formatting, tables, bullet symbols, or raw code blocks unless explicitly asked."
    }
}

/** Hardware RAM and disk capability snapshot computed by [MemoryBudgetGuard]. */
@Serializable
data class DeviceMemoryProfile(
    val physicalMemoryBytes: Long,
    val availableMemoryBytes: Long,
    val freeDiskSpaceBytes: Long,
    val memoryTier: MemoryTier,
    val isBelowRecommendedRAM: Boolean,
    val recommendedMaxContext: ContextWindowPreset,
    val recommendedChatModelID: String,
) {
    val physicalMemoryGB: Double get() = physicalMemoryBytes.toDouble() / 1_073_741_824.0
    val availableMemoryGB: Double get() = availableMemoryBytes.toDouble() / 1_073_741_824.0

    val formattedPhysicalMemory: String
        get() = "${formatFixed(physicalMemoryGB, 1)} GB"

    val formattedAvailableMemory: String
        get() = "${formatFixed(availableMemoryGB, 2)} GB"

    val formattedFreeDisk: String
        get() = com.binarybears.salk.core.catalog.ByteFormatting.formatBytes(freeDiskSpaceBytes)

    companion object {
        fun evaluate(
            physicalMemoryBytes: Long,
            availableMemoryBytes: Long,
            freeDiskSpaceBytes: Long,
        ): DeviceMemoryProfile = MemoryBudgetGuard.evaluateDeviceMemory(
            physicalMemoryBytes = physicalMemoryBytes,
            availableMemoryBytes = availableMemoryBytes,
            freeDiskSpaceBytes = freeDiskSpaceBytes,
        )
    }
}

/** Live local-runtime health, hardware acceleration, and privacy diagnostics snapshot. */
@Serializable
data class RuntimeDiagnostics(
    val workerRunning: Boolean = false,
    val workerPaused: Boolean = false,
    val activeChatModelID: String? = null,
    val activeSTTModelID: String? = null,
    val activeTTSModelID: String? = null,
    val llmBackendDevice: String = "Not Loaded",
    val activeKVCacheFormat: String = "Not Loaded",
    val activeContextTokens: Int? = null,
    val didContextFallback: Boolean = false,
    val isDiskAssistedMemory: Boolean = false,
    val sttBackendLabel: String? = null,
    val lastTokensPerSecond: Double? = null,
    val lastPromptTokens: Int? = null,
    val lastCachedTokens: Int? = null,
    val memoryProfile: DeviceMemoryProfile = DeviceMemoryProfile.evaluate(
        physicalMemoryBytes = 8_589_934_592L,
        availableMemoryBytes = 5_000_000_000L,
        freeDiskSpaceBytes = 20_000_000_000L,
    ),
    val memoryPressureLevel: MemoryPressureLevel = MemoryPressureLevel.NOMINAL,
    val totalModelStorageBytes: Long = 0L,
    val totalCacheStorageBytes: Long = 0L,
    val offlineCapable: Boolean = false,
    val zeroCloudVerified: Boolean = true,
    val lastErrorMessage: String? = null,
    val updatedAtEpochMs: Long = currentTimeEpochMs(),
)
