//! Generated-wrapper support for Rusty user programs.
//!
//! - [`rusty_program!`] wraps an ordinary `fn main()` program (terminal runner).
//! - [`rusty_graphics_program!`] additionally exports the graphics entry points
//!   the Rusty graphics host calls (`rusty_set_host_window`, `rusty_graphics_main`,
//!   `rusty_graphics_event`) for programs that use [`rusty::run`].

pub use rusty;
pub use rusty_abi;

/// Export the Rusty execution ABI, wrapping the program in `$program_file`.
///
/// The named file is resolved relative to the file that invokes the macro and must
/// define `fn main()`.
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
                $crate::rusty::guarded(|| main())
            }
        }
    };
}

/// Like [`rusty_program!`], plus the graphics entry points used by the Rusty
/// graphics host. The wrapped program should call [`rusty::run`].
#[macro_export]
macro_rules! rusty_graphics_program {
    ($program_file:literal) => {
        mod rusty_user_program {
            include!($program_file);

            #[no_mangle]
            pub extern "C" fn rusty_abi_version() -> u32 {
                $crate::rusty_abi::RUSTY_ABI_VERSION
            }

            #[no_mangle]
            pub extern "C" fn rusty_entry() -> i32 {
                $crate::rusty::guarded(|| main())
            }

            #[no_mangle]
            pub extern "C" fn rusty_set_host_window(native_window: usize, width: u32, height: u32) {
                $crate::rusty::set_host_window(native_window, width, height);
            }

            #[no_mangle]
            pub extern "C" fn rusty_graphics_main(
                _config: *const $crate::rusty_abi::RustyGraphicsConfig,
            ) -> i32 {
                $crate::rusty::guarded(|| main())
            }

            #[no_mangle]
            pub extern "C" fn rusty_graphics_event(
                event: *const $crate::rusty_abi::RustyGraphicsEvent,
            ) -> i32 {
                if !event.is_null() {
                    // SAFETY: the host guarantees a valid pointer for this call.
                    if let Some(decoded) = $crate::rusty::decode_event(unsafe { &*event }) {
                        $crate::rusty::apply_event(decoded);
                    }
                }
                0
            }
        }
    };
}
