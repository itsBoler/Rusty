package org.rusty.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.mcp.McpConfig
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.mcp.McpTestFixtureImpl
import org.rusty.app.mcp.McpTokenStore

/** M6 emulator hardening: port validation, token rotation file, trim_memory fixture. */
@RunWith(AndroidJUnit4::class)
class M6HardeningTest {
    @Test
    fun portConfigValidationAndDefaults() {
        assertEquals(8765, McpConfig.parsePort("8765"))
        assertEquals(1024, McpConfig.parsePort("1024"))
        assertEquals(65535, McpConfig.parsePort("65535"))
        assertNull(McpConfig.parsePort("1023"))
        assertNull(McpConfig.parsePort("65536"))
        assertNull(McpConfig.parsePort("not-a-port"))
        assertTrue(McpConfig.PORT_RANGE == "1024-65535")
        assertEquals(McpConfig.parsePort("18765"), McpRuntime.parsePort("18765"))

        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val configured = McpRuntime.configuredPort(ctx)
        assertTrue("configured port out of range: $configured", configured in 1024..65535)
    }

    @Test
    fun tokenRotationWritesNewPrivateTokenAndTrimFixtureIsSafe() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val tokenFile = McpTokenStore.tokenFile(ctx)
        val original = McpTokenStore.getOrCreate(ctx)
        val rotated = McpTokenStore.rotate(ctx)
        assertNotEquals(original, rotated)
        assertEquals(43, rotated.length)
        assertEquals(rotated, tokenFile.readText().trim())
        // Restore the original token so other instrumentation tests are unaffected.
        tokenFile.writeText(original)

        val domain = (ctx.applicationContext as RustyApp).domain
        val fixture = McpTestFixtureImpl(ctx, domain.projects.projectsDir, domain.busy)
        assertTrue(fixture.trimMemory())
        assertTrue(fixture.trimMemory())
    }
}
