package com.binarybears.salk.core.domain

import com.binarybears.salk.core.platform.currentTimeEpochMs
import com.binarybears.salk.core.platform.randomUuidString
import kotlinx.serialization.Serializable

/**
 * Metadata for an offline local Knowledge Pack (e.g. a digested PDF, Markdown, or text manual).
 * Stored strictly on-device with zero cloud sync.
 */
@Serializable
data class KnowledgePack(
    val id: String = randomUuidString(),
    val title: String,
    val description: String = "",
    val sourceType: String = "txt",
    val enabled: Boolean = true,
    val chunkCount: Int = 0,
    val sizeBytes: Long = 0L,
    val sectionTitles: List<String> = emptyList(),
    val createdAtEpochMs: Long = currentTimeEpochMs(),
    val updatedAtEpochMs: Long = currentTimeEpochMs(),
)

/**
 * A single searchable passage belonging to a [KnowledgePack].
 * [imageRefs] reserves local asset references for future multimodal vision indexing.
 */
@Serializable
data class KnowledgeChunk(
    val id: String = randomUuidString(),
    val packId: String,
    val sectionHeading: String = "",
    val pageNumber: Int? = null,
    val content: String,
    val imageRefs: List<String> = emptyList(),
    val orderIndex: Int = 0,
)

/** A single ranked search result returned from local Knowledge Pack retrieval. */
@Serializable
data class KnowledgeSearchHit(
    val packId: String,
    val packTitle: String,
    val sectionHeading: String,
    val pageNumber: Int? = null,
    val excerpt: String,
    val score: Double,
)

/** Aggregated response from a local offline Knowledge Pack search. */
@Serializable
data class KnowledgeSearchResponse(
    val query: String,
    val hits: List<KnowledgeSearchHit>,
)

/** Outcome returned to the on-device LLM when it invokes the local `search_knowledge` tool. */
sealed class KnowledgeToolOutcome {
    data class Results(val response: KnowledgeSearchResponse) : KnowledgeToolOutcome()
    data object NoPacksEnabled : KnowledgeToolOutcome()
    data class Failed(val reason: String) : KnowledgeToolOutcome()
}

/**
 * Pure, deterministic document chunker and system-prompt index formatter for offline Knowledge Packs.
 *
 * Detects Markdown `#` headings, ALL-CAPS / numbered section headers, and `[Page N]` markers
 * inserted during PDF text extraction, then splits passages cleanly on paragraph and sentence
 * boundaries with bounded overlap.
 */
