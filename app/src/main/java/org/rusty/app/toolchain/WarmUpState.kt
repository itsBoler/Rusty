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

    /** Approximate number of crates in the wgpu graphics template, for progress display. */
    const val EXPECTED_CRATES = 76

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

    fun append(line: String) {
        _log.value = (_log.value + line + "\n").takeLast(4000)
    }
}