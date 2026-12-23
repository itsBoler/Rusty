# Rusty MCP Server — Phase M3 Design and Test Plan

**Status:** APPROVED IN PRINCIPLE (2026-12-23) by the user's M3 brief; implementation
split into **M3a** (build/run/jobs/diagnostics; approved on **`v0.3.5-m3a1`**) and
**M3b** (rust-analyzer tools; tag **`v0.3.6-m3b`**, awaiting device verification).
Stop after each slice's device gate.
**Baseline:** M1 APPROVED on `v0.3.1-m1`; M2a APPROVED on `v0.3.2-m2a`; M2b APPROVED on
`v0.3.4-m2b2`.
**Client:** OpenCode 2.5.1 in Acode Alpine; loopback HTTP + Bearer token, legacy MCP
`initialize` + `Mcp-Session-Id`, JSON responses only.

## 1. Scope

### M3a

Async, cancellable, headless build/run jobs with paginated logs:

- `build` — build a project from disk (terminal or graphics; graphics is **build-only**).
- `run` — build then run a **terminal** project; graphics `run` returns a clear
  `graphics_run_unsupported` error until M4 offscreen rendering exists.
- `stop` — stop an active MCP job by `jobId` or active job for `project`; ends `loop {}`
  reliably and cancels builds/warm-up/cache jobs.
- `get_logs` — poll job status/result and read paginated stdout/stderr/info lines.
- `add_dependency` — validate + atomically add a crate to `Cargo.toml`, then build as a
  job (so a graphics dependency addition verifies the cache/no-wgpu-rebuild behavior).

App diagnostics tools (read-only unless stated):

- `get_diagnostics_screen` — structured Diagnostics screen contents (same values as UI).
- `get_cache_status` — cache keys/size/warm-up/decisions/slow builds.
- `get_last_exits` — previous process exits + uncaught exceptions.
- `get_toolchain_info` — installed toolchain/ABI/triple/size/presence.
- `get_settings` — read-only settings/server/build knobs; never the token.
- `clear_build_cache` — async job: delete shared target cache, record cleared decision.
- `warm_up` — async job: run the shared graphics warm-up (force optional).

### M3b (implemented; device verification pending on `v0.3.6-m3b`)

- `get_diagnostics` — rust-analyzer diagnostics for a project/file, normalized to
  project-relative `file:line:column`.
- `complete` — completion at a file line/column.
- `goto_definition` — definition target for a file line/column.
- A managed headless `rust-analyzer` child process (LSP over stdio, JSON-RPC), started
  lazily per project, idle-stopped, never touching UI/focus; bounded timeouts and
  output; no absolute app-private paths in results.

Toolchain bundle adds Termux `rust-analyzer` + `rust-src`. The analyzer works in a
shadow copy of the project (Cargo.toml with the `[lib]` cdylib wrapper removed) so
`src/main.rs` is a normal binary crate root; the real project is untouched. `WrapperBin`
adds `rustc`/`cargo` PATH aliases (launcher Cargo mode) so rust-analyzer can run the
toolchain through `/system/bin/linker64`. Older installed toolchains without analyzer
return `analyzer_unavailable` until reinstalled via Settings → Reinstall toolchain.

#### M3b tool contracts

- `get_diagnostics {project, path?, timeoutMs?=60000}` → validates project/file; diagnostics
  for the given editable `.rs` file or all editable `.rs` files:
  `{project, path?, diagnostics:[{file,line,column,endLine,endColumn,severity("error"|
  "warning"|"info"|"hint"),code?,source,message}], summary:{errors,warnings,total},
  elapsedMs}`. 1-based line/column, project-relative file.
- `complete {project, path, line, column, limit?=50, timeoutMs?=60000}` → 1-based
  line/column; `{project,path,line,column,items:[{label,kind?,kindCode?,detail?,
  documentation?,insertText?,sortText?}],truncated,elapsedMs}`; limit 1..100.
- `goto_definition {project, path, line, column, timeoutMs?=60000}` → `{project,path,line,
  column,definitions:[{file,line,column,endLine,endColumn}],found,elapsedMs}`; files
  project-relative, `<toolchain>/…` or `<external>`.
- Errors: `project_not_found`, `toolchain_not_installed`, `analyzer_unavailable`,
  `not_editable`, `path_escape`, `symlink_not_allowed`, `file_not_found`, `invalid_argument`,
  `analyzer_timeout`, `analyzer_failed`. Bounded timeout 1s..120s; idle session stops
  after 45s; outputs/messages sanitized and never contain the token or absolute app paths.

