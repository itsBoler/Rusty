# Device test checklist — MCP Phase M5

**Status (2026-12-24): M5 APPROVED on `v0.3.8-m5`** — cumulative `run.sh m5`
`PASS=115 FAIL=0 BLOCKED=0 NOT_TESTED=0`
(`mcp-report-m5-0.3.8-m5-arm64-v8a-20261224-162548.md`, including M5-05 variance
3.4 spread 18.059%, 3.5 spread 3.072%, 3.7 spread 0.0%, and M5-07 cancel/busy release);
`manual-m5.sh` M5-M1/M5-M2 PASS, `cleanup=gone`
(`mcp-manual-m5-20261224-162938.md`); carried `manual-m4.sh` all PASS
(`mcp-manual-m4-20261224-163136.md`) and `manual-m3a.sh` all PASS
(`mcp-manual-m3a-20261224-163344.md`), `cleanup=gone`. **M5 is approved on `v0.3.8-m5`;
no M6 work started.**
**Baseline:** M1–M4 approved (`v0.3.7-m4` is the M4 baseline).
**Install:** `v0.3.8-m5` uses base 0.3.8 (versionCode 308) and the same
`CN=Rusty Release` key, so it installs in place over `v0.3.7-m4` (versionCode 307)
without uninstalling and keeps projects/toolchain/token.
**Design:** `docs/specs/2026-12-24-mcp-server-m5-design.md`.
**Carried constraint:** headless `:gfxshot` vs visible rendering are different perf
contexts; every benchmark result carries `mode: headless|visible` and they are never
compared as equivalent. No post-result threshold loosening without asking the user
(variance threshold fixed at 40% spread, recorded before device runs).

Device: Xiaomi 220333QAG, Android 12 (API 31), arm64-v8a. Client: OpenCode 2.5.1 in Acode
Alpine. Prerequisite: toolchain with `rust-analyzer`/`rust-src` installed and a populated
app/project setup from M4 (no toolchain reinstall needed).

## 1. Automated — `scripts/mcp-test/run.sh m5` (cumulative M1–M5)

```sh
sh scripts/mcp-test/write-opencode-config.sh --check
. ~/.rusty-mcp.env
sh scripts/mcp-test/run.sh m5
```

`run.sh m5` is cumulative: M1 (including the 10-minute background timer/screen-off
prompt), M2a, M2b test mode (ON/OFF/ON, two-step Disable AI access → wait server stopped
→ Enable AI access), M3a build/run/diagnostics, M3b rust-analyzer, M4 headless graphics,
then `m5_checks.py` (`M5-01..M5-10`, `M5-CLEANUP`, `M5-18` token self-check) while test
mode is ON. Report: `mcp-report-m5-<version>-<abi>-<timestamp>.md`.

**M5 TAP / device idleness:** when the script reaches M5 (after M4), **plug in the
charger (or charge battery ≥30%) and bring Rusty to the foreground Home screen, then leave
the phone untouched** while the M5 benchmarks run. The script sets a test-mode banner and
waits until Rusty Home is resumed (`/test/ui` `appResumed=true`, `screen=home`) before
starting M5 checks; the test-mode fixture holds a screen wake lock. 3.2/3.3 are cold heavy
builds and may take a few minutes. Clean criteria require battery ≥30% or charging, Rusty
foreground, screen interactive, no input for ≥30 s and no input/foreground change during
the run; a run with Rusty backgrounded or low battery is correctly flagged `clean:false`
and fails M5-02/M5-06 rather than relaxing the criteria. Do not touch the screen or switch
apps during M5 (except the state-driven manual checks below).

