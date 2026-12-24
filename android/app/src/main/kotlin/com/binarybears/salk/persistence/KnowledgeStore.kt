package com.binarybears.salk.persistence

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import com.binarybears.salk.core.domain.KnowledgeChunk
import com.binarybears.salk.core.domain.KnowledgeChunker
import com.binarybears.salk.core.domain.KnowledgePack
import com.binarybears.salk.core.domain.KnowledgeSearchHit
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.util.Locale
import kotlin.math.ln

/** Repository contract for strictly local offline Knowledge Pack storage & full-text search. */
interface KnowledgeStore {
    fun fetchPacks(): List<KnowledgePack>
    fun fetchPack(id: String): KnowledgePack?
    fun fetchChunks(packId: String): List<KnowledgeChunk>
    fun savePackWithChunks(pack: KnowledgePack, chunks: List<KnowledgeChunk>): KnowledgePack
    fun setPackEnabled(packId: String, enabled: Boolean)
    fun deletePack(packId: String)
    fun searchChunks(
        query: String,
        enabledOnly: Boolean = true,
        packIdFilter: String? = null,
        limit: Int = 5,
    ): List<KnowledgeSearchHit>
}

/**
 * Local-only SQLite persistence store (`salk_knowledge.db`) for offline Knowledge Packs.
 *
 * Uses WAL mode, foreign-key CASCADE deletion, and an FTS5 virtual table with
 * `unicode61 remove_diacritics 2` + BM25 ranking. Gracefully falls back to tokenized `LIKE`
 * scoring if FTS5 is unavailable on a given SQLite/Robolectric build, and sanitizes all
 * user/LLM queries so punctuation or operators never trigger `SQLiteException`.
 */
