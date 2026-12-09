#!/usr/bin/env bash
# Rusty Phase 2.5 — physical ARM64 validation.
#
# Runs the full on-device pipeline (toolchain install -> compile -> link -> load ->
# execute -> diagnostics -> Stop) against ONE attached Android 12+ arm64-v8a device.
#
# Usage:
#   scripts/phase2_5_arm64_test.sh <app-debug.apk> <app-debug-androidTest.apk> <toolchain-aarch64.zip>
#
# Get the artifacts from CI:
#   gh run download <run-id> -n android-arm64-debug-apk -D artifacts/apk
#   gh run download <run-id> -n android-test-results   -D artifacts/test   # has the test APK? no
#   # Build the test APK locally, or use the one from the emulator job artifacts.
#   gh run download <run-id> -n rusty-toolchain-aarch64 -D artifacts/toolchain
#
# Requires: adb on PATH, one authorized arm64-v8a device (Android 12+), ~2 GB free.
set -euo pipefail

APK="${1:?path to app-debug.apk}"; TEST_APK="${2:?path to app-debug-androidTest.apk}"; ZIP="${3:?path to rusty-toolchain-aarch64 zip}"
for f in "$APK" "$TEST_APK" "$ZIP"; do [[ -f "$f" ]] || { echo "missing: $f" >&2; exit 1; }; done

ABI=$(adb shell getprop ro.product.cpu.abi | tr -d '\r')
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
echo "device abi=$ABI sdk=$SDK"
[[ "$ABI" == "arm64-v8a" ]] || { echo "ERROR: device ABI is $ABI, need arm64-v8a" >&2; exit 1; }

SHA=$(sha256sum "$ZIP" | cut -d' ' -f1)
echo "bundle=$ZIP sha256=$SHA"

adb install -r -t "$APK"
adb install -r -t "$TEST_APK"

# Serve the bundle on the host, exposed to the device via `adb reverse`.
ZIPDIR=$(cd "$(dirname "$ZIP")" && pwd); ZIPNAME=$(basename "$ZIP")
python3 -m http.server 8765 --directory "$ZIPDIR" >/tmp/rusty_http.log 2>&1 &
HTTP_PID=$!
cleanup() { kill "$HTTP_PID" 2>/dev/null || true; adb reverse --remove tcp:8765 2>/dev/null || true; }
trap cleanup EXIT
sleep 1
adb reverse tcp:8765 tcp:8765

mkdir -p artifacts
adb shell am instrument -w \
  -e package org.rusty.app \
  -e toolchainUrl "http://127.0.0.1:8765/$ZIPNAME" \
  -e toolchainSha "$SHA" \
  org.rusty.app.test/androidx.test.runner.AndroidJUnitRunner | tee artifacts/instrumentation.log

for f in e2e-success.txt e2e-error.txt e2e-stop.txt poc-result.txt; do
  adb exec-out run-as org.rusty.app cat "files/rusty/$f" > "artifacts/$f" 2>/dev/null || true
done
adb logcat -d > artifacts/logcat.txt || true

echo
echo "=== SUMMARY ==="
grep -E "OK \(|FAILURES|Tests run" artifacts/instrumentation.log || true
for f in artifacts/e2e-success.txt artifacts/e2e-error.txt artifacts/e2e-stop.txt; do
  [[ -s "$f" ]] && { echo "--- $f ---"; cat "$f"; }
done
echo "Results in ./artifacts — attach them to the Phase 2.5 validation report."