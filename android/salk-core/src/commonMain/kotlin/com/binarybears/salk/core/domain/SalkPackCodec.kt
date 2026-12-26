package com.binarybears.salk.core.domain

import com.binarybears.salk.core.platform.currentTimeEpochMs
import com.binarybears.salk.core.platform.randomUuidString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Single structured passage stored inside a portable `.salkpack` bundle. */
@Serializable
data class SalkPackSection(
    val heading: String = "",
    val pageNumber: Int? = null,
    val content: String,
    val imageRefs: List<String> = emptyList(),
)

/**
 * Portable, strictly local `.salkpack` JSON bundle shared across Android and iOS.
 * Backward-compatible with minimal `{title, description, sections:[{heading, content}]}` JSON.
 */
@Serializable
data class SalkPackBundle(
    val formatVersion: Int = SalkPackCodec.CURRENT_FORMAT_VERSION,
    val title: String = "",
    val description: String = "",
    val sourceType: String = SalkPackCodec.SOURCE_TYPE,
    val exportedAtEpochMs: Long = currentTimeEpochMs(),
    val sections: List<SalkPackSection> = emptyList(),
)

/** Shared Kotlin Multiplatform codec for exporting and importing `.salkpack` Knowledge Packs. */
object SalkPackCodec {
    const val CURRENT_FORMAT_VERSION: Int = 1
    const val FILE_EXTENSION: String = "salkpack"
    const val SOURCE_TYPE: String = "salkpack"

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    /** Encodes [pack] and its ordered [chunks] into a portable `.salkpack` JSON string. */
    fun encode(pack: KnowledgePack, chunks: List<KnowledgeChunk>): String {
        val orderedSections = chunks
            .sortedBy { it.orderIndex }
            .filter { it.content.isNotBlank() }
            .map { chunk ->
                SalkPackSection(
                    heading = chunk.sectionHeading.trim(),
                    pageNumber = chunk.pageNumber,
                    content = chunk.content.trim(),
                    imageRefs = chunk.imageRefs,
                )
            }
        val bundle = SalkPackBundle(
            formatVersion = CURRENT_FORMAT_VERSION,
            title = pack.title.trim(),
            description = pack.description.trim(),
            sourceType = SOURCE_TYPE,
            exportedAtEpochMs = currentTimeEpochMs(),
            sections = orderedSections,
        )
        return prettyJson.encodeToString(SalkPackBundle.serializer(), bundle)
    }

    /** Decodes a `.salkpack` JSON payload (supports both versioned bundles and minimal JSON). */
    fun decode(rawJson: String): SalkPackBundle {
        val cleaned = rawJson.removePrefix("\uFEFF").trim()
        require(cleaned.isNotEmpty()) { "Empty .salkpack payload" }
        return lenientJson.decodeFromString(SalkPackBundle.serializer(), cleaned)
    }

    /** Converts a decoded [SalkPackBundle] directly into ordered [KnowledgeChunk]s for [packId]. */
    fun toChunks(packId: String, bundle: SalkPackBundle): List<KnowledgeChunk> {
        val chunks = ArrayList<KnowledgeChunk>(bundle.sections.size)
        var orderIndex = 0
        for (section in bundle.sections) {
            val content = section.content.trim()
            if (content.isEmpty()) continue
            val heading = section.heading.trim().replace(Regex("\\s+"), " ")
            chunks.add(
                KnowledgeChunk(
                    id = randomUuidString(),
                    packId = packId,
                    sectionHeading = heading,
                    pageNumber = section.pageNumber,
                    content = content,
                    imageRefs = section.imageRefs,
                    orderIndex = orderIndex++,
                ),
            )
        }
        return chunks
    }

    /** Builds a clean, filesystem-safe `.salkpack` filename from [title]. */
    fun suggestedFilename(title: String): String {
        val slug = title
            .trim()
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(48)
            .ifEmpty { "knowledge-pack" }
        return "$slug.$FILE_EXTENSION"
    }
}
