//! Drives a compiled Rusty graphics program (`gfx_probe`) end-to-end on the host,
//! validating the graphics ABI and lifecycle handlers without Android.

use std::path::PathBuf;

use rusty_abi::{
    RustyGraphicsEvent, RUSTY_ABI_VERSION, RUSTY_EVENT_CREATED, RUSTY_EVENT_DESTROYED,
    RUSTY_EVENT_PAUSE, RUSTY_EVENT_RESIZED, RUSTY_EVENT_RESUME, RUSTY_EVENT_TOUCH_CANCEL,
    RUSTY_EVENT_TOUCH_DOWN, RUSTY_EVENT_TOUCH_MOVE, RUSTY_EVENT_TOUCH_UP,
};
use rusty_graphics_host::GraphicsProgram;

/// Locate the `gfx_probe` cdylib (CI builds it first; env override supported).
fn probe_path() -> Option<PathBuf> {
    if let Ok(value) = std::env::var("GFX_PROBE_LIB") {
        let path = PathBuf::from(value);
        if path.exists() {
            return Some(path);
        }
    }
    let base = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../target");
    for profile in ["debug", "release"] {
        let path = base.join(profile).join("libgfx_probe.so");
        if path.exists() {
            return Some(path);
        }
    }
    None
}

#[test]
fn loads_and_drives_graphics_program() {
    let Some(path) = probe_path() else {
        eprintln!("gfx_probe cdylib not built (run `cargo build -p gfx_probe`); skipping");
        return;
    };

    let program = GraphicsProgram::load(&path).expect("load graphics program");
    assert_eq!(program.abi_version(), RUSTY_ABI_VERSION);

    // Hand it a window; the program runs its loop and self-stops after a few frames.
    program.set_host_window(0x1234_5678, 320, 240);
    assert_eq!(program.main(320, 240), 0);

    // Every lifecycle event is accepted without crashing.
    for kind in [
        RUSTY_EVENT_CREATED,
        RUSTY_EVENT_RESIZED,
        RUSTY_EVENT_PAUSE,
        RUSTY_EVENT_RESUME,
        RUSTY_EVENT_DESTROYED,
    ] {
        let event = RustyGraphicsEvent {
            kind,
            width: 100,
            height: 50,
            pointer_id: 0,
            x: 0.0,
            y: 0.0,
        };
        assert_eq!(program.event(event), 0);
    }
    for kind in [
        RUSTY_EVENT_TOUCH_DOWN,
        RUSTY_EVENT_TOUCH_MOVE,
        RUSTY_EVENT_TOUCH_UP,
        RUSTY_EVENT_TOUCH_CANCEL,
    ] {
        let event = RustyGraphicsEvent {
            kind,
            width: 0,
            height: 0,
            pointer_id: 3,
            x: 12.0,
            y: 34.0,
        };
        assert_eq!(program.event(event), 0);
    }
}

#[test]
fn rejects_non_graphics_program() {
    // The `hello` terminal sample has no graphics symbols; loading it must fail
    // clearly rather than panic.
    let base = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../target");
    let hello = base.join("debug").join("libhello.so");
    if !hello.exists() {
        eprintln!("libhello.so not built; skipping");
        return;
    }
    assert!(GraphicsProgram::load(&hello).is_err());
}
