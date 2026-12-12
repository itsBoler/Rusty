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

### VERIFIED end-to-end on the Android emulator (run 48342799288)

`OnDeviceCompileTest` (x86_64, API 35) passes with the existing Rusty runtime:

1. Toolchain downloaded over HTTP from the CI host (`10.0.2.2:8765`), **sha256 verified**, extracted into app-private `filesDir`.
2. `cargo`/`rustc` run **on-device** (from `filesDir` via `/system/bin/linker64` + wrapper
   launchers), compiling a user `cdylib` for the device ABI.
3. `clang` (driver) + `ld.lld -flavor gnu` link the `.so`.
4. The `.so` is `dlopen`ed by `rusty_runtime` and executed; stdout captured; exit code 0.
5. Compile-error path yields a real `E0308` diagnostic and no library.

Measured (x86_64 emulator, 4 cores, 6 GB disk image):

| Metric | Value |
|---|---|
| Bundle download | 69.8 s / 487 MB |
| Install (extract) | 15.3 s |
| Extracted size | **1,524,569,265 B ≈ 1.52 GB** |
| Free storage after install | 3.36 GB of 6.23 GB |
| Compile (hello cdylib) | 0.40 s (cargo + rustc + link) |
| App process PSS | ~58 MB (compiler child peak not sampled) |
| Runtime heap max | 192 MB |
| Executed output | `Hello from on-device Rusty!` / `Result: 30`, exit 0 |

### Exact dependency requirements (measured/inspected)

- **`rust`** (rustc + cargo + rustdoc) **dynamically links `libLLVM`** (its package
  `Depends: libllvm (<22)`), so **libLLVM is mandatory at runtime**; plus
  `libc++`, `libffi`, `libxml2`, `ncurses`, `zlib` (libLLVM deps), `openssl`,
  `libandroid-execinfo`, `rust-std-<target>`.
- **`ndk-sysroot`** provides the crt objects (`crtbegin_so.o`, `crtend_so.o`),
  `libunwind.a`, libc stubs and headers — installed **directly under
  `<prefix>/lib` and `<prefix>/include`** (the bundle has **no `sysroot/` dir**;
  confirmed by inspecting `ndk-sysroot_30_x86_64.deb`).
- **`clang`** is the on-device linker driver; **the NDK's clang cannot replace it**
  because the NDK ships x86_64 *host* tools that do not run on Android.
- **`lld`** is used by clang (`--ld-path`) to link.

### Realistic minimum installation size

- Full working bundle: **~465 MB compressed / ~1.52 GB extracted** (measured).
- Removable without breaking a pure-Rust compiler: `share/` docs+man (keep the
  `LICENSE`/`NOTICE` files for redistribution), `include/` (C headers — only needed
  for C-dependency crates), `libexec/`, `etc/` non-essential config. Estimated
  **~1.2–1.4 GB** after trimming; this must be validated, not assumed.
- A potentially larger cut: replace `clang` + `lld` with the **bundled `rust-lld`**
  (`-C linker-flavor=lld`), which would remove the clang/libcompiler-rt payload.
  This is a candidate, **not yet proven**, and must not replace the working full
  bundle until it links a real crate.

### Proposed installation strategy (low-storage devices)

- **Download on demand** (never bundle in the APK; APK stays ~7 MB).
- **Pre-flight free-space check** (need ≥ ~1.7 GB free) with a clear failure message.
- Extract atomically into `filesDir`, then **delete the zip** (already done).
- Provide **uninstall**; show installed size/version.
- Offer a trimmed **"core" profile** (no headers/docs) for pure-Rust use; keep the
  full bundle as the reference until the trimmed profile is proven.
- Optional higher-ratio compression (zstd) with a bundled extractor to cut the
  download (~465 → ~350 MB), at the cost of an extra native decoder.

### Not verified

- Physical `arm64-v8a` device execution (emulator is x86_64; not evidence for ARM64).
- Crates with **build scripts / C dependencies** (they `exec` arbitrary files from
  `filesDir`, which W^X blocks; an `LD_PRELOAD` exec shim is the known general fix).
- wgpu (later phase).

### VERIFIED on a physical ARM64 device (2026-12-10)

The in-app self-test passed on a real **arm64-v8a / Android 12 (SDK 31)** device:
toolchain SHA-256 verification, on-device compile + link, `dlopen` load, execution
(`exit 0`, correct stdout), and **Stop** (`exitCode=143`). Compile ~1.2–2.6 s; app
PSS ~70 MB; bundle 472,812,298 B. This closes the x86_64-emulator ↔ ARM64-device
gap for compilation and execution. Build scripts / C-dependency crates and wgpu
remain out of scope.
