//! Rusty SDK — the API a user program uses to run inside Rusty.
//!
//! Terminal programs are ordinary `fn main()` crates and need nothing from here.
//! Graphics programs use the host-provided Android native window (set by
//! `librusty_graphics.so` before the entry point) to render with wgpu.

pub use rusty_abi;

use std::sync::Mutex;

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

/// Called by the Rusty graphics host before invoking `rusty_graphics_main`.
pub fn set_host_window(native_window: usize, width: u32, height: u32) {
    *HOST_WINDOW.lock().expect("host window lock") = Some(HostWindow {
        native_window,
        width,
        height,
    });
}

/// Clear the host window (e.g. on surface destruction).
pub fn clear_host_window() {
    *HOST_WINDOW.lock().expect("host window lock") = None;
}

/// The host window, if one has been provided.
pub fn host_window() -> Option<HostWindow> {
    *HOST_WINDOW.lock().expect("host window lock")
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

    #[test]
    fn host_window_set_and_clear() {
        clear_host_window();
        assert!(host_window().is_none());
        set_host_window(0x1234, 10, 20);
        let window = host_window().expect("set");
        assert_eq!((window.native_window, window.width, window.height), (0x1234, 10, 20));
        clear_host_window();
        assert!(host_window().is_none());
    }
}