**Non-goals:** M4 offscreen graphics run/screenshot/frame stats; M5 benchmarks;
accessibility/click simulation; UI navigation/focus/keyboard from MCP.

## 2. Rules and decisions

1. **Headless:** MCP jobs call `ProjectBuilder`/`WarmUp`/`ExecutionController` directly;
   they never launch an Activity, set editor/graphics state, navigate, focus, or show the
   keyboard. `graphics` projects are build-only in M3.
2. **Async jobs:** every long operation returns `{jobId, kind, project, status:"queued"}`
   immediately. Work runs on a background coroutine/thread in the main process. Status,
   result and logs are polled with `get_logs`; `stop` cancels.
3. **Busy registry:** project jobs (`build`, `run`, `add_dependency`) acquire the shared
   `ProjectBusyRegistry` handle (`build`, then `terminal` for a run) and release it in
   `finally` on success, failure, cancellation, stop, or crash. Cache-wide jobs
   (`warm_up`, `clear_build_cache`) acquire a reserved `__rusty_cache__` key. Delete/rename
   during an MCP job still returns `project_busy`.
4. **Foreground service:** builds/warm-ups wrap work in `BuildForeground`; the MCP
   service is already foreground with a wake lock, so builds continue with the screen off.
5. **Conflict policy (user-started build/run):** the AI has priority. A separate
   execution slot is not safe on this phone because UI and MCP share one cargo target dir,
   cache key, warm-up mutex and project busy handle. When an MCP build/run/cache job starts
   while the UI runner is active, the MCP job cancels/stops the UI job (cargo interrupted
   and killed; terminal process stopped; busy released), takes over, and posts a
   **non-blocking notice** in Rusty ("AI stopped your build/run on <project>…"). No modal,
   focus or keyboard change. If the UI runner cannot be cancelled, the job fails with
   `project_busy`; no silent overlap.
6. **Cancellation:** `SystemProcessRunner` handles thread interruption by killing cargo;
   jobs use `runInterruptible`; `ExecutionController.stop()` terminates loop programs;
   `stop` waits for the job to reach a terminal state (bounded) and releases busy.
7. **Logs/results:** bounded in-memory job log lines with stable sequence numbers;
   `get_logs` supports `offset`/`limit` (default 200, max 1000) and optional `stream`
   filter, returning `totalLines`, `lines`, `truncated`, `nextOffset`. Paths in logs and
   diagnostics are sanitized: project-relative where possible, app/toolchain prefixes
   replaced with `<app>`/`<toolchain>`; no token, no absolute app-private paths.
8. **Diagnostics match UI:** shared `AppDiagnostics` helper computes the same derived/
   stored cache keys, warm-up pending, cache size, decisions, last warm-up, slow builds,
   exits, crashes and settings values the Diagnostics/Settings screens show. Settings
   tool never returns the token or token file contents.
9. **MCP tool calls stay quick:** validation errors are synchronous tool errors
   (`project_not_found`, `toolchain_not_installed`, `graphics_run_unsupported`,
   `dependency_exists`, `invalid_argument`, `project_busy` for another MCP job); build
   failures are job results (`status:"failed"` with diagnostics) not tool errors.
10. **Test mode** remains OFF by default and auto-off on service/app restart; `/test/ui`
    and `/test/fixture` stay test-mode-only.

## 3. Tool contracts (M3a)

### Job tools

- `build {project}` → `{jobId, kind:"build", project, status:"queued"}`.
- `run {project}` → terminal only; graphics → tool error `graphics_run_unsupported`;
  otherwise `{jobId, kind:"run", project, status:"queued"}`.
- `add_dependency {project, name, version?="*", features?:[string]}` → validates crate
  name/version/features and absence in `[dependencies]`; returns job id. The job
  atomically adds the dependency line to `Cargo.toml` then builds.
- `stop {jobId?|project?}` → `{jobId, kind, project, status, stopped}`. By project stops
  the active MCP job for that project; if none → `no_active_job`. Already finished →
  `stopped:false` with terminal status.
- `get_logs {jobId, offset?=0, limit?=200, stream?="all"|"stdout"|"stderr"|"info"}`:
  returns job status/timestamps/durations, `build` summary (`success, compiled, fresh,
  compiledCrates, cargoMs, exitCode, diagnostics:[{level,message,code,file,line,column,
  endLine,endColumn}]`), optional `run` summary (`exitCode, outcome, durationMs`),
  optional `error {code,message}`, and `logs {offset,limit,totalLines,lines:[{seq,
  stream,text}],truncated,nextOffset?}`.

