# Rusty — Product Requirements Document (PRD)

**Version:** 1.3
**Status:** Implemented and device-verified through **v0.3.9-m6** for MCP phases M1–M6 (arm64-v8a, Android 12) and v0.2.11 for the core app. See §9/§10.1/§12 and `docs/device-test-matrix.md` + `docs/device-test-mcp-m6.md`; x86_64 physical-device behavior and Android versions other than 12 are **NOT TESTED** by decision.
**Last updated:** 2026-12-25
**Platform:** Android
**Primary language:** Rust  
**Project name:** Rusty

---

## 1. Product Overview

### 1.1 Description

Rusty is a Rust Runner for Android that allows users to write, compile, and execute Rust programs directly on an Android device.

Rusty provides two primary execution modes:

1. **Rust Runner** — Runs standard Rust programs and displays their output in an integrated terminal.
2. **Rust + wgpu Runner** — Runs Rust programs that use wgpu and displays their graphics output in an integrated graphics viewport.

The product is designed around local execution. Compilation and program execution should happen on the Android device rather than relying on a cloud service or desktop computer.

### 1.2 Product Vision

Make running Rust programs on Android as simple as writing code and pressing **Run**, including programs that use GPU rendering.

### 1.3 Product Principles

- **Local-first:** Compilation and execution happen on the device.
- **Native:** Rusty is a native Android application, not merely a web page wrapped in an APK.
- **Lightweight:** RAM, CPU, storage, and thermal usage are important design constraints.
- **Simple:** The interface should be approachable and straightforward.
- **Extensible:** The architecture should allow additional Rust libraries and execution capabilities later.
- **Accurate:** Results must come from the actual program, not from a simulation of its output.

---

## 2. Target Users

- People learning the Rust programming language.
- Developers who want to experiment with Rust on Android.
- Developers exploring GPU programming with wgpu.
- Android users who do not have regular access to a desktop or laptop.

---

## 3. Platform and Technical Constraints

### 3.1 Target Platform

- **Android 9 (API 28) or later.** The app targets `targetSdk 28` on purpose: an
  app's SELinux domain is chosen by `targetSdkVersion`, and `>= 29` denies `execute` on
  app-private files, which would stop `cargo` from running crate `build.rs` scripts
  on-device (needed to build crates with dependencies, e.g. wgpu). Trade-off: this build
  cannot be published on Google Play (which requires a recent `targetSdk`); Rusty ships
  via sideload anyway (see §7).
- Primary native ABI: `arm64-v8a` (`aarch64`).
- **Tested Android range (so far):** **Android 12 (API 31)** only, on an `arm64-v8a`
  device (Xiaomi 220333QAG). Android 9–11 and 13+ are declared supported (`minSdk 28` /
  `targetSdk 28`) but are **NOT TESTED**.
- **x86_64:** emulator-only by decision (CI emulator tests); no x86_64 device testing.
- Application format: native Android APK.
- User interface: native Android UI.

### 3.2 Execution Environment

Rusty must provide or manage the components required to build and run Rust projects, including:

- Rust compiler (`rustc`).
- Cargo.
- Rust standard libraries for the required targets.
- Android NDK.
- Native build tools and linker components.
- wgpu and its compatible graphics dependencies.

The toolchain should be managed by Rusty. Users should not need to manually install and configure a compiler to get started.

**Technical constraint:** Installing `rustc` alone is not sufficient to produce Android-compatible native applications. The toolchain, linker, target libraries, and runtime integration must be designed together.

### 3.3 Local Execution

The following operations should run locally on the device:

1. Code editing.
2. Project storage and management.
3. Compilation.
4. Linking.
5. Program execution.
6. Graphics rendering.

Internet access may be required to download the toolchain, Cargo dependencies, or application updates.

---

## 4. Core Features

### 4.1 Code Editor

The editor is the primary place where users write Rust code.

Initial requirements:

- Rust syntax highlighting.
- Line numbers.
- Automatic indentation.
- Basic autocomplete.
- Create and edit `.rs` files.
- Open and save projects.
- Display compiler diagnostics and source locations where available.

