package org.rusty.app.projects

import org.junit.Assert.assertEquals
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
}