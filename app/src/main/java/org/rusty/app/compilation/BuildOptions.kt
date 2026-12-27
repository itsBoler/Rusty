package org.rusty.app.compilation

/** Runtime build knobs, driven by developer tooling for on-device experiments. */
object BuildOptions {
    /** Parallel jobs passed to cargo as `-j N`; `0` means cargo's default (one per CPU). */
    @Volatile
    var jobs: Int = 0

    /**
     * Capture cargo's fingerprint trace (`CARGO_LOG=…fingerprint=trace`). Off by default:
     * the trace is enormous and is only useful for diagnosing cache misses. Even when on,
     * trace lines are filtered out of the log and only capped "dirty" reasons are kept.
     */
    @Volatile
    var fingerprintTrace: Boolean = false

    /** Build user programs with cargo's `--release` profile. */
    @Volatile
    var releaseBuild: Boolean = false

    /** Cargo target profile directory: `debug` or `release`. */
    fun profileDir(): String = if (releaseBuild) "release" else "debug"
}