# Rusty — Architecture Design

**Date:** 2026-12-09
**Status:** Approved (direction chosen by project owner)
**Scope:** Android app that compiles and runs user Rust locally on-device, including
wgpu programs rendered inside the app.

This document records the architectural decisions and their trade-offs. It is the
authoritative companion to `PRD.md` and `workflow.md`. Where the three disagree,
this document wins until superseded.

---

## 1. Intent and Why

Rusty runs Rust on an Android phone without a desktop or cloud: write code, press
Run, see the result — terminal output or GPU-rendered graphics. Compilation and
execution happen on the device. The app is the execution environment, not a text
editor that talks to a server.

Two hard platform realities shape every decision below:

1. **Android W^X / SELinux.** Since Android 10, an app whose `targetSdk >= 29`
   cannot `execve()` files in its own writable storage (`filesDir`/`cacheDir`,
   labelled `app_data_file`). It *can* still `dlopen()` them (`execute` permission
   is retained), and it can run an executable from app storage through the system
   linker (`/system/bin/linker64 <path>`), and it can both `exec` and `dlopen`
   pre-packaged `.so` files extracted into `nativeLibraryDir` (`apk_data_file`).
   Legacy `targetSdk <= 28` (the Termux approach) is explicitly rejected.

2. **A standalone process cannot own a GPU surface.** To draw with wgpu into
   Rusty's own viewport, the compiled program must run inside a process that owns
   an `ANativeWindow` provided by the app, and it must be driven by the Android
   activity lifecycle.

### Goals

- Local, on-device Rust compilation and execution (`rustc` + `cargo` on the phone).
- Terminal runner: stdout/stderr/stdin, status, stop, timing, diagnostics.
- Graphics runner: wgpu rendering into a Rusty-owned Android surface with correct
  lifecycle handling (create/resize/destroy, pause/resume/restart).
- Shared compilation infrastructure between the two runners.
- Keep the UI responsive; never block the main thread with builds or rendering.
- Honest security posture: native code is not sandboxed until proven otherwise.

### Non-goals (MVP)

- Cloud/remote compilation or execution.
- Full IDE, language server, refactoring, debugger.
- Google Play distribution (see D2).
- Supporting Rust targets other than `aarch64-linux-android` for user code.
- GPU simulation on emulators.

### Anti-goals

- Claiming a security sandbox that does not exist.
- Silently adding permissions or network dependencies.
- Rendering continuously while the app is backgrounded.
- A "runner" that fakes output instead of running the real program.

---

## 2. Constraints

- **Platform:** Android 12+ (`minSdk 31`). Primary ABI `arm64-v8a`
  (Rust target `aarch64-linux-android`). `x86_64` build only for emulator testing.
- **UI:** Native Android, Kotlin + Jetpack Compose.
- **Execution:** local, on-device. Network allowed only to fetch the toolchain and
  Cargo dependencies.
- **CI:** GitHub-hosted runners only (no local Android SDK/NDK in the dev sandbox).
  ARM64 APK built on `ubuntu-24.04-arm`; unit + `x86_64` emulator tests on
  `ubuntu-24.04`.
- **Build tooling:** JDK 17, AGP/Gradle/NDK pinned (see `workflow.md`).

---

## 3. Approaches Considered

### 3.1 How to run user code (W^X problem)

| Approach | Trade-off |
|---|---|
| **A. Legacy `targetSdk 28` + direct `exec`** (Termux-style) | Simplest, but violates the owner's requirement and is fragile on new Android. **Rejected.** |
| **B. `dlopen` a `cdylib` into a Rusty-owned host process** | Allowed on modern `targetSdk`. Gives a stable C ABI, one loading mechanism shared by both runners, and an in-process path for wgpu. Needs a small generated wrapper and a runtime host. **Chosen.** |
| **C. `execute_no_trans` via `/system/bin/linker64 <path>`** | Allowed; ideal for running *toolchain binaries* (`rustc`, `cargo`, linkers) as real child processes from app storage. **Chosen for the toolchain**, alongside B for user code. |
| **D. Custom in-memory ELF loader (anonymous `mprotect` RX)** | Maximum control, but large effort and unnecessary here. **Rejected for MVP** (kept as fallback if B/C ever regress). |

### 3.2 Where the graphics program runs

| Approach | Trade-off |
|---|---|
| **A separate process with its own window** | Needs a second Activity and cross-process surface handoff; heavy, and diverges from "output inside Rusty". **Rejected.** |
| **`dlopen` the user `cdylib` into the app process; app owns the `ANativeWindow`** | Meets the PRD (viewport inside Rusty), correct lifecycle handling, single app process. In-process user code is **not isolated** — documented. **Chosen.** |

### 3.3 Toolchain delivery

