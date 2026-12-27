//! Host-side loading and driving of a compiled Rusty **graphics** program (`cdylib`).
//!
//! This is the same code the Android JNI layer (`librusty_graphics.so`) will use; it
//! is also exercised on the host in integration tests. It `dlopen`s the program,
//! verifies the ABI, hands it the native window, calls its graphics entry point, and
//! forwards lifecycle events.

use std::fmt;
use std::path::{Path, PathBuf};

use libloading::Library;
use rusty_abi::{
    RustyGraphicsConfig, RustyGraphicsEvent, RUSTY_ABI_VERSION, SYMBOL_ABI_VERSION,
    SYMBOL_GRAPHICS_EVENT, SYMBOL_GRAPHICS_MAIN, SYMBOL_SET_HOST_WINDOW,
};

type AbiVersionFn = unsafe extern "C" fn() -> u32;
type SetHostWindowFn = unsafe extern "C" fn(usize, u32, u32);
type GraphicsMainFn = unsafe extern "C" fn(*const RustyGraphicsConfig) -> i32;
type GraphicsEventFn = unsafe extern "C" fn(*const RustyGraphicsEvent) -> i32;

/// Reason a graphics program could not be loaded.
#[derive(Debug)]
pub enum GraphicsLoadError {
    Open {
        path: PathBuf,
        source: libloading::Error,
    },
    MissingSymbol {
        symbol: &'static str,
        source: libloading::Error,
    },
    AbiMismatch {
        found: u32,
        expected: u32,
    },
}

impl fmt::Display for GraphicsLoadError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            GraphicsLoadError::Open { path, source } => {
                write!(f, "cannot open graphics program {}: {source}", path.display())
            }
            GraphicsLoadError::MissingSymbol { symbol, source } => {
                write!(f, "required graphics symbol `{symbol}` not found: {source}")
            }
            GraphicsLoadError::AbiMismatch { found, expected } => write!(
                f,
                "graphics ABI mismatch: program reports {found}, host expects {expected}; rebuild the program (Run again) to update its ABI"
            ),
        }
    }
}

impl std::error::Error for GraphicsLoadError {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        match self {
            GraphicsLoadError::Open { source, .. }
            | GraphicsLoadError::MissingSymbol { source, .. } => Some(source),
            GraphicsLoadError::AbiMismatch { .. } => None,
        }
    }
}

fn symbol_bytes(name: &str) -> Vec<u8> {
    let mut bytes = name.as_bytes().to_vec();
    bytes.push(0);
    bytes
}

/// A loaded graphics program, ready to run.
pub struct GraphicsProgram {
    _lib: Library,
    abi_version: u32,
    set_host_window: Option<SetHostWindowFn>,
    main: GraphicsMainFn,
    event: GraphicsEventFn,
}

impl GraphicsProgram {
    /// Load the program at `path` (an Android `cdylib`), verifying its ABI version.
    pub fn load(path: &Path) -> Result<Self, GraphicsLoadError> {
        // SAFETY: running user code is inherently unsafe; the user accepts this.
        let lib = unsafe { Library::new(path) }.map_err(|source| GraphicsLoadError::Open {
            path: path.to_path_buf(),
            source,
        })?;

        let abi_version = {
            let symbol = unsafe { lib.get::<AbiVersionFn>(&symbol_bytes(SYMBOL_ABI_VERSION)) }
                .map_err(|source| GraphicsLoadError::MissingSymbol {
                    symbol: SYMBOL_ABI_VERSION,
                    source,
                })?;
            unsafe { symbol() }
        };
        if abi_version != RUSTY_ABI_VERSION {
            return Err(GraphicsLoadError::AbiMismatch {
                found: abi_version,
                expected: RUSTY_ABI_VERSION,
            });
        }

        let main: GraphicsMainFn = {
            let symbol = unsafe { lib.get::<GraphicsMainFn>(&symbol_bytes(SYMBOL_GRAPHICS_MAIN)) }
                .map_err(|source| GraphicsLoadError::MissingSymbol {
                    symbol: SYMBOL_GRAPHICS_MAIN,
                    source,
                })?;
            *symbol
        };
        let event: GraphicsEventFn = {
            let symbol = unsafe { lib.get::<GraphicsEventFn>(&symbol_bytes(SYMBOL_GRAPHICS_EVENT)) }
                .map_err(|source| GraphicsLoadError::MissingSymbol {
                    symbol: SYMBOL_GRAPHICS_EVENT,
                    source,
                })?;
            *symbol
        };
        // Optional: only graphics programs export it.
        let set_host_window = unsafe {
            lib.get::<SetHostWindowFn>(&symbol_bytes(SYMBOL_SET_HOST_WINDOW))
        }
        .ok()
        .map(|symbol| *symbol);

        Ok(Self {
            _lib: lib,
            abi_version,
            set_host_window,
            main,
            event,
        })
    }

    pub fn abi_version(&self) -> u32 {
        self.abi_version
    }

    /// Hand the program its native window before calling [`GraphicsProgram::main`].
    pub fn set_host_window(&self, native_window: usize, width: u32, height: u32) {
        if let Some(func) = self.set_host_window {
            // SAFETY: signature fixed by the Rusty graphics ABI.
            unsafe { func(native_window, width, height) }
        }
    }

    /// Run the program's graphics entry point (blocks until it stops).
    pub fn main(&self, width: u32, height: u32) -> i32 {
        let config = RustyGraphicsConfig {
            abi_version: RUSTY_ABI_VERSION,
            width,
            height,
        };
        // SAFETY: signature fixed by the Rusty graphics ABI.
        unsafe { (self.main)(&config) }
    }

    /// Deliver a lifecycle event to the running program.
    pub fn event(&self, event: RustyGraphicsEvent) -> i32 {
        // SAFETY: signature fixed by the Rusty graphics ABI.
        unsafe { (self.event)(&event) }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn abi_mismatch_message_explains_rebuild() {
        let message = GraphicsLoadError::AbiMismatch { found: 1, expected: 2 }.to_string();
        assert!(message.contains("ABI mismatch"), "{message}");
        assert!(message.contains("reports 1"), "{message}");
        assert!(message.contains("expects 2"), "{message}");
        assert!(message.contains("rebuild"), "{message}");
    }
}
