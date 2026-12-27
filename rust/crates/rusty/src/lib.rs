//! Rusty SDK — the API a user program uses to run inside Rusty.
//!
//! Terminal programs are ordinary `fn main()` crates and need nothing from here.
//! Graphics programs use the host-provided Android native window (set by
//! `librusty_graphics.so` via the `rusty_set_host_window` export) to render with
//! wgpu (added in a later step).

pub use rusty_abi;

#[cfg(feature = "wgpu")]
pub use wgpu;

pub mod audio;
pub(crate) mod stats;

pub mod storage;
pub use storage::{
    asset_dir, asset_path, list_assets, project_dir, read_asset, read_save, save_dir, save_path,
    write_save,
};

#[cfg(feature = "wgpu")]
pub mod gfx;

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Mutex, Once};
use std::time::Instant;

use rusty_abi::{
    RustyGraphicsConfig, RustyGraphicsEvent, RUSTY_ABI_VERSION, RUSTY_EVENT_CREATED,
    RUSTY_EVENT_DESTROYED, RUSTY_EVENT_PAUSE, RUSTY_EVENT_RESIZED, RUSTY_EVENT_RESUME,
    RUSTY_EVENT_TOUCH_CANCEL, RUSTY_EVENT_TOUCH_DOWN, RUSTY_EVENT_TOUCH_MOVE,
    RUSTY_EVENT_TOUCH_UP,
};

/// Build the config Rusty passes to `rusty_graphics_main`.
pub fn graphics_config(width: u32, height: u32) -> RustyGraphicsConfig {
    RustyGraphicsConfig {
        abi_version: RUSTY_ABI_VERSION,
        width,
        height,
    }
}

/// Kinds of lifecycle events the host delivers to a graphics program.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EventKind {
    Created,
    Resized,
    Destroyed,
    Pause,
    Resume,
}

impl EventKind {
    /// Map the raw ABI event code to a kind, or `None` if unknown.
    pub fn from_raw(kind: u32) -> Option<EventKind> {
        Some(match kind {
            RUSTY_EVENT_CREATED => EventKind::Created,
            RUSTY_EVENT_RESIZED => EventKind::Resized,
            RUSTY_EVENT_DESTROYED => EventKind::Destroyed,
            RUSTY_EVENT_PAUSE => EventKind::Pause,
            RUSTY_EVENT_RESUME => EventKind::Resume,
            _ => return None,
        })
    }
}

/// A decoded lifecycle event.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Event {
    pub kind: EventKind,
    pub width: u32,
    pub height: u32,
}

/// Decode a raw lifecycle [`RustyGraphicsEvent`] from the host.
pub fn decode_event(event: &RustyGraphicsEvent) -> Option<Event> {
    EventKind::from_raw(event.kind).map(|kind| Event {
        kind,
        width: event.width,
        height: event.height,
    })
}

/// Kind of a touch event delivered by the host.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TouchPhase {
    Down,
    Move,
    Up,
    Cancel,
}

impl TouchPhase {
    /// Map the raw ABI touch event code to a phase.
    pub fn from_raw(kind: u32) -> Option<TouchPhase> {
        Some(match kind {
            RUSTY_EVENT_TOUCH_DOWN => TouchPhase::Down,
            RUSTY_EVENT_TOUCH_MOVE => TouchPhase::Move,
            RUSTY_EVENT_TOUCH_UP => TouchPhase::Up,
            RUSTY_EVENT_TOUCH_CANCEL => TouchPhase::Cancel,
            _ => return None,
        })
    }
}

/// One touch event in surface pixels.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TouchEvent {
    pub phase: TouchPhase,
    pub pointer_id: u32,
    pub x: f32,
    pub y: f32,
}

/// Decode a raw touch [`RustyGraphicsEvent`] from the host.
pub fn decode_touch_event(event: &RustyGraphicsEvent) -> Option<TouchEvent> {
    TouchPhase::from_raw(event.kind).map(|phase| TouchEvent {
        phase,
        pointer_id: event.pointer_id,
        x: event.x,
        y: event.y,
    })
}

static TOUCH_QUEUE: Mutex<Vec<TouchEvent>> = Mutex::new(Vec::new());

fn queue_touch_event(event: TouchEvent) {
    TOUCH_QUEUE.lock().expect("touch queue lock").push(event);
}

