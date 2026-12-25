# Rusty MCP Server — Phased Plan

**Status (2026-12-25):** M0 approved; **M1 APPROVED on `v0.3.1-m1`** — all 27 M1
checks PASS on the physical device (see `docs/device-test-mcp-m1.md`). `v0.3.1-m1` is
the M1 baseline. **M2 design APPROVED with amendments** — policy A deletion, two slices
**M2a** (tag `v0.3.2-m2a`, no editor UI behavior changes) and **M2b** (tag
`v0.3.3-m2b`, UI behavior); see `docs/specs/2026-12-20-mcp-server-m2-design.md`.
**M2a APPROVED on `v0.3.2-m2a`** (run report `PASS=51 FAIL=0 BLOCKED=0 NOT_TESTED=0`;
manual M2-31/M2-29L PASS; see `docs/device-test-mcp-m2a.md`). **M2b APPROVED on `v0.3.4-m2b2`** (cumulative `run.sh m2b` `PASS=54 FAIL=0
BLOCKED=0 NOT_TESTED=0`; manual pass all rows PASS incl. M2-29L/M2-31/M2-32..M2-37,
`cleanup=gone`; see `docs/device-test-mcp-m2b.md`). **M3 design written** in
`docs/specs/2026-12-23-mcp-server-m3-design.md`; M3 is split into **M3a** (tag
`v0.3.5-m3a`: build/run/jobs/diagnostics) and **M3b** (tag `v0.3.6-m3b`: rust-analyzer
tools), each with its own device gate. **M3a APPROVED on `v0.3.5-m3a1`** (cumulative `run.sh m3a` `PASS=72 FAIL=0 BLOCKED=0
NOT_TESTED=0`; manual M3a-M1..M4 PASS, `cleanup=gone`; see
`docs/device-test-mcp-m3a.md`; patch `v0.3.5-m3a1` fixed the `BuildService` start/stop
race crash from `v0.3.5-m3a`). **M3b APPROVED on `v0.3.6-m3b2`** (cumulative `run.sh m3b` `PASS=86 FAIL=0 BLOCKED=0
NOT_TESTED=0`; manual M3a-M1..M4 PASS, `cleanup=gone`; see
`docs/device-test-mcp-m3b.md`). **M3 complete.** **M4 APPROVED on `v0.3.7-m4`** (cumulative `run.sh m4` `PASS=103 FAIL=0 BLOCKED=0
NOT_TESTED=0`; `manual-m4.sh` M4-M1..M4 PASS, carried `manual-m3a.sh` PASS, cleanup gone;
see `docs/device-test-mcp-m4.md`; concurrency verified only for light triangle on this
device; `gfx_busy`/device-loss fallback remains implemented). **M4 complete.**
**M5 APPROVED on `v0.3.8-m5`** (cumulative `run.sh m5` `PASS=115 FAIL=0 BLOCKED=0
NOT_TESTED=0`; `manual-m5.sh` M5-M1/M5-M2 PASS, carried `manual-m4.sh` and
`manual-m3a.sh` PASS, `cleanup=gone`; see `docs/device-test-mcp-m5.md`; every benchmark
result labeled headless/visible and never compared across modes; 40% variance spread
threshold unchanged). **M5 complete.**
**M6 APPROVED on `v0.3.9-m6`** (cumulative `run.sh all` `PASS=123 FAIL=0 BLOCKED=0
NOT_TESTED=0`: 30-min soak PASS=120 cycles/767 calls/0 errors, low-memory trim, full
33-tool matrix, session log/port/token rotation, error pass; `manual-m6.sh` M6-M1..M3
PASS and carried `manual-m5.sh`/`manual-m4.sh`/`manual-m3a.sh` PASS, `cleanup=gone`; see
`docs/device-test-mcp-m6.md`, `docs/mcp-client-setup.md`, `docs/mcp/error-catalog.md`;
x86_64 physical device NOT TESTED/next). **M6 COMPLETE. No work after M6.**

## 1. Goal

Let a local AI agent (running in Termux or any local agent on the same phone) use Rusty through MCP tools.

