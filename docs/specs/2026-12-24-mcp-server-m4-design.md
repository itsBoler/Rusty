# Rusty MCP Server — Phase M4 Design and Test Plan

**Status (2026-12-24): M4 APPROVED on `v0.3.7-m4`** — cumulative `run.sh m4`
`PASS=103 FAIL=0 BLOCKED=0 NOT_TESTED=0`
(`mcp-report-m4-0.3.7-m4-arm64-v8a-20261224-111415.md`); `manual-m4.sh` all rows PASS
incl. M4-M4 equal-window FPS/interval stats (`mcp-manual-m4-20261224-112837.md`);
carried `manual-m3a.sh` all rows PASS, `cleanup=gone`
(`mcp-manual-m3a-20261224-111935.md`). **M4 COMPLETE; no M5 work started.**
Step-1 concurrency gate PASS on arm64 for the light triangle; `gfx_busy`/device-loss
fallback remains implemented; concurrency is verified only for light workloads. Spike
APK was throwaway (branch `spike-m4-offscreen`, tag `v0.3.7-m4spike1`, commit `92e1cc9`) and is not merged.
**Baseline:** M1 APPROVED on `v0.3.1-m1`; M2a APPROVED on `v0.3.2-m2a`; M2b APPROVED on
`v0.3.4-m2b2`; M3a APPROVED on `v0.3.5-m3a1`; **M3b APPROVED on `v0.3.6-m3b2`**.
**Target:** next signed slice `v0.3.7-m4`. **Install-over-spike:** `v0.3.7-m4` uses base
`0.3.7` → versionCode 307 (equal to throwaway `v0.3.7-m4spike1`, also 307) and the same
`CN=Rusty Release` signing key as `v0.3.6-m3b2`, so it installs in place over the spike
APK without uninstalling and keeps projects, toolchain, and MCP token/config. Verify
versionCode/signature before sending the APK.
**Client:** OpenCode 2.5.1 in Acode Alpine; loopback HTTP + Bearer token, legacy MCP
`initialize` + `Mcp-Session-Id`, JSON responses only.

## 1. Goal and scope

M4 adds headless graphics tools without disturbing the visible UI or the visible `:gfx`
viewport:

- `screenshot_graphics` — render the user's compiled wgpu program offscreen, return PNG
  (MCP `image/png` content block) + structured metadata, and save the PNG to a
  user-openable Downloads folder.
- `get_frame_stats` — run a bounded headless run over an equal fixed measurement window
  and return FPS + start-to-start frame-interval statistics (`frames`, `intervals`, `fps`,
  interval `min/avg/max/p50/p90/p99`, plus render-callback diagnostics).
- `get_gfx_status` — report visible `:gfx` and headless `:gfxshot` state
  (idle/running/finished/stopped/crashed), last outcome/crash reason (e.g. SIGSEGV), and
  last frame stats/screenshot summaries.
- Headless graphics `run` — `run {project}` on a graphics project builds and runs the
  program in `:gfxshot` with an offscreen target until it exits/panics/crashes or is
  stopped with `stop`; no visible Activity/surface/focus/keyboard. M3's
  `graphics_run_unsupported` error is removed for M4.

**Non-goals (M4):** M5 benchmarks, M6 hardening, `MediaProjection`/screen capture,
accessibility/click simulation, visible-screenshot capture, arbitrary non-rusty/wgpu
programs, or making M4's hidden graphics run render to the user's visible SurfaceView.

**Anti-goals:** visible flicker/focus/keyboard change; taking over the user's visible
`:gfx` process for headless work; crashing the main/editor process on user panic/SIGSEGV/
loop; returning stale or guessed frame stats/screenshots; leaking token or absolute
app-private paths in results.

## 2. Spike evidence (arm64 test device)

Device: Xiaomi 220333QAG, Android 12 (API 31), arm64-v8a. Spike APK `v0.3.7-m4spike1`
(throwaway, SHA-256 `7eb9bc2df46ac66315bbda66fd2fa3ed6cb0878f8cf2a4952e3d80715dbc370a`).

### 2.1 Approach A — ImageReader-backed Surface in `:gfx` (PROVEN)

Spike activity in `:gfx` created `ImageReader.newInstance(640, 480, PixelFormat.RGBA_8888, 2)`
and passed `imageReader.surface` to the existing `GraphicsHost.start(...)` (same JNI
`ANativeWindow_fromSurface` + wgpu `Context::new` path). The program was the **unmodified**
bundled `libgfx_triangle.so` produced by the normal graphics template/SDK build
(`rusty_wrapper::rusty_graphics_program!` + `rusty::gfx::run_wgpu`). No user source or
ABI changes.

Observed on device (`m4_spike_report.txt`, `Download/RustyM4Spike/`):

