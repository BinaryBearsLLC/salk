import Foundation
import PDFKit
import SalkCore

public struct ImportedDocument: Sendable {
    public let title: String
    public let sourceType: String
    public let description: String
    public let rawText: String
    public let prebuiltBundle: SalkPackBundle?
}

public enum DocumentImportError: Error, LocalizedError, Sendable {
    case fileTooLarge(maxMB: Int)
    case tooManyPages(maxPages: Int)
    case unreadableOrEncryptedPDF
    case emptyDocument
    case invalidSalkPack(String)

    public var errorDescription: String? {
        switch self {
        case .fileTooLarge(let maxMB):
            return "This document is larger than the \(maxMB) MB offline import limit."
        case .tooManyPages(let maxPages):
            return "This PDF has more than \(maxPages) pages. Try splitting it into smaller chapters."
        case .unreadableOrEncryptedPDF:
            return "This PDF appears to be scanned/image-only or password-protected and has no selectable text."
        case .emptyDocument:
            return "This file doesn't contain any readable text."
        case .invalidSalkPack(let reason):
            return "Could not read this .salkpack file (\(reason))."
        }
    }
}

/// 100% offline iOS document extractor supporting PDF (`PDFKit`), Markdown, plain text, and `.salkpack`.
public struct DocumentImporter: Sendable {
    public static let maxFileSizeBytes: Int64 = 50 * 1024 * 1024 // 50 MB
    public static let maxPDFPages = 1500

    public init() {}

    public func importFile(at url: URL) throws -> ImportedDocument {
        let didStartAccessing = url.startAccessingSecurityScopedResource()
        defer {
            if didStartAccessing {
                url.stopAccessingSecurityScopedResource()
            }
        }

        let attrs = try FileManager.default.attributesOfItem(atPath: url.path)
        let size = (attrs[.size] as? NSNumber)?.int64Value ?? 0
        if size > Self.maxFileSizeBytes {
            throw DocumentImportError.fileTooLarge(maxMB: 50)
        }

        let ext = url.pathExtension.lowercased()
        let inferredTitle = cleanTitle(from: url.deletingPathExtension().lastPathComponent)

        switch ext {
        case "pdf":
            return try importPDF(at: url, fallbackTitle: inferredTitle)
        case "salkpack", "json":
            return try importSalkPack(at: url, fallbackTitle: inferredTitle)
        case "md", "markdown":
            return try importPlainText(at: url, sourceType: "md", fallbackTitle: inferredTitle)
        default:
            return try importPlainText(at: url, sourceType: "txt", fallbackTitle: inferredTitle)
        }
    }

    private func importPDF(at url: URL, fallbackTitle: String) throws -> ImportedDocument {
        guard let document = PDFDocument(url: url) else {
            throw DocumentImportError.unreadableOrEncryptedPDF
        }
        if document.isEncrypted && document.isLocked {
            throw DocumentImportError.unreadableOrEncryptedPDF
        }
        let pageCount = document.pageCount
        guard pageCount > 0 else {
            throw DocumentImportError.unreadableOrEncryptedPDF
        }
        if pageCount > Self.maxPDFPages {
            throw DocumentImportError.tooManyPages(maxPages: Self.maxPDFPages)
        }

        var combined = ""
        var nonEmptyPages = 0
        for idx in 0..<pageCount {
            guard let page = document.page(at: idx),
                  let text = page.string?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !text.isEmpty else {
                continue
            }
            nonEmptyPages += 1
            combined += "\n[Page \(idx + 1)]\n\(text)\n"
        }

        guard nonEmptyPages > 0 else {
            throw DocumentImportError.unreadableOrEncryptedPDF
        }

        let pdfTitle = (document.documentAttributes?[PDFDocumentAttribute.titleAttribute] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let title = (pdfTitle?.isEmpty == false) ? String(pdfTitle!.prefix(80)) : fallbackTitle

        return ImportedDocument(
            title: title,
            sourceType: "pdf",
            description: "\(pageCount)-page offline PDF",
            rawText: combined.trimmingCharacters(in: .whitespacesAndNewlines),
            prebuiltBundle: nil
        )
    }

    private func importSalkPack(at url: URL, fallbackTitle: String) throws -> ImportedDocument {
        let data = try Data(contentsOf: url)
        guard let rawText = String(data: data, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !rawText.isEmpty else {
            throw DocumentImportError.emptyDocument
        }

        if let bundle = try? SalkSharedAdapter.decodeSalkPack(rawText), !bundle.sections.isEmpty {
            let title = bundle.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                ? fallbackTitle
                : bundle.title
            let rebuilt = bundle.sections.map { section in
                let heading = section.heading.isEmpty ? "" : "## \(section.heading)\n"
                return "\(heading)\(section.content)"
            }.joined(separator: "\n\n")
            return ImportedDocument(
                title: title,
                sourceType: "salkpack",
                description: bundle.description,
                rawText: rebuilt,
                prebuiltBundle: bundle
            )
        }

        // Fall back to plain text if `.json` wasn't a SalkPack bundle.
        if url.pathExtension.lowercased() == "salkpack" {
            throw DocumentImportError.invalidSalkPack("Missing valid sections array.")
        }
        return ImportedDocument(
            title: fallbackTitle,
            sourceType: "txt",
            description: "Imported text document",
            rawText: rawText,
            prebuiltBundle: nil
        )
    }

    private func importPlainText(at url: URL, sourceType: String, fallbackTitle: String) throws -> ImportedDocument {
        let data = try Data(contentsOf: url)
        guard let text = String(data: data, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !text.isEmpty else {
            throw DocumentImportError.emptyDocument
        }
        return ImportedDocument(
            title: fallbackTitle,
            sourceType: sourceType,
            description: sourceType == "md" ? "Markdown manual" : "Plain text guide",
            rawText: text,
            prebuiltBundle: nil
        )
    }

    private func cleanTitle(from stem: String) -> String {
        let cleaned = stem
            .replacingOccurrences(of: "_", with: " ")
            .replacingOccurrences(of: "-", with: " ")
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return cleaned.isEmpty ? "Offline Manual" : String(cleaned.prefix(80))
    }
}
