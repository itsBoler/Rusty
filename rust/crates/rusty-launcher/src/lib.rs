//! Wrapper launcher logic (pure, unit-testable).
//!
//! Two executables are shipped in `nativeLibraryDir` (directly executable there):
//! `librusty_rustc.so` and `librusty_linker.so`. They run an on-device toolchain
//! binary from `filesDir` (which is *not* directly executable) by re-executing it
//! through the system linker: `/system/bin/linker64 <tool> <args...>`.
//!
//! `cargo` is pointed at the rustc launcher via `RUSTC`, and `rustc` at the linker
//! launcher via `-C linker=`, so no child process is ever `exec`ed from `filesDir`.

use std::path::PathBuf;

/// The Android system dynamic linker, permitted to run `filesDir` binaries.
pub const LINKER64: &str = "/system/bin/linker64";

/// Which toolchain binary the launcher wraps, derived from its own file name.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Mode {
    /// Wraps `<prefix>/bin/rustc`; injects `--sysroot` unless already present.
    Rustc,
    /// Wraps `<prefix>/bin/clang`; injects `--target`, NDK `--sysroot`, and lld.
    Linker,
}

/// Detect the mode from the launcher's program path (`librusty_linker.so` → linker).
pub fn mode_from_program(program: &str) -> Mode {
    if program.contains("linker") {
        Mode::Linker
    } else {
        Mode::Rustc
    }
}

/// Environment the launcher reads.
#[derive(Debug, Clone)]
pub struct LaunchConfig {
    /// Installed toolchain prefix (contains `bin/`, `lib/`, `lib/rustlib/`).
    pub prefix: PathBuf,
    /// clang target with API level, e.g. `aarch64-linux-android31`.
    pub clang_target: String,
    /// NDK sysroot (contains `usr/lib`, `usr/include`).
    pub ndk_sysroot: PathBuf,
    /// Path to `ld.lld` in `nativeLibraryDir`.
    pub lld: PathBuf,
}

impl LaunchConfig {
    pub fn from_env(get: impl Fn(&str) -> Option<String>) -> Result<Self, String> {
        let need = |k: &str| get(k).ok_or_else(|| format!("missing environment variable {k}"));
        Ok(LaunchConfig {
            prefix: PathBuf::from(need("RUSTY_TOOLCHAIN_PREFIX")?),
            clang_target: need("RUSTY_CLANG_TARGET")?,
            ndk_sysroot: PathBuf::from(need("RUSTY_NDK_SYSROOT")?),
            lld: PathBuf::from(need("RUSTY_LLD_PATH")?),
        })
    }
}

/// Build the full `execve` argv: `["/system/bin/linker64", <tool>, <injected...>, <args...>]`.
pub fn build_exec_argv(cfg: &LaunchConfig, mode: Mode, args: &[String]) -> Vec<String> {
    let mut argv = vec![LINKER64.to_string()];

    match mode {
        Mode::Rustc => {
            argv.push(cfg.prefix.join("bin/rustc").to_string_lossy().into_owned());
            if !args.iter().any(|a| a.starts_with("--sysroot")) {
                argv.push(format!("--sysroot={}", cfg.prefix.display()));
            }
        }
        Mode::Linker => {
            argv.push(cfg.prefix.join("bin/clang").to_string_lossy().into_owned());
            argv.push(format!("--target={}", cfg.clang_target));
            argv.push(format!("--sysroot={}", cfg.ndk_sysroot.display()));
            argv.push(format!("-fuse-ld={}", cfg.lld.display()));
        }
    }

    argv.extend(args.iter().cloned());
    argv
}

/// `LD_LIBRARY_PATH` needed so dynamically-linked toolchain binaries find their libs.
pub fn library_path(cfg: &LaunchConfig) -> String {
    format!(
        "{prefix}/lib:{sysroot}/usr/lib",
        prefix = cfg.prefix.display(),
        sysroot = cfg.ndk_sysroot.display(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cfg() -> LaunchConfig {
        LaunchConfig {
            prefix: PathBuf::from("/data/user/0/org.rusty.app/files/rusty/toolchain/1.100.1/x86_64"),
            clang_target: "x86_64-linux-android31".into(),
            ndk_sysroot: PathBuf::from("/data/user/0/org.rusty.app/files/rusty/toolchain/1.100.1/x86_64/sysroot"),
            lld: PathBuf::from("/data/app/org.rusty.app/lib/x86_64/liblld.so"),
        }
    }

    #[test]
    fn rustc_mode_prepends_linker_and_sysroot() {
        let argv = build_exec_argv(&cfg(), Mode::Rustc, &["--version".into()]);
        assert_eq!(argv[0], "/system/bin/linker64");
        assert!(argv[1].ends_with("/bin/rustc"));
        assert!(argv.iter().any(|a| a.starts_with("--sysroot=")));
        assert_eq!(argv.last().unwrap(), "--version");
    }

    #[test]
    fn rustc_mode_respects_existing_sysroot() {
        let argv = build_exec_argv(&cfg(), Mode::Rustc, &["--sysroot=/custom".into()]);
        assert_eq!(argv.iter().filter(|a| a.starts_with("--sysroot")).count(), 1);
        assert!(argv.contains(&"--sysroot=/custom".to_string()));
    }

    #[test]
    fn linker_mode_adds_target_sysroot_and_lld() {
        let argv = build_exec_argv(&cfg(), Mode::Linker, &["-o".into(), "out".into()]);
        assert!(argv[1].ends_with("/bin/clang"));
        assert!(argv.contains(&"--target=x86_64-linux-android31".to_string()));
        assert!(argv.contains(&"-fuse-ld=/data/app/org.rusty.app/lib/x86_64/liblld.so".to_string()));
        assert!(argv.iter().any(|a| a.starts_with("--sysroot=")));
        assert_eq!(&argv[argv.len() - 2..], &["-o".to_string(), "out".to_string()]);
    }

    #[test]
    fn mode_detection() {
        assert_eq!(mode_from_program("/x/librusty_linker.so"), Mode::Linker);
        assert_eq!(mode_from_program("/x/librusty_rustc.so"), Mode::Rustc);
        assert_eq!(mode_from_program("rusty-rustc"), Mode::Rustc);
    }
}
