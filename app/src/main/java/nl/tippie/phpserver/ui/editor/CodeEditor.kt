package nl.tippie.phpserver.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import nl.tippie.phpserver.core.server.ConfigLanguage
import nl.tippie.phpserver.ui.theme.MonoStyle

@Immutable
data class EditorColors(
    val comment: Color, val string: Color, val keyword: Color, val section: Color,
    val key: Color, val variable: Color, val number: Color, val match: Color,
)

@Composable
fun editorColors(): EditorColors {
    val dark = MaterialTheme.colorScheme.background.let { (it.red + it.green + it.blue) / 3 < 0.5f }
    return if (dark) EditorColors(
        comment = Color(0xFF7F8C8D), string = Color(0xFFA5D6A7), keyword = Color(0xFF80CBC4), section = Color(0xFFFFCC80),
        key = Color(0xFF90CAF9), variable = Color(0xFFF48FB1), number = Color(0xFFCE93D8), match = Color(0x66FFEB3B),
    ) else EditorColors(
        comment = Color(0xFF6A737D), string = Color(0xFF2E7D32), keyword = Color(0xFF00695C), section = Color(0xFFE65100),
        key = Color(0xFF1565C0), variable = Color(0xFFAD1457), number = Color(0xFF6A1B9A), match = Color(0x66FFD54F),
    )
}

/** Above this size highlighting is skipped to keep typing responsive. */
private const val HIGHLIGHT_LIMIT = 150_000

private class HighlightTransformation(
    private val language: ConfigLanguage,
    private val colors: EditorColors,
    private val search: String,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.length > HIGHLIGHT_LIMIT) return TransformedText(text, OffsetMapping.Identity)
        // Highlighting is cosmetic: any failure falls back to plain text instead of crashing the editor.
        val tokens = runCatching { SyntaxHighlighter.tokenize(raw, language) }.getOrElse { emptyList() }
            .filter { it.start in 0..raw.length && it.end in it.start..raw.length }
        val out = buildAnnotatedString {
            append(raw)
            tokens.forEach { t ->
                val style = when (t.type) {
                    TokenType.COMMENT -> SpanStyle(color = colors.comment, fontStyle = FontStyle.Italic)
                    TokenType.STRING -> SpanStyle(color = colors.string)
                    TokenType.KEYWORD -> SpanStyle(color = colors.keyword, fontWeight = FontWeight.SemiBold)
                    TokenType.SECTION -> SpanStyle(color = colors.section, fontWeight = FontWeight.SemiBold)
                    TokenType.KEY -> SpanStyle(color = colors.key)
                    TokenType.VARIABLE -> SpanStyle(color = colors.variable)
                    TokenType.NUMBER -> SpanStyle(color = colors.number)
                }
                addStyle(style, t.start, t.end)
            }
            if (search.isNotEmpty()) {
                var idx = raw.indexOf(search, ignoreCase = true)
                while (idx >= 0) {
                    addStyle(SpanStyle(background = colors.match), idx, idx + search.length)
                    idx = raw.indexOf(search, idx + search.length, ignoreCase = true)
                }
            }
        }
        return TransformedText(out, OffsetMapping.Identity)
    }

    override fun equals(other: Any?) =
        other is HighlightTransformation && other.language == language && other.search == search && other.colors == colors
    override fun hashCode() = language.hashCode() * 31 + search.hashCode()
}

/**
 * Monospace editor with line numbers. Lines do not wrap (horizontal scroll), so
 * the gutter stays aligned with logical lines.
 */
@Composable
fun CodeEditor(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    language: ConfigLanguage,
    modifier: Modifier = Modifier,
    search: String = "",
    readOnly: Boolean = false,
) {
    val colors = editorColors()
    val transformation = remember(language, search, colors) { HighlightTransformation(language, colors, search) }
    val lineCount = value.text.count { it == '\n' } + 1
    val gutter = remember(lineCount) { (1..lineCount).joinToString("\n") }
    val textColor = MaterialTheme.colorScheme.onSurface

    Box(modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row {
            Text(
                gutter,
                style = MonoStyle,
                textAlign = TextAlign.End,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 8.dp, vertical = 8.dp)
                    .widthIn(min = 28.dp),
            )
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                readOnly = readOnly,
                textStyle = MonoStyle.copy(color = textColor),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                visualTransformation = transformation,
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(8.dp)
                    .widthIn(min = 600.dp),
            )
        }
    }
}
