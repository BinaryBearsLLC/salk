package com.binarybears.salk.core.voice

/**
 * Low-latency streaming sentence chunker that segments live LLM token deltas into natural
 * spoken phrases for on-device Supertonic 3 TTS synthesis.
 */
class SentenceChunker(
    minSentenceCharacters: Int = 20,
    maxClauseCharacters: Int = 160,
    val cleanMarkdownForSpeech: Boolean = true,
    val fastFirstClause: Boolean = false,
) {
    val minSentenceCharacters: Int = maxOf(1, minSentenceCharacters)
    val maxClauseCharacters: Int = maxOf(this.minSentenceCharacters + 20, maxClauseCharacters)

    private var buffer: String = ""
    private var hasEmittedFirstChunk: Boolean = false

    val pendingText: String get() = buffer

    /** Appends a streamed token delta and returns zero or more ready-to-speak chunks. */
    fun append(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        buffer += delta
        return extractReadyChunks()
    }

    /** Flushes any remaining buffered text when the LLM finishes streaming. */
    fun flush(): String? {
        val current = buffer
        buffer = ""
        val cleaned = prepareOutput(current)
        if (cleaned.isNotEmpty()) {
            hasEmittedFirstChunk = true
        }
        return cleaned.ifEmpty { null }
    }

    fun reset() {
        buffer = ""
        hasEmittedFirstChunk = false
    }

    private fun extractReadyChunks(): List<String> {
        val emitted = ArrayList<String>()
        while (true) {
            val splitIdx = if (fastFirstClause && !hasEmittedFirstChunk) {
                findFastFirstSplitIndex(buffer)
            } else {
                findSplitIndex(buffer)
            } ?: break
            val prefix = buffer.substring(0, splitIdx)
            buffer = buffer.substring(splitIdx).dropWhile { it == ' ' || it == '\t' || it == '\n' }
            val candidate = prepareOutput(prefix)
            if (candidate.isNotEmpty()) {
                emitted.add(candidate)
                hasEmittedFirstChunk = true
            }
        }
        return emitted
    }

    /**
     * Ultra-low-latency split heuristic for the very first spoken clause in Voice Loop:
     * - Splits immediately on any terminal sentence punctuation (`.`, `!`, `?` + whitespace),
     * - Splits on a natural clause boundary (`:`, `;`, `,`, `—`, `–` + whitespace) once >= 4 words exist,
     * - Splits on a newline once >= 2 words exist,
     * - Falls back to splitting right after the 10th word so TTS starts while the LLM is still streaming.
     */
    private fun findFastFirstSplitIndex(text: String): Int? {
        if (countOccurrences("```", text) % 2 == 1) return null

        val paraBreak = text.indexOf("\n\n")
        if (paraBreak >= 1) return paraBreak + 2

        var idx = 0
        var wordCount = 0
        var inWord = false
        var tenthWordEnd: Int? = null

        while (idx < text.length) {
            val ch = text[idx]
            if (ch.isWhitespace()) {
                if (inWord) {
                    wordCount += 1
                    inWord = false
                    if (wordCount == 10 && tenthWordEnd == null) {
                        tenthWordEnd = idx + 1
                    }
                }
                if (ch == '\n' && wordCount >= 2) {
                    return idx + 1
                }
                idx += 1
                continue
            } else {
                inWord = true
            }

            if (ch == '.' || ch == '!' || ch == '?') {
                var endIdx = idx + 1
                while (endIdx < text.length && (text[endIdx] == '.' || text[endIdx] == '!' || text[endIdx] == '?')) {
                    endIdx += 1
                }
                while (endIdx < text.length && text[endIdx] in "\"')]") {
                    endIdx += 1
                }
                if (endIdx < text.length && text[endIdx].isWhitespace()) {
                    if (ch == '.' && (isDecimalPoint(text, idx) || isAbbreviationPeriod(text, idx))) {
                        idx = endIdx
                        continue
                    }
                    if (endIdx >= 2) return endIdx
                }
            } else if (ch == ':' || ch == ';' || ch == ',' || ch == '—' || ch == '–') {
                val endIdx = idx + 1
                if (endIdx < text.length && text[endIdx].isWhitespace()) {
                    val wordsSoFar = if (inWord) wordCount + 1 else wordCount
                    if (wordsSoFar >= 4) {
                        return endIdx
                    }
                }
            }
            idx += 1
        }

        return tenthWordEnd
    }

    private fun findSplitIndex(text: String): Int? {
        if (countOccurrences("```", text) % 2 == 1) return null

        // 1. Hard paragraph break
        val paraBreak = text.indexOf("\n\n")
        if (paraBreak >= 1) return paraBreak + 2

        // 2. Sentence-ending punctuation followed by whitespace
        var idx = 0
        var charCount = 0
        while (idx < text.length) {
            val ch = text[idx]
            charCount += 1

            if (ch == '.' || ch == '!' || ch == '?') {
                var endIdx = idx + 1
                while (endIdx < text.length && (text[endIdx] == '.' || text[endIdx] == '!' || text[endIdx] == '?')) {
                    endIdx += 1
                }
                while (endIdx < text.length && text[endIdx] in "\"')]") {
                    endIdx += 1
                }
                if (endIdx < text.length && text[endIdx].isWhitespace()) {
                    if (ch == '.') {
                        if (isDecimalPoint(text, idx) || isAbbreviationPeriod(text, idx)) {
                            idx = endIdx
                            continue
                        }
                    }
                    if (charCount >= minSentenceCharacters) return endIdx
                }
            }
            idx += 1
        }

        // 3. Soft clause split
        if (text.length >= maxClauseCharacters) {
            var bestSoft: Int? = null
            for (i in text.indices) {
                val ch = text[i]
                val nextIdx = i + 1
                if ((ch == ',' || ch == ';' || ch == ':' || ch == '\n') &&
                    (i + 1) >= minSentenceCharacters &&
                    nextIdx < text.length &&
                    (ch == '\n' || text[nextIdx].isWhitespace())
                ) {
                    bestSoft = nextIdx
                }
            }
            if (bestSoft != null) return bestSoft

            val lastSpace = text.indexOfLast { it.isWhitespace() }
            if (lastSpace >= minSentenceCharacters) return lastSpace + 1
        }

        return null
    }

    private fun prepareOutput(raw: String): String =
        if (cleanMarkdownForSpeech) cleanForSpeech(raw) else raw.trim()

    private fun isDecimalPoint(text: String, dotIndex: Int): Boolean {
        if (dotIndex <= 0 || dotIndex + 1 >= text.length) return false
        return text[dotIndex - 1].isDigit() && text[dotIndex + 1].isDigit()
    }

    private fun isAbbreviationPeriod(text: String, dotIndex: Int): Boolean {
        var wordStart = dotIndex
        while (wordStart > 0) {
            val ch = text[wordStart - 1]
            if (ch.isLetter() || ch == '.') wordStart -= 1 else break
        }
        val token = text.substring(wordStart, dotIndex).lowercase()
        if (token.isEmpty()) return false
        if (token in NON_TERMINAL_ABBREVIATIONS) return true
        if (token.length == 1 && token[0].isLetter()) return true
        return false
    }

    private fun countOccurrences(needle: String, haystack: String): Int {
        var count = 0
        var start = 0
        while (true) {
            val found = haystack.indexOf(needle, start)
            if (found < 0) break
            count += 1
            start = found + needle.length
        }
        return count
    }

    companion object {
        private val NON_TERMINAL_ABBREVIATIONS = setOf(
            "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st",
            "vs", "etc", "fig", "no", "vol", "inc", "ltd", "co",
            "e.g", "i.e", "u.s", "u.k", "u.s.a",
        )

        /** The words of an answer as shown while they are spoken: no formatting marks, paragraphs kept apart. */
        fun caption(raw: String): String =
            raw.replace("\r\n", "\n")
                .split("\n\n")
                .map(::cleanForSpeech)
                .filter { it.isNotEmpty() }
                .joinToString("\n\n")

        /** Strips visual Markdown syntax so spoken output reads naturally. */
        fun cleanForSpeech(raw: String): String {
            var text = raw.replace("\r\n", "\n").replace("\r", "\n")

            // Remove fenced code blocks
            while (true) {
                val open = text.indexOf("```")
                if (open < 0) break
                val close = text.indexOf("```", startIndex = open + 3)
                text = if (close >= 0) {
                    text.replaceRange(open, close + 3, " ")
                } else {
                    text.replaceRange(open, text.length, " ")
                }
            }

            text = stripMarkdownLinks(text)

            val lines = text.split("\n").map { line ->
                var s = line.trim()
                while (s.startsWith("#")) s = s.drop(1)
                while (s.startsWith(">")) s = s.drop(1)
                s = s.trim()
                if (s.startsWith("- ") || s.startsWith("* ") || s.startsWith("+ ")) {
                    s = s.drop(2)
                }
                s
            }
            text = lines.joinToString(" ")

            for (token in listOf("***", "___", "**", "__", "~~", "`", "*")) {
                text = text.replace(token, "")
            }

            return text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        }

        private fun stripMarkdownLinks(input: String): String {
            val out = StringBuilder(input.length)
            var i = 0
            while (i < input.length) {
                if (input[i] == '[') {
                    var j = i + 1
                    while (j < input.length && input[j] != ']' && input[j] != '\n') j += 1
                    if (j + 1 < input.length && input[j] == ']' && input[j + 1] == '(') {
                        var k = j + 2
                        while (k < input.length && input[k] != ')' && input[k] != '\n') k += 1
                        if (k < input.length && input[k] == ')') {
                            out.append(input, i + 1, j)
                            i = k + 1
                            continue
                        }
                    }
                }
                out.append(input[i])
                i += 1
            }
            return out.toString()
        }
    }
}
