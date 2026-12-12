# User-authored wgpu programs — design

**Date:** 2026-12-11
**Status:** proposed (needs a decision + a device spike)
**Size:** project

## Intent / why

PRD §4.4's goal is to "let users create GPU-rendered applications and see their output
directly inside Rusty." Today the graphics viewport runs **bundled sample** `.so`s
(`libgfx_triangle.so` etc.); a **user-written** wgpu program cannot be built or run.
This closes that gap.

## What already works

- `GraphicsActivity` already renders any program path (`intent EXTRA_PROGRAM`) with
  Run/Stop/Restart, resize, and lifecycle — the viewport is done.
- The `rusty` SDK crate exposes `gfx::Context` + `run_wgpu`; `rusty-wrapper` provides
  the `rusty_graphics_program!` macro that exports the graphics ABI
  (`rusty_set_host_window`/`rusty_graphics_main`/`rusty_graphics_event`).
- The on-device toolchain (Termux Android-native `rust` + `cargo`, aarch64) builds a
  plain `cdylib` today for the terminal runner.

## The gap

A graphics program is a `cdylib` whose `Cargo.toml` depends on **`rusty` (feature
`wgpu`)** and **`rusty-wrapper`** — both **workspace-local** (not on crates.io) — and
transitively on **wgpu + naga + …** from crates.io. The current generated project has
**no dependencies**. To build a user wgpu crate on-device we must supply the SDK crates
and make wgpu buildable — and wgpu is **not** in the 467 MB toolchain bundle, so the
first build would fetch and compile it on-device (many crates, minutes, hundreds of MB).

## Approaches

- **A — graphics project type, wgpu compiled on-device (with a shared target cache).**
  Vendor `rusty`/`rusty-wrapper`/`rusty-abi` source into `filesDir`; generate a graphics
  `Cargo.toml`/`lib.rs`; build with a shared `CARGO_TARGET_DIR` so wgpu compiles once and
  is reused across projects. Matches the PRD exactly. Cost: a slow, storage-heavy **first**
  build (needs measurement); needs network on first build.
- **B — prebuilt wgpu shipped in the toolchain.** Build wgpu for `aarch64-linux-android`
  in CI, ship its `.rlib`s/metadata, and build user crates against them offline. Fast on
  the device, but fragile (must match cargo/rustc versions and source fingerprints) and a
  large bundle-size increase. Riskier than A.
- **C — templates only.** Ship a few wgpu example projects the user can edit, but don't
  build arbitrary user crates. Under-delivers §4.4.
- **D — defer.** Keep bundled samples; document the limitation. Honest but leaves the
  headline capability undone.

## Recommendation

**A**, validated by a **device spike**: add the graphics project type + a Run path into
`GraphicsActivity`, then measure the first on-device wgpu build (time + storage) on the
user's phone. If it is unacceptable, fall back to B or narrow scope. Do **not** commit to
B's artifact-shipping before the spike, because it trades a spike's uncertainty for
permanent bundle fragility.

## Open questions (need the user)

1. Is a **slow first build** (estimate before the spike: several minutes, a few hundred MB)
   acceptable on their device, or must it be near-instant (→ B)?
2. Should this be a **separate "Graphics" project type**, or a toggle on the existing
   project ("render with wgpu") that swaps the generated wrapper?

## Verification

- Build a user graphics project on-device; open the viewport; confirm the triangle (or the
  user's render) draws and Run/Stop/Restart work; measure first vs cached build time.
