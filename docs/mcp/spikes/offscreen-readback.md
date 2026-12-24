# M4 offscreen-readback spike (manual procedure)

**Status:** **SPIKE PASS on arm64 test device (2026-12-24)** for the ImageReader-backed
Surface approach in `:gfx` (unmodified user wgpu program). Remaining implementation gates
(separate `:gfxshot` process, concurrent visible `:gfx`, panic/loop/SIGSEGV under the
headless service) are in M4-05..M4-12 and manual M4-M1..M4. This file records the
spike evidence and what the full PoC must prove on the Xiaomi 220333QAG (Android 12,
arm64-v8a).

## Spike evidence (2026-12-24)

- Throwaway spike branch `spike-m4-offscreen`, commit `92e1cc9`, tag `v0.3.7-m4spike1`
  (not merged; no production code). Spike APK SHA-256
  `7eb9bc2df46ac66315bbda66fd2fa3ed6cb0878f8cf2a4952e3d80715dbc370a`; single Settings tap
  ran a spike Activity in `:gfx` that created
  `ImageReader.newInstance(640, 480, PixelFormat.RGBA_8888, 2)` and passed
  `imageReader.surface` to the existing `GraphicsHost.start(...)` with the unmodified
  bundled `libgfx_triangle.so` (normal template/SDK build).
- Result (`Download/RustyM4Spike/m4_spike_report.txt`):
  - process `org.rusty.app:gfx`, Android SDK 31, `GraphicsHost.start` returned true;
  - first image captured at 278 ms, `imagesSeen=1`; program rendered 28 frames before
    stop (`outcome=code=0 frames=28`);
  - plane `rowStride=2560`, `pixelStride=4`, 1 plane, format 1;
  - PNG `640x480` RGBA, 3,560 bytes, SHA-256
    `c4fee2cdc4cc39fd1676988c5ff3f22a2e8acae0265e10458086a0cffb33a1f1`;
  - pixels: background corner `(69,69,85)` (251,905 px), orange triangle center
    `(255,206,129)` (55,295 px); PNG visually inspected and correct; saved under
    MediaStore `Download/RustyM4Spike/m4_spike_triangle_640x480.png`.
- User code change for approach A: **none** for existing template/`run_wgpu` programs.
- Approach B (offscreen texture through SDK/wrapper/template changes) was evaluated in
  `docs/specs/2026-12-24-mcp-server-m4-design.md` §2.2: no source change for helper-only
  templates if the SDK selects the target transparently, but it requires an SDK/ABI
  change, project recompiles/cache-key bump, and custom raw-surface code must change;
  retained as fallback only.
- Not yet tested by the spike: HeadlessGraphicsService in separate `:gfxshot` process,
  simultaneous visible `:gfx` + headless GPU contexts, panic/loop/SIGSEGV under the
  service, frame stats headless-vs-visible tolerance. See the M4 test plan.

## Step-1 concurrency gate (2026-12-24) — PASS on arm64

- APK `v0.3.7-m4step1` (SHA-256
  `119a66baf44e74c43a639bcb0e91c44fb822b208749f4db99fc4187947083af8`), branch `mcp-m4`
  commit `7cf46c0`. Settings tap launched visible `:gfx` rendering `libgfx_triangle.so`
  (`GraphicsActivity`), then bound `HeadlessGraphicsService` in separate `:gfxshot`
  process and captured a screenshot while visible `:gfx` continued rendering.
- `m4_step1_report (1).txt`: `ok=true`; visible process alive before/after capture;
  visible heartbeat continued advancing after capture (`1798096707491` -> `1798096708563`,
  +1072 ms); headless `:gfxshot` (`org.rusty.app:gfxshot`) `started=true`, `imagesSeen=2`,
  `captureMs=483`, `elapsedMs=846`, `rowStride=2560`, `pixelStride=4`, corner
  `[69,69,85]`, center `[255,206,129]`, 55,295 non-background pixels, outcome
  `code=0 frames=4`.
- `m4_step1_gfxshot.png`: 640x480, 3,560 bytes, SHA-256
  `c4fee2cdc4cc39fd1676988c5ff3f22a2e8acae0265e10458086a0cffb33a1f1` (same correct
  triangle); user observed no flicker/freeze/focus change ("nothing goes wrong").
- Conclusion: two GPU contexts in separate `:gfx` + `:gfxshot` processes coexist on the
  arm64 device; proceed with concurrent `:gfxshot` + visible `:gfx` design (no `gfx_busy`
  fallback needed on this device).

## Goal

Render a user graphics program (the `wgpu triangle` sample) offscreen with an
`ImageReader` surface in a dedicated process, read back RGBA pixels, encode PNG, and show
that the visible screen/`:gfx` surface is untouched.

## Procedure (after the M4 PoC build is installed)

1. Build/install the M4 PoC APK (test tag).
2. In Acode's Alpine terminal, set up `~/.rusty-mcp.env` (chmod 600, `export
   RUSTY_MCP_TOKEN=...`), enable MCP in Settings and keep Rusty in the background.
3. Create/open a graphics `wgpu triangle` project.
4. Call `screenshot_graphics` with `{"project":"<name>","width":640,"height":480,"time_offset_ms":1000}`.
   Record:
   - requested/actual PNG dimensions, byte size, SHA-256 of PNG;
   - whether any pixel is non-black/non-uniform (e.g. decode/check a few pixels; a
     triangle sample should have orange pixels on a dark background);
   - wall time from request to PNG;
   - whether the PNG opens from the saved folder (MediaStore Downloads/Rusty/screenshots).
5. While the request runs, look at the phone with a different app on screen (e.g. a
   plain notes app or Home). Record any flicker, focus change, notification, keyboard
   change, or visible rendering. Expected: none.
6. Start the same graphics project visibly in Rusty (`Run`), wait until it renders, then
   call `screenshot_graphics` again. Record whether it works, returns `busy`, or shows
   any effect on the visible viewport. No visible flicker is allowed.
7. Run a graphics program that panics and one with a `loop {}`; call
   `screenshot_graphics` and record the clean error/timeout and that the main app is
   alive.
8. Call `get_frame_stats` on a 3-second headless run; record count, min/avg/max, p50/p90/
   p99, and compare with a visible on-screen run within the stated tolerance.
9. Record memory: `dumpsys meminfo` is not available in Acode's Alpine terminal; use the
   MCP resource sample/`get_gfx_status` (or Settings PSS) for `:gfxshot` if exposed;
   record any OOM.
10. Test an oversized size (e.g. 4096×4096) and record the actionable rejection/limit.

## Pass criteria

- PNG non-empty, expected resolution, contains rendered triangle pixels; saved to a folder
  the user can open.
- No visible screen interruption/flicker/focus change in steps 5 and 6.
- Panic and loop return clean errors/timeouts; `:gfxshot` death does not kill the editor
  or visible `:gfx`.
- Frame stats are consistent with the visible result within the stated tolerance.
- Memory limits enforced; no OOM of the main process.

## Fallback

If `ImageReader` surfaces cannot be used as a wgpu surface, record the exact error and
switch to the SDK offscreen-texture PoC (see blueprint §6.2 B) before M4 proceeds.
