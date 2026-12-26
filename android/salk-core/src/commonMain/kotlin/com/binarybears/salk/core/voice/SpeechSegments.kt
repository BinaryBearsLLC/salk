package com.binarybears.salk.core.voice

import com.binarybears.salk.core.markdown.MarkdownBlockKind
import com.binarybears.salk.core.markdown.StreamingMarkdownParser

/**
 * A piece of an answer that is read aloud in one go, tied to the block it comes from
 * so the screen can follow the voice.
 */
data class SpeechSegment(
    val blockID: String,
    val text: String,
) {
    companion object {
        /** Splits an answer into its paragraphs, lists and headings. Code and tables are not read out. */
        fun segments(markdown: String): List<SpeechSegment> =
            StreamingMarkdownParser.parse(markdown).mapNotNull { block ->
                val raw = when (val kind = block.kind) {
                    is MarkdownBlockKind.Heading -> kind.plainText
                    is MarkdownBlockKind.Paragraph -> kind.plainText
                    is MarkdownBlockKind.Blockquote -> kind.plainText
                    is MarkdownBlockKind.BulletList -> kind.items.joinToString(" ") { item ->
                        val trimmed = item.plainText.trim()
                        if (trimmed.isNotEmpty() && trimmed.last() in ".!?:;") trimmed else "$trimmed."
                    }
                    is MarkdownBlockKind.OrderedList -> kind.items.joinToString(" ") { item ->
                        val trimmed = item.plainText.trim()
                        if (trimmed.isNotEmpty() && trimmed.last() in ".!?:;") trimmed else "$trimmed."
                    }
                    is MarkdownBlockKind.CodeBlock,
                    is MarkdownBlockKind.HorizontalRule,
                    is MarkdownBlockKind.Table,
                    -> return@mapNotNull null
                }
                val text = SentenceChunker.cleanForSpeech(raw)
                if (text.isEmpty()) null else SpeechSegment(block.id, text)
            }
    }
}
