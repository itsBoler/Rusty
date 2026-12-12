//! Integration tests for the `rusty-runtime` host.
//!
//! Fixtures are tiny `cdylib`s compiled directly with `rustc` (no cargo, no shared
//! target-dir lock) so the tests are hermetic and fast.

use std::io::Read;
use std::path::PathBuf;
use std::process::{Command, Output, Stdio};

const BIN: &str = env!("CARGO_BIN_EXE_rusty-runtime");

/// Compile `src` into a `cdylib` and return the path to the `.so`.
fn compile_fixture(name: &str, src: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("rusty-rt-{name}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).expect("create fixture dir");
    let src_path = dir.join("lib.rs");
    std::fs::write(&src_path, src).expect("write fixture source");
    let out = dir.join(format!("lib{name}.so"));
    let rustc = std::env::var("RUSTC").unwrap_or_else(|_| "rustc".to_string());
    let status = Command::new(rustc)
        .args(["--edition", "2021", "--crate-type", "cdylib", "-O", "-o"])
        .arg(&out)
        .arg(&src_path)
        .status()
        .expect("run rustc");
    assert!(status.success(), "fixture `{name}` failed to compile");
    out
}

fn runtime(args: &[&str]) -> Output {
    Command::new(BIN).args(args).output().expect("run runtime")
}

fn stderr_of(output: &Output) -> String {
    String::from_utf8_lossy(&output.stderr).into_owned()
}

const VALID: &str = r#"
#[no_mangle]
pub extern "C" fn rusty_abi_version() -> u32 { 1 }
#[no_mangle]
pub extern "C" fn rusty_entry() -> i32 {
    println!("Hello from Rusty!");
    println!("Result: {}", 10 + 20);
    0
}
"#;

#[test]
fn runs_fixture_and_captures_stdout() {
    let lib = compile_fixture("valid", VALID);
    let output = runtime(&["run", "--lib", lib.to_str().unwrap()]);

    assert!(output.status.success(), "expected success, got {:?}", output.status);
    let stdout = String::from_utf8_lossy(&output.stdout);
    assert!(stdout.contains("Hello from Rusty!"), "stdout was: {stdout}");
    assert!(stdout.contains("Result: 30"), "stdout was: {stdout}");
}

#[test]
fn reports_unopenable_library_without_panicking() {
    let output = runtime(&["run", "--lib", "/nonexistent/does-not-exist.so"]);

    assert_eq!(output.status.code(), Some(2));
    assert!(
        stderr_of(&output).contains("cannot open"),
        "stderr was: {}",
        stderr_of(&output)
    );
}

#[test]
fn rejects_wrong_abi_version() {
    let lib = compile_fixture(
        "wrongabi",
        r#"
#[no_mangle]
pub extern "C" fn rusty_abi_version() -> u32 { 999 }
#[no_mangle]
pub extern "C" fn rusty_entry() -> i32 { 0 }
"#,
    );
    let output = runtime(&["run", "--lib", lib.to_str().unwrap()]);

    assert_eq!(output.status.code(), Some(2));
    assert!(
        stderr_of(&output).contains("ABI version mismatch"),
        "stderr was: {}",
        stderr_of(&output)
    );
}

#[test]
fn reports_missing_entry_symbol() {
    let lib = compile_fixture(
        "noentry",
        r#"
#[no_mangle]
pub extern "C" fn rusty_abi_version() -> u32 { 1 }
"#,
    );
    let output = runtime(&["run", "--lib", lib.to_str().unwrap()]);

    assert_eq!(output.status.code(), Some(2));
    assert!(
        stderr_of(&output).contains("required symbol `rusty_entry`"),
        "stderr was: {}",
        stderr_of(&output)
    );
}

#[test]
fn propagates_nonzero_exit_and_stderr() {
    let lib = compile_fixture(
        "nonzero",
        r#"
#[no_mangle]
pub extern "C" fn rusty_abi_version() -> u32 { 1 }
#[no_mangle]
pub extern "C" fn rusty_entry() -> i32 {
    eprintln!("boom from the program");
    7
}
"#,
    );
    let output = runtime(&["run", "--lib", lib.to_str().unwrap()]);

    assert_eq!(output.status.code(), Some(7));
    assert!(
        stderr_of(&output).contains("boom from the program"),
        "stderr was: {}",
        stderr_of(&output)
    );
}

#[test]
fn does_not_deadlock_on_large_output() {
    let lib = compile_fixture(
        "big",
        r#"
#[no_mangle]
pub extern "C" fn rusty_abi_version() -> u32 { 1 }
#[no_mangle]
pub extern "C" fn rusty_entry() -> i32 {
    use std::io::Write;
    let chunk = vec![b'x'; 4096];
    let mut out = std::io::stdout();
    let mut err = std::io::stderr();
    for _ in 0..75 {
        out.write_all(&chunk).unwrap();
        err.write_all(&chunk).unwrap();
    }
    0
}
"#,
    );

    let mut child = Command::new(BIN)
        .args(["run", "--lib", lib.to_str().unwrap()])
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .expect("spawn runtime");

    // Drain both pipes concurrently so neither can fill and block the child.
    let mut stdout_pipe = child.stdout.take().unwrap();
    let mut stderr_pipe = child.stderr.take().unwrap();
    let stdout_thread = std::thread::spawn(move || {
        let mut buf = Vec::new();
        stdout_pipe.read_to_end(&mut buf).unwrap();
        buf
    });
    let stderr_thread = std::thread::spawn(move || {
        let mut buf = Vec::new();
        stderr_pipe.read_to_end(&mut buf).unwrap();
        buf
    });

    let status = child.wait().expect("wait");
    let stdout = stdout_thread.join().unwrap();
    let stderr = stderr_thread.join().unwrap();

    assert!(status.success());
    assert!(stdout.len() >= 75 * 4096, "stdout len {}", stdout.len());
    assert!(stderr.len() >= 75 * 4096, "stderr len {}", stderr.len());
}
