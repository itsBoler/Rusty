# Rusty

**Rusty is a local Rust execution environment for Android.** Write Rust, press
**Run**, and see the result on your phone — terminal output, or a **wgpu**-rendered
graphics viewport. Compilation and execution happen **on the device**; there is no
cloud and no PC.

> **Status: MVP, verified on a physical ARM64 device.**
> - **Terminal runner:** compile → link → run a Rust program in a separate
>   on-device process, streaming real `stdout`/`stderr`, with diagnostics,
>   durations, **stdin**, and **Stop**.
> - **Graphics runner:** write a **wgpu** program, build it **on-device with
>   `cargo`**, and render it into an in-app viewport (verified — a user-authored
>   triangle program compiled and rendered on an ARM64 phone).
> - **Editor:** syntax highlighting, line-number gutter, auto-indent, as-you-type
>   autocomplete, snippet bar, cursor Ln/Col, and a selectable / copy / share log.

## Documents

- Product requirements: [`PRD.md`](PRD.md)
- CI/CD workflow: [`workflow.md`](workflow.md)
- Architecture and decisions: [`docs/specs/2026-12-09-rusty-architecture-design.md`](docs/specs/2026-12-09-rusty-architecture-design.md)
- Designs and plans: [`docs/specs/`](docs/specs) and [`docs/plans/`](docs/plans)

## Platform: Android 9 (API 28) or later