| Field | Result |
|---|---|
| process | `org.rusty.app:gfx` |
| program | `libgfx_triangle.so` (normal template build, unmodified) |
| surface | `ImageReader` 640×480 `RGBA_8888`, `maxImages=2` |
| `GraphicsHost.start` | `true` |
| first image captured | 278 ms after start, `imagesSeen=1` |
| frames before stop | 28 (`outcome=code=0 frames=28`) |
| plane layout | `rowStride=2560`, `pixelStride=4`, 1 plane, format 1 |
| readback PNG | 640×480 RGBA, 3,560 bytes, SHA-256 `c4fee2cdc4cc39fd1676988c5ff3f22a2e8acae0265e10458086a0cffb33a1f1` |
| pixels verified | background corner `(69,69,85)` (251,905 px), orange triangle center `(255,206,129)` (55,295 px); PNG visually inspected: correct triangle |
| saved location | MediaStore `Download/RustyM4Spike/m4_spike_triangle_640x480.png` (readable/opened from storage) |

**What user code must change for A: none.** Existing compiled `run_wgpu`/template programs
keep the same ABI and render to the ImageReader Surface as if it were any Android native
window. Programs that create their own additional surfaces or rely on visible-surface
resize/pause semantics still work with the normal window path; no source edits are needed
for the template programs. (Graphics programs not using `rusty::gfx::run_wgpu` are outside
the guaranteed frame-stats contract; a program that presents any frame still renders for
screenshots.)

**Spike scope note:** the proof ran in `:gfx` (matching the request) and did not yet test a
separate `:gfxshot` process, simultaneous visible `:gfx` + `:gfxshot` GPU contexts, or
panic/loop/SIGSEGV under the headless service. Those remain implementation-phase gates
(M4-05..M4-09, M4-11, M4-15) before M4 approval; the mechanism is the same
`GraphicsHost` JNI + `ImageReader` path in a graphics child process.

### 2.2 Approach B — rendering to a texture through wrapper/template changes (EVALUATED)

Mechanism: add an offscreen target to `rusty::gfx::Context` (e.g. `Rgba8UnormSrgb` texture
with `RENDER_ATTACHMENT | COPY_SRC`), route `render_triangle`/`clear`/`resize` to that
texture, copy texture→buffer→mapped RGBA, and let the host encode PNG. The
`rusty_graphics_program!` wrapper/template selects offscreen mode (env/ABI flag), or a new
`run_wgpu_offscreen` API is added.

- **What user code changes:**
  - Programs using only `run_wgpu` + `Context::{render_triangle, clear, resize, config,
    format}` (both current templates and most SDK-loop programs): **no source change** if
    the wrapper/SDK selects the offscreen target transparently; but every project must be
    **recompiled** against the updated SDK (SDK fingerprint/cache-key bump).
  - Programs that depend on the visible surface/swapchain directly, read `host_window()`,
    build their own raw wgpu surface, or rely on presentation timing: must be changed to
    use the new offscreen API/readback (or remain visible-only and return
    `stats_unavailable`/`screenshot_unsupported`). A separate `run_wgpu_offscreen` API is
    an explicit source change at the call site; transparent selection avoids that.
  - Frame stats instrumentation also changes the SDK, so M4 already requires an SDK
    fingerprint/cache-key bump even though A needs no user source change (existing
    programs need a rebuild for stats only).
- **Trade-offs vs A:** deterministic texture capture and no Surface dependency, but
  changes the public SDK/ABI, forces project rebuild/cache-key invalidation, risks
  diverging from visible rendering behavior, and cannot screenshot an older compiled
  program without rebuild.
- **Verdict:** A is the primary design (proven with unmodified user program, no
  recompile, same visible/offscreen rendering path). Keep B as the documented fallback
  only if separate-process Surface/GPU contention fails on device; if adopted, re-scope
  the SDK/ABI/cache-key work before implementing.

## 3. Runtime architecture

### 3.1 Processes and services

- **Visible `:gfx`** (existing `GraphicsActivity`): unchanged surface path, plus optional
  visible frame-stats file/status publishing; never used by MCP headless operations.
- **Headless `HeadlessGraphicsService` in `android:process=":gfxshot"`**:
  - Bound service (Messenger/JSON request–reply) with one operation at a time; no
    Activity, no `SurfaceView`, no window focus, no IME.
  - Creates `ImageReader` (default 640×480; bounds in §5), starts the compiled user
    program through `GraphicsHost.start(programPath, imageReader.surface, width, height,
    resultPath, statsPath)` in `:gfxshot`.
  - Drains/acquires images per mode: capture one frame for screenshot, close images
    continuously for `run`, read stats after bounded stop for frame stats.
  - Stops/kills only itself (`Process.killProcess(myPid())`) if a user program hangs after
    stop; main process and visible `:gfx` survive.
  - Idle-stops after replying (`stopSelf()`); next request starts a fresh process; no
    persistent GPU memory. While a long headless `run` job is active it uses a
    low-importance ongoing notification (same "Rusty" channel style, no sound/vibration)
    so Android keeps `:gfxshot` alive with the screen off; no Activity/flash.
