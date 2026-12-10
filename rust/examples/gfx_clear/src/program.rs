fn main() {
    let code = rusty::gfx::run_wgpu(|ctx| {
        let _ = ctx.clear(0.10, 0.20, 0.45);
        if rusty::frames_rendered() >= 4 {
            rusty::request_stop();
        }
    });
    if let Ok(path) = std::env::var("RUSTY_RESULT_PATH") {
        let _ = std::fs::write(&path, format!("code={code} frames={}\n", rusty::frames_rendered()));
    }
}
