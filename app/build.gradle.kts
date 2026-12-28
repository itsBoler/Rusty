import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ABIs to package. Override with -PtargetAbis=x86_64 for emulator test builds.
val targetAbis: List<String> = providers.gradleProperty("targetAbis")
    .orElse("arm64-v8a")
    .get()
    .split(",")
    .map(String::trim)
    .filter(String::isNotEmpty)

android {
    namespace = "org.rusty.app"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "org.rusty.app"
        // Lowered from 31/35 on purpose: the SELinux domain for an app is chosen by
        // targetSdkVersion, and targetSdk >= 29 denies `execute` on app_data_file, which
        // blocks cargo running crate build scripts on-device. targetSdk 28 maps to a domain
        // that permits it (as Termux relies on). Trade-off: cannot ship on Play (needs 33+).
        minSdk = 28
        targetSdk = 28
        versionCode = providers.gradleProperty("VERSION_CODE").orElse("1").get().toInt()
        versionName = providers.gradleProperty("VERSION_NAME").orElse("0.0.0-dev").get()

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Expected SHA-256 of the aarch64 toolchain bundle, embedded at build time by the
        // release workflow (item 1.2 verifies the download against this, not a fetched sums file).
        val bundleSha = providers.gradleProperty("BUNDLE_SHA256").orElse("").get()
        buildConfigField("String", "TOOLCHAIN_BUNDLE_SHA256", "\"$bundleSha\"")
        val bundleUrl = providers.gradleProperty("BUNDLE_URL").orElse("").get()
        buildConfigField("String", "TOOLCHAIN_BUNDLE_URL", "\"$bundleUrl\"")

        ndk {
            abiFilters.clear()
            abiFilters.addAll(targetAbis)
        }
    }

    signingConfigs {
        // Fixed debug keystore so consecutive CI debug APKs share one signature and
        // install OVER the previous build (preserving filesDir, e.g. the toolchain).
        // This is a throwaway debug key, not for release.
        getByName("debug") {
            storeFile = rootProject.file("keystore/rusty-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // Real release key, supplied by CI from GitHub Secrets (never committed).
        // When absent, release builds fall back to the debug key so local/CI APKs stay
        // installable; releases (Phase 1.4) always provide it.
        val releaseStoreFile: String? = System.getenv("RELEASE_KEYSTORE_FILE")
            ?: project.findProperty("RELEASE_KEYSTORE_FILE")?.toString()
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = System.getenv("RELEASE_STORE_PASSWORD")
                    ?: project.findProperty("RELEASE_STORE_PASSWORD")?.toString()
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                    ?: project.findProperty("RELEASE_KEY_ALIAS")?.toString()
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
                    ?: project.findProperty("RELEASE_KEY_PASSWORD")?.toString()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            if (signingConfigs.findByName("release") == null) {
                logger.warn(
                    "WARNING: RELEASE_KEYSTORE_FILE is not set; the release APK is DEBUG-signed " +
                        "and must NOT be published. Releases are signed only by the release workflow.",
                )
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // targetSdk 28 is intentional (see defaultConfig): silence the fatal
        // "ExpiredTargetSdkVersion" check that otherwise fails lintVitalRelease.
        disable += "ExpiredTargetSdkVersion"
    }

    // Extract packaged native libraries to an executable location on install.
    // Required because Rusty executes librusty_runtime.so from nativeLibraryDir.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    sourceSets["main"].jniLibs.srcDirs("src/main/jniLibs")
}

kotlin {
    jvmToolchain(17)
}

// --- Vendored Rusty SDK packaged as APK assets -----------------------------
// The user's program is compiled on-device against `<toolchain>/sdk`. The toolchain is
// kept across app updates, so SDK fixes (panic catching, heartbeat/outcome reporting)
// ship as assets and are synced into the installed toolchain by SdkAssets at build time —
// no ~470 MB re-download. Manifests MUST match tools/toolchain/make_bundle.py.
val sdkCrates = listOf("rusty-abi", "rusty-wrapper", "rusty")
val sdkManifests = mapOf(
    "rusty-abi" to """
        [package]
        name = "rusty-abi"
        version = "0.1.0"
        edition = "2021"
        license = "MIT OR Apache-2.0"
        description = "Stable execution ABI shared between Rusty and compiled user programs."

        [lib]
        path = "src/lib.rs"
    """.trimIndent() + "\n",
    "rusty-wrapper" to """
        [package]
        name = "rusty-wrapper"
        version = "0.1.0"
        edition = "2021"
        license = "MIT OR Apache-2.0"
        description = "Generated-wrapper macro exposing the Rusty execution ABI for user programs."

        [dependencies]
        rusty-abi = { path = "../rusty-abi" }
        rusty = { path = "../rusty" }
    """.trimIndent() + "\n",
    "rusty" to """
        [package]
        name = "rusty"
        version = "0.1.0"
        edition = "2021"
        license = "MIT OR Apache-2.0"
        description = "Rusty SDK: user-facing API for programs run inside Rusty (including graphics)."

        [features]
        default = []
        wgpu = ["dep:wgpu", "dep:pollster"]

        [dependencies]
        rusty-abi = { path = "../rusty-abi" }
        wgpu = { version = "31.0.1", optional = true }
        pollster = { version = "0.3", optional = true }
    """.trimIndent() + "\n",
)
val sdkAssetsDir = layout.buildDirectory.dir("generated/rustySdk")
val syncSdkAssets = tasks.register("syncSdkAssets") {
    val repoCrates = rootProject.layout.projectDirectory.dir("rust/crates")
    inputs.dir(repoCrates)
    outputs.dir(sdkAssetsDir)
    doLast {
        val root = sdkAssetsDir.get().asFile
        root.deleteRecursively()
        for (name in sdkCrates) {
            val src = File(repoCrates.asFile, "$name/src")
            require(src.isDirectory) { "SDK crate sources not found: $src" }
            val dst = File(root, "sdk/$name")
            src.copyRecursively(File(dst, "src"), overwrite = true)
            File(dst, "Cargo.toml").writeText(sdkManifests.getValue(name))
        }
    }
}
android.sourceSets.getByName("main").assets.srcDir(sdkAssetsDir.get().asFile)
tasks.named("preBuild").configure { dependsOn(syncSdkAssets) }

// --- Standard winit template packaged for the Phase 0 developer POC ---
val standardTemplateAssetsDir = layout.buildDirectory.dir("generated/rustyStandardTemplate")
val syncStandardTemplate = tasks.register("syncStandardTemplate") {
    val repoStandard = rootProject.layout.projectDirectory.dir("rust/templates/standard")
    inputs.dir(repoStandard)
    outputs.dir(standardTemplateAssetsDir)
    doLast {
        val root = standardTemplateAssetsDir.get().asFile
        root.deleteRecursively()
        for (rel in listOf("Cargo.toml", "src/main.rs", "src/lib.rs")) {
            val src = File(repoStandard.asFile, rel)
            require(src.isFile) { "Standard template file missing: $src" }
            val dst = File(root, "standard-template/$rel")
            dst.parentFile?.mkdirs()
            src.copyTo(dst, overwrite = true)
        }
    }
}
android.sourceSets.getByName("main").assets.srcDir(standardTemplateAssetsDir.get().asFile)
tasks.named("preBuild").configure { dependsOn(syncStandardTemplate) }
tasks.matching {
    it.name.startsWith("merge") && it.name.endsWith("Assets")
}.configureEach { dependsOn(syncStandardTemplate) }
// Ensure the generated assets exist before any variant merges them (preBuild ordering is
// not guaranteed for every merge*Assets task across AGP versions).
tasks.matching {
    it.name.startsWith("merge") && it.name.endsWith("Assets")
}.configureEach { dependsOn(syncSdkAssets) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Termux terminal emulator + view (Phase 3b choice): real PTY shell via libtermux.so.
    // Vendored AARs keep CI/offline builds deterministic; see NOTICE for license.
    implementation(files("libs/terminal-emulator-v0.118.3.aar"))
    implementation(files("libs/terminal-view-v0.118.3.aar"))

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")

    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.09.03"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
