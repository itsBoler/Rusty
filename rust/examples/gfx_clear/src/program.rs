fn main() {
    let code = rusty::gfx::run_wgpu(|ctx| {
        let _ = ctx.render_clear(rusty::wgpu::Color { r: 0.10, g: 0.20, b: 0.45, a: 1.0 });
        if rusty::frames_rendered() >= 4 {
            rusty::request_stop();
        }
    });
    if let Ok(path) = std::env::var("RUSTY_RESULT_PATH") {
        let _ = std::fs::write(&path, format!("code={code} frames={}\n", rusty::frames_rendered()));
    }
}
