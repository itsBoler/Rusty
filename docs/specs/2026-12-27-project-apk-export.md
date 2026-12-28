# Project export as a standalone APK (P2-6)

**Date:** 2026-12-27
**Status:** implemented on-device repackaging (experimental; physical-device install pending)

## Feasibility check

Building an APK from scratch on the phone is not practical:

- The on-device toolchain contains `cargo`/`rustc`/`clang`/`lld`, but no Android SDK
  build tools (`aapt2`, `d8`, `zipalign`, `apksigner`), no JDK/Java compiler, and no
  Android framework resources. A standalone app still needs a binary manifest, a
  resources table, a DEX with an entry activity, and a signature.
- Shipping or downloading the Android build tools would add hundreds of megabytes and
  duplicate the toolchain-provisioning problem.

However, Rusty's own APK is **self-contained** (activity classes, resources, Compose UI,
native hosts and `librusty_runtime.so`). Repackaging the installed base APK is feasible
on-device with only standard JDK/Android crypto APIs:

1. Read the installed APK (`applicationInfo.sourceDir`) via `ZipFile`.
2. Rewrite the binary `AndroidManifest.xml` string pool to change the `package` attribute
   (all activity/application names were changed to absolute `org.rusty.app.*` names so they
   keep resolving under the new package). Package-scoped manifest entries added by
   AndroidX manifest merging — provider `authorities` and permission `name`s such as
   `org.rusty.app.androidx-startup` and
   `org.rusty.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` — are rewritten as well so the
   exported app can install next to Rusty; class names are left unchanged.
3. Add the compiled project cdylib as `lib/<abi>/libproject.so`, a marker asset
   `assets/rusty-export.json`, and project `assets/**` under `assets/rusty-project/`.
4. Strip old `META-INF` signature files (and the old APK Signing Block, by writing a fresh
   ZIP), then sign with a per-device RSA-2048 key stored in app-private storage using
   **APK Signature Scheme v2** (`ApkSigning.kt`; pure Kotlin, no apksigner).
5. At launch, `MainActivity` sees the marker asset before starting the editor:
   - graphics projects open the existing `GraphicsActivity` viewport (with touch,
     Stop/Restart, and `RUSTY_PROJECT_DIR` derived from the result path);
   - terminal projects run `librusty_runtime.so run --lib libproject.so` in a minimal
     standalone Compose screen with stdout/stderr, stdin, Stop and Restart.
   Project assets are extracted app-privately so the SDK's save-folder and asset APIs work.

## Resulting behaviour and limitations

- Each exported package gets a unique, stable ID
  `org.rusty.export.<sanitized-name>.h<hash>`; re-exporting the same project updates the
  same package (same on-device signing key).
- The APK is about the size of the Rusty APK (~25 MB) plus project size; the launcher label
  and icon come from Rusty's resources (the in-app header shows the project name).
- The exported app is self-contained: it does not need Rusty or a toolchain to run.
- Export is available from the editor overflow menu (**Export APK**), writes to
  `<project>/export/<name>.apk`, rebuilds if needed (including warm-up/cache handling),
  and holds the project busy registry so it cannot race Run.
- The installed base APK must be this Rusty build (it contains absolute manifest class
  names and the standalone-startup hook). Exporting from an old Rusty build is not
  supported.
- APKs are signed with APK Signature Scheme v2 (supported on Android 7+, minSdk 28);
  installation and visual/GPU behaviour still require physical-device validation.
