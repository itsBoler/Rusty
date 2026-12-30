package org.rusty.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RustSyntaxHighlightTest {
    private fun colorsFor(text: String, needle: String): Set<Color> {
        val filtered = RustSyntaxHighlight().filter(AnnotatedString(text)).text
        val index = text.indexOf(needle)
        assertTrue(index >= 0)
        return filtered.spanStyles
            .filter { index >= it.start && index < it.end }
            .map { it.item.color }
            .toSet()
    }

    @Test
    fun highlightsKeywordsStringsTypesAndComments() {
        val source = "fn main() {\n    // hi\n    let s = \"x\";\n    let n: u32 = 1;\n}"
        val result = RustSyntaxHighlight().filter(AnnotatedString(source)).text
        assertEquals(source, result.text)
        assertTrue(colorsFor(source, "fn").contains(RustSyntaxHighlight.KEYWORD))
        assertTrue(colorsFor(source, "\"x\"").contains(RustSyntaxHighlight.STRING))
        assertTrue(colorsFor(source, "u32").contains(RustSyntaxHighlight.TYPE))
        assertTrue(colorsFor(source, "// hi").contains(RustSyntaxHighlight.COMMENT))
    }

    @Test
    fun largeFileOnlyRehighlightsChangedLine() {
        val lines = (1..2000).map { "let value$it: u32 = $it; // line $it" }
        val source = lines.joinToString("\n")
        val highlighter = RustSyntaxHighlight()
        val first = highlighter.filter(AnnotatedString(source)).text
        assertEquals(2000, highlighter.rehighlightedLines)
        assertEquals(source, first.text)

        highlighter.filter(AnnotatedString(source))
        assertEquals(0, highlighter.rehighlightedLines)

        val changed = lines.toMutableList().also { it[999] = "let changed: bool = true;" }.joinToString("\n")
        val second = highlighter.filter(AnnotatedString(changed)).text
        assertEquals(1, highlighter.rehighlightedLines)
        assertEquals(changed, second.text)
    }
}