- **Main process (MCP service + `McpJobManager`)**:
  - `HeadlessGfxClient` binds `:gfxshot`, sends JSON request via Messenger, enforces its
    own overall timeout (+5 s over service timeout), receives result JSON + app-private
    PNG/stats file paths, reads/caps PNG, returns MCP result.
  - Shared status file `filesDir/mcp/gfx/status.json` (atomic write, bounded) populated by
    both `:gfx` and `:gfxshot` for `get_gfx_status`; main adds live process state from
    `ActivityManager` and `ApplicationExitInfo` for crash reasons.
  - Result files per request under `filesDir/mcp/gfx/<requestId>/` (result text/stats from
    SDK, status); bounded retention (keep last 20, delete old after response) — the
    user-visible PNG copy remains in Downloads.
  - Service path validation: program path must canonicalize under the app's project/target
    directories and end in `.so`; reject anything else.
- **No UI/focus path:** no Activity is started, no `UiProbe` fields change, no visible
  graphics state is mutated; headless UI state is verified via `/test/ui` while test mode
  is ON.

### 3.2 ImageReader readback

- `ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)`.
- Capture first matching image (`frame_index` counts delivered images; `time_offset_ms`
  waits from program start), copy each row using `rowStride`/`pixelStride` into an
  `IntArray` (ARGB), create `Bitmap.Config.ARGB_8888`, encode PNG into a bounded byte
  array; close the `Image` promptly; close reader/window after stop.
- Save PNG to MediaStore `Downloads/Rusty/screenshots/<project>-<ts>-<w>x<h>.png`
  (API 29+; external-files fallback on API 28), return relative label
  `Download/Rusty/screenshots/...` (never absolute app-private paths).
- Return MCP content blocks: text metadata + `{type:"image", mimeType:"image/png",
  data: base64(png)}`; `structuredContent` contains metadata without base64.

### 3.3 Frame stats instrumentation (SDK)

- `rusty::gfx::run_wgpu` records **both**:
  - **render callback time**: `Instant::now()` before `render(&mut context)`, elapsed
    after return (includes `queue.submit`/`present`; the template's 16 ms sleep is inside
    the callback and dominates this value);
  - **frame interval (start-to-start)**: time between the start timestamps of consecutive
    render callbacks (the primary frame-rate metric; includes render + sleep + any
    vsync/backpressure between frames).
  `rusty::run` may also record for non-wgpu graphics, but `run_wgpu` is the guaranteed M4
  contract.
- Hosts set `RUSTY_GFX_STATS_PATH` (extend `GraphicsHost.start`/JNI with an optional stats
  path; process env). `run_wgpu` writes a text/JSON stats file atomically on exit/stop
  via a Drop guard (so panic unwinds still flush partial samples). Existing result file
  continues to receive `ok frames=N` / panic/crash outcome.
- **Measurement window:** fixed equal `measurement_window_ms` (default 3000 ms;
  500..10000) starting at the first frame start; only frames whose start is inside the
  window count (first frame has no interval; `intervals = frames - 1`). Visible and
  headless runs use the same configured window; raw counts from different durations are
  never compared.
- Stats fields: `version`, `width`, `height`, `measurementWindowMs`, `windowMs` (actual),
  `windowComplete`, `frames`, `intervals`, `fps` (`intervals / windowSeconds` over the
  fixed window), `interval` stats `{minMs, avgMs, maxMs, p50Ms, p90Ms, p99Ms}`, `render`
  stats `{minMs, avgMs, maxMs, p50Ms, p90Ms, p99Ms}`, `sampled`, `dropped`. Keep up to
  100,000 f64 samples per metric (≈1.6 MB total) and report `dropped` beyond that;
  nearest-rank percentiles.
- `GraphicsActivity` (visible) passes a per-project stats path and publishes last visible
  stats/outcome to the shared status file; `get_gfx_status` exposes
  `visible.lastFrameStats`; `get_frame_stats` runs headless and returns the same shape.
- Programs that do not use the instrumented SDK loop (no stats file) get an explicit
  `stats_unavailable` error; never fabricated numbers.

## 4. Tool contracts

`McpToolResult` is extended with optional extra MCP content blocks (used for the image);
`McpHttpServer` emits `content: [text, image]`, `structuredContent: metadata`,
`isError`. Tokens/absolute app-private paths are sanitized everywhere.

### 4.1 `screenshot_graphics` (synchronous, bounded)

`screenshot_graphics {project, width?=640, height?=480, time_offset_ms?=0, frame_index?,
timeoutMs?=10000}`

- Requires `project` of kind `graphics`; requires an up-to-date compiled library (built by
  `build`/`run`; otherwise `build_required`); rejects while a build/warm-up holds the
  project busy (`project_busy`). Allowed while the user's visible run of the same project
  is active (§7).