Note on 3.5: one unmeasured priming warm-up call runs before the timed repeats so the
warm-up crate/cargo state is actually warm (same idea as 3.4's prebuild); measured
repeats and the 40% variance threshold are unchanged. 3.3 cancellation now interrupts
cargo and aborts the online fallback promptly (M5-07).

Automated M5 rows (see design §5): `M5-01` list_benchmarks definitions/modes/default
repeats; `M5-02` fast suite 3.4/3.5/3.6/3.7 structured results, mode labels, clean when
idle; `M5-03` noisy run via `benchmark_noise` + `wait_for_idle:false` → `clean:false`;
`M5-04` get_benchmark_result by jobId/id and unknown errors; `M5-05` repeated idle
variance (spreadPct ≤40%, varianceOk) for 3.4/3.5/3.7; `M5-06` heavy 3.2/3.3 end-to-end,
target/report, no busy leak; `M5-07` cancellable 3.3 (stop → cancelled, busy released,
next benchmark starts); `M5-08` assisted 3.1 shape + live samples model; `M5-09`
sanitization/no user projects; `M5-10` get_logs/stop on benchmark job; `M5-CLEANUP`;
`M5-18` report token self-check. Earlier cumulative M1–M4 rows must remain unchanged
(including M4-15 and M3a-05 M4 graphics acceptance).

**Both carried manual passes are required on the final APK, plus the new M5 manual pass:**

```sh
sh scripts/mcp-test/manual-m5.sh
sh scripts/mcp-test/manual-m4.sh
sh scripts/mcp-test/manual-m3a.sh
```

## 2. Manual checklist — `scripts/mcp-test/manual-m5.sh` (state-driven, no fixed timers)

| ID | Steps (taps only) | Expected | Result |
|---|---|---|---|
| M5-M1 | Script records current 3.1 sample count; then: Rusty → Settings → AI access (MCP) turn **OFF** AI access → swipe Rusty away from recents → tap Rusty icon and wait for Home/projects → turn AI access **ON** → turn **ON MCP test mode** | New cold-start sample recorded (count increased; `assisted:true`, `mode:"visible"`, context fields present, ms >0); user confirms Home opened normally; test mode stays ON for M5-M2 banner | |
| M5-M2 | Script sets the banner and starts `run_benchmark id 3.5 repeats 1 wait_for_idle:false`; tap/switch apps or interact during/around the run; script waits job and asks y/n | Result present with `clean:false` and non-empty `cleanFailed` containing activity/input/foreground criteria; user confirms interaction | |
| carried | Re-run `manual-m4.sh` (M4-M1..M4) and `manual-m3a.sh` (M3a-M1..M4) on the M5 APK | All rows PASS, `cleanup=gone` | |

The script turns test mode OFF at the end, never prints the token, and asserts the user
project list is unchanged (`cleanup=gone`; M5 creates no user projects — its 3.2–3.5
benchmark projects live in app-private `mcp/benchmarks/projects`). Reports:
`mcp-manual-m5-<ts>.md`; carried reports `mcp-manual-m4-<ts>.md`,
`mcp-manual-m3a-<ts>.md`.

Typed inputs: y/n confirmations printed in the terminal. Taps: disable/enable AI access,
swipe/relaunch Rusty, turn test mode ON/OFF, interact during the noisy run, plus carried
M4/M3a taps.

## 3. Pass criteria

- `run.sh m5`: all cumulative M1–M4 rows + M5-01..M5-10 + M5-CLEANUP + M5-18 PASS;
  `FAIL=0 BLOCKED=0 NOT_TESTED=0`.
- `manual-m5.sh`: M5-M1/M5-M2 PASS, `cleanup=gone`; carried `manual-m4.sh` +
  `manual-m3a.sh` PASS; no token in reports.
- Every benchmark result has device context, units, repeats, raw samples, mode label,
  clean/cleanFailed; noisy run explicitly `clean:false`; repeated idle runs within 40%
  spread threshold; 3.7 explicitly headless (`:gfxshot`), never compared to visible.
- Install `v0.3.8-m5` over `v0.3.7-m4` in place (projects/toolchain/token kept).
- **Do not claim PASS without user results.** Stop after M5 verification; **no M6 work**.
