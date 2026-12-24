import Foundation

/// Inline formatting span inside headings, paragraphs, lists, blockquotes, and table cells.
public indirect enum MarkdownInline: Sendable, Hashable {
    case text(String)
    case bold([MarkdownInline])
    case italic([MarkdownInline])
    case boldItalic([MarkdownInline])
    case strikethrough([MarkdownInline])
    case inlineCode(String)
    case link(text: String, url: String)

    /// Flattens the inline tree into plain text for copy/accessibility/TTS.
    public var plainText: String {
        switch self {
        case .text(let s), .inlineCode(let s):
            return s
        case .bold(let children),
             .italic(let children),
             .boldItalic(let children),
             .strikethrough(let children):
            return children.map(\.plainText).joined()
        case .link(let text, _):
            return text
        }
    }
}

/// Column alignment parsed from a GFM Markdown table delimiter row.
public enum MarkdownTableAlignment: String, Sendable, Hashable {
    case left
    case center
    case right
}

/// Parsed GFM Markdown table structure.
public struct MarkdownTable: Sendable, Hashable {
    public let headers: [[MarkdownInline]]
    public let alignments: [MarkdownTableAlignment]
    public let rows: [[[MarkdownInline]]]

    public init(
        headers: [[MarkdownInline]],
        alignments: [MarkdownTableAlignment],
        rows: [[[MarkdownInline]]]
    ) {
        self.headers = headers
        self.alignments = alignments
        self.rows = rows
    }
}

/// One bullet or ordered list item.
public struct MarkdownListItem: Identifiable, Sendable, Hashable {
    public let id: String
    public let ordinal: Int?
    public let indentLevel: Int
    public let inlines: [MarkdownInline]
    public let plainText: String

    public init(
        id: String,
        ordinal: Int? = nil,
        indentLevel: Int = 0,
        inlines: [MarkdownInline],
        plainText: String
    ) {
        self.id = id
        self.ordinal = ordinal
        self.indentLevel = max(0, indentLevel)
        self.inlines = inlines
        self.plainText = plainText
    }
}

/// Block-level Markdown node produced by `StreamingMarkdownParser`.
public enum MarkdownBlockKind: Sendable, Hashable {
    case heading(level: Int, inlines: [MarkdownInline], plainText: String)
    case paragraph(inlines: [MarkdownInline], plainText: String)
    case codeBlock(language: String?, code: String, isClosed: Bool)
    case bulletList(items: [MarkdownListItem])
    case orderedList(items: [MarkdownListItem])
    case blockquote(paragraphs: [[MarkdownInline]], plainText: String)
    case horizontalRule
    case table(MarkdownTable)
}

/// Stable-ID block element optimized for smooth 60fps SwiftUI streaming updates.
public struct MarkdownBlock: Identifiable, Sendable, Hashable {
    public let id: String
    public let kind: MarkdownBlockKind

    public init(id: String, kind: MarkdownBlockKind) {
        self.id = id
        self.kind = kind
    }
}

/// Zero-dependency block & inline Markdown parser supporting live streaming and unclosed code fences.
public struct StreamingMarkdownParser: Sendable, Hashable {
    public private(set) var rawText: String = ""
    public private(set) var blocks: [MarkdownBlock] = []
    public private(set) var isStreaming: Bool = true

    public init() {}

    /// Appends a streamed token delta and updates parsed blocks cleanly.
    @discardableResult
    public mutating func append(_ delta: String) -> [MarkdownBlock] {
        guard !delta.isEmpty else { return blocks }
        rawText.append(delta)
        isStreaming = true
        blocks = Self.parse(rawText, isStreaming: true)
        return blocks
    }

    /// Marks the stream complete and performs a final pass.
    @discardableResult
    public mutating func finish() -> [MarkdownBlock] {
        isStreaming = false
        blocks = Self.parse(rawText, isStreaming: false)
        return blocks
    }

    /// Replaces the entire buffer (useful when throttled UI updates pass full accumulated strings).
    @discardableResult
    public mutating func update(fullText: String, isStreaming: Bool) -> [MarkdownBlock] {
        rawText = fullText
        self.isStreaming = isStreaming
        blocks = Self.parse(fullText, isStreaming: isStreaming)
        return blocks
    }

