# Rusty — Product Requirements Document (PRD)

**Version:** 1.1  
**Status:** Implemented MVP — device-verified through v0.2.10 (arm64-v8a, Android 12). See §9 and `docs/device-test-matrix.md` for the per-feature status; unverified items are marked NOT TESTED.  
**Last updated:** 2026-12-19  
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

**Resolution (2026-12-09):** Rusty owns the `ANativeWindow` (from a `SurfaceView`).
The compiled program is loaded as a shared library (`cdylib`) into Rusty's process
and receives the window through a Rusty-provided API; wgpu creates its surface from
that window handle. Surface create/resize/destroy and activity pause/resume are
forwarded to the program. A standalone executable cannot own an on-screen surface,
so this integration is mandatory.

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

- Project list.
- New Project.
- Open Project.
- Recent Projects.
- Settings.

### 5.2 Editor Screen

Primary elements:

- Code editor.
- File explorer.
- Run button.
- Stop button.
- Execution-mode selector.
- Output panel.

### 5.3 Execution Modes

| Mode | Purpose |
|---|---|
| Rust | Run terminal-based Rust programs |
| Rust + wgpu | Run GPU-rendered Rust programs |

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

### G. Confirmed Architecture Decisions (2026-12-09)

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
- **Graphics:** Rusty owns the `ANativeWindow`; the user `cdylib` is `dlopen`ed into
  the app process and renders through wgpu into Rusty's viewport, driven by the
  Android lifecycle. Graphics code is **not** isolated.
- **ABI scope:** user code targets `arm64-v8a` only; `x86_64` is built solely for
  emulator testing.

**Verification status (2026-12-09, updated):** verified on the `x86_64` API 35
emulator: a bundled Rust program executes inside the app (host `dlopen`s the
`.so`, stdout reaches the UI, exit code 0); Stop terminates it without crashing
the app; `MainActivity` launches and renders; and a compiler-produced `.so` can be
`dlopen`ed from app-private `filesDir` (writable and read-only), while `exec` from
`filesDir` fails with `EACCES` (W^X). Still unverified: on-device compilation (no
toolchain yet — the app runs a **prebuilt bundled** program, not arbitrary user
code), `arm64-v8a` physical-device behavior, and wgpu rendering (not implemented).
See `docs/specs/2026-12-09-rusty-architecture-design.md` §6.1.

**Phase 2 status (2026-12-09, verified on emulator):** on-device compilation is
**proven end-to-end on the x86_64 API-35 emulator** — the app installs an
Android-native Rust toolchain into `filesDir` (sha256-verified), compiles a user
`cdylib` with `rustc`/`cargo`, links with `clang`+`ld.lld`, and runs it through the
existing Rusty runtime (`Hello from on-device Rusty!` / `Result: 30`, exit 0).
Measured: bundle 487 MB, extracted 1.52 GB, install 15 s. **Not verified:** physical
`arm64-v8a` execution (emulator is x86_64), crates with build scripts / C
dependencies, and wgpu. See
`docs/specs/2026-12-09-phase-2-toolchain-design.md` §11.

**Phase 2.5 status (2026-12-10, VERIFIED on a physical ARM64 device):** validated
end-to-end on a real `arm64-v8a` device running **Android 12 (SDK 31)** using the
in-app self-test (no PC/ADB): toolchain install + SHA-256 verification, on-device
`rustc`/`cargo` compile, `clang`+`ld.lld` link, `dlopen` load, execution
(`exit 0`, output `Hello from on-device Rusty!` / `Result: 30`), and **Stop**
(`stopped -> Finished(exitCode=143)`). Observed: compile ~1.2–2.6 s, app PSS ~70 MB,
bundle 472,812,298 B. The x86_64 emulator end-to-end test remains a permanent CI
regression. See `docs/phase-2.5-arm64-validation.md`.

**Phase 3/4 status (2026-12-10, VERIFIED on a physical ARM64 device):** the graphics
execution host is implemented — a `SurfaceView` surface becomes an `ANativeWindow`,
`librusty_graphics.so` `dlopen`s a user graphics `cdylib`, runs it, and forwards
resize/pause/resume/destroy (emulator-verified via `GraphicsHostTest`). wgpu bring-up
(instance → adapter → device/queue → surface, Vulkan + GLES) renders an animated
triangle on a **real arm64-v8a device**, and the viewport's **Run/Stop/Restart** and
**resize (rotation)** work on-device. wgpu cannot run on the CI emulator
(SwiftShader/headless; test skipped), so rendering is validated on a device. The app
exposes this via the **Rust + wgpu** mode / “Developer: wgpu demo (triangle)”.

