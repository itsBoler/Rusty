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
 */
class RustSyntaxHighlight : VisualTransformation {
    private var cachedText: String? = null
    private var cachedResult: AnnotatedString? = null

    override fun filter(text: AnnotatedString): TransformedText {
        val cached = if (cachedText == text.text) cachedResult else null
        val result = cached ?: highlight(text.text).also {
            cachedText = text.text
            cachedResult = it
        }
        return TransformedText(result, OffsetMapping.Identity)
    }

    private fun highlight(code: String): AnnotatedString = buildAnnotatedString {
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