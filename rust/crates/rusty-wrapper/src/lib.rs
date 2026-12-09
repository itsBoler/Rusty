//! Generated-wrapper support for Rusty user programs.
//!
//! A Rusty program is an ordinary Rust file with `fn main()`. Building it as a
//! `cdylib` requires exporting the two ABI symbols the runtime host looks for.
//! [`rusty_program!`] does that wiring in one line.
//!
//! ```ignore
//! // src/lib.rs
//! rusty_wrapper::rusty_program!("program.rs");
//! ```
//!
//! The named file is resolved relative to the file that invokes the macro and must
//! define `fn main()`.

pub use rusty_abi;

/// Export the Rusty execution ABI, wrapping the program in `$program_file`.
///
/// Expands to a private module containing `$program_file` plus the
/// `rusty_abi_version` and `rusty_entry` exports.
#[macro_export]
macro_rules! rusty_program {
    ($program_file:literal) => {
        mod rusty_user_program {
            include!($program_file);

            #[no_mangle]
            pub extern "C" fn rusty_abi_version() -> u32 {
                $crate::rusty_abi::RUSTY_ABI_VERSION
            }

            #[no_mangle]
            pub extern "C" fn rusty_entry() -> i32 {
                main();
                0
            }
        }
    };
}
