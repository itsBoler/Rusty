package org.rusty.app

/**
 * Pure start/stop state machine for the ref-counted [BuildService] foreground wrapper.
 *
 * Android throws ForegroundServiceDidNotStartInTimeException if a service started with
 * startForegroundService() is stopped/replaced before it gets to call startForeground().
 * The wrapper therefore never calls stopService() while a start is still pending: a stop
 * that arrives before the service confirms startForeground() is remembered as pending and
 * the service stops itself right after calling startForeground().
 */
internal class BuildForegroundState {
    private var active = 0
    private var startRequested = false
    private var serviceAlive = false
    private var stopPending = false

    /** Register a new foreground user. Returns true if the caller must startForegroundService(). */
    fun onStart(): Boolean {
        active++
        if (!serviceAlive && !startRequested) {
            startRequested = true
            stopPending = false
            return true
        }
        // A build is active again while the service is still starting/alive: cancel any
        // pending stop so the service stays up when it confirms startForeground().
        stopPending = false
        return false
    }

    /** The startForegroundService() call failed synchronously. Allow a later retry. */
    fun onStartFailed() {
        startRequested = false
        stopPending = false
    }

    /** Unregister a foreground user. Returns true if the caller must call stopService(). */
    fun onStop(): Boolean {
        if (active <= 0) return false
        active--
        if (active > 0) return false
        if (serviceAlive) {
            serviceAlive = false
            stopPending = false
            return true
        }
        if (startRequested) {
            // The service has not called startForeground() yet; let onStartCommand do it
            // first and then stop itself, instead of racing stopService against the start.
            stopPending = true
        }
        return false
    }

    /**
     * Called by the service after startForeground() succeeded. Returns true if the service
     * should stop itself now (the last user stopped while the start was still pending).
     */
    fun onServiceStarted(): Boolean {
        startRequested = false
        serviceAlive = true
        if (active == 0 || stopPending) {
            serviceAlive = false
            stopPending = false
            return true
        }
        return false
    }

    /** startForeground() failed; clear pending-start state so a later start can retry. */
    fun onServiceStartFailed() {
        startRequested = false
        serviceAlive = false
        stopPending = false
    }

    /** The service was destroyed (normally after stopService or stopSelf). */
    fun onServiceDestroyed() {
        serviceAlive = false
        if (!startRequested && active == 0) stopPending = false
    }
}