Advanced editor features such as refactoring and full language-server support are outside the initial MVP.

### 4.2 Rust Runner

The first execution mode runs standard Rust programs.

#### User flow

1. The user opens an existing project or creates a new one.
2. The user writes or edits Rust code.
3. The user presses **Run**.
4. Rusty compiles the program.
5. Rusty executes the resulting program.
6. Program output appears in the integrated terminal.

Example:

```rust
fn main() {
    println!("Hello from Rusty!");

    let a = 10;
    let b = 20;

    println!("Result: {}", a + b);
}
```

Expected terminal output:

```text
Hello from Rusty!
Result: 30

Process finished successfully.
```

#### Requirements

- Display standard output (`stdout`).
- Display standard error (`stderr`).
- Display compiler errors.
- Show execution status.
- Show compilation and execution duration where practical.
- Provide a **Stop** action to terminate a running process.
- Support standard input (`stdin`) where practical.

### 4.3 Cargo Project Support

Rusty must support standard Cargo projects.

Example project structure:

```text
MyProject/
├── Cargo.toml
└── src/
    └── main.rs
```

Requirements:

- Create a Cargo project.
- Open an existing Cargo project.
- Read and interpret `Cargo.toml`.
- Build projects using Cargo.
- Download dependencies from crates.io.
- Store build outputs in a project directory or managed cache.

External dependencies are supported only when they are compatible with the selected Android target and Rusty execution environment.

**Import (v0.2.11):** an existing Cargo project can be imported by picking its folder with
Android's folder picker. Rusty **copies** it into `filesDir/projects/<name>` — never in
place, never overwriting an existing project (the user is asked for a new name). It
requires `Cargo.toml` and `src/main.rs` at the root; skips `target/`, `.git/`, `.cargo/`
(warned) and `.rusty-*`; never follows symlinks; enforces a 50 MB cap; rejects workspace
roots and path dependencies that escape the project. The project type is detected from
`Cargo.toml` — **graphics** iff the `rusty` dependency enables `wgpu`
(`features = ["wgpu"]`), otherwise **terminal** — and Rusty ensures the `cdylib` layout
(`autobins = false`, `[lib] crate-type = ["cdylib"]`, `src/lib.rs` wrapper).

### 4.4 Rust + wgpu Runner

The second execution mode runs Rust programs that use wgpu.

The goal is to let users create GPU-rendered applications and see their output directly inside Rusty.

Potential use cases:

- Clear the screen to a selected color.
- Render a triangle.
- Create 2D graphics.
- Render 3D objects.
- Experiment with shaders.
- Build graphics visualizations.

#### Graphics architecture

The graphics mode must not be treated as an ordinary terminal process.

Rusty must provide integration between:

- The Rust application.
- wgpu.
- An Android native window or surface.
- A supported GPU backend.

On Android, rendering must use a compatible native surface and correctly handle the Android application lifecycle.

**Resolution (current):** Rusty owns the `ANativeWindow` (from a `SurfaceView`) in the
separate `:gfx` process. The compiled program is loaded as a shared library (`cdylib`) in
that process and receives the window through a Rusty-provided API; wgpu creates its surface
from that window handle. Surface create/resize/destroy and activity pause/resume are
forwarded to the program. A standalone executable cannot own an on-screen surface, so this
integration is mandatory.

#### Graphics viewport

The graphics output must appear in a dedicated viewport.

Expected controls and behavior:

- Run.
- Stop.
- Restart.
- Handle viewport resizing.
- Handle orientation changes.
- Display graphics initialization and rendering errors.
- Display the program's runtime status.

#### Initial technical milestone

A minimal wgpu program must be able to:

1. Create a wgpu instance.
2. Select an available adapter.
3. Create a device and queue.
4. Create a surface from an Android native window.
5. Initialize a graphics pipeline.
6. Render a frame.
7. Display the result on the Android screen.

