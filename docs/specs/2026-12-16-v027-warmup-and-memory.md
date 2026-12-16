# v0.2.7 — warm-up pending-state and bounded build output

**Date:** 2026-12-16

## BUG A — no warm-up after an update

`WarmUp.doWarmUp` did, in order: `needsWarmUp()` → `ensureCacheKey()` (which stamps the
new key) → battery check → build. On a low-battery startup the battery check returned
**after** the key had been re-stamped, so the pending change was consumed and
`needsWarmUp()` was false on every later call (the old `libwarmup.so` still existed). The
first user build then paid for the cold cache; the second was fast.

**Fix:** warm-up completion is tracked by a dedicated marker (`targetDir/.rusty-warm-key`)
written **only after a successful warm-up or a successful graphics build for the current
key**. `needsWarmUp` is true until that marker equals the derived key. The battery check
runs before any state is written, so a skipped warm-up stays pending and the next build
(with `ignoreBattery = true`) warms up.

## BUG B — Retry warm-up froze and the process died

Warm-ups enabled `CARGO_LOG=cargo::core::compiler::fingerprint=trace`. Cargo then prints
an enormous stderr trace, and `SystemProcessRunner.runStreaming` appended **every** line to
a `StringBuilder`, `toString()`-copied it, and `Builder` kept it in `BuildResult.output` —
unbounded memory → OOM. Separately, Diagnostics ran `WarmUp.runNow` on the composition's
**main** dispatcher, so the blocking build froze the UI.

**Fix:** the runner streams line-by-line and never retains unbounded data; `Builder` keeps
bounded tails (1 MB) of stdout/stderr, parses diagnostics/counters **incrementally**, and
never keeps fingerprint trace lines (only up to 80 capped "dirty" reasons). Trace capture
is off unless a **debug** build enables the developer flag. `WarmUp.runNow` runs on
`Dispatchers.IO` regardless of the caller.

## Other changes

- **Per-crate timing:** the sink times the gap between `Compiling <crate>` lines and records
  approximate per-crate milliseconds; slow-build entries include the SDK crates, and an
  entry is recorded whenever an SDK crate recompiles regardless of the >5 threshold.
- **Crash/exit diagnostics:** a default uncaught-exception handler writes stack traces, and
  startup records the previous `ApplicationExitInfo` for the main process and `:gfx`;
  Diagnostics gains a **Last exits / crashes** section (Copy/Share included).
- **Retry/Clear safety:** off the main thread, bounded memory, progress, and a visible
  failure state.

## Tests

- Unit: bounded-memory runner with a fake emitting ~200 MB of stderr (asserts bounded
  output, correct diagnostics/counts, and that trace lines are dropped); warm-up marker is
  written only after success and a startup `ensureCacheKey` does not consume a pending
  change; normalized lock hashing.
- Instrumented: warm up, invalidate the marker, assert the automatic warm-up runs and a new
  project compiles=1 in <10 s; Retry warm-up survives and records a warm-up.