- Bounds: `width`/`height` 16..2048, pixels ≤ 4,194,304; `time_offset_ms` 0..`timeoutMs`;
  `frame_index` 0..100000; at most one of `frame_index`/non-zero `time_offset_ms`;
  `timeoutMs` 1000..30000.
- Starts program in `:gfxshot` with ImageReader; captures the requested frame/time, stops
  the program, waits ≤2 s for graceful exit then kills `:gfxshot` only; returns:
  - content: text summary + image/png block;
  - structured:
    `{project, width, height, pngBytes, pngSha256, savedPath:"Download/Rusty/screenshots/…",
    capturedAtMs, frameIndex, imagesSeen, imageFormat:"RGBA_8888", rowStride, pixelStride,
    cornerRgb:[r,g,b], centerRgb:[r,g,b], nonBackgroundPixels, elapsedMs}`.
- Errors: `invalid_argument`, `size_too_large`, `project_not_found`,
  `project_not_graphics`, `build_required`, `project_busy`, `gfxshot_busy`,
  `gfx_init_failed`, `gfx_timeout`, `no_frame`, `program_panicked`, `program_crashed`
  (with signal reason), `screenshot_too_large` (PNG > 8 MiB), `gfx_unavailable`,
  `internal_error`. No absolute app paths; no token.

### 4.2 `get_frame_stats` (synchronous, bounded)

`get_frame_stats {project, width?=640, height?=480, measurement_window_ms?=3000}`

- Same project/build/busy rules as screenshot (does not need visible run stopped; does not
  touch visible `:gfx`).
- Runs headless in `:gfxshot` for the fixed `measurement_window_ms` (default 3000 ms,
  range 500..10000; overall timeout = window + 15 s max, stop grace 2 s), drains images
  to keep the loop running, stops the program cleanly, reads SDK stats file.
- Returns `{project, width, height, measurementWindowMs, windowMs, windowComplete, frames,
  intervals, fps, interval:{minMs, avgMs, maxMs, p50Ms, p90Ms, p99Ms},
  render:{minMs, avgMs, maxMs, p50Ms, p90Ms, p99Ms}, sampled, dropped, exitedEarly,
  elapsedMs, statsVersion}`. `fps` and `interval` are the primary comparison metrics;
  `render` is diagnostic.
- If the program exits early with at least one complete interval: success with
  `exitedEarly:true`/`windowComplete:false` and actual `windowMs`; zero intervals/frames
  → `no_frames`; panic/crash → `program_panicked`/`program_crashed`; no stats file →
  `stats_unavailable`; timeout → `gfx_timeout`; busy/size/build errors as above.

### 4.3 `get_gfx_status` (synchronous, fast)

`get_gfx_status {project?}` → no host launch, reads shared status + live processes:

```
{
  "visible": {
    "processAlive": bool, "state": "idle"|"running"|"finished"|"stopped"|"crashed",
    "project": string|null, "lastOutcome": string|null,
    "lastCrashReason": string|null,         // e.g. "SIGSEGV, e.g. stack overflow…"
    "lastFrameStats": {count,minMs,avgMs,maxMs,p50Ms,p90Ms,p99Ms,...}|null
  },
  "headless": {
    "processAlive": bool, "state": "idle"|"running"|"stopped"|"finished"|"crashed",
    "project": string|null, "mode": "screenshot"|"frame_stats"|"run"|null,
    "requestId": string|null, "lastOutcome": string|null,
    "lastCrashReason": string|null, "lastScreenshot": {…metadata…}|null,
    "lastFrameStats": {…}|null, "lastError": {code,message}|null
  },
  "processes": {"gfx": bool, "gfxshot": bool},
  "project": {name, status…}?   // when project filter supplied
}
```

States are labeled visible vs headless; a headless run is never reported as visible.
`lastCrashReason` maps result-file `program crashed (signal N)` and
`ApplicationExitInfo` for `:gfx`/`:gfxshot` to friendly signal names (SIGSEGV/SIGABRT/…).
A crashed/idle `:gfxshot` reports crashed + reason until the next run.

### 4.4 Headless graphics `run` (async job)

`run {project}` on a **graphics** project now returns `{jobId, kind:"run", project,
status:"queued"}` (no longer `graphics_run_unsupported`):

- Builds via the existing shared `ProjectBuilder`/warm-up path under `BuildForeground`
  (job logs/build summary exactly like M3 terminal `run`), then launches the compiled
  library in `:gfxshot` at default 640×480 ImageReader; drains images; runs until the
  program exits/panics/crashes or `stop` is called.
- Busy/conflict: acquires project busy for the build, then kind `"graphics-run"` for the
  headless run; releases on success/failure/cancel/stop/crash; delete/rename returns
  `project_busy`. If the user's visible UI runner is active on the same project, M3's AI
  priority takeover applies (`cancelForAi()`, non-blocking AI notice); different
  projects/processes are allowed concurrently subject to GPU availability (§7).
