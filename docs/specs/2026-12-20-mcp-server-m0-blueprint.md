# Rusty MCP Server — Phase M0 Blueprint

**Date:** 2026-12-20
**Scope:** Phase M0 only — audit, blueprint, M1/M4 PoC specifications, test-kit design, spike plan. **No production code.**
**Source plan:** [`mcp.md`](../../mcp.md)
**Gate:** **M0 approved (2026-12-20)** for localhost HTTP transport, the token path,
`:gfxshot` offscreen approach, and manual 3.1 cold start. **M1 approved (2026-12-20)** with
this scope only: foreground service + localhost HTTP + token, `list_projects`, test-kit
skeleton (`run.sh m1`), in-app MCP status screen with Copy report, and a tagged APK.
Checklist: `docs/device-test-mcp-m1.md`. Additions accepted: Settings **Copy setup
command** (ready-to-paste exported token command for Acode Alpine, since no clipboard
helpers exist there); unknown paths/probes (`server/discover`) return a fast clean error;
default fixed port 8765, reselected only on conflict, active port always shown in
Settings. Background-timer is a **must** M1 check and offscreen-readback is a **must** M4
check. **M2 is not started.**
**Client environment (confirmed):** OpenCode 2.5.1 inside the Alpine terminal of the Acode
app (Alpine 3.21, aarch64, uid 0 in that environment) — read "Termux" in `mcp.md` as this
environment. **Protocol (confirmed):** legacy `initialize` + `Mcp-Session-Id`, JSON
responses only, no SSE; long jobs are polled.
Device evidence below is **NOT TESTED / BLOCKED** where it requires the physical phone or
M1/M4 code; the token-delivery environment spike was run in this environment (§14).

## Status summary (per M0 item)

| Item | Status | Evidence |
|---|---|---|
| M0-01 Current architecture audit | PASS (static) | Code inspected on `main` at `877e95b`; no device test |
| M0-02 Transport decision | PASS (design) | This document §3 |
| M0-03 Token delivery decision | **PASS (environment spike run)**; token file itself waits for M1 | §4, §14; `spikes/token-delivery.sh` run in the Acode Alpine environment |
| M0-04 Background-survival analysis | PASS (design) / **NOT TESTED** for the 10-min timer | §5; needs M1 service; must check in M1 |
| M0-05 Offscreen wgpu feasibility | PASS (design) / **NOT TESTED** | §6; no headless path exists yet; `spikes/offscreen-readback.md` (must check in M4) |
| M0-06 Benchmark inventory | PASS (design) | §7; 3.1–3.5/3.7 are PENDING in the matrix |
| M0-07 MCP protocol choice | PASS (design) | §8; confirmed legacy/JSON/no-SSE |
| M0-08 Test-kit design | PASS (design) | §9 |
| M0-09 M1 and M4 PoC specs | PASS (design) | §10, §11 |
| M0-10 Risk register | PASS (design) | §12 |
| M0-11 User approval | **APPROVED (2026-12-20)** | Transport, token path, `:gfxshot`, manual 3.1; M1 still needs token-report approval |

---

## 1. Executive summary

Rusty already has the primitives an MCP server needs: a project manager with path-safe
file operations, a single build/cache path (`ProjectBuilder`), a foreground service for
long builds, terminal execution, a separate `:gfx` graphics process, and Settings/
Diagnostics screens. What it does **not** have is a shared command/domain layer that both
UI and MCP can call, async job IDs, a headless graphics path, a file watcher, or the
Save/Run split.

Recommendations for M1:

1. **Transport:** plain HTTP on `127.0.0.1` (a single `/mcp` endpoint) with
   `Authorization: Bearer <token>`, using Android's `ServerSocket`/raw sockets. No TLS on
   loopback; no `0.0.0.0` bind; reject foreign `Origin`/`Host`; no CORS.
2. **Protocol (confirmed by the user):** MCP Streamable HTTP, legacy handshake revision
   **2025-11-25** (also accepts `2025-06-18`/`2025-03-26`), **JSON responses only** (no
   SSE, no GET stream), in-memory sessions via `Mcp-Session-Id`, JSON-RPC 2.0. OpenCode
   2.5.1 must be configured with `"protocol": "legacy"` because its default `auto` first
   probes `2026-07-28` via `server/discover`.
3. **Token delivery:** generate a 256-bit token in app-private storage; show it once in
   Settings with Copy; user pastes it into `~/.rusty-mcp.env` (`chmod 600`) in Acode Alpine
   and **exports** `RUSTY_MCP_TOKEN`. Do **not** put the token in shared storage.
4. **OpenCode 2.5.1 config (V2 shape):** `mcp.servers.rusty`, `type: "remote"`,
   `protocol: "legacy"`, `oauth: false`, and
   `headers: {"Authorization": "Bearer {env:RUSTY_MCP_TOKEN}"}`. Verify with
   `opencode --version` and `opencode mcp list`; this 2.5.1 build has **no**
   `opencode mcp debug` subcommand (verified here), so use `mcp list`/`/mcps` plus the
   server status screen.
5. **Service:** a dedicated `McpService` foreground service (own low-importance ongoing
   notification), enabled by a Settings toggle; `START_STICKY` while enabled, stopped and
   port released when disabled. Start only from a visible Settings action.
6. **M1 scope:** `initialize`, `notifications/initialized`, `tools/list`,
   `tools/call` for **one** tool (`list_projects`), token auth, status screen with Copy
   report, `scripts/mcp-test/run.sh m1`, and `docs/device-test-mcp-m1.md`.
7. **M4 feasibility:** the current graphics SDK is surface-bound. The first PoC should
   use an Android `ImageReader` surface in a **separate headless graphics process**
   (`:gfxshot`) so the user's visible `:gfx` surface is never touched. If ImageReader
   surfaces do not work with wgpu on the device, fall back to an SDK offscreen-texture
   mode. This is the largest technical risk in the plan.

**Blocking risks for M1:** none in the design; M1 cannot claim the background/screen-off
acceptance until the 10-minute device timer passes. **Risks for M4:** offscreen wgpu
surface compatibility and frame-stat instrumentation.

---

## 2. Current architecture audit

Inspected: `app/src/main/java/org/rusty/app/**`, `rust/crates/**`, `app/build.gradle.kts`,
`AndroidManifest.xml`, docs and tests. No code changes are proposed in M0.

### 2.1 Process and UI model

- One `MainActivity` (Compose) with local `screen`/`editing` state; Home
  (`ProjectsScreen`) → Editor (`EditorScreen`) → Settings/Diagnostics/Validation.
- `:gfx` process hosts `GraphicsActivity` (`SurfaceView`) and the user graphics library.
- Terminal programs run as a separate process via `ExecutionController` +
  `librusty_runtime.so` from `nativeLibraryDir`.
- `RustyApp` (`Application`) handles `onTrimMemory` (drops wrapper memo, trims warm-up log).
- `BuildService` is a foreground service with an ongoing notification, ref-counted by
  `BuildForeground` around builds/warm-ups. Manifest has `FOREGROUND_SERVICE`;
  `targetSdk 28`, `minSdk 28`, `compileSdk 35`, Kotlin 17, Compose.

**Implication:** UI state is Compose-local. There is no application-scoped "active
project", command bus, job registry, or shared observable state for MCP to call. M1 can
add a minimal service/status layer; M2/M3 need a shared domain/controller layer.

### 2.2 Projects and files

`ProjectManager` (`filesDir/projects/<name>/`):

- `list()`, `create(name, template)`, `delete`, `recent`, `renameProject`, `markOpened`.
- Path safety: `safeResolve` normalizes and rejects empty/absolute/`.`/`..`/NUL segments,
  canonicalizes and requires the result to stay under the project dir. `isEditable` only
  allows `Cargo.toml` and `src/*.rs` except generated `src/lib.rs`. `listFiles` returns
  editable files only; `isProtected` guards `Cargo.toml`, `src/main.rs`, `src/lib.rs`.
