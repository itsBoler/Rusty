# Rusty — Android CI/CD Workflow (ARM64 Build + Automated Testing)

**Document type:** Implementation workflow  
**Project:** Rusty  
**Repository:** Public GitHub repository  
**Primary build target:** Android `arm64-v8a`  
**Automated test environment:** Android Emulator `x86_64`  
**Status:** Updated runner strategy; baseline template must still be validated against the actual project.
**Last updated:** 2026-12-09

This document describes a GitHub Actions pipeline controlled from an Android phone using GitHub CLI (`gh`) and OpenCode. GitHub-hosted runners perform the cloud build and automated tests. The Android phone is used for editing, Git operations, workflow control, and reviewing downloaded artifacts.

## 1. Goals

The pipeline should:

1. Receive source code from a public GitHub repository.
2. Build an Android release APK for `arm64-v8a`.
3. Run unit tests.
4. Run instrumented Android UI tests on an `x86_64` Android Emulator.
5. Capture screenshots and Logcat output as artifacts.
6. Allow artifacts to be downloaded using GitHub CLI.
7. Make test logs and screenshots available for OpenCode analysis.
8. Allow the workflow to be rerun after code changes.

> **Important ABI distinction:** The `x86_64` emulator job does not prove that the ARM64 native binary works. It tests the emulator-compatible build and Android behavior that can run on that emulator. The final `arm64-v8a` APK must also be tested on a physical ARM64 Android device.

## 2. Architecture

```text
Android phone
  └── OpenCode + selected model/API
        ├── edit source code
        ├── run local checks when possible
        └── Git + GitHub CLI
              ├── push source code
              ├── trigger GitHub Actions
              ├── monitor runs and inspect logs
              └── download artifacts
                    └── APK / test reports / screenshots

GitHub Actions
  ├── Job A: ARM64-hosted runner builds the ARM64 release APK
  └── Job B: x64-hosted runner runs unit tests + x86_64 emulator tests
```

OpenCode remains the AI coding agent. GitHub Actions provides the cloud build and test environment. GitHub CLI controls workflows and downloads artifacts.

## 3. Repository Requirements

Example Android project structure:

```text
project/
├── .github/
│   ├── workflows/
│   │   └── android-ci.yml
│   └── scripts/
│       └── emulator-test.sh
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       ├── test/
│       └── androidTest/
├── gradle/
├── gradlew
├── settings.gradle.kts
├── build.gradle.kts
└── gradle.properties
```

This baseline assumes:

- The Android module is named `app`.
- The Gradle Wrapper (`./gradlew`) is committed to the repository.
- `assembleRelease` produces an APK.
- `testDebugUnitTest` runs unit tests.
- `connectedDebugAndroidTest` runs instrumented tests.
- The Android test runner is configured.

Adapt module names and Gradle tasks if the actual project differs.

**Rusty-specific integration (resolved 2026-12-09):** This template builds the
Android app. Rusty's Rust components are built in the same workflow with an
explicit, pinned toolchain:

- A pinned Rust toolchain is installed in CI and the `aarch64-linux-android` target
  (plus `x86_64-linux-android` for the emulator job) is added.
- `cargo` builds the Rusty SDK crate, the `rusty_runtime` host binary, the
  generated wrapper, and a sample `cdylib` for the target ABI.
- Android native libraries are produced with the NDK clang linker, either via
  `cargo-ndk` or by setting `CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER` to the NDK
  `aarch64-linux-android<API>-clang`. Setting Gradle `abiFilters` does **not** set
  Cargo's Rust target.
- Packaged native launchers are placed in `app/src/main/jniLibs/<abi>/` with file
  names ending in `.so`, and `android:extractNativeLibs="true"` is set so Android
  extracts them to an executable location. See
  `docs/superpowers/specs/2026-12-09-rusty-architecture-design.md` (D3, D5).

The Rust host unit tests run on the CI runner host; the `x86_64` emulator job
validates Kotlin/Compose UI and emulator-compatible native behavior only.

## 4. GitHub Actions Workflow

Create `.github/workflows/android-ci.yml`:

```yaml
name: Android CI

on:
  push:
    branches: [main]
  pull_request:
  workflow_dispatch:

permissions:
  contents: read

concurrency:
  group: android-ci-${{ github.ref }}
  cancel-in-progress: true

env:
  JAVA_VERSION: "17"
  ANDROID_API: "35"
  BUILD_TOOLS: "35.0.0"
  ANDROID_NDK: "28.2.13676358"
  CMAKE_VERSION: "3.22.1"

jobs:
  build-arm64:
    name: Build ARM64 Release APK
    # Standard ARM64 runner; free for standard GitHub-hosted usage on public repos.
    runs-on: ubuntu-24.04-arm
    timeout-minutes: 45

    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Verify ARM64 host architecture
        run: |
          uname -m
          test "$(uname -m)" = "aarch64"

      - name: Set up Java
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: ${{ env.JAVA_VERSION }}

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Set up Android SDK
        uses: android-actions/setup-android@v3

      - name: Install Android packages
        run: |
          yes | sdkmanager --licenses
          sdkmanager --install \
            "platform-tools" \
            "platforms;android-${ANDROID_API}" \
            "build-tools;${BUILD_TOOLS}" \
            "ndk;${ANDROID_NDK}" \
            "cmake;${CMAKE_VERSION}"

      - name: Build ARM64 release
        run: |
          chmod +x ./gradlew
          ./gradlew --no-daemon clean assembleRelease \
            -PtargetAbis=arm64-v8a

      - name: Upload ARM64 APK
        uses: actions/upload-artifact@v4
        with:
          name: android-arm64-apk
          path: app/build/outputs/apk/**/*.apk
          if-no-files-found: error
          retention-days: 7

  emulator-test:
    name: Unit + Android Emulator Tests
    runs-on: ubuntu-24.04
    timeout-minutes: 60

    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: ${{ env.JAVA_VERSION }}

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Run unit tests
        run: |
          chmod +x ./gradlew
          ./gradlew --no-daemon testDebugUnitTest

      - name: Run Android Emulator tests
        uses: reactivecircus/android-emulator-runner@v2
        with:
          api-level: 35
          target: google_apis
          arch: x86_64
          profile: pixel_5
          cores: 2
          ram-size: 2048M
          disable-animations: true
          script: |
            chmod +x ./gradlew
            ./gradlew --no-daemon connectedDebugAndroidTest

      - name: Capture emulator screenshot and Logcat
        if: always()
        run: |
          mkdir -p artifacts
          adb exec-out screencap -p > artifacts/emulator-screen.png || true
          adb logcat -d > artifacts/logcat.txt || true

      - name: Upload test results
        if: always()
        uses: actions/upload-artifact@v4
        with:
          name: android-test-results
          path: |
            app/build/reports/**
            app/build/test-results/**
            app/build/outputs/androidTest-results/**
            app/build/outputs/connected_android_test_additional_output/**
            artifacts/**
          if-no-files-found: warn
          retention-days: 7
```

### Workflow notes

- `build-arm64` runs on `ubuntu-24.04-arm`, a standard GitHub-hosted Linux ARM64 runner. The documented public-repository specification is 4 vCPUs, 16 GB RAM, and 14 GB SSD. Standard GitHub-hosted runner usage is free and unlimited for public repositories under the current GitHub policy.
- `emulator-test` remains on `ubuntu-24.04` (x64), because this job explicitly creates an `x86_64` Android Emulator.
- `build-arm64` and `emulator-test` run in parallel. They use the same source revision, but the emulator job does not test the ARM64 APK produced by the first job.
- The emulator uses `x86_64`, which is suitable for Android UI and application-logic tests that support the emulator environment.
- The screenshot is captured after the test sequence. To capture individual screens or test steps, add explicit screenshot capture to the instrumented tests.
- The emulator job may require hardware virtualization/KVM support on the selected runner. If the runner does not provide the required acceleration, the emulator may fail to start or run slowly.
- Match the JDK, Android Gradle Plugin (AGP), Gradle, compile SDK, and NDK versions to the actual project. The versions above are a starting baseline, not a universal compatibility guarantee.
- Installing the NDK does not automatically compile Rust or C/C++ code. Rusty needs explicit Rust target, linker, Cargo, and native build configuration.
- Running the build job on an ARM64 Linux host does not change the Android ABI target or remove Android cross-compilation requirements. The APK must still contain native libraries built for `arm64-v8a` (Rust target commonly `aarch64-linux-android`).
- The ARM64 runner is a CPU architecture match, not an Android device or GPU test environment. It cannot prove that wgpu renders correctly on a physical Android GPU.

## 5. Runner Selection and Architecture

Use separate host architectures for the two jobs:

| Job | Runner label | Host architecture | Purpose |
|---|---|---|---|
| `build-arm64` | `ubuntu-24.04-arm` | Linux ARM64 (`aarch64`) | Build the release APK with an ARM64 host runner and package Android `arm64-v8a` native libraries. |
| `emulator-test` | `ubuntu-24.04` | Linux x64 (`x86_64`) | Run unit tests and boot the Android `x86_64` emulator for instrumented tests. |

GitHub currently documents the standard public-repository `ubuntu-24.04-arm` runner as 4 vCPUs, 16 GB RAM, and 14 GB SSD. Standard GitHub-hosted runners are free and unlimited for public repositories. These specifications and policies can change; verify the official runner reference before depending on them.

**Important distinction:** ARM64 runner means the Linux machine executing the workflow is ARM64. It does not mean the job is running Android, nor does it mean the Android NDK is unnecessary. Gradle, Cargo, and the NDK must still be configured to produce the Android `arm64-v8a` package. The x86_64 emulator remains a separate test target and does not validate ARM64 native execution or real-device GPU rendering.

Official references:

- GitHub-hosted runner specifications: https://docs.github.com/en/actions/reference/runners/github-hosted-runners
- Choosing a runner for a job: https://docs.github.com/en/actions/how-tos/write-workflows/choose-where-workflows-run/choose-the-runner-for-a-job
- GitHub Actions billing: https://docs.github.com/en/billing/concepts/product-billing/github-actions

## 6. ABI Configuration for Native Android Code

For a project using Android NDK libraries, the following example can be placed in `app/build.gradle.kts`:

```kotlin
val targetAbis = providers.gradleProperty("targetAbis")
    .orElse("arm64-v8a")
    .get()
    .split(",")
    .map(String::trim)
    .filter(String::isNotEmpty)

android {
    ndkVersion = "28.2.13676358"

    defaultConfig {
        ndk {
            abiFilters.clear()
            abiFilters.addAll(targetAbis)
        }

        testInstrumentationRunner =
            "androidx.test.runner.AndroidJUnitRunner"
    }
}
```

If the project does not package native libraries, `abiFilters` may not be necessary. A Kotlin/Java-only APK is not restricted to one ABI in the same way.

Example emulator build:

```bash
./gradlew assembleDebug -PtargetAbis=x86_64
```

Example ARM64 release build:

```bash
./gradlew assembleRelease -PtargetAbis=arm64-v8a
```

The `-PtargetAbis` property has no effect unless the Gradle configuration reads and applies it.

### Rust-specific build requirements

For Rusty, the build job will also need a pinned Rust toolchain and the correct Android target. The exact configuration depends on how Rust is integrated into the Android application.

The implementation must determine and document:

- The Rust toolchain version.
- The Rust target triple, such as `aarch64-linux-android`.
- The Android NDK version and linker path.
- Whether Cargo builds a native library, executable, or both.
- How Rust artifacts are packaged into the APK.
- How wgpu dependencies and Android graphics integration are built.
- Whether a separate `x86_64` Rust build is required for emulator tests.

Do not assume that setting Gradle `abiFilters` also configures Cargo's Rust target.

**Resolved (2026-12-09):**

- Toolchain: pinned stable Rust (recorded in `rust-toolchain.toml`); targets
  `aarch64-linux-android` (device) and `x86_64-linux-android` (emulator).
- Target triple for user code and Rusty host: `aarch64-linux-android`.
- NDK: `28.2.13676358`; linker = NDK `clang` wrapper
  (`aarch64-linux-android<API>-clang`).
- Cargo builds **both**: a `cdylib` (user programs, `dlopen`ed) and an executable
  host (`librusty_runtime.so`) that is packaged as a native library and executed
  from `nativeLibraryDir`.
- Packaging: Rusty host binaries go in `app/src/main/jniLibs/<abi>/` with `.so`
  names; user-built libraries are written at runtime into app-private storage and
  loaded with `dlopen` (exec from app storage is blocked; see design D3).
- wgpu: built for the `aarch64-linux-android` target; on Android it uses the Vulkan
  backend via a Rusty-owned `ANativeWindow` (`raw-window-handle`
  `AndroidNdkWindowHandle`), with lifecycle events forwarded over JNI.
- `x86_64` Rust build: required only for the emulator job's native smoke tests, not
  for the shipping APK.

## 6.1 Runtime Execution Mechanism and Toolchain Artifacts (2026-12-09)

How the built APK runs user code on-device (never `execve` from app storage):

