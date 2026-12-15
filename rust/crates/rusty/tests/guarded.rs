//! Integration tests for the panic guard (run in their own process so the process-global
//! panic hook and `RUSTY_RESULT_PATH` env do not race the unit tests).

#[test]
fn guarded_returns_zero_on_success() {
    assert_eq!(rusty::guarded(|| {}), 0);
}

#[test]
fn guarded_catches_panic_and_records_location() {
    let path = std::env::temp_dir().join(format!("rusty-guarded-{}.txt", std::process::id()));
    let _ = std::fs::remove_file(&path);
    std::env::set_var("RUSTY_RESULT_PATH", &path);

    let code = rusty::guarded(|| panic!("boom"));

    std::env::remove_var("RUSTY_RESULT_PATH");
    assert_eq!(code, 2);
    let text = std::fs::read_to_string(&path).expect("result file written");
    assert!(text.contains("program panicked: boom"), "got: {text}");
    assert!(text.contains(" at "), "location missing: {text}");
    let _ = std::fs::remove_file(&path);
}