**Important:** wgpu requires native-window and lifecycle integration on Android. Running an ordinary executable in a terminal does not automatically create an on-screen graphics surface.

---

## 5. User Interface

### 5.1 Main Screen

Primary elements:

- Project list. — **implemented** (with project **Rename** and **Delete** (confirmed) in v0.2.11)
- New Project. — **implemented**
- Open Project. — **implemented** (v0.2.11): imports a **copy** of a picked Cargo folder into `filesDir/projects/` (see §4.3); it does not open the folder in place.
- Recent Projects. — **implemented** (v0.2.11): top 5 by last-opened, persisted in `.rusty-recent.tsv`; updated on open, rename and delete.
- Settings. — **implemented** (v0.2.10, device-verified).

### 5.2 Editor Screen

Primary elements:

- Code editor.
- File picker (Cargo.toml + `src/**.rs`; 2.4).
- Run / Save & Run, Save, Stop buttons.
- Output panel.

The execution mode is **fixed by the project type**, chosen when the project is created
(template): there is **no in-editor execution-mode selector**.

### 5.3 Execution Modes

| Mode | Purpose |
|---|---|
| Rust | Run terminal-based Rust programs |
| Rust + wgpu | Run GPU-rendered Rust programs |

The mode is selected by the project's template at creation and does not change afterwards.
A terminal project runs through the terminal runner; a graphics project runs in the `:gfx`
viewport. There is no in-editor mode switch.

### 5.4 Output Screen

For standard Rust programs:

- Terminal output.
- Compiler diagnostics.
- Process status.

For wgpu programs:

- Graphics viewport.
- Runtime errors.
- Rendering status.

---

## 6. Technical Architecture

The architecture must separate the user interface, toolchain, build system, and execution systems.

### A. UI Layer

Responsible for:

- Code editor.
- Project explorer.
- Terminal.
- Graphics viewport.
- Settings.

### B. Project Manager

Responsible for:

- Project creation.
- File management.
- Cargo configuration.
- Dependency configuration.

### C. Rust Toolchain Manager

Responsible for:

- Rust compiler.
- Cargo.
- Target libraries.
- Linker configuration.
- Toolchain updates.

### D. Build Engine

Responsible for:

- Running Cargo.
- Compiling source code.
- Handling compiler diagnostics.
- Managing build caches.
- Producing executables or native libraries.

### E. Execution Engine

The execution engine has two separate paths.

**Terminal Execution**
- Launch Rust programs.
- Capture `stdout` and `stderr`.
- Provide `stdin` where supported.
- Stop running processes.

**Graphics Execution**
- Launch graphics-enabled programs.
- Connect programs to an Android native window.
- Manage the graphics surface lifecycle.
- Run the rendering loop.
- Handle surface resizing and orientation changes.

### F. Graphics Backend

Uses wgpu for GPU rendering.

The backend must select a graphics backend based on the device's capabilities and the wgpu version in use.

### G. Confirmed Architecture Decisions

These decisions resolve the platform-level questions the original PRD left open.
Full rationale and trade-offs are recorded in
`docs/specs/2026-12-09-rusty-architecture-design.md`.

- **Distribution:** sideload / GitHub Releases, not Google Play. Google Play
  forbids executing code compiled at runtime, which is the core of Rusty.
- **Executing user code (W^X):** on-device compilation produces Android-native
  **shared libraries (`cdylib`)** for `aarch64-linux-android`. They are loaded with
  `dlopen()` from app-private storage and never `execve()`d. The **toolchain**, by
  contrast, does run `cargo`/`rustc`/linker and crate `build.rs` scripts from app data;
  that requires `targetSdk <= 28` (see §3.1) because a higher `targetSdk` selects an
  SELinux domain that denies `execute` on app-private files.
- **Bundled native launcher:** `librusty_runtime.so` is packaged in `jniLibs/` and
  executed from `nativeLibraryDir`. It is the process host for terminal programs
  (`dlopen` the user library, call a stable ABI entry point, stream stdio).
