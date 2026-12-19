package org.rusty.app.toolchain

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Process-wide state for the background warm-up build. Lets the UI show
 * "Preparing graphics…" and a user build report "waiting for warm-up" while another
 * warm-up holds the shared target; [log], [failed] and [compiled] surface progress.
 */
object WarmUpState {
    // Counts warm-ups that are running *or waiting* on the shared target lock, so the UI
    // can show progress for both.
    private val active = AtomicInteger(0)

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _failed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = _failed

    private val _log = MutableStateFlow("")
    val log: StateFlow<String> = _log

    private val _compiled = MutableStateFlow(0)
    val compiled: StateFlow<Int> = _compiled

    /**
     * Progress denominator. Set from the previous warm-up's unique crate total so the bar
     * matches reality (cargo units and unique crates differ); falls back to [EXPECTED_CRATES].
     */
    private val _expected = MutableStateFlow(EXPECTED_CRATES)
    val expected: StateFlow<Int> = _expected

    /** Fallback number of unique crates in the wgpu graphics template. */
    const val EXPECTED_CRATES = 64

    fun begin() {
        _running.value = active.incrementAndGet() > 0
    }

    fun end() {
        _running.value = active.decrementAndGet() > 0
    }

    fun setFailed(value: Boolean) {
        _failed.value = value
    }

    fun setCompiled(value: Int) {
        _compiled.value = value
    }

    fun setExpected(value: Int) {
        if (value > 0) _expected.value = value
    }

    /** Progress as a fraction in [0, 1], never exceeding 100%. */
    fun progress(compiled: Int): Float =
        (compiled.toFloat() / _expected.value.coerceAtLeast(1)).coerceIn(0f, 1f)

    /** Display text `N/M`, with N clamped so it never exceeds M. */
    fun progressText(compiled: Int): String {
        val total = _expected.value.coerceAtLeast(1)
        return "${compiled.coerceIn(0, total)}/$total"
    }

    private var lastLine: String? = null

    fun append(line: String) {
        // Repeated "cache kept"/"warm-up not needed" checks would otherwise flood the log.
        if (line == lastLine) return
        lastLine = line
        _log.value = (_log.value + line + "\n").takeLast(4000)
    }

    /** Keep only the tail of the warm-up log (memory-pressure trim). */
    fun trimLog(keepChars: Int = 400) {
        val current = _log.value
        if (current.length > keepChars) _log.value = current.takeLast(keepChars)
    }
}