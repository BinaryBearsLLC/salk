package com.binarybears.salk.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.binarybears.salk.core.markdown.MarkdownBlock
import com.binarybears.salk.core.markdown.MarkdownBlockKind
import com.binarybears.salk.core.markdown.MarkdownInline
import com.binarybears.salk.core.markdown.MarkdownTable
import com.binarybears.salk.core.markdown.MarkdownTableAlignment
import com.binarybears.salk.core.markdown.StreamingMarkdownParser
import com.binarybears.salk.ui.theme.SalkColors
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType

@Composable
fun StreamingMarkdownView(
    text: String,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
    speakingBlockID: String? = null,
) {
    val c = SalkTheme.colors
    val blocks = remember(text, isStreaming) {
        StreamingMarkdownParser.parse(text, isStreaming = isStreaming)
    }

    SelectionContainer {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (block in blocks) {
                val targetAlpha = if (speakingBlockID != null && block.id != speakingBlockID) 0.42f else 1f
                val alpha by animateFloatAsState(targetValue = targetAlpha, label = "blockReadAlpha")
                Box(modifier = Modifier.alpha(alpha)) {
                    MarkdownBlockNode(block = block, colors = c)
                }
            }
        }
    }
}

@Composable
private fun MarkdownBlockNode(
    block: MarkdownBlock,
    colors: SalkColors,
) {
    when (val kind = block.kind) {
        is MarkdownBlockKind.Heading -> {
            val style = when (kind.level) {
                1 -> SalkType.title.copy(fontSize = 22.sp, lineHeight = 28.sp)
                2 -> SalkType.sectionTitle.copy(fontSize = 19.sp, lineHeight = 25.sp)
                3 -> SalkType.sectionTitle
                else -> SalkType.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
            }
            Text(
                text = buildInlineAnnotatedString(kind.inlines, colors),
                style = style,
                color = colors.inkPrimary,
                modifier = Modifier.padding(top = if (kind.level <= 2) 6.dp else 2.dp),
            )
        }

        is MarkdownBlockKind.Paragraph -> {
            Text(
                text = buildInlineAnnotatedString(kind.inlines, colors),
                style = SalkType.body,
                color = colors.inkPrimary,
            )
        }

        is MarkdownBlockKind.CodeBlock -> {
            CodeBlockView(
                language = kind.language,
                code = kind.code,
                isClosed = kind.isClosed,
            )
        }

        is MarkdownBlockKind.BulletList -> {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (item in kind.items) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (item.indentLevel * 14).dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = "•",
                            style = SalkType.bodyMedium,
                            color = colors.inkSecondary,
                            modifier = Modifier.width(18.dp),
                        )
                        Text(
                            text = buildInlineAnnotatedString(item.inlines, colors),
                            style = SalkType.body,
                            color = colors.inkPrimary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        is MarkdownBlockKind.OrderedList -> {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((idx, item) in kind.items.withIndex()) {
                    val number = item.ordinal ?: (idx + 1)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (item.indentLevel * 14).dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = "$number.",
                            style = SalkType.bodyMedium,
                            color = colors.inkSecondary,
                            modifier = Modifier.widthIn(min = 24.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = buildInlineAnnotatedString(item.inlines, colors),
                            style = SalkType.body,
                            color = colors.inkPrimary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        is MarkdownBlockKind.Blockquote -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
            ) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.accent.copy(alpha = 0.7f)),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (paragraph in kind.paragraphs) {
                        Text(
                            text = buildInlineAnnotatedString(paragraph, colors),
                            style = SalkType.body.copy(fontStyle = FontStyle.Italic),
                            color = colors.inkSecondary,
                        )
                    }
                }
            }
        }

        is MarkdownBlockKind.HorizontalRule -> {
            SalkHairline(modifier = Modifier.padding(vertical = 4.dp))
        }

        is MarkdownBlockKind.Table -> {
            MarkdownTableView(table = kind.table, colors = colors)
        }
    }
}

