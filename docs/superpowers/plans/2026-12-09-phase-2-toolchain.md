# Phase 2 — On-Device Rust Toolchain Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (or subagent-driven-development) to implement task-by-task. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Compile arbitrary user Rust on the Android device and run it through the existing Rusty runtime, fully local.

**Architecture:** A CI workflow repackages the pinned Termux Android-native Rust toolchain into a signed zip; the app downloads, verifies, and extracts it into `filesDir`; compilation runs `rustc`/`cargo` from `filesDir` through `/system/bin/linker64`, with tiny `nativeLibraryDir` wrapper launchers resolving child-process execution; the produced `cdylib` runs through the Phase-1 host.

**Tech Stack:** Rust, Kotlin/Compose, Gradle/AGP, GitHub Actions, Termux packages, NDK sysroot.

**Spec:** `docs/superpowers/specs/2026-12-09-phase-2-toolchain-design.md`

## Global Constraints

- Toolchain lives under `filesDir/rusty/toolchain/<rustVersion>/<abi>/`; never `exec` from `filesDir` (use `/system/bin/linker64`).
- Wrapper launchers ship in `jniLibs/<abi>/` and are executed from `nativeLibraryDir`.
- Pinned Rust version must match across the app and the released bundle (single constant).
- Never lower `targetSdk`. Only `INTERNET` permission for downloading the toolchain.
- Emulator tests use the `x86_64` toolchain; do not claim `arm64-v8a` device support.
- Compilation must not run on the main thread; the compile process must be killable (Stop).
- Preserve the verified Phase-1 ABI/runtime.

## Review Focus
1. Compiler produces a non-zero exit with diagnostics → app shows errors, does not crash (Task 5).
2. Toolchain zip corrupt / sha mismatch / partial download → clear error, no partial install (Task 3).
3. Compile of a syntactically invalid program → `cargo build --message-format=json` still parsed; no `.so` (Task 5).
4. Stop during compilation → process tree terminated, no orphaned `rustc` (Task 6).
5. Missing toolchain on first Run → actionable "install toolchain" message, not a crash (Task 4).

---

### Task 1: Toolchain release workflow

**Files:** Create `.github/workflows/toolchain-release.yml`, `tools/toolchain/make-bundle.sh`.
**Produces:** artifact `rusty-toolchain-<abi>` containing `rusty-toolchain-<abi>-<ver>.zip` + `sha256`.
- [ ] Script downloads pinned Termux `.deb`s for `$ABI` (rust, rust-std-<triple>, libc++, libllvm, lld, clang, zlib, libffi, libxml2, ncurses, libedit, openssl, zstd, libandroid-execinfo, ndk-sysroot), extracts `data.tar.xz`, lays out `<prefix>/`, rewrites absolute Termux prefix strings in text files, then zips + sha256.
- [ ] Manual workflow runs it for `x86_64` and `aarch64`; uploads artifacts. Verify locally (CI) that `bin/rustc` exists and `readelf` shows no unresolved Termux-prefix RPATH (record evidence).
- [ ] Commit.

### Task 2: Wrapper launchers (`librusty_rustc.so`, `librusty_linker.so`)

**Files:** Create `rust/crates/rusty-launcher/{Cargo.toml,src/main.rs,src/link.rs}`; add to workspace; CI builds for target ABI into `jniLibs`.
**Produces:** two executables that `execve("/system/bin/linker64", [$PREFIX/bin/{rustc,clang}, …])`, reading `$PREFIX` from `RUSTY_TOOLCHAIN_PREFIX`; the linker variant appends `--target=<triple>` `--sysroot=<ndk-sysroot>` `-fuse-ld=<nativeLibraryDir>/liblld.so`.
- [ ] Unit tests: argv construction for both modes (pure function `build_exec_argv`).
- [ ] Commit.

### Task 3: App toolchain manager

**Files:** Create `app/.../toolchain/{ToolchainManager.kt,ToolchainManifest.kt}` + unit tests.
**Produces:** `install(zip, sha256)` verifying checksum, extracting atomically into `filesDir/rusty/toolchain/<ver>/<abi>/`, and returning `InstalledToolchain(prefix, abi, version, sizeBytes)`; `isInstalled()`, `uninstall()`.
- [ ] Unit tests (JVM, temp dirs): valid zip installs; sha mismatch rejects; corrupt zip rejects and leaves no partial dir.
- [ ] Commit.

### Task 4: Build service (compile a user project)

**Files:** Create `app/.../build/{Builder.kt,Diagnostic.kt,DiagnosticParser.kt}` + unit tests.
**Produces:** `Builder.compile(crateDir: File, toolchain: InstalledToolchain): BuildResult` launching `cargo build --message-format=json --target <triple>` via the linker-64 path with `RUSTC`/`CARGO_TARGET_*_LINKER` wrappers, parsing diagnostics, returning the produced `.so` path or errors.
- [ ] `DiagnosticParser` unit tests on captured cargo JSON (success + `E0308` error).
- [ ] Commit.

### Task 5: Diagnostics + UI

**Files:** Modify `HomeScreen.kt`, add `DiagnosticsView.kt`, wire `ExecutionController` to compile-then-run.
- [ ] Unit test: diagnostics list renders. Instrumented: compile error shows message.
- [ ] Commit.

### Task 6: Instrumented on-device tests (emulator, x86_64)

**Files:** Create `app/src/androidTest/.../OnDeviceCompileTest.kt`.
**Tests:** (a) compile+run trivial program → stdout + exit 0; (b) compile error → diagnostic, no `.so`; (c) long build → Stop kills it.
- [ ] CI installs the x86_64 toolchain bundle onto the emulator (`adb push` into `filesDir` via `run-as`), runs tests, uploads logs/screenshots.
- [ ] Commit.

### Task 7: Docs + verification

- [ ] Update `PRD.md`, `workflow.md`, design docs with verified vs assumed; report run links.
- [ ] Commit.

## Self-review
- Spec coverage: Tasks 1→§6, 2→§5.3, 3→§6, 4–5→§8, 6→§9, 7→§10.
- Risk: Task 1/2 mechanism (linker-64 + nativeLibraryDir wrappers) is the crux; if a child exec is still blocked, fall back to an `LD_PRELOAD` exec shim (documented in §5).
