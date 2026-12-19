# Rusty Roadmap

Rusty is a local Rust execution environment for Android: write Rust, press Run,
see the result (terminal output or wgpu graphics) on the device. This roadmap
covers what comes after the `v0.1.0` MVP. It complements `PRD.md`, which defines
the product and the MVP acceptance criteria.

## Status snapshot

**Verified on a physical ARM64 device (Android 12):**

- On-device `rustc` / `cargo` compile, link and run of terminal programs, with Stop.
- Cargo projects: create, open, edit `src/main.rs`, Save & Run, compiler diagnostics.
- User-authored wgpu programs built on-device with `cargo` (requires `targetSdk 28`)
  and rendered in the graphics viewport with Run / Stop / Restart / resize.
  First wgpu build measured at **~125 s** (clean install).
- Editor: syntax highlighting, auto-indent, line-number gutter, Ln/Col, completion bar,
  selectable / copyable / shareable build log.
- **First-run onboarding (1.2):** a fresh install downloads + verifies (embedded SHA-256)
  + installs the toolchain unattended, then runs a terminal and a wgpu project.
- **Release signing (1.1):** release APKs are signed with a dedicated key
  (`CN=Rusty Release`) by a tag/dispatch-only workflow; verified in CI. The one-time
  switch off the debug key happens at 1.4.
- **Home / projects (1.3):** home is the project list with templates (Hello terminal,
  wgpu triangle, wgpu clear color); the run mode follows the project type; developer
  tooling is debug-only.

**Implemented and device-verified:** stdin forwarding, compile/run duration, as-you-type
word autocomplete (verified on device 2026-12-19).

**v0.2.6 cache correctness (device-verified 2026-12-16):** the graphics cache key is derived
from real inputs (SHA-256 of the vendored SDK crates + rustc/profile/format) and a canonical
dependency lock pins the resolved versions across projects. Slow builds (>5 crates) are
recorded with crates and reasons; warm-up counts include the whole build.

**v0.2.7 warm-up/crash hardening (device-verified 2026-12-16):** warm-up completion is a
per-key marker written only after a successful build, so a skipped/interrupted warm-up
stays pending and the next graphics build waits for it; build output is bounded and cargo's
fingerprint trace is debug-only (no more OOM); Diagnostics records slow builds with SDK
crate times plus the last process exits/uncaught exceptions; Retry/Clear run off the UI
thread with a visible failure state.