- `stop` / `get_logs` reuse M3 job manager: `stop` signals `GraphicsHost.stop()`, waits
  up to 2 s, kills `:gfxshot` if needed, marks `stopped`; job logs include build logs +
  headless start/outcome info lines.
- Result on success/exit:
  `{status:"succeeded"|"failed"|"stopped", run:{outcome, durationMs, frames?, exitCode?}}`
  plus optional `frameStats` summary; panic/SIGSEGV → failed with
  `program_panicked`/`program_crashed` error (job remains terminal failed); loop → runs
  until `stop` (no auto timeout; consistent with terminal `run`).
- Never starts an Activity, SurfaceView, focus or keyboard; UI `/test/ui` state unchanged.

## 5. Timeouts, memory and size limits

| Area | Limit |
|---|---|
| Screenshot timeout | `timeoutMs` default 10 s, min 1 s, max 30 s (capture wait); main client +5 s; stop grace 2 s then kill `:gfxshot` |
| Frame stats window | fixed `measurement_window_ms` default 3000 ms, min 500, max 10000; overall timeout window + 15 s; stop grace 2 s |
| Headless `run` | no auto timeout (long-running allowed); `stop` grace 2 s then kill `:gfxshot`; startup/init failure reported when service/init fails |
| Image size | width/height 16..2048; max pixels 4,194,304 (4 MP; default 640×480); reject larger with `size_too_large` before allocating |
| ImageReader buffers | `maxImages=2`; acquire/close promptly; max readback buffers ~3×16 MB raw at 4 MP in `:gfxshot` only |
| PNG returned/saved | ≤ 8 MiB; larger → `screenshot_too_large` (reduce size); saved file retained in Downloads |
| Stats samples | cap 100,000 f64 samples (~800 KB); `dropped` counter; bounded stats/result files |
| Job logs/results | existing M3 bounds (10k lines/job, last 50 jobs); M4 status/result JSON capped and sanitized |
| Process isolation | user program runs only in `:gfxshot`/`:gfx`; OOM/SIGSEGV kills only that child process, main + MCP survive |

## 6. Failure handling (panic / loop / SIGSEGV / init failure)

| Program behavior | Screenshot | Frame stats | Headless `run` | `get_gfx_status` |
|---|---|---|---|---|
| clean stop/finish | capture PNG (`succeeded`) | stats returned with actual window | job `stopped`/`succeeded` with outcome+fps | stopped/finished + outcome |
| panic in render/main | panic hook writes `program panicked: … at file:line:col`; `program_panicked` clean error; `:gfxshot` stops/restarts; main alive | `program_panicked` error (partial stats may be ignored) | job failed `program_panicked`, logs sanitized | crashed/stopped + last panic |
| infinite loop / no frame | timeoutMs expires → stop, grace, kill `:gfxshot`; `gfx_timeout` clean error; main alive | duration stop reaches loop (no capture needed); if stop hangs → kill, `gfx_timeout`; stats if flushed | keeps running until `stop`; stop kills after grace; status stopped | running while loop; lastError on timeout/stop |
| SIGSEGV / signal crash | process dies; main detects binding death/result/`ApplicationExitInfo`; `program_crashed` with SIGSEGV explanation; main+visible `:gfx` alive | `program_crashed` error | job failed `program_crashed` with signal reason; busy released | crashed + `lastCrashReason` (e.g. SIGSEGV) |
| wgpu init failure (no adapter/surface) | program records `wgpu init failed: …`; `gfx_init_failed` clean error | same | job failed `gfx_init_failed` | stopped/crashed + last error |
| service start/bind failure | `gfx_unavailable`/`gfx_init_failed`, no crash | same | job failed | headless processAlive false, lastError |
| non-instrumented program (no stats) | screenshot still works if it presents | `stats_unavailable` explicit error | run outcome/result as available | visible/headless states still reported |

All messages sanitize absolute app/toolchain/project paths and the token; result-file
outcomes are bounded/sanitized.

## 7. Concurrency with the user's visible run (documented behaviour)

- **Screenshot / frame stats**: run in `:gfxshot` (separate process, own ImageReader
  surface). They do **not** acquire the project busy handle, do not touch `:gfx`, and are
  **allowed while the user is running the same program visibly** (primary design,
  M4-15/M4-M2; step-1 implementation gate §10). Expected: correct offscreen PNG/stats, no flicker, no focus/keyboard
  change, visible run continues. Implementation verifies on the arm64 device; if the
  device cannot hold two GPU contexts without device-loss/flicker, the documented
  fallback is to return `gfx_busy` while a visible `:gfx` run is active (no visible
  impact), with the limitation recorded before M4 acceptance.
