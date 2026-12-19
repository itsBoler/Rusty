# Device test matrix

Physical device: **arm64-v8a** (Xiaomi 220333QAG, Android 12), release-signed APK (sideload,
in-place updates). **x86_64 is not tested by decision** (emulator-only, CI covers it).
"Build" is the release tag tested. Update this file after every device session.

Status values: **PASS**, **FAIL**, **NOT TESTED**.

| Area | Check | Status | Date | Build | Notes |
|---|---|---|---|---|---|
| Onboarding | Toolchain download → verify → install | PASS | 2026-12-13 | v0.2.4 | embedded SHA-256 verified |
| Updates | In-place update keeps the toolchain | PASS | 2026-12-16 | v0.2.6 | same release key |
| Updates | In-place update keeps the build cache | PASS | 2026-12-19 | v0.2.10 | "cache kept", "warm-up not needed", no new Slow builds |
| Home | Project list + templates | PASS | 2026-12-13 | v0.2.4 | |
| Editor | Syntax highlighting, line numbers | PASS | 2026-12-13 | v0.2.4 | |
| Editor | As-you-type word autocomplete | PASS | 2026-12-19 | v0.2.9 | user-verified |
| Editor | stdin forwarding | PASS | 2026-12-14 | v0.2.4 | "Your name?" → "Hello, boler!" |
| Editor | Compile/run duration in status | PASS | 2026-12-14 | v0.2.4 | |
| Logs | Structured diagnostics + tap-to-span | PASS | 2026-12-13 | v0.2.4 | |
| Logs | Raw/cargo JSON hidden by default; cache line on top | PASS | 2026-12-15 | v0.2.5 | |
| Builds | Offline build in airplane mode | PASS | 2026-12-14 | v0.2.4 | 2527 ms |
| Builds | Offline compile error, no refetch | PASS | 2026-12-14 | v0.2.4 | |
| Terminal | Stop a `loop {}` | PASS | 2026-12-19 | v0.2.10 | |
| Terminal | Panic status/location + stdout/stderr order | PASS | 2026-12-19 | v0.2.10 | `program panicked at src/main.rs:5:5 (exit code 2)` |
| Graphics | Panic caught + message/location | PASS | 2026-12-15 | v0.2.5 | |
| Graphics | `loop {}` waits for Stop; Stop works | PASS | 2026-12-19 | v0.2.10 | |
| Graphics | `std::process::abort()` reported | PASS | 2026-12-15 | v0.2.5 | signal 6 |
| Graphics | Stack overflow ends as crash, app survives | PASS | 2026-12-19 | v0.2.10 | native-crash status 11 |
| Graphics | Friendly SIGSEGV message | PASS | 2026-12-19 | v0.2.10 | `SIGSEGV, e.g. stack overflow or invalid memory access` |
| Graphics | Triangle renders/animates; Stop/Restart | PASS | 2026-12-15 | v0.2.5 | |
| Graphics | Rotation / Home / return | PASS | 2026-12-15 | v0.2.5 | |
| Cache | Warm-up after update; key/lock | PASS | 2026-12-16 | v0.2.8 | migration rebuild then reuse |
| Cache | Retry warm-up (no freeze) | PASS | 2026-12-17 | v0.2.8 | 801 ms, compiled=0, fresh=61 |
| Cache | Clear build cache + re-warm | PASS | 2026-12-17 | v0.2.8 | |
| Diagnostics | Screen sections, Copy/Share | PASS | 2026-12-19 | v0.2.10 | |
| Diagnostics | Last exits/crashes | PASS | 2026-12-19 | v0.2.10 | |
| Diagnostics | Background (importance ≥ 400) labelled "killed in background" | PASS | 2026-12-19 | v0.2.10 | `killed in background (low-memory)` / `(other)` |
| Builds | Foreground service keeps long builds alive when backgrounded | PASS | 2026-12-19 | v0.2.10 | "Rusty" ongoing notification appeared |
| Files (2.4) | File dropdown; New/Rename/Delete (confirmed) | PASS | 2026-12-19 | v0.2.9 | |
| Files (2.4) | Multi-file (`mod util;`) build/run | PASS | 2026-12-19 | v0.2.9 | prints 42 |
| Files (2.4) | Diagnostic opens its file + selects span | PASS | 2026-12-19 | v0.2.9 | |
| Files (2.4) | Path traversal rejected | PASS | 2026-12-19 | v0.2.9 | "Invalid path: src/../evil.rs" |
| Cargo.toml | Add dependency, terminal project | PASS | 2026-12-19 | v0.2.9 | cfg-if, ~1.4 s |
| Cargo.toml | **Add dependency, graphics keeps wgpu cache** | PASS | 2026-12-19 | v0.2.10 | `compiled=1, fresh=60`, 1644 ms; cfg-if fresh; was 67218 ms/compiled=9 in v0.2.9 |
| Settings (3.3) | Sizes, reinstall/remove toolchain, clear cache, free-space warning | PASS | 2026-12-19 | v0.2.10 | |
| v0.2.11 | Sizes/wrapper hash off the UI thread (“calculating…”) | NOT TESTED | — | v0.2.11 | script §1.1 |
| v0.2.11 | Recent Projects (+ rename/delete sync) | NOT TESTED | — | v0.2.11 | script §1.2 |
| v0.2.11 | Import project (SAF copy; validation; type detection) | NOT TESTED | — | v0.2.11 | script §1.3 |
| v0.2.11 | Settings CPU/RAM (main + `:gfx` PSS, main CPU) | NOT TESTED | — | v0.2.11 | script §1.4 |
| v0.2.11 | `onTrimMemory` (memo/log trim only) | NOT TESTED | — | v0.2.11 | script §1.5; trim not directly visible |
| Platform | Long session / low-memory recovery | NOT TESTED | — | v0.2.11 | script §2 (3.2 plan) |
| Performance | Cold start; cold/warm warm-up; cold/warm build; main PSS/CPU | NOT TESTED | — | v0.2.11 | script §3; targets PRD §8 |

## Observation (long session / low memory — NOT TESTED)

On v0.2.10 the `:gfx` process was killed in the background for low memory at 18:42:53 and
the main process at 18:47:19 while switching apps; Diagnostics correctly labelled both as
**killed in background** (importance 400), and the intentional stack overflows remained
`native-crash status=11, importance=100` (crash).

Expected recovery (to verify, not yet tested):
- A **killed build/warm-up does not resume**; relaunching and running again must work. The
  cache is safe: cargo's lock/fingerprints handle a partially written target, and the
  warm-up marker is only written after a successful build. The foreground service makes a
  background kill much less likely.
- A **killed `:gfx` while a graphics program runs** must return to the editor with a
  "killed in background (…)" outcome and Run again must work (same path as the crash tests,
  which already prove a dead `:gfx` leaves the editor alive and re-runnable).
- Long session: repeated builds/runs should not degrade; watch memory/GPU behavior.

## Still NOT TESTED

1. All v0.2.11 features (off-main sizes, Recent Projects, Import project, Settings CPU/RAM,
   `onTrimMemory`) — script in `docs/device-test-v0.2.11.md` §1.
2. Long-session / low-memory recovery — script §2.
3. Performance baselines (cold start, warm-up, builds, main PSS/CPU, `:gfx` PSS) — script
   §3; targets in PRD §8.
4. x86_64 device behavior — **not tested by decision** (emulator-only; CI covers it).