| Approach | Trade-off |
|---|---|
| **Bundle full `rustc`+`cargo`+NDK in the APK** | 1–2 GB APK; impractical and hostile to CI. **Rejected.** |
| **Download & verify a prebuilt, on-device-runnable toolchain on first run** | Small APK, updatable, matches the "maybe network on first run" PRD allowance. Needs a trusted, signed, checksum-verified bundle. **Chosen.** |
| **Reuse another app's toolchain (Termux)** | Cross-app private storage is sandboxed; impossible without root. **Rejected.** |

---

## 4. Decisions

### D1 — App stack
Kotlin + Jetpack Compose. `applicationId` `org.rusty.app` (final name confirmed at
scaffold time). `compileSdk`/`targetSdk` 35 (matches the CI baseline; bump later).
`minSdk` 31. `extractNativeLibs=true` (required so bundled native launchers are
extracted to an executable location). NDK `28.2.13676358`.

### D2 — Distribution
Sideload / GitHub Releases (via the workflow's artifact download flow), not Google
Play. **Reason:** Google Play forbids executing code *compiled at runtime* from
outside the APK; on-device compilation is the product. This is a deliberate,
documented limitation, not an oversight. If Play distribution is ever required,
the product must change fundamentally (bundled-only programs / interpreter).

### D3 — Two sanctioned execution mechanisms
1. **`dlopen` of user `cdylib`** from app-private storage — allowed on modern
   `targetSdk` because `untrusted_app` retains `execute` on `app_data_file`.
2. **System-linker-exec** `/system/bin/linker64 <path>` for toolchain executables
   and any standalone runner — allowed via `execute_no_trans` on
   `system_linker_exec` (granted to `untrusted_app_all` since Android 10).

Bundled Rusty binaries (runtime host, exec shim) are packaged in
`jniLibs/<abi>/*.so` and executed straight from `nativeLibraryDir`.

Never `execve` a user/toolchain file directly from app storage.

### D4 — Stable "Rusty execution ABI" + generated wrapper
User projects are ordinary Rust crates with `fn main()`. At build time Rusty
generates a tiny wrapper crate that `include!`s the user's entry file into a module
and exports a versioned C ABI:

```rust
const RUSTY_ABI_VERSION: u32 = 1;

#[no_mangle] pub extern "C" fn rusty_abi_version() -> u32;         // == 1
#[no_mangle] pub extern "C" fn rusty_entry() -> i32;              // terminal programs
#[no_mangle] pub extern "C" fn rusty_graphics_main(cfg: *const RustyGraphicsConfig) -> i32;
#[no_mangle] pub extern "C" fn rusty_graphics_event(ev: *const RustyEvent) -> i32; // lifecycle
```

The host **must** check `rusty_abi_version()` and refuse/upgrade on mismatch. The
wrapper crate depends on a small **`rusty` support crate** (the "Rusty SDK") that
user code may call for the window handle and lifecycle (`rusty::window()`,
`rusty::on_event()`), so a normal `fn main()` can implement both modes.

Crate type: `cdylib` for `aarch64-linux-android`.

### D5 — Rusty Runtime (native launcher), `librusty_runtime.so`
A Rust binary packaged as `jniLibs/arm64-v8a/librusty_runtime.so`, executed from
`nativeLibraryDir`. It is the **process host** for terminal mode and the
`exec`-shim helper for the toolchain:

- `rusty_runtime run --lib <path.so> --abi 1 [--args ...]`
  `dlopen`s the user library, verifies ABI, calls `rusty_entry()`, inherits stdio,
  exits with the returned status.
- `rusty_runtime shim-exec` — an `LD_PRELOAD` shim that rewrites `execve`/
  `posix_spawn` so toolchain child processes launch through `/system/bin/linker64`.

Because it runs as its own process, terminal execution is killable and crash
isolated from the UI.

### D6 — Toolchain manager (on-device Rust)
Deliverable: an `aarch64-linux-android`-host `rustc` + `cargo` + std for
`aarch64-linux-android`, plus an NDK sysroot/linker (`clang` + `lld`), as a signed,
sha256-verified archive.

- Distribution: published as a GitHub Release asset by a dedicated, manually-run
  workflow (`toolchain-release.yml`); downloaded and verified by the app on first
  run into `filesDir/rusty/toolchain/<version>/`.
- Sourcing the host `rustc` is the largest risk. `rustup` does not ship an
  Android-host Rust toolchain. Options to evaluate in the Phase 2 spike, in order:
  (a) repackage Termux's Android-native `rust`/`cargo` (MIT/Apache, bionic-linked);
  (b) build `rustc` for `aarch64-linux-android` in CI with `x.py` (multi-hour,
  requires `--host aarch64-linux-android` with Bionic); (c) a smaller interpreter/
  JIT path. **This is flagged as the primary technical risk.**
- Toolchain binaries run via system-linker-exec, with the `shim-exec` preload so
  nested child processes (rustc → linker) also launch correctly.
- NDK `clang`/`lld` are repackaged for on-device linking with
  `CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER` pointed at a wrapper.

### D7 — Terminal runner
Separate process = `rusty_runtime run`. Kotlin uses `ProcessBuilder` to launch the
extracted `librusty_runtime.so` with the built `cdylib`, streaming stdout/stderr
incrementally to the terminal, feeding stdin, reporting status and durations.
Stop = `Process.destroy()` then forced kill after a timeout. Exit code and timing
surface as a status line. Compiler diagnostics are parsed from
`cargo build --message-format=json` (spans → editor, messages → output panel).

### D8 — Graphics runner (wgpu)
The user `cdylib` is `dlopen`ed into the **app process** (which owns the surface).
Kotlin owns lifecycle:

- A `SurfaceView`/`TextureView`; `SurfaceHolder.Callback` →
  `ANativeWindow_fromSurface` → JNI passes `*mut ANativeWindow` to Rust.
- Rust builds `wgpu::Instance` → `request_adapter` → `request_device`/`queue` →
  `Surface` from the window handle (raw-window-handle `AndroidNdkWindowHandle`).
- `surface_created/changed/destroyed` and `on_pause/resume` are forwarded via
  `rusty_graphics_event`; on resize the surface is reconfigured; on pause the
  render loop stops (no rendering while inactive).
- Run/Stop/Restart: restart unloads and reloads the library (fresh instance).
- Rendering errors and adapter/device failures are reported to the viewport.
- **Isolation caveat:** in-process user code shares Rusty's address space, UID, and
  SELinux domain. It is not sandboxed. A crash in the graphics program can crash
  the app. Documented; a dedicated `:graphics` process is a possible later step.

### D9 — Cargo project support
Create/open standard Cargo projects (`Cargo.toml` + `src/main.rs`). `cargo build`
on-device with a managed `CARGO_HOME` and registry cache under app storage, offline
after first fetch. Build outputs and cache under a project `target/` directory.

### D10 — Security & stability posture (explicit)
- Native code loaded into Rusty's process (graphics mode, and terminal mode via the
  runtime host) is **not sandboxed**. Execution shares the app UID and SELinux
  domain. The MVP runs code the user trusts.
