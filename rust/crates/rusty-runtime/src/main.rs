//! Rusty program host.
//!
//! Loads a compiled user program (an Android `cdylib`) and runs it. The host
//! inherits its parent's stdio, so the launching process (the Rusty app) captures
//! the program's stdout/stderr directly.

use std::path::PathBuf;
use std::process::ExitCode;

use clap::{Parser, Subcommand};

mod loader;

#[derive(Parser)]
#[command(name = "rusty-runtime", version, about = "Host for compiled Rusty programs.")]
struct Cli {
    #[command(subcommand)]
    command: Command,
}

#[derive(Subcommand)]
enum Command {
    /// Load a compiled program and print the ABI version it reports.
    Check {
        /// Path to the compiled program (`.so`).
        #[arg(long)]
        lib: PathBuf,
    },
    /// Load a compiled program and run its entry point.
    Run {
        /// Path to the compiled program (`.so`).
        #[arg(long)]
        lib: PathBuf,
    },
}

fn main() -> ExitCode {
    let cli = Cli::parse();
    match cli.command {
        Command::Check { lib } => match loader::load(&lib) {
            Ok(program) => {
                println!("rusty-abi {}", program.abi_version());
                ExitCode::SUCCESS
            }
            Err(error) => {
                eprintln!("error: {error}");
                ExitCode::from(2)
            }
        },
        Command::Run { lib } => match loader::load(&lib) {
            Ok(program) => ExitCode::from(program.run() as u8),
            Err(error) => {
                eprintln!("error: {error}");
                ExitCode::from(2)
            }
        },
    }
}