/// Drain the queued touch events. `run` and `run_wgpu` drain this into `Frame::touches`
/// / `Context::touches` once per frame.
pub fn take_touch_events() -> Vec<TouchEvent> {
    let mut queue = TOUCH_QUEUE.lock().expect("touch queue lock");
    queue.drain(..).collect()
}

/// Apply any raw graphics event from the host (lifecycle or touch).
pub fn apply_raw_event(event: &RustyGraphicsEvent) {
    if let Some(touch) = decode_touch_event(event) {
        queue_touch_event(touch);
    } else if let Some(decoded) = decode_event(event) {
        apply_event(decoded);
    }
}

/// The Android native window Rusty provides to a graphics program.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct HostWindow {
    /// `*mut ANativeWindow` as an integer (kept an integer so this crate needs no NDK).
    pub native_window: usize,
    pub width: u32,
    pub height: u32,
}

static HOST_WINDOW: Mutex<Option<HostWindow>> = Mutex::new(None);
static PENDING_SIZE: Mutex<Option<(u32, u32)>> = Mutex::new(None);
static STOP: AtomicBool = AtomicBool::new(false);
static PAUSED: AtomicBool = AtomicBool::new(false);
static FRAMES: AtomicU64 = AtomicU64::new(0);

/// Called by the Rusty graphics host before invoking `rusty_graphics_main`.
pub fn set_host_window(native_window: usize, width: u32, height: u32) {
    *HOST_WINDOW.lock().expect("host window lock") = Some(HostWindow {
        native_window,
        width,
        height,
    });
    set_pending_size(width, height);
}

/// Clear the host window (e.g. on surface destruction).
pub fn clear_host_window() {
    *HOST_WINDOW.lock().expect("host window lock") = None;
}

/// The host window, if one has been provided.
pub fn host_window() -> Option<HostWindow> {
    *HOST_WINDOW.lock().expect("host window lock")
}

fn set_pending_size(width: u32, height: u32) {
    *PENDING_SIZE.lock().expect("size lock") = Some((width, height));
}

pub(crate) fn take_pending_size() -> Option<(u32, u32)> {
    PENDING_SIZE.lock().expect("size lock").take()
}

pub(crate) fn reset_run_state() {
    STOP.store(false, Ordering::SeqCst);
    PAUSED.store(false, Ordering::SeqCst);
    FRAMES.store(0, Ordering::SeqCst);
    TOUCH_QUEUE.lock().expect("touch queue lock").clear();
}

pub(crate) fn count_frame() {
    FRAMES.fetch_add(1, Ordering::SeqCst);
}

/// Apply a lifecycle event from the host.
pub fn apply_event(event: Event) {
    match event.kind {
        EventKind::Created | EventKind::Resized => set_pending_size(event.width, event.height),
        EventKind::Pause => PAUSED.store(true, Ordering::SeqCst),
        EventKind::Resume => PAUSED.store(false, Ordering::SeqCst),
        EventKind::Destroyed => STOP.store(true, Ordering::SeqCst),
    }
}

/// Ask [`run`] to stop after the current frame.
pub fn request_stop() {
    STOP.store(true, Ordering::SeqCst);
}
pub fn stop_requested() -> bool {
    STOP.load(Ordering::SeqCst)
}

pub fn is_paused() -> bool {
    PAUSED.load(Ordering::SeqCst)
}

/// How many frames [`run`] has rendered this session.
pub fn frames_rendered() -> u64 {
    FRAMES.load(Ordering::SeqCst)
}

/// Path the host asked us to record the program outcome to (may be empty).
fn result_path() -> Option<String> {
    std::env::var("RUSTY_RESULT_PATH").ok().filter(|p| !p.is_empty())
}

/// Write a one-line outcome to the result file (best-effort).
pub fn record_result(text: &str) {
    if let Some(path) = result_path() {
        let _ = std::fs::write(&path, format!("{text}\n"));
    }
}

/// Touch a heartbeat file (best-effort) so the host can detect a stalled program.
pub fn heartbeat() {
    if let Some(path) = result_path() {
        let _ = std::fs::write(format!("{path}.hb"), b"1");
    }
}

fn install_panic_hook() {
    static ONCE: Once = Once::new();
    ONCE.call_once(|| {
        let default = std::panic::take_hook();
        std::panic::set_hook(Box::new(move |info| {
            let loc = info
                .location()
                .map(|l| format!("{}:{}:{}", l.file(), l.line(), l.column()))
                .unwrap_or_else(|| "?".to_string());
            let msg = info
                .payload()
                .downcast_ref::<&str>()
                .map(|s| s.to_string())
                .or_else(|| info.payload().downcast_ref::<String>().cloned())
                .unwrap_or_else(|| "panic".to_string());
            record_result(&format!("program panicked: {msg} at {loc}"));
            default(info);
        }));
    });
}