Job statuses: `queued`, `running`, `succeeded`, `failed`, `cancelled`, `stopped`.
`get_logs` on a finished job keeps returning its result/logs (bounded history, last 50
jobs).

### Diagnostics tools

- `get_diagnostics_screen {}` → app/rustc/profile, derived/stored cache keys, warm-up
  pending, cache size bytes/text, relative cache/lock labels, cache decisions, last
  warm-up, slow builds, exits, crashes, summary text.
- `get_cache_status {}` → derivedKey, storedKey, warmUpPending, cacheSizeBytes,
  cacheSizeText, warmUpRunning, warmUpFailed, warmUpProgressText, cacheDecisions,
  lastWarmUp, slowBuilds.
- `get_last_exits {}` → exits (timestamp, process, reason, label, status, importance,
  description, isCrash) and crashes text/summary.
- `get_toolchain_info {}` → installed, androidAbi, toolchainAbi, rustVersion, triple,
  installedSizeBytes, productionInstalled, validationInstalled, rustcPresent,
  cargoPresent, sdkPresent.
- `get_settings {}` → appVersion, androidAbi, androidSdkInt, mcpEnabled,
  mcpServerRunning, mcpPort, mcpFixedPort, mcpReselected, mcpTestMode,
  toolchainInstalled, rustVersion, cacheSizeBytes/Text, freeSpaceBytes/Text,
  buildJobs, fingerprintTrace, developerBuild. **Never** token.
- `clear_build_cache {}` → async job `{jobId, kind:"clear_build_cache"}`; deletes
  shared target dir, records cleared decision; result `{clearedBytes, storedKeyBefore,
  cacheSizeAfter}`.
- `warm_up {force?:false}` → async job `{jobId, kind:"warm_up"}`; toolchain required;
  result `{ok, durationMs, compiled, fresh}`.

## 4. Implementation outline

- `McpJobStore` (pure JVM): bounded job records, log line buffer, pagination, status
  transitions.
- `McpJobManager` (Android): starts/cancels jobs, UI takeover via
  `ProjectRunnerController.cancelForAi()`, busy registry, `BuildForeground`, build/run/
  add-dependency/warm-up/clear-cache execution, log sanitization, non-blocking notice in
  `RustyDomain.aiNotice`.
- `CargoToml` (pure JVM): add dependency line preserving formatting; validation.
- `AppDiagnostics` (Android): shared Diagnostics/Settings snapshot helpers.
- `McpM3Tools` implements the M3a tool definitions/dispatch; `McpService` composes it
  with the M2a `McpTools`.
- `ProjectRunnerController`: active job tracking + `cancelForAi()`; builds run under
  `runInterruptible`; `SystemProcessRunner` handles interruption by killing cargo.
- MainActivity: non-blocking AI notice banner; no focus/keyboard changes.
- `ProjectBuilder`/`Builder`/`WarmUp`/`ExecutionController`: optional line/output
  callbacks for live job logs; cancellation-safe.

## 5. Test plan

### Automated (`scripts/mcp-test/run.sh m3a`, cumulative M1 + M2a + M2b + M3a)

Test mode TAPs from `run.sh m2b` remain; M3a checks run after M2 checks. New report
`mcp-report-m3a-<version>-<abi>-<timestamp>.md`.