**v0.2.8 update/progress/outcome fixes (device-verified 2026-12-17):** compiler/linker
wrappers moved to a stable `filesDir/rusty/bin` so app updates no longer invalidate cargo's
fingerprints. **Root cause:** cargo fingerprints the **path** of the compiler/linker
programs, and Android's `nativeLibraryDir` changes on every in-place update, so every update
recompiled the whole graph; the wrapper content hash is now part of the key. The v0.2.7→v0.2.8
update did one final full rebuild (verified: 94 s, compiled=61, fresh=0), then **Retry
warm-up reused the cache (801 ms, compiled=0, fresh=61)**; `loop {}` waits for Stop; a stack
overflow ends as a `:gfx` native-crash (signal 11); unique-crate counting is fixed.
**"Update keeps the cache" was verified on the next in-place updates** (v0.2.9 device: "warm-up
not needed", no new Slow builds entry; v0.2.10 too).

**v0.2.9 (device-verified 2026-12-19):** 2.4 file explorer (dropdown, New/Rename/Delete with
confirmation, path-traversal guard), multi-file projects (`mod util;`, prints 42),
diagnostic file jump (opens `src/util.rs` and selects the span), path-safety notice, and
**update-keeps-cache** (in-place from v0.2.8: "warm-up not needed", no new Slow builds
entry, cache reused). **v0.2.10:** adding a dependency to a graphics project now keeps the
wgpu cache (device: `cfg-if` compiled=1, fresh=60, ~1.6 s; v0.2.9 had 67 s / compiled=9).

**v0.2.11 (device-verified 2026-12-20):** off-main Diagnostics/Settings size and
wrapper-hash calculation (“calculating…”), Recent Projects (kept in sync on rename/delete),
project import (SAF copy with validation), CPU/RAM stats, `onTrimMemory` memo/log trimming,
and long-session/low-memory recovery (background build, killed build, killed `:gfx`, ~20
build/run cycles, optional low storage). In-place update kept the cache. **Performance
benchmark PENDING** (on hold, not cancelled; plan in `docs/device-test-v0.2.11.md` §3).

**Known gaps:**

- The normal build log hides cargo's JSON (available behind the Raw toggle).
- The first wgpu build compiles wgpu from source (~125 s); later builds reuse the cache.
- The formal performance benchmark (cold start, warm-up, builds, main/`:gfx` PSS, CPU) is
  pending; only main PSS/idle CPU was checked as "within target, value not recorded".

## Working rules

- An item is only ticked after it is verified on a physical ARM64 device, not just in CI.
- One commit per item; no unrelated behavior changes.
- Docs (`PRD.md` status, `README.md`) are updated in the same change as the feature.
- Distribution stays sideload / GitHub Releases (Google Play forbids runtime-compiled code).

---

## Phase 1: Ready for other people (target `v0.2.0`)

Goal: someone who is not the developer can install Rusty, get a working toolchain,
and run their first program without touching internals.

- [x] **1.1 Release signing key.**
  Generate a real release keystore, keep it in GitHub Secrets, sign release APKs in CI.
  The debug keystore stays for debug and CI builds only.
  *Why now:* updates must be signed with the same key forever. Changing the key later
  forces an uninstall, which wipes the ~1.5 GB extracted toolchain in app data.
  *Done when:* CI produces a signed release APK and installing a newer build over an
  older one keeps the installed toolchain.
  *Verified 2026-12-13:* release APK signed `CN=Rusty Release` by the tag/dispatch
  workflow; the release-over-release "keeps the toolchain" check is done at 1.4 (the
  one-time key switch).

- [x] **1.2 First-run toolchain onboarding.**
  Download the toolchain bundle from GitHub Releases automatically, with the expected
  SHA-256 embedded in the app (or fetched from a signed `SHA256SUMS`). Show progress,
  support resume, and check free space first (bundle ~470 MB, extracted ~1.5 GB).
  Move the manual picker and SHA field into developer-only tooling.
  *Done when:* a fresh install reaches a working "Run" with no manual steps.
  *Verified 2026-12-13:* clean install downloaded + SHA-verified + installed the
  toolchain unattended; the Hello terminal project ran and the wgpu triangle rendered.

- [x] **1.3 UI cleanup.**
  Home = project list + New project with templates (Hello terminal, wgpu triangle,
  wgpu clear color). The execution mode follows the project type instead of a global
  toggle. "Developer: ..." screens appear only in debug builds. Remove the
  "Graphics demos" (prebuilt) screen.
  *Verified 2026-12-13:* project-list home with the three templates; mode follows the
  project type; dev tooling debug-only; demos removed; toolchain kept after over-install.

- [x] **1.4 First public release.**
  Publish GitHub Release `v0.2.0` with the signed APK, the toolchain bundle and
  `SHA256SUMS`. (`v0.1.0` stays an internal tag because it predates the release key.)
  Tick the completed items in `PRD.md` section 9 and update its status notes.
  *Verified 2026-12-13:* `v0.2.0` (and `v0.2.1`) published with the release-signed APK,
  bundle and `SHA256SUMS`; `PRD.md` §9 ticked and updated; an in-place update kept the
  toolchain. `v0.1.0` remains an internal tag.

## Phase 2: Build experience (target `v0.3.0`)

Goal: builds feel predictable and errors are easy to act on.

- [x] **2.1 First-build feedback.**
  Show "compiling wgpu, this can take a few minutes" with progress (crate count from
  cargo output) and an ETA once enough data exists. Keep the UI responsive.
  *Verified 2026-12-13 on device:* elapsed-time status during builds, a **Preparing
  graphics…** warm-up indicator, and `phase timing … (crates compiled=…, fresh=…)` in
  the log. Crate-count progress (N/76) added in v0.2.2; a time ETA is still open.

- [x] **2.2 Shared build cache.**
  Use a shared `CARGO_TARGET_DIR` (or equivalent cache) across projects so a new wgpu
  project does not recompile wgpu from scratch. Verify cargo's locking behaves with
  concurrent builds and that clearing the cache is safe.
  *Verified 2026-12-13 on device:* cold wgpu build ~92.5 s (76 crates; fetch 2.9 s,
  compile 89.1 s); a second wgpu project built in ~5.6 s (fresh=75, compiled=1) from the
  shared cache. Vendoring skipped — fetch is ~3% of a cold build.

- [x] **2.3 Structured diagnostics.**
  Parse `cargo --message-format=json` into an error/warning list with file and line;
  tapping an entry jumps to the source location. Keep the full raw log available behind
  a toggle (still selectable, copyable and shareable). Hide JSON noise by default.
  *Verified 2026-12-13 on device:* the error list shows `src/main.rs:3:8` and tapping
  jumps the cursor to Ln 3, Col 8; raw JSON is behind the Raw log toggle.

- [x] **2.4 Project files.** *(device-verified 2026-12-19, v0.2.10; all parts incl.
  graphics Cargo.toml dependencies)*
  File explorer, multiple source files, and editing `Cargo.toml` (adding dependencies),
  as required by PRD sections 4.3 and 5.2.
  File picker as a dropdown above the editor; `src/main.rs` stays the required entry and
  the generated `src/lib.rs` stays hidden. Path-safe create/rename/delete (traversal
  guarded, delete confirmed). Tapping a diagnostic opens its file and selects the span.
  Adding dependencies keeps the canonical `graphics.lock` (and the shared wgpu cache)
  unchanged — a project with extra crates starts from and preserves the canonical locked
  versions and keeps its own lock. *Device (v0.2.10): adding `cfg-if` to a graphics project
  compiled only the project (compiled=1, fresh=60, ~1.6 s); v0.2.9 recompiled wgpu (67 s).*

## Phase 3: Stability (target `v0.4.0`)

Goal: a broken user program can never take Rusty down, and long sessions stay healthy.

- [x] **3.1 Graphics process isolation.** *(device-verified 2026-12-15, v0.2.5)*
  Graphics programs run in a separate Android process (`GraphicsActivity` is declared
  `android:process=":gfx"`, so the whole viewport — `SurfaceView`, surface and user loop —
  lives there; no cross-process `Surface` handoff is needed). A panic, abort, segfault or
  hang in a wgpu program can only kill `:gfx`, never the editor (PRD AC-10). Stop signals
  the loop, then kills `:gfx` if it does not exit; a heartbeat watchdog reports
  "program not responding". The outcome (finished / `program panicked: … at file:line:col` /
  `program crashed (signal N)` / stopped) is returned to the editor, which stays open.
  Terminal Stop also handles `loop {}` and caps/throttles flooding output.
  *Device results:* panic, `loop {}`, `abort()`, terminal `loop {}` and output flooding
  all PASS; a stack overflow keeps the editor open (now reported via `ApplicationExitInfo`
  where available). Isolation is **crash isolation, not a security sandbox**: `:gfx` shares
  Rusty's UID and SELinux domain, so it is not a security boundary.

- [x] **3.2 Device verification matrix.** *(device-verified 2026-12-20, v0.2.11)*
  Every feature is recorded as PASS / FAIL / PENDING / NOT TESTED with the date and release
  build in `docs/device-test-matrix.md`. Stdin, duration, autocomplete, the v0.2.10 items
  and the v0.2.11 features are device-verified; **long-session / low-memory recovery passed
  on v0.2.11** (background build, killed build, killed `:gfx`, ~20 build/run cycles,
  optional low storage). The formal performance benchmark (3.1–3.5, 3.7) is **PENDING**
  (benchmark on hold, not cancelled); 3.6 passed within target with the value not recorded.

- [x] **3.3 Settings and storage management.** *(device-verified 2026-12-19, v0.2.10)*
  Home → **Settings**: toolchain rustc/version and size, build-cache size, free space with
  a low-storage warning, and **Clear build cache / Reinstall toolchain / Remove toolchain**
  (all confirmed and off the UI thread). Reinstall/remove download ~470 MB on the next
  install; clearing the cache keeps the pinned dependency lock.

## Later (post-MVP, not committed)

- rust-analyzer integration (diagnostics, completion, go to definition).
- More project templates and sample galleries.
- User code for `x86_64` (today `x86_64` is built only for emulator testing).
- Debugger support.
- Update checker for the app and the toolchain.

## Out of scope

Cloud compilation, online execution, multiplayer editing, an AI code assistant, a
built-in Android emulator, and a claim of a complete security sandbox. See `PRD.md`
section 11.