- **Headless `run` job**: on the same project as an active visible UI graphics runner,
  M3's AI-priority policy applies: cancel/stop the visible run via `cancelForAi()`, post
  the existing non-blocking AI notice, then run headless. On a different project both
  processes may run concurrently; if GPU contention appears, return `gfx_busy` or
  serialize with the visible run and document it. Headless `run` holds project busy key
  `"graphics-run"`; screenshot/frame_stats return `gfxshot_busy` while `:gfxshot` is
  occupied.
- **Device verification scope:** step-1 on the arm64 device verified concurrency only for
  the very light `libgfx_triangle.so` template. Heavier graphics workloads may exhaust GPU
  memory/bandwidth or cause device loss; the `gfx_busy` / `program_crashed` / timeout error
  paths remain implemented and must be kept. Document any heavier-workload contention as
  known/fallback rather than assuming concurrency is universally safe.
- `get_gfx_status` always distinguishes visible vs headless; `stop` of an MCP job never
  stops the visible `:gfx` run unless it was the AI takeover target.

## 8. Frame-stats tolerance (headless vs visible)

Method: same project, same size (640×480), **equal fixed measurement window**
`measurement_window_ms=3000` for both runs (headless via `get_frame_stats`; visible via
the UI `:gfx` run whose stats file reports the first complete 3000 ms window). Warm
device, no other heavy foreground workload. Compare **FPS over the equal fixed window**
and **start-to-start frame interval** percentiles; never compare raw frame counts across
different durations. The template's 16 ms sleep dominates render callback time, so
`interval` (start-to-start) is the primary metric; `render` callback stats are recorded
for diagnostics only.

**Recorded arm64 device baseline (2026-12-24, `v0.3.7-m4`, light triangle, 3000 ms
window):** visible `42.7–45.3 fps`, p50 `20.6–22.1 ms`, p90 `25.7–31.3 ms`; headless
`:gfxshot` `33.3–36.0 fps`, p50 `27.6–29.7 ms`, p90 `32.2–32.8 ms`. Headless is
systematically slower because `:gfxshot` is a background graphics process and drains
through an ImageReader surface (scheduling/backpressure). The tolerance is therefore
recorded as:

- **FPS**: headless FPS within **±35%** of visible FPS (same `measurement_window_ms`,
  computed as intervals / window seconds);
- **p50 frame interval** within **±50% or ±12 ms**, whichever is larger;
- **p90 frame interval** within **±50% or ±15 ms**, whichever is larger;
- **p99/max interval** reported for information; must be ≥ p90 and bounded by the window;
  no hard pass/fail on isolated outliers;
- `windowComplete` must be true for both (manual M4-M4 waits until visible
  `get_gfx_status.visible.lastFrameStats.windowComplete` is true before asking the user to
  Stop);
- Vsync/backpressure differences are expected; the 2026-12-24 measurements above are
  recorded in the baseline (no silent loosening). If further device runs show a wider
  systematic gap for the template, record additional numbers and update this section and
  the M4 device checklist before acceptance.

## 9. Test plan

### 9.1 Automated — `scripts/mcp-test/run.sh m4` (cumulative M1+M2a+M2b+M3a+M3b+M4)

Reuses the existing cumulative test-mode TAP prompts (same as `run.sh m3b`; M1 10-minute
timer/screen-off, test-mode ON/OFF/ON, two-step Disable/Enable AI access restart). After
M3b checks, runs `m4_checks.py` while test mode is ON; report
`mcp-report-m4-<version>-<abi>-<timestamp>.md`.