- Everything is local: no cloud, no remote services.
- The agent must never disturb what the user sees on screen ("headless" = invisible to the user's UI).
- The agent works through semantic tools (create file, edit file, build, screenshot, benchmark), not by simulating taps.

## 2. Final Decisions (do not re-litigate)

1. **Server location:** the MCP server lives inside Rusty, as a foreground service, opt-in via Settings.
2. **Transport:** HTTP on `127.0.0.1` with a token. Alternatives may be proposed in Phase M0 only if localhost HTTP is proven unworkable.
3. **No click simulation / Accessibility.** Tools call the same domain layer the UI uses.
4. **Source of truth = files on disk.** The AI only sees saved files. Unsaved editor buffers are invisible to it.
5. **No locking or safety mechanism for user-vs-AI conflicts.** The AI wins. If a conflict happens while the AI is running, it is the human's responsibility to yield.
6. **Editor must reload when a file changes on disk** (file watcher). Without this, the user's next Save would silently overwrite the AI's work with a stale buffer.
7. **Show an "AI active" indicator** in the UI while an MCP session is live.
8. **Split Save and Run into two separate buttons.** Run builds from disk. If the buffer has unsaved changes, show a small marker that they are not included.
9. **Keep path safety** (all file operations confined to the project folder). This already passed device tests and is not about conflicts.
10. **arm64-v8a first.** x86_64 follows later.
11. **Client environment:** OpenCode 2.5.1 running inside the Alpine terminal of the Acode app, not Termux. Wherever this document says "Termux", read it as that environment. Consequences:
    - Scripts must be POSIX `sh` compatible with busybox `ash`; `curl` may need `apk add curl`.
    - `~` and `chmod` apply inside Acode's own Alpine root, not Rusty's storage; cross-app isolation checks must be rerun from this environment.
    - OpenCode 2.5.1 uses the V2 config shape (`mcp.servers.<name>`); the installed version is the source of truth.
    - The terminal and agent live in the Acode app, so they may be suspended when the user is in Rusty. M1 must test that the agent keeps running while Rusty is in the foreground.

## 3. Global Rules

- Do not claim a feature or test result without verification.
- Report status per tool and per phase as `PASS` / `FAIL` / `BLOCKED` / `NOT TESTED`.
- A phase is not done until its acceptance criteria are `PASS` on a real device.
- Every phase ships a Termux test script, a manual device checklist (`docs/device-test-mcp-<phase>.md`, same style as the existing `docs/device-test-v0.2.11.md`), and a tagged APK. See Section 3A for the testing mechanisms and gate rules; they are mandatory.
- Do not adopt GPL components without evaluating the license consequences for Rusty.
- Prefer small, reviewable PRs per phase.

## 3A. Testing and Phase Gates

Principle: **no phase starts until the previous phase is `PASS` on a real device, as reported by the user.** A flawed foundation must be caught in the phase that introduced it, not three phases later.

### 3A.1 Test mechanisms (built in M0/M1, extended every phase)

1. **Termux test kit** — `scripts/mcp-test/run.sh <phase>`
   - Plain `sh` + `curl` (jq optional). Reads URL and token from `~/.rusty-mcp.env`.
   - Tests the server from the same side the real agent will use (Termux, over localhost).
   - Prints one line per check: `[PASS|FAIL|BLOCKED] <id>: <description> (<evidence>)`.
   - On failure, includes the raw request and response.
   - Writes a report file `mcp-report-<phase>-<app-version>-<abi>-<timestamp>.md` and ends with a summary line and a non-zero exit code if any required check failed.
   - **Cumulative:** `run.sh m3` runs the M1, M2, and M3 checks, so earlier phases are regression-tested every time.

2. **In-app MCP status / self-test screen** (Settings, from M1 onward)
   - Shows: server on/off, port, connected client(s), last N tool calls with result and duration, last error.
   - Has a **Copy report** button. All text must be selectable and copyable (no screenshots of logs).
   - Purpose: cross-check the server's view against the client's view. If the script says PASS but the app shows an error (or the reverse), that is itself a finding.

3. **Manual device checklist** — `docs/device-test-mcp-<phase>.md`
   - For things a script cannot see: no visual disturbance, focus and keyboard state, editor reload, screen off, app swiped away.
   - Numbered steps, expected result, and a result column (`PASS` / `FAIL` / `NOT TESTED`), same style as `docs/device-test-v0.2.11.md`.

4. **Mandatory negative tests** in every phase where relevant: wrong or missing token, path traversal, killing the app mid-job, airplane mode, screen off, app swiped from recents, low memory, two clients at once.

5. **One tagged APK per phase** (versioned like existing releases). Every report states app version and ABI, so results are tied to a specific build.

### 3A.2 Gate rules

- Required checks are marked `must`. Any `FAIL` or `BLOCKED` on a `must` check blocks the next phase.
- `NOT TESTED` counts as not passed.
- The agent may run host, unit, and CI tests, but **device `PASS` is only recorded from the user's reported results.** CI green is never a substitute.
- Non-`must` gaps may be carried forward only if listed explicitly in a known-gaps section and approved by the user.
- When a check fails, the fix is verified by re-running the full cumulative run, not just the failed check.

### 3A.3 What the user does in each phase

| Phase | Script | Manual device checks | Gate |
|---|---|---|---|
| M0 | Spike scripts (token delivery, background survival timer, offscreen texture readback) | Review the blueprint; look at spike evidence | User approves blueprint and risks |
| M1 | `run.sh m1` | Background for 10+ min, screen off, swipe app away, toggle the setting off and on | All M1 `must` checks PASS |
| M2 | `run.sh m2` (includes M1) | Watch the UI while the agent creates/edits/renames/deletes; editor reload; Save vs Run buttons; unsaved marker; "AI active" indicator | All `must` PASS; no focus or screen takeover observed |
| M3 | `run.sh m3` (includes M1–M2) | Build and run terminal and wgpu projects; add a dependency to a graphics project (no full wgpu rebuild); `loop {}` stops; compare tool output with the Diagnostics screen | All `must` PASS |
| M4 | `run.sh m4` (includes M1–M3); screenshots saved to a folder you can open | Verify no flicker on your visible screen while the agent takes screenshots; panic and loop programs return clean errors | All `must` PASS |
| M5 | `run.sh m5` (includes M1–M4) | Run benchmarks idle, then deliberately use the phone during a run: result must be flagged `clean: false` | All `must` PASS; idle variance within stated tolerance |
| M6 | `run.sh all` | Soak test (30–60 min of continuous agent activity), low-memory scenario, full tool matrix | Every tool `PASS`; known gaps listed |

### 3A.4 What to paste back

After each run, paste the report file (or the in-app **Copy report** output) back. The agent then updates the status matrix. If anything is `FAIL`, paste the raw evidence included in the report.

## 4. Architecture Overview

```
Agent (Termux)  --HTTP+token-->  Rusty MCP service (foreground service)
                                        |
                                        v
                              Domain layer (shared with UI)
                  projects | files | build/run | analyzer | diagnostics | settings
                                        |
                        +---------------+----------------+
                        v                                v
                  UI (observes state,              :gfx process
                  never loses focus)               offscreen render -> PNG
```

Key points:

- The UI and MCP are two clients of one command layer. Neither calls the other.
- Screenshots are rendered offscreen in `:gfx` (render to a texture, read back, encode PNG). They never touch the Surface the user is looking at.
- Long operations (build, benchmark) run in the background under the existing foreground-service mechanism and report progress through MCP.

## 5. Phases

### Phase M0 — Audit and Blueprint (no production code)

Deliver a standalone engineering document covering:

- Transport options compared (localhost HTTP + token vs. alternatives), with the recommendation.
- **Token delivery across UIDs:** how a token generated in Rusty's private storage reaches Termux safely (different UID). Evaluate at least: user copies once from Settings, a shared-storage file, and any Android-supported IPC. State trade-offs honestly.
- Background survival: what Android does to a foreground service when Rusty is in the background or the screen is off; battery optimization and Doze impact.
- wgpu offscreen feasibility in `:gfx` (texture target, readback, format, size limits, memory on the test device).
- Benchmark inventory: map the currently pending items (3.1–3.5 and 3.7 from `docs/device-test-v0.2.11.md`) to concrete, automatable measurements, with units and pass/fail rules.
- MCP protocol choice (version, Streamable HTTP vs. SSE, tool schema conventions).
- Risk register and PoC specifications for M1 and M4.
- **Test kit design:** format of `run.sh`, check IDs and `must` flags per phase, report format, and the in-app status/self-test screen (Section 3A).
- Small spike scripts with measured evidence on the device: token delivery option, background survival timer, offscreen texture readback.

**Acceptance:** document reviewed and approved; risks that block M1 are listed with owners; spike evidence attached.

### Phase M1 — Transport PoC

- Foreground service hosting an HTTP MCP endpoint on `127.0.0.1`, token-protected, enabled from Settings.
- One tool: `list_projects`.
- Termux client can initialize, list tools, and call `list_projects`.
- Token delivery mechanism from M0 implemented and documented.
- Test kit skeleton: `scripts/mcp-test/run.sh m1`, report generation, and `docs/device-test-mcp-m1.md`.
- In-app MCP status screen with selectable text and a Copy report button.

**Acceptance (all must PASS on arm64 device):**

1. Termux calls `list_projects` successfully with a valid token.
2. A request with a missing or wrong token is rejected.
3. The server stays reachable while Rusty is in the background and while the screen is off (define a duration, e.g. 10 minutes, and report the measured result).
4. Disabling the setting stops the server and releases the port.

Do not start M2 until M1 is `PASS`.

**M1 status (2026-12-20): APPROVED — all 27 checks PASS on `v0.3.1-m1`.** M1 is done;
`v0.3.1-m1` is the baseline. M2 starts with design only.

### Phase M2 — Core Project and File Tools, Save/Run Split

**Status:** **design APPROVED with amendments (2026-12-20)** —
`docs/specs/2026-12-20-mcp-server-m2-design.md`. Policy A deletion (no extra guard; busy
consistency check `project_busy` during build/run). Implementation split: **M2a**
(project/file tools, status/auth logging, config writer, disk check; tag
`v0.3.2-m2a`) then **M2b** (Save/Run split, watcher/reload, AI-active indicator; tag
`v0.3.3-m2b`), each with its own gate/APK and a stop after each.

**M2a status (2026-12-21): APPROVED on `v0.3.2-m2a`** (automated PASS=51, manual
M2-31/M2-29L PASS after fixing the manual harness error_code exit code; carried M1
manual rows M1-16/17/18/20/21/23 were not re-verified on v0.3.2-m2a). SAF importer
behavior unchanged (`ProjectImporterTest` 10 tests before/after). The unreproduced M1 404
observation remains open; non-2xx method/path logging captures it if it recurs.

**M2b status (2026-12-23): APPROVED on `v0.3.4-m2b2`.** The v0.3.3 manual pass failed M1-16/M2-31 (status report too
long/oldest-first), M2-32..M2-37 (fixed user-action timers let the script edit before the
user reached Rusty; M2-33 could not prove dirty; M2-34 Save was not tapped). M2b.1 adds a
read-only `/test/ui` state route (test-mode only), an in-app TEST MODE banner, state-driven
manual waits with no fixed 5/6/8 s timers, a status summary at the top + newest-first
lists, and emulator UI tests that drive the real screens for M2-32..M2-37. Includes MCP
test mode switch (OFF by default, auto-off on service/app restart; test routes return
unknown-path 404 when OFF), Save/Run split, unsaved marker, ~500 ms polling watcher +
on-resume reload, dirty-buffer AI-wins reload + inline notice + Restore my version,
AI-active indicator, tree/dropdown/open-file notices; cumulative `run.sh m2b` with
test-mode TAPs and must checks M2-38..M2-40; one-pass `manual-m2b.sh` re-verifying carried
M1 manual rows, M2-29L, M2-31 and M2-32..M2-37. **No M3 work.**

Tools:

- Project: `list_projects`, `create_project`, `open_project`, `import_project`, `delete_project`
- File: `file_tree`, `read_file`, `write_file`, `patch_file`, `create_file`, `rename_file`, `delete_file`

UI/behavior changes:

- Separate **Save** and **Run** buttons; Run builds from disk; unsaved-changes marker.
- File watcher: editor reloads when a file changes on disk.
- "AI active" indicator during a live MCP session.
- Path safety applies to every tool (reject `..` traversal and absolute paths outside the project).

**Acceptance:**

1. AI creates, edits, renames, and deletes files; the user sees the project tree update without any focus change or screen takeover.
2. AI edits a file that is open in the editor; the editor reloads the new content.
3. Unsaved buffer content is never returned by `read_file`.
4. Run uses disk content, not the buffer.
5. Path traversal attempts fail with a clear error.

### Phase M3 — Build, Run, Analyzer, Diagnostics Tools

Tools:

- Build/run: `build`, `run`, `stop`, `get_logs` (stdout, stderr, durations, crates compiled/fresh), `add_dependency`
- Analyzer: `get_diagnostics`, `complete`, `goto_definition` (rust-analyzer)
- App diagnostics: `get_diagnostics_screen`, `get_cache_status`, `get_last_exits`, `get_toolchain_info`, `get_settings` (read-only), `clear_build_cache`, `warm_up`

Behavior:

- Build and run are asynchronous: start returns a job id; status/log tools poll it. Long jobs report progress.
- Structured results (JSON) with file:line:column for diagnostics.
- Builds started by MCP use the same shared cache and background foreground-service path as UI builds.

**Rules (M3):**

- **Headless:** an MCP build or run never navigates, opens a screen, takes focus or shows
  the keyboard. MCP jobs call the shared build/run domain directly.
- **Graphics projects are build-only in M3:** `build` works for graphics, while `run`
  returns a clear `graphics_run_unsupported` error until M4 offscreen rendering exists.
- **Conflict with user-started build/run:** AI has priority. Because UI and MCP share the
  cargo target/cache and project busy handle, a separate execution slot is not safe on
  this phone; the AI cancels/stops the UI job, takes over, and shows a non-blocking
  notice (no modal/focus/keyboard).
- **Jobs:** build/run/add_dependency/clear_build_cache/warm_up return job ids; long work
  is polled via `get_logs` (paginated) and cancelled with `stop`; MCP jobs register in the
  busy registry and release it on every path; builds keep running with the screen off via
  the foreground service.

**Acceptance:**

1. AI builds and runs a terminal project; graphics projects build headless (build-only in
   M3; run returns a clear error until M4). Results match what the UI shows.
2. Adding `cfg-if` to a graphics project does not trigger a full wgpu rebuild
   (regression guard for the cache behavior already fixed).
3. Diagnostics for a deliberate type error return the correct `file:line:column`.
4. `stop` terminates `loop {}` programs reliably and cancels in-progress jobs; busy state
   is released on success/failure/stop/crash.
5. Cache-related tools return the same values as the Diagnostics screen.
6. MCP build/run is headless and does not disturb UI focus/keyboard/screen; UI build/run
   conflict is taken over by AI with a non-blocking notice.

### Phase M4 — Graphics Tools (Offscreen Screenshot)

Tools:

- `screenshot_graphics` (offscreen render of the user's wgpu program in `:gfx`, returns PNG; parameters: size, frame index or time offset)
- `get_frame_stats` (frame times, count, min/avg/max, percentiles)
- `get_gfx_status` (running / crashed / stopped, last crash reason such as SIGSEGV)

Rules:

- Rendering must not touch or flicker the user's visible Surface.
- Enforce timeouts and memory limits; a crashing graphics program must not take down Rusty (existing `:gfx` isolation applies).
- Document what happens when the user is currently running the same program on screen.

**Acceptance:**

1. Screenshot of the triangle sample is correct (non-empty, expected resolution) while the user's screen shows something else, with no visible interruption.
2. A panicking or looping program returns a clean error, not a hang.
3. Frame stats are consistent with the on-screen result within a stated tolerance.

### Phase M5 — Benchmark Tools

Tools:

- `list_benchmarks`, `run_benchmark` (by id or suite), `get_benchmark_result`

Covers the currently pending performance benchmarks (3.1–3.5 and 3.7).

Rules:

- Every result includes device context: battery level and charging state, thermal status, foreground app, available memory, Rusty version, ABI.
- Mark a result `clean: false` if the device was not idle (user active, thermal throttling, low battery, other heavy foreground app).
- Results are JSON with units, repeat count, and raw samples, not just a summary number.
- Benchmarks run in the background and are cancellable.

**Acceptance:**

1. Each pending benchmark can be run end to end by the agent and returns structured results.
2. A deliberately noisy run (user interaction, heat) is flagged `clean: false`.
3. Repeated runs on an idle device are within a stated variance.

### Phase M6 — Hardening and Documentation

- Settings screen: enable/disable, port, token rotation, session log.
- Session log of tool calls (visible to the user).
- Termux client setup guide with a working example config.
- Full device test matrix across all MCP tools.
- Error-message pass: every failure is actionable and specific.
- Update PRD/roadmap docs.

**Acceptance:** every tool has a status of `PASS` in the test matrix on arm64; known gaps are listed explicitly. x86_64 is scheduled afterwards.

## 6. Tool Naming and Result Conventions

- Snake_case tool names, JSON in and out.
- Errors return a machine-readable code plus a human-readable message.
- Paths are always project-relative.
- Long-running tools return a job id; status/log tools take that id.
- No tool returns unsaved editor content.

## 7. Open Items for Phase M0 to Resolve

1. Final token delivery mechanism across UIDs.
2. Behavior when two MCP clients connect at once (default proposal: allow, last write wins).
3. Exact definition of "idle device" for benchmark cleanliness.
4. Whether the "AI active" indicator is per session or per tool call.

## 8. First Task for the Agent

Start with **Phase M0 only**. Do not write production code. Deliver the blueprint document, the M1/M4 PoC specifications, the test kit design (Section 3A), and the spike evidence, then wait for review. Do not begin M1 until the user has approved M0.