    public mutating func reset() {
        rawText = ""
        blocks = []
        isStreaming = true
    }

    // MARK: - Block Parser

    public static func parse(_ markdown: String, isStreaming: Bool = false) -> [MarkdownBlock] {
        guard !markdown.isEmpty else { return [] }
        let normalized = markdown
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
        let lines = normalized.split(separator: "\n", omittingEmptySubsequences: false).map(String.init)

        var blocks: [MarkdownBlock] = []
        var index = 0
        var blockCounter = 0

        func emit(_ kind: MarkdownBlockKind, tag: String) {
            blocks.append(MarkdownBlock(id: "md-\(blockCounter)-\(tag)", kind: kind))
            blockCounter += 1
        }

        while index < lines.count {
            let line = lines[index]
            let trimmed = line.trimmingCharacters(in: .whitespaces)

            // Skip blank lines
            if trimmed.isEmpty {
                index += 1
                continue
            }

            // 1. Fenced code block (``` or ~~~)
            if let fence = parseFenceOpen(line) {
                index += 1
                var codeLines: [String] = []
                var isClosed = false

                while index < lines.count {
                    let candidate = lines[index]
                    if isFenceClose(candidate, char: fence.char, minLength: fence.length) {
                        isClosed = true
                        index += 1
                        break
                    }
                    codeLines.append(candidate)
                    index += 1
                }

                let code = codeLines.joined(separator: "\n")
                emit(
                    .codeBlock(
                        language: fence.language,
                        code: code,
                        isClosed: isClosed
                    ),
                    tag: "code"
                )
                continue
            }

            // 2. ATX Heading (# ... ######)
            if let heading = parseHeading(line) {
                let inlines = parseInlines(heading.text)
                emit(
                    .heading(level: heading.level, inlines: inlines, plainText: heading.text),
                    tag: "h\(heading.level)"
                )
                index += 1
                continue
            }

            // 3. Horizontal rule (---, ***, ___)
            if isHorizontalRule(trimmed) {
                emit(.horizontalRule, tag: "hr")
                index += 1
                continue
            }

            // 4. GFM Table (header row + delimiter row)
            if index + 1 < lines.count,
               let headerCells = parseTableRow(line),
               let alignments = parseTableDelimiter(lines[index + 1], expectedColumns: headerCells.count)
            {
                index += 2
                var bodyRows: [[[MarkdownInline]]] = []
                while index < lines.count {
                    let rowLine = lines[index]
                    if rowLine.trimmingCharacters(in: .whitespaces).isEmpty {
                        break
                    }
                    guard let cells = parseTableRow(rowLine) else {
                        break
                    }
                    let normalizedCells = normalizeRowCells(cells, columnCount: alignments.count)
                    bodyRows.append(normalizedCells.map { parseInlines($0) })
                    index += 1
                }
                let table = MarkdownTable(
                    headers: headerCells.map { parseInlines($0) },
                    alignments: alignments,
                    rows: bodyRows
                )
                emit(.table(table), tag: "table")
                continue
            }

            // 5. Blockquote (> ...)
            if isBlockquoteLine(line) {
                var quoteParagraphs: [[String]] = [[]]
                var rawPlainLines: [String] = []
                while index < lines.count, isBlockquoteLine(lines[index]) {
                    let stripped = stripBlockquotePrefix(lines[index])
                    if stripped.trimmingCharacters(in: .whitespaces).isEmpty {
                        if !(quoteParagraphs.last?.isEmpty ?? true) {
                            quoteParagraphs.append([])
                        }
                    } else {
                        quoteParagraphs[quoteParagraphs.count - 1].append(stripped)
                        rawPlainLines.append(stripped)
                    }
                    index += 1
                }
                let parsedParagraphs = quoteParagraphs
                    .filter { !$0.isEmpty }
                    .map { parseInlines($0.joined(separator: " ")) }
                emit(
                    .blockquote(
                        paragraphs: parsedParagraphs.isEmpty ? [[.text("")]] : parsedParagraphs,
                        plainText: rawPlainLines.joined(separator: "\n")
                    ),
                    tag: "quote"
                )
                continue
            }

            // 6. Bullet list (-, *, +)
            if parseBulletItem(line) != nil {
                var items: [MarkdownListItem] = []
                var itemIdx = 0
                while index < lines.count {
                    guard let parsed = parseBulletItem(lines[index]) else { break }
                    var textLines = [parsed.text]
                    index += 1
                    // Consume indented continuation lines belonging to this list item.
                    while index < lines.count {
                        let nextLine = lines[index]
                        let nextTrimmed = nextLine.trimmingCharacters(in: .whitespaces)
                        if nextTrimmed.isEmpty ||
                           parseBulletItem(nextLine) != nil ||
                           parseOrderedItem(nextLine) != nil ||
                           parseFenceOpen(nextLine) != nil ||
                           parseHeading(nextLine) != nil ||
                           isHorizontalRule(nextTrimmed) ||
                           isBlockquoteLine(nextLine)
                        {
                            break
                        }
                        if nextLine.hasPrefix("  ") || nextLine.hasPrefix("\t") {
                            textLines.append(nextTrimmed)
                            index += 1
                        } else {
                            break
                        }
                    }
                    let joined = textLines.joined(separator: " ")
                    items.append(
                        MarkdownListItem(
                            id: "b-\(blockCounter)-\(itemIdx)",
                            ordinal: nil,
                            indentLevel: parsed.indentLevel,
                            inlines: parseInlines(joined),
                            plainText: joined
                        )
                    )
                    itemIdx += 1
                }
                emit(.bulletList(items: items), tag: "ul")
                continue
            }

            // 7. Ordered list (1. or 1))
            if parseOrderedItem(line) != nil {
                var items: [MarkdownListItem] = []
                var itemIdx = 0
                while index < lines.count {
                    guard let parsed = parseOrderedItem(lines[index]) else { break }
                    var textLines = [parsed.text]
                    index += 1
                    while index < lines.count {
                        let nextLine = lines[index]
                        let nextTrimmed = nextLine.trimmingCharacters(in: .whitespaces)
                        if nextTrimmed.isEmpty ||
                           parseOrderedItem(nextLine) != nil ||
                           parseBulletItem(nextLine) != nil ||
                           parseFenceOpen(nextLine) != nil ||
                           parseHeading(nextLine) != nil ||
                           isHorizontalRule(nextTrimmed) ||
                           isBlockquoteLine(nextLine)
                        {
                            break
                        }
                        if nextLine.hasPrefix("  ") || nextLine.hasPrefix("\t") {
                            textLines.append(nextTrimmed)
                            index += 1
                        } else {
                            break
                        }
                    }
                    let joined = textLines.joined(separator: " ")
                    items.append(
                        MarkdownListItem(
                            id: "o-\(blockCounter)-\(itemIdx)",
                            ordinal: parsed.ordinal,
                            indentLevel: parsed.indentLevel,
                            inlines: parseInlines(joined),
                            plainText: joined
                        )
                    )
                    itemIdx += 1
                }
                emit(.orderedList(items: items), tag: "ol")
                continue
            }

            // 8. Paragraph (accumulates contiguous non-block lines)
            var paragraphLines: [String] = []
            while index < lines.count {
                let candidate = lines[index]
                let candidateTrimmed = candidate.trimmingCharacters(in: .whitespaces)
                if candidateTrimmed.isEmpty {
                    break
                }
                if !paragraphLines.isEmpty {
                    if parseFenceOpen(candidate) != nil ||
                       parseHeading(candidate) != nil ||
                       isHorizontalRule(candidateTrimmed) ||
                       isBlockquoteLine(candidate) ||
                       parseBulletItem(candidate) != nil ||
                       parseOrderedItem(candidate) != nil
                    {
                        break
                    }
                    if index + 1 < lines.count,
                       let headerCells = parseTableRow(candidate),
                       parseTableDelimiter(lines[index + 1], expectedColumns: headerCells.count) != nil
                    {
                        break
                    }
                }
                paragraphLines.append(candidate)
                index += 1
            }

            let joinedParagraph = paragraphLines.joined(separator: "\n")
            let inlines = parseInlines(joinedParagraph)
            emit(.paragraph(inlines: inlines, plainText: joinedParagraph), tag: "p")
        }

        _ = isStreaming
        return blocks
    }

