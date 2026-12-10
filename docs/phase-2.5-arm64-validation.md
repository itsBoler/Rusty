# Phase 2.5 — Physical ARM64 Validation (phone-only)

**Status: PASSED on a physical ARM64 device (2026-12-10).**
Validated on a real `arm64-v8a` device running **Android 12 (SDK 31)** via the in-app
self-test (no PC/ADB): install + SHA-256 verify, compile, link, load, execute
(`exit 0`, `Hello from on-device Rusty!` / `Result: 30`), and **Stop**
(`stopped -> Finished(exitCode=143)`). Compile ~1.2–2.6 s, app PSS ~70 MB, bundle
472,812,298 B. The x86_64 emulator test remains a permanent CI regression.

## Two ways to run it

- **A. In-app self-test (recommended, phone-only).** No PC, no ADB, no host, no HTTP
  server. The app imports the bundle from the system file picker and runs the whole
  pipeline itself.
- **B. ADB instrumentation.** Only if you have a host with `adb` (or on-device ADB
  tooling with shell privileges). Provided for completeness.

## What's in the version-matched set (one download)

CI job `phase25-package` publishes **`rusty-phase25-arm64`** containing:

```
set/app-debug.apk                        # Rusty debug APK (arm64-v8a, installable)
set/app-debug-androidTest.apk            # instrumented test APK (arm64-v8a)
set/rusty-toolchain-aarch64-1.100.1.zip  # on-device Rust toolchain (aarch64)
set/SHA256SUMS                           # sha256 of each file above
```

All from the **same CI run/commit**, so the APK, test APK, and toolchain are
version-matched (`RUST_VERSION = 1.100.1`). The app additionally re-checks the
bundle's `rusty-manifest.json` (`rustVersion` + `abi`) and refuses a mismatch.

> GitHub Actions artifacts require being signed in to GitHub in the browser (or
> `gh run download <run> -n rusty-phase25-arm64` from Termux). Extract the inner
> `set/` zip with the phone's Files app.

## A. Phone-only procedure (recommended)

1. Download `rusty-phase25-arm64.zip` (GitHub → Actions → run → Artifacts) and
   extract it. You get the `set/` folder above.
2. Install `app-debug.apk` (allow "install unknown apps" for your browser/Files app).
3. Open **Rusty** → tap **“Developer: Phase 2.5 validation”**.
4. Copy the `rusty-toolchain-aarch64-1.100.1.zip` line from `SHA256SUMS` and paste the
   **SHA-256** into the field.
5. Tap **“Pick + install toolchain bundle”** → choose the aarch64 toolchain `.zip`.
   The app copies it, verifies the SHA-256, extracts it into an isolated directory,
   and checks version/ABI compatibility. Logs show install time + sizes.
6. Tap **“Compile → execute”**. Expect status **Success** and output
   `Hello from on-device Rusty!` / `Result: 30`.
7. Tap **“Compile long → Stop”**, then **Stop**. Expect status **Stopped**.
8. Tap **“Share report”** and send the log back for the validation record.

The same screen also proves installation, verification, compilation, linking,
loading, execution, diagnostics (the compile output includes any `rustc`
diagnostics), and Stop.

### How staging works without a PC or HTTP server

The app reads the toolchain zip **directly from the file you pick** via the Android
Storage Access Framework (`ACTION_OPEN_DOCUMENT`). No network server is involved.

If you *want* HTTP staging, it must run on a reachable host. On the same phone you
can serve the file with, e.g., Termux (`python3 -m http.server 8765`) and point a
URL importer at `http://127.0.0.1:8765/…`; but **do not assume `adb reverse`** — it
only works with a separate host running `adb`. The file-picker path needs neither.

## B. ADB instrumentation (if you have a host)