- **Stable execution ABI + wrapper:** a generated wrapper exposes a versioned C ABI
  (`rusty_abi_version`, `rusty_entry`, `rusty_graphics_main`, `rusty_graphics_event`),
  so ordinary `fn main()` programs run unmodified in the terminal runner.
- **Toolchain:** an `aarch64-linux-android`-host `rustc` + `cargo` + NDK linker,
  downloaded and checksum-verified on first run (not bundled, to keep the APK
  small). Toolchain binaries and their child processes run via
  `/system/bin/linker64` and an `LD_PRELOAD` exec shim.
- **Graphics:** Rusty owns the `ANativeWindow`; the user `cdylib` is `dlopen`ed in the
  separate `:gfx` Android process (`GraphicsActivity` is declared
  `android:process=":gfx"`) and renders through wgpu into Rusty's viewport, driven by the
  Android lifecycle. This is **crash isolation, not a security sandbox**: `:gfx` shares
  Rusty's UID and SELinux domain.
- **ABI scope:** user code targets `arm64-v8a` only; `x86_64` is built solely for
  emulator testing (CI). On-device testing so far is **arm64-v8a, Android 12 (API 31)**.

**Current status (v0.2.11, device-verified on arm64-v8a, Android 12; x86_64 in CI only; see
`docs/device-test-matrix.md`):** the release APK provisions and SHA-256-verifies the
toolchain unattended, compiles/links/loads/runs terminal and wgpu projects on-device (with
stdin, Stop, durations, structured diagnostics), renders an animated triangle with
Run/Stop/Restart and resize/orientation handling, runs graphics in the separate `:gfx`
process with panic/signal diagnosis and a watchdog, keeps the build cache across in-place
updates, and supports the 2.4 file explorer/multi-file/`Cargo.toml` editing with the
canonical dependency lock preserved. v0.2.11 adds off-main size/wrapper-hash calculation,
Recent Projects, import as a copy, Settings CPU/RAM stats and bounded `onTrimMemory`
handling; long-session/low-memory recovery is device-verified. **Not tested:** Android
versions other than 12; x86_64 device behavior by decision (emulator/CI only). The formal
performance benchmark is **PENDING** (on hold, not cancelled).

---

## 7. Security and Stability

Because Rusty executes user-provided code, process isolation and failure handling are important requirements.

- **MVP limitation (explicit):** user programs are **not** sandboxed — they run with
  Rusty's UID and SELinux domain and can access Rusty's app-private data (projects,
  toolchain, cache). Rusty is for code the user trusts. Process isolation below is
  crash isolation only, not a security boundary.
- Rust code must not be assumed safe merely because it is compiled.
- User program execution should be separated from the main application process where technically feasible.
- Stuck processes must be stoppable.
- Compilation or program failures must not crash the Rusty UI.
- CPU, RAM, and storage usage should be monitored. — **implemented** (v0.2.11): Settings
  shows toolchain/cache sizes and free space, per-process PSS for the **main process** and
  **`:gfx`** (or “not running”), system memory (free/total, low flag), and **main-process
  CPU %** (100% = one core). Sampling runs off the UI thread and only while Settings is
  visible; `:gfx` CPU is not sampled.
- Rusty must not claim to provide a complete security sandbox until that mechanism has been implemented and tested.
- **Release signing:** release APKs are signed with a dedicated release key kept in CI secrets; debug builds use a throwaway debug key. The release key is stable for the life of the app — switching keys would force an uninstall that wipes the on-device toolchain.

The MVP is intended for code that the user trusts.

**Clarification (2026-12-15):** Terminal programs run in a separate process
(crash-isolated and stoppable), and graphics programs now run in their own `:gfx`
Android process too: `GraphicsActivity` (the whole graphics viewport) is declared
`android:process=":gfx"`, so user code never runs on the UI thread or in the editor
process. Stop signals the loop and, if it does not exit, kills `:gfx`; a heartbeat
watchdog reports a non-responding program; panics are caught (`catch_unwind` + a panic
hook recording message/location) and fatal signals are recorded. Both processes still
share Rusty's UID and SELinux domain, so this is **crash isolation, not a security
boundary**. Rusty must describe its isolation accurately and must not label either mode
a sandbox.

