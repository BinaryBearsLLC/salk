import Foundation
import SalkCore
import SQLite3

/// Local-only SQLite3 + FTS5 BM25 store for offline Knowledge Packs and searchable chunks.
/// Zero external dependencies — uses Apple's built-in `libsqlite3` (`import SQLite3`).
public actor SqliteKnowledgeStore {
    private nonisolated(unsafe) var db: OpaquePointer?
    private let databaseURL: URL
    private let sqliteTransient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

    public init(databaseURL: URL? = nil) {
        if let databaseURL {
            self.databaseURL = databaseURL
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory
            let dir = appSupport.appendingPathComponent("SalkKnowledge", isDirectory: true)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            self.databaseURL = dir.appendingPathComponent("salk_knowledge.sqlite")
        }
    }

    deinit {
        if let db {
            sqlite3_close(db)
        }
    }

    private func ensureOpen() -> OpaquePointer? {
        if let db { return db }
        try? FileManager.default.createDirectory(
            at: databaseURL.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        var handle: OpaquePointer?
        guard sqlite3_open(databaseURL.path, &handle) == SQLITE_OK, let handle else {
            if let handle { sqlite3_close(handle) }
            return nil
        }
        self.db = handle
        exec(handle, "PRAGMA journal_mode=WAL;")
        exec(handle, "PRAGMA foreign_keys=ON;")
        exec(
            handle,
            """
            CREATE TABLE IF NOT EXISTS knowledge_packs (
                id TEXT PRIMARY KEY NOT NULL,
                title TEXT NOT NULL,
                source_type TEXT NOT NULL,
                description TEXT NOT NULL,
                chunk_count INTEGER NOT NULL,
                total_chars INTEGER NOT NULL,
                is_enabled INTEGER NOT NULL,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            );
            """
        )
        exec(
            handle,
            """
            CREATE TABLE IF NOT EXISTS knowledge_chunks (
                id TEXT PRIMARY KEY NOT NULL,
                pack_id TEXT NOT NULL,
                pack_title TEXT NOT NULL,
                section_title TEXT NOT NULL,
                page_number INTEGER,
                content TEXT NOT NULL,
                order_index INTEGER NOT NULL,
                image_refs_json TEXT NOT NULL,
                FOREIGN KEY(pack_id) REFERENCES knowledge_packs(id) ON DELETE CASCADE
            );
            """
        )
        exec(
            handle,
            "CREATE INDEX IF NOT EXISTS idx_chunks_pack_order ON knowledge_chunks(pack_id, order_index);"
        )
        exec(
            handle,
            """
            CREATE VIRTUAL TABLE IF NOT EXISTS knowledge_chunks_fts USING fts5(
                chunk_id UNINDEXED,
                pack_id UNINDEXED,
                pack_title,
                section_title,
                content,
                tokenize='porter unicode61'
            );
            """
        )
        return handle
    }

    public func listPacks() -> [KnowledgePack] {
        guard let db = ensureOpen() else { return [] }
        let sql = """
            SELECT id, title, source_type, description, chunk_count, total_chars, is_enabled, created_at_ms, updated_at_ms
            FROM knowledge_packs
            ORDER BY updated_at_ms DESC;
            """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return [] }
        defer { sqlite3_finalize(stmt) }

        var packs: [KnowledgePack] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            let id = columnText(stmt, 0)
            let title = columnText(stmt, 1)
            let sourceType = columnText(stmt, 2)
            let description = columnText(stmt, 3)
            let chunkCount = Int(sqlite3_column_int(stmt, 4))
            let totalChars = Int(sqlite3_column_int(stmt, 5))
            let isEnabled = sqlite3_column_int(stmt, 6) != 0
            let createdMs = sqlite3_column_int64(stmt, 7)
            let updatedMs = sqlite3_column_int64(stmt, 8)
            packs.append(
                KnowledgePack(
                    id: id,
                    title: title,
                    sourceType: sourceType,
                    description: description,
                    chunkCount: chunkCount,
                    totalChars: totalChars,
                    isEnabled: isEnabled,
                    createdAt: Date(timeIntervalSince1970: Double(createdMs) / 1000.0),
                    updatedAt: Date(timeIntervalSince1970: Double(updatedMs) / 1000.0)
                )
            )
        }
        return packs
    }

    public func listActivePacks() -> [KnowledgePack] {
        listPacks().filter(\.isEnabled)
    }

    public func chunksForPack(packId: String) -> [KnowledgeChunk] {
        guard let db = ensureOpen() else { return [] }
        let sql = """
            SELECT id, pack_id, pack_title, section_title, page_number, content, order_index, image_refs_json
            FROM knowledge_chunks
            WHERE pack_id = ?
            ORDER BY order_index ASC;
            """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return [] }
        defer { sqlite3_finalize(stmt) }
        bindText(stmt, 1, packId)

        var chunks: [KnowledgeChunk] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            let page: Int? = sqlite3_column_type(stmt, 4) == SQLITE_NULL ? nil : Int(sqlite3_column_int(stmt, 4))
            let refsJson = columnText(stmt, 7)
            let imageRefs = (try? JSONDecoder().decode([String].self, from: Data(refsJson.utf8))) ?? []
            chunks.append(
                KnowledgeChunk(
                    id: columnText(stmt, 0),
                    packId: columnText(stmt, 1),
                    packTitle: columnText(stmt, 2),
                    sectionTitle: columnText(stmt, 3),
                    pageNumber: page,
                    content: columnText(stmt, 5),
                    orderIndex: Int(sqlite3_column_int(stmt, 6)),
                    imageRefs: imageRefs
                )
            )
        }
        return chunks
    }

    public func savePack(_ pack: KnowledgePack, chunks: [KnowledgeChunk]) {
        guard let db = ensureOpen() else { return }
        exec(db, "BEGIN IMMEDIATE TRANSACTION;")
        defer { exec(db, "COMMIT;") }

        deletePackLocked(db, packId: pack.id)

        let insertPackSQL = """
            INSERT INTO knowledge_packs
                (id, title, source_type, description, chunk_count, total_chars, is_enabled, created_at_ms, updated_at_ms)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?);
            """
        var packStmt: OpaquePointer?
        if sqlite3_prepare_v2(db, insertPackSQL, -1, &packStmt, nil) == SQLITE_OK, let packStmt {
            defer { sqlite3_finalize(packStmt) }
            bindText(packStmt, 1, pack.id)
            bindText(packStmt, 2, pack.title)
            bindText(packStmt, 3, pack.sourceType)
            bindText(packStmt, 4, pack.description)
            sqlite3_bind_int(packStmt, 5, Int32(chunks.count))
            sqlite3_bind_int(packStmt, 6, Int32(chunks.reduce(0) { $0 + $1.content.count }))
            sqlite3_bind_int(packStmt, 7, pack.isEnabled ? 1 : 0)
            sqlite3_bind_int64(packStmt, 8, Int64(pack.createdAt.timeIntervalSince1970 * 1000.0))
            sqlite3_bind_int64(packStmt, 9, Int64(pack.updatedAt.timeIntervalSince1970 * 1000.0))
            sqlite3_step(packStmt)
        }

        let insertChunkSQL = """
            INSERT INTO knowledge_chunks
                (id, pack_id, pack_title, section_title, page_number, content, order_index, image_refs_json)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?);
            """
        let insertFtsSQL = """
            INSERT INTO knowledge_chunks_fts (chunk_id, pack_id, pack_title, section_title, content)
            VALUES (?, ?, ?, ?, ?);
            """
        var chunkStmt: OpaquePointer?
        var ftsStmt: OpaquePointer?
        if sqlite3_prepare_v2(db, insertChunkSQL, -1, &chunkStmt, nil) == SQLITE_OK,
           sqlite3_prepare_v2(db, insertFtsSQL, -1, &ftsStmt, nil) == SQLITE_OK,
           let chunkStmt, let ftsStmt
        {
            defer {
                sqlite3_finalize(chunkStmt)
                sqlite3_finalize(ftsStmt)
            }
            let encoder = JSONEncoder()
            for (idx, chunk) in chunks.enumerated() {
                sqlite3_reset(chunkStmt)
                sqlite3_clear_bindings(chunkStmt)
                bindText(chunkStmt, 1, chunk.id)
                bindText(chunkStmt, 2, pack.id)
                bindText(chunkStmt, 3, pack.title)
                bindText(chunkStmt, 4, chunk.sectionTitle)
                if let page = chunk.pageNumber {
                    sqlite3_bind_int(chunkStmt, 5, Int32(page))
                } else {
                    sqlite3_bind_null(chunkStmt, 5)
                }
                bindText(chunkStmt, 6, chunk.content)
                sqlite3_bind_int(chunkStmt, 7, Int32(idx))
                let refsJson = (try? String(decoding: encoder.encode(chunk.imageRefs), as: UTF8.self)) ?? "[]"
                bindText(chunkStmt, 8, refsJson)
                sqlite3_step(chunkStmt)

                sqlite3_reset(ftsStmt)
                sqlite3_clear_bindings(ftsStmt)
                bindText(ftsStmt, 1, chunk.id)
                bindText(ftsStmt, 2, pack.id)
                bindText(ftsStmt, 3, pack.title)
                bindText(ftsStmt, 4, chunk.sectionTitle)
                bindText(ftsStmt, 5, chunk.content)
                sqlite3_step(ftsStmt)
            }
        }
    }

    public func setPackEnabled(packId: String, enabled: Bool) {
        guard let db = ensureOpen() else { return }
        let sql = "UPDATE knowledge_packs SET is_enabled = ?, updated_at_ms = ? WHERE id = ?;"
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return }
        defer { sqlite3_finalize(stmt) }
        sqlite3_bind_int(stmt, 1, enabled ? 1 : 0)
        sqlite3_bind_int64(stmt, 2, Int64(Date().timeIntervalSince1970 * 1000.0))
        bindText(stmt, 3, packId)
        sqlite3_step(stmt)
    }

    public func deletePack(packId: String) {
        guard let db = ensureOpen() else { return }
        exec(db, "BEGIN IMMEDIATE TRANSACTION;")
        defer { exec(db, "COMMIT;") }
        deletePackLocked(db, packId: packId)
    }

    public func search(query: String, packTitleFilter: String? = nil, limit: Int = 5) -> KnowledgeSearchResponse {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let activePacks = listActivePacks()
        let filteredPacks: [KnowledgePack]
        if let filter = packTitleFilter?.trimmingCharacters(in: .whitespacesAndNewlines), !filter.isEmpty {
            let matches = activePacks.filter { $0.title.localizedCaseInsensitiveContains(filter) }
            filteredPacks = matches.isEmpty ? activePacks : matches
        } else {
            filteredPacks = activePacks
        }

        guard !trimmed.isEmpty, !filteredPacks.isEmpty, let db = ensureOpen() else {
            return KnowledgeSearchResponse(
                query: trimmed,
                hits: [],
                searchedPackCount: filteredPacks.count,
                searchedPackTitles: filteredPacks.map(\.title)
            )
        }

        let allowedPackIds = Set(filteredPacks.map(\.id))
        let maxHits = max(1, min(12, limit))

        var hits = searchFTS5(db: db, query: trimmed, allowedPackIds: allowedPackIds, limit: maxHits)
        if hits.isEmpty {
            hits = searchLikeFallback(db: db, query: trimmed, allowedPackIds: allowedPackIds, limit: maxHits)
        }

        return KnowledgeSearchResponse(
            query: trimmed,
            hits: hits,
            searchedPackCount: filteredPacks.count,
            searchedPackTitles: filteredPacks.map(\.title)
        )
    }

    // MARK: - Private SQLite Helpers

    private func searchFTS5(
        db: OpaquePointer,
        query: String,
        allowedPackIds: Set<String>,
        limit: Int
    ) -> [KnowledgeSearchHit] {
        let tokens = query
            .lowercased()
            .split { !$0.isLetter && !$0.isNumber }
            .map(String.init)
            .filter { $0.count >= 2 }
        guard !tokens.isEmpty else { return [] }

        let ftsExpr = tokens.prefix(8).map { "\"\($0)\"*" }.joined(separator: " OR ")
        let sql = """
            SELECT c.pack_id, c.pack_title, c.section_title, c.page_number, c.content, bm25(knowledge_chunks_fts) AS rank
            FROM knowledge_chunks_fts
            JOIN knowledge_chunks c ON c.id = knowledge_chunks_fts.chunk_id
            JOIN knowledge_packs p ON p.id = c.pack_id
            WHERE p.is_enabled = 1 AND knowledge_chunks_fts MATCH ?
            ORDER BY rank ASC
            LIMIT ?;
            """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return [] }
        defer { sqlite3_finalize(stmt) }
        bindText(stmt, 1, ftsExpr)
        sqlite3_bind_int(stmt, 2, Int32(limit * 4))

        var hits: [KnowledgeSearchHit] = []
        while sqlite3_step(stmt) == SQLITE_ROW && hits.count < limit {
            let packId = columnText(stmt, 0)
            guard allowedPackIds.contains(packId) else { continue }
            let page: Int? = sqlite3_column_type(stmt, 3) == SQLITE_NULL ? nil : Int(sqlite3_column_int(stmt, 3))
            let content = columnText(stmt, 4)
            let rank = sqlite3_column_double(stmt, 5)
            hits.append(
                KnowledgeSearchHit(
                    packId: packId,
                    packTitle: columnText(stmt, 1),
                    sectionTitle: columnText(stmt, 2),
                    pageNumber: page,
                    excerpt: KnowledgeChunker.extractCleanExcerpt(content: content, query: query),
                    score: -rank
                )
            )
        }
        return hits
    }

    private func searchLikeFallback(
        db: OpaquePointer,
        query: String,
        allowedPackIds: Set<String>,
        limit: Int
    ) -> [KnowledgeSearchHit] {
        let terms = query
            .lowercased()
            .split { !$0.isLetter && !$0.isNumber }
            .map(String.init)
            .filter { $0.count >= 2 }
        let primary = terms.first ?? query.lowercased()
        guard !primary.isEmpty else { return [] }

        let sql = """
            SELECT c.pack_id, c.pack_title, c.section_title, c.page_number, c.content
            FROM knowledge_chunks c
            JOIN knowledge_packs p ON p.id = c.pack_id
            WHERE p.is_enabled = 1 AND (LOWER(c.content) LIKE ? OR LOWER(c.section_title) LIKE ?)
            LIMIT ?;
            """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return [] }
        defer { sqlite3_finalize(stmt) }
        let pattern = "%\(primary)%"
        bindText(stmt, 1, pattern)
        bindText(stmt, 2, pattern)
        sqlite3_bind_int(stmt, 3, Int32(limit * 4))

        var hits: [KnowledgeSearchHit] = []
        while sqlite3_step(stmt) == SQLITE_ROW && hits.count < limit {
            let packId = columnText(stmt, 0)
            guard allowedPackIds.contains(packId) else { continue }
            let page: Int? = sqlite3_column_type(stmt, 3) == SQLITE_NULL ? nil : Int(sqlite3_column_int(stmt, 3))
            let content = columnText(stmt, 4)
            hits.append(
                KnowledgeSearchHit(
                    packId: packId,
                    packTitle: columnText(stmt, 1),
                    sectionTitle: columnText(stmt, 2),
                    pageNumber: page,
                    excerpt: KnowledgeChunker.extractCleanExcerpt(content: content, query: query),
                    score: 0.5
                )
            )
        }
        return hits
    }

    private func deletePackLocked(_ db: OpaquePointer, packId: String) {
        let deleteFts = "DELETE FROM knowledge_chunks_fts WHERE pack_id = ?;"
        var ftsStmt: OpaquePointer?
        if sqlite3_prepare_v2(db, deleteFts, -1, &ftsStmt, nil) == SQLITE_OK, let ftsStmt {
            defer { sqlite3_finalize(ftsStmt) }
            bindText(ftsStmt, 1, packId)
            sqlite3_step(ftsStmt)
        }

        let deleteChunks = "DELETE FROM knowledge_chunks WHERE pack_id = ?;"
        var chunkStmt: OpaquePointer?
        if sqlite3_prepare_v2(db, deleteChunks, -1, &chunkStmt, nil) == SQLITE_OK, let chunkStmt {
            defer { sqlite3_finalize(chunkStmt) }
            bindText(chunkStmt, 1, packId)
            sqlite3_step(chunkStmt)
        }

        let deletePack = "DELETE FROM knowledge_packs WHERE id = ?;"
        var packStmt: OpaquePointer?
        if sqlite3_prepare_v2(db, deletePack, -1, &packStmt, nil) == SQLITE_OK, let packStmt {
            defer { sqlite3_finalize(packStmt) }
            bindText(packStmt, 1, packId)
            sqlite3_step(packStmt)
        }
    }

    private func exec(_ db: OpaquePointer, _ sql: String) {
        sqlite3_exec(db, sql, nil, nil, nil)
    }

    private func bindText(_ stmt: OpaquePointer, _ index: Int32, _ value: String) {
        sqlite3_bind_text(stmt, index, value, -1, sqliteTransient)
    }

    private func columnText(_ stmt: OpaquePointer, _ index: Int32) -> String {
        guard let ptr = sqlite3_column_text(stmt, index) else { return "" }
        return String(cString: ptr)
    }
}
