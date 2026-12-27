//! Loading of compiled Rusty programs via `dlopen`.

use std::fmt;
use std::path::{Path, PathBuf};

use rusty_abi::{
    RustyAbiVersionFn, RustyEntryFn, RUSTY_ABI_VERSION, SYMBOL_ABI_VERSION, SYMBOL_ENTRY,
};

/// Reason a compiled program could not be loaded.
#[derive(Debug)]
pub enum LoadError {
    /// The library file could not be opened or mapped.
    Open {
        path: PathBuf,
        source: libloading::Error,
    },
    /// A required ABI symbol was absent.
    MissingSymbol {
        symbol: &'static str,
        source: libloading::Error,
    },
    /// The library speaks a different ABI version than this runtime.
    AbiMismatch { found: u32, expected: u32 },
}

impl fmt::Display for LoadError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            LoadError::Open { path, source } => {
                write!(f, "cannot open library {}: {source}", path.display())
            }
            LoadError::MissingSymbol { symbol, source } => {
                write!(f, "required symbol `{symbol}` not found: {source}")
            }
            LoadError::AbiMismatch { found, expected } => write!(
                f,
                "ABI version mismatch: library reports {found}, runtime expects {expected}; rebuild the program (Run again) to update its ABI"
            ),
        }
    }
}

impl std::error::Error for LoadError {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        match self {
            LoadError::Open { source, .. } | LoadError::MissingSymbol { source, .. } => {
                Some(source)
            }
            LoadError::AbiMismatch { .. } => None,
        }
    }
}

/// A successfully loaded program, ready to run.
pub struct LoadedProgram {
    entry: RustyEntryFn,
    abi_version: u32,
    // Kept alive so the library stays mapped while `entry` is valid.
    _lib: libloading::Library,
}

impl LoadedProgram {
    /// The ABI version the loaded library reported.
    pub fn abi_version(&self) -> u32 {
        self.abi_version
    }

    /// Run the program's entry point and return its exit code.
    pub fn run(&self) -> i32 {
        // SAFETY: `entry` was resolved from this library and the library is alive.
        unsafe { (self.entry)() }
    }
}

/// dlsym requires a NUL-terminated name.
fn symbol_bytes(name: &str) -> Vec<u8> {
    let mut bytes = name.as_bytes().to_vec();
    bytes.push(0);
    bytes
}

/// Load the compiled program at `path`, verifying its ABI version.
pub fn load(path: &Path) -> Result<LoadedProgram, LoadError> {
    // SAFETY: running user code is inherently unsafe; the user accepts this.
    let lib = unsafe { libloading::Library::new(path) }.map_err(|source| LoadError::Open {
        path: path.to_path_buf(),
        source,
    })?;

    let abi_version = {
        // SAFETY: symbol signature is fixed by the Rusty ABI contract.
        let symbol = unsafe {
            lib.get::<RustyAbiVersionFn>(&symbol_bytes(SYMBOL_ABI_VERSION))
        }
        .map_err(|source| LoadError::MissingSymbol {
            symbol: SYMBOL_ABI_VERSION,
            source,
        })?;
        unsafe { symbol() }
    };

    if abi_version != RUSTY_ABI_VERSION {
        return Err(LoadError::AbiMismatch {
            found: abi_version,
            expected: RUSTY_ABI_VERSION,
        });
    }

    let entry: RustyEntryFn = {
        // SAFETY: symbol signature is fixed by the Rusty ABI contract.
        let symbol =
            unsafe { lib.get::<RustyEntryFn>(&symbol_bytes(SYMBOL_ENTRY)) }.map_err(|source| {
                LoadError::MissingSymbol {
                    symbol: SYMBOL_ENTRY,
                    source,
                }
            })?;
        *symbol
    };

    Ok(LoadedProgram {
        entry,
        abi_version,
        _lib: lib,
    })
}
