# Device test checklist — MCP Phase M6 (Hardening & Documentation)

**Status (2026-12-25): M6 APPROVED on `v0.3.9-m6`** — cumulative `run.sh all`
`PASS=123 FAIL=0 BLOCKED=0 NOT_TESTED=0`
(`mcp-report-m6-0.3.9-m6-arm64-v8a-20261225-123220.md`: M6-01 30-min soak 1800s, 120
cycles, 767 calls, 30 builds, 30 runs, 7 screenshots, 3 frame-stat runs, 3 benchmark runs,
0 errors; M6-02..06, cleanup, M6-18, M2-40 and all M1–M5 rows PASS). `manual-m6.sh`
M6-M1/M6-M2/M6-M3 PASS, `cleanup=gone` (`mcp-manual-m6-20261225-110150.md`); carried
`manual-m5.sh` (`mcp-manual-m5-20261225-105114.md`), `manual-m4.sh`
(`mcp-manual-m4-20261225-105227.md`), `manual-m3a.sh`
(`mcp-manual-m3a-20261225-105415.md`) all PASS, `cleanup=gone`. **M6 COMPLETE; no work
after M6.** Final APK: `v0.3.9-m6`, SHA-256
`54b5a93981924d7823c32c18b5086abd95ffcba3f82bd54f01305ddc23307154`, versionCode 309.
**Baseline:** M1 `v0.3.1-m1`, M2a `v0.3.2-m2a`, M2b `v0.3.4-m2b2`, M3a `v0.3.5-m3a1`,
M3b `v0.3.6-m3b2`, M4 `v0.3.7-m4`, M5 `v0.3.8-m5` all APPROVED.
**Install:** `v0.3.9-m6` uses base 0.3.9 (versionCode 309) and the same
`CN=Rusty Release` key, so it installs in place over `v0.3.8-m5` (versionCode 308)
without uninstalling and keeps projects/toolchain/token.
**Design:** `docs/specs/2026-12-24-mcp-server-m6-design.md`.
**Setup guide:** `docs/mcp-client-setup.md`; **error catalog:** `docs/mcp/error-catalog.md`.

Device: Xiaomi 220333QAG, Android 12 (API 31), arm64-v8a. Client: OpenCode 2.5.1 in Acode
Alpine. x86_64 remains **NOT TESTED** on a physical device and is scheduled afterwards.

**Stale token:** if `run.sh` reports `BLOCKED: MCP token is stale/invalid (HTTP 401)`, the app token was rotated but the shell files are old. Open **Settings → AI access (MCP)**, tap **Copy setup command** at the top, paste/run it in the terminal to update `~/.rusty-mcp.env` and `~/.rusty-mcp-token`, then rerun. The script aborts immediately instead of running timers/tap prompts with a bad token.

## 1. Automated — `scripts/mcp-test/run.sh all` (alias `run.sh m6`, cumulative M1–M6)

```sh
sh scripts/mcp-test/write-opencode-config.sh --check
. ~/.rusty-mcp.env
sh scripts/mcp-test/run.sh all
```

`run.sh all` runs **every** cumulative check M1–M5 unchanged, then `m6_checks.py`
(`M6-01..M6-06`, `M6-CLEANUP`, `M6-18` token self-check) while test mode is ON.
Report: `mcp-report-m6-<version>-<abi>-<timestamp>.md`.

**Duration:** the M5 heavy checks plus M6-01 soak (default **30 minutes**; allowed 30–60
via `RUSTY_MCP_SOAK_MINUTES`, values outside 30–60 fail M6-01 by design). Expect roughly
45–60 minutes total plus the M1 10-minute timer prompt.

**Taps / device state:**
- Existing M1–M5 prompts (test mode ON/OFF/ON, 10-minute screen-off timer, M5 foreground
  Home wait with charger ≥30%/plugged).
- At **M6 TAP NOW**: keep the charger connected and leave the phone untouched while the
  soak runs (Rusty can stay in foreground; the test-mode banner shows M6 soak status).
- At the end: turn OFF test mode / Disable AI access → Enable AI access as prompted by
  M2-40, then restore test mode as the script asks.

M6 rows (design §7.1):
- `M6-01` 30–60 min continuous agent soak (edits/builds/runs/graphics/benchmark/status,
  same session stable, no busy leaks, cleanup; analyzer covered by cumulative M3b checks
  and M6-03 tool matrix, not repeated inside the long soak).
- `M6-02` low-memory/trim scenario via test-mode `trim_memory` fixture during an active
  terminal program; job succeeds, MCP/session stays alive.
