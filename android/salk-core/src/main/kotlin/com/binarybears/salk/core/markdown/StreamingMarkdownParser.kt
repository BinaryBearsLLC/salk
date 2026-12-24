package com.binarybears.salk.core.markdown

/** Inline formatting span inside headings, paragraphs, lists, blockquotes, and table cells. */
sealed class MarkdownInline {
    data class Text(val value: String) : MarkdownInline()
    data class Bold(val children: List<MarkdownInline>) : MarkdownInline()
    data class Italic(val children: List<MarkdownInline>) : MarkdownInline()
    data class BoldItalic(val children: List<MarkdownInline>) : MarkdownInline()
    data class Strikethrough(val children: List<MarkdownInline>) : MarkdownInline()
    data class InlineCode(val code: String) : MarkdownInline()
    data class Link(val text: String, val url: String) : MarkdownInline()

    /** Flattens the inline tree into plain text for copy/accessibility/TTS. */
    val plainText: String
        get() = when (this) {
            is Text -> value
            is InlineCode -> code
            is Bold -> children.joinToString("") { it.plainText }
            is Italic -> children.joinToString("") { it.plainText }
            is BoldItalic -> children.joinToString("") { it.plainText }
            is Strikethrough -> children.joinToString("") { it.plainText }
            is Link -> text
        }
}

/** Column alignment parsed from a GFM Markdown table delimiter row. */
enum class MarkdownTableAlignment {
    LEFT,
    CENTER,
    RIGHT,
}

/** Parsed GFM Markdown table structure. */
data class MarkdownTable(
    val headers: List<List<MarkdownInline>>,
    val alignments: List<MarkdownTableAlignment>,
    val rows: List<List<List<MarkdownInline>>>,
)

/** One bullet or ordered list item. */
data class MarkdownListItem(
    val id: String,
    val ordinal: Int? = null,
    val indentLevel: Int = 0,
    val inlines: List<MarkdownInline>,
    val plainText: String,
)

/** Block-level Markdown node produced by [StreamingMarkdownParser]. */
sealed class MarkdownBlockKind {
    data class Heading(
        val level: Int,
        val inlines: List<MarkdownInline>,
        val plainText: String,
    ) : MarkdownBlockKind()

    data class Paragraph(
        val inlines: List<MarkdownInline>,
        val plainText: String,
    ) : MarkdownBlockKind()

    data class CodeBlock(
        val language: String?,
        val code: String,
        val isClosed: Boolean,
    ) : MarkdownBlockKind()

    data class BulletList(val items: List<MarkdownListItem>) : MarkdownBlockKind()
    data class OrderedList(val items: List<MarkdownListItem>) : MarkdownBlockKind()
    data class Blockquote(
        val paragraphs: List<List<MarkdownInline>>,
        val plainText: String,
    ) : MarkdownBlockKind()

    data object HorizontalRule : MarkdownBlockKind()
    data class Table(val table: MarkdownTable) : MarkdownBlockKind()
}

/** Stable-ID block element optimized for smooth 60fps Compose streaming updates. */
data class MarkdownBlock(
    val id: String,
    val kind: MarkdownBlockKind,
)

/** Zero-dependency block & inline Markdown parser supporting live streaming and unclosed code fences. */
class StreamingMarkdownParser {
    var rawText: String = ""
        private set
    var blocks: List<MarkdownBlock> = emptyList()
        private set
    var isStreaming: Boolean = true
        private set

    fun append(delta: String): List<MarkdownBlock> {
        if (delta.isEmpty()) return blocks
        rawText += delta
        isStreaming = true
        blocks = parse(rawText, isStreaming = true)
        return blocks
    }

    fun finish(): List<MarkdownBlock> {
        isStreaming = false
        blocks = parse(rawText, isStreaming = false)
        return blocks
    }

    fun update(fullText: String, isStreaming: Boolean): List<MarkdownBlock> {
        rawText = fullText
        this.isStreaming = isStreaming
        blocks = parse(fullText, isStreaming = isStreaming)
        return blocks
    }

