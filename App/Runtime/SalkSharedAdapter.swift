import Foundation
import SalkCore
#if canImport(SalkShared)
import SalkShared
#endif

/// Thin Swift 6 adapter bridging iOS to the shared Kotlin Multiplatform `SalkShared.xcframework`
/// (`SalkSharedBridge`). Falls back cleanly to deterministic pure-Swift implementations whenever
/// `SalkShared` is not linked (e.g. standalone SwiftPM previews).
public enum SalkSharedAdapter: Sendable {
    public static var isKmpLinked: Bool {
        #if canImport(SalkShared)
        return true
        #else
        return false
        #endif
    }

    public static func evalSuiteVersion() -> String {
        #if canImport(SalkShared)
        return SalkSharedBridge.shared.evalSuiteVersion()
        #else
        return salkEvalSuiteVersion
        #endif
    }

    public static func starterPrompts() -> [StarterPrompt] {
        #if canImport(SalkShared)
        let rawStrings = SalkSharedBridge.shared.allStarterPrompts()
        if !rawStrings.isEmpty {
            return rawStrings.enumerated().map { idx, text in
                let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                let shortTitle = trimmed.count > 44 ? String(trimmed.prefix(44)) + "…" : trimmed
                return StarterPrompt(
                    id: "kmp_sp_\(idx + 1)",
                    category: "Ideas",
                    title: shortTitle,
                    prompt: trimmed
                )
            }
        }
        #endif
        return StarterPromptsCatalog.fallbackPrompts
    }

    public static func encodeSalkPack(pack: SalkCore.KnowledgePack, chunks: [SalkCore.KnowledgeChunk]) throws -> String {
        #if canImport(SalkShared)
        struct KmpKnowledgePackDTO: Encodable {
            let id: String
            let title: String
            let description: String
            let sourceType: String
            let enabled: Bool
            let chunkCount: Int
            let sizeBytes: Int64
            let sectionTitles: [String]
            let createdAtEpochMs: Int64
            let updatedAtEpochMs: Int64
        }
        struct KmpKnowledgeChunkDTO: Encodable {
            let id: String
            let packId: String
            let sectionHeading: String
            let pageNumber: Int?
            let content: String
            let imageRefs: [String]
            let orderIndex: Int
        }

        let orderedChunks = chunks.sorted { $0.orderIndex < $1.orderIndex }
        let packDTO = KmpKnowledgePackDTO(
            id: pack.id,
            title: pack.title,
            description: pack.description,
            sourceType: pack.sourceType,
            enabled: pack.isEnabled,
            chunkCount: orderedChunks.count,
            sizeBytes: Int64(pack.totalChars),
            sectionTitles: Array(Set(orderedChunks.map { $0.sectionTitle }.filter { !$0.isEmpty })),
            createdAtEpochMs: Int64(pack.createdAt.timeIntervalSince1970 * 1000.0),
            updatedAtEpochMs: Int64(pack.updatedAt.timeIntervalSince1970 * 1000.0)
        )
        let chunkDTOs = orderedChunks.map { chunk in
            KmpKnowledgeChunkDTO(
                id: chunk.id,
                packId: chunk.packId,
                sectionHeading: chunk.sectionTitle,
                pageNumber: chunk.pageNumber,
                content: chunk.content,
                imageRefs: chunk.imageRefs,
                orderIndex: chunk.orderIndex
            )
        }
        let encoder = JSONEncoder()
        if let packData = try? encoder.encode(packDTO),
           let chunksData = try? encoder.encode(chunkDTOs)
        {
            let encoded = SalkSharedBridge.shared.encodeSalkPackJson(
                packJson: String(decoding: packData, as: UTF8.self),
                chunksJson: String(decoding: chunksData, as: UTF8.self)
            )
            if !encoded.isEmpty {
                return encoded
            }
        }
        #endif
        return try SalkPackCodec.encode(pack: pack, chunks: chunks)
    }

    public static func decodeSalkPack(_ rawJson: String) throws -> SalkCore.SalkPackBundle {
        #if canImport(SalkShared)
        let normalized = SalkSharedBridge.shared.decodeSalkPackJson(rawJson: rawJson)
        if !normalized.isEmpty,
           let data = normalized.data(using: .utf8),
           let decoded = try? JSONDecoder().decode(SalkCore.SalkPackBundle.self, from: data)
        {
            return decoded
        }
        #endif
        return try SalkCore.SalkPackCodec.decode(rawJson)
    }

    public static func suggestedSalkPackFilename(title: String) -> String {
        #if canImport(SalkShared)
        let name = SalkSharedBridge.shared.suggestedSalkPackFilename(title: title)
        if !name.isEmpty { return name }
        #endif
        return SalkPackCodec.suggestedFilename(title: title)
    }

