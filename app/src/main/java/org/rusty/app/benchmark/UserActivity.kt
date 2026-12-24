package org.rusty.app.benchmark

import android.os.SystemClock

/**
 * M5 in-process user-activity tracking for benchmark clean/idle criteria. MainActivity
 * records foreground changes and touch/key input; test mode can inject simulated noise.
 */
object UserActivity {
    data class State(
        val resumed: Boolean,
        val lastInputElapsedMs: Long,
        val inputCount: Long,
        val appPauseCount: Long,
        val testNoiseCount: Long,
    )

    @Volatile
    private var resumed = false

    @Volatile
    private var lastInputElapsedMs = SystemClock.elapsedRealtime()

    @Volatile
    private var inputCount = 0L

    @Volatile
    private var appPauseCount = 0L

    @Volatile
    private var testNoiseCount = 0L

    fun onResume() {
        resumed = true
    }

    fun onPause() {
        if (resumed) {
            resumed = false
            appPauseCount++
        }
    }

    fun onInput() {
        lastInputElapsedMs = SystemClock.elapsedRealtime()
        inputCount++
    }

    /** Test-mode-only: simulates user input for automated clean:false checks. */
    fun injectTestNoise(count: Int = 1) {
        val n = count.coerceIn(1, 100)
        lastInputElapsedMs = SystemClock.elapsedRealtime()
        inputCount += n
        testNoiseCount += n
    }

    fun state(): State = State(
        resumed = resumed,
        lastInputElapsedMs = lastInputElapsedMs,
        inputCount = inputCount,
        appPauseCount = appPauseCount,
        testNoiseCount = testNoiseCount,
    )

    fun lastInputAgeMs(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long =
        (nowElapsedMs - lastInputElapsedMs).coerceAtLeast(0L)
}
