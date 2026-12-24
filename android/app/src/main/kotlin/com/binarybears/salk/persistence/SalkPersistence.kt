package com.binarybears.salk.persistence

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.ChatTagColor
import com.binarybears.salk.core.domain.ChatTagIcon
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.ConversationSummary
import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.domain.UserMemoryFormatter
import com.binarybears.salk.core.domain.UserMemoryItem
import com.binarybears.salk.core.memory.ConversationMemory
import kotlinx.serialization.json.Json
import java.util.UUID

/** Local-only conversation record mirroring Salk's strictly on-device schema. */
data class ConversationRecord(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "New Chat",
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
    val modelId: String = ModelCatalog.defaultChatModel.id,
    val systemPrompt: String = AppPreferences.DEFAULT_SYSTEM_PROMPT,
    val estimatedTokens: Int = 0,
    val memorySummary: String? = null,
    val memoryStartID: String? = null,
    val compactionCount: Int = 0,
    val projectName: String? = null,
    val tagColorRaw: String? = null,
    val tagIconRaw: String? = null,
    val messages: List<ChatMessageRecord> = emptyList(),
) {
    val tagColor: ChatTagColor get() = ChatTagColor.fromRaw(tagColorRaw)
    val tagIcon: ChatTagIcon get() = ChatTagIcon.fromRaw(tagIconRaw)
    val memory: ConversationMemory
        get() = ConversationMemory(
            summary = memorySummary,
            firstRememberedID = memoryStartID,
            compactionCount = compactionCount,
        )

    val sortedMessages: List<ChatMessageRecord>
        get() = messages.sortedWith(
            compareBy<ChatMessageRecord> { it.orderIndex }
                .thenBy { it.createdAtEpochMs }
                .thenBy { it.id },
        )

    val lastMessagePreview: String
        get() {
            val last = sortedMessages.lastOrNull { it.content.isNotBlank() } ?: return "No messages yet"
            return last.content.replace("\n", " ").trim()
        }

    fun toSummary(): ConversationSummary = ConversationSummary(
        id = id,
        title = title,
        preview = lastMessagePreview,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
        messageCount = messages.size,
        modelID = modelId,
    )
}

/** Local-only chat message record. */
data class ChatMessageRecord(
    val id: String = UUID.randomUUID().toString(),
    val conversationId: String,
    val roleRaw: String,
    val content: String,
    val thinkingText: String? = null,
    val thinkingSeconds: Double? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val orderIndex: Int = 0,
    val tokensPerSecond: Double? = null,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val cachedTokens: Int? = null,
    val backendDevice: String? = null,
    val activeKVFormat: String? = null,
    val isVoiceOrigin: Boolean = false,
    val modelId: String? = null,
    val isError: Boolean = false,
) {
    val role: MessageRole get() = MessageRole.fromRaw(roleRaw)

    fun toChatTurn(): ChatTurn {
        val stats = tokensPerSecond?.let { tps ->
            GenerationStats(
                promptTokens = promptTokens ?: 0,
                completionTokens = completionTokens ?: 0,
                cachedTokens = cachedTokens ?: 0,
                tokensPerSecond = tps,
                backendDevice = backendDevice ?: "On-Device",
                activeKVFormat = activeKVFormat,
            )
        }
        return ChatTurn(
            id = id,
            role = role,
            content = content,
            thinkingContent = thinkingText,
            thinkingDuration = thinkingSeconds,
            createdAtEpochMs = createdAtEpochMs,
            stats = stats,
            isVoiceOrigin = isVoiceOrigin,
            isStreaming = false,
            errorMessage = if (isError) content else null,
        )
    }
}

/** Repository contract for strictly local conversation persistence (zero cloud sync). */
interface ConversationStore {
    fun fetchConversations(query: String = ""): List<ConversationRecord>
    fun fetchConversation(id: String): ConversationRecord?
    fun createConversation(
        title: String = "New Chat",
        modelId: String = ModelCatalog.defaultChatModel.id,
        systemPrompt: String = AppPreferences.DEFAULT_SYSTEM_PROMPT,
    ): ConversationRecord

