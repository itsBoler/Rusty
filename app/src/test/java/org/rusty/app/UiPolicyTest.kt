package org.rusty.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiPolicyTest {
    @Test
    fun developerToolsFollowDebugBuildOnly() {
        assertTrue(UiPolicy.developerToolsEnabled(debugBuild = true))
        assertFalse(UiPolicy.developerToolsEnabled(debugBuild = false))
    }

    @Test
    fun toolchainMissingMessageHasNoDeveloperValidationWording() {
        assertFalse(UiPolicy.TOOLCHAIN_MISSING_MESSAGE.contains("Phase 2.5"))
        assertFalse(UiPolicy.TOOLCHAIN_MISSING_MESSAGE.contains("Developer"))
        assertTrue(UiPolicy.TOOLCHAIN_MISSING_MESSAGE.contains("Open Settings"))
    }

    @Test
    fun errorGuideGivesPlainSentenceAndOneAction() {
        val tc = UiPolicy.errorGuide("Toolchain not installed (x)", hasDiagnostics = false, hasJumpableDiagnostic = false)
        assertEquals(UiPolicy.ErrorAction.OPEN_SETTINGS, tc!!.action)
        assertEquals("Open Settings", tc.actionLabel)

        val buildJump = UiPolicy.errorGuide("Compile failed (10ms)", hasDiagnostics = true, hasJumpableDiagnostic = true)
        assertEquals(UiPolicy.ErrorAction.OPEN_FIRST_ERROR, buildJump!!.action)
        assertEquals("Go to error", buildJump.actionLabel)

        val buildNoJump = UiPolicy.errorGuide("Compile failed (10ms)", hasDiagnostics = true, hasJumpableDiagnostic = false)
        assertEquals(UiPolicy.ErrorAction.OPEN_TERMINAL, buildNoJump!!.action)

        val noLibrary = UiPolicy.errorGuide("No library produced", hasDiagnostics = true, hasJumpableDiagnostic = false)
        assertEquals(UiPolicy.ErrorAction.OPEN_TERMINAL, noLibrary!!.action)

        val crash = UiPolicy.errorGuide("Program panicked at src/main.rs:1:1", hasDiagnostics = false, hasJumpableDiagnostic = false)
        assertEquals(UiPolicy.ErrorAction.OPEN_TERMINAL, crash!!.action)
        assertTrue(crash.sentence.startsWith("Program crashed."))

        assertNull(UiPolicy.errorGuide("Finished (compile 10ms)", hasDiagnostics = false, hasJumpableDiagnostic = false))
        assertNull(UiPolicy.errorGuide("Running", hasDiagnostics = false, hasJumpableDiagnostic = false))
    }
}