    // MARK: - Inline Parser

    public static func parseInlines(_ text: String) -> [MarkdownInline] {
        guard !text.isEmpty else { return [] }
        let chars = Array(text)
        var result: [MarkdownInline] = []
        var plainBuffer = ""
        var i = 0

        func flushPlain() {
            if !plainBuffer.isEmpty {
                result.append(.text(plainBuffer))
                plainBuffer.removeAll(keepingCapacity: true)
            }
        }

        while i < chars.count {
            let ch = chars[i]

            // Backslash escape for punctuation
            if ch == "\\", i + 1 < chars.count {
                let next = chars[i + 1]
                if "\\`*_{}[]()#+-.!~|".contains(next) {
                    plainBuffer.append(next)
                    i += 2
                    continue
                }
            }

            // Inline code span: `...` (handles single or multi-backtick spans)
            if ch == "`" {
                var tickCount = 0
                while i + tickCount < chars.count, chars[i + tickCount] == "`" {
                    tickCount += 1
                }
                if let closeIndex = findClosingBackticks(in: chars, from: i + tickCount, count: tickCount) {
                    flushPlain()
                    let rawCode = String(chars[(i + tickCount)..<closeIndex])
                    let trimmedCode = (rawCode.count >= 2 && rawCode.hasPrefix(" ") && rawCode.hasSuffix(" ") && !rawCode.trimmingCharacters(in: .whitespaces).isEmpty)
                        ? String(rawCode.dropFirst().dropLast())
                        : rawCode
                    result.append(.inlineCode(trimmedCode))
                    i = closeIndex + tickCount
                    continue
                } else {
                    // Unclosed backtick during live streaming: emit literally without eating following text
                    for _ in 0..<tickCount { plainBuffer.append("`") }
                    i += tickCount
                    continue
                }
            }

            // Markdown link: [label](url)
            if ch == "[", let link = parseLink(in: chars, from: i) {
                flushPlain()
                result.append(.link(text: link.label, url: link.url))
                i = link.nextIndex
                continue
            }

            // Bold+Italic: ***...*** or ___...___
            if (ch == "*" || ch == "_"),
               i + 2 < chars.count,
               chars[i + 1] == ch,
               chars[i + 2] == ch,
               let close = findDelimiter(in: chars, from: i + 3, delimiter: [ch, ch, ch])
            {
                let inner = String(chars[(i + 3)..<close])
                if !inner.isEmpty {
                    flushPlain()
                    result.append(.boldItalic(parseInlines(inner)))
                    i = close + 3
                    continue
                }
            }

            // Bold: **...** or __...__
            if (ch == "*" || ch == "_"),
               i + 1 < chars.count,
               chars[i + 1] == ch,
               let close = findDelimiter(in: chars, from: i + 2, delimiter: [ch, ch])
            {
                let inner = String(chars[(i + 2)..<close])
                if !inner.isEmpty && !inner.hasPrefix(" ") && !inner.hasSuffix(" ") {
                    flushPlain()
                    result.append(.bold(parseInlines(inner)))
                    i = close + 2
                    continue
                }
            }

            // Strikethrough: ~~...~~
            if ch == "~",
               i + 1 < chars.count,
               chars[i + 1] == "~",
               let close = findDelimiter(in: chars, from: i + 2, delimiter: ["~", "~"])
            {
                let inner = String(chars[(i + 2)..<close])
                if !inner.isEmpty {
                    flushPlain()
                    result.append(.strikethrough(parseInlines(inner)))
                    i = close + 2
                    continue
                }
            }

            // Italic: *...* or _..._ (avoid breaking snake_case identifiers on '_')
            if ch == "*" || (ch == "_" && isWordBoundaryBefore(chars, index: i)) {
                if let close = findSingleItalicClose(in: chars, from: i + 1, marker: ch) {
                    let inner = String(chars[(i + 1)..<close])
                    if !inner.isEmpty && !inner.hasPrefix(" ") && !inner.hasSuffix(" ") {
                        flushPlain()
                        result.append(.italic(parseInlines(inner)))
                        i = close + 1
                        continue
                    }
                }
            }

            plainBuffer.append(ch)
            i += 1
        }

        flushPlain()
        return coalesceTextSpans(result)
    }