- `writeFile` uses `File.writeText` (not atomic). `readFile` reads disk; unsaved editor
  text lives only in Compose `TextFieldValue`, so **MCP reading disk naturally excludes
  unsaved buffers**.
- `ProjectImporter` uses SAF (`OpenDocumentTree`) and copies into
  `filesDir/projects/<name>` with validation, 50 MB cap, skipped dirs, symlink refusal,
  type detection, and layout/wrapper generation. SAF requires a user-visible picker; MCP
  cannot invoke it without simulating UI.

### 2.3 Build, cache, warm-up

- `ProjectBuilder` is the single build path: content-derived cache key
  (`rustc`, profile, SDK fingerprint, canonical lock, wrapper hash), canonical
  `graphics.lock`, warm-up marker `.rusty-warm-key`, `Builder` invokes cargo with
  wrappers from stable `filesDir/rusty/bin`.
- `WarmUp` serializes warm-ups with a `Mutex` and uses `BuildForeground`; `WarmUpState`
  exposes running/progress/log StateFlows.
- `ProjectRunnerController` owns build/run state for the editor (`status`, `output`,
  `diagnostics`, `phaseTiming`, `graphicsLaunch`), has one `ExecutionController` and no
  job IDs or queue. `runGraphics` runs warm-up inline when needed, then launches
  `GraphicsActivity` via the Compose activity-result launcher.
- `BuildResult` already has success, library, diagnostics, output, exit code, compiled/
  fresh counts, crate lists, cargo ms, crate times.

**Implication:** M3 needs a job manager wrapping the same build path, shared with UI, with
async start/poll and a single scheduler so UI and MCP builds do not race the shared cache.
`ProjectBuilder` itself should remain the only cache writer.

### 2.4 Execution and graphics

- Terminal: `ExecutionController` launches `librusty_runtime.so run --lib <so>`, drains
  stdout/stderr, caps retained output at 256k chars, throttles StateFlow updates, supports
  Stop (2 s grace) and stdin. `ProjectRunnerController` reports panic/exit outcomes.
- Graphics: `GraphicsActivity` (in `:gfx`) creates a `SurfaceView`, calls
  `GraphicsHost.reset/start/stop/event`; native `rusty-graphics` JNI (`librusty_graphics.so`)
  converts the `Surface` to `ANativeWindow`, `dlopen`s the user cdylib, calls
  `rusty_graphics_main`, and runs the loop on a worker thread. `rusty::gfx::run_wgpu`
  builds a wgpu `Surface` from the host window; `Context` exposes `device`/`queue`,
  `clear`, `render_triangle`; `surface` is private. Frames counter and heartbeat are
  global; outcome is written to `.rusty-graphics-result`; panic/signal handling exists;
  `GraphicsHost` has global `STATE`/`EXITED`/`RESULT_PATH`.
- No offscreen render, no frame-time stats, no headless service, no way to capture a
  frame, and no separate graphics process other than `:gfx`.

### 2.5 Diagnostics and Settings

- `DiagnosticsStore` persists cache decisions, last warm-up, slow builds as TSV under
  `filesDir/rusty/diagnostics/`; `CrashStore` persists exits/crashes. `summaryText` is
  copy/share-ready.
- `SettingsScreen` shows toolchain/cache/free sizes (off-main), live PSS/CPU via
  `ResourceStats` (off-main, only while composed), toolchain actions, clear cache.
- `WarmUpState` holds log/state; `WrapperBin` memoizes wrapper fingerprint.
- No MCP status/token/session state exists yet.

### 2.6 What MCP needs that does not exist yet

| Need | Current state | Phase |
|---|---|---|
| Localhost HTTP server + auth | none | M1 |
| Foreground service for MCP | only `BuildService` | M1 |
| Token storage/display/copy | none | M1 |
| MCP status screen/report | none | M1 |
| Shared job registry (build/run/benchmark) | UI-bound controller, one run | M3/M5 |
| Headless graphics render/screenshot | surface-only `:gfx` | M4 |
| Frame timing stats | only frame count/heartbeat | M4 |
| File watcher / editor reload | none | M2 |
| Save vs Run split + unsaved marker | single "Save & Run" | M2 |
| Shared active-project state | Compose-local `editing` | M2 |
| MCP import without SAF picker | SAF-only `ProjectImporter` | M2 |
| Two-client concurrency policy | none | M1/M2 |
| Benchmark orchestration | manual script only | M5 |

---

## 3. Transport decision

### 3.1 Options compared

| Option | How Acode Alpine reaches Rusty | Pros | Cons | Verdict |
|---|---|---|---|---|
| **Localhost HTTP + Bearer token** | `http://127.0.0.1:<port>/mcp` | Any local agent/curl can use it; simple; no extra app; MCP Streamable HTTP fits directly; loopback only; token auth | Any app on the phone can connect to loopback and must be rejected by token; no TLS needed but token is bearer; HTTP parsing must be robust | **Recommended** |
| Unix domain socket / abstract socket | socket path/name | No TCP port; filesystem permissions if in app dir | Acode Alpine cannot access app-private socket path (different UID); abstract sockets are global and SELinux-dependent; MCP clients expect HTTP | Rejected |
| Binder / AIDL service | custom client required | Strong Android permission model | Acode Alpine has no generated client/AIDL binder; agent clients speak MCP, not Binder; requires a helper app | Rejected |
| `stdio` server spawned by Acode Alpine | Acode Alpine would run a Rusty binary | MCP stdio is simple | Rusty's server must run inside the app process (domain access); app-private files/executables are not accessible to Acode Alpine; no supported way to spawn into the app UID | Rejected |
| WebSocket | `ws://127.0.0.1` | Streaming | Not an MCP standard transport; more code; no benefit over Streamable HTTP JSON | Rejected |
| Shared-storage HTTP/TCP via another app | no | — | Still needs an app; worse security | Rejected |

**Decision:** HTTP/1.1 on `127.0.0.1`, default port **8765** (configurable later in M6),
single endpoint `POST /mcp`. Bind `InetAddress.getByName("127.0.0.1")` only. Do not enable
CORS. Reject requests whose `Origin` header is present and not absent/localhost (spec
requires 403 on invalid Origin); reject unexpected `Host` values (only
`127.0.0.1[:port]`/`localhost[:port]`) to reduce DNS-rebinding exposure. The Android
cleartext-traffic policy applies to HTTP client stacks; Rusty's own raw server socket and
Acode Alpine's `curl` to loopback are unaffected. No `usesCleartextTraffic` change is planned.

### 3.2 Request/response behaviour

- `POST /mcp` with `Content-Type: application/json`, body = one JSON-RPC 2.0 request,
  notification, or response.
- `Accept: application/json, text/event-stream` is accepted; a **missing or partial
  `Accept` header is tolerated** (JSON-only server); Rusty always answers with
  `Content-Type: application/json` (single JSON object) — valid Streamable HTTP. For a
  notification (no `id`), return `202 Accepted` with no body. `initialize` and
  `tools/list` must respond in **well under 5 seconds**.
- `GET /mcp` → `405 Method Not Allowed` (no standalone SSE stream). `DELETE /mcp` is
  accepted only to terminate a session (if sessions are used), otherwise `405`.
- `Authorization: Bearer <token>` on every request, including `initialize`. Missing/wrong
  token → `401 Unauthorized`, `WWW-Authenticate: Bearer`, no JSON-RPC data leak.
- Max request body 1 MiB; oversized → `413`; malformed JSON → JSON-RPC parse error
  (`-32700`) with HTTP 400; wrong method → JSON-RPC `-32601`/404 as appropriate.
