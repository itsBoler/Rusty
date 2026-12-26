# Rusty Graphics Viewport — Root Cause & Rework Notes

**Date:** 2026-12-26
**Release target:** `v0.3.14-ui` (versionCode `314`)

## Root cause of the black viewport (evidence)

Automated on-screen pixel diagnostic on the previous `v0.3.13-ui` build:

- `SurfaceView` attached size: `1080x848`; `surfaceFrame = Rect(0,0 - 1080,848)`;
  `isShown=true`, `alpha=1.0`, `z=0.0`, valid `Surface`.
- `PixelCopy.request(surfaceView)` contained **41,207 orange triangle pixels** — the
  `:gfx` process did receive the Surface and wgpu rendered the triangle into it.
- Full composited display screenshot (`UiAutomation.takeScreenshot()`) over the viewport
  rect (`Rect(0,389 - 1080,1237)`, 1080x2340) contained **0 orange pixels** — the
  SurfaceView surface was occluded on screen by the activity window/Compose content.

Putting a `SurfaceView` directly in Compose `AndroidView` (with `ANativeWindow_fromSurface`
in another process) leaves the SurfaceView's separate surface behind the opaque Compose
window/handle on affected Android versions; the program renders correctly but the visible
area is black. The fix is to render through a normal **`TextureView`** created from its
`SurfaceTexture`; it is composited inside the view hierarchy, so Compose overlays, moving
and resizing windows, mode switches and z-order all work and pixels are verifiable on
screen.

## Modes (split removed)

1. **Floating window (default)** — lives inside Rusty over the editor/terminal only
   (no overlay permission, no system overlay, no PiP). Draggable header, 8 resize handles
   (corners + edges), snaps to container edges, minimize (header bar while program keeps
   running), maximize/restore within Rusty, close (stops and removes viewport). Position
   and size are stored per project as normalized bounds and clamped on every layout so the
   window is never off-screen. The editor stays interactive around it.
2. **Fullscreen** — immersive system bars hidden, only the program plus the fades-on-idle
   controls button. Back exits fullscreen first; the program keeps running.

## Three-dot controls button

Freely draggable inside the Rusty window, snaps to the nearest left/right edge on release,
remembers position per portrait/landscape orientation, fades to 38% when idle while
running, and auto-collapses its menu. Menu: switch mode, Stop, Restart, screenshot,
FPS/frame-time overlay, orientation lock.

## Lifecycle / resize guarantees

- One stable `TextureView` node across floating/fullscreen, drag, resize, minimize and
  maximize; changing bounds sends `MSG_RESIZE` to the `:gfx` service so wgpu reconfigures
  and renders at the new aspect (no restart, no stretch).
- Rotation is handled by `android:configChanges`; the Activity is not recreated.
- Keyboard opening resizes the editor root; floating bounds and button are clamped into
  the visible area so they stay reachable.
- TextureView surface availability is handed to `GraphicsSessionService` in `:gfx`; if the
  Surface is destroyed while backgrounded, returning creates a new Surface and replays the
  program automatically behind a "Starting" veil until the first stats/frame sample, so
  the viewport never returns black.
- Program stdout/stderr still streams to the terminal; crashes stay isolated in `:gfx`.
- `GfxStats` publishes partial stats samples (~300 ms) before the measurement window
  completes, enabling the first-frame veil and live visible stats; MCP headless
  `frame_stats` still waits for `windowComplete=true`.

## Automated on-screen pixel check

`GraphicsViewportPixelTest` opens the real MainActivity editor, runs the bundled
`gfx_triangle` through the `:gfx` service, captures the composited display, and fails if
the orange triangle is not visible inside the viewport. It also drags, resizes, switches
floating/fullscreen, rotates, minimizes/maximizes, and backgrounds/resumes while asserting
visible pixels and unchanged program start count (no restart).

## Legacy compatibility

`GraphicsActivity` remains for existing host/crash/wgpu tests and the MCP
`start_visible_graphics` fixture. Headless MCP screenshot/frame-stats remain in `:gfxshot`.

## Touch/input status

The vendored SDK has no graphics input API; touches outside the three-dot button/floating
window chrome are not delivered to user programs. Adding that requires an ABI input-event
struct/symbol, JNI/host touch forwarding, main-process MotionEvent forwarding over the
` :gfx` Messenger, and an opt-in SDK input queue/API so existing programs stay unchanged.
