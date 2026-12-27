package org.rusty.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalNewlineTest {
    @Test
    fun bareNewlinesBecomeCrlfWithoutDoublingExistingCrlf() {
        val (out, endsCr) = RustyTerminalSession.normalizeAppendedNewlines(
            "one\ntwo\r\nthree\r",
            previousEndedWithCr = false,
        )
        assertEquals("one\r\ntwo\r\nthree\r", out)
        assertEquals(true, endsCr)
    }

    @Test
    fun splitCrLfAcrossChunksDoesNotInsertExtraCr() {
        val (first, endsCr) = RustyTerminalSession.normalizeAppendedNewlines("line\r", false)
        assertEquals("line\r", first)
        assertEquals(true, endsCr)
        val (second, endsCr2) = RustyTerminalSession.normalizeAppendedNewlines("\nnext\n", endsCr)
        assertEquals("\nnext\r\n", second)
        assertEquals(false, endsCr2)
    }
}
