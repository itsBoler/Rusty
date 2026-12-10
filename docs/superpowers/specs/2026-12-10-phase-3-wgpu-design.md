# Rusty — Phase 3: wgpu Integration (Design)

**Date:** 2026-12-10
**Status:** starting implementation
**Depends on:** verified Phase 1 (W^X/`dlopen`/runtime), Phase 2 (on-device toolchain),
Phase 2.5 (physical ARM64 validation).

## 1. Goal

Let users write ordinary Rust programs that render with **wgpu**, and see the output
inside a Rusty-owned viewport on the device — reusing the Phase-2 compilation
pipeline and the Phase-1 execution ABI. Ordinary terminal execution is unchanged.

## 2. Verified prerequisites

- User code compiles to a `cdylib` for the device ABI, on-device (physical ARM64
  verified).
- `dlopen` of a `cdylib` from app-private storage works; `exec` from there does not.
- `rusty_abi` already reserves the graphics symbols: `rusty_graphics_main(cfg)` and
  `rusty_graphics_event(ev)` plus `RustyGraphicsConfig`/`RustyGraphicsEvent`.

## 3. Constraint that drives the design

A standalone process cannot own an on-screen surface; a Rust binary cannot create a
SurfaceFlinger surface by itself. Therefore the **host must be Rusty's own process**,
which owns the `ANativeWindow` (from a `SurfaceView`) and passes it to the loaded
program. (PRD §6 G / design D8.)

## 4. Approaches considered

| Approach | Trade-off |
|---|---|
| **A. `NativeActivity` in a separate APK/activity** | Heavy; the program becomes its own app; diverges from “output inside Rusty”. Rejected. |
| **B. `dlopen` the user `cdylib` into Rusty’s process; Rusty owns the `ANativeWindow`** | Meets the PRD, single app process, correct lifecycle. Chosen (D8). |
| **C. Separate process with its own window** | Needs a second Activity + cross-process surface handoff; complex. Rejected for MVP. |

## 5. Architecture

```
User crate (fn main)                 Rusty SDK crate `rusty`
  └── rusty::run(app)  ─────────────► builds wgpu (Vulkan/GLES) with the
                                        ANativeWindow supplied by Rusty
  compiled to cdylib ───────────────► exports rusty_graphics_main / _event (ABI v1)

Android app process
  GraphicsView (SurfaceView)         librusty_graphics.so (System.loadLibrary)
    └─ SurfaceHolder ──JNI──────────►  - init(ANativeWindow*, w, h)
                                       - resize(w,h) / destroy()
                                       - pause() / resume()
                                       - loadProgram(path) ; start()/stop()
                                        │ dlopen(user .so)
                                        ▼
                                      rusty_graphics_main(cfg)  → user app
                                      rusty_graphics_event(ev)  → lifecycle
```

- **`rusty` SDK crate:** the user-facing API. `rusty::run(|ctx| { … })` abstracts
  wgpu setup: it obtains the window from the host (via a thread-local set by JNI),
  builds `wgpu::Instance` → adapter → device/queue → `Surface` from
  `raw-window-handle::AndroidNdkWindowHandle`, and lets the user draw. A runnable
  template (`examples/wgpu_triangle`) renders a triangle.
- **Graphics host `librusty_graphics.so` (Rust):** JNI entry points (`Java_...`) that
  convert the `Surface` to an `ANativeWindow` (via the NDK), `dlopen` the user
  library, call `rusty_graphics_main`, and forward resize/pause/destroy as
  `RustyGraphicsEvent`s. Runs the render loop on a dedicated thread; `stop()` sets an
  atomic flag.
- **wgpu backends:** build with `vulkan` + `gles` features; prefer Vulkan, fall back
  to GLES (the emulator’s SwiftShader exposes GLES, not necessarily Vulkan).
- **Context is not thread-safe:** rendering happens on the host’s render thread; the
  user’s main runs there.

## 6. Lifecycle (PRD Phase 4 items folded in)

- `surfaceCreated/Changed` → `init`/`resize`; `surfaceDestroyed` → `destroy`;
  `onPause/onResume` → `pause`/`resume`; `stop()` → terminate loop, `dlclose`.
- Reconfigure the surface on resize/orientation; never render while paused.

## 7. Risks

- **Emulator GPU:** SwiftShader may not expose a Vulkan adapter → rely on the GLES
  backend for CI; real GPU validation is a device milestone.
- **`raw-window-handle` / wgpu Android surface API** churn → pin versions; isolate
  behind `rusty`.
- **In-process crash isolation:** a graphics program runs in Rusty’s process and is
  **not** isolated (documented). A crash can take down the app.
- **ABI:** graphics entry points must be added to the generated wrapper when the
  project uses `rusty::run`.

## 8. Milestones (maps to PRD Phase 3 → 4)

1. `rusty` SDK crate + `rusty_graphics_main/_event` exports in the wrapper.
2. `librusty_graphics.so` JNI host: window plumbing + lifecycle events.
3. wgpu: instance → adapter → device/queue → surface (Vulkan + GLES).
4. Minimal pipeline; render a clear-screen frame, then a triangle.
5. Graphics viewport UI + Run/Stop/Restart; resize/orientation; error display.
6. Instrumented test: load `wgpu_triangle`, render a frame, assert a pixel/status.
   Emulator = GLES/SwiftShader; **physical device = real GPU, separate milestone.**

## 9. Non-goals

- A full 2D/3D engine; shader hot-reload; multi-window. GPU simulation.

## 10. Status (2026-12-10)

**Verified on a physical ARM64 device:** wgpu renders in a Rusty-owned viewport —
the animated triangle draws on a real `arm64-v8a` device; **Run/Stop/Restart** and
**resize via rotation** work. The JNI host, graphics ABI, and lifecycle are
emulator-verified; wgpu rendering is device-only (the CI emulator's SwiftShader
cannot provide a wgpu surface, so that test is skipped).

**Not yet done:** on-device compilation of *user-written* wgpu crates (currently the
runner runs bundled wgpu samples; user wgpu builds go through the Phase-2 compiler,
which is heavy for wgpu); richer error surfacing in the viewport; multi-sample/format
hardening.