    fun updateConversation(conversation: ConversationRecord)

    fun appendMessage(
        conversationId: String,
        id: String = UUID.randomUUID().toString(),
        role: MessageRole,
        content: String,
        thinkingText: String? = null,
        thinkingSeconds: Double? = null,
        stats: GenerationStats? = null,
        isVoiceOrigin: Boolean = false,
        modelId: String? = null,
        isError: Boolean = false,
    ): ChatMessageRecord

    fun removeMessages(ids: Set<String>, conversationId: String)
    fun deleteConversation(conversationId: String): String
    fun deleteAllConversations(): List<String>

    // Personal on-device user memory (section-organized facts created by the LLM)
    fun fetchMemoryItems(): List<UserMemoryItem>
    fun upsertMemoryItem(section: String, fact: String): UserMemoryItem
    fun deleteMemoryItem(id: String)
    fun deleteMemorySection(section: String)
    fun deleteAllMemory()
}

/**
 * Local-only SQLite persistence store (`salk_local.db`) with foreign-key cascade and WAL mode.
 * Excluded from Android Auto Backup and device-to-device transfer via manifest rules.
 */
class SqliteConversationStore(context: Context, dbName: String = DB_NAME) : ConversationStore {
    private val helper = SalkSqliteHelper(context.applicationContext, dbName)

    @Synchronized
    override fun fetchConversations(query: String): List<ConversationRecord> {
        val db = helper.readableDatabase
        val all = readAllConversations(db)
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return all
        val lowered = trimmed.lowercase()
        return all.filter { convo ->
            convo.title.lowercase().contains(lowered) ||
                convo.messages.any { it.content.lowercase().contains(lowered) }
        }
    }

    @Synchronized
    override fun fetchConversation(id: String): ConversationRecord? {
        val db = helper.readableDatabase
        val convos = readAllConversations(db, singleId = id)
        return convos.firstOrNull()
    }

    @Synchronized
    override fun createConversation(
        title: String,
        modelId: String,
        systemPrompt: String,
    ): ConversationRecord {
        val now = System.currentTimeMillis()
        val record = ConversationRecord(
            id = UUID.randomUUID().toString(),
            title = title,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            modelId = modelId,
            systemPrompt = systemPrompt,
        )
        val db = helper.writableDatabase
        db.insertOrThrow(TABLE_CONVERSATIONS, null, record.toContentValues())
        return record
    }

    @Synchronized
    override fun updateConversation(conversation: ConversationRecord) {
        val db = helper.writableDatabase
        db.update(
            TABLE_CONVERSATIONS,
            conversation.toContentValues(),
            "id = ?",
            arrayOf(conversation.id),
        )
    }