| ID | Check |
|---|---|
| M4-01 | tools/list includes `screenshot_graphics`, `get_frame_stats`, `get_gfx_status`; M4 `run` no longer returns `graphics_run_unsupported` |
| M4-02 | Build graphics project, call `screenshot_graphics`: PNG image content block + metadata; PNG decodes to requested 640×480; non-uniform triangle result (background vs orange triangle pixels); saved relative path exists in Downloads when readable |
| M4-03 | Screenshot custom size (e.g. 320×200) and `time_offset_ms`/`frame_index` accepted; PNG dimensions match; invalid parameter combinations rejected |
| M4-04 | Limits/validation: 4096×4096 → `size_too_large`; width/height/timeout out of range → `invalid_argument`; terminal project → `project_not_graphics`; missing/stale build → `build_required`; missing project → `project_not_found` |
| M4-05 | Panic graphics program (`libcrash_panic.so`/project): screenshot returns clean `program_panicked`; main process/server alive; headless state reports crashed/last reason |
| M4-06 | Loop/no-frame program: screenshot timeout returns clean `gfx_timeout`; `:gfxshot` cleaned up; main/server alive |
| M4-07 | SIGSEGV/stack-overflow program: screenshot returns clean `program_crashed` with SIGSEGV reason; main/server alive; visible `:gfx` unaffected |
| M4-08 | `get_frame_stats` on triangle project over fixed `measurement_window_ms`: returns frames/intervals/FPS + start-to-start interval min/avg/max/p50/p90/p99 + render diagnostic stats; percentiles sorted; program stopped afterwards; busy released |
| M4-09 | Headless graphics `run`: job starts quickly, runs headless (`/test/ui` unchanged), `get_gfx_status` headless running with project; `stop` ends loop and releases busy; panic/crash jobs fail cleanly with error; project deletable after |
| M4-10 | `get_gfx_status` reports visible and headless states distinctly (idle/running/stopped/crashed), processAlive flags, last outcome/crash reason (SIGSEGV), last screenshot/stats summaries |
| M4-11 | Headless UI state unchanged across screenshot/frame_stats/headless run (`/test/ui` screen/editorProject/editorFile/banner/aiNotice same) |
| M4-12 | Sanitization: M4 responses/logs/reports contain no token, no `/data/user/0/org.rusty.app` absolute paths; `size_too_large`/crash/timeout messages actionable and bounded |
| M4-13 | Graphics `run` busy/conflict: during headless run delete/rename project/file → `project_busy`; stop releases; build/run conflict with MCP job errors `project_busy`; screenshot while MCP build active returns `project_busy` |
| M4-14 | Throwaway M4 projects deleted; no temp screenshot/stats leftovers in app-private retention beyond cap |
| M4-15 | **Concurrency gate + regression:** with visible `:gfx` actively rendering (same or another graphics project), headless `:gfxshot` screenshot (and frame-stats) returns valid PNG/stats while visible `:gfx` stays alive/rendering, no focus/keyboard/UI change; report visible vs headless behavior (or documented `gfx_busy` fallback only if step-1 gate fails) |
| M4-17 | Memory/size caps: oversize >4 MP rejected before allocation; PNG >8 MiB path returns `screenshot_too_large`; ImageReader/bitmap resources released; no OOM of main process |
| M4-18 | Token-redaction self-check on generated M4 report (0 occurrences); existing M1-27/M2-28/M3a-18/M3b-18 unchanged |
| M4-CLEANUP | Throwaway M4 projects deleted; no temp screenshot/stats leftovers in app-private retention beyond cap |

(Concurrent visible-run screenshot M4-15 is also covered by the emulator
UI/instrumentation test and manual M4-M2; an automation hook may start/observe the
visible run only if it does not require user taps. Concurrency is verified on the arm64
device only for the light triangle workload; keep the `gfx_busy` / device-loss error path
and document the light-workload-only scope.)

### 9.2 Emulator integration/UI tests (`app/src/androidTest`)

- `M4HeadlessGfxTest`: bundled `libgfx_triangle.so` via `HeadlessGraphicsService` →
  screenshot PNG 640×480 non-uniform; stats count/min/max/percentiles; panic (`crash_panic`),
  hang (`crash_loop` with short timeout/stop), SIGSEGV/stack (`crash_stack`) return clean
  errors and `:gfxshot` dies/restarts while main process survives; oversize/invalid
  requests rejected before service start; service reuse/reset has no stale state.
- `M4UiTest`/existing UI suite: visible `GraphicsActivity` run + concurrent headless
  screenshot (or documented `gfx_busy` fallback) with no focus/keyboard change and main UI
  state unchanged; existing `GraphicsCrashTest`/`GraphicsHostTest`/`GraphicsWgpuTest`
  remain green.

### 9.3 Manual checklist — `docs/device-test-mcp-m4.md` (+ `scripts/mcp-test/manual-m4.sh`)

State-driven (no fixed timers), uses `/test/ui` while test mode ON, shows the current step
in Rusty's TEST MODE banner, waits for taps/state, asks y/n only while the visual state is
on screen; asks only for UI taps and visual observation (never token/paths).

| ID | User action | Expected | Automated/visual |
|---|---|---|---|
| M4-M1 | Put a different app/Home on screen; script takes a screenshot of the triangle project | Screen/focus/keyboard undisturbed, no flicker; script gets valid PNG; user confirms no visual disturbance | Visual y/n |
| M4-M2 | Open the graphics project in Rusty and tap Run so it renders visibly; script waits for visible `:gfx` rendering, calls `screenshot_graphics` for the same project (concurrency gate M4-15); then user stops the run | Visible viewport continues without flicker/device-loss; headless PNG valid (or documented `gfx_busy` fallback); status shows visible vs headless; user stops visibly; user confirms no flicker | Tap + visual y/n |
| M4-M3 | Script prints saved screenshot path; user opens Rusty screenshots folder | PNG exists in `Download/Rusty/screenshots/` and opens/renders correctly | Tap/open + y/n |
| M4-M4 | Script's banner: tap **Run** on the graphics project visibly and wait until the script observes `get_gfx_status.visible.lastFrameStats.windowComplete=true` (equal fixed 3000 ms measurement window), then tap **Stop**; script runs `get_frame_stats` headless with the same `measurement_window_ms=3000` and compares **FPS** + **start-to-start interval** percentiles (not raw counts) using §8 tolerance; prints both | Both have complete equal-window intervals/FPS; FPS within ±35%, p50 interval within ±50% or ±12 ms, p90 within ±50% or ±15 ms (recorded arm64 baseline; see §8); values recorded; user confirms visible run behaved normally | Tap + y/n (values recorded by script) |
| (carried) | Re-run human-only M3a-M1..M4 via `manual-m3a.sh` on the M4 APK | All PASS, `cleanup=gone` | Carried gate |

