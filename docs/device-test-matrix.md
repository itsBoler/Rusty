# Device test matrix

Physical device: ARM64 Android, release-signed APK (sideload, in-place updates).
"Build" is the release tag tested. Update this file after every device session.

Status values: **PASS**, **FAIL**, **NOT TESTED**.

| Area | Check | Status | Date | Build | Notes |
|---|---|---|---|---|---|
| Onboarding | Toolchain download → verify → install | PASS | 2026-12-13 | v0.2.4 | embedded SHA-256 verified |
| Updates | In-place update keeps the toolchain | PASS | 2026-12-16 | v0.2.6 | same release key |
| Updates | **In-place update keeps the build cache** | PASS | 2026-12-19 | v0.2.9 | "warm-up not needed", no new Slow builds entry |
| Home | Project list + templates | PASS | 2026-12-13 | v0.2.4 | |
| Editor | Syntax highlighting, line numbers | PASS | 2026-12-13 | v0.2.4 | |
| Editor | As-you-type word autocomplete | PASS | 2026-12-19 | v0.2.9 | user-verified |
| Editor | stdin forwarding | PASS | 2026-12-14 | v0.2.4 | "Your name?" → "Hello, boler!" |
| Editor | Compile/run duration in status | PASS | 2026-12-14 | v0.2.4 | |
| Logs | Structured diagnostics + tap-to-span | PASS | 2026-12-13 | v0.2.4 | |
| Logs | Raw/cargo JSON hidden by default; cache line on top | PASS | 2026-12-15 | v0.2.5 | |
| Builds | Offline build in airplane mode | PASS | 2026-12-14 | v0.2.4 | 2527 ms |
| Builds | Offline compile error, no refetch | PASS | 2026-12-14 | v0.2.4 | |
| Terminal | Stop a `loop {}` | PASS | 2026-12-19 | v0.2.9 | |
| Terminal | **Panic UX: status/location + stdout/stderr order** | NOT TESTED | — | v0.2.10 | fix in v0.2.10 |
| Graphics | Panic caught + message/location | PASS | 2026-12-15 | v0.2.5 | |
| Graphics | `loop {}` waits for Stop; Stop works | PASS | 2026-12-19 | v0.2.9 | |
| Graphics | `std::process::abort()` reported | PASS | 2026-12-15 | v0.2.5 | signal 6 |
| Graphics | Stack overflow ends as crash, app survives | PASS | 2026-12-19 | v0.2.9 | `:gfx` native-crash status 11 |
| Graphics | **Friendly SIGSEGV message** | NOT TESTED | — | v0.2.10 | fix in v0.2.10 |
| Graphics | Triangle renders/animates; Stop/Restart | PASS | 2026-12-15 | v0.2.5 | |
| Graphics | Rotation / Home / return | PASS | 2026-12-15 | v0.2.5 | |
| Cache | Warm-up after update; key/lock | PASS | 2026-12-16 | v0.2.8 | migration rebuild then reuse |
| Cache | Retry warm-up (no freeze) | PASS | 2026-12-17 | v0.2.8 | 801 ms, compiled=0, fresh=61 |
| Cache | Clear build cache + re-warm | PASS | 2026-12-17 | v0.2.8 | |
| Diagnostics | Screen sections, Copy/Share | PASS | 2026-12-19 | v0.2.9 | |
| Diagnostics | Last exits/crashes | PASS | 2026-12-19 | v0.2.9 | |
| Diagnostics | Background (importance ≥ 400) labelled "killed in background" | NOT TESTED | — | v0.2.10 | fix in v0.2.10 |
| Diagnostics | Foreground service keeps long builds alive when backgrounded | NOT TESTED | — | v0.2.10 | new in v0.2.10 |
| Files (2.4) | File dropdown; New/Rename/Delete (confirmed) | PASS | 2026-12-19 | v0.2.9 | |
| Files (2.4) | Multi-file (`mod util;`) build/run | PASS | 2026-12-19 | v0.2.9 | prints 42 |
| Files (2.4) | Diagnostic opens its file + selects span | PASS | 2026-12-19 | v0.2.9 | |
| Files (2.4) | Path traversal rejected | PASS | 2026-12-19 | v0.2.9 | "Invalid path: src/../evil.rs" |
| Cargo.toml | Add dependency, terminal project | PASS | 2026-12-19 | v0.2.9 | cfg-if, ~1.4 s |
| Cargo.toml | Add dependency, **graphics** keeps wgpu cache | FAIL → fix pending | 2026-12-19 | v0.2.9 | recompiled wgpu/naga (lock re-resolution) |
| Cargo.toml | Add dependency, graphics: v0.2.10 fix | NOT TESTED | — | v0.2.10 | canonical lock seeding/reset |
| Platform | Long session / low memory | NOT TESTED | — | — | |
| Settings (3.3) | Sizes, reinstall/remove toolchain, clear cache, free-space warning | NOT TESTED | — | v0.2.10 | new in v0.2.10 |

## Still NOT TESTED (to confirm on device)

1. Terminal panic status/location and stdout/stderr arrival order (v0.2.10).
2. Friendly SIGSEGV text for `:gfx` native crashes (v0.2.10).
3. Background-kill labelling (importance ≥ 400) and the foreground build service (v0.2.10).
4. **Adding `cfg-if` to a graphics project keeps the wgpu cache** (v0.2.10 fix).
5. Settings (3.3): toolchain/cache sizes, reinstall/remove toolchain, clear cache, free-space warning.
6. Long session / low-memory behavior.