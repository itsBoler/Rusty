fn main() {
    // Render a triangle for a while (or until stopped), so a device can display it.
    let code = rusty::gfx::run_wgpu(|ctx| {
        let _ = ctx.render_triangle();
        if rusty::frames_rendered() >= 240 {
            rusty::request_stop();
        }
    });
    if let Ok(path) = std::env::var("RUSTY_RESULT_PATH") {
        let _ = std::fs::write(
            &path,
            format!("code={code} frames={}\n", rusty::frames_rendered()),
        );
    }
}
