package org.rusty.app.toolchain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Process-wide flag for the background warm-up build. Lets the UI show "Preparing
 * graphics…" and lets a user build report "waiting for warm-up" while cargo's target
 * lock is held by the warm-up.
 */
object WarmUpState {
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    fun set(value: Boolean) {
        _running.value = value
    }
}