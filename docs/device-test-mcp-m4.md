# Device test checklist — MCP Phase M4

**Status:** **DESIGN / TEST PLAN ONLY (2026-12-24)** — no M4 production code yet; no
device PASS. This checklist is the planned manual gate for the signed `v0.3.7-m4` build.
**Baseline:** M1 APPROVED `v0.3.1-m1`; M2a APPROVED `v0.3.2-m2a`; M2b APPROVED
`v0.3.4-m2b2`; M3a APPROVED `v0.3.5-m3a1`; M3b APPROVED `v0.3.6-m3b2`.
**Design:** `docs/specs/2026-12-24-mcp-server-m4-design.md`.
**Spike:** `docs/mcp/spikes/offscreen-readback.md` — ImageReader offscreen readback in
`:gfx` PASS on arm64 test device (unmodified `libgfx_triangle.so`).

Device: Xiaomi 220333QAG, Android 12 (API 31), arm64-v8a. Client: OpenCode 2.5.1 in Acode
Alpine. Prerequisite: toolchain with `rust-analyzer`/`rust-src` installed (M3b toolchain
is sufficient; no toolchain reinstall needed for M4).

## 1. Automated — cumulative `scripts/mcp-test/run.sh m4`

```sh
sh scripts/mcp-test/write-opencode-config.sh --check
. ~/.rusty-mcp.env
sh scripts/mcp-test/run.sh m4
```

`run.sh m4` is cumulative: M1 (including the 10-minute background timer/screen-off
prompt), M2a, M2b test mode (ON/OFF/ON, two-step Disable AI access → wait server stopped
→ Enable AI access), M3a build/run/diagnostics, M3b rust-analyzer, then
`m4_checks.py` (`M4-01..M4-17`, `M4-CLEANUP`, `M4-18` token self-check) while test mode is ON.
Report: `mcp-report-m4-<version>-<abi>-<timestamp>.md`.

Automated M4 rows (see design §9.1): tools list + graphics `run` accepted; triangle
screenshot PNG/readback/saved path; custom size/time/frame parameters; limits and
validation (`size_too_large`, `invalid_argument`, `project_not_graphics`,
`build_required`); panic clean error; loop timeout clean error; SIGSEGV clean crash error
+ reason; `get_frame_stats` fixed equal measurement window FPS + start-to-start interval
percentiles; headless graphics `run` + `stop` + busy release; `get_gfx_status`
visible/headless states + crash reason; headless `/test/ui` unchanged; sanitization/no
token; busy/conflict; M4-15 concurrency check; memory/size caps (M4-17); cleanup (M4-14);
report token self-check (M4-18).

**Taps for `run.sh m4`:** same M2/M3 test-mode prompts (ON test mode → screen OFF for the
10-minute timer + `y`/`n` → OFF test mode → ON test mode → tap **Disable AI access (MCP)**
and wait → tap **Enable AI access (MCP)**). No other automated-script UI taps.

## 2. Manual checklist — `scripts/mcp-test/manual-m4.sh` (state-driven, no fixed timers)

The script runs while MCP test mode is ON, shows the current step in Rusty's TEST MODE
banner via `/test/fixture` `set_banner`, waits for taps/state via `/test/ui`/MCP status,
asks y/n only while the visual state is on screen (never prints the token), and cleans up
throwaway graphics projects.

| ID | Steps (taps only where unavoidable) | Expected | Result |
|---|---|---|---|
| M4-M1 | Put another app (e.g. Home/notes) on screen; script starts `screenshot_graphics` for a throwaway graphics triangle project in the background; user watches the screen | No flicker, focus change, keyboard, notification takeover or visible rendering; script gets valid PNG; user confirms no visual disturbance | |
| M4-M2 | Script's banner: open the graphics project in Rusty and tap **Run** once so it renders visibly; wait until the graphics run is active; script calls `screenshot_graphics` on the **same** project; user observes viewport; then tap **Stop** in Rusty | Visible viewport keeps rendering without flicker/device-loss/focus change; headless PNG is valid; `get_gfx_status` shows visible vs headless separately (or documents the `gfx_busy` fallback if two GPU contexts fail); user confirms | |
| M4-M3 | Script prints the saved screenshot path; user opens the Rusty screenshots folder in Files/gallery | PNG exists under `Download/Rusty/screenshots/` and opens/renders correctly (triangle visible) | |
| M4-M4 | Script's banner: tap **Run** on the graphics project visibly; wait until the script sees `get_gfx_status.visible.lastFrameStats.windowComplete=true` (fixed 3000 ms window); tap **Stop** in Rusty; script runs `get_frame_stats` headless with the same `measurement_window_ms=3000` and prints visible vs headless **FPS** and **start-to-start interval** percentiles (raw counts are not compared) | Both complete equal windows; FPS within ±25%; p50 interval within ±25% or ±5 ms; p90 interval within ±40% or ±10 ms; values recorded; user confirms visible run behaved normally | |
| carried | Re-run `manual-m3a.sh` (M3a-M1..M4) on the M4 APK | All PASS, `cleanup=gone` | |

Typed inputs: y/n confirmations printed in the terminal. Taps: enable test mode, opening
the graphics project / Run / Stop for M4-M2/M4-M4, opening a screenshot file for M4-M3,
disabling test mode at the end. Everything else is automated.

## 3. Pass criteria

- `run.sh m4`: all cumulative M1/M2a/M2b/M3a/M3b rows + `M4-01..M4-14` PASS; `PASS=...
  FAIL=0 BLOCKED=0 NOT_TESTED=0`; token-redaction rows PASS.
- `manual-m4.sh`: M4-M1..M4 PASS; `cleanup=gone`; no token in reports.
- Carried `manual-m3a.sh`: M3a-M1..M4 PASS, `cleanup=gone`.
- Step-1 gate: `:gfxshot` works while visible `:gfx` is rendering (result reported to
  user before building the rest; M4-15/M4-M2). **Scope:** concurrency is verified only
  for the light triangle workload on this device; heavier workloads may hit `gfx_busy` or
  a clean device-loss/crash error, which remain implemented and documented. Acceptance: triangle screenshot
  correct/non-empty/expected resolution while the screen shows something else with no
  visible interruption; panic/loop/SIGSEGV produce clean errors and `:gfxshot` cleanup
  without killing main/visible `:gfx`; screenshot while the user runs the same program on
  screen is valid with documented behavior; **FPS and start-to-start frame intervals**
  over equal fixed windows are consistent within §8 tolerance; saved PNG opens from the
  Downloads folder; memory/size limits enforced; headless UI unchanged.
- Install `v0.3.7-m4` over the spike APK `v0.3.7-m4spike1` in place (same base versionCode
  307 and release key; projects/toolchain/token kept; no uninstall).
- **Do not claim PASS without user results.** Stop after M4 device verification; no M5
  work until M4 is approved.
