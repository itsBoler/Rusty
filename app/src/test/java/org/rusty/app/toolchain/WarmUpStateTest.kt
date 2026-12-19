package org.rusty.app.toolchain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WarmUpStateTest {

    @Test
    fun trimLogKeepsOnlyTheTail() {
        WarmUpState.trimLog(0)
        WarmUpState.append("alpha " + "x".repeat(1000))
        WarmUpState.trimLog(50)
        val log = WarmUpState.log.value
        assertTrue("log should be trimmed, was ${log.length}", log.length <= 50)
        assertTrue(log.trimEnd().endsWith("x"))
        assertFalse(log.contains("alpha"))
    }
}