class SqliteKnowledgeStore(context: Context, dbName: String = DB_NAME) : KnowledgeStore {
    private val helper = KnowledgeSqliteHelper(context.applicationContext, dbName)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }
    private val stringListSerializer = ListSerializer(String.serializer())

    @Synchronized
    override fun fetchPacks(): List<KnowledgePack> {
        val db = helper.readableDatabase
        val packs = ArrayList<KnowledgePack>()
        db.rawQuery(
            """
            SELECT id, title, description, source_type, enabled, chunk_count, size_bytes,
                   section_titles_json, created_at, updated_at
            FROM $TABLE_PACKS
            ORDER BY updated_at DESC, created_at DESC
            """.trimIndent(),
            null,
        ).use { c ->
            while (c.moveToNext()) {
                packs.add(readPackRow(c))
            }
        }
        return packs
    }

    @Synchronized
    override fun fetchPack(id: String): KnowledgePack? {
        val db = helper.readableDatabase
        db.rawQuery(
            """
            SELECT id, title, description, source_type, enabled, chunk_count, size_bytes,
                   section_titles_json, created_at, updated_at
            FROM $TABLE_PACKS
            WHERE id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(id),
        ).use { c ->
            return if (c.moveToFirst()) readPackRow(c) else null
        }
    }

    @Synchronized
    override fun fetchChunks(packId: String): List<KnowledgeChunk> {
        val db = helper.readableDatabase
        val chunks = ArrayList<KnowledgeChunk>()
        db.rawQuery(
            """
            SELECT id, pack_id, section_heading, page_number, content, image_refs_json, order_index
            FROM $TABLE_CHUNKS
            WHERE pack_id = ?
            ORDER BY order_index ASC, id ASC
            """.trimIndent(),
            arrayOf(packId),
        ).use { c ->
            while (c.moveToNext()) {
                chunks.add(
                    KnowledgeChunk(
                        id = c.getString(0),
                        packId = c.getString(1),
                        sectionHeading = c.getString(2),
                        pageNumber = if (c.isNull(3)) null else c.getInt(3),
                        content = c.getString(4),
                        imageRefs = decodeStringList(c.getString(5)),
                        orderIndex = c.getInt(6),
                    ),
                )
            }
        }
        return chunks
    }

    @Synchronized
    override fun savePackWithChunks(pack: KnowledgePack, chunks: List<KnowledgeChunk>): KnowledgePack {
        val db = helper.writableDatabase
        val now = System.currentTimeMillis()
        val orderedChunks = chunks
            .sortedBy { it.orderIndex }
            .mapIndexed { idx, chunk -> chunk.copy(packId = pack.id, orderIndex = idx) }
        val sections = if (pack.sectionTitles.isNotEmpty()) {
            pack.sectionTitles
        } else {
            KnowledgeChunker.summarizeSections(orderedChunks)
        }
        val computedSizeBytes = if (pack.sizeBytes > 0L) {
            pack.sizeBytes
        } else {
            orderedChunks.sumOf { it.content.toByteArray(Charsets.UTF_8).size.toLong() }
        }
        val normalizedPack = pack.copy(
            chunkCount = orderedChunks.size,
            sizeBytes = computedSizeBytes,
            sectionTitles = sections,
            updatedAtEpochMs = maxOf(pack.updatedAtEpochMs, now),
        )
        val hasFts = isFts5TablePresent(db)

        db.beginTransaction()
        try {
            // Remove previous chunks and FTS index rows if updating an existing pack id.
            if (hasFts) {
                runCatching {
                    db.delete(TABLE_CHUNKS_FTS, "pack_id = ?", arrayOf(normalizedPack.id))
                }
            }
            db.delete(TABLE_CHUNKS, "pack_id = ?", arrayOf(normalizedPack.id))

            val packCv = ContentValues().apply {
                put("id", normalizedPack.id)
                put("title", normalizedPack.title)
                put("description", normalizedPack.description)
                put("source_type", normalizedPack.sourceType)
                put("enabled", if (normalizedPack.enabled) 1 else 0)
                put("chunk_count", normalizedPack.chunkCount)
                put("size_bytes", normalizedPack.sizeBytes)
                put("section_titles_json", encodeStringList(normalizedPack.sectionTitles))
                put("created_at", normalizedPack.createdAtEpochMs)
                put("updated_at", normalizedPack.updatedAtEpochMs)
            }
            db.insertWithOnConflict(TABLE_PACKS, null, packCv, SQLiteDatabase.CONFLICT_REPLACE)

            for (chunk in orderedChunks) {
                val chunkCv = ContentValues().apply {
                    put("id", chunk.id)
                    put("pack_id", chunk.packId)
                    put("section_heading", chunk.sectionHeading)
                    if (chunk.pageNumber != null) {
                        put("page_number", chunk.pageNumber)
                    } else {
                        putNull("page_number")
                    }
                    put("content", chunk.content)
                    put("image_refs_json", encodeStringList(chunk.imageRefs))
                    put("order_index", chunk.orderIndex)
                }
                db.insertWithOnConflict(TABLE_CHUNKS, null, chunkCv, SQLiteDatabase.CONFLICT_REPLACE)

                if (hasFts) {
                    val ftsCv = ContentValues().apply {
                        put("chunk_id", chunk.id)
                        put("pack_id", chunk.packId)
                        put("section_heading", chunk.sectionHeading)
                        put("content", chunk.content)
                    }
                    runCatching {
                        db.insert(TABLE_CHUNKS_FTS, null, ftsCv)
                    }
                }
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        return normalizedPack
    }

    @Synchronized
    override fun setPackEnabled(packId: String, enabled: Boolean) {
        val db = helper.writableDatabase
        val cv = ContentValues().apply {
            put("enabled", if (enabled) 1 else 0)
            put("updated_at", System.currentTimeMillis())
        }
        db.update(TABLE_PACKS, cv, "id = ?", arrayOf(packId))
    }

    @Synchronized
    override fun deletePack(packId: String) {
        val db = helper.writableDatabase
        val hasFts = isFts5TablePresent(db)
        db.beginTransaction()
        try {
            if (hasFts) {
                runCatching {
                    db.delete(TABLE_CHUNKS_FTS, "pack_id = ?", arrayOf(packId))
                }
            }
            // Foreign key ON DELETE CASCADE clears knowledge_chunks automatically.
            db.delete(TABLE_PACKS, "id = ?", arrayOf(packId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    override fun searchChunks(
        query: String,
        enabledOnly: Boolean,
        packIdFilter: String?,
        limit: Int,
    ): List<KnowledgeSearchHit> {
        if (limit <= 0) return emptyList()
        val tokens = KnowledgeSearchScoring.tokenizeQuery(query)
        if (tokens.isEmpty()) return emptyList()

        val db = helper.readableDatabase
        val normalizedQuery = KnowledgeSearchScoring.normalizeText(query)

        if (isFts5TablePresent(db)) {
            val ftsHits = try {
                searchWithFts5(db, tokens, normalizedQuery, enabledOnly, packIdFilter, limit)
            } catch (_: SQLiteException) {
                null
            }
            if (ftsHits != null && ftsHits.isNotEmpty()) {
                return ftsHits
            }
        }

        return searchWithLikeFallback(db, tokens, normalizedQuery, enabledOnly, packIdFilter, limit)
    }

    fun close() {
        helper.close()
    }

    private fun searchWithFts5(
        db: SQLiteDatabase,
        tokens: List<String>,
        normalizedQuery: String,
        enabledOnly: Boolean,
        packIdFilter: String?,
        limit: Int,
    ): List<KnowledgeSearchHit> {
        val ftsMatchExpr = KnowledgeSearchScoring.buildFts5MatchQuery(tokens)
        if (ftsMatchExpr.isEmpty()) return emptyList()

        val candidateLimit = maxOf(limit * 4, 24)
        val args = ArrayList<String>(4)
        args.add(ftsMatchExpr)

        val whereClauses = ArrayList<String>(3)
        whereClauses.add("$TABLE_CHUNKS_FTS MATCH ?")
        if (enabledOnly) {
            whereClauses.add("p.enabled = 1")
        }
        if (!packIdFilter.isNullOrBlank()) {
            whereClauses.add("p.id = ?")
            args.add(packIdFilter)
        }
        args.add(candidateLimit.toString())

        val sql = """
            SELECT c.pack_id, p.title, c.section_heading, c.page_number, c.content,
                   bm25($TABLE_CHUNKS_FTS, 0.0, 0.0, 3.0, 1.0) AS rank_score
            FROM $TABLE_CHUNKS_FTS
            JOIN $TABLE_CHUNKS c ON c.id = $TABLE_CHUNKS_FTS.chunk_id
            JOIN $TABLE_PACKS p ON p.id = c.pack_id
            WHERE ${whereClauses.joinToString(" AND ")}
            ORDER BY rank_score ASC
            LIMIT ?
        """.trimIndent()

        val scored = ArrayList<KnowledgeSearchHit>()
        db.rawQuery(sql, args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val packId = c.getString(0)
                val packTitle = c.getString(1)
                val heading = c.getString(2)
                val pageNumber = if (c.isNull(3)) null else c.getInt(3)
                val content = c.getString(4)
                val rawBm25 = c.getDouble(5)

                val combinedScore = KnowledgeSearchScoring.boostBm25Score(
                    rawBm25 = rawBm25,
                    tokens = tokens,
                    normalizedQuery = normalizedQuery,
                    packTitle = packTitle,
                    sectionHeading = heading,
                    content = content,
                )
                scored.add(
                    KnowledgeSearchHit(
                        packId = packId,
                        packTitle = packTitle,
                        sectionHeading = heading,
                        pageNumber = pageNumber,
                        excerpt = KnowledgeSearchScoring.buildExcerpt(content, tokens),
                        score = combinedScore,
                    ),
                )
            }
        }

        return scored
            .sortedByDescending { it.score }
            .take(limit)
    }

    private fun searchWithLikeFallback(
        db: SQLiteDatabase,
        tokens: List<String>,
        normalizedQuery: String,
        enabledOnly: Boolean,
        packIdFilter: String?,
        limit: Int,
    ): List<KnowledgeSearchHit> {
        val args = ArrayList<String>()
        val whereClauses = ArrayList<String>()

        if (enabledOnly) {
            whereClauses.add("p.enabled = 1")
        }
        if (!packIdFilter.isNullOrBlank()) {
            whereClauses.add("p.id = ?")
            args.add(packIdFilter)
        }

        val tokenClauses = ArrayList<String>(tokens.size)
        for (token in tokens) {
            val escaped = escapeLike(token)
            val pattern = "%$escaped%"
            tokenClauses.add("(LOWER(c.section_heading) LIKE ? ESCAPE '\\' OR LOWER(c.content) LIKE ? ESCAPE '\\' OR LOWER(p.title) LIKE ? ESCAPE '\\')")
            args.add(pattern)
            args.add(pattern)
            args.add(pattern)
        }
        whereClauses.add("(${tokenClauses.joinToString(" OR ")})")

        val sql = """
            SELECT c.pack_id, p.title, c.section_heading, c.page_number, c.content
            FROM $TABLE_CHUNKS c
            JOIN $TABLE_PACKS p ON p.id = c.pack_id
            WHERE ${whereClauses.joinToString(" AND ")}
        """.trimIndent()

        val candidates = ArrayList<KnowledgeSearchScoring.CandidateChunk>()
        db.rawQuery(sql, args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                candidates.add(
                    KnowledgeSearchScoring.CandidateChunk(
                        packId = c.getString(0),
                        packTitle = c.getString(1),
                        sectionHeading = c.getString(2),
                        pageNumber = if (c.isNull(3)) null else c.getInt(3),
                        content = c.getString(4),
                    ),
                )
            }
        }

        return KnowledgeSearchScoring.rankCandidates(
            candidates = candidates,
            tokens = tokens,
            normalizedQuery = normalizedQuery,
            limit = limit,
        )
    }

    private fun isFts5TablePresent(db: SQLiteDatabase): Boolean {
        return runCatching {
            db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
                arrayOf(TABLE_CHUNKS_FTS),
            ).use { cursor -> cursor.moveToFirst() }
        }.getOrDefault(false)
    }

    private fun readPackRow(c: android.database.Cursor): KnowledgePack = KnowledgePack(
        id = c.getString(0),
        title = c.getString(1),
        description = c.getString(2),
        sourceType = c.getString(3),
        enabled = c.getInt(4) != 0,
        chunkCount = c.getInt(5),
        sizeBytes = c.getLong(6),
        sectionTitles = decodeStringList(c.getString(7)),
        createdAtEpochMs = c.getLong(8),
        updatedAtEpochMs = c.getLong(9),
    )

    private fun encodeStringList(items: List<String>): String =
        runCatching { json.encodeToString(stringListSerializer, items) }.getOrDefault("[]")

    private fun decodeStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(stringListSerializer, raw) }.getOrDefault(emptyList())
    }

    private fun escapeLike(token: String): String =
        token
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")

    private class KnowledgeSqliteHelper(context: Context, dbName: String) :
        SQLiteOpenHelper(context, dbName, null, DB_VERSION) {

        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            db.setForeignKeyConstraintsEnabled(true)
            db.enableWriteAheadLogging()
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE $TABLE_PACKS (
                    id TEXT PRIMARY KEY NOT NULL,
                    title TEXT NOT NULL,
                    description TEXT NOT NULL DEFAULT '',
                    source_type TEXT NOT NULL DEFAULT 'txt',
                    enabled INTEGER NOT NULL DEFAULT 1,
                    chunk_count INTEGER NOT NULL DEFAULT 0,
                    size_bytes INTEGER NOT NULL DEFAULT 0,
                    section_titles_json TEXT NOT NULL DEFAULT '[]',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE $TABLE_CHUNKS (
                    id TEXT PRIMARY KEY NOT NULL,
                    pack_id TEXT NOT NULL,
                    section_heading TEXT NOT NULL DEFAULT '',
                    page_number INTEGER,
                    content TEXT NOT NULL,
                    image_refs_json TEXT NOT NULL DEFAULT '[]',
                    order_index INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY(pack_id) REFERENCES $TABLE_PACKS(id) ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX idx_knowledge_chunks_pack_order ON $TABLE_CHUNKS(pack_id, order_index)")
            tryCreateFts5Table(db)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            tryCreateFts5Table(db)
        }

        private fun tryCreateFts5Table(db: SQLiteDatabase) {
            val primarySql = """
                CREATE VIRTUAL TABLE IF NOT EXISTS $TABLE_CHUNKS_FTS USING fts5(
                    chunk_id UNINDEXED,
                    pack_id UNINDEXED,
                    section_heading,
                    content,
                    tokenize='unicode61 remove_diacritics 2'
                )
            """.trimIndent()

            val fallbackTokenizerSql = """
                CREATE VIRTUAL TABLE IF NOT EXISTS $TABLE_CHUNKS_FTS USING fts5(
                    chunk_id UNINDEXED,
                    pack_id UNINDEXED,
                    section_heading,
                    content,
                    tokenize='unicode61'
                )
            """.trimIndent()

            try {
                db.execSQL(primarySql)
            } catch (_: SQLiteException) {
                try {
                    db.execSQL(fallbackTokenizerSql)
                } catch (_: SQLiteException) {
                    // Older SQLite / Robolectric build without FTS5: SqliteKnowledgeStore automatically falls back to LIKE scoring.
                }
            }
        }
    }

    companion object {
        const val DB_NAME = "salk_knowledge.db"
        private const val DB_VERSION = 1
        private const val TABLE_PACKS = "knowledge_packs"
        private const val TABLE_CHUNKS = "knowledge_chunks"
        private const val TABLE_CHUNKS_FTS = "knowledge_chunks_fts"
    }
}

/** Deterministic in-memory KnowledgeStore with token-overlap TF/IDF scoring for fast unit tests. */
class InMemoryKnowledgeStore : KnowledgeStore {
    private val packs = LinkedHashMap<String, KnowledgePack>()
    private val chunksByPack = LinkedHashMap<String, List<KnowledgeChunk>>()

    @Synchronized
    override fun fetchPacks(): List<KnowledgePack> =
        packs.values.sortedWith(
            compareByDescending<KnowledgePack> { it.updatedAtEpochMs }
                .thenByDescending { it.createdAtEpochMs },
        )

    @Synchronized
    override fun fetchPack(id: String): KnowledgePack? = packs[id]

    @Synchronized
    override fun fetchChunks(packId: String): List<KnowledgeChunk> =
        chunksByPack[packId].orEmpty().sortedBy { it.orderIndex }

    @Synchronized
    override fun savePackWithChunks(pack: KnowledgePack, chunks: List<KnowledgeChunk>): KnowledgePack {
        val ordered = chunks
            .sortedBy { it.orderIndex }
            .mapIndexed { idx, chunk -> chunk.copy(packId = pack.id, orderIndex = idx) }
        val sections = if (pack.sectionTitles.isNotEmpty()) {
            pack.sectionTitles
        } else {
            KnowledgeChunker.summarizeSections(ordered)
        }
        val computedSizeBytes = if (pack.sizeBytes > 0L) {
            pack.sizeBytes
        } else {
            ordered.sumOf { it.content.toByteArray(Charsets.UTF_8).size.toLong() }
        }
        val normalized = pack.copy(
            chunkCount = ordered.size,
            sizeBytes = computedSizeBytes,
            sectionTitles = sections,
            updatedAtEpochMs = maxOf(pack.updatedAtEpochMs, System.currentTimeMillis()),
        )
        packs[normalized.id] = normalized
        chunksByPack[normalized.id] = ordered
        return normalized
    }

    @Synchronized
    override fun setPackEnabled(packId: String, enabled: Boolean) {
        val existing = packs[packId] ?: return
        packs[packId] = existing.copy(
            enabled = enabled,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
    }

    @Synchronized
    override fun deletePack(packId: String) {
        packs.remove(packId)
        chunksByPack.remove(packId)
    }

    @Synchronized
    override fun searchChunks(
        query: String,
        enabledOnly: Boolean,
        packIdFilter: String?,
        limit: Int,
    ): List<KnowledgeSearchHit> {
        if (limit <= 0) return emptyList()
        val tokens = KnowledgeSearchScoring.tokenizeQuery(query)
        if (tokens.isEmpty()) return emptyList()

        val normalizedQuery = KnowledgeSearchScoring.normalizeText(query)
        val candidates = ArrayList<KnowledgeSearchScoring.CandidateChunk>()

        for (pack in packs.values) {
            if (enabledOnly && !pack.enabled) continue
            if (!packIdFilter.isNullOrBlank() && pack.id != packIdFilter) continue
            val packChunks = chunksByPack[pack.id].orEmpty()
            for (chunk in packChunks) {
                candidates.add(
                    KnowledgeSearchScoring.CandidateChunk(
                        packId = pack.id,
                        packTitle = pack.title,
                        sectionHeading = chunk.sectionHeading,
                        pageNumber = chunk.pageNumber,
                        content = chunk.content,
                    ),
                )
            }
        }

        return KnowledgeSearchScoring.rankCandidates(
            candidates = candidates,
            tokens = tokens,
            normalizedQuery = normalizedQuery,
            limit = limit,
        )
    }
}

/** Shared tokenization, FTS5 query sanitation, BM25 boosting, and TF/IDF fallback scoring. */
internal object KnowledgeSearchScoring {
    private const val MAX_QUERY_TOKENS = 16
    private const val MAX_EXCERPT_CHARS = 1400

    private val diacriticMarksRegex = Regex("\\p{Mn}+")
    private val wordTokenRegex = Regex("[\\p{L}\\p{N}]+")

    private val stopWords = setOf(
        "about", "after", "all", "also", "an", "and", "any", "are", "as", "at",
        "be", "been", "being", "but", "by", "can", "could", "did", "do", "does",
        "for", "from", "had", "has", "have", "her", "here", "him", "his", "how",
        "if", "in", "into", "is", "it", "its", "just", "many", "may", "me",
        "more", "most", "much", "my", "no", "not", "now", "of", "on", "one",
        "only", "or", "our", "out", "over", "she", "should", "so", "some", "such",
        "than", "that", "the", "their", "them", "then", "there", "these", "they",
        "this", "those", "to", "too", "up", "us", "very", "was", "we", "were",
        "what", "when", "where", "which", "who", "why", "will", "with", "would",
        "you", "your",
    )

    internal data class CandidateChunk(
        val packId: String,
        val packTitle: String,
        val sectionHeading: String,
        val pageNumber: Int?,
        val content: String,
    )

    /** Removes diacritics, lowercases, and collapses whitespace. */
    fun normalizeText(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return diacriticMarksRegex.replace(decomposed, "")
            .lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Extracts clean alphanumeric tokens (>= 2 chars) for FTS5 and fallback search.
     * Drops common English stopwords when at least one substantive term remains so
     * natural-language queries like "how to start fire with wet wood" focus on signal words.
     */
    fun tokenizeQuery(query: String): List<String> {
        val normalized = normalizeText(query)
        if (normalized.isEmpty()) return emptyList()

        val allTokens = wordTokenRegex
            .findAll(normalized)
            .map { it.value }
            .filter { it.length >= 2 }
            .distinct()
            .toList()

        if (allTokens.isEmpty()) return emptyList()

        val contentTokens = allTokens.filterNot { it in stopWords }
        val chosen = if (contentTokens.isNotEmpty()) contentTokens else allTokens
        return chosen.take(MAX_QUERY_TOKENS)
    }

    /**
     * Builds a safe FTS5 MATCH expression combining sanitized tokens with `OR`.
     * Tokens >= 4 chars use prefix matching (`"token"*`) to catch simple plurals/inflections.
     */
    fun buildFts5MatchQuery(tokens: List<String>): String {
        if (tokens.isEmpty()) return ""
        return tokens.joinToString(" OR ") { token ->
            val safe = token.filter { it.isLetterOrDigit() }
            if (safe.length >= 4) "\"$safe\"*" else "\"$safe\""
        }
    }

    /**
     * Boosts FTS5 BM25 rank (negative where more negative = better) with multi-term coverage,
     * heading matches, and exact phrase proximity so multi-word queries float the best chunks first.
     */
    fun boostBm25Score(
        rawBm25: Double,
        tokens: List<String>,
        normalizedQuery: String,
        packTitle: String,
        sectionHeading: String,
        content: String,
    ): Double {
        val baseBm25 = maxOf(0.05, -rawBm25)
        val normHeading = normalizeText(sectionHeading)
        val normContent = normalizeText(content)
        val normTitle = normalizeText(packTitle)

        var matchedTerms = 0
        var headingMatches = 0
        for (token in tokens) {
            val inHeading = normHeading.contains(token)
            val inBody = normContent.contains(token)
            val inTitle = normTitle.contains(token)
            if (inHeading || inBody || inTitle) {
                matchedTerms += 1
            }
            if (inHeading) {
                headingMatches += 1
            }
        }

        val coverageRatio = matchedTerms.toDouble() / tokens.size.toDouble()
        val phraseBonus = if (
            tokens.size >= 2 &&
            (normContent.contains(normalizedQuery) || normHeading.contains(normalizedQuery))
        ) {
            2.5
        } else {
            0.0
        }

        return baseBm25 * (1.0 + 0.85 * coverageRatio) +
            matchedTerms * 1.5 +
            headingMatches * 1.2 +
            phraseBonus
    }

    /** Token-overlap TF/IDF-like ranking for [InMemoryKnowledgeStore] and SQLite `LIKE` fallback. */
    fun rankCandidates(
        candidates: List<CandidateChunk>,
        tokens: List<String>,
        normalizedQuery: String,
        limit: Int,
    ): List<KnowledgeSearchHit> {
        if (candidates.isEmpty() || tokens.isEmpty() || limit <= 0) return emptyList()

        val docCount = candidates.size.toDouble()
        val normalizedDocs = candidates.map { c ->
            Triple(
                normalizeText(c.packTitle),
                normalizeText(c.sectionHeading),
                normalizeText(c.content),
            )
        }

        // Document frequency per query token across candidate set
        val docFreq = IntArray(tokens.size)
        for ((title, heading, body) in normalizedDocs) {
            val combined = "$title $heading $body"
            for (i in tokens.indices) {
                if (combined.contains(tokens[i])) {
                    docFreq[i] += 1
                }
            }
        }

        val hits = ArrayList<KnowledgeSearchHit>()
        for (idx in candidates.indices) {
            val candidate = candidates[idx]
            val (normTitle, normHeading, normBody) = normalizedDocs[idx]
            val bodyWords = wordTokenRegex.findAll(normBody).map { it.value }.toList()
            val headingWords = wordTokenRegex.findAll(normHeading).map { it.value }.toList()
            val titleWords = wordTokenRegex.findAll(normTitle).map { it.value }.toList()

            var score = 0.0
            var matchedTerms = 0

            for (tIdx in tokens.indices) {
                val token = tokens[tIdx]
                val idf = ln((docCount + 1.0) / (docFreq[tIdx] + 1.0)) + 1.0

                val bodyTf = countTokenMatches(bodyWords, token)
                val headingTf = countTokenMatches(headingWords, token)
                val titleTf = countTokenMatches(titleWords, token)

                if (bodyTf > 0 || headingTf > 0 || titleTf > 0) {
                    matchedTerms += 1
                    val weightedTf = ln(1.0 + bodyTf.toDouble()) +
                        headingTf.coerceAtMost(3) * 2.2 +
                        titleTf.coerceAtMost(2) * 0.8
                    score += weightedTf * idf
                }
            }

            if (matchedTerms == 0) continue

            val coverageRatio = matchedTerms.toDouble() / tokens.size.toDouble()
            score = score * (1.0 + 0.85 * coverageRatio) + matchedTerms * 0.75

            if (tokens.size >= 2 && (normBody.contains(normalizedQuery) || normHeading.contains(normalizedQuery))) {
                score += 2.5
            }

            hits.add(
                KnowledgeSearchHit(
                    packId = candidate.packId,
                    packTitle = candidate.packTitle,
                    sectionHeading = candidate.sectionHeading,
                    pageNumber = candidate.pageNumber,
                    excerpt = buildExcerpt(candidate.content, tokens),
                    score = score,
                ),
            )
        }

        return hits
            .sortedByDescending { it.score }
            .take(limit)
    }

    private fun countTokenMatches(words: List<String>, token: String): Int {
        var count = 0
        val allowPrefix = token.length >= 4
        for (word in words) {
            if (word == token || (allowPrefix && word.startsWith(token))) {
                count += 1
            }
        }
        return count
    }

    /** Returns full content if within budget, or a clean window centered around the first matching token. */
    fun buildExcerpt(content: String, tokens: List<String>): String {
        val trimmed = content.trim()
        if (trimmed.length <= MAX_EXCERPT_CHARS) return trimmed

        val lower = trimmed.lowercase(Locale.ROOT)
        var bestPos = -1
        for (token in tokens) {
            val idx = lower.indexOf(token)
            if (idx >= 0 && (bestPos < 0 || idx < bestPos)) {
                bestPos = idx
            }
        }

        if (bestPos < 0) {
            return trimmed.take(MAX_EXCERPT_CHARS - 1).trimEnd() + "…"
        }

        val halfWindow = MAX_EXCERPT_CHARS / 2
        var start = (bestPos - halfWindow).coerceAtLeast(0)
        var end = (start + MAX_EXCERPT_CHARS).coerceAtMost(trimmed.length)
        if (end - start < MAX_EXCERPT_CHARS) {
            start = (end - MAX_EXCERPT_CHARS).coerceAtLeast(0)
        }

        // Snap start/end to whitespace boundaries when slicing inside text
        if (start > 0) {
            val nextSpace = trimmed.indexOf(' ', start)
            if (nextSpace in start until minOf(start + 40, end)) {
                start = nextSpace + 1
            }
        }
        if (end < trimmed.length) {
            val prevSpace = trimmed.lastIndexOf(' ', end)
            if (prevSpace in maxOf(start + 40, end - 40)..end) {
                end = prevSpace
            }
        }

        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < trimmed.length) "…" else ""
        return prefix + trimmed.substring(start, end).trim() + suffix
    }
}
