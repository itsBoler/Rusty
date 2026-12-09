# Phase 2.5 — Physical ARM64 Validation

**Status: artifacts + procedure ready; physical-device execution PENDING.**
Do not claim `arm64-v8a` support until the procedure below is run on a real device
and the on-device tests pass. Emulator (x86_64) results are **not** evidence for
ARM64.

## What is automated

The same instrumented test that proves the x86_64 pipeline (`OnDeviceCompileTest`)
selects the device ABI at runtime (`Build.SUPPORTED_ABIS` → `aarch64` on an ARM64
device) and covers:

- toolchain download → **sha256 verify** → extract into `filesDir`;
- **APK↔bundle compatibility** (`rusty-manifest.json` rustVersion + abi must match);
- `cargo`/`rustc` compile → `clang`+`ld.lld` link → `dlopen` → execute;
- compiler diagnostics (invalid program → `E0308`, no library);
- **Stop** on a long-running *compiled* program;
- metrics written to `files/rusty/e2e-*.txt`.

The x86_64 variant remains a permanent CI regression test.

## Artifacts (from a green CI run)

```bash
RUN=<run-id>
gh run download $RUN -n android-arm64-debug-apk -D artifacts/apk        # app-debug.apk (arm64-v8a)
gh run download $RUN -n rusty-toolchain-aarch64 -D artifacts/toolchain  # rusty-toolchain-aarch64-1.100.1.zip
# The androidTest APK is produced by the emulator job; build it locally if needed:
./gradlew assembleDebugAndroidTest -PtargetAbis=arm64-v8a
```

## Procedure

```bash
scripts/phase2_5_arm64_test.sh \
  artifacts/apk/app-debug.apk \
  app/build/outputs/apk/androidTest/debug/app-debug-androidTest-arm64-v8a.apk \
  artifacts/toolchain/rusty-toolchain-aarch64-1.100.1.zip
```

The script installs both APKs, serves the bundle on the host and exposes it to the
device via `adb reverse tcp:8765 tcp:8765` (the app downloads from
`http://127.0.0.1:8765/...`, allowed only in debug builds), runs the instrumented
pipeline, and pulls `e2e-success.txt`, `e2e-error.txt`, `e2e-stop.txt`, and logcat
into `./artifacts`.

## Version compatibility

The app pins `ToolchainManager.RUST_VERSION` (`1.100.1`). `ToolchainManager` reads
the bundle's `rusty-manifest.json` and **refuses** a bundle whose `rustVersion` or
`abi` does not match the app/device. Unit tests cover version and ABI mismatch.
To change the Rust version, update `RUST_VERSION` in the app **and** rebuild the
bundle with the same `--rust-version`.

## Compatibility / restrictions to verify per device

- **Android 12+** (`minSdk 31`, `targetSdk 35` unchanged). No `targetSdk` downgrade.
- **ABI** `arm64-v8a` only for the shipping APK.
- **W^X:** the app never `exec`s from `filesDir`; it uses `/system/bin/linker64` +
  wrapper launchers in `nativeLibraryDir`. If an OEM/SELinux policy blocks
  `linker64 <filesDir-binary>` or `dlopen` of a `filesDir` `.so`, the pipeline
  fails — record the device and the exact error.
- **Storage:** the bundle is ~465 MB compressed, **~1.52 GB extracted**; allow
  ≥ ~1.7 GB free on internal storage.
- **Not supported yet:** crates with build scripts / C dependencies (they `exec`
  arbitrary files from `filesDir`); wgpu.
- Record: extracted size, free storage, install time, compile time, app memory.

## Recording the result

Attach `artifacts/e2e-success.txt`, `e2e-stop.txt`, `instrumentation.log`, and the
device model/OS. Only after `OK (n tests)` on the device may ARM64 support be
claimed; then update `PRD.md` and the design docs from "pending" to "verified"
with the device and metrics.