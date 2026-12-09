package org.rusty.app.compilation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticParserTest {

    @Test
    fun parsesErrorWithSpanAndCode() {
        val line = """
            {"reason":"compiler-message","message":{"level":"error","message":"mismatched types","code":{"code":"E0308"},"spans":[{"file_name":"src/main.rs","line_start":4,"column_start":9,"is_primary":true}]}}
        """.trimIndent()
        val d = DiagnosticParser.parseLine(line)!!
        assertEquals("error", d.level)
        assertEquals("mismatched types", d.message)
        assertEquals("E0308", d.code)
        assertEquals("src/main.rs", d.file)
        assertEquals(4, d.line)
        assertEquals(9, d.column)
        assertTrue(d.render().contains("E0308"))
        assertTrue(d.render().contains("src/main.rs:4:9"))
    }

    @Test
    fun ignoresNonCompilerMessages() {
        assertNull(DiagnosticParser.parseLine("Compiling hello v0.1.0"))
        assertNull(DiagnosticParser.parseLine("{\"reason\":\"build-script-executed\"}"))
        assertNull(DiagnosticParser.parseLine("not json"))
    }

    @Test
    fun parsesWholeTranscript() {
        val out = """
            {"reason":"compiler-message","message":{"level":"warning","message":"unused variable: `x`"}}
            {"reason":"compiler-message","message":{"level":"error","message":"cannot find value `y`","code":{"code":"E0425"}}}
        """.trimIndent()
        val all = DiagnosticParser.parseAll(out)
        assertEquals(2, all.size)
        assertEquals("E0425", all[1].code)
    }

    @Test
    fun detectsBuildFailure() {
        assertTrue(DiagnosticParser.isBuildFailure("""{"reason":"build-finished","success":false}"""))
        assertFalse(DiagnosticParser.isBuildFailure("""{"reason":"build-finished","success":true}"""))
        assertFalse(DiagnosticParser.isBuildFailure("Compiling"))
    }
}