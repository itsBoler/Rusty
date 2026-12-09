# Rusty

**Rusty is a local Rust execution environment for Android.** Write Rust, press
Run, and see the result on your phone — terminal output or, later, wgpu-rendered
graphics. Compilation and execution happen on the device; there is no cloud.

> Status: **Phase 0–1**. The app can run a compiled Rust program (built ahead of
> time and bundled) in a separate on-device process and stream its real
> stdout/stderr to an in-app terminal, with Stop support. On-device compilation
> (the Rust toolchain) and wgpu rendering are the next phases.

## Documents

- Product requirements: [`PRD.md`](PRD.md)
- CI/CD workflow: [`workflow.md`](workflow.md)
- Architecture and decisions:
  [`docs/superpowers/specs/2026-12-09-rusty-architecture-design.md`](docs/superpowers/specs/2026-12-09-rusty-architecture-design.md)
- Phase plan:
  [`docs/superpowers/plans/2026-12-09-phase-1-foundation-and-terminal-core.md`](docs/superpowers/plans/2026-12-09-phase-1-foundation-and-terminal-core.md)

## How execution works on Android

Android forbids `execve()` on files in an app's writable storage (W^X), but the
app **can**:

- `dlopen()` a shared library from its private storage, and
- execute a bundled binary from `nativeLibraryDir` (extracted APK `lib/`).

So Rusty:

1. compiles a user program to an Android **`cdylib`** and loads it with `dlopen`
   through a small native process host, `librusty_runtime.so` (packaged in
   `jniLibs/`, executed from `nativeLibraryDir`);
2. forwards the program's stdout/stderr over pipes to the terminal UI.

The program talks to Rusty through a versioned **execution ABI**
(`rusty_abi_version`, `rusty_entry`, plus graphics entry points). See the design
document for the full rationale, trade-offs, and the graphics plan.

### Distribution

Rusty is distributed by **sideload / GitHub Releases**, not Google Play: Google
Play forbids executing code compiled at runtime, which is the core of the
product. See `PRD.md` §6 G and the design document (D2).

### Security

Native code loaded into Rusty's process is **not sandboxed**. Terminal programs
run in a separate process (crash-isolated and stoppable) but share Rusty's UID and
SELinux domain; graphics programs run inside Rusty's own process. The MVP is for
code the user trusts.

## Repository layout

```
app/                     Android app (Kotlin + Jetpack Compose)
  src/main/java/...      UI (Compose) and the execution controller
  src/test/              JVM unit tests
  src/androidTest/       Instrumented tests (emulator)
rust/                    Rust workspace
  crates/rusty-abi/      Stable execution ABI (types, version, symbol names)
  crates/rusty-runtime/  Host: loads a program and runs it
  crates/rusty-wrapper/  `rusty_program!` generated-wrapper macro
  examples/hello/        Sample program
  examples/spin/         Never-terminating sample (Stop test)
.github/workflows/       CI: ARM64 APK + Rust tests + emulator tests
```

## Building

### App + native libraries

The Rust native libraries must be built for the target ABI and placed in
`app/src/main/jniLibs/<abi>/` before the APK is assembled (CI does this
automatically). For `arm64-v8a`:

```bash
export NDK="$ANDROID_HOME/ndk/28.2.13676358"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android31-clang"
cd rust
cargo build --release --target aarch64-linux-android -p rusty-runtime -p hello -p spin
DEST=../app/src/main/jniLibs/arm64-v8a && mkdir -p "$DEST"
cp target/aarch64-linux-android/release/rusty-runtime "$DEST/librusty_runtime.so"
cp target/aarch64-linux-android/release/libhello.so "$DEST/libhello.so"
cp target/aarch64-linux-android/release/libspin.so "$DEST/libspin.so"
cd ..
./gradlew assembleRelease -PtargetAbis=arm64-v8a
```

### Rust tests

```bash
cd rust && cargo test --workspace && bash scripts/smoke.sh
```

## CI

GitHub Actions (`.github/workflows/android-ci.yml`):

- **build-android** — builds the Rust native libraries and the ARM64 release APK
  (artifact `android-arm64-apk`). Runs on x86_64, because the Android SDK build
  tools are x86_64 binaries (see `workflow.md`).
- **rust-tests** — `cargo test --workspace` + the sample smoke test on x86_64.
- **rust-arm64** — the same Rust suite on an ARM64 host.
- **emulator-test** — unit tests plus instrumented tests on an `x86_64` emulator;
  uploads screenshots and logcat (`android-test-results`).

Download artifacts with `gh run download -n android-arm64-apk -D artifacts/apk`.

> An `x86_64` emulator validates Android UI and application logic only. It does
> not validate ARM64 native execution or real-device GPU rendering; physical
> ARM64 device testing is a separate milestone.
