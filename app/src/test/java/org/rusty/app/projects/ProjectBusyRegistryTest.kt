package org.rusty.app.projects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectBusyRegistryTest {

    @Test
    fun acquireSetKindReleaseAndTokenGuard() {
        val r = ProjectBusyRegistry()
        assertFalse(r.isBusy("p"))
        val h = r.acquire("p", "build")
        assertNotNull(h)
        assertTrue(r.isBusy("p"))
        assertEquals("build", r.kindOf("p"))
        assertNull("second acquire must fail", r.acquire("p", "terminal"))
        r.setKind(h!!, "terminal")
        assertEquals("terminal", r.kindOf("p"))
        r.release(ProjectBusyRegistry.Handle("p", h.id + 1))
        assertTrue("wrong handle must not release", r.isBusy("p"))
        r.release(h)
        assertFalse(r.isBusy("p"))
    }

    @Test
    fun withBusyReleasesAfterSimulatedBuildFailureTerminalAbortAndGfxCrash() {
        val r = ProjectBusyRegistry()
        val cases = listOf("build", "terminal", "graphics")
        for (kind in cases) {
            var sawBusy = false
            try {
                r.withBusy("p", kind) {
                    sawBusy = r.kindOf("p") == kind
                    throw RuntimeException("simulated $kind failure/crash/abort")
                }
            } catch (_: RuntimeException) {
            }
            assertTrue(sawBusy)
            assertFalse("must release after $kind failure", r.isBusy("p"))
        }
    }

    @Test
    fun releaseOnAllPathsPreventsPermanentBusy() {
        val r = ProjectBusyRegistry()
        // Simulate a build that fails, a terminal run aborted, and a :gfx crash:
        // each caller must release in finally/crash handler.
        for (kind in listOf("build", "terminal", "graphics")) {
            val h = r.acquire("p", kind)
            assertNotNull(h)
            r.release(h!!)
            assertFalse(r.isBusy("p"))
        }
        r.clearAllForTest()
        assertFalse(r.isBusy("p"))
    }
}