object KnowledgeChunker {
    private val pageMarkerRegex = Regex("""^\s*\[Page\s+(\d+)\]\s*$""", RegexOption.IGNORE_CASE)
    private val markdownHeadingRegex = Regex("""^\s{0,3}#{1,6}\s+(.+?)\s*#*\s*$""")
    private val explicitSectionRegex = Regex(
        """^(?:chapter|section|part|appendix)\s+[A-Z0-9]+(?:\.[0-9]+)*\s*(?:[:.\-–—]\s*.*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val multiLevelNumberedHeadingRegex = Regex("""^\d+(?:\.\d+)+\.?\s+[A-Z\p{Lu}].+$""")
    private val singleNumberedHeadingRegex = Regex("""^\d+[.)]\s+([A-Z\p{Lu}].+)$""")
    private val nextNumberedItemRegex = Regex("""^\d+[.)]\s+.*$""")
    private val sentenceBoundaryRegex = Regex("""(?<=[.!?])\s+""")

    /**
     * Splits [rawText] into ordered [KnowledgeChunk]s for [packId], preserving section headings
     * and optional PDF page numbers. Blank chunks are skipped.
     */
    fun chunkDocument(
        packId: String,
        rawText: String,
        targetChars: Int = 1400,
        overlapChars: Int = 180,
    ): List<KnowledgeChunk> {
        if (rawText.isBlank()) return emptyList()

        val safeTarget = targetChars.coerceAtLeast(100)
        val safeOverlap = overlapChars.coerceIn(0, safeTarget / 2)

        val normalized = rawText
            .replace("\r\n", "\n")
            .replace("\r", "\n")
        val lines = normalized.split("\n")

        val segments = parseSegments(lines)
        if (segments.isEmpty()) return emptyList()

        val chunks = mutableListOf<KnowledgeChunk>()
        var orderIndex = 0

        for (segment in segments) {
            val pieces = splitSegmentText(
                paragraphs = segment.paragraphs,
                targetChars = safeTarget,
                overlapChars = safeOverlap,
            )
            for (piece in pieces) {
                val trimmed = piece.trim()
                if (trimmed.isEmpty()) continue
                chunks.add(
                    KnowledgeChunk(
                        id = randomUuidString(),
                        packId = packId,
                        sectionHeading = segment.heading,
                        pageNumber = segment.pageNumber,
                        content = trimmed,
                        orderIndex = orderIndex++,
                    ),
                )
            }
        }

        return chunks
    }

    /**
     * Extracts up to [maxSections] distinct non-empty section headings in document order
     * (case-insensitive deduplication preserving the first seen spelling).
     */
    fun summarizeSections(chunks: List<KnowledgeChunk>, maxSections: Int = 12): List<String> {
        if (chunks.isEmpty() || maxSections <= 0) return emptyList()
        val seen = HashSet<String>()
        val result = ArrayList<String>(minOf(maxSections, chunks.size))
        for (chunk in chunks) {
            val heading = cleanHeading(chunk.sectionHeading)
            if (heading.isEmpty()) continue
            val key = heading.lowercase()
            if (seen.add(key)) {
                result.add(heading)
                if (result.size >= maxSections) break
            }
        }
        return result
    }

    /**
     * Builds a compact system-prompt directory listing ONLY enabled packs with their title
     * and top section headings, strictly bounded to [maxChars]. Returns `null` if no packs are enabled.
     */
    fun formatPromptIndex(packs: List<KnowledgePack>, maxChars: Int = 900): String? {
        val enabledPacks = packs.filter { it.enabled }
        if (enabledPacks.isEmpty() || maxChars <= 0) return null

        val header = "Active offline Knowledge Packs (use `search_knowledge` to look up passages):\n"
        if (header.length >= maxChars) {
            val firstTitle = enabledPacks.first().title.trim().ifEmpty { "Knowledge Pack" }
            return firstTitle.take(maxChars).trimEnd().ifEmpty { null }
        }

        val sb = StringBuilder(minOf(maxChars, 1024))
        sb.append(header)
        var includedCount = 0

        for (pack in enabledPacks) {
            val remaining = maxChars - sb.length
            if (remaining < 12) break

            val line = formatPackLine(pack, remaining)
            if (line.isEmpty()) break

            val withNewline = if (includedCount > 0) "\n$line" else line
            if (sb.length + withNewline.length > maxChars) {
                if (includedCount == 0) {
                    val budget = (maxChars - sb.length).coerceAtLeast(0)
                    if (budget > 0) {
                        sb.append(truncateEllipsis(line, budget))
                        includedCount += 1
                    }
                }
                break
            }
            sb.append(withNewline)
            includedCount += 1
        }

        return if (includedCount > 0) sb.toString().trimEnd() else null
    }

    private fun formatPackLine(pack: KnowledgePack, maxLineChars: Int): String {
        val title = pack.title.trim().replace(Regex("\\s+"), " ").ifEmpty { "Untitled Pack" }
        val prefix = "- $title"
        if (prefix.length >= maxLineChars) {
            return truncateEllipsis(prefix, maxLineChars)
        }

        val sections = pack.sectionTitles
            .map { cleanHeading(it) }
            .filter { it.isNotEmpty() }

        if (sections.isEmpty()) {
            val suffix = if (pack.chunkCount > 0) " (${pack.chunkCount} passages)" else ""
            val candidate = prefix + suffix
            return if (candidate.length <= maxLineChars) candidate else prefix
        }

        val sb = StringBuilder(minOf(maxLineChars, 256))
        sb.append(prefix).append(": ")
        var addedSections = 0
        for (section in sections) {
            val separator = if (addedSections == 0) "" else ", "
            if (sb.length + separator.length + section.length > maxLineChars) {
                if (addedSections == 0) {
                    val room = maxLineChars - sb.length
                    if (room >= 6) {
                        sb.append(truncateEllipsis(section, room))
                        addedSections += 1
                    }
                }
                break
            }
            sb.append(separator).append(section)
            addedSections += 1
        }

        return if (addedSections > 0) sb.toString() else prefix
    }

    private data class DocumentSegment(
        val heading: String,
        val pageNumber: Int?,
        val paragraphs: List<String>,
    )

    private fun parseSegments(lines: List<String>): List<DocumentSegment> {
        val segments = mutableListOf<DocumentSegment>()
        var currentHeading = ""
        var currentPage: Int? = null
        var currentParagraphs = mutableListOf<String>()
        val paragraphLines = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraphLines.isNotEmpty()) {
                val para = paragraphLines.joinToString("\n").trim()
                if (para.isNotEmpty()) {
                    currentParagraphs.add(para)
                }
                paragraphLines.clear()
            }
        }

        fun flushSegment() {
            flushParagraph()
            if (currentParagraphs.isNotEmpty()) {
                segments.add(
                    DocumentSegment(
                        heading = currentHeading,
                        pageNumber = currentPage,
                        paragraphs = currentParagraphs,
                    ),
                )
                currentParagraphs = mutableListOf()
            }
        }

        var prevLineBlankOrBoundary = true

        for (i in lines.indices) {
            val rawLine = lines[i]
            val trimmed = rawLine.trim()

            if (trimmed.isEmpty()) {
                flushParagraph()
                prevLineBlankOrBoundary = true
                continue
            }

            val pageMatch = pageMarkerRegex.matchEntire(trimmed)
            if (pageMatch != null) {
                val parsedPage = pageMatch.groupValues[1].toIntOrNull()
                if (parsedPage != null) {
                    flushSegment()
                    currentPage = parsedPage
                    prevLineBlankOrBoundary = true
                    continue
                }
            }

            val detectedHeading = detectHeading(
                trimmed = trimmed,
                prevLineBlankOrBoundary = prevLineBlankOrBoundary,
                nextNonEmptyLine = nextNonEmptyLine(lines, i + 1),
                nextImmediateLine = lines.getOrNull(i + 1)?.trim(),
            )
            if (detectedHeading != null) {
                flushSegment()
                currentHeading = detectedHeading
                prevLineBlankOrBoundary = true
                continue
            }

            paragraphLines.add(trimmed)
            prevLineBlankOrBoundary = false
        }

        flushSegment()
        return segments
    }

    private fun nextNonEmptyLine(lines: List<String>, startIndex: Int): String? {
        for (j in startIndex until lines.size) {
            val t = lines[j].trim()
            if (t.isNotEmpty()) return t
        }
        return null
    }

    private fun detectHeading(
        trimmed: String,
        prevLineBlankOrBoundary: Boolean,
        nextNonEmptyLine: String?,
        nextImmediateLine: String?,
    ): String? {
        // 1. Markdown headings (#, ##, ###, ...)
        val mdMatch = markdownHeadingRegex.matchEntire(trimmed)
        if (mdMatch != null) {
            val text = cleanHeading(mdMatch.groupValues[1])
            if (text.isNotEmpty() && text.length <= 120) return text
        }

        if (!prevLineBlankOrBoundary || trimmed.length > 90) return null

        // 2. Explicit "Chapter / Section / Part / Appendix ..." headers
        if (explicitSectionRegex.matches(trimmed) && !trimmed.endsWith(",") && !trimmed.endsWith(";")) {
            return cleanHeading(trimmed)
        }

        // 3. Multi-level numbered section headings (e.g. "2.1 Wet Wood Fire Starting")
        if (
            multiLevelNumberedHeadingRegex.matches(trimmed) &&
            !trimmed.endsWith(".") &&
            !trimmed.endsWith(",") &&
            !trimmed.endsWith(";")
        ) {
            return cleanHeading(trimmed)
        }

        // 4. Single-level numbered section headings (e.g. "1. Fire Starting"), excluding numbered lists
        val singleNumMatch = singleNumberedHeadingRegex.matchEntire(trimmed)
        if (singleNumMatch != null) {
            val wordCount = trimmed.split(Regex("\\s+")).size
            val endsLikeSentence = trimmed.last() in charArrayOf('.', '!', '?', ',', ';')
            val followedByNextListItem = nextImmediateLine != null && nextNumberedItemRegex.matches(nextImmediateLine)
            val followedBySameListAfterBlank =
                nextImmediateLine.isNullOrEmpty() &&
                    nextNonEmptyLine != null &&
                    nextNumberedItemRegex.matches(nextNonEmptyLine) &&
                    wordCount > 5
            if (trimmed.length <= 70 && wordCount <= 9 && !endsLikeSentence && !followedByNextListItem && !followedBySameListAfterBlank) {
                return cleanHeading(trimmed)
            }
        }

        // 5. ALL-CAPS section headers (e.g. "HYPOTHERMIA FIRST AID")
        if (isAllCapsHeading(trimmed)) {
            return cleanHeading(trimmed)
        }

        return null
    }

    private fun isAllCapsHeading(trimmed: String): Boolean {
        if (trimmed.length !in 3..80) return false
        if (trimmed.endsWith(",") || trimmed.endsWith(";")) return false
        val words = trimmed.split(Regex("\\s+"))
        if (words.size > 10) return false

        var upperLetters = 0
        for (ch in trimmed) {
            if (ch.isLowerCase()) return false
            if (ch.isUpperCase()) upperLetters++
        }
        return upperLetters >= 2
    }

    private fun cleanHeading(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ")

    private fun splitSegmentText(
        paragraphs: List<String>,
        targetChars: Int,
        overlapChars: Int,
    ): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()

        fun flushCurrent(): String? {
            val text = current.toString().trim()
            current.setLength(0)
            if (text.isNotEmpty()) {
                result.add(text)
                return text
            }
            return null
        }

        for (paragraph in paragraphs) {
            if (paragraph.isBlank()) continue

            if (paragraph.length <= targetChars) {
                if (current.isEmpty()) {
                    current.append(paragraph)
                } else if (current.length + 2 + paragraph.length <= targetChars) {
                    current.append("\n\n").append(paragraph)
                } else {
                    val emitted = flushCurrent()
                    val overlap = if (emitted != null && overlapChars > 0) {
                        extractOverlapTail(emitted, overlapChars)
                    } else {
                        ""
                    }
                    if (overlap.isNotEmpty() && overlap.length + 2 + paragraph.length <= targetChars) {
                        current.append(overlap).append("\n\n").append(paragraph)
                    } else if (overlap.isNotEmpty()) {
                        // Paragraph is close to targetChars; prepend a smaller overlap slice so we never exceed target
                        val maxOverlap = (targetChars - paragraph.length - 2).coerceAtLeast(0)
                        val trimmedOverlap = if (maxOverlap >= 24) extractOverlapTail(emitted!!, maxOverlap) else ""
                        if (trimmedOverlap.isNotEmpty()) {
                            current.append(trimmedOverlap).append("\n\n").append(paragraph)
                        } else {
                            current.append(paragraph)
                        }
                    } else {
                        current.append(paragraph)
                    }
                }
            } else {
                // Paragraph itself exceeds targetChars: seed overlap from previous emitted chunk if any.
                val previousEmitted = flushCurrent() ?: result.lastOrNull()
                val seedOverlap = if (previousEmitted != null && overlapChars > 0) {
                    extractOverlapTail(previousEmitted, overlapChars)
                } else {
                    ""
                }
                val longPieces = splitOversizedParagraph(
                    paragraph = paragraph,
                    seedOverlap = seedOverlap,
                    targetChars = targetChars,
                    overlapChars = overlapChars,
                )
                result.addAll(longPieces)
            }
        }

        flushCurrent()
        return result
    }

    private fun splitOversizedParagraph(
        paragraph: String,
        seedOverlap: String,
        targetChars: Int,
        overlapChars: Int,
    ): List<String> {
        val sentences = sentenceBoundaryRegex
            .split(paragraph.trim())
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val units = mutableListOf<String>()
        for (sentence in sentences) {
            if (sentence.length <= targetChars) {
                units.add(sentence)
            } else {
                units.addAll(splitByWords(sentence, targetChars))
            }
        }

        val pieces = mutableListOf<String>()
        val current = StringBuilder()
        if (seedOverlap.isNotEmpty() && units.isNotEmpty() && seedOverlap.length + 2 + units.first().length <= targetChars) {
            current.append(seedOverlap).append("\n\n")
        }

        for (unit in units) {
            if (current.isEmpty()) {
                current.append(unit)
            } else if (current.length + 1 + unit.length <= targetChars) {
                if (!current.endsWith("\n")) current.append(' ')
                current.append(unit)
            } else {
                val emitted = current.toString().trim()
                if (emitted.isNotEmpty()) pieces.add(emitted)
                current.setLength(0)

                val overlap = if (emitted.isNotEmpty() && overlapChars > 0) {
                    val maxAllowed = (targetChars - unit.length - 1).coerceAtMost(overlapChars)
                    if (maxAllowed >= 20) extractOverlapTail(emitted, maxAllowed) else ""
                } else {
                    ""
                }
                if (overlap.isNotEmpty()) {
                    current.append(overlap).append(' ').append(unit)
                } else {
                    current.append(unit)
                }
            }
        }

        val tail = current.toString().trim()
        if (tail.isNotEmpty()) pieces.add(tail)
        return pieces
    }

    private fun splitByWords(text: String, maxChars: Int): List<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val pieces = mutableListOf<String>()
        val current = StringBuilder()

        for (word in words) {
            if (word.length > maxChars) {
                if (current.isNotEmpty()) {
                    pieces.add(current.toString())
                    current.setLength(0)
                }
                var idx = 0
                while (idx < word.length) {
                    val end = minOf(idx + maxChars, word.length)
                    pieces.add(word.substring(idx, end))
                    idx = end
                }
                continue
            }

            if (current.isEmpty()) {
                current.append(word)
            } else if (current.length + 1 + word.length <= maxChars) {
                current.append(' ').append(word)
            } else {
                pieces.add(current.toString())
                current.setLength(0)
                current.append(word)
            }
        }

        if (current.isNotEmpty()) pieces.add(current.toString())
        return pieces
    }

    /**
     * Extracts up to [maxOverlap] trailing characters from [text], snapping forward to a
     * sentence or whitespace boundary so words are never sliced mid-token.
     */
    private fun extractOverlapTail(text: String, maxOverlap: Int): String {
        if (maxOverlap <= 0 || text.isEmpty()) return ""
        if (text.length <= maxOverlap) return text.trim()

        val startIndex = text.length - maxOverlap
        val candidate = text.substring(startIndex)

        // Prefer snapping to the start of a sentence inside the first half of the overlap window.
        val sentenceMatch = sentenceBoundaryRegex.find(candidate)
        if (sentenceMatch != null && sentenceMatch.range.last + 1 < candidate.length) {
            val snapped = candidate.substring(sentenceMatch.range.last + 1).trim()
            if (snapped.length >= maxOverlap / 3) return snapped
        }

        // Otherwise snap forward to the next whitespace boundary if we landed mid-word.
        val prevChar = text[startIndex - 1]
        if (!prevChar.isWhitespace() && !candidate[0].isWhitespace()) {
            val spaceIdx = candidate.indexOfFirst { it.isWhitespace() }
            if (spaceIdx in 0 until candidate.length - 1) {
                return candidate.substring(spaceIdx + 1).trim()
            }
        }

        return candidate.trim()
    }

    private fun truncateEllipsis(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        if (maxChars <= 1) return text.take(maxChars)
        return text.take(maxChars - 1).trimEnd() + "…"
    }
}