```bash
# From the extracted set/:
APK=set/app-debug.apk
TEST=set/app-debug-androidTest.apk
ZIP=set/rusty-toolchain-aarch64-1.100.1.zip
SHA=$(sha256sum "$ZIP" | cut -d' ' -f1)
adb install -r -t "$APK"
adb install -r -t "$TEST"
python3 -m http.server 8765 --directory "$(dirname "$ZIP")" &   # host
adb reverse tcp:8765 tcp:8765
adb shell am instrument -w -e package org.rusty.app \
  -e toolchainUrl "http://127.0.0.1:8765/$(basename "$ZIP")" \
  -e toolchainSha "$SHA" \
  org.rusty.app.test/androidx.test.runner.AndroidJUnitRunner
adb exec-out run-as org.rusty.app cat files/validation-it/e2e-success.txt > e2e-success.txt
adb exec-out run-as org.rusty.app cat files/validation-it/e2e-stop.txt    > e2e-stop.txt
```

Or use `scripts/phase2_5_arm64_test.sh` with the three files.

### Manual fallback if instrumentation cannot launch

There is no shell dependency in path A. If ADB/instrumentation isn't available (the
usual case on a phone), **use the in-app validation (path A)** — it runs the exact
same compile→link→load→execute→Stop pipeline inside the app and lets you share the
result. If even the in-app flow is blocked, the logs on the screen are the fallback
record.

## Data safety — no user data is touched

- In-app validation uses **`filesDir/validation/`** only (toolchain, projects,
  `target/`, cargo cache, `report.txt`).
- The instrumented test uses **`filesDir/validation-it/`**.
- Neither touches `filesDir/rusty/` (the normal toolchain) or any future user
  project storage; project dirs are only ever deleted *inside* these validation
  roots. Uninstalling the debug build removes only that app's own data.

## Compatibility / restrictions to record per device

- **Android 12+** (`minSdk 31`, `targetSdk 35`, unchanged).
- **ABI** `arm64-v8a`.
- **Storage:** bundle ~465 MB zipped, **~1.52 GB extracted** — allow ≥ ~1.7 GB free.
- **W^X:** the app never `exec`s from `filesDir`; it uses `/system/bin/linker64` +
  `nativeLibraryDir` wrappers (`librusty_rustc/linker/lld`). If an OEM/SELinux
  policy blocks this, record the device and exact error.
- **Not supported yet:** build-script / C-dependency crates (they `exec` arbitrary
  `filesDir` files); wgpu.

## Troubleshooting: the app does not appear in the launcher

Inspection of the **built** ARM64 debug APK (parsed with `androguard`) shows the
launcher entry is present and correct:

```
package: org.rusty.app
main activity: org.rusty.app.MainActivity
filters: action=android.intent.action.MAIN, category=android.intent.category.LAUNCHER
application: label='Rusty' debuggable='true'   (no testOnly)
```

So a missing launcher is **not** a manifest problem. Robustness changes added, plus
diagnostics below.

### Fixes / guards added
- **Real launcher icon** (`@mipmap/ic_launcher` + `roundIcon`); the app previously
  declared no icon, which some launchers render poorly or omit.
- **CI verification**: `build-android` runs `aapt dump badging` on the built debug
  APK and **fails** unless `launchable-activity: name='org.rusty.app.MainActivity'`
  is present.
- **Instrumented test** `LauncherActivityTest` asserts the installed app exposes a
  discoverable, exported, enabled MAIN/LAUNCHER activity.

### If Rusty still doesn't show up
1. **Remove any previous install** (signature/duplicate can leave a stale entry):
   `adb uninstall org.rusty.app`, then reinstall `app-debug.apk`.
2. Confirm it is installed and enabled:
   `adb shell pm list packages | grep rusty`
   `adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER org.rusty.app`
   `adb shell pm enable org.rusty.app/org.rusty.app.MainActivity`
3. Make sure you installed **`app-debug.apk`**, not `app-debug-androidTest.apk`
   (no launcher; won't install by tapping) or the unsigned `release/*.apk`.
4. Some launchers cache the drawer; reboot or clear the launcher's cache.

## Recording the result

Send back: the shared report (or `validation/report.txt`), the emulator-equivalent
`e2e-success.txt`/`e2e-stop.txt`, device model + OS build, and the measured
install/compile times and storage. Only after the device reports **Success** and
**Stopped** may ARM64 support be claimed; then update `PRD.md` and the design docs
from “pending” to “verified”.