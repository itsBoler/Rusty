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
}