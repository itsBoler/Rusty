# Prebuilt wgpu rlibs + direct rustc — design

**Date:** 2026-12-12
**Status:** rejected by spike (on-device builds are not possible on this platform)
**Size:** project

## Intent / why

Approach A (on-device `cargo build` of a user wgpu crate) is blocked: Android
(targetSdk 35) forbids executing files in app data, so cargo cannot run crate
`build.rs` scripts (`Permission denied`), and it would equally fail to `dlopen`
proc-macro crates. This design removes cargo from the on-device graphics build:
the wgpu dependency graph is compiled **once in CI**, shipped as `.rlib`s in the
toolchain bundle, and the user's crate is compiled on-device by invoking **rustc
directly** against those rlibs — no build scripts, no proc-macros, no network.

## What already works

- Graphics **samples** render (built in CI, loaded via JNI/dlopen from
  `nativeLibraryDir`) — the viewport, lifecycle, and ABI are done.
- The toolchain bundle already ships the SDK sources and a CA bundle.
- `Builder`/`CargoCommand` build **terminal** projects (no deps, no build scripts).

## The fix

1. **CI**: build `rusty` (feature `wgpu`) + `rusty-wrapper` for
   `aarch64-linux-android` in **release**, and package the resulting
   `deps/*.rlib` into the bundle at `<prefix>/sdk/prebuilt/aarch64-linux-android/deps/`.
2. **App**: for a graphics project, instead of cargo, run:
   ```
   rustc --edition 2021 --crate-type cdylib --crate-name <name> \
         --target aarch64-linux-android src/lib.rs \
         -L dependency=<prebuilt deps> \
         --extern rusty=<librusty-*.rlib> \
         --extern rusty_wrapper=<librusty_wrapper-*.rlib> \
         -C linker=<librusty_linker.so> ... -o lib<name>.so
   ```
   rustc resolves the transitive deps from `-L dependency` (as cargo does).
3. Wire the graphics project type + Run back to this builder.

## Constraints / limitations to state honestly

- **No proc-macros in user code.** The template (`rusty_graphics_program!` is a
  `macro_rules!`) needs none; a user `#[derive(...)]` would need a proc-macro
  dylib, which can't load from app data. Documented as a limitation.
- rlibs must be built with the **same rustc** as the device (both 1.100.1) so
  metadata matches. They are.
- Bundle grows by the size of the prebuilt deps (measure; release keeps it smaller).

## Verification

- CI: bundle contains the prebuilt deps; app compiles; unit tests green.
- Device (the gate): create a graphics project, **Save & Run (graphics)**; it
  should compile fast (no wgpu fetch/compile) and render the triangle. Measure time.
- If rustc/direct-link proves unworkable on-device, revert this and keep the
  bundled demos (C); the finding is recorded either way.

## Approaches considered (rejected)

- **Patch cargo to run build scripts via `linker64`** — no hook exists for build
  script execution; proc-macro `dlopen` is blocked too.
- **Ship a prebuilt `target/` for cargo** — fingerprints embed absolute paths;
  cargo rebuilds and re-runs build scripts.
- **Lower `targetSdk`** — ruled out by the user.

## Result (2026-12-12): rejected

Implemented and tested on device. The bundle shipped the prebuilt rlibs and the app
compiled the user crate with `rustc` directly (no cargo, no build scripts) — but the
device rejected them:

```
error[E0514]: found crate `rusty_wrapper` compiled by an incompatible version of rustc
  note: crate `rusty_wrapper` compiled by rustc 1.100.1 (20ddd0171 2026-11-25)
  help: ... using this compiler (rustc 1.100.1 (20ddd0171 2026-11-25) (built from a source tarball))
```

The same commit hash is not enough: the on-device Termux rustc reports
`(built from a source tarball)`, which changes the rustc version hash, so rlibs from any
redistributable compiler (rustup/Official) are incompatible. Matching would require
building Rust from the source tarball in CI (≈1 h, fragile) — not worth it. **Reverted to
Approach C** (bundled demos). On-device user wgpu builds are not feasible on targetSdk 35.

## Superseded (2026-12-12): the real fix was targetSdk

The E0514 detour was unnecessary. The actual blocker was Android's **SELinux domain**,
which is selected by `targetSdkVersion`: `>= 29` denies `execute` on app-private files, so
cargo could not run crate `build.rs` scripts. Setting **`targetSdk = 28`** (the app's own
domain then permits it, as Termux relies on) makes `cargo` build wgpu on-device normally —
**verified: a user-authored wgpu project compiled on-device and rendered its triangle**.
No prebuilt rlibs, no direct-rustc path. Trade-off: cannot ship on Google Play (needs 33+).
