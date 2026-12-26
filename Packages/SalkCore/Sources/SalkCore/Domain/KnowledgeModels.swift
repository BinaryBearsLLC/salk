import Foundation

/// Metadata describing an imported offline manual, PDF, Markdown guide, or `.salkpack`.
public struct KnowledgePack: Identifiable, Codable, Sendable, Hashable {
    public let id: String
    public var title: String
    public var sourceType: String
    public var description: String
    public var chunkCount: Int
    public var totalChars: Int
    public var isEnabled: Bool
    public let createdAt: Date
    public var updatedAt: Date

    public init(
        id: String = UUID().uuidString.lowercased(),
        title: String,
        sourceType: String = "md",
        description: String = "",
        chunkCount: Int = 0,
        totalChars: Int = 0,
        isEnabled: Bool = true,
        createdAt: Date = Date(),
        updatedAt: Date = Date()
    ) {
        self.id = id
        self.title = title
        self.sourceType = sourceType
        self.description = description
        self.chunkCount = max(0, chunkCount)
        self.totalChars = max(0, totalChars)
        self.isEnabled = isEnabled
        self.createdAt = createdAt
        self.updatedAt = updatedAt
    }
}

/// One searchable section/passage chunk belonging to a [KnowledgePack].
public struct KnowledgeChunk: Identifiable, Codable, Sendable, Hashable {
    public let id: String
    public let packId: String
    public let packTitle: String
    public let sectionTitle: String
    public let pageNumber: Int?
    public let content: String
    public let orderIndex: Int
    public let imageRefs: [String]

    public init(
        id: String = UUID().uuidString.lowercased(),
        packId: String,
        packTitle: String,
        sectionTitle: String = "",
        pageNumber: Int? = nil,
        content: String,
        orderIndex: Int = 0,
        imageRefs: [String] = []
    ) {
        self.id = id
        self.packId = packId
        self.packTitle = packTitle
        self.sectionTitle = sectionTitle
        self.pageNumber = pageNumber
        self.content = content
        self.orderIndex = orderIndex
        self.imageRefs = imageRefs
    }
}

/// Ranked offline retrieval hit returned by `SqliteKnowledgeStore` / `KnowledgeRuntimeProtocol`.
public struct KnowledgeSearchHit: Codable, Sendable, Hashable, Identifiable {
    public var id: String { "\(packId):\(sectionTitle):\(pageNumber ?? -1):\(excerpt.prefix(24))" }
    public let packId: String
    public let packTitle: String
    public let sectionTitle: String
    public let pageNumber: Int?
    public let excerpt: String
    public let score: Double

    public init(
        packId: String,
        packTitle: String,
        sectionTitle: String = "",
        pageNumber: Int? = nil,
        excerpt: String,
        score: Double = 0
    ) {
        self.packId = packId
        self.packTitle = packTitle
        self.sectionTitle = sectionTitle
        self.pageNumber = pageNumber
        self.excerpt = excerpt
        self.score = score
    }
}

/// Aggregated search outcome across enabled offline Knowledge Packs.
public struct KnowledgeSearchResponse: Codable, Sendable, Hashable {
    public let query: String
    public let hits: [KnowledgeSearchHit]
    public let searchedPackCount: Int
    public let searchedPackTitles: [String]

    public init(
        query: String,
        hits: [KnowledgeSearchHit] = [],
        searchedPackCount: Int = 0,
        searchedPackTitles: [String] = []
    ) {
        self.query = query
        self.hits = hits
        self.searchedPackCount = searchedPackCount
        self.searchedPackTitles = searchedPackTitles
    }
}

/// Outcome returned by the `search_knowledge` tool handler to the local LLM.
public enum KnowledgeToolOutcome: Sendable, Hashable {
    case results(KnowledgeSearchResponse)
    case noPacksEnabled
    case error(String)
}

/// Portable `.salkpack` section matching KMP `SalkPackSection` 1:1.
public struct SalkPackSection: Codable, Sendable, Hashable {
    public let heading: String
    public let pageNumber: Int?
    public let content: String
    public let imageRefs: [String]

    public init(
        heading: String = "",
        pageNumber: Int? = nil,
        content: String,
        imageRefs: [String] = []
    ) {
        self.heading = heading
        self.pageNumber = pageNumber
        self.content = content
        self.imageRefs = imageRefs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        heading = (try? c.decodeIfPresent(String.self, forKey: .heading)) ?? ""
        pageNumber = try? c.decodeIfPresent(Int.self, forKey: .pageNumber)
        content = (try? c.decodeIfPresent(String.self, forKey: .content)) ?? ""
        imageRefs = (try? c.decodeIfPresent([String].self, forKey: .imageRefs)) ?? []
    }
}

