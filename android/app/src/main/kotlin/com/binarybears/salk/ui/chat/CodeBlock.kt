package com.binarybears.salk.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import kotlinx.coroutines.delay

@Composable
fun CodeBlockView(
    language: String?,
    code: String,
    isClosed: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000L)
            copied = false
        }
    }

    val highlighted = remember(code, language) { highlightCode(code, language) }
    val shape = RoundedCornerShape(SalkRadius.code)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.codeBackground)
            .border(1.dp, c.hairline, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.codeHeader)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = (language?.takeIf { it.isNotBlank() } ?: "code").lowercase(),
                    style = SalkType.captionMedium,
                    color = c.codeSecondary,
                )
                if (!isClosed) {
                    Spacer(modifier = Modifier.width(8.dp))
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 1.5.dp,
                        color = c.accent,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(SalkRadius.pill))
                    .clickable {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = if (copied) c.accent else c.codeSecondary,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (copied) "Copied" else "Copy",
                    style = SalkType.captionMedium,
                    color = if (copied) c.accent else c.codeSecondary,
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(14.dp),
        ) {
            SelectionContainer {
                Text(
                    text = highlighted,
                    style = SalkType.code,
                    color = c.codeText,
                    softWrap = false,
                )
            }
        }
    }
}

private val CODE_KEYWORD_COLOR = Color(0xFFFF8C66)
private val CODE_STRING_COLOR = Color(0xFFA9D6A5)
private val CODE_COMMENT_COLOR = Color(0xFF7D7B73)
private val CODE_NUMBER_COLOR = Color(0xFFE9C478)
private val CODE_TYPE_COLOR = Color(0xFF9AC5F4)

private val COMMON_KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "enum", "sealed", "data",
    "override", "private", "public", "internal", "protected", "return", "if", "else",
    "when", "for", "while", "do", "try", "catch", "finally", "throw", "import", "package",
    "suspend", "async", "await", "function", "const", "let", "export", "default", "from",
    "def", "lambda", "with", "yield", "pass", "None", "True", "False", "true", "false", "null",
    "nil", "struct", "func", "guard", "switch", "case", "break", "continue", "in", "is", "as",
    "fn", "mut", "pub", "impl", "trait", "match", "use", "mod", "SELECT", "FROM", "WHERE",
    "INSERT", "UPDATE", "DELETE", "CREATE", "TABLE", "JOIN", "ORDER", "BY", "GROUP",
)

private val TOKEN_REGEX = Regex(
    """(//[^\n]*|#[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\b\d+(?:\.\d+)?\b|\b[A-Za-z_][A-Za-z0-9_]*\b)""",
)

private fun highlightCode(code: String, language: String?): AnnotatedString {
    if (code.isEmpty()) return AnnotatedString("")
    val lang = language?.lowercase().orEmpty()
    val usesHashComments = lang in setOf("python", "py", "bash", "sh", "zsh", "shell", "yaml", "yml", "toml", "ruby", "rb")

    return buildAnnotatedString {
        append(code)
        for (match in TOKEN_REGEX.findAll(code)) {
            val token = match.value
            val start = match.range.first
            val end = match.range.last + 1
            val style = when {
                token.startsWith("//") || token.startsWith("/*") || (usesHashComments && token.startsWith("#")) ->
                    SpanStyle(color = CODE_COMMENT_COLOR)
                token.startsWith("\"") || token.startsWith("'") ->
                    SpanStyle(color = CODE_STRING_COLOR)
                token[0].isDigit() ->
                    SpanStyle(color = CODE_NUMBER_COLOR)
                token in COMMON_KEYWORDS ->
                    SpanStyle(color = CODE_KEYWORD_COLOR, fontWeight = FontWeight.Medium)
                token[0].isUpperCase() && token.length > 1 && token.any { it.isLowerCase() } ->
                    SpanStyle(color = CODE_TYPE_COLOR)
                else -> null
            }
            if (style != null) {
                addStyle(style, start, end)
            }
        }
    }
}