    // MARK: - Block Parsing Helpers

    private struct FenceSpec {
        let char: Character
        let length: Int
        let language: String?
    }

    private static func parseFenceOpen(_ line: String) -> FenceSpec? {
        let trimmed = line.drop(while: { $0 == " " })
        let leadingSpaces = line.count - trimmed.count
        guard leadingSpaces <= 3, let first = trimmed.first, first == "`" || first == "~" else {
            return nil
        }
        let fencePrefix = trimmed.prefix(while: { $0 == first })
        guard fencePrefix.count >= 3 else { return nil }
        let info = String(trimmed.dropFirst(fencePrefix.count)).trimmingCharacters(in: .whitespaces)
        // Backtick info strings cannot contain backticks (those are inline code spans)
        if first == "`", info.contains("`") {
            return nil
        }
        let langToken = info.split(separator: " ").first.map(String.init)
        let language = (langToken?.isEmpty ?? true) ? nil : langToken
        return FenceSpec(char: first, length: fencePrefix.count, language: language)
    }

    private static func isFenceClose(_ line: String, char: Character, minLength: Int) -> Bool {
        let trimmed = line.drop(while: { $0 == " " })
        let leadingSpaces = line.count - trimmed.count
        guard leadingSpaces <= 3 else { return false }
        let run = trimmed.prefix(while: { $0 == char })
        guard run.count >= minLength else { return false }
        let rest = trimmed.dropFirst(run.count).trimmingCharacters(in: .whitespaces)
        return rest.isEmpty
    }

