# Rusty MCP Server — Phase M6 Design and Test Plan (Hardening & Documentation)

**Status (2026-12-25): M6 APPROVED on `v0.3.9-m6` (APK SHA-256
`54b5a93981924d7823c32c18b5086abd95ffcba3f82bd54f01305ddc23307154`) — cumulative
`run.sh all` `PASS=123 FAIL=0 BLOCKED=0 NOT_TESTED=0`
(`mcp-report-m6-0.3.9-m6-arm64-v8a-20261225-123220.md`, including M6-01 30-min soak
`elapsed_s=1800 cycles=120 calls=767 builds=30 runs=30 screenshots=7 frames=3
benchmarks=3 errors=0`); `manual-m6.sh` M6-M1/M6-M2/M6-M3 PASS, `cleanup=gone`
(`mcp-manual-m6-20261225-110150.md`); carried `manual-m5.sh`
(`mcp-manual-m5-20261225-105114.md`), `manual-m4.sh`
(`mcp-manual-m4-20261225-105227.md`), `manual-m3a.sh`
(`mcp-manual-m3a-20261225-105415.md`) all PASS, `cleanup=gone`. **M6 COMPLETE; no work
after M6.** Helper scripts/docs were corrected on `main` after the APK freeze for
stale-token fail-fast preflight, setup-command visibility, and soak isolation; no security
default or pass threshold was weakened (soak 30–60 min and all earlier checks unchanged).
**Baseline:** M1 `v0.3.1-m1`, M2a `v0.3.2-m2a`, M2b `v0.3.4-m2b2`, M3a `v0.3.5-m3a1`,
M3b `v0.3.6-m3b2`, M4 `v0.3.7-m4`, M5 `v0.3.8-m5` all APPROVED.
**Hardening rules (from the user):**
1. No security default or pass threshold is weakened without asking the user first.
2. All earlier checks M1–M5 must keep passing (no regressions); `run.sh all` is cumulative.
3. Device PASS is recorded only from user-reported results on the arm64 device.
4. x86_64 remains scheduled afterwards: **NOT TESTED** on a physical device; emulator CI
   is not a substitute.

## 1. Scope

M6 closes the hardening/documentation items in `mcp.md`:
- Settings hardening: enable/disable, **configurable port**, **token rotation**, and a
  visible **session log** of tool calls.
- Termux/Acode-Alpine client setup guide with a working example config.
- Full device test matrix across every MCP tool (all 33 tools).
- Error-message pass: every tool/HTTP/protocol failure is specific and actionable.
- 30–60 min soak (continuous agent activity) and a low-memory/trim scenario.
- PRD/roadmap/matrix/known-gaps documentation updates.

Non-goals: no new MCP tools, no new protocol mode (`2026-07-28` remains out of scope),
no cloud/remote services, no x86_64 device validation, no M7.

## 2. Settings hardening

### 2.1 Configurable port (persisted, validated)
- `McpRuntime` persists the configured port in `rusty_mcp` prefs (`port`, default
  `8765`), range **1024..65535**; `McpRuntime.parsePort(raw)` accepts only an integer in
  range (pure helper, unit-tested).
- `McpStatusStore.state.fixedPort` reflects the configured port; `McpService` starts
  `McpHttpServer` with the configured port. Existing busy-port fallback remains: if the
  configured port cannot bind, the server reselects an ephemeral port and always reports
  `port` + `reselected=true` in status/report/`get_settings`.
- Settings screen adds a **Port** input + **Apply port** button. Invalid input shows an
  actionable message (`Port must be an integer 1024–65535`) and changes nothing. Applying
  a valid port persists it; if AI access is enabled the MCP service restarts on the new
  port (test mode resets off as always on service restart). The active/configured port is
  always shown.
- `get_settings` adds `mcpConfiguredPort` and `mcpPortRange` (`"1024-65535"`) alongside
  existing `mcpPort`/`mcpFixedPort`/`mcpReselected`.

### 2.2 Token rotation
- `McpTokenStore` keeps app-private `filesDir/rusty/mcp/token` mode 600; token format
  remains 32-byte SecureRandom base64url (43 chars, no padding). `rotate(context)`
  generates a new token atomically (temp file, mode 600, replace) and returns it to the
  Settings caller only (never logged/reported).
- Settings screen keeps the token masked; **Rotate token** shows a confirmation dialog
  (explains existing clients/sessions stop working and the setup command must be
  re-copied). Confirming rotates the token, automatically copies the new setup command
  to the clipboard (with **Copy setup command** next to **Rotate token**), updates the
  displayed value, and restarts the MCP service if enabled so the HTTP server
  authenticates only the new token. Old sessions
  and old token return 401/404; no token is ever written to status/report/logs.
- **Copy setup command** uses the current token; `~/.rusty-mcp.env` + `~/.rusty-mcp-token`
  remain the one-time setup path. Guide explains rotation and OpenCode restart/update.