/// Portable `.salkpack` JSON bundle matching KMP `SalkPackBundle` 1:1.
public struct SalkPackBundle: Codable, Sendable, Hashable {
    public let formatVersion: Int
    public let title: String
    public let description: String
    public let sourceType: String
    public let exportedAtEpochMs: Int64
    public let sections: [SalkPackSection]

    public init(
        formatVersion: Int = 1,
        title: String,
        description: String = "",
        sourceType: String = "salkpack",
        exportedAtEpochMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000.0),
        sections: [SalkPackSection]
    ) {
        self.formatVersion = formatVersion
        self.title = title
        self.description = description
        self.sourceType = sourceType
        self.exportedAtEpochMs = exportedAtEpochMs
        self.sections = sections
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        formatVersion = (try? c.decodeIfPresent(Int.self, forKey: .formatVersion)) ?? 1
        title = (try? c.decodeIfPresent(String.self, forKey: .title)) ?? "Untitled Pack"
        description = (try? c.decodeIfPresent(String.self, forKey: .description)) ?? ""
        sourceType = (try? c.decodeIfPresent(String.self, forKey: .sourceType)) ?? "salkpack"
        exportedAtEpochMs = (try? c.decodeIfPresent(Int64.self, forKey: .exportedAtEpochMs))
            ?? Int64(Date().timeIntervalSince1970 * 1000.0)
        sections = (try? c.decodeIfPresent([SalkPackSection].self, forKey: .sections)) ?? []
    }
}

/// Pure-Swift `.salkpack` codec matching KMP `SalkPackCodec` (used when `SalkShared` isn't linked).
public enum SalkPackCodec: Sendable {
    public static func encode(pack: KnowledgePack, chunks: [KnowledgeChunk]) throws -> String {
        let sections = chunks.sorted { $0.orderIndex < $1.orderIndex }.map { chunk in
            SalkPackSection(
                heading: chunk.sectionTitle,
                pageNumber: chunk.pageNumber,
                content: chunk.content,
                imageRefs: chunk.imageRefs
            )
        }
        let bundle = SalkPackBundle(
            formatVersion: 1,
            title: pack.title,
            description: pack.description,
            sourceType: "salkpack",
            exportedAtEpochMs: Int64(Date().timeIntervalSince1970 * 1000.0),
            sections: sections
        )
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        let data = try encoder.encode(bundle)
        return String(decoding: data, as: UTF8.self)
    }

    public static func decode(_ rawJson: String) throws -> SalkPackBundle {
        let data = Data(rawJson.utf8)
        return try JSONDecoder().decode(SalkPackBundle.self, from: data)
    }

    public static func toChunks(packId: String, bundle: SalkPackBundle) -> [KnowledgeChunk] {
        var chunks: [KnowledgeChunk] = []
        var order = 0
        for section in bundle.sections {
            let trimmed = section.content.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            chunks.append(
                KnowledgeChunk(
                    packId: packId,
                    packTitle: bundle.title,
                    sectionTitle: section.heading.isEmpty ? bundle.title : section.heading,
                    pageNumber: section.pageNumber,
                    content: trimmed,
                    orderIndex: order,
                    imageRefs: section.imageRefs
                )
            )
            order += 1
        }
        return chunks
    }

    public static func suggestedFilename(title: String) -> String {
        let slug = title
            .lowercased()
            .replacingOccurrences(of: #"[^a-z0-9]+"#, with: "-", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet(charactersIn: "-"))
        let base = slug.isEmpty ? "salk-pack" : String(slug.prefix(48))
        return "\(base).salkpack"
    }
}

/// Deterministic heading/page-aware document chunker and prompt index formatter.
public enum KnowledgeChunker: Sendable {
    public static let defaultTargetChunkChars = 900
    public static let defaultOverlapChars = 120
    public static let maxPromptIndexChars = 900

