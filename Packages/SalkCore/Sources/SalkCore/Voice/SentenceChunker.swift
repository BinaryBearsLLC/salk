import Foundation

/// Low-latency streaming sentence chunker that segments live LLM token deltas into natural
/// spoken phrases for on-device Supertonic 3 TTS synthesis.
public struct SentenceChunker: Sendable, Hashable {
    /// Minimum characters before splitting on sentence punctuation to avoid choppy micro-chunks.
    public let minSentenceCharacters: Int
    /// Maximum buffered characters before allowing a soft clause break (comma/semicolon/colon).
    public let maxClauseCharacters: Int
    /// Whether Markdown syntax should be cleaned for natural spoken audio.
    public let cleanMarkdownForSpeech: Bool

    private var buffer: String = ""

    private static let nonTerminalAbbreviations: Set<String> = [
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st",
        "vs", "etc", "fig", "no", "vol", "inc", "ltd", "co",
        "e.g", "i.e", "u.s", "u.k", "u.s.a",
    ]

    public init(
        minSentenceCharacters: Int = 20,
        maxClauseCharacters: Int = 160,
        cleanMarkdownForSpeech: Bool = true
    ) {
        self.minSentenceCharacters = max(1, minSentenceCharacters)
        self.maxClauseCharacters = max(minSentenceCharacters + 20, maxClauseCharacters)
        self.cleanMarkdownForSpeech = cleanMarkdownForSpeech
    }

    public var pendingText: String { buffer }

    /// Appends a streamed token delta and returns zero or more ready-to-speak chunks.
    public mutating func append(_ delta: String) -> [String] {
        guard !delta.isEmpty else { return [] }
        buffer.append(delta)
        return extractReadyChunks()
    }

    /// Flushes any remaining buffered text when the LLM finishes streaming.
    public mutating func flush() -> String? {
        defer {
            buffer.removeAll(keepingCapacity: false)
        }
        let cleaned = prepareOutput(buffer)
        return cleaned.isEmpty ? nil : cleaned
    }

    public mutating func reset() {
        buffer.removeAll(keepingCapacity: false)
    }

    // MARK: - Markdown Speech Cleaning

    /// The words of an answer as shown while they are spoken: no formatting marks, paragraphs kept apart.
    public static func caption(for raw: String) -> String {
        raw.replacingOccurrences(of: "\r\n", with: "\n")
            .components(separatedBy: "\n\n")
            .map(cleanForSpeech)
            .filter { !$0.isEmpty }
            .joined(separator: "\n\n")
    }