### 2.3 Session log visible to the user
- `McpStatusScreen` (reachable from Settings) renders explicit **Sessions** and
  **Session log — recent tool calls** sections (timestamp, tool, ok/error, duration,
  redacted args summary, error) in addition to the existing selectable Copy report.
- Existing in-memory bounded log (last 50 calls, 20 sessions, redacted, no token) remains
  the source; session log is cleared when the server stops (documented).
- Test-mode `/test/status` (token-protected, OFF by default) now also exposes
  `sessions`, `calls`, `activeCalls`, `aiActive`, and `report` (the same redacted text as
  Copy report, never the token) so automated checks can cross-check the UI data model.

## 3. Error-message pass

- Add `McpErrors` with a machine-readable `code`, a specific human `message` and an
  actionable `hint` field in every tool error payload (`structuredContent.error`), plus a
  catalog `docs/mcp/error-catalog.md` mapping codes to meaning/action.
- All tool handlers (`McpTools`, `McpM3Tools`, `McpM3bTools`, `McpM4Tools`, `McpM5Tools`)
  use `McpErrors` for errors; existing `code`/`message` fields and tests remain intact.
- HTTP/JSON-RPC errors keep specific messages and add actionable guidance: 401 mentions
  updating `~/.rusty-mcp.env` and restarting OpenCode; 403 Host/Origin mention
  127.0.0.1/localhost; 404 unknown path mentions `POST /mcp`; 405 mentions `POST /mcp`;
  missing/unknown session mentions `initialize`; unknown method lists supported methods;
  unknown tool mentions `tools/list`; parse/body errors name the problem and limits.
- Sanitization rules stay: no token and no absolute app-private paths in any error/report.

## 4. Soak and low-memory hardening

- **M6-01 soak:** `m6_checks.py` runs continuous agent activity for
  `RUSTY_MCP_SOAK_MINUTES` (default **30**, allowed 30–60; other values mark M6-01 FAIL—
  threshold fixed, no weakening). It uses one throwaway terminal project and one
  graphics project: every cycle lightweight status/tool calls; periodically edits +
  builds + runs the terminal project, `screenshot_graphics` (a few times) /
  `get_frame_stats`, and occasional `run_benchmark id 3.5`; each operation is isolated so
  one failure cannot skip the rest; verifies the same session stays valid, no unexpected
  MCP errors/busy leaks, server responsive at end, and cleans throwaway projects.
  Analyzer tools are verified separately by the cumulative M3b checks and the 33-tool
  matrix (M6-03), not inside the low-memory long soak (repeated rust-analyzer startup
  under memory pressure stalled the soak and is not a soak activity). Device must be charging/untouched; reported as
  `M6-01` with duration/cycles/counts.
- **M6-02 low-memory/trim scenario:** test-mode-only fixture action `trim_memory` calls
  `RustyApp.onTrimMemory(TRIM_MEMORY_RUNNING_LOW)` (safe: clears memoized wrapper and
  trims warm-up log only). Automated M6-02 starts a terminal program that sleeps ~4 s,
  presses trim repeatedly while it runs, and verifies the job still finishes with the
  expected output, MCP session/status remain healthy, and cleanup succeeds. Actual kernel
  OOM/LMK kill cannot be forced on this release device without `adb`/root; this is listed
  as a known limitation (existing `:gfx` isolation and foreground-service protection
  remain, and real low-memory kills were observed in earlier v0.2.10/v0.2.11 tests).

## 5. Client setup guide

`docs/mcp-client-setup.md` (referenced from `docs/mcp/spikes/README.md`, Settings text,
and `mcp.md`):
- Client environment: OpenCode 2.5.1 in the Acode Alpine terminal (and Termux/other local
  MCP client instructions). Prerequisites: apt `curl`/`python3` in Alpine, Rusty MCP
  enabled, setup command from Settings.
- Working example config: `~/.rusty-mcp.env` (mode 600, exported), absolute token-only
  file (`/public/.rusty-mcp-token` in Acode Alpine; no trailing newline; mode 600),
  OpenCode V2 `mcp.servers.rusty` with `type: remote`, `protocol: legacy`, `oauth: false`,
  `Authorization: Bearer {file:<absolute-token-path>}` (and the env variant), plus
  `sh scripts/mcp-test/write-opencode-config.sh --write/--check`.
- Curl smoke test (initialize + tools/list), `opencode mcp list` expectation, port/token
  rotation update steps, and troubleshooting keyed to the error catalog (401, 403, 404
  session, 405, 413, port busy/reselected, tool error codes/hints).

## 6. Full tool matrix and documentation updates