Manual `run.sh m4` TAPs are the existing M2/M3 test-mode/restart prompts; no new
automated-script taps besides the state-driven manual rows above.

### 9.4 Device gate

Run on signed `v0.3.7-m4` arm64 APK: `run.sh m4` PASS (all cumulative rows +
M4-01..17, `M4-CLEANUP`, `M4-18`, `BLOCKED=0 NOT_TESTED=0`), `manual-m4.sh`
M4-M1..M4 PASS, carried `manual-m3a.sh` PASS,
reports pasted; user confirms no visible flicker/focus/keyboard change and saved PNG
opens. **Do not claim device PASS without user results.** Stop after M4 verification; no
M5 work until M4 is approved.

## 10. Implementation order and outline (after approval)

**Step 1 — concurrency gate (must be verified on the arm64 test device and reported
before building the rest on the assumption):** implement the minimal `:gfxshot` bound
service + ImageReader/GraphicsHost path and a throwaway/verification trigger; with the
**visible `:gfx` GraphicsActivity actively rendering the same/another graphics program**,
run a headless screenshot in `:gfxshot` concurrently. Record: visible `:gfx` process and
heartbeat still alive/advancing before and after the headless capture, no visible flicker
or device loss (user observation), valid PNG from `:gfxshot`, both processes' outcomes,
and whether two GPU contexts coexist on the arm64 device. Report this result before
building the rest of M4 on concurrent `:gfxshot` + visible `:gfx`. If it fails, switch to
the documented `gfx_busy` fallback while visible `:gfx` is active and re-scope polish.
The step-1 test APK uses `v0.3.7-m4step1` (same base versionCode 307, same release key as
spike APK so it installs in place).

**Steps 2+ — rest of M4:**
- `HeadlessGraphicsService` (`:gfxshot`, Messenger JSON, ImageReader/readback, watchdog,
  low-importance foreground notification for long `run`), `HeadlessGfxClient` (bind/request/
  timeout/result file/PNG base64), `GfxStatusStore` shared status; `GraphicsHost.start`
  optional stats path; `GraphicsActivity` visible stats/status publishing.
- `McpM4Tools` (`screenshot_graphics`, `get_frame_stats`, `get_gfx_status`) composed in
  `McpService`; `McpToolResult` image content block + `McpHttpServer` emission/status log.
- `McpJobManager` graphics `run` (remove `graphics_run_unsupported` for M4; build +
  `:gfxshot` run; busy/conflict/stop/logs/results; reuse `cancelForAi`/notice).
- Rust SDK `rusty::gfx::run_wgpu` frame timing + stats Drop guard; SDK fingerprint/cache
  key bump (assets sync in `SdkAssets`); add bundled crash/loop samples used by tests.
- MediaStore screenshots folder, size/memory caps, sanitization; docs/tests updates.

## 11. Risks (from M0 register, updated)

| Risk | Status after spike |
|---|---|
| R9 ImageReader surface unsupported by wgpu | **De-risked for :gfx** by arm64 spike (unmodified program, 640×480 PNG); still verify `:gfxshot` separate-process/GPU contexts in implementation |
| R10 `:gfxshot` vs visible `:gfx` contention | Open — step-1 device gate (§10) + M4-15/M4-M2; documented `gfx_busy` fallback only if step 1 fails |
| R11 Frame stats instrumentation coverage | Mitigated by SDK `run_wgpu` timing + explicit `stats_unavailable` for unsigned/custom programs; tolerance §8 to be measured on device |
| R15 PNG/image memory spike | Mitigated by 4 MP / 8 MiB / ImageReader=2 caps and `:gfxshot` process isolation; verified by M4-04 (size/oversize rejection) and M4-17 (memory/PNG caps + cleanup) |

## 12. Open decisions for approval

1. Primary approach **A** (ImageReader in `:gfxshot`, no user code change) vs fallback B;
   design recommends A (spike-proven).
2. Synchronous bounded `screenshot_graphics`/`get_frame_stats` (requires a prior `build`,
   returns PNG content block directly) vs async jobs; design recommends synchronous
   bounded tools + async graphics `run` job (see §4).
3. Frame-stats tolerance §8 (±25% count/avg/p50; p90 ±40% or ±10 ms) to be measured and
   recorded on device before M4 acceptance.
4. Concurrency policy: screenshot/frame_stats allowed during visible run (primary) with
   documented `gfx_busy` fallback if arm64 device shows contention; headless `run` uses
   M3 AI-priority takeover on the same project.
