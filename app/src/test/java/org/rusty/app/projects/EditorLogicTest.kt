package org.rusty.app.projects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorLogicTest {

    @Test
    fun newlineCopiesIndentation() {
        val old = "fn main() {\n    let a = 1;\n}"
        // Enter pressed at the end of the indented line (after "let a = 1;").
        val new = "fn main() {\n    let a = 1;\n\n}"
        val result = EditorLogic.autoIndent(old, new)
        assertEquals("fn main() {\n    let a = 1;\n    \n}", result)
    }

    @Test
    fun newlineOnUnindentedLineUnchanged() {
        val old = "abc"
        val new = "abc\n"
        assertEquals("abc\n", EditorLogic.autoIndent(old, new))
    }

    @Test
    fun nonNewlineEditUnchanged() {
        val old = "let a = 1;"
        val new = "let a = 12;"
        assertEquals(new, EditorLogic.autoIndent(old, new))
    }

    @Test
    fun insertReplacesSelection() {
        val (text, cursor) = EditorLogic.insert("let  = 1;", 4, 4, "x")
        assertEquals("let x = 1;", text)
        assertEquals(5, cursor)
        val (t2, c2) = EditorLogic.insert("abc", 1, 2, "Z")
        assertEquals("aZc", t2)
        assertEquals(2, c2)
    }

    @Test
    fun positionComputesLineAndColumn() {
        val text = "ab\ncde\nf"
        assertEquals(1 to 1, EditorLogic.position(text, 0))
        assertEquals(1 to 3, EditorLogic.position(text, 2))
        assertEquals(2 to 4, EditorLogic.position(text, 6))
        assertEquals(3 to 1, EditorLogic.position(text, 7))
    }

    @Test
    fun tabIndentationCopied() {
        val old = "\tfoo"
        val new = "\tfoo\n"
        assertEquals("\tfoo\n\t", EditorLogic.autoIndent(old, new))
    }

    @Test
    fun newlineInMiddleOfIndentedLineCopiesIndent() {
        val old = "    let x = 1;"
        // Enter pressed right after "let x = 1;".
        val new = "    let x = 1;\n"
        assertEquals("    let x = 1;\n    ", EditorLogic.autoIndent(old, new))
    }

    @Test
    fun newlineBeforeExistingNewlineCopiesIndent() {
        // Regression: Enter at end of an indented line whose next char is '\n'.
        val old = "fn main() {\n    println!(\"hi\");\n}\n"
        val new = "fn main() {\n    println!(\"hi\");\n\n}\n"
        assertEquals(
            "fn main() {\n    println!(\"hi\");\n    \n}\n",
            EditorLogic.autoIndent(old, new),
        )
    }

    @Test
    fun lineCountMatchesNewlines() {
        assertEquals(1, EditorLogic.lineCount(""))
        assertEquals(1, EditorLogic.lineCount("fn main() {}"))
        assertEquals(2, EditorLogic.lineCount("a\nb"))
        assertEquals(2, EditorLogic.lineCount("a\n"))
        assertEquals(3, EditorLogic.lineCount("a\nb\n"))
    }

    @Test
    fun followScrollNullWhenAlreadyVisible() {
        assertNull(EditorLogic.followScroll(start = 100, end = 140, viewport = 200, scroll = 0))
    }

    @Test
    fun followScrollMovesRightWhenEndPastViewport() {
        // end 300 is past scroll 0 + viewport 200, so bring its right edge to the viewport edge.
        assertEquals(100, EditorLogic.followScroll(start = 250, end = 300, viewport = 200, scroll = 0))
    }

    @Test
    fun followScrollMovesLeftWhenStartBeforeViewport() {
        assertEquals(50, EditorLogic.followScroll(start = 50, end = 60, viewport = 200, scroll = 100))
    }

    @Test
    fun followScrollNoChangeForZeroViewport() {
        assertNull(EditorLogic.followScroll(start = 10, end = 20, viewport = 0, scroll = 0))
    }

    @Test
    fun wordAtFindsIdentifierBeforeCursor() {
        assertEquals(8 to "pri", EditorLogic.wordAt("let x = pri", 11))
    }

    @Test
    fun wordAtAtStartIsEmpty() {
        assertEquals(0 to "", EditorLogic.wordAt("abc", 0))
    }

    @Test
    fun wordAtAfterPunctuation() {
        assertEquals(4 to "bar", EditorLogic.wordAt("foo.bar", 7))
    }

    @Test
    fun suggestionsMatchKeywords() {
        val s = EditorLogic.suggestions("let x = pri", 11, setOf("print", "println", "private", "fn"))
        assertEquals(listOf("print", "println", "private"), s)
    }

    @Test
    fun suggestionsIncludeDocumentIdentifiers() {
        val s = EditorLogic.suggestions("count counter co", 16, emptySet())
        assertEquals(listOf("count", "counter"), s)
    }

    @Test
    fun suggestionsEmptyWhenNoPrefix() {
        assertTrue(EditorLogic.suggestions("let x = 1", 9, setOf("println")).isEmpty())
    }

    @Test
    fun suggestionsExcludeExactWord() {
        assertTrue(EditorLogic.suggestions("println", 7, setOf("println")).isEmpty())
    }

    @Test
    fun offsetOfComputesCursor() {
        val text = "ab\ncde\nf"
        assertEquals(0, EditorLogic.offsetOf(text, 1, 1))
        assertEquals(3, EditorLogic.offsetOf(text, 2, 1))
        assertEquals(4, EditorLogic.offsetOf(text, 2, 2))
        assertEquals(7, EditorLogic.offsetOf(text, 3, 1))
    }

    @Test
    fun logPartsSeparatesHeaderAndDropsCargoJson() {
        val output = """
            cache: kept (format=v1;rustc=1.100.1)
            lock: +1 added (cfg-if 1.0.0)
            phase timing: offline compile 1200 ms (crates compiled=1, fresh=75)
            {"reason":"compiler-artifact","package_id":"x"}
            warning: unused variable `x`
            Hello from Rusty!
            {"reason":"build-finished","success":true}
        """.trimIndent()
        val parts = EditorLogic.logParts(output)
        assertEquals(3, parts.header.size)
        assertTrue(parts.header[0].startsWith("cache: kept"))
        assertTrue(parts.header[1].startsWith("lock: +1 added"))
        assertTrue(parts.header[2].startsWith("phase timing"))
        assertTrue(parts.body.contains("warning: unused variable"))
        assertTrue(parts.body.contains("Hello from Rusty!"))
        assertTrue(!parts.body.contains("{"))
    }

    @Test
    fun normalLogIsHeaderlessBody() {
        val output = "cache: kept\nphase timing: x\n\nprogram output\n"
        assertEquals("program output", EditorLogic.normalLog(output))
    }

    @Test
    fun normalLogKeepsProgramOutputWithBracesNotAtStart() {
        // Program output that merely contains braces must survive (only leading `{` is JSON).
        val output = "result: {1, 2}\n{\"reason\":\"x\"}\n"
        assertEquals("result: {1, 2}", EditorLogic.normalLog(output))
    }
}