**Project layer (2026-12-10, VERIFIED on device):** users can **create/open/save**
Cargo projects, edit `src/main.rs`, and **Save & Run** compiles the project on-device
with the installed toolchain and runs it through the runtime (compiler diagnostics on
failure). Verified by the device test `ProjectRunTest` (`OK (12 tests)`). The editor
has Rust **syntax highlighting**, **auto-indent**, a **line-number gutter**, a cursor
**Ln/Col** indicator, and a tap-to-insert **completion bar** (all **verified on device**),
and adds as-you-type **word autocomplete** (implemented and CI-green; on-device
confirmation pending); the code field scrolls without soft-wrapping so the gutter stays
aligned. The runner reuses the toolchain installed by the Phase-2.5
validation, so no second download is needed. A fresh **release** install provisions the
toolchain automatically (resumable download with progress, verified against a SHA-256
embedded in the app; **verified on device**). The terminal runner also accepts a line of
**standard input** and forwards it to the running program (implemented and CI-green;
on-device confirmation pending). Graphics supports **user-authored wgpu programs**: a
**Graphics project** is built on-device with `cargo` (fetching `wgpu` from crates.io,
with the SDK vendored alongside the toolchain) and rendered in the viewport — **verified
on a physical ARM64 device** (the first build compiles wgpu from source and is slow;
later builds are incremental). This needs `targetSdk 28` (see §3.1) so cargo can run
crate `build.rs` scripts.

---

## 7. Security and Stability

Because Rusty executes user-provided code, process isolation and failure handling are important requirements.

- User programs must not automatically receive unrestricted access to application data.
- Rust code must not be assumed safe merely because it is compiled.
- User program execution should be separated from the main application process where technically feasible.
- Stuck processes must be stoppable.
- Compilation or program failures must not crash the Rusty UI.
- CPU, RAM, and storage usage should be monitored.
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

- Keep the UI responsive during compilation.
- Do not block the main UI thread with build operations.
- Stream terminal output incrementally.
- Allow running processes to be stopped.
- Use build caching to reduce unnecessary recompilation.
- Avoid loading the entire toolchain into RAM when it is not needed.
- Avoid continuous rendering while the application is inactive.
- Handle memory pressure gracefully.

Final performance targets must be established through testing on physical Android devices.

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
- [ ] Stability testing (3.2: long-session/low-memory recovery remains).
- [ ] Performance optimization.

**Status (2026-12-19, verified on a physical ARM64 device, v0.2.10):** Phases 1–4 are
complete, plus 2.4 (file explorer, multi-file projects, `Cargo.toml` editing with the
canonical dependency lock preserved), 3.1 (graphics process isolation), 3.3 (Settings) and
the 3.2 device test matrix (`docs/device-test-matrix.md`). Stdin, duration, autocomplete,
update-keeps-cache, terminal panic UX, friendly SIGSEGV, foreground builds and
background-kill labels are device-verified; adding a dependency to a graphics project now
keeps the shared wgpu cache (compiled=1, fresh=60). **Still NOT TESTED:** long-session /
low-memory recovery; x86_64 device behavior by decision (emulator-only).

---

## 10. Acceptance Criteria

The Rusty MVP is considered successful when the following criteria are met:

| ID | Requirement | Expected result |
|---|---|---|
| AC-01 | Create project | A Cargo project can be created |
| AC-02 | Edit code | Rust files can be edited and saved |
| AC-03 | Compile | A Rust program compiles successfully |
| AC-04 | Run | A program executes locally |
| AC-05 | Output | `stdout` and `stderr` are displayed |
| AC-06 | Errors | Compiler diagnostics are displayed |
| AC-07 | Stop | A running process can be stopped |
| AC-08 | wgpu | A wgpu program initializes successfully |
| AC-09 | Rendering | A triangle can be rendered on screen |
| AC-10 | Stability | A program failure does not crash the main application |

---

## 11. Out of Scope

The following features are not MVP priorities:

- Online code execution.
- Cloud compilation.
- Multiplayer coding.
- AI code assistant.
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

---

## 13. Product Direction

Recommended development order:

**Rust Runner → Cargo Support → wgpu Integration → Graphics Runner → Editor Improvements**

Do not prioritize complex editor features before standard Rust execution and wgpu rendering are working.

> **Rusty is not just a code editor. It is a local Rust execution environment for Android.**

---

**End of document — Rusty PRD v1.0**