    public static func chunkText(packId: String, packTitle: String, rawText: String) -> [SalkCore.KnowledgeChunk] {
        #if canImport(SalkShared)
        struct KmpChunkOutDTO: Decodable {
            let id: String
            let packId: String
            let sectionHeading: String
            let pageNumber: Int?
            let content: String
            let imageRefs: [String]
            let orderIndex: Int
        }
        let json = SalkSharedBridge.shared.chunkTextToJson(
            packId: packId,
            rawText: rawText,
            targetChars: 1400,
            overlapChars: 180
        )
        if let data = json.data(using: .utf8),
           let decoded = try? JSONDecoder().decode([KmpChunkOutDTO].self, from: data),
           !decoded.isEmpty
        {
            return decoded.map { dto in
                SalkCore.KnowledgeChunk(
                    id: dto.id,
                    packId: dto.packId,
                    packTitle: packTitle,
                    sectionTitle: dto.sectionHeading.isEmpty ? packTitle : dto.sectionHeading,
                    pageNumber: dto.pageNumber,
                    content: dto.content,
                    orderIndex: dto.orderIndex,
                    imageRefs: dto.imageRefs
                )
            }
        }
        #endif
        return SalkCore.KnowledgeChunker.chunkText(packId: packId, packTitle: packTitle, rawText: rawText)
    }

    public static func evalCases() -> [EvalCaseDescriptor] {
        #if canImport(SalkShared)
        let json = SalkSharedBridge.shared.evalCasesJson()
        if let data = json.data(using: .utf8),
           let decoded = try? JSONDecoder().decode([EvalCaseDescriptor].self, from: data),
           !decoded.isEmpty
        {
            return decoded
        }
        #endif
        return []
    }

    public static func evaluateCase(
        caseId: String,
        responseText: String,
        toolCalls: [SalkCore.EvalToolInvocation]
    ) -> [String] {
        #if canImport(SalkShared)
        struct KmpEvalOutcomeDTO: Decodable {
            let caseId: String
            let passed: Bool
            let failureReasons: [String]
        }
        let toolJson = (try? String(decoding: JSONEncoder().encode(toolCalls), as: UTF8.self)) ?? "[]"
        let outcomeJson = SalkSharedBridge.shared.evaluateCaseJson(
            caseId: caseId,
            responseText: responseText,
            toolCallsJson: toolJson
        )
        if let data = outcomeJson.data(using: .utf8),
           let decoded = try? JSONDecoder().decode(KmpEvalOutcomeDTO.self, from: data)
        {
            return decoded.failureReasons
        }
        #endif
        return []
    }