- `docs/device-test-mcp-m6.md` contains the full 33-tool matrix:
  `list_projects`, `create_project`, `open_project`, `import_project`, `delete_project`,
  `file_tree`, `read_file`, `write_file`, `patch_file`, `create_file`, `rename_file`,
  `delete_file`, `build`, `run`, `stop`, `get_logs`, `add_dependency`,
  `get_diagnostics_screen`, `get_cache_status`, `get_last_exits`, `get_toolchain_info`,
  `get_settings`, `clear_build_cache`, `warm_up`, `get_diagnostics`, `complete`,
  `goto_definition`, `screenshot_graphics`, `get_frame_stats`, `get_gfx_status`,
  `list_benchmarks`, `run_benchmark`, `get_benchmark_result` — each mapped to the
  cumulative check(s) that exercise it, plus M6 hardening checks.
- Update `PRD.md` (MCP/local-agent section + phase status), `mcp.md` (M6 status/roadmap),
  `docs/device-test-matrix.md` (MCP phase rows + x86_64 NOT TESTED), and blueprint risk
  register statuses (token rotation/auth, delivery, service survival, import, Acode).
- Known limitations/unverified list is included in `docs/device-test-mcp-m6.md` and
  reported at the end (heavy graphics concurrency only light-triangle-verified; actual
  kernel OOM not forced; x86_64 physical device NOT TESTED; Android 9–11/13+ not tested;
  Acode background limits; token rotation requires updating client setup; session log is
  in-memory; etc.).

## 7. Test plan

### 7.1 Automated — `scripts/mcp-test/run.sh all` (alias `run.sh m6`, cumulative M1–M6)
Existing M1–M5 checks unchanged and all must PASS. After them, while test mode is ON,
`m6_checks.py` runs:
- `M6-01` 30–60 min soak (default 30; `RUSTY_MCP_SOAK_MINUTES`; outside range = FAIL).
- `M6-02` low-memory trim during active terminal run; job success + server alive.
- `M6-03` full tool matrix: tools/list has exactly the 33 matrix tools (all mapped and
  schema-valid) + lightweight smoke calls; earlier cumulative checks cover each tool.
- `M6-04` hardening API/state: `/test/status` exposes sessions/calls/activeCalls/
  aiActive/report (redacted, no token/paths); `get_settings` exposes configured/fixed/active
  port + range; session log records recent calls; no token in report.
- `M6-05` error-message pass: a representative matrix of tool/structured errors and
  HTTP/JSON-RPC errors; each has specific message + non-empty actionable hint/guidance
  and no token/app-private path.
- `M6-06` x86_64 status and known limitations documented; current ABI arm64-v8a.
- `M6-CLEANUP` no throwaway projects left; `M6-18` report token self-check.
Report: `mcp-report-m6-<version>-<abi>-<timestamp>.md`.

### 7.2 Manual — `scripts/mcp-test/manual-m6.sh` + `docs/device-test-mcp-m6.md`
State-driven; taps/observations only (plus pasting the setup command once when rotating
the token, because the token is app-private):
- `M6-M1` MCP status screen shows Sessions + Session log of recent tool calls and Copy
  report; user confirms visually; script cross-checks `/test/status`.
- `M6-M2` Settings port change `8765 → 18765 → 8765` via Port input + Apply port; script
  waits/validates new port serves MCP, old port closed, `get_settings` fixed/active port
  match, resets test mode off on restart, restores 8765.
- `M6-M3` Settings Rotate token + confirm; user copies setup command and pastes it to
  update `~/.rusty-mcp.env`/`~/.rusty-mcp-token`; script waits for token file change,
  verifies old token 401, new token works, token file mode 600, test mode OFF; user
  confirms rotated notice.
- Carried manual passes on final APK: `manual-m5.sh`, `manual-m4.sh`, `manual-m3a.sh`
  (all rows PASS, cleanup gone); `run.sh all` soak/low-memory/matrix PASS.

### 7.3 Emulator/unit CI
- Unit tests: `McpRuntime.parsePort` bounds/default, error catalog/hints, token format
  rotation helper if pure, soak matrix mapping/tool catalog.
- Android emulator: existing suites plus an M6 test covering configurable port default/
  validation state, `/test/status` session log shape, `trim_memory` fixture safe call,
  error hint presence on a few tools.

### 7.4 Device gate
Signed `v0.3.9-m6` arm64 APK installed in place over `v0.3.8-m5` (versionCode 309 same
release key): `run.sh all` includes M1–M5 + M6-01..M6-06 + M6-CLEANUP/M6-18 with
`FAIL=0 BLOCKED=0 NOT_TESTED=0`; `manual-m6.sh` M6-M1..M3 PASS, `cleanup=gone`; carried
`manual-m5.sh`, `manual-m4.sh`, `manual-m3a.sh` PASS; reports pasted. **No device PASS
until user reports.** Stop after M6 verification; known limitations/unverified list
reported; x86_64 scheduled afterwards.