- Process separation for terminal mode provides crash isolation and stoppability,
  **not** a security boundary.
- No `MANAGE_EXTERNAL_STORAGE`; only app-specific dirs. Permissions added only when
  justified (`INTERNET` for toolchain/deps). No telemetry.
- Resources (processes, threads, surfaces, file handles) are released on stop,
  pause, and error.

### D11 — CI
Two jobs as in `workflow.md`, extended with Rust:
- Add a Rust toolchain step (pinned; `aarch64-linux-android` target) and build the
  `rusty` SDK, `rusty_runtime`, and a sample `cdylib` for the target ABI in the
  ARM64 job; run `cargo test` on the runner host in the emulator job.
- Emulator job validates Kotlin/Compose + `x86_64` native behavior only; it does not
  validate ARM64 execution or real-device GPU. Physical ARM64 validation is a
  separate future milestone.
- Screenshots + logcat always uploaded.
- A separate manual `toolchain-release.yml` publishes the on-device toolchain bundle.

---

## 5. Component Map

```
UI (Compose)                      Project Manager        Toolchain Manager
 editor / explorer / terminal  ── create, open, save ──  download, verify, stage
 viewport / settings            Cargo.toml, deps          rustc+cargo+NDK, shim
        │                               │                        │
        └──────────────┬────────────────┴───────────────┬────────┘
                       ▼                                 ▼
                 Build Engine                       Rusty Runtime
        cargo build --message-format=json        (librusty_runtime.so)
        wrapper generation, target/ cache         run | shim-exec
                       │                                 │
          ┌────────────┴────────────┐                    │
          ▼                         ▼                    │
   Terminal Execution        Graphics Execution          │
   ProcessBuilder ──────────►dlopen cdylib               │
   stdout/stderr/stdin        in app process, wgpu ◄──────┘ (dlopen user .so)
   kill on stop               SurfaceView + ANativeWindow
```

---

## 6. Risks

| Risk | Mitigation |
|---|---|
| On-device `rustc` host toolchain is hard to obtain/build | Phase-2 spike evaluates Termux repackaging first; toolchain is versioned and swappable; primary risk called out to owner. |
| `dlopen` behavior differs across OEM/SELinux policies | Capability probe at startup; fall back to system-linker-exec runner. |
| wgpu surface API churn / Android backend selection | Pin wgpu + raw-window-handle versions; wrapper isolates the API behind `rusty`. |
| In-process graphics crash | Keep graphics thin; optional dedicated process later; document non-isolation. |
| CI ARM64 runner ≠ device; emulator ≠ ARM64 | Physical ARM64 device is an explicit future milestone; never claim ARM64 validated from emulator results. |
| Large binary/toolchain storage | Show sizes; cache; allow cleanup; monitor storage. |

