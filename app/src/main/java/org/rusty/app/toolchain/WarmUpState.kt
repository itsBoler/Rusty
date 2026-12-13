package org.rusty.app.toolchain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Process-wide state for the background warm-up build. Lets the UI show "Preparing
 * graphics…" and a user build report "waiting for warm-up" while cargo's target lock is
 * held; [log] and [failed] surface the result (with a retry) in developer tools.
 */
object WarmUpState {
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _failed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = _failed

    private val _log = MutableStateFlow("")
    val log: StateFlow<String> = _log

    fun set(value: Boolean) {
        _running.value = value
    }

    fun setFailed(value: Boolean) {
        _failed.value = value
    }

    fun append(line: String) {
        _log.value = (_log.value + line + "\n").takeLast(4000)
    }
}