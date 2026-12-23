package org.rusty.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildForegroundStateTest {

    @Test
    fun normalStartThenStopStartsAndStopsService() {
        val s = BuildForegroundState()
        assertTrue(s.onStart())
        assertFalse(s.onStart())
        assertFalse("service has active users, must stay up", s.onServiceStarted())
        assertFalse(s.onStop())
        assertTrue(s.onStop())
        s.onServiceDestroyed()
    }

    @Test
    fun stopBeforeServiceConfirmsDoesNotCallStopServiceAndStopsAfterStart() {
        val s = BuildForegroundState()
        assertTrue(s.onStart())
        // Build cancelled before BuildService.onStartCommand ran.
        assertFalse("must not stopService while start is pending", s.onStop())
        // The service still reaches onStartCommand, calls startForeground, then stops itself.
        assertTrue(s.onServiceStarted())
        s.onServiceDestroyed()
    }

    @Test
    fun newStartBeforePendingStopCancelsTheStop() {
        val s = BuildForegroundState()
        assertTrue(s.onStart())
        assertFalse(s.onStop())
        assertFalse("service start already requested", s.onStart())
        assertFalse("new build keeps the service alive", s.onServiceStarted())
        assertTrue(s.onStop())
        s.onServiceDestroyed()
    }

    @Test
    fun rapidStopStartStopNeverStopsBeforeStartAndRecovers() {
        val s = BuildForegroundState()
        // M3a-10 first cycle: warm_up start, cancel before service confirms.
        assertTrue(s.onStart())
        assertFalse(s.onStop())
        assertTrue(s.onServiceStarted()) // service stops itself after startForeground
        s.onServiceDestroyed()

        // M3a-10 second cycle: start, cancel, then M3a-15 starts again before confirmation.
        assertTrue(s.onStart())
        assertFalse(s.onStop())
        assertFalse("pending start is reused", s.onStart())
        assertFalse("third user cancels the pending stop", s.onServiceStarted())
        assertTrue(s.onStop())
        s.onServiceDestroyed()

        // Next independent cycle still starts a fresh service.
        assertTrue(s.onStart())
        assertFalse(s.onServiceStarted())
        assertTrue(s.onStop())
        s.onServiceDestroyed()
    }

    @Test
    fun startFailureAllowsRetryAndExtraStopIsNoOp() {
        val s = BuildForegroundState()
        assertTrue(s.onStart())
        s.onStartFailed()
        assertFalse(s.onStop())
        assertTrue("retry after failure must request a start", s.onStart())
        assertFalse(s.onServiceStarted())
        assertTrue(s.onStop())
        s.onServiceDestroyed()
    }
}