---

## 6.1 Verification Status (as of 2026-12-09)

This project distinguishes **verified** behavior from **assumed** behavior. An APK
build or an emulator launch is not evidence that Rust execution or wgpu works.

### Verified (with evidence)

- **User programs are `.so` (cdylib) loaded by `dlopen`.** `rusty-runtime` uses
  `libloading::Library::new` (`loader.rs`); `readelf` on the built APK shows
  `libhello.so` exporting `rusty_abi_version` and `rusty_entry`.
- **Loader behavior on Linux (x86_64 and ARM64 hosts).** `cargo test --workspace`
  covers: successful load/run, missing library, missing symbol, ABI mismatch,
  non-zero exit + stderr, and large-output no-deadlock.
- **ARM64 cross-compile and packaging.** CI builds
  `librusty_runtime.so` (Android aarch64 PIE, interpreter `/system/bin/linker64`)
  and `libhello.so`/`libspin.so` (Android aarch64 shared objects, NDK r28c), and
  the release APK contains them under `lib/arm64-v8a/`.
- **A Rust program executes inside the Android app** (x86_64, API 35 emulator).
  `TerminalRunTest.runsBundledSampleAndShowsOutput` passes: the app launches the
  host, the host `dlopen`s the bundled `libhello.so`, `rusty_entry` runs, real
  stdout (`Hello from Rusty!`, `Result: 30`) reaches the Kotlin UI, and the exit
  code is 0.
- **Stop works and does not crash the app.** `TerminalRunTest.stopTerminatesRunningProgram`
  passes; the previously observed `IOException: Stream closed` crash on Stop was a
  real bug and is fixed.
- **`MainActivity` launch + Compose rendering + in-test screenshot.**
  `AppLaunchTest` passes on the emulator and captures a screenshot from the running
  app.
- **Loading a compiler-produced `.so` from app-private `filesDir` works**
  (API 35 x86_64 emulator, `FilesDirLoadingPocTest`): `dlopen` from `filesDir`
  **succeeded for both a writable and a read-only copy**, through the native host
  and through `System.load`. Executing a binary from `filesDir` **failed with
  `EACCES` (error=13, permission denied)**, confirming W^X blocks `exec` but not
  dynamic loading. So the intended on-device-built-library location is viable.

### Assumed — under verification

- **On-device compilation.** There is no toolchain on the device yet; the app runs
  a **prebuilt bundled** program, not arbitrary user code compiled on the phone.
- **ARM64 physical-device behavior.** All on-device results above are from an
  `x86_64` emulator; they do not prove `arm64-v8a` execution or real-device GPU
  behavior.
- **wgpu rendering.** Not implemented. No adapter/device/surface code exists yet.

### Compliant alternatives if `filesDir` loading is blocked

None of these require lowering `targetSdk`:

1. **Custom linker namespace + `android_dlopen_ext`.** The native host creates a
   namespace that permits `filesDir` (`android_create_namespace` /
   `ANDROID_DLEXT_USE_NAMESPACE`, NDK `<android/dlext.h>`) and loads the library
   through it. This is the supported mechanism for loading libraries from
   non-standard directories.
2. **`memfd_create` + `android_dlopen_ext`.** Copy the library into an anonymous
   `memfd` and load it via `/proc/self/fd/<n>`, never touching a writable path.
3. **Ship the runtime host as a native library and load user modules through it
   using (1)**, rather than relying on the default namespace.

The POC result determines which, if any, is required; the ADR and PRD are updated
to reflect measured behavior.

---

## 7. Phased Delivery

- **P0 — Foundation & CI green.** Gradle/Compose app, Rust workspace (`rusty`,
  `rusty_runtime`, `rusty_wrapper`), unit + instrumented tests, workflow extended
  with Rust steps.
- **P1 — Execution core (no on-device compiler yet).** Runtime host, ABI, a
  prebuilt sample `cdylib` shipped in the app; terminal shows real output; Stop and
  status work. **Validates the W^X strategy end-to-end.**
- **P2 — On-device compiler.** Toolchain manager (download/verify/stage), linker
  shim, compile the sample project on-device, diagnostics parsing.
- **P3 — Editor & project manager.** Create/open/save Cargo projects; editor with
  highlighting, line numbers, auto-indent; Run/Stop; mode selector.
- **P4 — Graphics.** Surface integration, adapter/device/queue, pipeline,
  triangle; resize/pause/resume/restart; error surface.
- **P5 — Polish.** Basic autocomplete, templates, build-cache tuning, stability and
  performance passes.

Priority order is explicit: terminal runner first, then wgpu. No IDE work before
the execution core works.