- Timeouts: read 15 s, write 30 s for ordinary calls; long-running tools return a job ID
  immediately (M3+). Limit concurrent connections (e.g., 16) and request rate.
- No token in logs, status report, error messages, or URLs. Compare tokens with
  constant-time comparison.

### 3.3 Protocol version choice

MCP Streamable HTTP replaced the old HTTP+SSE transport in `2025-03-26`. Revisions
`2025-03-26`–`2025-11-25` use the `initialize` handshake and optional
`Mcp-Session-Id`; the current `2026-07-28` revision removes sessions and `initialize`,
uses per-request `_meta`, `server/discover`, and `Mcp-Method`/`Mcp-Name` headers. The M1
acceptance explicitly requires `initialize`, `tools/list`, `tools/call`, so M1 targets
the **legacy handshake era, protocol version `2025-11-25`** (accepting a client's
`2025-06-18`/`2025-03-26` request by negotiating to `2025-11-25` or echoing the requested
version if supported). `MCP-Protocol-Version` is validated when present. The design keeps
a version-aware dispatcher so `2026-07-28` stateless mode can be added as a dual-era
extension if the user's Acode Alpine agent requires it; do not add it in M1 unless the client
spike proves it is modern-only.

Session policy: mint an in-memory `Mcp-Session-Id` on `initialize` (random 128-bit,
visible ASCII), require it on subsequent requests, expire idle sessions (e.g., 5 min), and
allow multiple concurrent sessions. On restart, clients re-initialize. `initialize` returns
`serverInfo` (`name: "Rusty"`, `version: BuildConfig.VERSION_NAME`, and a `_meta` ABI key)
so the test report can record app version and ABI.

**Client decision (resolved 2026-12-20):** the user confirmed OpenCode 2.5.1 in Acode's
Alpine terminal and explicitly chose **legacy `initialize` + `Mcp-Session-Id`, JSON
responses only, no SSE** (jobs are polled). M1 implements this path. OpenCode 2.5.1's
`mcp.servers.rusty.protocol` must be `"legacy"` (default `auto` probes `2026-07-28` via
`server/discover` first, which this server would answer with a legacy-era error/405;
setting `legacy` is deterministic). No modern `2026-07-28` mode is needed for M1.

**OpenCode 2.5.1 config verification:** this environment has `opencode v2.5.1`; V2 uses
`mcp.servers`. `opencode mcp debug` is **not** a subcommand in 2.5.1 (`Unknown subcommand
"debug"`); use `opencode mcp list` (shows `✓ rusty connected`) and `/mcps` in the TUI,
plus the in-app MCP status screen. Do not document `opencode mcp debug rusty` as a working
command for this version.

---

## 4. Token delivery across UIDs

Threat model: any app on the phone can connect to `127.0.0.1:8765`; the token is the only
authentication. Rusty and Acode Alpine have different UIDs. Rusty's private storage is not
readable by Acode Alpine on a release build (`run-as` is debug-only and unavailable). There is no
shared filesystem path both can use without Android storage permissions/legacy storage.
The token must not leak to other apps, logs, clipboard history (where applicable), or the
test report.

### 4.1 Options

| Option | Mechanism | Pros | Cons | Verdict |
|---|---|---|---|---|
| **User copies token from Settings once** | Settings shows token with Copy; user writes `RUSTY_MCP_TOKEN=...` into `~/.rusty-mcp.env` in Acode Alpine (`chmod 600`) | No cross-UID file exposure; works on release builds; explicit user consent; rotation is simple; token stays in app-private storage + Acode Alpine-private file | Manual one-time step; user must not paste into shared/history; clipboard may be readable by other apps/IME | **Recommended** |
| Shared-storage file | Rusty writes `Download/Rusty/rusty-mcp.env`; Acode Alpine reads it | No manual paste | Needs storage permission (legacy storage on targetSdk 28); any storage-reading app can read the token; file may sync/backup; worse security | Rejected |
| Clipboard API | Settings copies; Acode Alpine `clipboard helper` reads | Easy if Acode clipboard bridge installed | Requires Acode clipboard bridge; clipboard is globally readable while app in foreground; not guaranteed; still user action | Optional convenience only; not the source of truth |
| Binder/AIDL/content provider | Rusty exposes a service/provider; Acode Alpine needs a client app | Android permission model | Acode Alpine has no binder client; would require shipping a helper app and still authenticate; complexity | Rejected |
| `run-as` / app-private file | Acode Alpine reads Rusty's files | No copy | `run-as` only for debuggable builds; release builds deny it; not usable | Rejected |
| QR code | Settings shows QR; Acode Alpine scanner app | No typing | Requires camera app/extra app; still ends in a file; not needed | Not now |

**Decision:** recommended manual copy path. Token generation: `SecureRandom` 32 bytes,
Base64 URL-safe without padding, stored in app-private
`filesDir/rusty/mcp/token` (created with `MODE_PRIVATE`, directory `0700`). Settings shows
it masked with a reveal/copy action; status/report never prints the token. Acode Alpine file:

```sh
# ~/.rusty-mcp.env  (chmod 600); source before starting OpenCode
export RUSTY_MCP_URL="http://127.0.0.1:8765/mcp"
export RUSTY_MCP_TOKEN="<token>"
```

OpenCode 2.5.1 V2 config (`~/.config/opencode/opencode.json`):

```jsonc
{
  "mcp": {
    "servers": {
      "rusty": {
        "type": "remote",
        "url": "http://127.0.0.1:8765/mcp",
        "protocol": "legacy",
        "oauth": false,
        "headers": { "Authorization": "Bearer {env:RUSTY_MCP_TOKEN}" }
      }
    }
  }
}
```

The variable must be **exported** before OpenCode starts (`{env:...}` substitution reads
the process environment; an unexported shell variable is not inherited). The token is
never written into the config file.

Rotation is M6; M1 generates once and reuses until app data is cleared. If the token file
is missing, generate on first enable; if unreadable, show an error and do not start.

### 4.2 Token-delivery spike

`docs/mcp/spikes/token-delivery.sh` checks the Acode Alpine side (env file permissions,
whether `run-as org.rusty.app` is blocked on the release build, shared-storage
readability, tool availability, and whether an exported env file is present). It does
**not** prove the actual app token until M1. The spike was run in this environment on
2026-12-20; evidence is in §14. Status: **environment PASS; real token file NOT TESTED
until M1**.

---

## 5. Background survival

### 5.1 Android behaviour on the test device

Device/OS: Xiaomi 220333QAG, Android 12 (API 31), arm64-v8a; Rusty `targetSdk 28`.

- Android 12's "can't start a foreground service from the background" restriction
  applies to apps targeting API 31+. Rusty targets 28, but starts the MCP service only
  from a visible Settings toggle anyway (safe on all versions). The service must call
  `startForeground` within the 5-second `startForegroundService` window.
- A foreground service gets an ongoing notification and is not a background cached
  process; it is the right mechanism for "reachable while Rusty is not visible". It does
  **not** by itself hold a CPU wake lock. When the screen is off and the device suspends,
  an incoming loopback connection may wait until the CPU wakes; a polling Acode Alpine client
  wakes the device itself, but a server-only wait may be delayed. Do not hold a permanent
  wake lock; acquire a partial wake lock only while a build/benchmark is actively running
  (the existing foreground build service already protects builds; add a wake lock there
  only if the device test shows it is needed).
- Doze restricts network and defers jobs; localhost loopback is not a metered network, but
  OEM battery management (MIUI) can still kill or freeze background apps. The device test
  must measure real behaviour, not assume AOSP.
