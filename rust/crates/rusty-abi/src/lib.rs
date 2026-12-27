//! Stable execution ABI shared between the Rusty runtime and compiled user programs.
//!
//! A user program is compiled to an Android `cdylib`. The runtime host `dlopen`s it
//! and resolves a small set of symbols. This crate defines those symbols, the
//! version they speak, and the `#[repr(C)]` structures passed across the boundary.
//!
//! Any change to a struct layout or symbol signature requires incrementing
//! [`RUSTY_ABI_VERSION`]; the host refuses to run a library that reports a
//! different version.
#![allow(non_camel_case_types)]

/// Version of the Rusty execution ABI implemented by this crate.
pub const RUSTY_ABI_VERSION: u32 = 2;

/// Symbol the host resolves to read the library's ABI version.
pub const SYMBOL_ABI_VERSION: &str = "rusty_abi_version";
/// Symbol the host resolves to run a terminal program.
pub const SYMBOL_ENTRY: &str = "rusty_entry";
/// Symbol the host resolves to provide a graphics program its native window.
pub const SYMBOL_SET_HOST_WINDOW: &str = "rusty_set_host_window";
/// Symbol the host resolves to start a graphics program.
pub const SYMBOL_GRAPHICS_MAIN: &str = "rusty_graphics_main";
/// Symbol the host resolves to deliver a lifecycle event to a graphics program.
pub const SYMBOL_GRAPHICS_EVENT: &str = "rusty_graphics_event";

/// Graphics event: the surface was created.
pub const RUSTY_EVENT_CREATED: u32 = 0;
/// Graphics event: the surface was resized.
pub const RUSTY_EVENT_RESIZED: u32 = 1;
/// Graphics event: the surface was destroyed.
pub const RUSTY_EVENT_DESTROYED: u32 = 2;
/// Graphics event: the app was paused.
pub const RUSTY_EVENT_PAUSE: u32 = 3;
/// Graphics event: the app was resumed.
pub const RUSTY_EVENT_RESUME: u32 = 4;
/// Touch event: a finger went down.
pub const RUSTY_EVENT_TOUCH_DOWN: u32 = 5;
/// Touch event: a finger moved.
pub const RUSTY_EVENT_TOUCH_MOVE: u32 = 6;
/// Touch event: a finger went up.
pub const RUSTY_EVENT_TOUCH_UP: u32 = 7;
/// Touch event: the gesture was cancelled.
pub const RUSTY_EVENT_TOUCH_CANCEL: u32 = 8;

/// Configuration passed to [`RustyGraphicsMainFn`] when a graphics program starts.
#[repr(C)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RustyGraphicsConfig {
    /// Must equal [`RUSTY_ABI_VERSION`].
    pub abi_version: u32,
    /// Initial surface width in physical pixels.
    pub width: u32,
    /// Initial surface height in physical pixels.
    pub height: u32,
}

/// A lifecycle or touch event delivered to [`RustyGraphicsEventFn`].
#[repr(C)]
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct RustyGraphicsEvent {
    /// One of the `RUSTY_EVENT_*` constants.
    pub kind: u32,
    /// Surface width for resize events, otherwise zero.
    pub width: u32,
    /// Surface height for resize events, otherwise zero.
    pub height: u32,
    /// Touch pointer id for touch events, otherwise zero.
    pub pointer_id: u32,
    /// Touch X in surface pixels for touch events, otherwise zero.
    pub x: f32,
    /// Touch Y in surface pixels for touch events, otherwise zero.
    pub y: f32,
}

/// Signature of the `rusty_abi_version` export.
pub type RustyAbiVersionFn = unsafe extern "C" fn() -> u32;
/// Signature of the `rusty_entry` export (terminal programs).
pub type RustyEntryFn = unsafe extern "C" fn() -> i32;
/// Signature of the `rusty_graphics_main` export (graphics programs).
pub type RustyGraphicsMainFn = unsafe extern "C" fn(*const RustyGraphicsConfig) -> i32;
/// Signature of the `rusty_graphics_event` export (graphics lifecycle).
pub type RustyGraphicsEventFn = unsafe extern "C" fn(*const RustyGraphicsEvent) -> i32;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn abi_version_is_two() {
        assert_eq!(RUSTY_ABI_VERSION, 2);
    }

    #[test]
    fn structs_are_ffi_stable() {
        assert_eq!(core::mem::size_of::<RustyGraphicsConfig>(), 12);
        assert_eq!(core::mem::size_of::<RustyGraphicsEvent>(), 24);
    }

    #[test]
    fn event_kinds_are_distinct() {
        let kinds = [
            RUSTY_EVENT_CREATED,
            RUSTY_EVENT_RESIZED,
            RUSTY_EVENT_DESTROYED,
            RUSTY_EVENT_PAUSE,
            RUSTY_EVENT_RESUME,
            RUSTY_EVENT_TOUCH_DOWN,
            RUSTY_EVENT_TOUCH_MOVE,
            RUSTY_EVENT_TOUCH_UP,
            RUSTY_EVENT_TOUCH_CANCEL,
        ];
        for (i, a) in kinds.iter().enumerate() {
            for b in &kinds[i + 1..] {
                assert_ne!(a, b);
            }
        }
    }
}