    fun reset() {
        rawText = ""
        blocks = emptyList()
        isStreaming = true
    }

    companion object {
        private const val ESCAPABLE = "\\`*_{}[]()#+-.!~|"

        fun parse(markdown: String, isStreaming: Boolean = false): List<MarkdownBlock> {
            if (markdown.isEmpty()) return emptyList()
            val normalized = markdown.replace("\r\n", "\n").replace("\r", "\n")
            val lines = normalized.split("\n")

            val blocks = ArrayList<MarkdownBlock>()
            var index = 0
            var blockCounter = 0

            fun emit(kind: MarkdownBlockKind, tag: String) {
                blocks.add(MarkdownBlock(id = "md-$blockCounter-$tag", kind = kind))
                blockCounter += 1
            }

            while (index < lines.size) {
                val line = lines[index]
                val trimmed = line.trim()

                if (trimmed.isEmpty()) {
                    index += 1
                    continue
                }

                // 1. Fenced code block (``` or ~~~)
                val fence = parseFenceOpen(line)
                if (fence != null) {
                    index += 1
                    val codeLines = ArrayList<String>()
                    var isClosed = false
                    while (index < lines.size) {
                        val candidate = lines[index]
                        if (isFenceClose(candidate, fence.char, fence.length)) {
                            isClosed = true
                            index += 1
                            break
                        }
                        codeLines.add(candidate)
                        index += 1
                    }
                    emit(
                        MarkdownBlockKind.CodeBlock(
                            language = fence.language,
                            code = codeLines.joinToString("\n"),
                            isClosed = isClosed,
                        ),
                        tag = "code",
                    )
                    continue
                }

                // 2. ATX Heading (# ... ######)
                val heading = parseHeading(line)
                if (heading != null) {
                    emit(
                        MarkdownBlockKind.Heading(
                            level = heading.first,
                            inlines = parseInlines(heading.second),
                            plainText = heading.second,
                        ),
                        tag = "h${heading.first}",
                    )
                    index += 1
                    continue
                }

                // 3. Horizontal rule
                if (isHorizontalRule(trimmed)) {
                    emit(MarkdownBlockKind.HorizontalRule, tag = "hr")
                    index += 1
                    continue
                }

                // 4. GFM Table
                if (index + 1 < lines.size) {
                    val headerCells = parseTableRow(line)
                    val alignments = headerCells?.let { parseTableDelimiter(lines[index + 1], it.size) }
                    if (headerCells != null && alignments != null) {
                        index += 2
                        val bodyRows = ArrayList<List<List<MarkdownInline>>>()
                        while (index < lines.size) {
                            val rowLine = lines[index]
                            if (rowLine.trim().isEmpty()) break
                            val cells = parseTableRow(rowLine) ?: break
                            val normalizedCells = normalizeRowCells(cells, alignments.size)
                            bodyRows.add(normalizedCells.map { parseInlines(it) })
                            index += 1
                        }
                        emit(
                            MarkdownBlockKind.Table(
                                MarkdownTable(
                                    headers = headerCells.map { parseInlines(it) },
                                    alignments = alignments,
                                    rows = bodyRows,
                                ),
                            ),
                            tag = "table",
                        )
                        continue
                    }
                }

                // 5. Blockquote
                if (isBlockquoteLine(line)) {
                    val quoteParagraphs = mutableListOf(mutableListOf<String>())
                    val rawPlainLines = ArrayList<String>()
                    while (index < lines.size && isBlockquoteLine(lines[index])) {
                        val stripped = stripBlockquotePrefix(lines[index])
                        if (stripped.trim().isEmpty()) {
                            if (quoteParagraphs.last().isNotEmpty()) {
                                quoteParagraphs.add(mutableListOf())
                            }
                        } else {
                            quoteParagraphs.last().add(stripped)
                            rawPlainLines.add(stripped)
                        }
                        index += 1
                    }
                    val parsedParagraphs = quoteParagraphs
                        .filter { it.isNotEmpty() }
                        .map { parseInlines(it.joinToString(" ")) }
                    emit(
                        MarkdownBlockKind.Blockquote(
                            paragraphs = if (parsedParagraphs.isEmpty()) listOf(listOf(MarkdownInline.Text(""))) else parsedParagraphs,
                            plainText = rawPlainLines.joinToString("\n"),
                        ),
                        tag = "quote",
                    )
                    continue
                }

                // 6. Bullet list
                if (parseBulletItem(line) != null) {
                    val items = ArrayList<MarkdownListItem>()
                    var itemIdx = 0
                    while (index < lines.size) {
                        val parsed = parseBulletItem(lines[index]) ?: break
                        val textLines = mutableListOf(parsed.second)
                        index += 1
                        while (index < lines.size) {
                            val nextLine = lines[index]
                            val nextTrimmed = nextLine.trim()
                            if (nextTrimmed.isEmpty() ||
                                parseBulletItem(nextLine) != null ||
                                parseOrderedItem(nextLine) != null ||
                                parseFenceOpen(nextLine) != null ||
                                parseHeading(nextLine) != null ||
                                isHorizontalRule(nextTrimmed) ||
                                isBlockquoteLine(nextLine)
                            ) {
                                break
                            }
                            if (nextLine.startsWith("  ") || nextLine.startsWith("\t")) {
                                textLines.add(nextTrimmed)
                                index += 1
                            } else {
                                break
                            }
                        }
                        val joined = textLines.joinToString(" ")
                        items.add(
                            MarkdownListItem(
                                id = "b-$blockCounter-$itemIdx",
                                ordinal = null,
                                indentLevel = maxOf(0, parsed.first),
                                inlines = parseInlines(joined),
                                plainText = joined,
                            ),
                        )
                        itemIdx += 1
                    }
                    emit(MarkdownBlockKind.BulletList(items), tag = "ul")
                    continue
                }

                // 7. Ordered list
                if (parseOrderedItem(line) != null) {
                    val items = ArrayList<MarkdownListItem>()
                    var itemIdx = 0
                    while (index < lines.size) {
                        val parsed = parseOrderedItem(lines[index]) ?: break
                        val textLines = mutableListOf(parsed.third)
                        index += 1
                        while (index < lines.size) {
                            val nextLine = lines[index]
                            val nextTrimmed = nextLine.trim()
                            if (nextTrimmed.isEmpty() ||
                                parseOrderedItem(nextLine) != null ||
                                parseBulletItem(nextLine) != null ||
                                parseFenceOpen(nextLine) != null ||
                                parseHeading(nextLine) != null ||
                                isHorizontalRule(nextTrimmed) ||
                                isBlockquoteLine(nextLine)
                            ) {
                                break
                            }
                            if (nextLine.startsWith("  ") || nextLine.startsWith("\t")) {
                                textLines.add(nextTrimmed)
                                index += 1
                            } else {
                                break
                            }
                        }
                        val joined = textLines.joinToString(" ")
                        items.add(
                            MarkdownListItem(
                                id = "o-$blockCounter-$itemIdx",
                                ordinal = parsed.second,
                                indentLevel = maxOf(0, parsed.first),
                                inlines = parseInlines(joined),
                                plainText = joined,
                            ),
                        )
                        itemIdx += 1
                    }
                    emit(MarkdownBlockKind.OrderedList(items), tag = "ol")
                    continue
                }

                // 8. Paragraph
                val paragraphLines = ArrayList<String>()
                while (index < lines.size) {
                    val candidate = lines[index]
                    val candidateTrimmed = candidate.trim()
                    if (candidateTrimmed.isEmpty()) break
                    if (paragraphLines.isNotEmpty()) {
                        if (parseFenceOpen(candidate) != null ||
                            parseHeading(candidate) != null ||
                            isHorizontalRule(candidateTrimmed) ||
                            isBlockquoteLine(candidate) ||
                            parseBulletItem(candidate) != null ||
                            parseOrderedItem(candidate) != null
                        ) {
                            break
                        }
                        if (index + 1 < lines.size) {
                            val headerCells = parseTableRow(candidate)
                            if (headerCells != null && parseTableDelimiter(lines[index + 1], headerCells.size) != null) {
                                break
                            }
                        }
                    }
                    paragraphLines.add(candidate)
                    index += 1
                }
                val joinedParagraph = paragraphLines.joinToString("\n")
                emit(
                    MarkdownBlockKind.Paragraph(
                        inlines = parseInlines(joinedParagraph),
                        plainText = joinedParagraph,
                    ),
                    tag = "p",
                )
            }

            @Suppress("UNUSED_EXPRESSION")
            isStreaming
            return blocks
        }

        fun parseInlines(text: String): List<MarkdownInline> {
            if (text.isEmpty()) return emptyList()
            val chars = text.toCharArray()
            val result = ArrayList<MarkdownInline>()
            val plainBuffer = StringBuilder()
            var i = 0

            fun flushPlain() {
                if (plainBuffer.isNotEmpty()) {
                    result.add(MarkdownInline.Text(plainBuffer.toString()))
                    plainBuffer.setLength(0)
                }
            }

            while (i < chars.size) {
                val ch = chars[i]

                // Backslash escape
                if (ch == '\\' && i + 1 < chars.size && chars[i + 1] in ESCAPABLE) {
                    plainBuffer.append(chars[i + 1])
                    i += 2
                    continue
                }

                // Inline code span
                if (ch == '`') {
                    var tickCount = 0
                    while (i + tickCount < chars.size && chars[i + tickCount] == '`') tickCount += 1
                    val closeIndex = findClosingBackticks(chars, i + tickCount, tickCount)
                    if (closeIndex != null) {
                        flushPlain()
                        val rawCode = String(chars, i + tickCount, closeIndex - (i + tickCount))
                        val trimmedCode = if (rawCode.length >= 2 &&
                            rawCode.startsWith(" ") &&
                            rawCode.endsWith(" ") &&
                            rawCode.trim().isNotEmpty()
                        ) {
                            rawCode.substring(1, rawCode.length - 1)
                        } else {
                            rawCode
                        }
                        result.add(MarkdownInline.InlineCode(trimmedCode))
                        i = closeIndex + tickCount
                        continue
                    } else {
                        repeat(tickCount) { plainBuffer.append('`') }
                        i += tickCount
                        continue
                    }
                }

                // Markdown link [label](url)
                if (ch == '[') {
                    val link = parseLink(chars, i)
                    if (link != null) {
                        flushPlain()
                        result.add(MarkdownInline.Link(link.first, link.second))
                        i = link.third
                        continue
                    }
                }

                // Bold+Italic: ***...*** or ___...___
                if ((ch == '*' || ch == '_') &&
                    i + 2 < chars.size &&
                    chars[i + 1] == ch &&
                    chars[i + 2] == ch
                ) {
                    val close = findDelimiter(chars, i + 3, charArrayOf(ch, ch, ch))
                    if (close != null) {
                        val inner = String(chars, i + 3, close - (i + 3))
                        if (inner.isNotEmpty()) {
                            flushPlain()
                            result.add(MarkdownInline.BoldItalic(parseInlines(inner)))
                            i = close + 3
                            continue
                        }
                    }
                }

                // Bold: **...** or __...__
                if ((ch == '*' || ch == '_') && i + 1 < chars.size && chars[i + 1] == ch) {
                    val close = findDelimiter(chars, i + 2, charArrayOf(ch, ch))
                    if (close != null) {
                        val inner = String(chars, i + 2, close - (i + 2))
                        if (inner.isNotEmpty() && !inner.startsWith(" ") && !inner.endsWith(" ")) {
                            flushPlain()
                            result.add(MarkdownInline.Bold(parseInlines(inner)))
                            i = close + 2
                            continue
                        }
                    }
                }

                // Strikethrough: ~~...~~
                if (ch == '~' && i + 1 < chars.size && chars[i + 1] == '~') {
                    val close = findDelimiter(chars, i + 2, charArrayOf('~', '~'))
                    if (close != null) {
                        val inner = String(chars, i + 2, close - (i + 2))
                        if (inner.isNotEmpty()) {
                            flushPlain()
                            result.add(MarkdownInline.Strikethrough(parseInlines(inner)))
                            i = close + 2
                            continue
                        }
                    }
                }

                // Italic: *...* or _..._
                if (ch == '*' || (ch == '_' && isWordBoundaryBefore(chars, i))) {
                    val close = findSingleItalicClose(chars, i + 1, ch)
                    if (close != null) {
                        val inner = String(chars, i + 1, close - (i + 1))
                        if (inner.isNotEmpty() && !inner.startsWith(" ") && !inner.endsWith(" ")) {
                            flushPlain()
                            result.add(MarkdownInline.Italic(parseInlines(inner)))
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

        private data class FenceSpec(val char: Char, val length: Int, val language: String?)

        private fun parseFenceOpen(line: String): FenceSpec? {
            val trimmed = line.dropWhile { it == ' ' }
            val leadingSpaces = line.length - trimmed.length
            if (leadingSpaces > 3 || trimmed.isEmpty()) return null
            val first = trimmed[0]
            if (first != '`' && first != '~') return null
            val fencePrefix = trimmed.takeWhile { it == first }
            if (fencePrefix.length < 3) return null
            val info = trimmed.drop(fencePrefix.length).trim()
            if (first == '`' && info.contains('`')) return null
            val langToken = info.split(' ').firstOrNull()?.takeIf { it.isNotEmpty() }
            return FenceSpec(first, fencePrefix.length, langToken)
        }

        private fun isFenceClose(line: String, char: Char, minLength: Int): Boolean {
            val trimmed = line.dropWhile { it == ' ' }
            if (line.length - trimmed.length > 3) return false
            val run = trimmed.takeWhile { it == char }
            if (run.length < minLength) return false
            return trimmed.drop(run.length).trim().isEmpty()
        }

        private fun parseHeading(line: String): Pair<Int, String>? {
            val trimmed = line.dropWhile { it == ' ' }
            if (line.length - trimmed.length > 3 || !trimmed.startsWith("#")) return null
            val hashes = trimmed.takeWhile { it == '#' }
            if (hashes.length !in 1..6) return null
            val afterHashes = trimmed.drop(hashes.length)
            if (afterHashes.isEmpty() || (afterHashes[0] != ' ' && afterHashes[0] != '\t')) return null
            var text = afterHashes.trim()
            while (text.endsWith("#")) {
                val withoutHash = text.dropLast(1)
                if (withoutHash.isEmpty() || withoutHash.last() == ' ' || withoutHash.last() == '#') {
                    text = withoutHash
                } else {
                    break
                }
            }
            return hashes.length to text.trim()
        }

        private fun isHorizontalRule(trimmed: String): Boolean {
            val noSpaces = trimmed.filter { it != ' ' && it != '\t' }
            if (noSpaces.length < 3) return false
            val first = noSpaces[0]
            if (first != '-' && first != '*' && first != '_') return false
            return noSpaces.all { it == first }
        }

        private fun isBlockquoteLine(line: String): Boolean {
            val trimmed = line.dropWhile { it == ' ' }
            return (line.length - trimmed.length) <= 3 && trimmed.startsWith(">")
        }

        private fun stripBlockquotePrefix(line: String): String {
            val trimmed = line.dropWhile { it == ' ' }
            if (!trimmed.startsWith(">")) return line
            val after = trimmed.drop(1)
            return if (after.startsWith(" ")) after.drop(1) else after
        }

        private fun parseBulletItem(line: String): Pair<Int, String>? {
            val leadingSpaces = countIndentSpaces(line)
            val trimmed = line.dropWhile { it == ' ' || it == '\t' }
            if (trimmed.isEmpty()) return null
            val marker = trimmed[0]
            if (marker != '-' && marker != '*' && marker != '+') return null
            val afterMarker = trimmed.drop(1)
            if (afterMarker.isEmpty() || (afterMarker[0] != ' ' && afterMarker[0] != '\t')) return null
            return (leadingSpaces / 2) to afterMarker.drop(1).trim()
        }

        private fun parseOrderedItem(line: String): Triple<Int, Int, String>? {
            val leadingSpaces = countIndentSpaces(line)
            val trimmed = line.dropWhile { it == ' ' || it == '\t' }
            val digits = trimmed.takeWhile { it.isDigit() }
            if (digits.isEmpty() || digits.length > 9) return null
            val ordinal = digits.toIntOrNull() ?: return null
            val afterDigits = trimmed.drop(digits.length)
            if (afterDigits.isEmpty()) return null
            val delimiter = afterDigits[0]
            if (delimiter != '.' && delimiter != ')') return null
            val afterDelimiter = afterDigits.drop(1)
            if (afterDelimiter.isEmpty() || (afterDelimiter[0] != ' ' && afterDelimiter[0] != '\t')) return null
            return Triple(leadingSpaces / 2, ordinal, afterDelimiter.drop(1).trim())
        }

        private fun countIndentSpaces(line: String): Int {
            var count = 0
            for (ch in line) {
                when (ch) {
                    ' ' -> count += 1
                    '\t' -> count += 2
                    else -> break
                }
            }
            return count
        }

        private fun parseTableRow(line: String): List<String>? {
            val trimmed = line.trim()
            if (!trimmed.contains('|')) return null
            var body = trimmed
            if (body.startsWith("|")) body = body.drop(1)
            if (body.endsWith("|") && !body.endsWith("\\|")) body = body.dropLast(1)

            val cells = ArrayList<String>()
            val current = StringBuilder()
            var i = 0
            while (i < body.length) {
                if (body[i] == '\\' && i + 1 < body.length && body[i + 1] == '|') {
                    current.append('|')
                    i += 2
                    continue
                }
                if (body[i] == '|') {
                    cells.add(current.toString().trim())
                    current.setLength(0)
                } else {
                    current.append(body[i])
                }
                i += 1
            }
            cells.add(current.toString().trim())
            return if (cells.size >= 2) cells else null
        }

        private fun parseTableDelimiter(line: String, expectedColumns: Int): List<MarkdownTableAlignment>? {
            val cells = parseTableRow(line) ?: return null
            if (cells.size != expectedColumns) return null
            val alignments = ArrayList<MarkdownTableAlignment>(cells.size)
            for (cell in cells) {
                val trimmed = cell.trim()
                if (trimmed.isEmpty()) return null
                val startsColon = trimmed.startsWith(":")
                val endsColon = trimmed.endsWith(":")
                var core = trimmed
                if (startsColon) core = core.drop(1)
                if (endsColon && core.isNotEmpty()) core = core.dropLast(1)
                if (core.isEmpty() || !core.all { it == '-' }) return null
                alignments.add(
                    when {
                        startsColon && endsColon -> MarkdownTableAlignment.CENTER
                        endsColon -> MarkdownTableAlignment.RIGHT
                        else -> MarkdownTableAlignment.LEFT
                    },
                )
            }
            return alignments
        }

        private fun normalizeRowCells(cells: List<String>, columnCount: Int): List<String> = when {
            cells.size == columnCount -> cells
            cells.size > columnCount -> cells.take(columnCount)
            else -> cells + List(columnCount - cells.size) { "" }
        }

        private fun findClosingBackticks(chars: CharArray, start: Int, count: Int): Int? {
            var i = start
            while (i < chars.size) {
                if (chars[i] == '`') {
                    var run = 0
                    while (i + run < chars.size && chars[i + run] == '`') run += 1
                    if (run == count) return i
                    i += run
                    continue
                }
                i += 1
            }
            return null
        }

        private fun parseLink(chars: CharArray, start: Int): Triple<String, String, Int>? {
            if (start >= chars.size || chars[start] != '[') return null
            var i = start + 1
            var depth = 1
            while (i < chars.size && depth > 0) {
                if (chars[i] == '\\' && i + 1 < chars.size) {
                    i += 2
                    continue
                }
                if (chars[i] == '[') depth += 1
                else if (chars[i] == ']') depth -= 1
                if (depth > 0) i += 1
            }
            if (depth != 0 || i + 1 >= chars.size || chars[i + 1] != '(') return null
            val label = String(chars, start + 1, i - (start + 1))
            var j = i + 2
            var parenDepth = 1
            while (j < chars.size && parenDepth > 0) {
                if (chars[j] == '\\' && j + 1 < chars.size) {
                    j += 2
                    continue
                }
                if (chars[j] == '(') parenDepth += 1
                else if (chars[j] == ')') parenDepth -= 1
                if (parenDepth > 0) j += 1
            }
            if (parenDepth != 0) return null
            val url = String(chars, i + 2, j - (i + 2)).trim()
            if (url.isEmpty()) return null
            return Triple(label, url, j + 1)
        }

        private fun findDelimiter(chars: CharArray, start: Int, delimiter: CharArray): Int? {
            val dLen = delimiter.size
            if (start + dLen > chars.size) return null
            var i = start
            while (i <= chars.size - dLen) {
                if (chars[i] == '\\' && i + 1 < chars.size) {
                    i += 2
                    continue
                }
                if (chars[i] == '`') {
                    var ticks = 0
                    while (i + ticks < chars.size && chars[i + ticks] == '`') ticks += 1
                    val close = findClosingBackticks(chars, i + ticks, ticks)
                    if (close != null) {
                        i = close + ticks
                        continue
                    }
                }
                var matched = true
                for (offset in 0 until dLen) {
                    if (chars[i + offset] != delimiter[offset]) {
                        matched = false
                        break
                    }
                }
                if (matched) return i
                i += 1
            }
            return null
        }

        private fun findSingleItalicClose(chars: CharArray, start: Int, marker: Char): Int? {
            var i = start
            while (i < chars.size) {
                if (chars[i] == '\\' && i + 1 < chars.size) {
                    i += 2
                    continue
                }
                if (chars[i] == '`') {
                    var ticks = 0
                    while (i + ticks < chars.size && chars[i + ticks] == '`') ticks += 1
                    val close = findClosingBackticks(chars, i + ticks, ticks)
                    if (close != null) {
                        i = close + ticks
                        continue
                    }
                }
                if (chars[i] == marker) {
                    val prevIsSame = i > start && chars[i - 1] == marker
                    val nextIsSame = i + 1 < chars.size && chars[i + 1] == marker
                    if (!prevIsSame && !nextIsSame) {
                        if (marker == '_' && !isWordBoundaryAfter(chars, i)) {
                            i += 1
                            continue
                        }
                        return i
                    }
                }
                i += 1
            }
            return null
        }

        private fun isWordBoundaryBefore(chars: CharArray, index: Int): Boolean {
            if (index == 0) return true
            val prev = chars[index - 1]
            return !prev.isLetterOrDigit()
        }

        private fun isWordBoundaryAfter(chars: CharArray, index: Int): Boolean {
            if (index + 1 >= chars.size) return true
            val next = chars[index + 1]
            return !next.isLetterOrDigit()
        }

        private fun coalesceTextSpans(spans: List<MarkdownInline>): List<MarkdownInline> {
            if (spans.isEmpty()) return emptyList()
            val out = ArrayList<MarkdownInline>(spans.size)
            for (span in spans) {
                val last = out.lastOrNull()
                if (span is MarkdownInline.Text && last is MarkdownInline.Text) {
                    out[out.lastIndex] = MarkdownInline.Text(last.value + span.value)
                } else {
                    out.add(span)
                }
            }
            return out
        }
    }
}
