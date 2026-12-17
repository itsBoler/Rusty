# v0.2.8 — update fingerprints, crate-count progress, and :gfx outcome honesty

**Date:** 2026-12-17

## A. Every app update recompiled the whole dependency graph

Cargo fingerprints the **path** of the compiler/linker programs. Rusty pointed
`RUSTC`, `CARGO_TARGET_*_LINKER` and `RUSTY_LLD_PATH` at `nativeLibraryDir`, which Android
changes on every in-place update (`/data/app/~~<hash>/…`). A host experiment confirmed the
**linker path alone** invalidates every cached unit (changing the `RUSTC` path, the
`RUSTY_LLD_PATH`/`LD_LIBRARY_PATH` values, or the linker's content/mtime did not).

**Fix:** the wrappers (`librusty_rustc.so`, `librusty_linker.so`, `librusty_lld.so`) are
copied to the **stable** `filesDir/rusty/bin` and cargo is pointed there. The copy is
content-hashed (`WrapperBin.fingerprint`) and that hash is part of the cache key, so a
genuinely new compiler/linker still forces a rebuild. This makes the **v0.2.7 → v0.2.8**
update do one final full rebuild (the linker path moves); every later update reuses the
cache.

## B. "83/62 crates" and duplicate names

The counter merged two naming schemes: cargo prints package names with hyphens in
`Compiling cfg-if v…` but emits `cfg_if` in the JSON artifact, and build scripts add a
`build-script-build` unit. That inflated `compiled` (90) and duplicated names, while the
denominator was a fixed unique-crate guess.

**Fix:** `normalizeCrate` maps hyphens to underscores and drops `build-script-build`, so the
counter is unique crates. The denominator is the previous warm-up's unique total
(`WarmUpState.setExpected`), falling back to 64; the progress bar/text clamp to the
denominator, so it never exceeds 100%.

## C/D. `:gfx` misclassification ("program finished", "stopped by user" without Stop)

`GraphicsHost` (`started`/`stopped` and the native `EXITED`/`STATE`) is process-global, and
the `:gfx` process is reused across graphics launches. If a program ended **without** a
Stop (for example a caught panic), `started=true, stopped=false` persisted; the next
activity's `surfaceChanged` saw that, sent only a `RESIZED` event instead of starting, and
the poll immediately read the previous run's result file — or no result — reporting
"program finished". A stale "stopped by user" file could likewise be shown for a new loop.

**Fix:** `GraphicsHost.reset()` (new `nativeReset`) is called in `GraphicsActivity.onCreate`;
the result/heartbeat files are cleared there; and the first `surfaceChanged` of each
activity **always** starts its program (`startedThisActivity`) instead of trusting the
static. The watchdog still only reports "program not responding — tap Stop" (no auto-kill);
"stopped by user" is written only by the Stop path. A worker that exits without a result is
reported as "program exited without an outcome", and `ApplicationExitInfo` classifies a
`:gfx` death (native-crash/signaled/low-memory/anr).

## Tests

- Unit: crate-name normalization/dedup; bounded output (200 MB); marker gating; lock hash.
- Instrumented: a hang keeps running until the Stop request and then reports "stopped by
  user"; a self-finishing program is not "stopped by user"; a second program starts after a
  panicking one in the same `:gfx` process; infinite recursion ends as a crash; the
  post-invalidation warm-up is fast (`compiled ≤ 2`, `fresh ≥ 60`, wall < 20 s).