    @Synchronized
    override fun appendMessage(
        conversationId: String,
        id: String,
        role: MessageRole,
        content: String,
        thinkingText: String?,
        thinkingSeconds: Double?,
        stats: GenerationStats?,
        isVoiceOrigin: Boolean,
        modelId: String?,
        isError: Boolean,
    ): ChatMessageRecord {
        val db = helper.writableDatabase
        val now = System.currentTimeMillis()
        var nextOrder = 0
        db.rawQuery(
            "SELECT COALESCE(MAX(order_index), -1) + 1 FROM $TABLE_MESSAGES WHERE conversation_id = ?",
            arrayOf(conversationId),
        ).use { cursor ->
            if (cursor.moveToFirst()) nextOrder = cursor.getInt(0)
        }
        val msg = ChatMessageRecord(
            id = id,
            conversationId = conversationId,
            roleRaw = role.rawValue,
            content = content,
            thinkingText = thinkingText,
            thinkingSeconds = thinkingSeconds,
            createdAtEpochMs = now,
            orderIndex = nextOrder,
            tokensPerSecond = stats?.tokensPerSecond,
            promptTokens = stats?.promptTokens,
            completionTokens = stats?.completionTokens,
            cachedTokens = stats?.cachedTokens,
            backendDevice = stats?.backendDevice,
            activeKVFormat = stats?.activeKVFormat,
            isVoiceOrigin = isVoiceOrigin,
            modelId = modelId,
            isError = isError,
        )
        db.beginTransaction()
        try {
            db.insertWithOnConflict(
                TABLE_MESSAGES,
                null,
                msg.toContentValues(),
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            val touch = ContentValues().apply { put("updated_at", now) }
            db.update(TABLE_CONVERSATIONS, touch, "id = ?", arrayOf(conversationId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return msg
    }

    @Synchronized
    override fun removeMessages(ids: Set<String>, conversationId: String) {
        if (ids.isEmpty()) return
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            for (msgId in ids) {
                db.delete(
                    TABLE_MESSAGES,
                    "id = ? AND conversation_id = ?",
                    arrayOf(msgId, conversationId),
                )
            }
            val touch = ContentValues().apply { put("updated_at", System.currentTimeMillis()) }
            db.update(TABLE_CONVERSATIONS, touch, "id = ?", arrayOf(conversationId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    override fun deleteConversation(conversationId: String): String {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE_MESSAGES, "conversation_id = ?", arrayOf(conversationId))
            db.delete(TABLE_CONVERSATIONS, "id = ?", arrayOf(conversationId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return conversationId
    }

    @Synchronized
    override fun deleteAllConversations(): List<String> {
        val db = helper.writableDatabase
        val ids = ArrayList<String>()
        db.rawQuery("SELECT id FROM $TABLE_CONVERSATIONS", null).use { cursor ->
            while (cursor.moveToNext()) ids.add(cursor.getString(0))
        }
        db.beginTransaction()
        try {
            db.delete(TABLE_MESSAGES, null, null)
            db.delete(TABLE_CONVERSATIONS, null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return ids
    }

    private fun readAllConversations(db: SQLiteDatabase, singleId: String? = null): List<ConversationRecord> {
        val messagesByConvo = HashMap<String, MutableList<ChatMessageRecord>>()
        val msgSql = if (singleId != null) {
            "SELECT id, conversation_id, role_raw, content, thinking_text, thinking_seconds, created_at, order_index, " +
                "tokens_per_second, prompt_tokens, completion_tokens, cached_tokens, backend_device, active_kv_format, " +
                "is_voice_origin, model_id, is_error FROM $TABLE_MESSAGES WHERE conversation_id = ? " +
                "ORDER BY order_index ASC, created_at ASC, id ASC"
        } else {
            "SELECT id, conversation_id, role_raw, content, thinking_text, thinking_seconds, created_at, order_index, " +
                "tokens_per_second, prompt_tokens, completion_tokens, cached_tokens, backend_device, active_kv_format, " +
                "is_voice_origin, model_id, is_error FROM $TABLE_MESSAGES " +
                "ORDER BY order_index ASC, created_at ASC, id ASC"
        }
        val msgArgs = singleId?.let { arrayOf(it) }
        db.rawQuery(msgSql, msgArgs).use { c ->
            while (c.moveToNext()) {
                val convoId = c.getString(1)
                val msg = ChatMessageRecord(
                    id = c.getString(0),
                    conversationId = convoId,
                    roleRaw = c.getString(2),
                    content = c.getString(3),
                    thinkingText = if (c.isNull(4)) null else c.getString(4),
                    thinkingSeconds = if (c.isNull(5)) null else c.getDouble(5),
                    createdAtEpochMs = c.getLong(6),
                    orderIndex = c.getInt(7),
                    tokensPerSecond = if (c.isNull(8)) null else c.getDouble(8),
                    promptTokens = if (c.isNull(9)) null else c.getInt(9),
                    completionTokens = if (c.isNull(10)) null else c.getInt(10),
                    cachedTokens = if (c.isNull(11)) null else c.getInt(11),
                    backendDevice = if (c.isNull(12)) null else c.getString(12),
                    activeKVFormat = if (c.isNull(13)) null else c.getString(13),
                    isVoiceOrigin = c.getInt(14) != 0,
                    modelId = if (c.isNull(15)) null else c.getString(15),
                    isError = c.getInt(16) != 0,
                )
                messagesByConvo.getOrPut(convoId) { ArrayList() }.add(msg)
            }
        }

        val convoSql = if (singleId != null) {
            "SELECT id, title, created_at, updated_at, model_id, system_prompt, estimated_tokens, " +
                "memory_summary, memory_start_id, compaction_count, project_name, tag_color, tag_icon " +
                "FROM $TABLE_CONVERSATIONS WHERE id = ?"
        } else {
            "SELECT id, title, created_at, updated_at, model_id, system_prompt, estimated_tokens, " +
                "memory_summary, memory_start_id, compaction_count, project_name, tag_color, tag_icon " +
                "FROM $TABLE_CONVERSATIONS ORDER BY updated_at DESC"
        }
        val result = ArrayList<ConversationRecord>()
        db.rawQuery(convoSql, msgArgs).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                result.add(
                    ConversationRecord(
                        id = id,
                        title = c.getString(1),
                        createdAtEpochMs = c.getLong(2),
                        updatedAtEpochMs = c.getLong(3),
                        modelId = c.getString(4),
                        systemPrompt = c.getString(5),
                        estimatedTokens = c.getInt(6),
                        memorySummary = if (c.isNull(7)) null else c.getString(7),
                        memoryStartID = if (c.isNull(8)) null else c.getString(8),
                        compactionCount = c.getInt(9),
                        projectName = if (c.isNull(10)) null else c.getString(10),
                        tagColorRaw = if (c.isNull(11)) null else c.getString(11),
                        tagIconRaw = if (c.isNull(12)) null else c.getString(12),
                        messages = messagesByConvo[id].orEmpty(),
                    ),
                )
            }
        }
        return result
    }

    @Synchronized
    override fun fetchMemoryItems(): List<UserMemoryItem> {
        val db = helper.readableDatabase
        val items = ArrayList<UserMemoryItem>()
        db.rawQuery(
            "SELECT id, section, fact, created_at, updated_at FROM $TABLE_USER_MEMORY ORDER BY updated_at DESC",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                items.add(
                    UserMemoryItem(
                        id = cursor.getString(0),
                        section = cursor.getString(1),
                        fact = cursor.getString(2),
                        createdAtEpochMs = cursor.getLong(3),
                        updatedAtEpochMs = cursor.getLong(4),
                    ),
                )
            }
        }
        return items
    }

    @Synchronized
    override fun upsertMemoryItem(section: String, fact: String): UserMemoryItem {
        val cleanSection = UserMemoryFormatter.normalizeSection(section)
        val cleanFact = UserMemoryFormatter.normalizeFact(fact)
        require(cleanFact.isNotEmpty()) { "Memory fact must not be blank" }

        val db = helper.writableDatabase
        val now = System.currentTimeMillis()
        // Deduplicate case-insensitively within the same section.
        var existingId: String? = null
        var existingCreated = now
        db.rawQuery(
            "SELECT id, created_at FROM $TABLE_USER_MEMORY WHERE LOWER(section) = LOWER(?) AND LOWER(fact) = LOWER(?) LIMIT 1",
            arrayOf(cleanSection, cleanFact),
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                existingId = cursor.getString(0)
                existingCreated = cursor.getLong(1)
            }
        }
        val item = UserMemoryItem(
            id = existingId ?: UUID.randomUUID().toString(),
            section = cleanSection,
            fact = cleanFact,
            createdAtEpochMs = existingCreated,
            updatedAtEpochMs = now,
        )
        val cv = ContentValues().apply {
            put("id", item.id)
            put("section", item.section)
            put("fact", item.fact)
            put("created_at", item.createdAtEpochMs)
            put("updated_at", item.updatedAtEpochMs)
        }
        db.insertWithOnConflict(TABLE_USER_MEMORY, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return item
    }

    @Synchronized
    override fun deleteMemoryItem(id: String) {
        helper.writableDatabase.delete(TABLE_USER_MEMORY, "id = ?", arrayOf(id))
    }

    @Synchronized
    override fun deleteMemorySection(section: String) {
        val normalized = UserMemoryFormatter.normalizeSection(section)
        helper.writableDatabase.delete(
            TABLE_USER_MEMORY,
            "LOWER(section) = LOWER(?)",
            arrayOf(normalized),
        )
    }

    @Synchronized
    override fun deleteAllMemory() {
        helper.writableDatabase.delete(TABLE_USER_MEMORY, null, null)
    }

    private fun ConversationRecord.toContentValues(): ContentValues = ContentValues().apply {
        put("id", id)
        put("title", title)
        put("created_at", createdAtEpochMs)
        put("updated_at", updatedAtEpochMs)
        put("model_id", modelId)
        put("system_prompt", systemPrompt)
        put("estimated_tokens", estimatedTokens)
        put("memory_summary", memorySummary)
        put("memory_start_id", memoryStartID)
        put("compaction_count", compactionCount)
        put("project_name", projectName)
        put("tag_color", tagColorRaw)
        put("tag_icon", tagIconRaw)
    }

    private fun ChatMessageRecord.toContentValues(): ContentValues = ContentValues().apply {
        put("id", id)
        put("conversation_id", conversationId)
        put("role_raw", roleRaw)
        put("content", content)
        put("thinking_text", thinkingText)
        put("thinking_seconds", thinkingSeconds)
        put("created_at", createdAtEpochMs)
        put("order_index", orderIndex)
        put("tokens_per_second", tokensPerSecond)
        put("prompt_tokens", promptTokens)
        put("completion_tokens", completionTokens)
        put("cached_tokens", cachedTokens)
        put("backend_device", backendDevice)
        put("active_kv_format", activeKVFormat)
        put("is_voice_origin", if (isVoiceOrigin) 1 else 0)
        put("model_id", modelId)
        put("is_error", if (isError) 1 else 0)
    }

    private class SalkSqliteHelper(context: Context, dbName: String) :
        SQLiteOpenHelper(context, dbName, null, DB_VERSION) {

        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            db.setForeignKeyConstraintsEnabled(true)
            db.enableWriteAheadLogging()
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE $TABLE_CONVERSATIONS (
                    id TEXT PRIMARY KEY NOT NULL,
                    title TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    model_id TEXT NOT NULL,
                    system_prompt TEXT NOT NULL,
                    estimated_tokens INTEGER NOT NULL DEFAULT 0,
                    memory_summary TEXT,
                    memory_start_id TEXT,
                    compaction_count INTEGER NOT NULL DEFAULT 0,
                    project_name TEXT,
                    tag_color TEXT,
                    tag_icon TEXT
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE $TABLE_MESSAGES (
                    id TEXT PRIMARY KEY NOT NULL,
                    conversation_id TEXT NOT NULL,
                    role_raw TEXT NOT NULL,
                    content TEXT NOT NULL,
                    thinking_text TEXT,
                    thinking_seconds REAL,
                    created_at INTEGER NOT NULL,
                    order_index INTEGER NOT NULL,
                    tokens_per_second REAL,
                    prompt_tokens INTEGER,
                    completion_tokens INTEGER,
                    cached_tokens INTEGER,
                    backend_device TEXT,
                    active_kv_format TEXT,
                    is_voice_origin INTEGER NOT NULL DEFAULT 0,
                    model_id TEXT,
                    is_error INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY(conversation_id) REFERENCES $TABLE_CONVERSATIONS(id) ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX idx_messages_convo_order ON $TABLE_MESSAGES(conversation_id, order_index)")
            createUserMemoryTable(db)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                createUserMemoryTable(db)
            }
            if (oldVersion < 3) {
                runCatching { db.execSQL("ALTER TABLE $TABLE_CONVERSATIONS ADD COLUMN project_name TEXT") }
                runCatching { db.execSQL("ALTER TABLE $TABLE_CONVERSATIONS ADD COLUMN tag_color TEXT") }
                runCatching { db.execSQL("ALTER TABLE $TABLE_CONVERSATIONS ADD COLUMN tag_icon TEXT") }
            }
        }

        private fun createUserMemoryTable(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $TABLE_USER_MEMORY (
                    id TEXT PRIMARY KEY NOT NULL,
                    section TEXT NOT NULL,
                    fact TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_user_memory_section ON $TABLE_USER_MEMORY(section, updated_at)",
            )
        }
    }

    companion object {
        const val DB_NAME = "salk_local.db"
        private const val DB_VERSION = 3
        private const val TABLE_CONVERSATIONS = "conversations"
        private const val TABLE_MESSAGES = "messages"
        private const val TABLE_USER_MEMORY = "user_memory"
    }
}

/** Deterministic in-memory conversation store for fast unit tests and previews. */
class InMemoryConversationStore : ConversationStore {
    private val conversations = LinkedHashMap<String, ConversationRecord>()
    private val memoryItems = LinkedHashMap<String, UserMemoryItem>()

    @Synchronized
    override fun fetchConversations(query: String): List<ConversationRecord> {
        val sorted = conversations.values.sortedByDescending { it.updatedAtEpochMs }
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return sorted
        val lowered = trimmed.lowercase()
        return sorted.filter { convo ->
            convo.title.lowercase().contains(lowered) ||
                convo.messages.any { it.content.lowercase().contains(lowered) }
        }
    }

    @Synchronized
    override fun fetchConversation(id: String): ConversationRecord? = conversations[id]

    @Synchronized
    override fun createConversation(
        title: String,
        modelId: String,
        systemPrompt: String,
    ): ConversationRecord {
        val now = System.currentTimeMillis()
        val convo = ConversationRecord(
            id = UUID.randomUUID().toString(),
            title = title,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            modelId = modelId,
            systemPrompt = systemPrompt,
        )
        conversations[convo.id] = convo
        return convo
    }

    @Synchronized
    override fun updateConversation(conversation: ConversationRecord) {
        val existing = conversations[conversation.id]
        conversations[conversation.id] = conversation.copy(
            messages = existing?.messages ?: conversation.messages,
        )
    }

    @Synchronized
    override fun appendMessage(
        conversationId: String,
        id: String,
        role: MessageRole,
        content: String,
        thinkingText: String?,
        thinkingSeconds: Double?,
        stats: GenerationStats?,
        isVoiceOrigin: Boolean,
        modelId: String?,
        isError: Boolean,
    ): ChatMessageRecord {
        val convo = conversations[conversationId]
            ?: error("Conversation $conversationId not found")
        val nextOrder = (convo.messages.maxOfOrNull { it.orderIndex } ?: -1) + 1
        val now = System.currentTimeMillis()
        val msg = ChatMessageRecord(
            id = id,
            conversationId = conversationId,
            roleRaw = role.rawValue,
            content = content,
            thinkingText = thinkingText,
            thinkingSeconds = thinkingSeconds,
            createdAtEpochMs = now,
            orderIndex = nextOrder,
            tokensPerSecond = stats?.tokensPerSecond,
            promptTokens = stats?.promptTokens,
            completionTokens = stats?.completionTokens,
            cachedTokens = stats?.cachedTokens,
            backendDevice = stats?.backendDevice,
            activeKVFormat = stats?.activeKVFormat,
            isVoiceOrigin = isVoiceOrigin,
            modelId = modelId,
            isError = isError,
        )
        val filtered = convo.messages.filterNot { it.id == id }
        conversations[conversationId] = convo.copy(
            updatedAtEpochMs = now,
            messages = filtered + msg,
        )
        return msg
    }

    @Synchronized
    override fun removeMessages(ids: Set<String>, conversationId: String) {
        val convo = conversations[conversationId] ?: return
        conversations[conversationId] = convo.copy(
            updatedAtEpochMs = System.currentTimeMillis(),
            messages = convo.messages.filterNot { it.id in ids },
        )
    }

    @Synchronized
    override fun deleteConversation(conversationId: String): String {
        conversations.remove(conversationId)
        return conversationId
    }

    @Synchronized
    override fun deleteAllConversations(): List<String> {
        val ids = conversations.keys.toList()
        conversations.clear()
        return ids
    }

    @Synchronized
    override fun fetchMemoryItems(): List<UserMemoryItem> =
        memoryItems.values.sortedByDescending { it.updatedAtEpochMs }

    @Synchronized
    override fun upsertMemoryItem(section: String, fact: String): UserMemoryItem {
        val cleanSection = UserMemoryFormatter.normalizeSection(section)
        val cleanFact = UserMemoryFormatter.normalizeFact(fact)
        require(cleanFact.isNotEmpty()) { "Memory fact must not be blank" }
        val now = System.currentTimeMillis()
        val existing = memoryItems.values.firstOrNull {
            it.section.equals(cleanSection, ignoreCase = true) && it.fact.equals(cleanFact, ignoreCase = true)
        }
        val item = UserMemoryItem(
            id = existing?.id ?: UUID.randomUUID().toString(),
            section = cleanSection,
            fact = cleanFact,
            createdAtEpochMs = existing?.createdAtEpochMs ?: now,
            updatedAtEpochMs = now,
        )
        memoryItems[item.id] = item
        return item
    }

    @Synchronized
    override fun deleteMemoryItem(id: String) {
        memoryItems.remove(id)
    }

    @Synchronized
    override fun deleteMemorySection(section: String) {
        val normalized = UserMemoryFormatter.normalizeSection(section)
        memoryItems.entries.removeAll { it.value.section.equals(normalized, ignoreCase = true) }
    }

    @Synchronized
    override fun deleteAllMemory() {
        memoryItems.clear()
    }
}

/** Interface for strictly local preference storage. */
interface PreferencesStore {
    fun load(): AppPreferences
    fun save(preferences: AppPreferences)
    fun reset()
    fun isVoiceHintDismissed(): Boolean
    fun setVoiceHintDismissed(dismissed: Boolean)
}

/** On-device JSON preference storage backed by Android SharedPreferences (strictly local, zero backup). */
class SalkPreferencesStore(context: Context) : PreferencesStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    override fun load(): AppPreferences {
        val raw = prefs.getString(KEY_PREFERENCES, null) ?: return AppPreferences()
        return runCatching { json.decodeFromString<AppPreferences>(raw) }.getOrDefault(AppPreferences())
    }

    override fun save(preferences: AppPreferences) {
        runCatching {
            val encoded = json.encodeToString(AppPreferences.serializer(), preferences)
            prefs.edit().putString(KEY_PREFERENCES, encoded).apply()
        }
    }

    override fun reset() {
        prefs.edit().remove(KEY_PREFERENCES).apply()
    }

    override fun isVoiceHintDismissed(): Boolean = prefs.getBoolean(KEY_VOICE_HINT_DISMISSED, false)

    override fun setVoiceHintDismissed(dismissed: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_HINT_DISMISSED, dismissed).apply()
    }

    companion object {
        private const val PREFS_FILE = "com.binarybears.salk.preferences.v1"
        private const val KEY_PREFERENCES = "app_preferences_json"
        private const val KEY_VOICE_HINT_DISMISSED = "voice_hint_dismissed"
    }
}

/** In-memory preferences store for unit tests. */
class InMemoryPreferencesStore(initial: AppPreferences = AppPreferences()) : PreferencesStore {
    private var current: AppPreferences = initial
    private var voiceHintDismissed: Boolean = false

    override fun load(): AppPreferences = current
    override fun save(preferences: AppPreferences) { current = preferences }
    override fun reset() { current = AppPreferences() }
    override fun isVoiceHintDismissed(): Boolean = voiceHintDismissed
    override fun setVoiceHintDismissed(dismissed: Boolean) { voiceHintDismissed = dismissed }
}