    /// Strips visual Markdown syntax so spoken output reads naturally.
    public static func cleanForSpeech(_ raw: String) -> String {
        var text = raw
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")

        // Remove fenced code blocks completely if balanced
        while let openRange = text.range(of: "```") {
            let afterOpen = openRange.upperBound
            if let closeRange = text.range(of: "```", range: afterOpen..<text.endIndex) {
                text.replaceSubrange(openRange.lowerBound..<closeRange.upperBound, with: " ")
            } else {
                text.replaceSubrange(openRange.lowerBound..<text.endIndex, with: " ")
                break
            }
        }

        // Convert links [label](url) -> label
        text = stripMarkdownLinks(text)

        // Strip leading heading hashes and list/quote prefixes per line
        let lines = text.split(separator: "\n", omittingEmptySubsequences: false).map { line -> String in
            var s = line.trimmingCharacters(in: .whitespaces)
            while s.hasPrefix("#") { s.removeFirst() }
            while s.hasPrefix(">") { s.removeFirst() }
            s = s.trimmingCharacters(in: .whitespaces)
            if s.hasPrefix("- ") || s.hasPrefix("* ") || s.hasPrefix("+ ") {
                s = String(s.dropFirst(2))
            }
            return s
        }
        text = lines.joined(separator: " ")

        // Strip inline emphasis/code/strike markers
        for token in ["***", "___", "**", "__", "~~", "`", "*"] {
            text = text.replacingOccurrences(of: token, with: "")
        }

        // Collapse repeated whitespace
        let components = text.split(whereSeparator: { $0.isWhitespace })
        return components.joined(separator: " ").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    // MARK: - Private Segmentation

    private mutating func extractReadyChunks() -> [String] {
        var emitted: [String] = []

        while let splitIdx = findSplitIndex(in: buffer) {
            let prefix = String(buffer[..<splitIdx])
            let remainder = String(buffer[splitIdx...]).drop(while: { $0 == " " || $0 == "\t" || $0 == "\n" })
            buffer = String(remainder)

            let candidate = prepareOutput(prefix)
            if !candidate.isEmpty {
                emitted.append(candidate)
            }
        }

        return emitted
    }

    private func findSplitIndex(in text: String) -> String.Index? {
        // Hold splitting while inside an unclosed fenced code block
        let fenceCount = countOccurrences(of: "```", in: text)
        if fenceCount % 2 == 1 {
            return nil
        }

        // 1. Check hard paragraph break (\n\n)
        if let paraBreak = text.range(of: "\n\n") {
            let prefixLen = text.distance(from: text.startIndex, to: paraBreak.lowerBound)
            if prefixLen >= 1 {
                return paraBreak.upperBound
            }
        }

        // 2. Scan for sentence-ending punctuation followed by whitespace (or closing quote + whitespace)
        var idx = text.startIndex
        var charCount = 0

        while idx < text.endIndex {
            let ch = text[idx]
            charCount += 1

            if ch == "." || ch == "!" || ch == "?" {
                var endIdx = text.index(after: idx)
                // Consume repeated punctuation like `...` or `?!`
                while endIdx < text.endIndex,
                      text[endIdx] == "." || text[endIdx] == "!" || text[endIdx] == "?"
                {
                    endIdx = text.index(after: endIdx)
                }
                // Consume optional closing quote/bracket
                while endIdx < text.endIndex,
                      text[endIdx] == "\"" || text[endIdx] == "'" || text[endIdx] == ")" || text[endIdx] == "]"
                {
                    endIdx = text.index(after: endIdx)
                }

                // Require following whitespace so decimals (3.14), URLs, and streaming tokens don't split prematurely
                if endIdx < text.endIndex, text[endIdx].isWhitespace {
                    if ch == "." {
                        let isDecimal = isDecimalPoint(in: text, at: idx)
                        let isAbbrev = isAbbreviationPeriod(in: text, at: idx)
                        if isDecimal || isAbbrev {
                            idx = endIdx
                            continue
                        }
                    }

                    if charCount >= minSentenceCharacters {
                        return endIdx
                    }
                }
            }

            idx = text.index(after: idx)
        }

        // 3. Soft clause split when buffer grows long without terminal punctuation
        if text.count >= maxClauseCharacters {
            var softIdx = text.startIndex
            var bestSoft: String.Index?
            var count = 0
            while softIdx < text.endIndex {
                let ch = text[softIdx]
                count += 1
                let nextIdx = text.index(after: softIdx)
                if (ch == "," || ch == ";" || ch == ":" || ch == "\n"),
                   count >= minSentenceCharacters,
                   nextIdx < text.endIndex,
                   (ch == "\n" || text[nextIdx].isWhitespace)
                {
                    bestSoft = nextIdx
                }
                softIdx = nextIdx
            }
            if let bestSoft {
                return bestSoft
            }
            // Last resort: break on last whitespace before maxClauseCharacters
            if let lastSpace = text.lastIndex(where: { $0.isWhitespace }),
               text.distance(from: text.startIndex, to: lastSpace) >= minSentenceCharacters
            {
                return text.index(after: lastSpace)
            }
        }

        return nil
    }

    private func prepareOutput(_ raw: String) -> String {
        if cleanMarkdownForSpeech {
            return Self.cleanForSpeech(raw)
        }
        return raw.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func isDecimalPoint(in text: String, at dotIndex: String.Index) -> Bool {
        guard dotIndex > text.startIndex else { return false }
        let prev = text[text.index(before: dotIndex)]
        let nextIdx = text.index(after: dotIndex)
        guard nextIdx < text.endIndex else { return false }
        let next = text[nextIdx]
        return prev.isNumber && next.isNumber
    }

    private func isAbbreviationPeriod(in text: String, at dotIndex: String.Index) -> Bool {
        var wordStart = dotIndex
        while wordStart > text.startIndex {
            let prev = text.index(before: wordStart)
            let ch = text[prev]
            if ch.isLetter || ch == "." {
                wordStart = prev
            } else {
                break
            }
        }
        let token = String(text[wordStart..<dotIndex]).lowercased()
        guard !token.isEmpty else { return false }
        if Self.nonTerminalAbbreviations.contains(token) {
            return true
        }
        // Single-letter middle initial like "J."
        if token.count == 1 && token.first?.isLetter == true {
            return true
        }
        return false
    }

    private func countOccurrences(of needle: String, in haystack: String) -> Int {
        var count = 0
        var searchRange = haystack.startIndex..<haystack.endIndex
        while let found = haystack.range(of: needle, range: searchRange) {
            count += 1
            searchRange = found.upperBound..<haystack.endIndex
        }
        return count
    }

    private static func stripMarkdownLinks(_ input: String) -> String {
        let chars = Array(input)
        var out = ""
        out.reserveCapacity(chars.count)
        var i = 0
        while i < chars.count {
            if chars[i] == "[" {
                var j = i + 1
                while j < chars.count && chars[j] != "]" && chars[j] != "\n" {
                    j += 1
                }
                if j + 1 < chars.count && chars[j] == "]" && chars[j + 1] == "(" {
                    var k = j + 2
                    while k < chars.count && chars[k] != ")" && chars[k] != "\n" {
                        k += 1
                    }
                    if k < chars.count && chars[k] == ")" {
                        out.append(contentsOf: chars[(i + 1)..<j])
                        i = k + 1
                        continue
                    }
                }
            }
            out.append(chars[i])
            i += 1
        }
        return out
    }
}
