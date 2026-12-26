package com.binarybears.salk.runtime

import android.net.Uri
import android.util.Log
import com.binarybears.salk.core.domain.KnowledgeChunk
import com.binarybears.salk.core.domain.KnowledgeChunker
import com.binarybears.salk.core.domain.KnowledgePack
import com.binarybears.salk.core.domain.KnowledgeSearchResponse
import com.binarybears.salk.core.domain.SalkPackBundle
import com.binarybears.salk.core.domain.SalkPackCodec
import com.binarybears.salk.core.protocols.KnowledgeRuntime
import com.binarybears.salk.persistence.KnowledgeStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * On-device runtime for importing, indexing, managing, and searching offline Knowledge Packs.
 *
 * Coordinates [DocumentImporter], [KnowledgeChunker], and [KnowledgeStore] on [ioDispatcher]
 * with zero network calls and privacy-safe logging (counts/metadata only, never document content).
 */
class KnowledgeService(
    private val store: KnowledgeStore,
    private val documentImporter: DocumentImporter? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : KnowledgeRuntime {

    override suspend fun listPacks(): List<KnowledgePack> = withContext(ioDispatcher) {
        store.fetchPacks()
    }

    override suspend fun listChunks(packId: String): List<KnowledgeChunk> = withContext(ioDispatcher) {
        store.fetchChunks(packId)
    }

    override suspend fun importTextDocument(
        title: String,
        rawText: String,
        sourceType: String,
        description: String,
    ): KnowledgePack = withContext(ioDispatcher) {
        val cleanedText = rawText.trim()
        if (cleanedText.isEmpty()) {
            throw DocumentImportException(DocumentImporter.EMPTY_DOCUMENT_MESSAGE)
        }
        val normalizedSourceType = sourceType.trim().lowercase(Locale.ROOT).ifEmpty {
            DocumentImporter.SOURCE_TYPE_TXT
        }
        val sizeBytes = cleanedText.toByteArray(Charsets.UTF_8).size.toLong()
        persistDocument(
            title = title.trim().ifEmpty { DocumentImporter.DEFAULT_TITLE },
            description = description.trim(),
            sourceType = normalizedSourceType,
            rawText = cleanedText,
            sizeBytes = sizeBytes,
        )
    }

    /** Imports a PDF, Markdown, text, or `.salkpack` document from an Android SAF [uri]. */
    suspend fun importUri(uri: Uri): KnowledgePack = withContext(ioDispatcher) {
        val importer = requireNotNull(documentImporter) { "Document importer is unavailable." }
        val imported = importer.importUri(uri)
        persistDocument(
            title = imported.title,
            description = imported.description,
            sourceType = imported.sourceType,
            rawText = imported.rawText,
            sizeBytes = imported.sizeBytes,
            salkPackBundle = imported.salkPackBundle,
        )
    }

    /** Imports a PDF, Markdown, text, or `.salkpack` document from a local [file]. */
    suspend fun importFile(file: File): KnowledgePack = withContext(ioDispatcher) {
        val importer = requireNotNull(documentImporter) { "Document importer is unavailable." }
        val imported = importer.importFile(file)
        persistDocument(
            title = imported.title,
            description = imported.description,
            sourceType = imported.sourceType,
            rawText = imported.rawText,
            sizeBytes = imported.sizeBytes,
            salkPackBundle = imported.salkPackBundle,
        )
    }

    override suspend fun exportPackToSalkPack(packId: String): Result<Pair<String, String>> =
        withContext(ioDispatcher) {
            runCatching {
                val pack = store.fetchPack(packId)
                    ?: throw IllegalArgumentException("Knowledge pack not found.")
                val chunks = store.fetchChunks(packId)
                val filename = SalkPackCodec.suggestedFilename(pack.title)
                val payload = SalkPackCodec.encode(pack, chunks)
                Log.i(TAG, "Exported knowledge pack chunks=${chunks.size} bytes=${payload.length}")
                filename to payload
            }
        }

    /** Writes an exported `.salkpack` bundle into `cacheDir/shared-packs/` ready for Android FileProvider sharing. */
    suspend fun writeExportedPackToCache(packId: String, cacheDir: File): Result<File> =
        withContext(ioDispatcher) {
            exportPackToSalkPack(packId).mapCatching { (filename, payload) ->
                val dir = File(cacheDir, SHARED_PACKS_DIR).apply { mkdirs() }
                val outFile = File(dir, filename)
                outFile.writeText(payload, Charsets.UTF_8)
                outFile
            }
        }

    override suspend fun setPackEnabled(packId: String, enabled: Boolean): Unit = withContext(ioDispatcher) {
        store.setPackEnabled(packId, enabled)
        val enabledCount = store.fetchPacks().count { it.enabled }
        Log.i(TAG, "Updated knowledge pack state enabled=$enabled activePacks=$enabledCount")
    }

    override suspend fun deletePack(packId: String): Unit = withContext(ioDispatcher) {
        store.deletePack(packId)
        val remaining = store.fetchPacks().size
        Log.i(TAG, "Deleted knowledge pack remainingPacks=$remaining")
    }

    override suspend fun search(
        query: String,
        packTitleFilter: String?,
        maxResults: Int,
    ): KnowledgeSearchResponse = withContext(ioDispatcher) {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty() || maxResults <= 0) {
            return@withContext KnowledgeSearchResponse(query = trimmedQuery, hits = emptyList())
        }

        val enabledPacks = store.fetchPacks().filter { it.enabled }
        if (enabledPacks.isEmpty()) {
            Log.i(TAG, "Knowledge search skipped activePacks=0")
            return@withContext KnowledgeSearchResponse(query = trimmedQuery, hits = emptyList())
        }

        val matchedPackId = resolvePackIdFilter(enabledPacks, packTitleFilter)
        val hits = store.searchChunks(
            query = trimmedQuery,
            enabledOnly = true,
            packIdFilter = matchedPackId,
            limit = maxResults,
        )
        val pageSummary = hits.mapNotNull { it.pageNumber }.distinct().joinToString(",")
        Log.i(
            TAG,
            "Knowledge search completed activePacks=${enabledPacks.size} " +
                "filtered=${matchedPackId != null} hits=${hits.size}" +
                if (pageSummary.isNotEmpty()) " pages=$pageSummary" else "",
        )
        KnowledgeSearchResponse(query = trimmedQuery, hits = hits)
    }

    private fun persistDocument(
        title: String,
        description: String,
        sourceType: String,
        rawText: String,
        sizeBytes: Long,
        salkPackBundle: SalkPackBundle? = null,
    ): KnowledgePack {
        val packId = UUID.randomUUID().toString()
        val chunks = if (salkPackBundle != null && salkPackBundle.sections.isNotEmpty()) {
            SalkPackCodec.toChunks(packId = packId, bundle = salkPackBundle)
        } else {
            KnowledgeChunker.chunkDocument(
                packId = packId,
                rawText = rawText,
            )
        }
        if (chunks.isEmpty()) {
            throw DocumentImportException(DocumentImporter.EMPTY_DOCUMENT_MESSAGE)
        }

        val sections = KnowledgeChunker.summarizeSections(chunks)
        val now = System.currentTimeMillis()
        val pack = KnowledgePack(
            id = packId,
            title = title,
            description = description,
            sourceType = sourceType,
            enabled = true,
            chunkCount = chunks.size,
            sizeBytes = maxOf(sizeBytes, rawText.toByteArray(Charsets.UTF_8).size.toLong()),
            sectionTitles = sections,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )
        val saved = store.savePackWithChunks(pack, chunks)
        val totalPacks = store.fetchPacks().size
        val distinctPages = chunks.mapNotNull { it.pageNumber }.distinct().size
        Log.i(
            TAG,
            "Imported knowledge pack source=$sourceType chunks=${saved.chunkCount} " +
                "sections=${saved.sectionTitles.size} pages=$distinctPages " +
                "bytes=${saved.sizeBytes} totalPacks=$totalPacks",
        )
        return saved
    }

    private fun resolvePackIdFilter(
        enabledPacks: List<KnowledgePack>,
        packTitleFilter: String?,
    ): String? {
        val filter = packTitleFilter?.trim().orEmpty()
        if (filter.isEmpty()) return null

        // 1. Exact ID or case-insensitive title match.
        enabledPacks.firstOrNull {
            it.id == filter || it.title.equals(filter, ignoreCase = true)
        }?.let { return it.id }

        // 2. Substring match in either direction.
        enabledPacks.firstOrNull {
            it.title.contains(filter, ignoreCase = true) || filter.contains(it.title, ignoreCase = true)
        }?.let { return it.id }

        // 3. Best token-overlap match for approximate pack names produced by small local LLMs.
        val filterTokens = filter.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 }
            .toSet()
        if (filterTokens.isNotEmpty()) {
            val best = enabledPacks
                .map { pack ->
                    val titleTokens = pack.title.lowercase(Locale.ROOT)
                        .split(Regex("[^\\p{L}\\p{N}]+"))
                        .filter { it.length >= 3 }
                        .toSet()
                    pack to filterTokens.count { it in titleTokens }
                }
                .filter { it.second > 0 }
                .maxByOrNull { it.second }
            if (best != null) return best.first.id
        }

        // If the filter matches no enabled pack, fall back to searching all enabled packs.
        return null
    }

    companion object {
        private const val TAG = "SalkKnowledge"
        const val SHARED_PACKS_DIR = "shared-packs"
    }
}
