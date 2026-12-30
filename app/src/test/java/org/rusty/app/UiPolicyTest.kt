package org.rusty.app

import org.junit.Assert.assertFalse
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
        assertTrue(UiPolicy.TOOLCHAIN_MISSING_MESSAGE.contains("Download toolchain"))
    }
}
