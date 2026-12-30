package org.rusty.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/**
 * Lightweight Rust syntax highlighting for the editor. It only recolors text (same
 * length), so the offset mapping is the identity — safe for a text field.
 *
 * Highlighting is line-based: comments and strings never cross a newline in the scanner,
 * so unchanged lines are reused from the previous pass (a single edit re-highlights only
 * the affected line, even in a 2,000-line file).
 */
class RustSyntaxHighlight : VisualTransformation {
    private var cachedText: String? = null
    private var cachedResult: AnnotatedString? = null
    private var previousLines: List<String> = emptyList()
    private var previousStyles: List<AnnotatedString> = emptyList()

    /** Number of lines re-scanned by the most recent non-cached filter call (tests/telemetry). */
    internal var rehighlightedLines: Int = 0
        private set

    override fun filter(text: AnnotatedString): TransformedText {
        val source = text.text
        if (cachedText == source && cachedResult != null) {
            rehighlightedLines = 0
            return TransformedText(cachedResult!!, OffsetMapping.Identity)
        }
        rehighlightedLines = 0
        val lines = source.split('\n')
        val styled = ArrayList<AnnotatedString>(lines.size)
        for (i in lines.indices) {
            val line = lines[i]
            val reusable = previousStyles.getOrNull(i)?.takeIf { previousLines.getOrNull(i) == line }
            if (reusable != null) {
                styled += reusable
            } else {
                rehighlightedLines++
                styled += highlightLine(line)
            }
        }
        previousLines = lines
        previousStyles = styled
        val result = buildAnnotatedString {
            styled.forEachIndexed { index, line ->
                if (index > 0) append('\n')
                val start = length
                append(line.text)
                for (span in line.spanStyles) {
                    addStyle(span.item, start + span.start, start + span.end)
                }
            }
        }
        cachedText = source
        cachedResult = result
        return TransformedText(result, OffsetMapping.Identity)
    }

    private fun highlightLine(code: String): AnnotatedString = buildAnnotatedString {
        var i = 0
        val n = code.length
        while (i < n) {
            val c = code[i]
            when {
                c == '/' && i + 1 < n && code[i + 1] == '/' -> {
                    val end = code.indexOf('\n', i).let { if (it < 0) n else it }
                    pushStyle(SpanStyle(color = COMMENT))
                    append(code.substring(i, end))
                    pop()
                    i = end
                }
                c == '"' -> {
                    var j = i + 1
                    while (j < n && code[j] != '"' && code[j] != '\n') j++
                    if (j < n && code[j] == '"') j++
                    pushStyle(SpanStyle(color = STRING))
                    append(code.substring(i, j))
                    pop()
                    i = j
                }
                c.isLetter() || c == '_' -> {
                    var j = i + 1
                    while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j++
                    val word = code.substring(i, j)
                    val color = when (word) {
                        in KEYWORDS -> KEYWORD
                        in TYPES -> TYPE
                        else -> null
                    }
                    if (color != null) {
                        pushStyle(SpanStyle(color = color))
                        append(word)
                        pop()
                    } else {
                        append(word)
                    }
                    i = j
                }
                else -> {
                    append(c)
                    i++
                }
            }
        }
    }

    internal companion object {
        val COMMENT = RustyPalette.SyntaxComment
        val STRING = RustyPalette.SyntaxString
        val KEYWORD = RustyPalette.SyntaxKeyword
        val TYPE = RustyPalette.SyntaxType

        /** Keywords and types, offered as autocomplete candidates. */
        val WORDS: Set<String> by lazy { KEYWORDS + TYPES }

        val KEYWORDS = setOf(
            "fn", "let", "mut", "if", "else", "loop", "while", "for", "in", "match",
            "return", "struct", "enum", "impl", "trait", "use", "pub", "mod", "const",
            "static", "self", "Self", "move", "ref", "where", "async", "await", "dyn",
            "break", "continue", "as", "crate", "super", "unsafe", "extern", "true",
            "false",
        )
        val TYPES = setOf(
            "u8", "u16", "u32", "u64", "u128", "usize", "i8", "i16", "i32", "i64",
            "i128", "isize", "f32", "f64", "bool", "char", "str", "String", "Vec",
            "Option", "Result", "Some", "None", "Ok", "Err",
        )
    }
}