- `M6-01` soak: analyzer calls use a dedicated unbuilt project kept warm; each soak
  operation is isolated; stale-token preflight aborts `run.sh` immediately with clear
  setup-command instructions instead of running timers/tap prompts.
- `M6-03` full 33-tool matrix: `tools/list` matches the matrix below + schema-valid +
  lightweight smoke calls; every tool covered by cumulative M1–M5 checks.
- `M6-04` hardening state: `/test/status` sessions/calls/activeCalls/aiActive/report;
  `get_settings` configured/fixed/active port + `1024-65535` range; report redacted.
- `M6-05` error-message pass: representative tool errors have specific messages +
  actionable hints; HTTP/JSON-RPC errors mention the fix (env/restart, POST /mcp,
  initialize, tools/list, supported methods) and never leak token/paths.
- `M6-06` x86_64 status + known limitations documented, full matrix in this doc, ABI arm64.
- `M6-CLEANUP` no throwaway projects left; `M6-18` report token self-check.

## 2. Full device tool matrix (33 tools)

Every tool below must have a `PASS` row in the cumulative device report (functional
coverage from M1–M5 checks) plus M6 hardening checks.

| Tool | Coverage check(s) | M6 device status |
|---|---|---|
| `list_projects` | M1-03, M2-01 | |
| `create_project` | M2-01, M2-02 | |
| `open_project` | M2-01, M2-03 | |
| `import_project` | M2-04 | |
| `delete_project` | M2-01, M2-05 | |
| `file_tree` | M2-06 | |
| `read_file` | M2-07 | |
| `write_file` | M2-08 | |
| `patch_file` | M2-09, M2-10, M2-11 | |
| `create_file` | M2-12 | |
| `rename_file` | M2-13 | |
| `delete_file` | M2-14 | |
| `build` | M3a-01, M3a-06 | |
| `run` | M3a-03, M3a-05, M4-09 | |
| `stop` | M3a-04, M4-09, M5-07 | |
| `get_logs` | M3a-01, M5-10 | |
| `add_dependency` | M3a-07, M3a-08 | |
| `get_diagnostics_screen` | M3a-12 | |
| `get_cache_status` | M3a-12, M3a-15 | |
| `get_last_exits` | M3a-13 | |
| `get_toolchain_info` | M3a-13 | |
| `get_settings` | M3a-13, M6-04 | |
| `clear_build_cache` | M3a-14 | |
| `warm_up` | M3a-10, M3a-15 | |
| `get_diagnostics` | M3b-02, M3b-03 | |
| `complete` | M3b-05 | |
| `goto_definition` | M3b-07 | |
| `screenshot_graphics` | M4-02, M4-03 | |
| `get_frame_stats` | M4-08 | |
| `get_gfx_status` | M4-10 | |
| `list_benchmarks` | M5-01 | |
| `run_benchmark` | M5-02, M5-06, M5-07 | |
| `get_benchmark_result` | M5-04, M5-08 | |

## 3. Manual checklist — `scripts/mcp-test/manual-m6.sh`

State-driven, no fixed timers, never prints the token. Taps/observations only, except
pasting the auto-copied setup command once when rotating the token (or tapping the **Copy setup command** button next to Rotate token) (token is app-private and
cannot cross UIDs automatically).

| ID | Steps | Expected | Result |
|---|---|---|---|
| M6-M1 | Turn ON MCP test mode; script populates recent tool calls; open Settings → MCP status / report | Sessions + Session log show recent tool calls (tool, ok/error, duration, args); Copy report present; `/test/status` cross-check passes; user confirms | |
| M6-M2 | In Settings → AI access (MCP), type port `18765` in the Port field and tap **Apply port**; wait for script to observe the server on 18765 and 8765 closed; then type `8765` and tap **Apply port** | Server restarts on 18765 (`get_settings` fixed/active=18765, not reselected), old port closed, test mode resets OFF; restoring 8765 works and 18765 closes; user confirms no crash/error | |
| M6-M3 | Tap **Rotate token** → confirm **Rotate** (the new setup command is copied to clipboard automatically and shown at the top of AI access; **Copy setup command** is also at the top); paste the setup command into the Acode Alpine terminal to update `~/.rusty-mcp.env` and `~/.rusty-mcp-token` | Token file changes; old token gets 401; new token works; env/token files mode 600; test mode OFF; user confirms rotated notice/new masked token | |
| carried | Re-run `manual-m5.sh`, `manual-m4.sh`, `manual-m3a.sh` on the final APK | All rows PASS, `cleanup=gone` | |

Cleanup assertion: M6 creates no user projects and the project list is unchanged
(`cleanup=gone`). Reports: `mcp-manual-m6-<ts>.md` plus carried manual reports.