**Verified on device (2026-12-15):** panic, infinite loop, `abort()`, terminal `loop {}`
and output flooding all leave the editor alive and show an outcome; stack overflow keeps
the editor open (reported via `ApplicationExitInfo` where available).

**Build-cache inputs (v0.2.6–v0.2.8, device-verified 2026-12-17):** the graphics cache
key is derived from real inputs (rustc version, template profile, a SHA-256 of the vendored
SDK crates, the pinned dependency lock, and the compiler/linker wrapper content). A key
change runs the warm-up automatically before the first user build. **Root cause of the
post-update rebuilds:** cargo fingerprints the **path** of its compiler/linker programs, and
Android's `nativeLibraryDir` changes on every in-place update; the wrappers now live in the
stable `filesDir/rusty/bin`, so updates reuse the cache (verified: after the v0.2.7→v0.2.8
migration rebuild, Retry warm-up reused the cache in 801 ms, compiled=0, fresh=61). A
project's extra `Cargo.toml` dependencies keep their own lock and never change the canonical
`graphics.lock`, so one project cannot invalidate the shared wgpu cache.

---

## 8. Performance Requirements

Rusty must be designed for Android devices with limited resources.

Initial requirements:

- Keep the UI responsive during compilation; do not block the main UI thread with build
  operations. — **implemented**: builds/warm-ups run on `Dispatchers.IO` and under a
  foreground service. *(v0.2.11: cache/toolchain size walks and wrapper hashing moved off
  the UI thread with a “calculating…” state in Diagnostics/Settings.)*
- Stream terminal output incrementally. — **implemented** (bounded, throttled streaming).
- Allow running processes to be stopped. — **implemented** (terminal + `:gfx`).
- Use build caching to reduce unnecessary recompilation. — **implemented** (shared target
  dir, warm-up, content-derived key, canonical dependency lock).
- Avoid loading the entire toolchain into RAM when it is not needed. — **implemented by
  design** (toolchain on disk; `cargo`/`rustc` are separate processes).
- Avoid continuous rendering while the application is inactive. — **implemented**: the
  `:gfx` loop skips the render callback while paused and stops on surface destroy (the
  worker still wakes every 16 ms rather than blocking).
- Handle memory pressure gracefully. — **implemented (bounded scope, v0.2.11):**
  `:gfx`/terminal process isolation, the foreground build service, background-kill
  labelling in Diagnostics, and `Application.onTrimMemory` drops the memoized wrapper
  fingerprint and trims the warm-up log. It deliberately does **not** cancel a pending
  warm-up or wipe the disk cache; there is no explicit disk-cache eviction policy.

### Proposed baseline targets (v0.2.11) — Xiaomi 220333QAG, Android 12

These are **proposed baselines for this one device/OS**, not general claims, and they are
**not verified measurements**. The formal benchmark is **PENDING** (on hold, not cancelled;
3 runs each, median, procedure in `docs/device-test-v0.2.11.md` §3) and formal targets are
post-MVP.

Only the v0.2.11 3.6 check is verified: main-process PSS and idle CPU were **within target,
value not recorded** (< 150 MB / < 5%). No medians or other measurements are on record; do
not treat the target numbers below as results.

| Metric | Proposed target (benchmark PENDING) | Status | Process covered |
|---|---|---|---|
| Cold start (launcher tap → home usable) | < 2.0 s | PENDING | main process |
| Warm-up, cold (Clear cache → auto warm-up) | < 120 s | PENDING | main process / cargo |
| First graphics build from a cleared cache | < 120 s | PENDING | main process / cargo |
| Warm project build (deps cached, small edit) | < 5 s | PENDING | main process / cargo |
| Warm-up, warm (Retry with warm cache) | < 2 s | PENDING | main process / cargo |
| App memory PSS, idle on home | < 150 MB | **within target, value not recorded** | **main process only** |
| App memory PSS | reported separately, no target yet | PENDING | **`:gfx` process** when present |
| Main-process CPU, idle home/Settings | < 5% (100% = one core) | **within target, value not recorded** | main process only |

