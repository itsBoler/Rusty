# Android CI/CD Workflow --- ARM64 + Automated Testing

Dokumen ini merancang pipeline Android berbasis **GitHub Actions +
GitHub CLI (`gh`) + OpenCode**. Pengembangan dan kontrol dapat dilakukan
dari HP Android; build dan pengujian berjalan pada runner GitHub.

## 1. Tujuan

Pipeline harus dapat:

1.  Menerima source code dari repository GitHub publik.
2.  Membangun APK release untuk `arm64-v8a`.
3.  Menjalankan unit test.
4.  Menjalankan instrumented UI test pada Android Emulator `x86_64`.
5.  Mengambil screenshot dan Logcat sebagai artifact.
6.  Mengunduh hasil menggunakan GitHub CLI.
7.  Memberikan log dan screenshot kepada OpenCode untuk dianalisis.
8.  Mengulang pipeline setelah perbaikan kode.

> Penting: emulator `x86_64` menguji build/test yang ditujukan untuk
> emulator. Itu tidak membuktikan bahwa binary native `arm64-v8a`
> berjalan benar. APK ARM64 final perlu diuji juga pada perangkat ARM64
> fisik.

## 2. Arsitektur

``` text
Android phone
  └── OpenCode + model/API pilihan
        ├── edit source code
        ├── run tests locally when possible
        └── Git + GitHub CLI
              ├── push source
              ├── trigger GitHub Actions
              ├── watch run and read logs
              └── download artifacts
                    └── APK / test reports / screenshots

GitHub Actions
  ├── Job A: build ARM64 release APK
  └── Job B: unit tests + x86_64 emulator instrumentation tests
```

OpenCode tetap menjadi AI agent. GitHub Actions hanya menjadi mesin
build/test. GitHub CLI mengendalikan workflow dan artifact.

## 3. Persyaratan repository

Contoh struktur:

``` text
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

Asumsi: - Modul Android bernama `app`. - Gradle Wrapper (`./gradlew`)
sudah ada dan committed. - `assembleRelease` menghasilkan APK. -
`testDebugUnitTest` menjalankan unit tests. -
`connectedDebugAndroidTest` menjalankan instrumented tests. - Android
test runner telah dikonfigurasi.

Jika nama modul atau task berbeda, sesuaikan workflow.

## 4. Workflow GitHub Actions

Buat `.github/workflows/android-ci.yml`:

``` yaml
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
    runs-on: ubuntu-24.04
    timeout-minutes: 45

    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Setup Java
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: ${{ env.JAVA_VERSION }}

      - name: Setup Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Setup Android SDK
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

      - name: Setup Java
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: ${{ env.JAVA_VERSION }}

      - name: Setup Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Unit tests
        run: |
          chmod +x ./gradlew
          ./gradlew --no-daemon testDebugUnitTest

      - name: Android Emulator tests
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

### Catatan tentang workflow

-   `build-arm64` dan `emulator-test` berjalan paralel. Keduanya menguji
    source yang sama, tetapi bukan berarti emulator menguji APK ARM64
    yang dibangun pada job pertama.
-   Emulator menggunakan `x86_64`. Ini cocok untuk tes Android UI dan
    logic yang dapat berjalan pada emulator.
-   Screenshot diambil setelah rangkaian tes selesai. Untuk screenshot
    per layar atau per langkah, buat instrumented test yang secara
    eksplisit mengambil screenshot.
-   Job emulator mungkin memerlukan KVM/virtualization yang tersedia
    pada runner. Jika runner atau konfigurasi tertentu tidak menyediakan
    akselerasi yang dibutuhkan, emulator bisa gagal start atau berjalan
    lambat.
-   Pastikan versi Gradle, Android Gradle Plugin (AGP), JDK, compile
    SDK, dan NDK sesuai dengan proyek. Angka di atas adalah baseline
    contoh, bukan jaminan cocok untuk semua proyek.
-   Untuk proyek Rust/C++ gunakan konfigurasi NDK/CMake atau cargo-ndk
    yang memang dibutuhkan proyek. Memasang NDK saja tidak otomatis
    membangun library Rust/C++.

## 5. Konfigurasi ABI untuk proyek native

Untuk proyek yang menggunakan C/C++ NDK, pada `app/build.gradle.kts`:

``` kotlin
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

Jika proyek tidak memiliki native library, `abiFilters` mungkin tidak
diperlukan. APK Kotlin/Java murni biasanya tidak dibatasi ke satu ABI
dengan cara yang sama.

Untuk membuat build khusus emulator x86_64, gunakan:

``` bash
./gradlew assembleDebug -PtargetAbis=x86_64
```

Build ARM64 release:

``` bash
./gradlew assembleRelease -PtargetAbis=arm64-v8a
```

Jangan menganggap `-PtargetAbis` otomatis berpengaruh jika konfigurasi
Gradle proyek tidak membaca properti tersebut.

## 6. Instrumented test

Pastikan `app/build.gradle.kts` memiliki dependensi pengujian yang
sesuai:

``` kotlin
dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
```

Contoh lokasi test:

``` text
app/src/androidTest/java/<package>/ExampleInstrumentedTest.kt
```

Contoh tes sederhana:

``` kotlin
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

Tambahkan import berikut pada file test:

``` kotlin
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
```

Tes ini hanya contoh smoke test. Tambahkan Espresso/UI Automator untuk
menguji tombol, navigasi, input, dan alur aplikasi yang sebenarnya.

## 7. GitHub CLI dari HP

Instal GitHub CLI (`gh`) dan Git, lalu autentikasi:

``` bash
gh auth login
gh auth status
```

Pastikan repository remote sudah benar:

``` bash
git remote -v
gh repo view
```

Lihat workflow:

