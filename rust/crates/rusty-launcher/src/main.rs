//! See `lib.rs`. `main` reads the environment, decides its mode from its own
//! file name, and re-execs the wrapped toolchain binary through `/system/bin/linker64`.

use std::os::unix::process::CommandExt;

use rusty_launcher::{build_exec_argv, library_path, mode_from_program, LaunchConfig};

fn main() {
    let mut all = std::env::args();
    let program = all.next().unwrap_or_default();
    let args: Vec<String> = all.collect();

    let cfg = match LaunchConfig::from_env(|k| std::env::var(k).ok()) {
        Ok(c) => c,
        Err(e) => {
            eprintln!("rusty-launcher: {e}");
            std::process::exit(127);
        }
    };

    let mode = mode_from_program(&program);
    let argv = build_exec_argv(&cfg, mode, &args);

    let mut command = std::process::Command::new(&argv[0]);
    command.args(&argv[1..]);
    command.env("LD_LIBRARY_PATH", library_path(&cfg));

    // `exec` only returns on failure.
    let error = command.exec();
    eprintln!("rusty-launcher: failed to exec {}: {error}", argv[0]);
    std::process::exit(127);
}
