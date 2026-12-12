package org.rusty.app.compilation

/** Runtime build knobs, driven by developer tooling for on-device experiments. */
object BuildOptions {
    /** Parallel jobs passed to cargo as `-j N`; `0` means cargo's default (one per CPU). */
    @Volatile
    var jobs: Int = 0
}