- Existing evidence: v0.2.10 device test confirmed the `BuildService` foreground
  notification appeared and kept a long build alive while backgrounded; v0.2.11 confirmed
  background build/warm-up survival >5 min. That is supporting evidence, not the M1
  10-minute screen-off MCP timer.
- **Acode/Alpine process lifecycle:** OpenCode and its Alpine terminal run inside the Acode
  app, a different Android app. When the user switches to Rusty, Acode may be backgrounded
  and Android may suspend or kill its process, which would stop the agent independently of
  Rusty's server. M1 must test that **the agent keeps running while Rusty is in the
  foreground** (and record whether Acode stays alive, is paused, or is killed). This is a
  distinct failure mode from Rusty's service being killed.

### 5.2 Service lifecycle decision

- `McpService` is a separate foreground service (`FOREGROUND_SERVICE` already in manifest)
  with its own low-importance channel `rusty-mcp`, ongoing notification "Rusty — AI
  access active" (no token), notification ID distinct from `BuildService`.
- Settings toggle ON → persist enabled flag → `startForegroundService(McpService)`;
  `onStartCommand` calls `startForeground` immediately, binds the server socket, publishes
  status. Toggle OFF → close socket, stop sessions, `stopForeground(true)`, `stopSelf()`,
  persist disabled.
- Return `START_STICKY` while enabled so Android may restart the service if it kills it;
  `onStartCommand(null)` reads the persisted enabled flag and either starts the server or
  stops. Do not start on boot (no boot receiver); the service is started when the user
  enables it or when the app is next visible with the flag enabled. Guard
  `startForeground` failures (e.g., restricted background start) by stopping and showing
  status "not running: foreground start rejected".
- Swiping the app from recents: behaviour is device/OEM-dependent; the checklist tests it.
  If the service survives, it must still answer; if killed, the status screen/toggle
  reflects stopped and re-enabling from the app restores it. No auto-restart from a dead
  process without the user's enabled flag.
- Disabling must close the listening socket and release the port; verify with a failed
  connection and by re-enabling on the same port.
- `McpService` and `BuildService` can run simultaneously; a build started by MCP uses the
  same foreground build path (or one combined notification strategy in M3) so Android
  does not kill it.

### 5.3 Background-survival spike

`docs/mcp/spikes/background-timer.sh` polls `tools/list` every 10 s for a configurable
duration and writes timestamped pass/fail lines. It requires the M1 server; therefore the
M0 10-minute evidence is **NOT TESTED** (will be executed as the M1 acceptance check with
screen on, then screen off, then app backgrounded/swiped). The script is provided now so
M1 can use it unchanged.

---

## 6. Offscreen wgpu feasibility (M4)

### 6.1 Current constraint

Graphics programs are compiled as `cdylib` and exported through the Rusty graphics ABI.
`rusty::gfx::run_wgpu` requires a `HostWindow`; `Context::new` creates a wgpu `Surface`
from the `ANativeWindow`; rendering calls `surface.get_current_texture()` and
`frame.present()`. `GraphicsActivity` is the only entry point and always creates a
visible `SurfaceView` in `:gfx`. `GraphicsHost` keeps one global program/state per process.

### 6.2 Options

| Option | How it works | Pros | Cons | Verdict |
|---|---|---|---|---|
| **A. `ImageReader` offscreen surface in a headless graphics process** | A service in `:gfxshot` creates `ImageReader.newInstance(w,h, PixelFormat.RGBA_8888, 2)`, passes `imageReader.surface` to `GraphicsHost.start` as the native window; the existing user program renders normally; the service acquires the latest `Image` and encodes PNG | No SDK/ABI change for existing `run_wgpu` programs; does not touch visible `:gfx`; uses Android APIs; works with panic/signal isolation; same graphics host | Needs a new service/process and JNI/ImageReader integration; wgpu must accept the ImageReader surface (needs device spike); pixel format/row stride handling; image buffer memory; capture timing | **Preferred PoC** |
| B. SDK offscreen texture mode | Add `run_wgpu_offscreen(width,height)` / `Context` texture target; render to `Texture` with `COPY_SRC`, copy to buffer, map, encode PNG | Deterministic, no Surface; works for SDK programs; direct readback | Requires SDK API/ABI change; only programs using the Rusty SDK loop; user code with custom rendering/surface assumptions may not work; recompiles user projects against updated SDK; cache-key impact | Fallback |
| C. Headless wgpu host without user surface | Host creates its own wgpu device/texture and runs a separate sample renderer | Simple | Does **not** run the user's program; not a screenshot of the user's program; violates M4 intent | Rejected |
| D. Virtual display / `MediaProjection` | Capture the screen | — | Requires user consent/permission; captures UI, disturbs/visible; not offscreen | Rejected |

### 6.3 Recommended design for M4 PoC

- Add a service (working name `HeadlessGraphicsService`) in a dedicated process
  `android:process=":gfxshot"`, never in the main process and never in the visible `:gfx`
  process. This avoids `GraphicsHost` global state and any surface/GPU contention with a
  running visible program. If the device shows that a second graphics process is too
  heavy, serialize screenshots with visible runs and document the busy error; do not
  compromise the visible surface.
- In the service: create `ImageReader` at requested size (default e.g. 640×480; cap by a
  memory limit, e.g. max 4 MP and 2 images; reject larger with an actionable error),
  `ImageReader.setOnImageAvailableListener`, start the program via `GraphicsHost.start`
  with the ImageReader surface, wait for a frame (or a time/frame bound), acquire the
  latest image, copy the plane with `rowStride`/`pixelStride` handling into a `Bitmap`,
  compress to PNG, save to a user-openable location (MediaStore `Downloads/Rusty/
  screenshots/` on API 29+, or app external files where supported) and return the PNG
  bytes to MCP as an image content block.
- Do not display a UI; do not acquire a visible Surface; do not touch `:gfx`.
- Timeout/watchdog: stop and kill `:gfxshot` after a bounded time (e.g., 10 s default,
  configurable up to 30 s); a panic/crash returns the existing result-file outcome and
  clean MCP error; `get_gfx_status` reports running/crashed/stopped and last crash reason.
- Frame stats: add bounded frame-duration recording to `rusty::gfx::run_wgpu` (ring
  buffer, written on stop/exit to a stats file; include count/min/avg/max/p50/p90/p99).
  M4 `get_frame_stats` runs a bounded headless run (or reads stats for a visible run if
  exposed later). A user program that does not use `run_wgpu` is outside the guaranteed
  screenshot/stats contract; report an explicit error rather than guessing.
- Memory/size limits: PNG encoding and Image buffers are the peak; document per-resolution
  memory and cap requests. `:gfxshot` being a separate process means an OOM there does not
  kill the editor or visible `:gfx`.
- Concurrent visible run: because screenshots use `:gfxshot`, they should work while the
  user runs the same program in `:gfx`; the PoC must verify no visible flicker, no GPU
  device-loss, and no focus change. If the device cannot support two GPU contexts, return
  `busy` and document the limitation.

**Status:** design only; **NOT TESTED** on device. PoC specification is §11; manual spike
procedure in `docs/mcp/spikes/offscreen-readback.md`.

---

## 7. Benchmark inventory

The pending matrix items (PRD §8/§12, `docs/device-test-v0.2.11.md` §3) map to M5 tools.
3.6 (main PSS/idle CPU) already passed “within target, value not recorded”; M5 can record
actual values. 3.7 has no target yet.