    private static func parseHeading(_ line: String) -> (level: Int, text: String)? {
        let trimmed = line.drop(while: { $0 == " " })
        guard line.count - trimmed.count <= 3, trimmed.first == "#" else { return nil }
        let hashes = trimmed.prefix(while: { $0 == "#" })
        guard (1...6).contains(hashes.count) else { return nil }
        let afterHashes = trimmed.dropFirst(hashes.count)
        guard afterHashes.first == " " || afterHashes.first == "\t" else { return nil }
        var text = String(afterHashes).trimmingCharacters(in: .whitespaces)
        // Strip optional closing ATX hashes (`## Title ##`)
        while text.hasSuffix("#") {
            let withoutHash = text.dropLast()
            if withoutHash.last == " " || withoutHash.last == "#" || withoutHash.isEmpty {
                text = String(withoutHash)
            } else {
                break
            }
        }
        text = text.trimmingCharacters(in: .whitespaces)
        return (hashes.count, text)
    }

    private static func isHorizontalRule(_ trimmed: String) -> Bool {
        let noSpaces = trimmed.filter { $0 != " " && $0 != "\t" }
        guard noSpaces.count >= 3, let first = noSpaces.first else { return false }
        guard first == "-" || first == "*" || first == "_" else { return false }
        return noSpaces.allSatisfy { $0 == first }
    }

    private static func isBlockquoteLine(_ line: String) -> Bool {
        let trimmed = line.drop(while: { $0 == " " })
        return (line.count - trimmed.count) <= 3 && trimmed.first == ">"
    }

    private static func stripBlockquotePrefix(_ line: String) -> String {
        let trimmed = line.drop(while: { $0 == " " })
        guard trimmed.first == ">" else { return line }
        let after = trimmed.dropFirst()
        if after.first == " " {
            return String(after.dropFirst())
        }
        return String(after)
    }

