# Rusty Graphics Viewport Redesign — Implementation Notes

**Date:** 2026-12-26
**Release target:** `v0.3.13-ui` (versionCode `313`)

## Scope
- Embedded Compose graphics viewport in `MainActivity` instead of a separate fullscreen
  `GraphicsActivity` for user Run.
- **Split** (viewport top, editor/terminal below, draggable divider remembered per project)
  and **Fullscreen** (immersive, floating controls only, no permanent bottom bar).
- **Floating controls button:** draggable, auto-collapsing menu with Stop, Restart,
  Screenshot, FPS/frame-time overlay, orientation lock, and split/fullscreen toggle.
- Stable `SurfaceView` across split/fullscreen, divider drags, resizes and rotation;
  lifecycle changes send resize/pause/resume to the running program instead of recreating it.
- Clear **Building / Running / Stopped / Crashed** states. Crashes show the error and an
  **Open terminal** action. Program `println`/stderr is streamed into the terminal.
- Back exits fullscreen first and never stops the program while doing so.
- Cursor/selection handles and action popups hide while a drawer, menu, dialog,
  maximized terminal or fullscreen viewport covers the editor, then restore on close.

## Runtime architecture
- `GraphicsSessionService` lives in its own `:gfx` process and is bound through a
  `Messenger`. It owns `GraphicsHost` and reports outcomes/crash reasons through the shared
  result file and `GfxStatusStore` (visible states: `running`, `stopped`, `finished`,
  `crashed`).
- `GraphicsSessionClient` in the main process hands over the `SurfaceView`'s `Surface`,
  forwards resize/pause/resume/stop, streams redirected output to the terminal, polls frame
  stats for the overlay, and reconciles a killed `:gfx` process via the result file /
  `ApplicationExitInfo`.
- `GraphicsHost.nativeRedirectOutput` redirects the `:gfx` process stdout/stderr to an
  app-private file so `println!` reaches the terminal transcript.
- Rotation is handled with `android:configChanges` on `MainActivity` so the `SurfaceView`
  is not destroyed; layout changes arrive at the program as `EVENT_RESIZED`.

## Legacy compatibility
- `GraphicsActivity` remains intact for existing `GraphicsHostTest`, `GraphicsCrashTest`,
  `GraphicsWgpuTest`, `GraphicsTestSupport` and the MCP `start_visible_graphics` test
  fixture. Headless MCP screenshot/frame-stats continue to use `:gfxshot`.

## Touch/input status
The vendored SDK has **no graphics input API**, so touches outside the controls are not
delivered to the running program yet. Delivering them would require:
1. A stable ABI input-event struct and host symbol (or optional input symbol) in
   `rusty-abi`, plus a touch-event forwarding path in `rusty-graphics` JNI and the host
   window bridge.
2. Main-process `MotionEvent` forwarding from the viewport `SurfaceView` over
   `GraphicsSessionService` to the `:gfx` process.
3. An SDK input queue/API (opt-in pointer state or event callback) in `rusty`, with user
   programs choosing to consume it so existing programs remain unchanged.
