//! Wrapper launcher logic (pure, unit-testable).
//!
//! Three executables ship in `nativeLibraryDir` (directly executable there):
//! `librusty_rustc.so`, `librusty_linker.so`, `librusty_lld.so`. They run an
//! on-device toolchain binary from `filesDir` (which is *not* directly executable)
//! by re-executing it through the system linker: `/system/bin/linker64 <tool> …`.
//!
//! `rustc` (via the rustc wrapper) spawns the linker wrapper, which runs
//! `clang --ld-path=<lld wrapper>`; the lld wrapper runs `ld.lld -flavor gnu`.
//! Because clang runs via the system linker, its own resource-dir detection is
//! unreliable, so we pass `--resource-dir` explicitly plus the sysroot `-L`.

use std::path::PathBuf;

/// The Android system dynamic linker, permitted to run `filesDir` binaries.
pub const LINKER64: &str = "/system/bin/linker64";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Mode {
    Rustc,
    Cargo,
    Linker,
    Lld,
}

pub fn mode_from_program(program: &str) -> Mode {
    if program.contains("lld") {
        Mode::Lld
    } else if program.contains("linker") {
        Mode::Linker
    } else if program.contains("cargo") {
        Mode::Cargo
    } else {
        Mode::Rustc
    }
}

#[derive(Debug, Clone)]
pub struct LaunchConfig {
    pub prefix: PathBuf,
    /// clang target with API level, e.g. `x86_64-linux-android31`.
    pub clang_target: String,
    /// Rust target triple without API level, e.g. `x86_64-linux-android`.
    pub target_triple: String,
    pub ndk_sysroot: PathBuf,
    pub lld: PathBuf,
    /// `<prefix>/lib/clang/<version>`; passed to clang explicitly.
    pub clang_resource_dir: Option<PathBuf>,
}

