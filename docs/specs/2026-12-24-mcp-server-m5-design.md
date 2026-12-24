# Rusty MCP Server — Phase M5 Design and Test Plan

**Status (2026-12-24): M5 APPROVED on `v0.3.8-m5`** — cumulative `run.sh m5`
`PASS=115 FAIL=0 BLOCKED=0 NOT_TESTED=0`
(`mcp-report-m5-0.3.8-m5-arm64-v8a-20261224-162548.md`); `manual-m5.sh` M5-M1/M5-M2 PASS,
`cleanup=gone` (`mcp-manual-m5-20261224-162938.md`); carried `manual-m4.sh` M4-M1..M4 PASS
(`mcp-manual-m4-20261224-163136.md`) and `manual-m3a.sh` M3a-M1..M4 PASS
(`mcp-manual-m3a-20261224-163344.md`), both `cleanup=gone`. **M5 COMPLETE; no M6 work
started.** Design was written and implemented without waiting for design approval as
directed; patch `v0.3.8-m5` fixed benchmark-build cancellation responsiveness and primed
3.5 (no threshold changes).
**Baseline:** M1 `v0.3.1-m1`, M2a `v0.3.2-m2a`, M2b `v0.3.4-m2b2`, M3a `v0.3.5-m3a1`,
M3b `v0.3.6-m3b2`, M4 `v0.3.7-m4` all APPROVED.
**Carried M4 constraints:**
1. Headless `:gfxshot` performance is not equivalent to visible rendering (p50 29.5 ms vs
   21.8 ms). Every benchmark result carries `mode: "headless"|"visible"`; results from
   different modes are never compared as equivalent. 3.7 is explicitly headless
   (`:gfxshot`); 3.1 and 3.6 are visible/app-context.
2. No pass threshold is loosened after seeing results without asking the user; measured
   baselines and thresholds are recorded in this doc before device runs. M4-M4 in §9.3 of
   the M4 design now matches the approved §8 tolerance (FPS ±35%, p50 ±50%/±12 ms, p90
   ±50%/±15 ms).

## 1. Scope and tools

- `list_benchmarks {}` → `{benchmarks:[...]}` definitions for 3.1–3.7 (id, name,
  description, units, mode, automated/assisted, defaultRepeats, target, metric).
- `run_benchmark {id? | suite?, repeats?, wait_for_idle?=true}` → async job
  `{jobId, kind:"benchmark", benchmarks:[ids], status:"queued"}`. Exactly one of `id`
  or `suite` (default suite `"all"`). Suites: `fast` = 3.4,3.5,3.6,3.7; `heavy` =
  3.2,3.3; `all` = 3.1..3.7. `repeats` 1..10 overrides per-benchmark default; heavy
  benchmarks default 1 (`3.2`,`3.3`), fast default 3 (`3.4`,`3.5`,`3.6`,`3.7`); 3.1
  assisted ignores repeats. `wait_for_idle:false` skips the pre-run idle wait (for
  noisy-run tests); default waits up to 45 s for clean idle conditions.
- `get_benchmark_result {jobId? | id?}` → job result (exact job snapshot with
  `benchmark` result and status) when `jobId` is given; latest persisted result for a
  benchmark id when `id` is given (for `3.1` returns live recorded cold-start samples);
  `benchmark_not_run` if none; `job_not_found` for unknown job.

Jobs are cancellable via existing `stop`/`get_logs`; the benchmark job kind is
`"benchmark"`, holds the reserved cache busy key `__rusty_cache__` for the whole run,
blocks concurrent MCP jobs (existing active-global conflict), and takes over an active UI
runner via M3 AI priority (non-blocking notice). Cancellation interrupts builds/warm-ups
and releases busy in `finally`.

## 2. Result shape (every benchmark result)

```
{
  "id": "3.4", "name": "Warm project build (deps cached, small edit)",
  "mode": "headless",                  // headless | visible — never compare across modes
  "units": "ms", "repeats": 3,
  "samples": [ ... raw values ... ],   // numeric for single-metric; {pssMb,cpuPercent} for 3.6
  "summary": {"min":..,"avg":..,"median":..,"max":..,"spreadPct":..},
  "varianceThresholdPct": 40,
  "varianceOk": true,                  // repeats < 2 or spreadPct <= 40
  "target": {"value": 5000, "met": true} | null,
  "assisted": false, "instructions": null,
  "clean": true, "cleanFailed": [],
  "context": {                         // start snapshot; contextEnd also stored
    "timestampMs": ..., "appVersion": "0.3.8-m5", "androidSdk": 31, "abi": "arm64-v8a",
    "deviceModel": "...", "batteryLevelPct": 87, "charging": false,
    "thermalStatus": "none|light|moderate|severe|critical|emergency|shutdown",
    "screenInteractive": true, "rustyForeground": true,
    "lastInputAgeMs": 41000, "availableMemoryBytes": ..., "lowMemory": false,
    "inputCount": 12, "appPauseCount": 2
  },
  "contextEnd": { ... }, "extra": { ... }
}
```