| ID | Metric | How M5 measures it | Unit | Clean/idle rules | Pass/fail rule |
|---|---|---|---|---|---|
| 3.1 | Cold start (launcher tap → home usable) | **Manual/assisted:** user swipes app away, taps launcher; app records process-start → home-ready and exposes it after launch. Acode Alpine can call `/system/bin/cmd activity start` but cannot force-stop another app (`FORCE_STOP_PACKAGES` denied); fully agent-run cold start is blocked by Android permissions | ms | Device idle, screen on, no other app foreground | Report; compare proposed < 2.0 s; not a gate for M5 |
| 3.2 | Warm-up cold (Clear cache → auto warm-up) | MCP `clear_build_cache` then `warm_up` job; read `DiagnosticsStore` warm-up `durationMs`/`cargoMs` | ms | Idle, thermal OK, battery OK | Report vs proposed < 120 s |
| 3.3 | First graphics build from cleared cache | Clear cache, `run_benchmark` builds a graphics project (or MCP build tool); read compile/launch status and build record | ms | Same idle rules; no other build running | Report vs proposed < 120 s |
| 3.4 | Warm project build (deps cached, small edit) | Write a one-char edit via MCP, build, read compile ms from `BuildResult`/job result | ms | Warm cache, no other build | Report vs proposed < 5 s |
| 3.5 | Warm-up warm (Retry warm-up) | MCP `warm_up` with warm cache, read `DiagnosticsStore` wall time | ms | Idle | Report vs proposed < 2 s |
| 3.6 | Main-process PSS / idle CPU | `ResourceStats`/MCP resource sample on home; report MB and % | MB, % | Idle on home | Already PASS “within target, value not recorded”; M5 records values |
| 3.7 | `:gfx`-process PSS | Start graphics (headless or visible as defined), sample `:gfx`/`:gfxshot` PSS | MB | Idle, one graphics program | Report; no target yet |

**Automation caveat:** 3.1 cannot be fully automated by an in-app MCP server without
special privileges or a debug-only hook; M5 must either keep 3.1 as an assisted manual
step or add an explicit debug-only benchmark harness (not planned for release). All other
items can run through the shared job manager.

**Idle/clean definition (open item resolved):** a run is `clean: true` only when the
device is interactive (screen on), Rusty is the foreground app or no other heavy app is
foreground, the screen has had no touch/input for ≥ 30 s before and during the run, the
battery is ≥ 30% or charging, thermal status is below `MODERATE` (API 29+
`PowerManager.getCurrentThermalStatus`), available memory is above the low-memory
threshold, and no other build/benchmark/graphics job is running. Every result includes:
battery level/charging, thermal status, foreground context, available memory, Rusty
version, ABI, screen state, timestamp, repeat count, raw samples, units, and `clean`
with the failed criteria. If a condition cannot be observed reliably on the device, record
it as `unknown` and mark `clean: false` if the unknown is material (e.g., foreground app).

---

## 8. MCP protocol and tool conventions

- **JSON-RPC 2.0** over Streamable HTTP; single endpoint `/mcp`; JSON responses only in
  M1 (SSE may be added only for progress if a client requires it; long tools return job
  IDs instead).
- **Methods in M1:** `initialize`, `notifications/initialized` (202 + no body), `ping`,
  `tools/list`, `tools/call`. Unknown methods → JSON-RPC `-32601` (HTTP 404 for the
  modern `2026-07-28` shape is not needed for legacy; keep JSON-RPC error).
- **Tool schema:** `name` snake_case, `description`, `inputSchema` (JSON Schema 2020-12
  object), `outputSchema` optional; `tools/call` result uses `content` text + optional
  `structuredContent` (JSON object) and `isError` for tool-level failures. Protocol
  failures use JSON-RPC `error` with standard codes and actionable messages.
- **Errors:** machine-readable `code` (e.g., `invalid_path`, `project_not_found`,
  `not_editable`, `busy`, `job_not_found`, `unsupported_kind`) plus human message in
  `structuredContent`/text; never include tokens or absolute app-private paths in
  user-facing messages.
- **Paths:** always project-relative, `/` separators; reject absolute, `..`, NUL, and
  symlink escapes; `file_tree` excludes `target/`, `.git/`, `.cargo/` and `.rusty-*`.
- **Jobs:** long operations (`build`, `run`, `warm_up`, `screenshot_graphics`,
  `run_benchmark`) return `{jobId}`; `get_logs`/status tools poll; jobs are cancellable
  where the underlying operation supports it (M3/M4/M5). One scheduler serializes cache
  writes/builds; UI and MCP share it.
