//! Rusty SDK — the API a user program uses to run inside Rusty.
//!
//! Terminal programs are ordinary `fn main()` crates and need nothing from here.
//! Graphics programs use the host-provided Android native window (set by
//! `librusty_graphics.so` via the `rusty_set_host_window` export) to render with
//! wgpu (added in a later step).

pub use rusty_abi;

#[cfg(feature = "wgpu")]
pub mod gfx;

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Mutex, Once};

use rusty_abi::{
    RustyGraphicsConfig, RustyGraphicsEvent, RUSTY_ABI_VERSION, RUSTY_EVENT_CREATED,
    RUSTY_EVENT_DESTROYED, RUSTY_EVENT_PAUSE, RUSTY_EVENT_RESIZED, RUSTY_EVENT_RESUME,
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

/// Decode a raw [`RustyGraphicsEvent`] from the host.
pub fn decode_event(event: &RustyGraphicsEvent) -> Option<Event> {
    EventKind::from_raw(event.kind).map(|kind| Event {
        kind,
        width: event.width,
        height: event.height,
    })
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

/// A single frame handed to the user's render callback.
#[derive(Debug, Clone, Copy)]
pub struct Frame {
    pub width: u32,
    pub height: u32,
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
    };
    heartbeat();
    let mut frames: u64 = 0;
    while !stop_requested() {
        if let Some((w, h)) = take_pending_size() {
            frame.width = w;
            frame.height = h;
        }
        if is_paused() {
            std::thread::sleep(std::time::Duration::from_millis(16));
            continue;
        }
        render(&mut frame);
        count_frame();
        frames += 1;
        if frames % 30 == 0 {
            heartbeat();
        }
    }
    record_result(&format!("ok frames={}", frames_rendered()));
    0
}

#[cfg(test)]
mod tests {
    use super::*;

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

    static STATIC_TEST_LOCK: Mutex<()> = Mutex::new(());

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
