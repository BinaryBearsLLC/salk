import Foundation
import SalkCore

/// 100% offline Knowledge Pack coordinator bridging `DocumentImporter`, KMP `SalkSharedAdapter`,
/// and `SqliteKnowledgeStore` (FTS5 BM25 retrieval + portable `.salkpack` sharing).
public actor KnowledgeService: KnowledgeRuntimeProtocol {
    private let store: SqliteKnowledgeStore
    private let importer: DocumentImporter

    public init(
        store: SqliteKnowledgeStore = SqliteKnowledgeStore(),
        importer: DocumentImporter = DocumentImporter()
    ) {
        self.store = store
        self.importer = importer
    }

    public func listPacks() async -> [KnowledgePack] {
        await store.listPacks()
    }

    public func listActivePacks() async -> [KnowledgePack] {
        await store.listActivePacks()
    }

    public func chunksForPack(packId: String) async -> [KnowledgeChunk] {
        await store.chunksForPack(packId: packId)
    }

    public func setPackEnabled(packId: String, enabled: Bool) async {
        await store.setPackEnabled(packId: packId, enabled: enabled)
    }

    public func deletePack(packId: String) async {
        await store.deletePack(packId: packId)
    }

    public func search(query: String, packTitleFilter: String? = nil, limit: Int = 5) async -> KnowledgeSearchResponse {
        await store.search(query: query, packTitleFilter: packTitleFilter, limit: limit)
    }

    public func importText(
        title: String,
        rawText: String,
        sourceType: String = "md",
        description: String = ""
    ) async throws -> KnowledgePack {
        let cleanTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let packId = UUID().uuidString.lowercased()
        let finalTitle = cleanTitle.isEmpty ? "Offline Manual" : cleanTitle
        let chunks = SalkSharedAdapter.chunkText(packId: packId, packTitle: finalTitle, rawText: rawText)
        guard !chunks.isEmpty else {
            throw DocumentImportError.emptyDocument
        }
        let now = Date()
        let pack = KnowledgePack(
            id: packId,
            title: finalTitle,
            sourceType: sourceType,
            description: description,
            chunkCount: chunks.count,
            totalChars: chunks.reduce(0) { $0 + $1.content.count },
            isEnabled: true,
            createdAt: now,
            updatedAt: now
        )
        await store.savePack(pack, chunks: chunks)
        return pack
    }

    public func importFileURL(_ url: URL) async throws -> KnowledgePack {
        let imported = try importer.importFile(at: url)
        let packId = UUID().uuidString.lowercased()
        let chunks: [KnowledgeChunk]
        if let bundle = imported.prebuiltBundle {
            chunks = SalkPackCodec.toChunks(packId: packId, bundle: bundle)
        } else {
            chunks = SalkSharedAdapter.chunkText(
                packId: packId,
                packTitle: imported.title,
                rawText: imported.rawText
            )
        }
        guard !chunks.isEmpty else {
            throw DocumentImportError.emptyDocument
        }
        let now = Date()
        let pack = KnowledgePack(
            id: packId,
            title: imported.title,
            sourceType: imported.sourceType,
            description: imported.description,
            chunkCount: chunks.count,
            totalChars: chunks.reduce(0) { $0 + $1.content.count },
            isEnabled: true,
            createdAt: now,
            updatedAt: now
        )
        await store.savePack(pack, chunks: chunks)
        return pack
    }

    public func exportPackToSalkPack(packId: String) async throws -> (filename: String, json: String) {
        let packs = await store.listPacks()
        guard let pack = packs.first(where: { $0.id == packId }) else {
            throw DocumentImportError.invalidSalkPack("Knowledge pack not found.")
        }
        let chunks = await store.chunksForPack(packId: packId)
        let json = try SalkSharedAdapter.encodeSalkPack(pack: pack, chunks: chunks)
        let filename = SalkSharedAdapter.suggestedSalkPackFilename(title: pack.title)
        return (filename, json)
    }

    /// Writes a portable `.salkpack` bundle to a clean temporary URL suitable for SwiftUI `ShareLink`.
    public func exportPackToTempFileURL(packId: String) async throws -> URL {
        let (filename, json) = try await exportPackToSalkPack(packId: packId)
        let shareDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("salk-shared-packs", isDirectory: true)
        try FileManager.default.createDirectory(at: shareDir, withIntermediateDirectories: true)
        let fileURL = shareDir.appendingPathComponent(filename)
        try Data(json.utf8).write(to: fileURL, options: [.atomic])
        return fileURL
    }
}