impl LaunchConfig {
    pub fn from_env(get: impl Fn(&str) -> Option<String>) -> Result<Self, String> {
        let need = |k: &str| get(k).ok_or_else(|| format!("missing environment variable {k}"));
        Ok(LaunchConfig {
            prefix: PathBuf::from(need("RUSTY_TOOLCHAIN_PREFIX")?),
            clang_target: need("RUSTY_CLANG_TARGET")?,
            target_triple: get("RUSTY_TARGET_TRIPLE")
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| "x86_64-linux-android".to_string()),
            ndk_sysroot: PathBuf::from(need("RUSTY_NDK_SYSROOT")?),
            lld: PathBuf::from(need("RUSTY_LLD_PATH")?),
            clang_resource_dir: get("RUSTY_CLANG_RESOURCE_DIR")
                .filter(|s| !s.is_empty())
                .map(PathBuf::from),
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
        Mode::Cargo => {
            argv.push(cfg.prefix.join("bin/cargo").to_string_lossy().into_owned());
        }
        Mode::Linker => {
            argv.push(cfg.prefix.join("bin/clang").to_string_lossy().into_owned());
            argv.push(format!("--target={}", cfg.clang_target));
            argv.push(format!("--sysroot={}", cfg.ndk_sysroot.display()));
            argv.push(format!("--ld-path={}", cfg.lld.display()));
            if let Some(res) = &cfg.clang_resource_dir {
                argv.push(format!("-resource-dir={}", res.display()));
            }
            argv.push(format!(
                "-L{}/usr/lib/{}",
                cfg.ndk_sysroot.display(),
                cfg.target_triple
            ));
            // Termux's ndk-sysroot places libunwind.a, crt objects and libc stubs
            // directly under <prefix>/lib (no usr/lib/<triple> level).
            argv.push(format!("-B{}/lib", cfg.prefix.display()));
            argv.push(format!("-L{}/lib", cfg.prefix.display()));
        }
        Mode::Lld => {
            argv.push(cfg.prefix.join("bin/ld.lld").to_string_lossy().into_owned());
            argv.push("-flavor".to_string());
            argv.push("gnu".to_string());
        }
    }

    argv.extend(args.iter().cloned());
    argv
}

/// Path of the sibling `cargo` alias next to this wrapper. Child processes such as
/// `proc-macro-crate` spawn `$CARGO` directly; cargo sets that variable to the toolchain
/// binary (not directly executable on Android), so the rustc wrapper points it at this
/// launcher copy instead.
pub fn cargo_wrapper_path(program: &str) -> Option<PathBuf> {
    let parent = std::path::Path::new(program).parent()?;
    if parent.as_os_str().is_empty() {
        return None;
    }
    Some(parent.join("cargo"))
}

pub fn library_path(cfg: &LaunchConfig) -> String {
    format!(
        "{prefix}/lib:{sysroot}/usr/lib:{sysroot}/usr/lib/{triple}",
        prefix = cfg.prefix.display(),
        sysroot = cfg.ndk_sysroot.display(),
        triple = cfg.target_triple,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cfg() -> LaunchConfig {
        LaunchConfig {
            prefix: PathBuf::from("/data/user/0/org.rusty.app/files/rusty/toolchain/1.100.1/x86_64"),
            clang_target: "x86_64-linux-android31".into(),
            target_triple: "x86_64-linux-android".into(),
            ndk_sysroot: PathBuf::from("/prefix/sysroot"),
            lld: PathBuf::from("/data/app/lib/x86_64/librusty_lld.so"),
            clang_resource_dir: Some(PathBuf::from("/prefix/lib/clang/21")),
        }
    }

    #[test]
    fn rustc_mode_prepends_linker_and_sysroot() {
        let argv = build_exec_argv(&cfg(), Mode::Rustc, &["--version".into()]);
        assert_eq!(argv[0], "/system/bin/linker64");
        assert!(argv[1].ends_with("/bin/rustc"));
        assert!(argv.iter().any(|a| a.starts_with("--sysroot=")));
    }

    #[test]
    fn linker_mode_sets_resource_dir_sysroot_and_lld() {
        let argv = build_exec_argv(&cfg(), Mode::Linker, &["-o".into(), "out".into()]);
        assert!(argv[1].ends_with("/bin/clang"));
        assert!(argv.contains(&"-resource-dir=/prefix/lib/clang/21".to_string()));
        assert!(argv.contains(&"-L/prefix/sysroot/usr/lib/x86_64-linux-android".to_string()));
        let prefix = "/data/user/0/org.rusty.app/files/rusty/toolchain/1.100.1/x86_64";
        assert!(argv.contains(&format!("-B{prefix}/lib")));
        assert!(argv.contains(&format!("-L{prefix}/lib")));
        assert!(argv.contains(&"--ld-path=/data/app/lib/x86_64/librusty_lld.so".to_string()));
    }

    #[test]
    fn lld_mode_injects_flavor_first() {
        let argv = build_exec_argv(&cfg(), Mode::Lld, &["--gc-sections".into()]);
        assert!(argv[1].ends_with("/bin/ld.lld"));
        assert_eq!(&argv[2..4], &["-flavor".to_string(), "gnu".to_string()]);
    }

    #[test]
    fn cargo_mode_runs_prefix_cargo_without_sysroot_injection() {
        let argv = build_exec_argv(&cfg(), Mode::Cargo, &["metadata".into(), "--format-version".into(), "1".into()]);
        assert_eq!(argv[0], "/system/bin/linker64");
        assert!(argv[1].ends_with("/bin/cargo"));
        assert!(!argv.iter().any(|a| a.starts_with("--sysroot=")));
        assert_eq!(&argv[2..], &["metadata".to_string(), "--format-version".to_string(), "1".to_string()]);
        assert_eq!(mode_from_program("/data/rusty/bin/cargo"), Mode::Cargo);
    }

    #[test]
    fn rustc_wrapper_exposes_sibling_cargo_alias() {
        assert_eq!(
            cargo_wrapper_path("/data/app/bin/librusty_rustc.so"),
            Some(PathBuf::from("/data/app/bin/cargo")),
        );
        assert_eq!(cargo_wrapper_path("librusty_rustc.so"), None);
    }

    #[test]
    fn mode_detection() {
        assert_eq!(mode_from_program("/x/librusty_lld.so"), Mode::Lld);
        assert_eq!(mode_from_program("/x/librusty_linker.so"), Mode::Linker);
        assert_eq!(mode_from_program("/x/librusty_rustc.so"), Mode::Rustc);
        assert_eq!(mode_from_program("/data/rusty/bin/rustc"), Mode::Rustc);
    }
}