Job result: `{jobId, kind:"benchmark", status, benchmark:{suite, requested, results:
[result...], allClean: bool, startedAtMs, finishedAtMs}}`. Latest per-id results are
persisted in `filesDir/mcp/benchmarks/results.json` (sanitized, bounded).

## 3. Benchmarks 3.1–3.7

| ID | Mode | Default repeats | Units | Measurement | Target (report) |
|---|---|---|---|---|---|
| 3.1 Cold start (assisted; swipe/relaunch) | visible | 1 | ms | App records process-start → Home-ready automatically on launch into Home (persisted `cold_start.json`, last 20); `run_benchmark id 3.1` returns `assisted:true` + instructions + recorded samples/context; user stops AI access, swipes app away, launches Rusty, re-enables MCP for a real cold start (manual M5-M1). Input-idle criterion is not applied because launching requires a tap. | 2000 ms |
| 3.2 Warm-up cold | headless | 1 | ms | Clear shared target cache + cached decision (`benchmark 3.2`), run `WarmUp.runNow(force=true, ignoreBattery=true)`; wall ms + cargoMs/compiled/fresh in extra. | 120000 ms |
| 3.3 First graphics build from cleared cache | headless | 1 | ms | Clear shared target cache + decision, build internal `bench_gfx` graphics project (`ProjectBuilder.build(... manageCache=true)` with canonical lock/SDK); wall ms + compiled/fresh/cargoMs. | 120000 ms |
| 3.4 Warm project build (deps cached, small edit) | headless | 3 | ms | Internal `bench_small` terminal project prebuilt once, then one-character edit of `src/main.rs` + `ProjectBuilder.build(manageCache=false)` wall ms per repeat (restore after). | 5000 ms |
| 3.5 Warm-up warm (Retry warm-up) | headless | 3 | ms | One unmeasured priming `WarmUp.runNow(force=true, ignoreBattery=true)` ensures the warm-up project/crate and cargo metadata are warm (setup only; like 3.4 prebuild), then each measured repeat runs `WarmUp.runNow(force=true, ignoreBattery=true)` with warm cache; wall ms + cargoMs/compiled/fresh (+ primeMs/primeCompiled in extra). | 2000 ms |
| 3.6 Main-process PSS / idle CPU | visible | 3 | MB, % (100%=1 core) | Idle 2 s sample per repeat via `ResourceStats` main PSS (`mainPssKb/1024`) and CPU percent between samples. `samples:[{pssMb,cpuPercent}]`; summary per metric. | report only |
| 3.7 `:gfxshot`-process PSS | headless | 3 | MB | Start bundled `libgfx_triangle.so` headless in `:gfxshot` (`HeadlessGraphicsService` mode `run`), wait until state running, sample 2 s PSS of `:gfxshot` (`ResourceStats.gfxshotPssKb`), stop headless run; repeat. Explicitly labeled `mode:"headless"`; never compared with visible `:gfx` PSS. | report only |

Device context/clean criteria (blueprint): battery level ≥30% or charging; thermal
status below MODERATE; screen interactive; Rusty foreground; no touch/input for ≥30 s
before and during the run; available memory not low; no other build/benchmark/graphics
job/visible `:gfx` running (own benchmark excluded). Input/foreground changes during a
run are detected by global input-count/app-pause counters from MainActivity
(`dispatchTouchEvent`/`dispatchKeyEvent`/ON_PAUSE); any change or failed criterion sets
`clean:false` with `cleanFailed` reasons (`screen_off`, `rusty_not_foreground`,
`input_age_lt_30s`, `battery_low`, `thermal_moderate_plus`, `low_memory`,
`other_job_active`, `visible_gfx_running`, `user_input_during_run`,
`rusty_left_foreground_during_run`, `test_noise`). Unobservable foreground-app detail is
recorded as `rustyForeground` boolean and extra `foregroundApp:"rusty"|"other/unknown"`;
unknown is treated conservatively via the foreground criterion. Test mode adds fixture
actions `keep_screen_on`/`keep_screen_off` (screen wake lock for clean automated runs)
and `benchmark_noise` (simulates user activity for automated clean:false checks); both
are test-mode-only.

Variance threshold (fixed before device results, not loosened silently): for repeats ≥2,
`spreadPct = (max-min)/median*100 <= 40%` on timing/PSS samples; `varianceOk` recorded
and M5-04 gates on it. 3.6 idle CPU percent is recorded raw and not part of the variance
gate (PSS is).

