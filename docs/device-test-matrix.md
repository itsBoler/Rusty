# Device test matrix

Physical device: **arm64-v8a** (Xiaomi 220333QAG, Android 12), release-signed APK (sideload,
in-place updates). **x86_64 is not tested by decision** (emulator-only, CI covers it).
"Build" is the release tag tested. Update this file after every device session.

Status values: **PASS**, **FAIL**, **PENDING**, **NOT TESTED**.

| Area | Check | Status | Date | Build | Notes |
|---|---|---|---|---|---|
| Onboarding | Toolchain download → verify → install | PASS | 2026-12-13 | v0.2.4 | embedded SHA-256 verified |
| Updates | In-place update keeps the toolchain | PASS | 2026-12-16 | v0.2.6 | same release key |
| Updates | In-place update keeps the build cache | PASS | 2026-12-19 | v0.2.10 | "cache kept", "warm-up not needed", no new Slow builds |
| Updates | In-place update v0.2.10 → v0.2.11 keeps the build cache | PASS | 2026-12-20 | v0.2.11 | "cache kept", "warm-up not needed" (script §0) |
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
| v0.2.11 | Sizes/wrapper hash off the UI thread (“calculating…”) | PASS | 2026-12-20 | v0.2.11 | script §1.1; values appear, UI responsive |
| v0.2.11 | Recent Projects (+ rename/delete sync) | PASS | 2026-12-20 | v0.2.11 | script §1.2 |
| v0.2.11 | Import project (SAF copy; validation; type detection) | PASS | 2026-12-20 | v0.2.11 | script §1.3 |
| v0.2.11 | Settings CPU/RAM (main + `:gfx` PSS, main CPU) | PASS | 2026-12-20 | v0.2.11 | script §1.4 |
| v0.2.11 | `onTrimMemory` (memo/log trim only) | PASS | 2026-12-20 | v0.2.11 | script §1.5; no-regression check only, the trim itself is not observable |
| 3.2 / 2.1 | Background build/warm-up survives >5 min in background | PASS | 2026-12-20 | v0.2.11 | script §2.1, as reported by the tester |
| 3.2 / 2.2 | Killed build recovers on relaunch; labelled killed in background | PASS | 2026-12-20 | v0.2.11 | script §2.2, as reported by the tester |
| 3.2 / 2.3 | Killed `:gfx` returns to the editor; Run again works | PASS | 2026-12-20 | v0.2.11 | script §2.3, as reported by the tester; exact status text not recorded |
| 3.2 / 2.4 | Long session (~20 build/run cycles) | PASS | 2026-12-20 | v0.2.11 | script §2.4, as reported by the tester |
| 3.2 / 2.5 | Low storage warning / build behavior | PASS | 2026-12-20 | v0.2.11 | script §2.5 (optional), as reported by the tester |
| Performance 3.1 | Cold start | PENDING | — | v0.2.11 | benchmark on hold, not cancelled; script §3 |
| Performance 3.2 | Warm-up cold (Clear cache → auto warm-up) | PENDING | — | v0.2.11 | benchmark on hold, not cancelled; script §3 |
| Performance 3.3 | First graphics build from cleared cache | PENDING | — | v0.2.11 | benchmark on hold, not cancelled; script §3 |
| Performance 3.4 | Warm project build | PENDING | — | v0.2.11 | benchmark on hold, not cancelled; script §3 |
| Performance 3.5 | Warm-up warm (Retry with warm cache) | PENDING | — | v0.2.11 | benchmark on hold, not cancelled; script §3 |
| Performance 3.6 | Main-process PSS / idle CPU | PASS | 2026-12-20 | v0.2.11 | **within target, value not recorded** (< 150 MB, < 5%); main process only |
| Performance 3.7 | `:gfx`-process PSS | PENDING | — | v0.2.11 | no target yet; benchmark on hold, not cancelled; script §3 |

| MCP | M1 transport/auth/status baseline | PASS | 2026-12-20 | v0.3.1-m1 | 27 M1 checks + manual M1 |
| MCP | M2a/M2b projects/files/UI safety | PASS | 2026-12-22 | v0.3.4-m2b2 | cumulative M2b + manual |
| MCP | M3a/M3b build/run/diagnostics/analyzer | PASS | 2026-12-23 | v0.3.5-m3a1 / v0.3.6-m3b2 | cumulative M3a/M3b + manual |
| MCP | M4 headless graphics | PASS | 2026-12-24 | v0.3.7-m4 | cumulative M4 + manual M4-M1..M4; light-triangle concurrency only |
| MCP | M5 benchmarks | PASS | 2026-12-24 | v0.3.8-m5 | cumulative M5 PASS=115 + manual M5/M4/M3a |
| MCP | M6 hardening (soak/low-memory/matrix/settings) | PASS | 2026-12-25 | v0.3.9-m6 | cumulative `run.sh all` PASS=123; 30-min soak; manual M6/M5/M4/M3a PASS; see `docs/device-test-mcp-m6.md` |
| MCP | M6 x86_64 physical-device behavior | NOT TESTED | — | — | by decision; emulator CI only; scheduled after M6 |

## Observation (long session / low memory — PASS, v0.2.11)

On v0.2.10 the `:gfx` process was killed in the background for low memory at 18:42:53 and
the main process at 18:47:19 while switching apps; Diagnostics correctly labelled both as
**killed in background** (importance 400). That observation led to the §2 recovery script.

On v0.2.11 (2026-12-20) sections 2.1–2.5 were run: background build survival, killed-build
recovery, killed-`:gfx` recovery (returned to the editor), a ~20-cycle long session and the
optional low-storage check all **PASS as reported by the tester**. Exact status text and
timings were not recorded.

## PENDING / Still NOT TESTED

1. Performance benchmark 3.1–3.5 and 3.7 — **PENDING** (benchmark on hold, not cancelled).
   The plan is `docs/device-test-v0.2.11.md` §3; 3.6 passed **within target, value not
   recorded**.
2. x86_64 device behavior — **NOT TESTED by decision** (emulator-only; CI covers it).