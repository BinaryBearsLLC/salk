import Foundation

/// A piece of an answer that is read aloud in one go, tied to the block it comes from
/// so the screen can follow the voice.
public struct SpeechSegment: Sendable, Hashable {
    public let blockID: String
    public let text: String

    public init(blockID: String, text: String) {
        self.blockID = blockID
        self.text = text
    }

    /// Splits an answer into its paragraphs, lists and headings. Code and tables are not read out.
    public static func segments(from markdown: String) -> [SpeechSegment] {
        StreamingMarkdownParser.parse(markdown).compactMap { block in
            let raw: String
            switch block.kind {
            case .heading(_, _, let text), .paragraph(_, let text), .blockquote(_, let text):
                raw = text
            case .bulletList(let items), .orderedList(let items):
                raw = items
                    .map { $0.plainText.trimmingCharacters(in: .whitespacesAndNewlines) }
                    .map { item in item.last.map { ".!?:;".contains($0) } == true ? item : item + "." }
                    .joined(separator: " ")
            case .codeBlock, .horizontalRule, .table:
                return nil
            }
            let text = SentenceChunker.cleanForSpeech(raw)
            return text.isEmpty ? nil : SpeechSegment(blockID: block.id, text: text)
        }
    }
}
