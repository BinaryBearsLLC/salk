package com.binarybears.salk.core

import com.binarybears.salk.core.markdown.MarkdownBlockKind
import com.binarybears.salk.core.markdown.MarkdownInline
import com.binarybears.salk.core.markdown.MarkdownTableAlignment
import com.binarybears.salk.core.markdown.StreamingMarkdownParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StreamingMarkdownParserTest {
    @Test
    fun parsesBlocksAndInlineFormatting() {
        val md = """
            # Title

            Hello **bold**, *italic*, `code`, and [Salk](https://example.com).

            > Quoted line

            - First item
            - Second item

            1. Step one
            2. Step two

            ---

            | Name | Value |
            | :--- | ---: |
            | RAM | 8 GB |

            ```kotlin
            val x = 42
            ```
        """.trimIndent()

        val blocks = StreamingMarkdownParser.parse(md)
        assertEquals(8, blocks.size)
        val h = assertIs<MarkdownBlockKind.Heading>(blocks[0].kind)
        assertEquals(1, h.level)
        assertEquals("Title", h.plainText)

        val p = assertIs<MarkdownBlockKind.Paragraph>(blocks[1].kind)
        assertTrue(p.inlines.any { it is MarkdownInline.Bold })
        assertTrue(p.inlines.any { it is MarkdownInline.Italic })
        assertTrue(p.inlines.any { it is MarkdownInline.InlineCode })
        assertTrue(p.inlines.any { it is MarkdownInline.Link })

        assertIs<MarkdownBlockKind.Blockquote>(blocks[2].kind)
        assertEquals(2, assertIs<MarkdownBlockKind.BulletList>(blocks[3].kind).items.size)
        assertEquals(2, assertIs<MarkdownBlockKind.OrderedList>(blocks[4].kind).items.size)
        assertIs<MarkdownBlockKind.HorizontalRule>(blocks[5].kind)

        val table = assertIs<MarkdownBlockKind.Table>(blocks[6].kind).table
        assertEquals(listOf(MarkdownTableAlignment.LEFT, MarkdownTableAlignment.RIGHT), table.alignments)
        assertEquals(1, table.rows.size)

        val code = assertIs<MarkdownBlockKind.CodeBlock>(blocks[7].kind)
        assertEquals("kotlin", code.language)
        assertEquals("val x = 42", code.code)
        assertTrue(code.isClosed)
    }

    @Test
    fun handlesUnclosedCodeFenceDuringStreaming() {
        val parser = StreamingMarkdownParser()
        parser.append("Here is code:\n```python\nprint('hi')")
        assertEquals(2, parser.blocks.size)
        val code = assertIs<MarkdownBlockKind.CodeBlock>(parser.blocks[1].kind)
        assertFalse(code.isClosed)
        assertEquals("python", code.language)

        parser.append("\n```")
        parser.finish()
        val closed = assertIs<MarkdownBlockKind.CodeBlock>(parser.blocks[1].kind)
        assertTrue(closed.isClosed)
    }

    @Test
    fun snakeCaseIdentifiersDoNotBecomeItalics() {
        val inlines = StreamingMarkdownParser.parseInlines("foo_bar_baz stays plain")
        assertEquals(1, inlines.size)
        assertEquals(MarkdownInline.Text("foo_bar_baz stays plain"), inlines.first())
    }
}