    public static func exportEvalReportMarkdown(report: SalkCore.EvalRunReport) -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        if let data = try? encoder.encode(report) {
            let reportJson = String(decoding: data, as: UTF8.self)
            #if canImport(SalkShared)
            let md = SalkSharedBridge.shared.exportEvalReportMarkdown(reportJson: reportJson)
            if !md.isEmpty { return md }
            #endif
        }
        return Self.fallbackMarkdown(report: report)
    }

    public static func isGgufMagicHeader(_ data: Data) -> Bool {
        guard data.count >= 4 else { return false }
        #if canImport(SalkShared)
        let bytes = Array(data.prefix(4))
        return SalkSharedBridge.shared.isGgufMagicHeaderBytes(
            b0: Int32(bytes[0]),
            b1: Int32(bytes[1]),
            b2: Int32(bytes[2]),
            b3: Int32(bytes[3])
        )
        #else
        return CustomModelValidator.isGgufMagicHeader(data)
        #endif
    }

    public static func normalizeCustomModelURL(_ raw: String) -> String? {
        #if canImport(SalkShared)
        struct KmpUrlOutcomeDTO: Decodable {
            let ok: Bool
            let normalizedUrl: String?
            let error: String?
        }
        let outcomeJson = SalkSharedBridge.shared.normalizeCustomModelUrlJson(rawUrl: raw)
        if let data = outcomeJson.data(using: .utf8),
           let decoded = try? JSONDecoder().decode(KmpUrlOutcomeDTO.self, from: data)
        {
            return decoded.ok ? decoded.normalizedUrl : nil
        }
        #endif
        return CustomModelValidator.normalizeDownloadUrl(raw)
    }

    public static func evaluateCustomModelCompatibility(
        filename: String,
        fileSizeBytes: Int64,
        hasGgufHeader: Bool,
        physicalRamBytes: UInt64,
        availableRamBytes: UInt64,
        freeDiskBytes: Int64,
        normalizedUrl: String?,
        isLocalImport: Bool = false
    ) -> SalkCore.CustomModelPrecheckResult {
        #if canImport(SalkShared)
        let json = SalkSharedBridge.shared.evaluateCustomModelPrecheckJson(
            fileName: filename,
            fileSizeBytes: fileSizeBytes,
            hasGgufHeader: hasGgufHeader,
            physicalRamBytes: Int64(min(physicalRamBytes, UInt64(Int64.max))),
            availableRamBytes: Int64(min(availableRamBytes, UInt64(Int64.max))),
            freeDiskBytes: freeDiskBytes,
            normalizedUrl: normalizedUrl,
            isLocalImport: isLocalImport
        )
        if let data = json.data(using: .utf8),
           let decoded = try? JSONDecoder().decode(SalkCore.CustomModelPrecheckResult.self, from: data)
        {
            return decoded
        }
        #endif
        return SalkCore.CustomModelValidator.evaluateCompatibility(
            filename: filename,
            fileSizeBytes: fileSizeBytes,
            hasGgufHeader: hasGgufHeader,
            physicalRamBytes: physicalRamBytes,
            availableRamBytes: availableRamBytes,
            freeDiskBytes: freeDiskBytes,
            normalizedUrl: normalizedUrl
        )
    }

    public struct SharedBudgetCalibration: Sendable {
        public let recommendedReasoningBudget: Int
        public let recommendedMaxResponseTokens: Int
        public let budgetCalibrationReason: String
        public let recommendedChatModelID: String
        public let recommendedPreloadVoiceOnLaunch: Bool
    }

    public static func deviceBenchmarkCalibration(
        acceleratorRaw: String,
        computeScoreMs: Int64,
        memoryScoreMs: Int64,
        physicalRamBytes: UInt64,
        availableRamBytes: UInt64,
        freeStorageBytes: Int64
    ) -> SharedBudgetCalibration? {
        #if canImport(SalkShared)
        struct KmpBenchmarkDTO: Decodable {
            let recommendedChatModelID: String
            let recommendedReasoningBudget: Int
            let recommendedMaxResponseTokens: Int
            let budgetCalibrationReason: String
            let recommendedPreloadVoiceOnLaunch: Bool?
        }
        let json = SalkSharedBridge.shared.deviceBenchmarkTier(
            acceleratorRaw: acceleratorRaw,
            computeScoreMs: computeScoreMs,
            memoryScoreMs: memoryScoreMs,
            physicalRamBytes: Int64(min(physicalRamBytes, UInt64(Int64.max))),
            availableRamBytes: Int64(min(availableRamBytes, UInt64(Int64.max))),
            freeStorageBytes: freeStorageBytes
        )
        if let data = json.data(using: .utf8),
           let decoded = try? JSONDecoder().decode(KmpBenchmarkDTO.self, from: data)
        {
            return SharedBudgetCalibration(
                recommendedReasoningBudget: decoded.recommendedReasoningBudget,
                recommendedMaxResponseTokens: decoded.recommendedMaxResponseTokens,
                budgetCalibrationReason: decoded.budgetCalibrationReason,
                recommendedChatModelID: decoded.recommendedChatModelID,
                recommendedPreloadVoiceOnLaunch: decoded.recommendedPreloadVoiceOnLaunch
                    ?? (physicalRamBytes >= 10_200_547_328)
            )
        }
        #endif
        return nil
    }

    private static func fallbackMarkdown(report: SalkCore.EvalRunReport) -> String {
        let env = report.environment
        var lines: [String] = []
        lines.append("# Salk Eval Suite v\(report.suiteVersion) Report")
        lines.append("")
        lines.append(
            String(
                format: "> **Overall Salk Score**: **%.1f%%** (%d/%d passed) · **Model**: `%@` (`%@`) · **Backend**: `%@` · **Context**: `%d`",
                locale: Locale(identifier: "en_US_POSIX"),
                report.overallScorePercent,
                report.passedCases,
                report.totalCases,
                env.modelDisplayName,
                env.quantization,
                env.backendDevice,
                env.contextTokens
            )
        )
        lines.append("")
        lines.append("## Category Scores")
        lines.append("")
        lines.append("| Category | Passed | Score |")
        lines.append("| :--- | :---: | :---: |")
        for cat in report.categories {
            lines.append(
                String(
                    format: "| %@ | %d / %d | **%.1f%%** |",
                    locale: Locale(identifier: "en_US_POSIX"),
                    cat.category.displayName,
                    cat.passed,
                    cat.total,
                    cat.scorePercent
                )
            )
        }
        lines.append("")
        lines.append("## On-Device Speed Summary")
        lines.append("")
        lines.append(
            String(
                format: "- **Avg Decode**: %.1f tok/s · **Avg Prefill**: %.1f tok/s · **Avg TTFT**: %.1f ms · **Model Load**: %lld ms",
                locale: Locale(identifier: "en_US_POSIX"),
                report.speed.avgDecodeTokPerSec,
                report.speed.avgPrefillTokPerSec,
                report.speed.avgTtftMs,
                report.speed.modelLoadMs
            )
        )
        return lines.joined(separator: "\n")
    }
}