## 4. Implementation outline

- `UserActivity`/`BenchmarkContext`/`ColdStartRecorder`/`BenchmarkStore` (Android);
  `MainActivity` touch/key/pause tracking; `ProjectsScreen` records cold-start-to-Home;
  `RustyApp` captures process start uptime; `ResourceStats` adds `:gfxshot` PSS.
- `McpBenchmarkRunner` executes definitions/repeats/clean/idle/variance and writes
  persisted last results; `McpJobManager` adds kind `"benchmark"` job (build/clear/
  warmup/headless-run reuse existing paths, cancellation, logs, stop, busy); jobs
  cancelled via existing stop; `McpM5Tools` definitions/dispatch; `McpService` composes
  it; test fixtures added under test mode.
- `scripts/mcp-test/run.sh m5` cumulative M1..M5 + `m5_checks.py`; `manual-m5.sh`;
  `docs/device-test-mcp-m5.md`; emulator `M5BenchmarkTest` (fast benchmark/list/result/
  noisy fixture/stop).

## 5. Test plan

### Automated — `scripts/mcp-test/run.sh m5` (cumulative M1..M5)
After test mode ON, user brings Rusty foreground and leaves the phone untouched for M5;
M5 checks acquire test-mode `keep_screen_on` and release at end; `m5_checks.py`:

| ID | Check |
|---|---|
| M5-01 | `list_benchmarks` contains 3.1–3.5,3.7 (+3.6) with ids/units/modes/assisted/default repeats; 3.7 labeled headless |
| M5-02 | `run_benchmark` fast suite (3.4,3.5,3.6,3.7) repeated defaults: job returns structured results for each, every result has mode/units/repeats/samples/summary/context/contextEnd/clean/cleanFailed; clean=true when idle; 3.6 visible vs 3.7 headless labels distinct (no cross-mode comparison) |
| M5-03 | Noisy run: test-mode fixture `benchmark_noise` + `run_benchmark id 3.5 wait_for_idle:false`: result `clean=false` with `cleanFailed` containing input/activity criteria |
| M5-04 | `get_benchmark_result`: by jobId matches job result; by id returns persisted last result; unknown job/id return `job_not_found`/`benchmark_not_run` |
| M5-05 | Repeated idle runs within stated variance: 3.4/3.5/3.7 samples length ≥2, spreadPct ≤40%, varianceOk true (from fast-suite results) |
| M5-06 | Heavy benchmarks end-to-end: `run_benchmark id 3.2 repeats 1` and `id 3.3 repeats 1` succeed with structured ms samples, clean context, targets/report; no busy leak |
| M5-07 | Cancellable: start `run_benchmark id 3.3 repeats 1`, wait running, `stop` → job `cancelled`, busy released (a quick `run_benchmark id 3.5 wait_for_idle:false` can start afterwards) |
| M5-08 | Assisted 3.1: `run_benchmark id 3.1` returns structured assisted result with instructions/assisted=true/mode visible/samples array; `get_benchmark_result id 3.1` live samples model; no forced automation of swipe/relaunch |
| M5-09 | Response/log sanitization: no token, no absolute app-private paths; no user projects created/left; `M5-CLEANUP`; report token self-check `M5-18` |
| M5-10 | `get_logs`/`stop` on benchmark job works; earlier cumulative M1–M4 rows unchanged (including M3a-05 M4 acceptance) |

### Manual checklist — `docs/device-test-mcp-m5.md` (`scripts/mcp-test/manual-m5.sh`)
State-driven, banner/test-mode, no fixed timers; only UI taps + observation:
- **M5-M1 (3.1 cold start assisted):** disable AI access (MCP) → swipe Rusty away → tap
  Rusty icon → re-enable AI access → test mode ON; script waits for service/test mode,
  calls `get_benchmark_result id 3.1`, checks a new sample with `assisted:true`,
  visible label/context recorded; test mode stays ON for the M5-M2 banner and is turned
  OFF at the end.
- **M5-M2 (noisy clean:false):** script starts `run_benchmark id 3.5 repeats 1
  wait_for_idle:false`; banner tells user to tap/switch apps during the run; script waits
  job; expects `clean:false` with failed criteria; user confirms they interacted.
- carried `manual-m4.sh` + `manual-m3a.sh` re-run on M5 APK (human-only UI/visual rows).

### Device gate
Signed `v0.3.8-m5` arm64 APK: `run.sh m5` PASS (`PASS=... FAIL=0 BLOCKED=0 NOT_TESTED=0`)
with M5-01..M5-10 + M5-18; `manual-m5.sh` M5-M1/M5-M2 PASS; carried `manual-m4.sh` +
`manual-m3a.sh` PASS; reports pasted. **No device PASS until user reports.** Stop after
M5 verification; no M6 work.