``` bash
gh workflow list
```

Jalankan workflow secara manual:

``` bash
gh workflow run android-ci.yml --ref main
```

Lihat run terbaru:

``` bash
gh run list --limit 5
```

Pantau run:

``` bash
gh run watch
```

Lihat log kegagalan:

``` bash
gh run view --log-failed
```

Unduh APK:

``` bash
mkdir -p artifacts/apk
gh run download -n android-arm64-apk -D artifacts/apk
```

Unduh laporan dan screenshot:

``` bash
mkdir -p artifacts/test-results
gh run download -n android-test-results -D artifacts/test-results
```

Ulangi job yang gagal:

``` bash
gh run rerun --failed
```

## 8. Script helper opsional

Buat `scripts/ci-run.sh` untuk memicu workflow dan menunggu hasilnya:

``` bash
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
  echo "Tidak dapat menemukan workflow run."
  exit 1
fi

echo "Memantau run: $RUN_ID"
gh run watch "$RUN_ID" --exit-status

mkdir -p artifacts/apk artifacts/test-results

gh run download "$RUN_ID" \
  -n android-arm64-apk \
  -D artifacts/apk

gh run download "$RUN_ID" \
  -n android-test-results \
  -D artifacts/test-results

echo "Selesai. Hasil ada di folder artifacts/."
```

Jadikan executable:

``` bash
chmod +x scripts/ci-run.sh
```

Jalankan:

``` bash
./scripts/ci-run.sh android-ci.yml main
```

Script ini mengasumsikan workflow sudah ada di branch yang dipilih dan
`gh` sudah login. Untuk penggunaan paralel oleh banyak orang, pilih run
ID secara eksplisit agar tidak salah mengambil run.

## 9. Siklus otomatis OpenCode

Siklus yang disarankan:

``` text
1. OpenCode mengubah source code
2. OpenCode menjalankan pemeriksaan lokal
3. Git commit dan push ke branch kerja
4. GitHub Actions berjalan
5. OpenCode memantau status dengan gh
6. Jika gagal:
   - ambil log gagal
   - analisis penyebab
   - perbaiki source
   - commit dan push
   - jalankan ulang pipeline
7. Jika berhasil:
   - unduh APK ARM64
   - unduh screenshot dan laporan tes
   - analisis hasil visual
8. Laporkan hasil akhir kepada pengguna
```

Jangan membuat loop perbaikan tanpa batas. Terapkan batas percobaan,
misalnya maksimal 3 iterasi, lalu berhenti dan laporkan error yang belum
terselesaikan. Minta persetujuan sebelum mengubah workflow, permission,
secret, atau melakukan operasi destruktif.

### Instruksi agent yang bisa ditempel ke OpenCode

``` text
Gunakan GitHub CLI (`gh`) untuk mengendalikan pipeline Android CI.

Setelah perubahan kode:
1. Jalankan pemeriksaan lokal yang relevan.
2. Periksa git diff dan pastikan tidak ada secret.
3. Commit dan push ke branch kerja yang benar.
4. Jalankan workflow android-ci.yml.
5. Tunggu hasil menggunakan gh run watch.
6. Jika gagal, unduh dan baca log yang relevan.
7. Lakukan maksimal 3 iterasi perbaikan otomatis.
8. Jika berhasil, unduh artifact android-arm64-apk dan
   android-test-results.
9. Periksa laporan tes dan screenshot jika model vision tersedia.
10. Laporkan status build, test, lokasi APK, dan masalah tersisa.

Jangan pernah menaruh API key atau credential dalam repository publik.
Jangan mengklaim tes visual berhasil jika screenshot tidak diperiksa.
Jangan mengklaim ARM64 tervalidasi hanya karena tes emulator x86_64 lulus.
```

## 10. Keamanan repository publik

-   Jangan commit API key, token, keystore, password signing, atau file
    `.env`.
-   Jangan menjalankan workflow dari pull request tidak tepercaya dengan
    secret yang sensitif.
-   Gunakan `permissions: contents: read` sebagai default minimum.
-   Untuk release signing, gunakan secret khusus dan workflow terpisah.
-   Jangan mengunggah file lokal atau konfigurasi pribadi sebagai
    artifact.
-   Ingat bahwa source code pada repository publik dapat dibaca siapa
    saja.

## 11. Kuota dan batas penggunaan

GitHub Free memberikan kuota berbeda untuk repository publik dan privat.
Runner standar GitHub-hosted pada repository publik tidak dikenai biaya
menit Actions, tetapi penyimpanan artifact, batas konkurensi, dan
kebijakan penggunaan tetap berlaku. Periksa halaman billing GitHub untuk
ketentuan terbaru akunmu.

## 12. Checklist implementasi

-   [ ] Buat repository GitHub publik.
-   [ ] Push proyek Android dan Gradle Wrapper.
-   [ ] Sesuaikan versi JDK, AGP, Gradle, SDK, NDK dengan proyek.
-   [ ] Tambahkan `.github/workflows/android-ci.yml`.
-   [ ] Tambahkan minimal satu unit test.
-   [ ] Tambahkan minimal satu instrumented test.
-   [ ] Jalankan workflow manual dengan `gh`.
-   [ ] Pastikan artifact APK ARM64 terbuat.
-   [ ] Pastikan emulator test berhasil.
-   [ ] Pastikan screenshot dan Logcat terunggah.
-   [ ] Hubungkan proses ini dengan OpenCode.

------------------------------------------------------------------------

**Status rancangan:** siap dijadikan baseline implementasi, tetapi belum
diverifikasi pada repository proyek tertentu. Build pertama harus
dianggap sebagai validasi konfigurasi; sesuaikan task Gradle, versi
toolchain, dan pengujian dengan source code aktual.