**PSS target scope:** the 150 MB target covers the **main process** (idle on home). The
`:gfx` process is reported separately when it exists (Settings shows “not running”
otherwise); cargo/rustc child processes during a build are not included in either number.
The CPU target covers main-process idle only; build CPU is spent in cargo/rustc children.
Long-session/low-memory recovery is device-verified in v0.2.11 (matrix §3.2 rows).

---

## 9. MVP Scope and Development Phases

The MVP focuses on two essential capabilities: standard Rust execution and Rust + wgpu graphics execution.

### Phase 1 — Foundation

- [x] Native Android application.
- [x] Project manager.
- [x] Basic Rust editor.
- [x] File read and write.
- [x] Toolchain management.
- [x] Cargo integration.

### Phase 2 — Rust Runner

- [x] Compile Rust source code.
- [x] Run compiled programs.
- [x] Display terminal output.
- [x] Display compiler diagnostics.
- [x] Stop running processes.
- [x] Basic Cargo project support.

**Milestone:** A user can write and run a standard Rust program locally on Android.

### Phase 3 — Graphics Foundation

- [x] Integrate wgpu.
- [x] Integrate an Android native window.
- [x] Initialize a graphics surface.
- [x] Select a GPU adapter.
- [x] Initialize a device and queue.
- [x] Create a basic render pipeline.

**Milestone:** A minimal wgpu program successfully renders an image on an Android device.

### Phase 4 — Graphics Runner

- [x] Graphics viewport.
- [x] Run and Stop controls.
- [x] Restart support.
- [x] Surface resize handling.
- [x] Android lifecycle handling.
- [x] Rendering error handling.

**Milestone:** Users can run Rust + wgpu projects through Rusty.

### Phase 5 — Polish

- [x] Improved editor.
- [x] Basic autocomplete.
- [x] Project templates.
- [x] Build-cache optimization.
- [x] Improved error presentation.
- [x] Project files (2.4: file explorer, multi-file, `Cargo.toml` editing).
- [x] Stability testing (3.2: long-session/low-memory recovery device-verified 2026-12-20, v0.2.11).
- [~] Performance optimization. — M5 (v0.3.8-m5) delivered the benchmark tools 3.1–3.7
  with raw samples/device context/clean flags and recorded arm64 baselines; formal
  optimization targets remain post-MVP (no target is a device gate yet).

**Status (2026-12-20, verified on a physical ARM64 device, v0.2.11):** Phases 1–4 are
complete, plus 2.4 (file explorer, multi-file projects, `Cargo.toml` editing with the
canonical dependency lock preserved), 3.1 (graphics process isolation), 3.2 (device test
matrix incl. long-session/low-memory recovery), and 3.3 (Settings). v0.2.11 adds off-main
cache/toolchain sizes and wrapper hashing, Recent Projects, project import as a copy, live
CPU/RAM stats in Settings, and bounded `onTrimMemory` handling — all device-verified
(`docs/device-test-matrix.md`). Stdin, duration, autocomplete, update-keeps-cache, terminal
panic UX, friendly SIGSEGV, foreground builds and background-kill labels are device-verified;
adding a dependency to a graphics project keeps the shared wgpu cache (compiled=1, fresh=60).
**PENDING:** the formal performance benchmark (on hold, not cancelled; only the 3.6 main
PSS/idle CPU check is verified as “within target, value not recorded”). **NOT TESTED:**
x86_64 device behavior by decision (emulator-only).

---

## 10. Acceptance Criteria

The Rusty MVP is considered successful when the following criteria are met:

| ID | Requirement | Expected result | Status | Evidence (device; matrix rows in `docs/device-test-matrix.md`) |
|---|---|---|---|---|
| AC-01 | Create project | A Cargo project can be created | PASS | "Home / Project list + templates" (v0.2.4); 2.4 create/rename/delete (v0.2.9); "v0.2.11 / Import project (SAF copy)" (v0.2.11) |
| AC-02 | Edit code | Rust files can be edited and saved | PASS | "Editor" rows (v0.2.4–v0.2.9); "Files (2.4)" rows (v0.2.9–v0.2.10) |
| AC-03 | Compile | A Rust program compiles successfully | PASS | "Builds / Offline build" (v0.2.4); graphics build (v0.2.5); "Cargo.toml / graphics" (v0.2.10) |
| AC-04 | Run | A program executes locally | PASS | Terminal run (v0.2.4); "Graphics / Triangle renders" (v0.2.5) |
| AC-05 | Output | `stdout` and `stderr` are displayed | PASS | "Editor / stdin forwarding" (v0.2.4); "Terminal / Panic status/order" (v0.2.10, merged write order) |
| AC-06 | Errors | Compiler diagnostics are displayed | PASS | "Logs / Structured diagnostics + tap-to-span" (v0.2.4); "Files / diagnostic opens its file" (v0.2.9) |
| AC-07 | Stop | A running process can be stopped | PASS | "Terminal / Stop a loop{}" (v0.2.10); "Graphics / loop{} waits for Stop" (v0.2.10) |
| AC-08 | wgpu | A wgpu program initializes successfully | PASS | "Graphics / Triangle renders/animates" (v0.2.5, arm64-v8a) |
| AC-09 | Rendering | A triangle can be rendered on screen | PASS | "Graphics / Triangle renders/animates" (v0.2.5, arm64-v8a) |
| AC-10 | Stability | A program failure does not crash the main application | PASS | "Graphics / panic" (v0.2.5), "abort" (v0.2.5), "stack overflow" (v0.2.10); "Terminal / panic" (v0.2.10); "3.2 / 2.1–2.5 Long-session / low-memory recovery" (v0.2.11) |

**v0.2.11 status (device-verified 2026-12-20):** these are implemented and device-verified,
with evidence in `docs/device-test-matrix.md`:

- **Open Project (import as copy):** "v0.2.11 / Import project (SAF copy; validation; type
  detection)" row.
- **Recent Projects:** "v0.2.11 / Recent Projects (+ rename/delete sync)" row.
- **CPU/RAM monitoring:** "v0.2.11 / Settings CPU/RAM (main + `:gfx` PSS, main CPU)" row;
  "Performance 3.6 / Main-process PSS / idle CPU" row (within target, value not recorded).
- **Memory-pressure handling:** "v0.2.11 / `onTrimMemory` (memo/log trim only)" row
  (no-regression check; the trim itself is not observable).
- **Stability / long-session / low-memory recovery:** "3.2 / 2.1–2.5" rows (all PASS).

All evidence is from the physical **arm64-v8a, Android 12** device (release APK). The formal
performance benchmark (3.1–3.5, 3.7) is **PENDING** (on hold, not cancelled). **x86_64
device behavior is NOT TESTED by decision** (emulator/CI only).

---

## 10.1 Local AI Agent over MCP (phases M1–M6)

Rusty exposes a loopback-only MCP server as an opt-in foreground service (Settings → AI
access (MCP)). It uses HTTP on `127.0.0.1` (default port 8765, configurable 1024–65535,
busy-port fallback/reselection) with a 256-bit Bearer token stored app-privately and never
included in reports/logs; token rotation and setup-command copy are supported. The
verified client is OpenCode 2.5.1 in the Acode Alpine terminal; client setup and example
config are documented in `docs/mcp-client-setup.md` (Termux/other local clients use the
same env/file-token and example config).

Capabilities (all files on disk are the source of truth; no editor buffer access):
- **M1 transport/auth/status:** legacy `initialize` + `Mcp-Session-Id`, JSON-only HTTP,
  loopback-only, session/auth/non-2xx logging, in-app MCP status + Copy report, 10-minute
  background/screen-off survival on the test device.