- **Bundled launcher:** `librusty_runtime.so` is packaged in `jniLibs/<abi>/` and
  executed from `nativeLibraryDir` (the only app-writable-adjacent location Android
  lets an app execute from). It is the terminal-mode process host.
- **User programs:** compiled as `cdylib` and loaded with `dlopen` from app-private
  storage (permitted; `execve` is not). A generated wrapper exports the versioned
  Rusty ABI (`rusty_abi_version`, `rusty_entry`, `rusty_graphics_main`,
  `rusty_graphics_event`).
- **Toolchain executables:** run through `/system/bin/linker64 <path>` plus an
  `LD_PRELOAD` exec shim so nested processes (rustc → linker) also launch correctly.

**Toolchain release workflow (`toolchain-release.yml`, manual):** builds/repackages
the `aarch64-linux-android`-host `rustc`+`cargo`+NDK bundle, checksums it
(sha256), and uploads it as a GitHub Release asset. The app downloads, verifies,
and stages it under `filesDir/rusty/toolchain/<version>/`. This workflow is separate
from `android-ci.yml` because the toolchain bundle is large and changes rarely.

> Sourcing the Android-host `rustc` is the project's primary technical risk; see
> the design document (D6) for the evaluation order.

**Phase 2 toolchain jobs (2026-12-09):** `android-ci.yml` now has a
`toolchain-bundle` job that runs `tools/toolchain/make_bundle.py` for `aarch64`
and `x86_64` and uploads `rusty-toolchain-<abi>` artifacts (the app installs these
into `filesDir`). `toolchain-release.yml` is the manual, release-asset equivalent
(only dispatchable once present on the default branch).

## 7. Instrumented Tests

Ensure `app/build.gradle.kts` includes the required test dependencies:

```kotlin
dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
```

Example test location:

```text
app/src/androidTest/java/<package>/ExampleInstrumentedTest.kt
```

Example smoke test:

```kotlin
@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun appLaunches() {
        val context = InstrumentationRegistry
            .getInstrumentation()
            .targetContext

        assertNotNull(context.packageName)
    }
}
```

Required imports:

```kotlin
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
```

This is only a smoke test. Add Espresso or UI Automator tests for actual buttons, navigation, code editing, build execution, terminal output, and graphics viewport behavior.

For Rusty, add Rust-specific tests as well:

- Cargo unit tests for Rust modules.
- Build checks for the selected Android targets.
- Native integration tests where feasible.
- A wgpu smoke test that verifies adapter/device initialization.
- A rendering test that verifies the expected output on a supported device.

An `x86_64` emulator test does not replace physical ARM64 validation.

## 8. GitHub CLI from Android

Install GitHub CLI (`gh`) and Git, then authenticate:

```bash
gh auth login
gh auth status
```

Verify the repository remote:

```bash
git remote -v
gh repo view
```

List workflows:

```bash
gh workflow list
```

Manually trigger the workflow:

```bash
gh workflow run android-ci.yml --ref main
```

List recent runs:

```bash
gh run list --limit 5
```

Watch the latest run:

```bash
gh run watch
```

View failed logs:

```bash
gh run view --log-failed
```

Download the ARM64 APK:

```bash
mkdir -p artifacts/apk
gh run download -n android-arm64-apk -D artifacts/apk
```

Download test reports and screenshots:

```bash
mkdir -p artifacts/test-results
gh run download -n android-test-results -D artifacts/test-results
```

Rerun failed jobs:

```bash
gh run rerun --failed
```

## 9. Optional Helper Script

Create `scripts/ci-run.sh` to trigger the workflow and wait for its result:

```bash
#!/usr/bin/env bash
set -euo pipefail

WORKFLOW="${1:-android-ci.yml}"
BRANCH="${2:-main}"

gh workflow run "$WORKFLOW" --ref "$BRANCH"

sleep 3

RUN_ID="$(gh run list \
  --workflow "$WORKFLOW" \
  --branch "$BRANCH" \
  --limit 1 \
  --json databaseId \
  --jq '.[0].databaseId')"

if [[ -z "$RUN_ID" || "$RUN_ID" == "null" ]]; then
  echo "Could not find the workflow run."
  exit 1
fi

echo "Watching run: $RUN_ID"
gh run watch "$RUN_ID" --exit-status

mkdir -p artifacts/apk artifacts/test-results

gh run download "$RUN_ID" \
  -n android-arm64-apk \
  -D artifacts/apk

gh run download "$RUN_ID" \
  -n android-test-results \
  -D artifacts/test-results

echo "Finished. Results are in the artifacts/ directory."
```

