# M4 offscreen-readback spike (manual procedure)

**Status:** NOT TESTED. This cannot run until the M4 `:gfxshot` PoC exists. It records
what the PoC must prove on the Xiaomi 220333QAG (Android 12, arm64-v8a).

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