## 4. Known limitations and unverified items (M1–M6)

- **Heavy graphics concurrency:** `:gfxshot` + visible `:gfx` concurrency is verified on
  the arm64 test device only for the **light triangle** workload. Heavier graphics
  programs may contend, hit `gfx_busy`, or fail with a clean device-loss/crash error; the
  `gfx_busy`/device-loss paths remain implemented and documented.
- **Headless vs visible performance:** headless `:gfxshot` is not equivalent to visible
  `:gfx` rendering (measured p50 ~29.5 ms vs ~21.8 ms). Every benchmark result carries
  `mode: headless|visible`; results are never compared across modes.
- **Real kernel OOM/LMK:** M6-02 uses the safe test-mode `TRIM_MEMORY_RUNNING_LOW`
  callback; a real kernel low-memory kill cannot be forced on this release device without
  `adb`/root. Foreground-service protection and process isolation remain; earlier
  v0.2.10/v0.2.11 background-kill observations are supporting evidence, not a forced M6
  replay.
- **x86_64:** **NOT TESTED** on a physical device; emulator CI validates Android
  UI/logic only, not native ARM64 execution/GPU. x86_64 is scheduled afterwards.
- **Android versions:** only Android 12 (API 31) on the arm64 test device is verified;
  Android 9–11 and 13+ are supported by manifest but **NOT TESTED**.
- **Acode Alpine lifecycle:** Acode/OpenCode may be suspended or killed when Rusty
  is foreground or backgrounded; this is separate from the Rusty MCP service. M1-18 passed
  on the test device, but OEM background policies are not universally guaranteed.
- **Token rotation UX:** the app cannot write Acode/Alpine files across UIDs; rotating the
  token requires copying the setup command and updating `~/.rusty-mcp.env` /
  `~/.rusty-mcp-token` (and restarting OpenCode if it cached the old token).
- **Session log:** in-memory ring buffer (last 50 tool calls, 20 sessions), cleared when
  the MCP service stops; it is visible in MCP status and Copy report but not persisted
  across service restarts.
- **Client coverage:** OpenCode 2.5.1 in Acode Alpine is the device-verified client;
  Termux/other MCP clients follow `docs/mcp-client-setup.md` (curl smoke test included)
  but are not individually device-verified. Legacy `initialize` protocol only; modern
  `2026-07-28` dual-era mode is not implemented.
- **Security scope:** loopback HTTP + Bearer token only (no TLS on localhost, no per-user
  permissions); token is a local bearer token; multiple MCP clients are allowed with
  last-write-wins file semantics. No sandbox for user programs (documented PRD limitation).
- **Analyzer under long low-memory sessions:** rust-analyzer startup is memory-heavy;
  M3b checks verify analyzer tools on fresh sessions and M6-03 covers the tools, but the
  30-min soak does not repeatedly start analyzer under low-memory pressure (repeated
  timeouts were seen in soak). If the device is low on memory, analyzer requests can time
  out/restart; M6-01 no longer includes analyzer so soak results are not masked by that.
- **Benchmarks:** 3.1 cold start is assisted (user swipe/relaunch) by design; 3.2/3.3 are
  heavy cold builds; 3.6 CPU is recorded but variance-gated on PSS only; 3.7 is headless
  `:gfxshot` PSS, not visible `:gfx`; thermal/heat noise is reported via `clean` flags, not
  a thermal chamber test. Variance threshold is fixed at 40% spread (unchanged).
- **Error-message pass:** covers all current tool/HTTP/protocol error paths in the catalog
  plus representative device checks; unknown future/internal errors fall back to a generic
  actionable hint. Error hints are guidance, not automatic retries.
- **Screenshots:** saved screenshots under `Download/Rusty/screenshots/` accumulate; no
  automatic retention cleanup is implemented.
- **Test-mode fixtures:** `/test/fixture`, `/test/status`, `/test/ui` and `trim_memory`
  are token-protected test-only routes, OFF by default and reset OFF on service/app
  restart; never persisted.

## 5. Pass criteria

- `run.sh all` (cumulative M1–M6): all previous M1–M5 checks + M6-01..M6-06 +
  M6-CLEANUP + M6-18 PASS; `FAIL=0 BLOCKED=0 NOT_TESTED=0`.
- `manual-m6.sh`: M6-M1..M3 PASS, `cleanup=gone`; carried `manual-m5.sh`, `manual-m4.sh`,
  `manual-m3a.sh` PASS; no token in reports.
- Every tool in the 33-tool matrix has PASS evidence; known limitations above listed
  explicitly; x86_64 listed NOT TESTED/next.
- **Do not claim device PASS without user results.** Stop after M6; no work after M6.
