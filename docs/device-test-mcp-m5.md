# Device test checklist — MCP Phase M5

**Status:** READY FOR DEVICE VERIFICATION on `v0.3.8-m5` (design+implementation done;
no device PASS yet). **No M6 work.**
**Baseline:** M1–M4 approved (`v0.3.7-m4` is M4 baseline).
**Design:** `docs/specs/2026-12-24-mcp-server-m5-design.md`.
**Carried constraint:** headless `:gfxshot` vs visible rendering are different perf
contexts; every benchmark result carries `mode: headless|visible` and they are never
compared as equivalent. No post-result threshold loosening without asking the user.

## 1. Automated — `scripts/mcp-test/run.sh m5` (cumulative M1–M5)

```sh
sh scripts/mcp-test/write-opencode-config.sh --check
. ~/.rusty-mcp.env
sh scripts/mcp-test/run.sh m5
```

Cumulative M1 (10-min timer/screen off), M2a, M2b test-mode taps, M3a, M3b, M4, then
M5. M5 TAP: **bring Rusty to the foreground (Home) and leave the phone untouched while
the M5 benchmarks run**; test mode keeps the screen on via a test-only wake lock. M5
results report proposed targets; the gates are structure/clean/idle-variance/noisy
clean:false/cancel/result retrieval. Report `mcp-report-m5-<version>-<abi>-<ts>.md`.

Automated rows M5-01..M5-10 + M5-18 (see design §5): benchmark list/modes; fast suite
clean structured results; noisy `clean:false` via test-fixture activity; result lookup
by jobId/id; repeated idle variance ≤40% spread; heavy 3.2/3.3 end-to-end; cancellable
3.3 plus busy release; assisted 3.1 shape; sanitization/cleanup/token self-check.

## 2. Manual checklist — `scripts/mcp-test/manual-m5.sh` (state-driven, no fixed timers)

| ID | Steps (taps only) | Expected | Result |
|---|---|---|---|
| M5-M1 | Disable AI access in Settings → swipe Rusty away from recents → tap Rusty icon → re-enable AI access → turn ON MCP test mode; script then reads `get_benchmark_result id 3.1` | New cold-start sample recorded (assisted=true, mode=visible, context present); no fixed timer; test mode then OFF | |
| M5-M2 | Script starts `run_benchmark id 3.5 repeats 1 wait_for_idle:false`; when banner says so, tap/switch apps during the run; script waits job | Result present with `clean:false` and non-empty `cleanFailed` (user input / left foreground); user confirms interaction | |
| carried | Re-run `manual-m4.sh` and `manual-m3a.sh` on the M5 APK | All rows PASS, `cleanup=gone` | |

## 3. Pass criteria

- `run.sh m5`: all cumulative M1–M4 rows + M5-01..M5-10 + M5-18 PASS; `FAIL=0
  BLOCKED=0 NOT_TESTED=0`.
- `manual-m5.sh`: M5-M1/M5-M2 PASS, `cleanup=gone`; carried `manual-m4.sh` +
  `manual-m3a.sh` PASS; no token in reports.
- Every benchmark result has device context, units, repeats, raw samples, mode label,
  clean/cleanFailed; noisy run explicitly `clean:false`; repeated idle runs within 40%
  spread threshold; 3.7 explicitly headless (`:gfxshot`), never compared to visible.
- Stop after M5 verification; **no M6 work**; do not claim device PASS without user
  results.