@Composable
private fun MarkdownTableView(
    table: MarkdownTable,
    colors: SalkColors,
) {
    val shape = RoundedCornerShape(SalkRadius.card)
    val columnCount = maxOf(
        table.headers.size,
        table.rows.maxOfOrNull { it.size } ?: 0,
    )
    if (columnCount == 0) return

    // Compute consistent column widths across header and all data rows so columns align cleanly.
    val columnWidths = remember(table) {
        List(columnCount) { colIdx ->
            var maxChars = plainTextLength(table.headers.getOrNull(colIdx).orEmpty())
            for (row in table.rows) {
                maxChars = maxOf(maxChars, plainTextLength(row.getOrNull(colIdx).orEmpty()))
            }
            val estimatedDp = (maxChars * 8.2f + 28f).coerceIn(104f, 220f)
            estimatedDp.dp
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, colors.hairline, shape)
            .horizontalScroll(rememberScrollState()),
    ) {
        Column(modifier = Modifier.width(IntrinsicSize.Max)) {
            // Header row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface),
            ) {
                for (colIdx in 0 until columnCount) {
                    val cell = table.headers.getOrNull(colIdx).orEmpty()
                    val align = table.alignments.getOrNull(colIdx).toTextAlign()
                    TableCell(
                        inlines = cell,
                        colors = colors,
                        style = SalkType.subbody.copy(fontWeight = FontWeight.SemiBold),
                        textAlign = align,
                        modifier = Modifier.width(columnWidths[colIdx]),
                    )
                }
            }
            SalkHairline()
            // Data rows
            table.rows.forEachIndexed { rowIdx, row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (rowIdx % 2 == 1) colors.surface.copy(alpha = 0.45f) else colors.canvas,
                        ),
                ) {
                    for (colIdx in 0 until columnCount) {
                        val cell = row.getOrNull(colIdx).orEmpty()
                        val align = table.alignments.getOrNull(colIdx).toTextAlign()
                        TableCell(
                            inlines = cell,
                            colors = colors,
                            style = SalkType.subbody,
                            textAlign = align,
                            modifier = Modifier.width(columnWidths[colIdx]),
                        )
                    }
                }
                if (rowIdx < table.rows.lastIndex) {
                    SalkHairline()
                }
            }
        }
    }
}

@Composable
private fun TableCell(
    inlines: List<MarkdownInline>,
    colors: SalkColors,
    style: TextStyle,
    textAlign: TextAlign,
    modifier: Modifier = Modifier,
) {
    Text(
        text = buildInlineAnnotatedString(inlines, colors),
        style = style.copy(textAlign = textAlign),
        color = colors.inkPrimary,
        modifier = modifier.padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

private fun plainTextLength(inlines: List<MarkdownInline>): Int {
    var total = 0
    for (node in inlines) {
        total += when (node) {
            is MarkdownInline.Text -> node.value.length
            is MarkdownInline.Bold -> plainTextLength(node.children)
            is MarkdownInline.Italic -> plainTextLength(node.children)
            is MarkdownInline.BoldItalic -> plainTextLength(node.children)
            is MarkdownInline.Strikethrough -> plainTextLength(node.children)
            is MarkdownInline.InlineCode -> node.code.length + 2
            is MarkdownInline.Link -> node.text.length
        }
    }
    return total
}

private fun MarkdownTableAlignment?.toTextAlign(): TextAlign = when (this) {
    MarkdownTableAlignment.CENTER -> TextAlign.Center
    MarkdownTableAlignment.RIGHT -> TextAlign.End
    MarkdownTableAlignment.LEFT, null -> TextAlign.Start
}

private fun buildInlineAnnotatedString(
    inlines: List<MarkdownInline>,
    colors: SalkColors,
): AnnotatedString = buildAnnotatedString {
    fun appendInline(node: MarkdownInline) {
        when (node) {
            is MarkdownInline.Text -> append(node.value)
            is MarkdownInline.Bold -> {
                val start = length
                node.children.forEach(::appendInline)
                addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), start, length)
            }
            is MarkdownInline.Italic -> {
                val start = length
                node.children.forEach(::appendInline)
                addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, length)
            }
            is MarkdownInline.BoldItalic -> {
                val start = length
                node.children.forEach(::appendInline)
                addStyle(
                    SpanStyle(fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic),
                    start,
                    length,
                )
            }
            is MarkdownInline.Strikethrough -> {
                val start = length
                node.children.forEach(::appendInline)
                addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), start, length)
            }
            is MarkdownInline.InlineCode -> {
                val start = length
                append(" ${node.code} ")
                addStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        background = colors.surfaceSecondary,
                        color = colors.inkPrimary,
                    ),
                    start,
                    length,
                )
            }
            is MarkdownInline.Link -> {
                val start = length
                val safeUrl = node.url.trim()
                val isWebUrl = safeUrl.startsWith("https://", ignoreCase = true) ||
                    safeUrl.startsWith("http://", ignoreCase = true)
                if (isWebUrl) {
                    pushLink(
                        LinkAnnotation.Url(
                            url = safeUrl,
                            styles = TextLinkStyles(
                                style = SpanStyle(
                                    color = colors.accent,
                                    textDecoration = TextDecoration.Underline,
                                ),
                            ),
                        ),
                    )
                    append(node.text)
                    pop()
                } else {
                    append(node.text)
                    addStyle(
                        SpanStyle(color = colors.accent, textDecoration = TextDecoration.Underline),
                        start,
                        length,
                    )
                }
            }
        }
    }
    inlines.forEach(::appendInline)
}
