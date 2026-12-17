# v0.2.6 — post-update cache invalidation: root cause and fix

**Date:** 2026-12-15
**Status:** implemented

## Symptom

After the v0.2.5 in-place update (which synced a new SDK into the kept toolchain), the
first new graphics project took **1 m 13 s** (~3 s expected) and recompiled roughly the
whole wgpu tree. The cache key was unchanged, Diagnostics said `kept ...`, the decision
history showed a "rebuilt from scratch" entry with no explanation, and the recorded
warm-up reported `compiled=1, fresh=75` for a 96 s run. Tapping **Retry warm-up** made
later builds fast again.

## Root cause (evidence)

Two independent inputs were invisible to the hand-written cache key
(`format;rustc;profile;deps-debug;wgpu=default`):

1. **SDK source change (path-dependency mtime).** v0.2.5's `SdkAssets.sync` deletes and
   re-copies `<toolchain>/sdk`. Cargo treats a path dependency's source mtimes as
   fingerprint inputs, so `rusty-abi`, `rusty`, `rusty-wrapper` and the user crate were
   dirty. This alone is small, but it forced a rebuild of the `rusty` unit that carries the
   `wgpu` feature.

2. **Dependency-resolution drift (the expensive part).** Rusty projects have no pinned
   lock: `ProjectManager.create` writes only `Cargo.toml`, and each project resolves
   `wgpu = "0.20"` / `pollster = "0.3"` independently on its first (online) build. The
   shared target dir was populated for the version set in the **warm-up project's** lock.
   A brand-new project could resolve a different patch set, so every wgpu crate was a
   cache miss. Retry warm-up rebuilt the cache for the warm-up's set, which is why builds
   became fast again — but the two sets were never made to agree.

The key could see neither change, so `ensureCacheKey` correctly reported "kept" while the
artifacts were in fact unusable. The warm-up counters came from a single cargo invocation;
when the warm-up blocked on the target lock held by the slow user build and then found the
crates fresh, it reported `fresh=75` while its wall-clock duration included the wait —
hence "96 s, compiled=1".

## Fix

- **Content-derived key.** The key now includes a SHA-256 of the SDK crates
  (`Cargo.toml` + `src/` of `rusty`, `rusty-wrapper`, `rusty-abi`), computed *after*
  `SdkAssets.sync`, plus rustc/profile/format. Any SDK change (source, manifest, features)
  changes the key.
- **Pinned dependency set.** A canonical `graphics.lock` is kept under
  `filesDir/rusty/graphics.lock`. Before a graphics build it is seeded into the project;
  after a successful build the project's lock is promoted back. Every graphics project
  (new or old) therefore resolves the same versions as the warm-up, eliminating drift.
- **Key change ⇒ automatic warm-up, and wait.** On a key change the warm-up runs with the
  `Preparing graphics… N/62` progress; a graphics build started meanwhile shows
  **Waiting for warm-up…** and waits instead of paying the cold build. The target is only
  wiped when the cache **format/invocation** changes; for SDK/lock/toolchain changes cargo
  rebuilds just the dirty units, so an update that does not change the dependency set is
  fast.
- **Honest counters.** `Builder` accumulates compiled/fresh counts and recompiled crate
  names across every cargo invocation and returns them in `BuildResult`; the warm-up
  records those totals. Wall-clock and cargo time are recorded separately.
- **Slow-build history.** Any build compiling more than 5 crates is persisted
  (compiled/fresh/duration/crate names/reason); Retry warm-up and Clear build cache add
  entries too.
- **Fingerprint evidence.** Warm-up builds run with
  `CARGO_LOG=cargo::core::compiler::fingerprint=trace`; on a slow build the "dirty" reasons
  are filtered and stored with the slow-build record.

## Verification

- Unit: cache key changes iff the SDK hash/profile changes; canonical lock seeding is
  idempotent; `normalLog` header ordering.
- Instrumented (toolchain-gated): warm up, create a new graphics project, assert
  `fresh >= 70` and compile time under ~10 s.
- Device: install the previous release, warm up, update in place, create a new graphics
  project; it must be fast (fresh ≈ 75) and Diagnostics must show the key changing with an
  automatic warm-up.