    private static func parseBulletItem(_ line: String) -> (indentLevel: Int, text: String)? {
        let leadingSpaces = countIndentSpaces(line)
        let trimmed = line.drop(while: { $0 == " " || $0 == "\t" })
        guard let marker = trimmed.first, marker == "-" || marker == "*" || marker == "+" else {
            return nil
        }
        let afterMarker = trimmed.dropFirst()
        guard afterMarker.first == " " || afterMarker.first == "\t" else { return nil }
        let text = String(afterMarker.dropFirst()).trimmingCharacters(in: .whitespaces)
        return (leadingSpaces / 2, text)
    }

    private static func parseOrderedItem(_ line: String) -> (indentLevel: Int, ordinal: Int, text: String)? {
        let leadingSpaces = countIndentSpaces(line)
        let trimmed = line.drop(while: { $0 == " " || $0 == "\t" })
        let digits = trimmed.prefix(while: { $0.isNumber })
        guard !digits.isEmpty, digits.count <= 9, let ordinal = Int(digits) else { return nil }
        let afterDigits = trimmed.dropFirst(digits.count)
        guard let delimiter = afterDigits.first, delimiter == "." || delimiter == ")" else { return nil }
        let afterDelimiter = afterDigits.dropFirst()
        guard afterDelimiter.first == " " || afterDelimiter.first == "\t" else { return nil }
        let text = String(afterDelimiter.dropFirst()).trimmingCharacters(in: .whitespaces)
        return (leadingSpaces / 2, ordinal, text)
    }

    private static func countIndentSpaces(_ line: String) -> Int {
        var count = 0
        for ch in line {
            if ch == " " {
                count += 1
            } else if ch == "\t" {
                count += 2
            } else {
                break
            }
        }
        return count
    }

    private static func parseTableRow(_ line: String) -> [String]? {
        let trimmed = line.trimmingCharacters(in: .whitespaces)
        guard trimmed.contains("|") else { return nil }
        var body = trimmed
        if body.hasPrefix("|") { body.removeFirst() }
        if body.hasSuffix("|") && !body.hasSuffix("\\|") { body.removeLast() }

        var cells: [String] = []
        var current = ""
        let chars = Array(body)
        var i = 0
        while i < chars.count {
            if chars[i] == "\\", i + 1 < chars.count, chars[i + 1] == "|" {
                current.append("|")
                i += 2
                continue
            }
            if chars[i] == "|" {
                cells.append(current.trimmingCharacters(in: .whitespaces))
                current.removeAll(keepingCapacity: true)
            } else {
                current.append(chars[i])
            }
            i += 1
        }
        cells.append(current.trimmingCharacters(in: .whitespaces))
        return cells.count >= 2 ? cells : nil
    }

    private static func parseTableDelimiter(_ line: String, expectedColumns: Int) -> [MarkdownTableAlignment]? {
        guard let cells = parseTableRow(line), cells.count == expectedColumns else { return nil }
        var alignments: [MarkdownTableAlignment] = []
        alignments.reserveCapacity(cells.count)
        for cell in cells {
            let trimmed = cell.trimmingCharacters(in: .whitespaces)
            guard !trimmed.isEmpty else { return nil }
            let startsColon = trimmed.hasPrefix(":")
            let endsColon = trimmed.hasSuffix(":")
            var core = trimmed
            if startsColon { core.removeFirst() }
            if endsColon, !core.isEmpty { core.removeLast() }
            guard !core.isEmpty, core.allSatisfy({ $0 == "-" }) else { return nil }
            if startsColon && endsColon {
                alignments.append(.center)
            } else if endsColon {
                alignments.append(.right)
            } else {
                alignments.append(.left)
            }
        }
        return alignments
    }

    private static func normalizeRowCells(_ cells: [String], columnCount: Int) -> [String] {
        if cells.count == columnCount { return cells }
        if cells.count > columnCount { return Array(cells.prefix(columnCount)) }
        return cells + Array(repeating: "", count: columnCount - cells.count)
    }

    // MARK: - Inline Parsing Helpers