Make it executable:

```bash
chmod +x scripts/ci-run.sh
```

Run it:

```bash
./scripts/ci-run.sh android-ci.yml main
```

This script assumes the workflow exists on the selected branch and `gh` is authenticated. For concurrent runs, select an explicit run ID to avoid downloading artifacts from the wrong run.

## 10. OpenCode Automation Loop

Recommended workflow:

```text
1. OpenCode modifies source code.
2. OpenCode runs relevant local checks.
3. Git commits and pushes to the working branch.
4. GitHub Actions starts.
5. OpenCode monitors the run with gh.
6. If the run fails:
   - retrieve relevant failure logs
   - analyze the cause
   - fix the source code
   - commit and push
   - rerun the pipeline
7. If the run succeeds:
   - download the ARM64 APK
   - download screenshots and test reports
   - inspect visual results
8. Report the final result.
```

Never create an unlimited automatic repair loop. Set a retry limit, such as a maximum of three repair iterations, then stop and report unresolved errors. Ask for approval before changing workflow permissions, secrets, or performing destructive operations.

### Agent instructions for OpenCode

```text
Use GitHub CLI (`gh`) to control the Android CI pipeline.

After changing code:
1. Run relevant local checks.
2. Review git diff and verify that no secrets are included.
3. Commit and push to the correct working branch.
4. Trigger android-ci.yml.
5. Wait for completion using gh run watch.
6. If the run fails, download and inspect the relevant logs.
7. Perform no more than 3 automatic repair iterations.
8. If successful, download android-arm64-apk and android-test-results.
9. Inspect test reports and screenshots if vision capabilities are available.
10. Report build status, test status, APK location, and remaining issues.

Never commit API keys or credentials to a public repository.
Never claim that visual testing passed unless the screenshots were actually inspected.
Never claim ARM64 has been validated solely because x86_64 emulator tests passed.
```

## 11. Public Repository Security

- Never commit API keys, access tokens, signing keystores, signing passwords, or `.env` files.
- Do not expose sensitive secrets to workflows triggered by untrusted pull requests.
- Use the minimum required permissions, such as `contents: read`, by default.
- Use dedicated secrets and a separate workflow for release signing.
- Do not upload private local files or personal configuration as artifacts.
- Remember that source code in a public repository is visible to everyone.
- Treat downloaded build artifacts and logs as potentially sensitive if they contain paths, identifiers, or other environment details.

## 12. Quotas and Usage Limits

Standard GitHub-hosted runners are free and unlimited for public repositories under the current policy. This applies to the standard `ubuntu-24.04-arm` runner used for the ARM64 build; it does not mean every GitHub-hosted product or larger runner is free. Artifact storage, retention, concurrency, and acceptable-use policies remain separate constraints.

Do not hard-code assumed artifact-storage or concurrency quotas into automation. Check the current GitHub billing, artifact, and Actions limits documentation for the account and repository because these policies can change.

## 13. Implementation Checklist

- [ ] Create a public GitHub repository.
- [ ] Push the Android project and Gradle Wrapper.
- [ ] Pin compatible JDK, AGP, Gradle, SDK, and NDK versions.
- [ ] Confirm the ARM64 build job uses `ubuntu-24.04-arm`.
- [ ] Confirm the emulator test job uses x64 `ubuntu-24.04`.
- [ ] Verify the build runner reports `aarch64` with `uname -m`.
- [ ] Decide and document Rust/Cargo/NDK integration.
- [ ] Add `.github/workflows/android-ci.yml`.
- [ ] Add at least one unit test.
- [ ] Add at least one instrumented Android test.
- [ ] Add Rust-specific target/build checks.
- [ ] Run the workflow manually using `gh`.
- [ ] Verify that the ARM64 APK artifact is produced.
- [ ] Verify that emulator tests pass.
- [ ] Verify that screenshots and Logcat are uploaded.
- [ ] Test the ARM64 APK on a physical ARM64 Android device.
- [ ] Connect the workflow to the OpenCode process.

---

**Design status:** This document is a baseline implementation template. It has not been validated against the actual Rusty repository. Treat the first workflow run as a configuration validation step. Adapt Gradle tasks, Rust target configuration, toolchain versions, and tests to the actual source code.
