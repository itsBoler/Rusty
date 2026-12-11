# User-Authored wgpu Programs Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Let a user create a graphics project, write a wgpu program using the `rusty` SDK, build it on-device, and render it in the `GraphicsActivity` viewport.

**Architecture:** Ship a flattened copy of the SDK crates (`rusty`, `rusty-wrapper`, `rusty-abi`) inside the on-device toolchain bundle at `<prefix>/sdk/`. A new **Graphics project type** generates a `cdylib` whose `Cargo.toml` path-depends on that SDK (with the `wgpu` feature) and whose `lib.rs` uses `rusty_graphics_program!`. Building reuses `Builder`; running launches `GraphicsActivity` with the produced `.so`. wgpu compiles on-device once (shared `CARGO_TARGET_DIR` amortises later builds).

**Tech Stack:** Kotlin/Compose, Rust (`rusty` SDK, wgpu 0.20), Python (`make_bundle.py`), Gradle/CI.

**Spec:** `docs/superpowers/specs/2026-12-11-user-wgpu-programs-design.md`

## Global Constraints

- On-device compile only; no cloud. Target `aarch64-linux-android`; never lower `targetSdk`.
- No local Android SDK/Gradle: automated verification is CI-only; behaviour confirmed on the user's physical ARM64 device.
- Keep the terminal runner and its project format unchanged.
- The toolchain bundle must remain installable and pass the Phase-2.5 emulator set.

## Review Focus

1. Toolchain installed at the Phase-2.5 validation path still works after the SDK is added.
2. A graphics project whose toolchain is not installed: clear message, no crash.
3. wgpu fetch fails (no network): surfaced as a compile error, no crash.
4. Very long first build: UI stays responsive; Stop/cancel is possible.
5. `.so` loaded from `filesDir`: dlopen succeeds; no path assumptions break.

---

### Task 1: Ship the SDK inside the toolchain bundle

**Files:** Modify `tools/toolchain/make_bundle.py`.

**Interfaces:**
- Produces: `<prefix>/sdk/{rusty,rusty-wrapper,rusty-abi}/{Cargo.toml,src/**}` with flattened (non-`workspace`) manifests.

- [ ] **Step 1:** After the prefix sanity check, copy the three crate `src/` trees from `rust/crates/<name>` into `<prefix>/sdk/<name>/src`, writing explicit `Cargo.toml`s (name, `version = "0.1.0"`, `edition = "2021"`, path deps between them; `rusty` keeps `wgpu`/`pollster` optional deps and the `wgpu` feature).
- [ ] **Step 2:** Extend the CI `Inspect bundle` step to assert `sdk/rusty/Cargo.toml`, `sdk/rusty-wrapper/src/lib.rs`, `sdk/rusty-abi/src/lib.rs` exist.
- [ ] **Step 3: CI green** (toolchain-bundle jobs + Phase-2.5 emulator set).

### Task 2: Graphics project type

**Files:** Modify `app/src/main/java/org/rusty/app/projects/ProjectManager.kt`; Test `.../projects/ProjectManagerTest.kt`.

**Interfaces:**
- Produces: `ProjectManager.create(name: String, graphics: Boolean = false, sdkDir: File? = null): Project`; a generated graphics `Cargo.toml` path-depending on `sdkDir`; a generated `src/lib.rs` = `rusty_wrapper::rusty_graphics_program!("main.rs");`; a default `src/main.rs` wgpu triangle program.

- [ ] **Step 1: Failing tests** — creating a graphics project writes a `Cargo.toml` containing `features = ["wgpu"]` and the `sdkDir` path, a `lib.rs` containing `rusty_graphics_program!`, and a `main.rs` containing `run_wgpu`.
- [ ] **Step 2: Implement** the graphics branch of `create` (keep the terminal branch unchanged).
- [ ] **Step 3: CI green.**

### Task 3: Build + launch the graphics project

**Files:** Modify `.../projects/ProjectRunnerController.kt`, `.../ui/ProjectsScreen.kt` (or `EditorScreen`).

**Interfaces:**
- Produces: `ProjectRunnerController.runGraphics(project, context)` building the cdylib and starting `GraphicsActivity` with `EXTRA_PROGRAM = <so path>`.

- [ ] **Step 1:** Add a `runGraphics` that builds via `Builder` (same `BuildEnvironment`), and on success `startActivity(Intent(context, GraphicsActivity::class.java).putExtra(EXTRA_PROGRAM, so.path))`; surface compile diagnostics on failure.
- [ ] **Step 2:** In the UI, for graphics projects replace **Save & Run** with **Save & Run (graphics)**; add project-creation affordance for graphics.
- [ ] **Step 3: CI green.**

### Task 4: Docs + device spike

- [ ] Update `PRD.md` and ledgers; then give the user the APK with a graphics project and ask them to **measure the first build time/storage** and confirm the triangle renders. Decide B-fallback only if unacceptable.