- **Concurrency (open item resolved):** allow multiple clients/sessions; no per-file
  locks (decision #5); last write wins; writes are atomic (temp file + rename) so readers
  never see a torn file. Tool results include a `revision`/mtime where useful.
- **No unsaved content:** `read_file`/`file_tree` always read disk; UI buffers are never
  exposed. Run builds from disk (M2).
- **Version negotiation:** legacy `initialize` returns `protocolVersion` (2025-11-25 or
  the supported requested version), `capabilities: {tools: {}}`, `serverInfo`; validate
  `MCP-Protocol-Version` on subsequent requests. `2026-07-28` dual-era support is an
  extension after M1 if required by the actual client.

### 8.1 Tool inventory by phase

| Phase | Tools |
|---|---|
| M1 | `list_projects` |
| M2 | Project: `list_projects`, `create_project`, `open_project`, `import_project`, `delete_project`; File: `file_tree`, `read_file`, `write_file`, `patch_file`, `create_file`, `rename_file`, `delete_file` |
| M3 | `build`, `run`, `stop`, `get_logs`, `add_dependency`; analyzer `get_diagnostics`, `complete`, `goto_definition`; app diagnostics `get_diagnostics_screen`, `get_cache_status`, `get_last_exits`, `get_toolchain_info`, `get_settings`, `clear_build_cache`, `warm_up` |
| M4 | `screenshot_graphics`, `get_frame_stats`, `get_gfx_status` |
| M5 | `list_benchmarks`, `run_benchmark`, `get_benchmark_result` |

**M2 `import_project` note:** SAF requires a visible picker, which MCP must not use. M2
should implement the MCP import as an explicit file map (or base64 assets) with the same
`ProjectImporter` validation/layout rules, or accept a path only under a user-approved
shared-storage import folder; decide during M2 planning. It must never invoke the SAF UI.

**M3 analyzer note:** rust-analyzer is not currently packaged in the toolchain; verify
whether the toolchain bundle contains it before promising `complete`/`goto_definition`.
If absent, those tools must return a clear `unavailable` error or be scheduled with a
toolchain-bundle change; this is a real M3 dependency, not an M0 blocker.

---

## 9. Test-kit design (Section 3A)

### 9.1 Acode Alpine test kit: `scripts/mcp-test/run.sh`

- POSIX `sh` + `curl` (jq optional; fall back to `grep`/`sed` or `python3` only if
  present); no dependency on adb/root.
- Reads `~/.rusty-mcp.env` (must `export RUSTY_MCP_URL` and `export RUSTY_MCP_TOKEN`;
  `RUSTY_MCP_ENV_FILE` may override for a simulated test); refuses to run if the file is
  missing or group/world-readable (prints a warning/error). Never prints the token; masks
  it in raw evidence. `curl` is required (present in the Acode Alpine environment); `jq`
  is missing there and must stay optional.
- Usage: `scripts/mcp-test/run.sh <m1|m2|m3|m4|m5|all>`. `mN` runs the cumulative
  checks for M1..MN; `all` runs everything.
- Each check prints one line:
  `[PASS|FAIL|BLOCKED] <id>: <description> (<evidence>)`; failures include the raw
  request and response (token redacted, body capped).
- Report file: `mcp-report-<phase>-<app-version>-<abi>-<timestamp>.md` (default in the
  current directory; `RUSTY_MCP_REPORT_DIR` overrides). Header records phase, app
  version/ABI from `initialize`, URL, timestamp, script version; body has a check table
  with `required` (`must`/`should`), status, duration, evidence; raw failure appendix;
  final summary `PASS x/y must, FAIL ..., BLOCKED ...` and non-zero exit if any required
  check is FAIL/BLOCKED/NOT TESTED.
- `must` checks are the gate; `should` gaps must be listed in known gaps and approved.
- Cumulative regression: every phase re-runs earlier checks; a fix is verified by
  re-running the full cumulative phase, not only the failed check.

### 9.2 Check IDs and `must` flags

Prefixes: `M1-*`, `M2-*`, ...; `must` unless marked `should`. Minimum set:

**M1 (transport/auth/status/client):** IDs are canonical in
`docs/device-test-mcp-m1.md` and `scripts/mcp-test/run.sh m1`:

- Automated: M1-01 initialize + serverInfo + session (<5 s); M1-02 tools/list contains
  `list_projects` (<5 s); M1-03 tools/call `list_projects` returns projects; M1-04
  missing token 401; M1-05 wrong token clear 401 with no OAuth challenge; M1-06 bad
  Origin 403; M1-07 GET `/mcp` 405; M1-08 notification 202 empty; M1-09 oversized 413;
  M1-10 unknown method `server/discover` fast clean error; M1-11 unknown path fast 404;
  M1-12 missing/partial `Accept` tolerated; M1-13 OpenCode 2.5.1 connects and lists
  tools; M1-14 localhost reachable from Acode Alpine; M1-15 10-minute background timer.
- Manual: M1-16 status screen shows call/error and Copy report redacts token; M1-17
  toggle off closes port and on restarts on fixed port; M1-18 agent keeps running while
  Rusty is foreground; M1-19 screen-off 10-minute timer; M1-20 app swiped-away behaviour
  documented; M1-21 fixed port busy reselects and Settings shows active port; M1-22 env
  file 600 + exported token, no token in report/log; M1-23 two clients (should).
  `opencode mcp debug` does not exist in 2.5.1.

**M2 (projects/files/UI):** M2-01 create/open/list/delete project (must); M2-02
file_tree/read/write/create/rename/delete (must); M2-03 patch_file (must); M2-04 path
traversal/absolute/symlink rejected (must); M2-05 read_file never returns unsaved buffer
(must/manual); M2-06 editor reloads disk change (must/manual); M2-07 Save vs Run split,
unsaved marker, Run uses disk (must/manual); M2-08 AI-active indicator (must/manual); M2-09
no focus/keyboard takeover while AI creates/edits/renames/deletes (must/manual); M2-10
two-client last-write-wins (should); M2-11 import_project without SAF (must if tool
implemented).

**M3 (build/run/analyzer/diagnostics):** M3-01 build terminal + graphics (must); M3-02
run terminal + graphics and compare with UI (must/manual); M3-03 add dependency to
graphics keeps wgpu cache (must); M3-04 diagnostics type-error location (must); M3-05
stop `loop {}` terminal and graphics (must); M3-06 cache tools match Diagnostics
(must); M3-07 async job progress/polling (must); M3-08 analyzer tools available or
actionable unavailable (must); M3-09 airplane-mode/offline build error (should); M3-10
killed app mid-build recovers (must/manual).

**M4 (graphics):** M4-01 triangle screenshot non-empty/expected resolution (must); M4-02
no visible flicker/UI disturbance while taking screenshot (must/manual); M4-03 panic
returns clean error (must); M4-04 looping program times out/cleans up (must); M4-05 frame
stats consistent within stated tolerance (must); M4-06 get_gfx_status states (must);
M4-07 screenshot while user runs same program (must, behavior documented); M4-08 memory
limit/oversize rejected (should); M4-09 **offscreen-readback manual spike/procedure**
(`spikes/offscreen-readback.md`: PNG pixels, no visible flicker, saved folder, frame
stats, panic/loop errors) (must).

**M5 (benchmarks):** M5-01 list/run/get end-to-end for each benchmark (must); M5-02
result JSON includes device context/raw samples/units (must); M5-03 noisy run flagged
`clean: false` (must/manual); M5-04 idle repeated runs within stated variance (must);
M5-05 cancellable run (must); M5-06 3.1 cold-start procedure documented/assisted (must).

**M6 (hardening):** M6-01 30–60 min soak (must); M6-02 low-memory scenario (must);
M6-03 full tool matrix PASS (must); M6-04 token rotation/port/session log (must); M6-05
error-message pass (must); M6-06 x86_64 status listed as NOT TESTED/next (must).

### 9.3 In-app MCP status / self-test screen

From M1, in Settings (or a sub-screen reachable from Settings):

- Server on/off, port, bind address, enabled toggle.
- Token: masked, reveal/copy (never shown in reports), rotate (M6).
- Connected sessions/clients: client name/version, session id (short), last seen,
  active/idle; "AI active" indicator state.
- Last N (e.g., 50) tool calls: timestamp, tool, redacted argument summary, status,
  duration ms, error; last error.
- **Copy report** button: plain-text, selectable `SelectionContainer`, copy-to-clipboard
  (and Share if already available) containing the same fields plus app version/ABI and
  test-kit-comparable status; must redact the token and cap length. No screenshots of
  logs.
- Cross-check rule: if the script and app disagree (script PASS/app error or reverse),
  record it as a finding.

### 9.4 Manual device checklist

`docs/device-test-mcp-<phase>.md` in the same style as
`docs/device-test-v0.2.11.md`: numbered steps, expected result, `PASS/FAIL/NOT TESTED`
result column, date/build/ABI header, and what to paste back. Includes things a script
cannot see: no visual disturbance, focus/keyboard, editor reload, screen off, app swipe,
AI indicator, Save/Run/unsaved marker, flicker during screenshots, visible-vs-headless
graphics.

---

## 10. Phase M1 PoC specification

**Goal:** prove localhost HTTP + token + foreground service + one tool + test kit +
status screen on the physical arm64 device.

**Components (new code in M1 only):**

1. `McpService` (foreground service, own notification channel/id): owns server lifecycle,
   persisted enabled flag, socket bind/close, `START_STICKY`, error state.
2. `McpServer` (or equivalent): loopback `ServerSocket`, HTTP/1.1 parser with size/time
   limits, auth middleware, Origin/Host checks, JSON-RPC dispatcher, legacy Streamable
   HTTP responses, in-memory sessions.
3. `McpTokenStore`: generate/read token in app-private file; constant-time compare;
   never log.
4. `McpStatusStore`: in-memory ring buffer of sessions/calls/last error + report text.
5. `McpTools`: registry with one tool `list_projects` calling `ProjectManager.list()`
   (returns names, kind, recent order where available).
6. Settings UI: MCP section toggle, token reveal/copy, **Copy setup command**
   (`echo 'export RUSTY_MCP_TOKEN=...' > ~/.rusty-mcp.env && chmod 600 ~/.rusty-mcp.env`),
   active port always shown (fixed 8765, reselected only on bind conflict), status
   summary, "MCP status" screen with selectable text + Copy report.
   Unknown paths/probes (`server/discover`) return a fast clean error; wrong token is a
   plain 401 without OAuth/WWW-Authenticate confusion.
7. `scripts/mcp-test/run.sh` skeleton (M1 checks), `docs/device-test-mcp-m1.md`,
   `docs/device-test-mcp-m1` report instructions. Foreground service holds a partial wake
   lock while enabled so the server stays reachable with the screen off; released on
   disable/destroy.

**OpenCode 2.5.1 setup (verify installed version; source of truth is `opencode --version`
and the installed config/docs):**

```jsonc
{
  "mcp": {
    "servers": {
      "rusty": {
        "type": "remote",
        "url": "http://127.0.0.1:8765/mcp",
        "protocol": "legacy",
        "oauth": false,
        "headers": { "Authorization": "Bearer {env:RUSTY_MCP_TOKEN}" }
      }
    }
  }
}
```

`~/.rusty-mcp.env` must `export RUSTY_MCP_TOKEN` (and optionally
`RUSTY_MCP_URL`); source it before OpenCode starts. Verify with `opencode --version`
(2.5.1), `opencode mcp list` (`✓ rusty connected`), and `/mcps`. **This 2.5.1 build has no
`opencode mcp debug` subcommand** (confirmed: `Unknown subcommand "debug"`); do not put it
in the test instructions as if it worked.

**Transport edge cases:** the server must accept a missing or partial `Accept` header
(treat absent `text/event-stream` as JSON-only); it must answer `initialize` and
`tools/list` in **under 5 seconds**; missing/wrong token must be a plain 401 without an
OAuth discovery/auth challenge that sends OpenCode into an OAuth flow.

**M1 process checks:** OpenCode connects and lists tools; localhost is reachable from the
Acode Alpine environment; the **agent keeps running while Rusty is in the foreground**
(Acode/Alpine may otherwise be suspended); background 10-minute and screen-off 10-minute
timers pass (`background-timer.sh`); disabling the toggle closes the port. `background-timer.sh`
is a **must** check in M1, and `offscreen-readback.md` is a **must** check in M4.

**Non-goals in M1:** no file tools, no UI Save/Run changes, no file watcher, no
build/run/screenshot tools, no token rotation, no modern 2026-07-28 mode.

**Acceptance mapping:** initialize/list/call with valid token; missing/wrong token 401
without OAuth confusion; OpenCode connected/lists tools; Alpine-to-localhost reachability;
agent alive while Rusty foreground; missing/partial Accept tolerated; initialize/list <5 s;
background + screen-off 10 min reachable; toggle off closes socket/releases port. All
`must` PASS on the device before M2.

**Files likely touched:** `AndroidManifest.xml` (service), new `org.rusty.app.mcp/*`,
`SettingsScreen.kt`, `MainActivity.kt`/`RustyApp.kt` if needed, `scripts/mcp-test/run.sh`,
`docs/device-test-mcp-m1.md`, tests (JVM for JSON-RPC/auth/token/path-independent server
logic; instrumentation/emulator where possible). No production code in M0.

---

## 11. Phase M4 PoC specification

**Goal:** prove offscreen screenshot and frame stats of a user graphics program without
disturbing the visible UI or `:gfx`.

**PoC scope:**

1. `HeadlessGraphicsService` in `android:process=":gfxshot"`: starts a headless run of a
   compiled user cdylib; creates `ImageReader` (default 640×480, cap; RGBA_8888, 2
   images); passes its `Surface` to `GraphicsHost.start`; waits for at least one frame or
   a bounded time; acquires latest image; handles row/pixel stride; encodes PNG; saves to
   a user-openable folder (MediaStore Downloads/Rusty/screenshots on API 29+) and returns
   PNG bytes for MCP image content.
2. Timeout/watchdog: default 10 s (max 30 s), stop via `GraphicsHost.stop`, kill
   `:gfxshot` if hung; panic/crash outcome from result file mapped to actionable error;
   no main-process crash.
3. `get_gfx_status`: running/crashed/stopped + last crash reason; status of `:gfxshot`
   vs visible `:gfx` clearly labeled.
4. Frame stats: bounded instrumentation in `rusty::gfx::run_wgpu` writing frame durations
   (count, min, avg, max, p50, p90, p99) to a stats file; `get_frame_stats` returns them;
   define tolerance vs on-screen result (to be measured; e.g., frame count/time window
   within a stated percentage).
5. MCP tools: `screenshot_graphics` (`width`, `height`, `time_offset_ms` and/or
   `frame_index`; returns PNG + metadata), `get_frame_stats`, `get_gfx_status`.
6. Test kit `run.sh m4` + `docs/device-test-mcp-m4.md`; manual checks: visible screen
   unaffected/no flicker, focus/keyboard unchanged, screenshot saved to openable folder,
   panic/loop clean errors, concurrent visible run behavior documented.

**Acceptance:** triangle screenshot correct/non-empty/expected resolution while screen
shows something else, no visible interruption; panic/loop clean errors; frame stats
consistent with on-screen within stated tolerance. **All `must` PASS on device before
M5.**

**Fallback:** if ImageReader surfaces fail with wgpu on the device, switch to SDK
offscreen-texture mode (§6.2 B) and re-scope the SDK/ABI change; document the cache/SDK
version impact before implementing.

---

## 12. Risk register

| ID | Risk | Impact | Mitigation | Owner | Blocks | Status |
|---|---|---|---|---|---|---|
| R1 | MCP spec churn (`2026-07-28` stateless vs legacy) | Client incompatibility | **Resolved:** OpenCode 2.5.1 + Acode Alpine, legacy `initialize` + session, JSON-only, no SSE; set `protocol: "legacy"` | Implementer + device owner | M1 | **Closed** (2026-12-20) |
| R2 | Any local app can reach loopback port | Unauthorized access if token leaks | 256-bit token, private storage, `chmod 600` Acode Alpine file, constant-time compare, no token logs, Origin/Host checks, bind 127.0.0.1 | Implementer | M1 | **Mitigated:** M1-27/M2-28/M4-12/M5-18 token-redaction passes; secret-free reports + actionable 401/403/404/405 messages; M6 adds token rotation + port config |
| R3 | Token delivery friction/leak via clipboard/shared storage | Token compromise or setup failure | Recommended copy-to-file path; no shared-storage file; optional clipboard only as convenience; rotation M6 | Device owner | M1 | **Mitigated:** setup command writes private env/token files (mode 600, no trailing newline) and `write-opencode-config.sh` avoids literal tokens; M6 token rotation + `docs/mcp-client-setup.md` verified on device (M6-M3) |
| R4 | Xiaomi MIUI/Doze kills/freezes service when backgrounded/screen off | M1 acceptance failure | Foreground service; `START_STICKY`; measure 10 min on device; no permanent wakelock; document OEM limits | Implementer + device owner | M1 | **Verified on test device:** M1 10-min screen-off timer PASS; OEM limits documented (no universal guarantee) |
| R5 | Swipe-away kills service unpredictably | Reachability gap | Test and document; restart only when enabled/app visible; no boot auto-start | Device owner | M1 | **Documented/verified on test device:** M1 manual swipe-away behavior recorded; no boot auto-start; re-enabled from app |
| R18 | Acode/Alpine is suspended or killed when the user switches to Rusty | Agent stops even while the server is alive | M1 check that the agent keeps running while Rusty is foreground; document Acode background limits; no attempt to control Acode | Device owner + implementer | M1 | **Mitigated/verified on test device:** M1-18 PASS; Acode OEM/background limits documented; M6 setup guide covers client lifecycle |
| R6 | No shared domain layer / UI-local state | MCP and UI diverge; race conditions | Introduce shared controllers/job registry in M2/M3; MCP never calls Compose | Implementer | M2/M3 | Open |
| R7 | Editor overwrites AI work with stale buffer | Data loss | File watcher reload (AI wins), atomic writes, unsaved marker, Save/Run split | Implementer | M2 | Open |
| R8 | Concurrent UI/MCP builds race shared cache | Corrupt/rebuild storm | One scheduler/mutex around `ProjectBuilder`; reuse `BuildForeground` | Implementer | M3 | Open |
| R9 | ImageReader surface unsupported by wgpu | M4 blocked | Device spike first; fallback SDK offscreen texture mode | Implementer + device owner | M4 | **Closed:** ImageReader + unmodified wgpu program proven on arm64 (`v0.3.7-m4`) |
| R10 | `:gfxshot` vs visible `:gfx` GPU/memory contention | Flicker/OOM/device loss | Separate process; cap size/memory; busy error if needed; never touch visible surface | Implementer | M4 | **Mitigated:** light-triangle concurrency verified on arm64; `gfx_busy`/device-loss paths remain; heavier workloads not universally guaranteed |
| R11 | Frame stats instrumentation misses arbitrary programs | Incomplete M4 contract | Document SDK-loop contract; explicit error for unsupported programs; add stats for `run_wgpu` | Implementer | M4 | **Mitigated:** `run_wgpu` stats + `stats_unavailable`; equal-window FPS/interval baseline recorded |
| R12 | 3.1 cold start cannot be fully agent-run | M5 acceptance ambiguity | Assist with app-recorded timing + user swipe/launch; or debug-only harness; record limitation | Device owner | M5 | **Mitigated:** app records process-start→Home-ready samples; assisted swipe/relaunch verified on arm64 (`v0.3.8-m5`, M5-M1) |
| R13 | rust-analyzer absent from toolchain bundle | M3 analyzer tools unavailable | Audit toolchain bundle in M3; return actionable `unavailable` or bundle it | Implementer | M3 | **Closed:** bundled rust-analyzer + rust-src in toolchain; analyzer tools approved on `v0.3.6-m3b2` |
| R14 | MCP import cannot use SAF picker | M2 import tool unclear | Use file-map/base64 import or approved import folder; no UI automation | Implementer | M2 | **Closed:** `import_project` file-map tool with same validation as SAF import (M2-04) |
| R15 | PNG/image memory spike | `:gfxshot` OOM | Separate process; cap dimensions; reject oversized; stream/copy carefully | Implementer | M4 | **Mitigated:** 4 MP/8 MiB/ImageReader caps tested (M4-04/M4-17); `:gfxshot` isolation |
| R16 | Benchmark noise/thermal variance | Misleading numbers | `clean` flag + raw samples + device context; idle criteria; repeat runs | Implementer + device owner | M5 | **Mitigated:** `clean`/`cleanFailed` criteria + raw samples/context; noisy fixture `clean:false` and 40% spread variance verified on arm64 (unclean low-battery/background runs correctly flagged) |
| R17 | Release build has no `adb`/debug access for tests | Evidence gaps | Acode Alpine test kit + in-app Copy report + manual checklist | Device owner | All | Mitigated by design |

**Blocking M1:** R1 is closed. R2/R3 (token path), R4/R5 (service survival) and R18
(Acode/Alpine suspension while Rusty is foreground) remain must-check risks. Owners:
implementer for code/design; device owner for the physical 10-minute, screen-off, and
Acode-foreground runs.

---

## 13. Open items from `mcp.md` §7 — resolutions

1. **Token delivery:** manual copy from Settings into `~/.rusty-mcp.env` (`chmod 600`),
   with `export RUSTY_MCP_TOKEN=...` sourced before OpenCode starts; OpenCode V2 config
   under `mcp.servers.rusty` with `protocol: "legacy"`, `oauth: false`;
   app-private token file; no shared storage. (§4)
2. **Two MCP clients:** allow concurrent sessions; no file locks; last write wins;
   atomic writes. (§8)
3. **Idle device definition:** screen on, no input for ≥30 s, battery ≥30% or charging,
   thermal < MODERATE, available memory above low-memory, no other job; full context and
   `clean` reasons in every result. (§7)
4. **"AI active" indicator:** per live session with a 60 s idle timeout, plus while any
   tool call is running; shown app-wide (M2). (§5/§8; to be finalized in M2 UI design)

---

## 14. Spike scripts and evidence

Scripts live in `docs/mcp/spikes/` and are POSIX `sh` / busybox `ash` compatible.

### 14.1 Token delivery — environment run (2026-12-20)

`sh docs/mcp/spikes/token-delivery.sh` was run in the Acode Alpine environment:

```text
uname=Linux localhost 4.19.157-perf-g929c2decfa9b #1 SMP PREEMPT Fri Jun 2 13:31:25 WIB 2023 aarch64 Linux
id=uid=0(root) gid=0(root) groups=1077,3003,9997,20807,50807,99909997
proc_version=cat: can't open '/proc/version': Permission denied
alpine=3.21.7
os_release=Alpine Linux v3.21
tool_sh=present
tool_curl=present
tool_jq=missing
tool_python3=present
tool_base64=present
tool_stat=present
tool_date=present
tool_grep=present
tool_sed=present
tool_head=present
tool_sleep=present
tool_chmod=present
tool_run-as=present-at-/system/bin (not in PATH)
tool_am=present-at-/system/bin (not in PATH)
tool_cmd=present-at-/system/bin (not in PATH)
tool_su=present
tool_termux-clipboard-get=missing
tool_xclip=missing
tool_wl-copy=missing
env_file=missing (expected before M1)
app_private_run_as=denied (release build / SELinux / DAC)
am_force_stop=denied (no FORCE_STOP_PACKAGES; 3.1 stays manual)
shared_storage_readable=yes
```

`/system/bin/cmd activity force-stop org.rusty.app` was denied with
`SecurityException: ... requires android.permission.FORCE_STOP_PACKAGES` (caller uid
10807); cold start therefore remains manual. A simulated env file
(`RUSTY_MCP_ENV_FILE=/tmp/...`) with `export RUSTY_MCP_TOKEN=...` was reported as
`env_mode=600`, `env_permissions=ok`, `env_token_line=export-present`. The real
`~/.rusty-mcp.env` does not exist until M1 generates the token.

OpenCode verification: `opencode v2.5.1` is installed; the global config uses the V2
`mcp.servers` shape. `opencode mcp debug rusty` is **not available** in 2.5.1
(`Unknown subcommand "debug"`); use `opencode mcp list` and `/mcps`. The remote config
shape (`type: "remote"`, `protocol: "legacy"`, `oauth: false`, `headers.Authorization`)
matches the installed docs; include `protocol: "legacy"` to avoid the `2026-07-28` probe.

| Spike | Script/procedure | What it measures | Status |
|---|---|---|---|
| Token delivery | `docs/mcp/spikes/token-delivery.sh` | Acode Alpine env-file permissions, `run-as`/force-stop denial, shared-storage readability, tool availability | **PASS (environment)**; real token file **NOT TESTED until M1** |
| Background survival | `docs/mcp/spikes/background-timer.sh` (needs M1 server) | Reachability every 10 s for 10 min with screen on/off and app backgrounded | **NOT TESTED** — **must** check in M1 |
| Offscreen readback | `docs/mcp/spikes/offscreen-readback.md` | ImageReader + wgpu surface, PNG pixels, frame count, memory, no visible flicker | **NOT TESTED** — **must** check in M4 |

Supporting existing evidence (not a substitute for the spikes): v0.2.10/v0.2.11 device
matrix rows show the foreground build service kept a long build alive while backgrounded
and background build/warm-up survival >5 min passed. Those tests did not use a
localhost HTTP server or a 10-minute screen-off timer.

### M0/M1 approval checklist

- [x] M0 approved (2026-12-20): transport, token path, `:gfxshot`, manual 3.1 cold start.
- [x] Client/protocol confirmed: OpenCode 2.5.1 in Acode Alpine; legacy `initialize` +
      `Mcp-Session-Id`, JSON only, no SSE; `protocol: "legacy"` in OpenCode config.
- [x] Token-delivery script run in the Acode Alpine environment; results above.
      (The real token file appears after M1; `curl` present, `jq` missing, clipboard helper
      missing, `run-as`/force-stop denied, shared storage readable.)
- [ ] User approves M1 after reading this token-delivery report. **M1 is not started.**
- [ ] Background 10-min timer is a **must** M1 check; offscreen readback is a **must** M4
      check; 3.1 cold start stays manual/assisted.

**No production code was written for M0. M1 is not started.**