/// Run a program entry point, catching panics so the FFI boundary never aborts the
/// process (a panic is recorded and reported instead). Returns 0 on success, 2 on panic.
pub fn guarded<F: FnOnce()>(body: F) -> i32 {
    install_panic_hook();
    match catch_unwind(AssertUnwindSafe(body)) {
        Ok(()) => 0,
        Err(_) => 2,
    }
}

/// Maximum delta time reported after a long stall/pause, in seconds.
pub(crate) const MAX_DELTA_SECONDS: f32 = 0.25;

/// A single frame handed to the user's render callback.
#[derive(Debug, Clone)]
pub struct Frame {
    pub width: u32,
    pub height: u32,
    /// Seconds elapsed since the previous frame (clamped to [MAX_DELTA_SECONDS]).
    pub dt: f32,
    /// Touch events received since the previous frame, in surface pixels.
    pub touches: Vec<TouchEvent>,
}

/// Run the graphics loop: calls `render` each frame until stopped, applying
/// resize/pause/resume/destroy events delivered by the host.
pub fn run<F: FnMut(&mut Frame)>(mut render: F) -> i32 {
    reset_run_state();
    let window = match host_window() {
        Some(w) => w,
        None => {
            eprintln!("rusty: no host window provided");
            record_result("failed: no host window");
            return 1;
        }
    };
    let mut frame = Frame {
        width: window.width,
        height: window.height,
        dt: 0.0,
        touches: Vec::new(),
    };
    heartbeat();
    let mut frames: u64 = 0;
    let mut last_frame = Instant::now();
    let mut stats = stats::GfxStats::from_env(window.width, window.height);
    while !stop_requested() {
        if let Some((w, h)) = take_pending_size() {
            frame.width = w;
            frame.height = h;
        }
        if is_paused() {
            std::thread::sleep(std::time::Duration::from_millis(16));
            last_frame = Instant::now();
            continue;
        }
        let now = Instant::now();
        frame.dt = now
            .duration_since(last_frame)
            .as_secs_f32()
            .min(MAX_DELTA_SECONDS);
        last_frame = now;
        frame.touches = take_touch_events();
        stats.begin_frame(now);
        render(&mut frame);
        stats.end_frame(now, now.elapsed());
        count_frame();
        frames += 1;
        if frames % 30 == 0 {
            heartbeat();
        }
    }
    stats.finish();
    record_result(&format!("ok frames={}", frames_rendered()));
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(feature = "wgpu")]
    #[test]
    fn wgpu_is_reexported_for_user_programs() {
        let _ = crate::wgpu::Backends::VULKAN | crate::wgpu::Backends::GL;
    }

    #[test]
    fn graphics_config_uses_current_abi_version() {
        let cfg = graphics_config(800, 600);
        assert_eq!(cfg.abi_version, RUSTY_ABI_VERSION);
        assert_eq!((cfg.width, cfg.height), (800, 600));
    }

    #[test]
    fn event_kinds_map_and_reject_unknown() {
        let pairs = [
            (RUSTY_EVENT_CREATED, EventKind::Created),
            (RUSTY_EVENT_RESIZED, EventKind::Resized),
            (RUSTY_EVENT_DESTROYED, EventKind::Destroyed),
            (RUSTY_EVENT_PAUSE, EventKind::Pause),
            (RUSTY_EVENT_RESUME, EventKind::Resume),
        ];
        for (raw, kind) in pairs {
            assert_eq!(EventKind::from_raw(raw), Some(kind));
        }
        assert_eq!(EventKind::from_raw(99), None);
    }

    #[test]
    fn decode_event_maps_fields() {
        let raw = RustyGraphicsEvent {
            kind: RUSTY_EVENT_RESIZED,
            width: 1280,
            height: 720,
            pointer_id: 0,
            x: 0.0,
            y: 0.0,
        };
        assert_eq!(
            decode_event(&raw),
            Some(Event {
                kind: EventKind::Resized,
                width: 1280,
                height: 720
            })
        );
    }

    #[test]
    fn touch_events_decode_and_queue_per_frame() {
        let _guard = STATIC_TEST_LOCK.lock().unwrap();
        clear_host_window();
        set_host_window(0x1234, 640, 480);
        let mut seen = Vec::new();
        let mut frame_no = 0u32;
        let code = run(|frame| {
            frame_no += 1;
            if frame_no == 1 {
                assert!(frame.touches.is_empty());
                apply_raw_event(&RustyGraphicsEvent {
                    kind: RUSTY_EVENT_TOUCH_DOWN,
                    width: 0,
                    height: 0,
                    pointer_id: 7,
                    x: 12.5,
                    y: 34.25,
                });
                apply_raw_event(&RustyGraphicsEvent {
                    kind: RUSTY_EVENT_TOUCH_MOVE,
                    width: 0,
                    height: 0,
                    pointer_id: 8,
                    x: 100.0,
                    y: 200.0,
                });
            } else {
                seen = frame.touches.clone();
                request_stop();
            }
        });
        assert_eq!(code, 0);
        assert_eq!(
            seen,
            vec![
                TouchEvent {
                    phase: TouchPhase::Down,
                    pointer_id: 7,
                    x: 12.5,
                    y: 34.25,
                },
                TouchEvent {
                    phase: TouchPhase::Move,
                    pointer_id: 8,
                    x: 100.0,
                    y: 200.0,
                },
            ]
        );
        clear_host_window();
    }

    static STATIC_TEST_LOCK: Mutex<()> = Mutex::new(());

    #[test]
    fn frame_delta_time_is_measured_and_clamped() {
        let _guard = STATIC_TEST_LOCK.lock().unwrap();
        clear_host_window();
        set_host_window(0x1234, 640, 480);
        let mut dts = Vec::new();
        let code = run(|frame| {
            dts.push(frame.dt);
            if dts.len() == 1 {
                std::thread::sleep(std::time::Duration::from_millis(30));
            }
            if dts.len() >= 3 {
                request_stop();
            }
        });
        assert_eq!(code, 0);
        assert!(dts.len() >= 3);
        assert!(dts[0] >= 0.0 && dts[0] <= MAX_DELTA_SECONDS);
        assert!(dts[1] >= 0.015, "expected measured delta, got {}", dts[1]);
        assert!(dts[1] <= MAX_DELTA_SECONDS);
        clear_host_window();
    }

    #[test]
    fn run_writes_fps_stats_file() {
        let _guard = STATIC_TEST_LOCK.lock().unwrap();
        clear_host_window();
        set_host_window(0x1234, 640, 480);
        let path = std::env::temp_dir().join(format!(
            "rusty-run-stats-{}-{}.json",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        let old_path = std::env::var("RUSTY_GFX_STATS_PATH").ok();
        let old_window = std::env::var("RUSTY_GFX_WINDOW_MS").ok();
        std::env::set_var("RUSTY_GFX_STATS_PATH", &path);
        std::env::set_var("RUSTY_GFX_WINDOW_MS", "500");
        let mut count = 0u32;
        let code = run(|_| {
            count += 1;
            if count >= 3 {
                request_stop();
            }
        });
        match old_path {
            Some(v) => std::env::set_var("RUSTY_GFX_STATS_PATH", v),
            None => std::env::remove_var("RUSTY_GFX_STATS_PATH"),
        }
        match old_window {
            Some(v) => std::env::set_var("RUSTY_GFX_WINDOW_MS", v),
            None => std::env::remove_var("RUSTY_GFX_WINDOW_MS"),
        }
        assert_eq!(code, 0);
        let text = std::fs::read_to_string(&path).expect("stats file written by run");
        let _ = std::fs::remove_file(&path);
        assert!(text.contains("\"frames\":3"), "stats were: {text}");
        assert!(text.contains("\"interval\""), "stats were: {text}");
        clear_host_window();
    }

    #[test]
    fn run_loops_until_stop_and_reports_frames() {
        let _guard = STATIC_TEST_LOCK.lock().unwrap();
        clear_host_window();
        set_host_window(0x1234, 640, 480);
        let mut count = 0u32;
        let code = run(|frame| {
            count += 1;
            assert!(frame.width > 0 && frame.height > 0);
            if count >= 3 {
                request_stop();
            }
        });
        assert_eq!(code, 0);
        assert_eq!(count, 3);
        assert_eq!(frames_rendered(), 3);
        clear_host_window();
    }

    #[test]
    fn run_without_window_returns_error() {
        let _guard = STATIC_TEST_LOCK.lock().unwrap();
        clear_host_window();
        let code = run(|_| {});
        assert_eq!(code, 1);
    }
}