Rusty targets **`targetSdk 28`** deliberately. An app's SELinux domain is chosen by
`targetSdkVersion`, and `>= 29` denies `execute` on app-private files — which would
stop `cargo` from running crate **`build.rs` scripts** on-device (nearly every
dependency, including all of wgpu's, has one). At `targetSdk 28` the app's domain
permits it (this is how Termux works), so the normal `cargo` build path functions.

**Trade-off:** this build **cannot be published on Google Play** (which requires a
recent `targetSdk`). Rusty is **sideload-only** anyway (see below). Primary ABI:
`arm64-v8a`.

## How execution works on Android

Apps may `dlopen()` a shared library from their private storage and may execute a
binary from `nativeLibraryDir`, but may not directly `execve()` arbitrary files in
app storage.

- **Terminal programs** are compiled to a `cdylib`, loaded with `dlopen()` by a small
  native host, `librusty_runtime.so` (packaged in `jniLibs/`, executed from
  `nativeLibraryDir`), which forwards the program's `stdout`/`stderr` over pipes to
  the terminal UI. Programs run in a **separate process** (crash-isolated, stoppable).
- **Graphics programs** are compiled on-device to a `cdylib` and shown in a separate
  Android process: `GraphicsActivity` is declared `android:process=":gfx"`, so the whole
  viewport (`SurfaceView`, its `ANativeWindow`, and the user loop) lives in `:gfx`. User
  code runs on a host worker thread, never the UI thread. Stop signals the loop, then
  kills `:gfx` if it does not exit; a heartbeat watchdog reports "program not responding";
  panics are caught and shown as `program panicked: <msg> at <file>:<line>:<col>`; fatal
  signals appear as `program crashed (signal N)`. The editor stays open with the outcome.

The toolchain itself (cargo/rustc/linker, and crate build scripts) runs from app
storage, which is why `targetSdk 28` is required.

### Distribution

Rusty is distributed by **sideload / GitHub Releases**, not Google Play: Play forbids
compiling code at runtime, which is the core of the product.

### Security

Native code loaded into Rusty is **not sandboxed**. Terminal programs and graphics
programs (`:gfx`) each run in a separate process, but both share Rusty's UID and SELinux
domain. Process separation is **crash isolation, not a security boundary**. The MVP is for
code the user trusts.

## Repository layout

```
app/                     Android app (Kotlin + Jetpack Compose)
  src/main/java/...      UI (Compose), controllers, compilation, exec
  src/test/              JVM unit tests
  src/androidTest/       Instrumented tests (emulator)
rust/                    Rust workspace
  crates/rusty-abi/      Stable execution ABI (types, version, symbol names)
  crates/rusty-runtime/  Host: loads a terminal cdylib and runs it
  crates/rusty/          SDK for user programs (incl. wgpu `gfx`)
  crates/rusty-wrapper/  `rusty_program!` / `rusty_graphics_program!` macros
  examples/              Sample programs (hello, spin, gfx_triangle, ...)
tools/                   Build & validation tooling
  toolchain/make_bundle.py   Builds the on-device toolchain (+ vendored SDK)
  phase2_5_arm64_test.sh     Physical-device Phase 2.5 validation
  smoke.sh                   Rust end-to-end smoke test
docs/                    specs/ (designs), plans/, archive/
.github/workflows/       CI
```

## Building

### App + native libraries

The Rust native libraries must be built for the target ABI into
`app/src/main/jniLibs/<abi>/` before the APK is assembled (CI does this
automatically). For `arm64-v8a`:

```bash
export NDK="$ANDROID_HOME/ndk/28.2.13676358"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android31-clang"
cd rust
cargo build --release --target aarch64-linux-android \
  -p rusty-runtime -p hello -p spin -p rusty-graphics \
  -p gfx_probe -p gfx_clear -p gfx_triangle
DEST=../app/src/main/jniLibs/arm64-v8a && mkdir -p "$DEST"
cp target/aarch64-linux-android/release/rusty-runtime "$DEST/librusty_runtime.so"
cp target/aarch64-linux-android/release/libhello.so  "$DEST/libhello.so"
cp target/aarch64-linux-android/release/libspin.so   "$DEST/libspin.so"
cp target/aarch64-linux-android/release/librusty_graphics.so "$DEST/librusty_graphics.so"
cp target/aarch64-linux-android/release/libgfx_*.so  "$DEST/"
cd ..
./gradlew assembleRelease -PtargetAbis=arm64-v8a
```

### On-device toolchain bundle

The app downloads a toolchain bundle at first run. Build one with
`tools/toolchain/make_bundle.py` (see `.github/workflows/toolchain-release.yml`).

### First run (automatic provisioning)

Release builds embed the aarch64 bundle **URL and SHA-256** at build time (injected by
`.github/workflows/release.yml`). On first launch the home screen offers **Download
toolchain** (~470 MB download, ~1.5 GB extracted): it checks free space, downloads
resumably with progress, verifies the embedded SHA-256 (not a checksum fetched from the
same release), and installs atomically. Debug builds don't embed the URL; use
*Developer: Phase 2.5 validation* to install a bundle manually.

### Projects and files

- A project is a Cargo package: `src/main.rs` is the required entry, `src/lib.rs` is
  generated (hidden), and additional `src/**.rs` modules are supported (`mod …;`).
- The editor has a **file dropdown** above the code (`Cargo.toml` + `src/**.rs`); you can
  **create, rename and delete** files under `src/` (delete is confirmed; `main.rs`,
  `Cargo.toml` and the generated `lib.rs` are protected). Switching files auto-saves the
  current buffer.
- **`Cargo.toml` is editable.** Adding a dependency needs network on the next build (the
  build log says when it falls back from offline).
- A project with **extra dependencies always starts from the canonical `graphics.lock`**:
  if it has no lock it is seeded from the canonical; if its lock diverged (resolved against
  a newer index) it is reset to the canonical. Cargo then only adds the new crates and
  keeps every locked version, so the shared wgpu cache is not invalidated. The project
  keeps its own lock and never changes the canonical one. If a new crate really needs a
  different version of a locked crate, the build log/Diagnostics shows
  `project lock diverges from graphics.lock: N packages` with the changed versions.
- Tapping a **diagnostic** opens the file it refers to (not just `main.rs`) and selects the
  span.

### Settings and long builds

- Home → **Settings**: toolchain version and size, build-cache size, free space (with a
  low-storage warning), and **Clear build cache / Reinstall toolchain / Remove toolchain**
  (confirmed, off the UI thread).
- Compiles and warm-ups run under a **foreground service** with an ongoing notification, so
  Android is much less likely to kill a long build when you switch apps.
- Diagnostics labels a process killed in the background (importance ≥ 400) as
  **"killed in background"**, not as a crash.

### Build performance

- **Trimmed dependency debug info:** templates set `[profile.dev.package."*"] debug = false`
  and `[profile.dev] debug = "line-tables-only"` — the user's crate keeps line tables;
  dependencies (wgpu, naga, …) get none. This cuts compile time and `.so` size for
  dependency-heavy builds.
- **Shared build cache:** one `CARGO_TARGET_DIR` (`filesDir/rusty/target`) is shared by all
  projects, so wgpu compiles once and is reused; cargo's target-dir lock serialises
  concurrent builds.
- **Warm-up:** after the toolchain installs, a background build pre-compiles the wgpu
  dependency graph into the shared cache so the first graphics build is fast. It is
  skipped on low battery; while it runs the home shows **Preparing graphics…**, and a
  build started meanwhile reports **waiting for warm-up**.
- **Cache key from real inputs:** the shared cache is keyed by rustc version, template
  profile, cache format and a **SHA-256 of the vendored SDK crates** (manifests + sources),
  plus the resolved registry dependency set from the canonical lock. **Warm-up completion
  is tracked separately** (a marker written only after a successful warm-up or graphics
  build for that key), so a low-battery or interrupted warm-up stays pending and the next
  graphics build waits for it instead of silently paying the cold build. A **canonical
  dependency lock** (`graphics.lock`) is seeded into every graphics project so new projects
  resolve the same crate versions as the warm-up, instead of drifting to a different `wgpu`
  patch set and recompiling everything.
- **Stable compiler/linker paths:** cargo fingerprints the linker path, and Android's
  `nativeLibraryDir` changes on every in-place update. The wrappers are copied to
  `filesDir/rusty/bin` and cargo is pointed there, so an update no longer invalidates the
  whole cache (a content hash of the wrappers is still part of the key, so a new
  compiler/linker forces a rebuild).
- **Offline builds:** once a project has a `Cargo.lock` and its crates are in the
  registry cache, builds run with `--offline` (no network) and the log says so; if
  something is missing the build falls back to a network build (with a note), and a
  first build says it is downloading crates.
- **Warm-up progress:** while the warm-up runs the home shows
  **Preparing graphics… N/M** (M = the previous warm-up's unique crate total, falling back
  to 64; clamped so it never exceeds 100%); a graphics build started meanwhile shows
  **Waiting for warm-up…** and waits rather than paying the cold build.
- **Bounded build output:** the runner streams cargo line-by-line and retains only bounded
  tails (1 MB per stream); diagnostics/counters are parsed incrementally. Cargo's
  fingerprint trace is **off by default** (debug-only) and, when on, is filtered so it
  never reaches the log — a trace-heavy warm-up can no longer OOM the app.
- **Diagnostics (release builds):** a **Diagnostics** screen (home → Diagnostics) shows
  the app version, rustc version, template profile, the derived and stored cache keys,
  whether a warm-up is pending, cache size; the persisted **cache-decision history**
  (kept/changed/cleared/retry with old→new key, timestamp and app version, last ~20); the
  last warm-up (wall + cargo time, compiled/fresh); **slow builds** (>5 crates or any SDK
  crate) with the recompiled crate names, reason and approximate SDK crate times;
  **last exits / crashes** (ApplicationExitInfo + uncaught stack traces); and **Clear build
  cache / Retry warm-up / Copy / Share diagnostics** actions (all off the UI thread, with a
  visible failure state). Each build log starts with a `cache: …` line above the `phase
  timing` line and the compiler output.
- **Structured diagnostics:** compiler messages are parsed into an error/warning list
  with `file:line:column`; tapping an entry jumps the editor to that spot (the whole
  error span is selected). The raw JSON log is hidden behind a **Raw log** toggle
  (still selectable/copyable/shareable), and the `cache:`/`phase timing` header stays at
  the top of the normal view.
- **Honest outcomes:** a terminal panic shows `program panicked at src/main.rs:L:C
  (exit code N)`, and stdout/stderr are merged so the log is in write order. A graphics
  crash shows a signal explanation, e.g. `program crashed (SIGSEGV, e.g. stack overflow or
  invalid memory access)`.
- **Feedback:** while a graphics build runs, the status shows elapsed time ("the first
  wgpu build can take a few minutes") and stays responsive. The log starts with
  `phase timing: fetch X ms, compile Y ms (crates compiled=N, fresh=M)` so cache hits
  (fresh) vs recompiles are visible on the device.
- **Developer controls (debug builds):** a build-jobs selector (`cargo -j`) and a
  "clear build cache" action, for on-device tuning experiments.

The toolchain's linker is **lld** (`--ld-path` → `ld.lld -flavor gnu`); `--jobs` is left
at cargo's default (one job per CPU). `wgpu` keeps its default backend features (Vulkan
+ GLES): on Android the desktop backends aren't compiled, and dropping GLES would remove
a compatibility fallback for marginal gain.

### Release signing and publishing

Release APKs are built and signed by `.github/workflows/release.yml`, which runs only
on a version tag or a manual dispatch **from `main`** — never on pull requests. It:

- builds the aarch64 toolchain bundle first and **embeds its SHA-256 in the app**
  (`BuildConfig.TOOLCHAIN_BUNDLE_SHA256`), so the app verifies the download itself
  rather than trusting a checksum fetched from the same release;
- requires the release key secrets (`RELEASE_KEYSTORE_BASE64`,
  `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`) and fails if
  any is missing;
- builds the APK and **fails unless `apksigner` reports the signer as
  `CN=Rusty Release`** — a release can never silently ship debug-signed;
- publishes a GitHub Release with the signed APK, the bundle and `SHA256SUMS`.

`android-ci.yml` (PR / push) never signs with the release key; its release APK is
debug-signed for checks only and is not publishable.

Keep the release key forever: Android only installs an update signed with the **same**
key, and switching keys forces an uninstall — which wipes the extracted toolchain in
app data. Because builds before v0.2.0 were debug-signed, moving to the release key
requires a **one-time** uninstall + toolchain reinstall.

### Rust tests

```bash
cd rust && cargo test --workspace
bash tools/smoke.sh
```

## CI (`.github/workflows/android-ci.yml`)

- **build-android** — builds the Rust native libraries and the ARM64 release + debug
  APKs.
- **rust-tests** / **rust-arm64** — `cargo test --workspace` + smoke test on x86_64
  and on an ARM64 host.
- **toolchain-bundle** — builds the `aarch64` and `x86_64` on-device toolchain bundles.
- **phase25-package** — assembles a version-matched set (APKs + aarch64 bundle) for
  physical-device validation.
- **emulator-test** — unit tests + instrumented tests on an `x86_64` emulator
  (artifacts: screenshots and logcat).

> The emulator validates Android UI/logic only; it does not validate ARM64 native
> execution or real GPU rendering. Those are validated on a physical ARM64 device.

## License

MIT — see [`LICENSE`](LICENSE). Third-party components: see [`NOTICE`](NOTICE).