- **M2 projects/files/UI safety:** project + editable-file tools (path-escape/symlink/
  1 MiB/UTF-8 protections), atomic writes, editor disk reload (AI wins), Save/Run split,
  unsaved marker, AI-active indicator, non-blocking UI updates.
- **M3 build/run/analyzer/diagnostics:** async jobs (`build`, `run`, `stop`, `get_logs`,
  `add_dependency`, `clear_build_cache`, `warm_up`), AI-priority takeover of a user job
  with non-blocking notice, diagnostics/cache/toolchain/settings/exits tools, rust-analyzer
  `get_diagnostics`/`complete`/`goto_definition` with bundled analyzer + rust-src.
- **M4 headless graphics:** `screenshot_graphics` (PNG image content + metadata, saved in
  `Download/Rusty/screenshots/`), `get_frame_stats` (fixed equal window + start-to-start
  frame intervals), `get_gfx_status`; ImageReader surface in isolated `:gfxshot` process;
  4 MP/8 MiB/size caps; light-triangle concurrency with visible `:gfx` verified on arm64
  (heavier workloads may hit `gfx_busy`/clean device-loss).
- **M5 benchmarks:** `list_benchmarks`, `run_benchmark`, `get_benchmark_result` for 3.1–
  3.7 (3.1 assisted cold start; 3.2/3.3 heavy cold builds; 3.4/3.5 warm builds; 3.6
  visible main PSS/CPU; 3.7 headless `:gfxshot` PSS); device context, raw samples/units,
  `clean`/`cleanFailed` idle criteria, 40% spread variance threshold, cancellable jobs;
  every result is labeled `mode: headless|visible` and modes are never compared.
- **M6 hardening (APPROVED on v0.3.9-m6):** Settings port field + Apply port, Rotate token
  (auto-copied + visible setup command at top of AI access), MCP status screen with
  Sessions + Session log + Copy report, 30–60 min soak (approved run: 30 min, 120 cycles,
  767 calls, 0 errors), low-memory trim scenario, full 33-tool matrix, actionable error
  codes/messages/hints (`docs/mcp/error-catalog.md`), stale-token fail-fast preflight, and
  client setup docs.

Knowledge/limits: heavy graphics concurrency verified only for the light triangle;
headless vs visible performance are distinct measures; real kernel OOM not forced (safe
trim callback used); session log is in-memory bounded; token rotation requires pasting
the setup command in the client environment; x86_64 physical device and Android 9–11/13+
are NOT TESTED; legacy MCP protocol only. Full known-limitations and device matrix are in
`docs/device-test-mcp-m6.md`.

---

## 11. Out of Scope

The following features are not MVP priorities:

- Online code execution.
- Cloud compilation.
- Multiplayer coding.
- In-app AI code assistant / hosted model (the local MCP tool server for external local agents is delivered separately; no cloud or built-in model).
- Full-featured IDE capabilities.
- Advanced debugger.
- Full Rust language-server support.
- Support for every Rust compilation target.
- GPU simulation.
- Built-in Android emulator.

These features may be considered after the two primary runner modes work reliably.

---

## 12. Success Metrics

Rusty's success will be evaluated through:

1. Successful execution of a basic Rust project.
2. Successful execution of a Cargo project with dependencies.
3. Successful wgpu rendering.
4. Application stability during compilation and rendering.
5. RAM and storage consumption.
6. Ease of creating and running a new project.

**v0.2.11:** the numeric targets in §8 are **proposed baselines for this device, benchmark
PENDING** (on hold, not cancelled); the 3-run procedure is `docs/device-test-v0.2.11.md`
§3. Only the 3.6 main-process PSS/idle CPU check passed: **within target, value not
recorded**. Formal targets are post-MVP; no other measurements are on record.

---

## 13. Product Direction

Recommended development order:

**Rust Runner → Cargo Support → wgpu Integration → Graphics Runner → Editor Improvements**

Do not prioritize complex editor features before standard Rust execution and wgpu rendering are working.

> **Rusty is not just a code editor. It is a local Rust execution environment for Android.**

---

**End of document — Rusty PRD v1.2**
