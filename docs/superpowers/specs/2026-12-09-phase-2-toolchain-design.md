# Rusty — Phase 2: On-Device Rust Toolchain (Design & Decision Record)

**Date:** 2026-12-09
**Status:** Approach chosen by owner ("investigate, compare, then implement")
**Depends on:** `2026-12-09-rusty-architecture-design.md` (Phase 0–1, verified)

## 1. Goal

Make Rusty compile **arbitrary user-provided Rust** on the Android device and run
the result through the existing Rusty runtime (separate process, `dlopen` of the
produced `cdylib`, stdout/stderr/exit/Stop). Fully local; no cloud compilation or
execution. Ordinary runner first; wgpu stays out of scope.

## 2. What is already verified (Phase 0–1)

- A compiled `.so` (cdylib) with the Rusty ABI runs via the native host.
- `dlopen` from app-private `filesDir` **works** (writable and read-only), and
  `exec` from `filesDir` is **blocked** (`EACCES`). So: load from `filesDir`, never
  exec from `filesDir`.
- A bundled binary in `nativeLibraryDir` (`lib/`) is directly executable.

Phase 2 must respect these facts.

## 3. The hard problem

The Rust project ships **no Android-host toolchain** through `rustup`
(`rustup target add aarch64-linux-android` gives the *target* std, not a compiler
that runs *on* Android). Compiling on the device therefore needs a `rustc`/`cargo`
built for a **bionic** host, plus an Android-native linker, plus the NDK sysroot.
Everything must run from `filesDir` (via the system linker) or `nativeLibraryDir`.

## 4. Approaches compared

Sizes are the live Termux package sizes (2026-12-09), aarch64 unless noted.

| Approach | Size | Licensing | Compatibility / effort | Maintenance |
|---|---|---|---|---|
| **A. Repackage the Termux Android-native toolchain** (`rust` + `rust-std-*-linux-android` + Android-native `clang`/`lld`/`libllvm`/`libc++` + `ndk-sysroot`) | `rust` 128–134 MB, `clang` ~31–33 MB, `libllvm` ~31–34 MB, `lld` ~3 MB, `libc++` ~0.4 MB, `compiler-rt` ~3 MB, `openssl` 2.5 MB, `zlib` 0.06 MB ⇒ **~200 MB compressed, ~0.5–1 GB installed** | Rust MIT/Apache-2.0; LLVM/clang/lld/compiler-rt Apache-2.0 **with LLVM exception**; libc++ Apache-2.0 w/ exception; openssl Apache-2.0; zlib zlib; libxml2 MIT — all permissive for **binary redistribution with attribution**. Avoid `binutils` (GPLv3). | Already built for `aarch64-linux-android`/`x86_64-linux-android`; runs on device. Needs prefix relocation + a run-from-`filesDir` strategy. **Recommended.** | Pin one Rust version; Termux keeps it current; we repackage in CI on demand. |
| **B. Build `rustc` for `aarch64-linux-android` ourselves in CI** (`x.py`) | N/A | Ran | Multi-hour builds, bootstrap complexity, brittle. | High. |
| **C. Reuse the user's Termux install** | 0 | Ran | Impossible: app-private storage is sandboxed; cross-app access needs root. | n/a |
| **D. Cloud compilation / execution** | n/a | n/a | Forbidden by requirements. | n/a |

**Decision: Approach A.** B is too costly to own; C is technically impossible
without changing the security model; D is disallowed.

## 5. How the toolchain runs (mechanism)

Reusing the Phase-0–1 facts:

1. **Toolchain location:** extracted under `filesDir/rusty/toolchain/<version>/<abi>/`
   with a preserved `bin/`, `lib/`, `lib/rustlib/...` layout.
2. **Running the compiler:** `rustc` and `cargo` live in `filesDir`, which is
   **not** directly executable, so they are launched through the system linker:
   `/system/bin/linker64 <abs-path> <args>` (verified allowed).
   - `LD_LIBRARY_PATH=<prefix>/lib` supplies `libLLVM.so`, `libc++_shared.so`.
   - `--sysroot=<prefix>` is passed to `rustc` so it finds std regardless of the
     compiled-in default prefix (Termux bakes in `/data/data/com.termux/files/usr`).
3. **Child processes (the exec problem).** `cargo` spawns `rustc`, and `rustc`
   spawns the linker; both are in `filesDir` and cannot be `exec`ed directly.
   Instead of an `LD_PRELOAD` exec shim, we ship tiny **wrapper launchers in
   `nativeLibraryDir`** (directly executable, like `librusty_runtime.so`):
   - `librusty_rustc.so` → `execve(/system/bin/linker64, [<prefix>/bin/rustc, …])`.
   - `librusty_linker.so` → `execve(/system/bin/linker64, [<prefix>/bin/clang, …, -fuse-ld=<nativeLibraryDir>/liblld.so, --target=…, --sysroot=<ndk-sysroot>])`.
   Cargo is told `RUSTC=<nativeLibraryDir>/librusty_rustc.so`; rustc is told
   `-C linker=<nativeLibraryDir>/librusty_linker.so`. `clang` then execs `lld` from
   `nativeLibraryDir` (directly executable), so the whole chain needs no shim.
