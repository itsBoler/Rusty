# Device test checklist — MCP Phase M3a

**Status (2026-12-23): M3a APPROVED on `v0.3.5-m3a1`** — cumulative `run.sh m3a`
`PASS=72 FAIL=0 BLOCKED=0 NOT_TESTED=0`
(`mcp-report-m3a-0.3.5-m3a1-arm64-v8a-20261223-124454.md`); manual pass all rows PASS
incl. M3a-M1..M4, `cleanup=gone` (`mcp-manual-m3a-20261223-134331.md`).
`v0.3.5-m3a` was not approved (device crash in `M3a-15`); `v0.3.5-m3a1` is the approved
M3a build. **Patch `v0.3.5-m3a1`:** fixes the `BuildService` start/stop race that could
crash the app with `ForegroundServiceDidNotStartInTimeException` during `M3a-15` after
the rapid `warm_up` start/cancel checks (`M3a-10`). `BuildForeground` now never calls
`stopService` while a start is still pending; the service always calls `startForeground`
and then stops itself if the last build was already cancelled.
M3a adds headless async build/run jobs (`build`, `run`, `stop`, `get_logs`,
`add_dependency`) and read-only/async app diagnostics tools (`get_diagnostics_screen`,
`get_cache_status`, `get_last_exits`, `get_toolchain_info`, `get_settings`,
`clear_build_cache`, `warm_up`). M3b (rust-analyzer `get_diagnostics`, `complete`,
`goto_definition`) was approved on `v0.3.6-m3b2` (see `docs/device-test-mcp-m3b.md`);
M3 complete; no M4 work.

**Baseline:** M1 APPROVED on `v0.3.1-m1`; M2a APPROVED on `v0.3.2-m2a`; M2b APPROVED
on `v0.3.4-m2b2`.

**Build:** release-signed `rusty-v0.3.5-m3a1-arm64.apk` (prerelease patch).
**Device:** Xiaomi 220333QAG, Android 12 (API 31), arm64-v8a.
**Client environment:** OpenCode 2.5.1 in Acode Alpine.
**Prerequisite:** the on-device Rust toolchain (and its graphics/wgpu cache) is installed.

## Rules verified

- Headless: MCP build/run never navigates, opens a screen, focuses, or shows the keyboard.
- Graphics projects are **build-only** in M3; `run` returns `graphics_run_unsupported`.
- MCP jobs register in the shared busy registry and release on success/failure/stop/cancel;
  builds run under the foreground service and continue with the screen off.
- Conflict with a user-started build/run: AI priority — the MCP job cancels/stops the UI
  job, takes over, and shows a non-blocking AI notice.

## 1. Script checks — `scripts/mcp-test/run.sh m3a` (cumulative M1+M2a+M2b+M3a)

```sh
sh scripts/mcp-test/write-opencode-config.sh --check
. ~/.rusty-mcp.env
sh scripts/mcp-test/run.sh m3a
```

Cumulative: M1 checks (including the 10-minute timer/screen-off prompt), M2a checks,
M2b test-mode checks, and M3a build/run/diagnostics checks. It writes
`mcp-report-m3a-<version>-<abi>-<timestamp>.md`.

MCP test-mode TAPs (same as `run.sh m2b`): enable `MCP test mode` when prompted before
fixture checks; disable; enable again; then `Disable AI access (MCP)` → `Enable AI access
(MCP)` for the restart auto-off check. Keep the toolchain installed.

Automated M3a rows: **M3a-01..M3a-18** (see
`docs/specs/2026-12-23-mcp-server-m3-design.md`):
build async/pagination, type-error file:line:column, terminal run output, stop `loop {}`,
graphics run error, graphics build, `add_dependency` cfg-if no wgpu rebuild, validation,
busy consistency, cancel in-progress job, log errors/sanitization, diagnostics match,
last-exits/toolchain/settings token-free, clear cache, warm-up, headless UI state, and
token-redaction self-check.

## 2. Guided manual pass — `scripts/mcp-test/manual-m3a.sh`

State-driven, no fixed timers; while MCP test mode is ON it reads `/test/ui`, shows the
current step as a banner in Rusty, waits for taps/state, and asks y/n only while the state
is on screen.

| ID | Steps | Expected | Result |
|---|---|---|---|
| M3a-M1 | Go to Home; script starts an MCP `build` and `run` on a throwaway project in the background | Rusty stays on the same screen; no navigation/focus/keyboard change; output produced; user confirms | |
| M3a-M2 | Open throwaway `mcp_test_conflict_<ts>` and tap **Run** once; script starts an MCP build; tap Dismiss on the AI notice if shown | User Run is stopped, MCP build succeeds, non-blocking AI notice appears (no dialog/focus takeover); project cleaned up | |
| M3a-M3 | Script clears cache then starts `warm_up`; **turn the screen OFF** when prompted and leave it off until the build finishes | Warm-up job completes successfully while screen is off; busy released; user confirms screen was off | |
| M3a-M4 | Open **Home → Diagnostics**; compare derived/stored cache key, cache size and warm-up pending with the values printed by the script | Values match; user confirms | |

Typed inputs: y/n confirmations (prompts are printed to the terminal), plus TAPs in Rusty
for test mode, opening the conflict project/Run, turning the screen off/on, Diagnostics,
and disabling test mode at the end. Never prints the token.

## 3. Pass criteria

- `run.sh m3a`: all cumulative M1/M2a/M2b rows + M3a-01..18 PASS; `PASS=... FAIL=0
  BLOCKED=0 NOT_TESTED=0`; token redaction rows PASS.
- `manual-m3a.sh`: M3a-M1..M4 PASS and `cleanup=gone`; no token in reports.
- Acceptance: adding `cfg-if` to a graphics project does not rebuild wgpu/naga; deliberate
  type error reports correct `file:line:column`; `stop` ends `loop {}`; cache values match
  Diagnostics screen; headless/conflict notice confirmed.
- Stop after M3a device verification; **M3b does not start until M3a is approved**. No M4
  work.