    private static let pageMarkerRegex = try! NSRegularExpression(pattern: #"^\[Page\s+(\d+)\]$"#, options: [.caseInsensitive])
    private static let markdownHeadingRegex = try! NSRegularExpression(pattern: #"^#{1,4}\s+(.+)$"#)

    public static func chunkText(
        packId: String,
        packTitle: String,
        rawText: String,
        targetChars: Int = defaultTargetChunkChars,
        overlapChars: Int = defaultOverlapChars
    ) -> [KnowledgeChunk] {
        let normalized = rawText
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty else { return [] }

        var sections: [(heading: String, page: Int?, body: String)] = []
        var currentHeading = packTitle
        var currentPage: Int? = nil
        var currentLines: [String] = []

        func flushSection() {
            let body = currentLines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
            if !body.isEmpty {
                sections.append((currentHeading, currentPage, body))
            }
            currentLines.removeAll(keepingCapacity: true)
        }

        for rawLine in normalized.components(separatedBy: "\n") {
            let trimmed = rawLine.trimmingCharacters(in: .whitespaces)
            let nsLine = trimmed as NSString
            let fullRange = NSRange(location: 0, length: nsLine.length)

            if let match = pageMarkerRegex.firstMatch(in: trimmed, range: fullRange),
               match.numberOfRanges > 1,
               let parsedPage = Int(nsLine.substring(with: match.range(at: 1)))
            {
                flushSection()
                currentPage = parsedPage
                continue
            }

            if let match = markdownHeadingRegex.firstMatch(in: trimmed, range: fullRange),
               match.numberOfRanges > 1
            {
                flushSection()
                let heading = nsLine.substring(with: match.range(at: 1)).trimmingCharacters(in: .whitespaces)
                if !heading.isEmpty {
                    currentHeading = String(heading.prefix(80))
                }
                continue
            }

            currentLines.append(rawLine)
        }
        flushSection()

        var results: [KnowledgeChunk] = []
        var order = 0
        let safeTarget = max(200, targetChars)
        let safeOverlap = min(max(0, overlapChars), safeTarget / 3)

        for section in sections {
            if section.body.count <= safeTarget {
                results.append(
                    KnowledgeChunk(
                        packId: packId,
                        packTitle: packTitle,
                        sectionTitle: section.heading,
                        pageNumber: section.page,
                        content: section.body,
                        orderIndex: order
                    )
                )
                order += 1
            } else {
                let chars = Array(section.body)
                var start = 0
                while start < chars.count {
                    let idealEnd = min(chars.count, start + safeTarget)
                    var end = idealEnd
                    if end < chars.count {
                        let searchFloor = max(start + safeTarget / 2, end - 140)
                        for idx in stride(from: end - 1, through: searchFloor, by: -1) {
                            if chars[idx] == "\n" || chars[idx] == "." || chars[idx] == " " {
                                end = idx + 1
                                break
                            }
                        }
                    }
                    let slice = String(chars[start..<end]).trimmingCharacters(in: .whitespacesAndNewlines)
                    if !slice.isEmpty {
                        results.append(
                            KnowledgeChunk(
                                packId: packId,
                                packTitle: packTitle,
                                sectionTitle: section.heading,
                                pageNumber: section.page,
                                content: slice,
                                orderIndex: order
                            )
                        )
                        order += 1
                    }
                    if end >= chars.count { break }
                    start = max(start + 1, end - safeOverlap)
                }
            }
        }
        return results
    }

    public static func formatPromptIndex(_ activePacks: [KnowledgePack]) -> String? {
        let enabled = activePacks.filter(\.isEnabled)
        guard !enabled.isEmpty else { return nil }
        var out = "Active offline Knowledge Packs on this iPhone:\n"
        for pack in enabled {
            let desc = pack.description.trimmingCharacters(in: .whitespacesAndNewlines)
            let suffix = desc.isEmpty ? "" : " — \(String(desc.prefix(80)))"
            let line = "- \(pack.title) (\(pack.chunkCount) sections)\(suffix)\n"
            if out.count + line.count > maxPromptIndexChars { break }
            out += line
        }
        return out.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public static func extractCleanExcerpt(content: String, query: String, maxChars: Int = 420) -> String {
        let cleaned = content
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard cleaned.count > maxChars else { return cleaned }

        let keywords = query
            .lowercased()
            .split { !$0.isLetter && !$0.isNumber }
            .map(String.init)
            .filter { $0.count >= 3 }

        let lowered = cleaned.lowercased()
        for word in keywords {
            if let range = lowered.range(of: word) {
                let offset = lowered.distance(from: lowered.startIndex, to: range.lowerBound)
                let startOffset = max(0, offset - maxChars / 3)
                let startIdx = cleaned.index(cleaned.startIndex, offsetBy: startOffset)
                let endIdx = cleaned.index(startIdx, offsetBy: min(maxChars, cleaned.count - startOffset))
                let prefix = startOffset > 0 ? "…" : ""
                let suffix = endIdx < cleaned.endIndex ? "…" : ""
                return "\(prefix)\(cleaned[startIdx..<endIdx].trimmingCharacters(in: .whitespaces))\(suffix)"
            }
        }
        return String(cleaned.prefix(maxChars - 1)).trimmingCharacters(in: .whitespaces) + "…"
    }
}