4. **Proc-macros:** rustc compiles them to `cdylib` and `dlopen`s them from the
   target dir (`filesDir`) — already verified to work.
5. **Output:** the user crate is built as `cdylib` for `aarch64-linux-android` with
   the generated `rusty_wrapper!` entry, then run by the existing host.

### Initial limitation (documented, not hidden)

Crates with **build scripts** or **C dependencies** spawn arbitrary executables
from `filesDir`, which is blocked. Phase 2 initially supports dependency-free and
pure-Rust crates; build scripts and `-sys` crates are a documented follow-up (an
`LD_PRELOAD` exec shim, `termux-exec`-style, is the known general solution).

## 6. Distribution

- **CI `toolchain-release.yml` (manual):** downloads the pinned Termux `.deb`s for
  an ABI, extracts them, relocates the prefix, writes a `manifest.json` (file list,
  sha256 each), and produces `rusty-toolchain-<abi>-<version>.zip` + a top-level
  `sha256`. Uploaded as a workflow artifact (and, later, a GitHub Release asset).
- **App `ToolchainManager`:** downloads the zip (F-Droid/GitHub Releases URL),
  verifies the sha256, extracts into `filesDir/rusty/toolchain/<version>/<abi>/`,
  and reports installed size/version. Network is only used to fetch the toolchain;
  all compilation stays local.

## 7. Storage / performance

- Installed toolchain ~0.5–1 GB per ABI; the APK stays small (only the host + tiny
  wrappers). Users can delete the toolchain to reclaim space.
- Compilation is done in the on-device `target/` cache; incremental builds reuse it.
- Compilation runs off the UI thread (coroutine on `Dispatchers.IO`) and the
  spawned processes are killable via the existing Stop path.
- Low-end device guidance: one compile at a time, `CARGO_BUILD_JOBS=1` option,
  surface phase + diagnostics incrementally.

## 8. Diagnostics

`cargo build --message-format=json` is parsed: `compiler-message` spans
(file/line/column/message/level) into a diagnostics list; non-JSON lines go to the
output panel. rustc `error[E…]` codes and notes are preserved. Linker errors and
missing-toolchain/network errors are reported with actionable messages.

## 9. Testing (Android emulator, x86_64, API 35)

Using the **x86_64** Termux toolchain so it runs on the emulator:

- compile a trivial program, run it, assert stdout + exit 0;
- compile a program with a deliberate error, assert a diagnostic is produced and no
  `.so` is emitted;
- run a long program and assert **Stop** terminates it;
- **Do not** claim `arm64-v8a` device support from emulator results; physical ARM64
  remains a separate milestone.

## 10. Explicit non-goals

- wgpu (later phase).
- Build scripts / C dependencies (documented limitation).
- Cross-targeting anything other than `aarch64-linux-android` (device) and
  `x86_64-linux-android` (emulator test).
- Cloud compilation/execution.

## 11. Implementation status (2026-12-09)

**Verified**
- `tools/toolchain/make_bundle.py` + `android-ci` `toolchain-bundle` job produce
  installable bundles for both ABIs (`bin/rustc`, `bin/cargo`, `bin/clang`,
  `bin/ld.lld`, `rusty-manifest.json`; 465–467 MB zipped). Symlinks (e.g.
  `clang→clang-21`, `ld.lld→lld`) are dereferenced into real files for the zip.
- Wrapper launchers build for Android and are packaged in the APK
  (`librusty_rustc.so`, `librusty_linker.so`, 360 KB each); their argv construction
  has 4 passing unit tests.
- `ToolchainManager` (atomic install, sha256 verify, zip-slip guard),
  `DiagnosticParser` (cargo JSON → diagnostics), and `Builder` (cargo invocation +
  environment, wrapper wiring, `.so` discovery) pass JVM unit tests.

**Not yet verified (the remaining Phase-2 proof)**
- A real on-device `compile → .so → run` cycle. Requires staging a ~465 MB bundle
  (~1.5 GB installed) onto the emulator (planned: local HTTP via `10.0.2.2` or
  `adb` staging) and confirming `rustc` runs from the relocated prefix through
  `/system/bin/linker64`, plus resolving the emulator storage budget.
- Physical `arm64-v8a` device support (emulator results are not evidence for it).