| ID | Check |
|---|---|
| M3a-01 | `build` returns jobId quickly; terminal build succeeds; `get_logs` status/result + pagination (`offset`/`limit`/`totalLines`/`truncated`/`nextOffset`) |
| M3a-02 | Deliberate type error reports correct project-relative `file:line:column`; job status failed; diagnostics structured |
| M3a-03 | `run` terminal job executes program and returns output in logs; status succeeded; exit code 0 |
| M3a-04 | `stop` terminates a `loop {}` run reliably; status stopped; busy released; project deletable afterwards |
| M3a-05 | `run` on graphics project returns clear `graphics_run_unsupported` error (no job) |
| M3a-06 | Graphics `build` succeeds headless (build-only) |
| M3a-07 | `add_dependency` cfg-if on graphics project succeeds and does **not** compile wgpu/naga/rusty-graphics; cache/lock behavior preserved |
| M3a-08 | `add_dependency` validation: bad name/features, existing dependency, missing project; no disk change on validation error |
| M3a-09 | During MCP build/run, `delete_project`/`rename_file`/`delete_file` return `project_busy`; after finish/cancel/stop busy released |
| M3a-10 | `stop` cancels an in-progress build/add_dependency/warm_up job; status cancelled; busy released |
| M3a-11 | `get_logs` unknown job → `job_not_found`; pagination limits enforced; no absolute app-private paths/token in logs/results |
| M3a-12 | `get_diagnostics_screen` / `get_cache_status` values match Diagnostics screen (derived/stored keys, warm pending, cache size, decisions, last warm-up) |
| M3a-13 | `get_last_exits` matches CrashStore data; `get_toolchain_info` fields correct; `get_settings` read-only and contains no token |
| M3a-14 | `clear_build_cache` job clears target and records cleared decision; cache status reflects it |
| M3a-15 | `warm_up` job runs/succeeds and cache status shows warm-up complete/pending correctly |
| M3a-16 | Headless: MCP build/run does not change UI screen/focus/keyboard (test-mode UI state unchanged; emulator UI test) |
| M3a-17 | UI conflict: user-started Run/build is cancelled by AI job; non-blocking notice shown; AI job succeeds (emulator integration test + manual) |
| M3a-18 | Token-redaction self-check on generated M3a report (0 occurrences) |

Emulator integration tests (`app/src/androidTest`): real toolchain build/run/stop/cancel,
diagnostics values vs helpers, headless screen unchanged, UI takeover notice, busy
release, add_dependency Cargo.toml + no wgpu rebuild (warm-cache assume when not warm).

### Manual (`scripts/mcp-test/manual-m3a.sh`, state-driven, no fixed timers, test mode ON)

- M3a-M1 (headless/no visual disturbance): user is on Home or editor; script starts an
  MCP build and terminal run; banner/probe verifies screen/focus/keyboard unchanged;
  user confirms while state on screen.
- M3a-M2 (conflict takeover): user taps Run on a throwaway terminal project; script
  starts an MCP build/run; UI job is stopped, non-blocking AI notice appears; user
  confirms notice while visible; AI job completes; cleanup asserted gone.
- M3a-M3 (screen-off build persistence): script starts a build/warm-up job; user turns
  screen off; script polls job to completion; user confirms screen was off; job
  succeeded and busy released. No fixed timers; script waits for state.

### M3b automated (`scripts/mcp-test/run.sh m3b`, cumulative M1 + M2a + M2b + M3a + M3b)

`m3b_checks.py` runs while test mode is ON after the M3a rows; report
`mcp-report-m3b-<version>-<abi>-<timestamp>.md`.

| ID | Check |
|---|---|
| M3b-01 | tools/list includes `get_diagnostics`, `complete`, `goto_definition`; `get_toolchain_info` shows `rustAnalyzerPresent`/`rustSrcPresent` true |
| M3b-02 | clean project `get_diagnostics` returns no diagnostics |
| M3b-03 | deliberate type error returns correct project-relative `file:line:column` (E0308) with summary errors |
| M3b-04 | analyzer path validation errors (`path_escape`, `file_not_found`, `not_editable`, `project_not_found`) |
| M3b-05 | `complete` returns the expected local symbol and honors `limit`/`truncated` |
| M3b-06 | `complete` rejects out-of-range line/column, bad timeout and missing arguments |
| M3b-07 | `goto_definition` returns the correct project-relative definition target |
| M3b-08 | `goto_definition` on an unresolved symbol returns `found:false`, empty list |
| M3b-09 | `goto_definition` path errors |
| M3b-10 | analyzer tools are headless: `/test/ui` screen/editor/banner/notice unchanged |
| M3b-11 | analyzer responses sanitized (no app-private paths or token) |
| M3b-12 | repeated analyzer calls reuse the session and stay consistent |

### Device gate

`run.sh m3a` PASS + manual-m3a PASS on the signed `v0.3.5-m3a` APK; paste both reports.
**M3a APPROVED on `v0.3.5-m3a1`** (`PASS=72 FAIL=0 BLOCKED=0 NOT_TESTED=0`; manual
M3a-M1..M4 PASS, `cleanup=gone`).
M3b gate: on `v0.3.6-m3b`, reinstall the toolchain once (adds rust-analyzer + rust-src),
run cumulative `run.sh m3b` (all M1/M2a/M2b/M3a/M3b rows PASS) and re-run carried
`manual-m3a.sh` (M3a-M1..M4 PASS, `cleanup=gone`); paste both reports on the M3b APK.
M4 offscreen rendering does not start until M3b is approved.