    private static func findClosingBackticks(in chars: [Character], from start: Int, count: Int) -> Int? {
        var i = start
        while i < chars.count {
            if chars[i] == "`" {
                var run = 0
                while i + run < chars.count, chars[i + run] == "`" {
                    run += 1
                }
                if run == count {
                    return i
                }
                i += run
                continue
            }
            i += 1
        }
        return nil
    }

    private static func parseLink(in chars: [Character], from start: Int) -> (label: String, url: String, nextIndex: Int)? {
        guard start < chars.count, chars[start] == "[" else { return nil }
        var i = start + 1
        var depth = 1
        while i < chars.count, depth > 0 {
            if chars[i] == "\\", i + 1 < chars.count {
                i += 2
                continue
            }
            if chars[i] == "[" { depth += 1 }
            else if chars[i] == "]" { depth -= 1 }
            if depth > 0 { i += 1 }
        }
        guard depth == 0, i + 1 < chars.count, chars[i + 1] == "(" else { return nil }
        let label = String(chars[(start + 1)..<i])
        var j = i + 2
        var parenDepth = 1
        while j < chars.count, parenDepth > 0 {
            if chars[j] == "\\", j + 1 < chars.count {
                j += 2
                continue
            }
            if chars[j] == "(" { parenDepth += 1 }
            else if chars[j] == ")" { parenDepth -= 1 }
            if parenDepth > 0 { j += 1 }
        }
        guard parenDepth == 0 else { return nil }
        let url = String(chars[(i + 2)..<j]).trimmingCharacters(in: .whitespaces)
        guard !url.isEmpty else { return nil }
        return (label, url, j + 1)
    }

    private static func findDelimiter(in chars: [Character], from start: Int, delimiter: [Character]) -> Int? {
        let dLen = delimiter.count
        guard start + dLen <= chars.count else { return nil }
        var i = start
        while i <= chars.count - dLen {
            if chars[i] == "\\", i + 1 < chars.count {
                i += 2
                continue
            }
            if chars[i] == "`" {
                var ticks = 0
                while i + ticks < chars.count, chars[i + ticks] == "`" { ticks += 1 }
                if let close = findClosingBackticks(in: chars, from: i + ticks, count: ticks) {
                    i = close + ticks
                    continue
                }
            }
            var matched = true
            for offset in 0..<dLen where chars[i + offset] != delimiter[offset] {
                matched = false
                break
            }
            if matched {
                return i
            }
            i += 1
        }
        return nil
    }

    private static func findSingleItalicClose(in chars: [Character], from start: Int, marker: Character) -> Int? {
        var i = start
        while i < chars.count {
            if chars[i] == "\\", i + 1 < chars.count {
                i += 2
                continue
            }
            if chars[i] == "`" {
                var ticks = 0
                while i + ticks < chars.count, chars[i + ticks] == "`" { ticks += 1 }
                if let close = findClosingBackticks(in: chars, from: i + ticks, count: ticks) {
                    i = close + ticks
                    continue
                }
            }
            if chars[i] == marker {
                let nextIsSame = (i + 1 < chars.count && chars[i + 1] == marker)
                if nextIsSame {
                    i += 2
                    continue
                }
                if marker == "_", !isWordBoundaryAfter(chars, index: i) {
                    i += 1
                    continue
                }
                return i
            }
            i += 1
        }
        return nil
    }

    private static func isWordBoundaryBefore(_ chars: [Character], index: Int) -> Bool {
        guard index > 0 else { return true }
        let prev = chars[index - 1]
        return !(prev.isLetter || prev.isNumber)
    }

    private static func isWordBoundaryAfter(_ chars: [Character], index: Int) -> Bool {
        guard index + 1 < chars.count else { return true }
        let next = chars[index + 1]
        return !(next.isLetter || next.isNumber)
    }

    private static func coalesceTextSpans(_ spans: [MarkdownInline]) -> [MarkdownInline] {
        var merged: [MarkdownInline] = []
        merged.reserveCapacity(spans.count)
        for span in spans {
            if case .text(let rhs) = span, case .text(let lhs) = merged.last {
                merged[merged.count - 1] = .text(lhs + rhs)
            } else {
                merged.append(span)
            }
        }
        return merged
    }
}
