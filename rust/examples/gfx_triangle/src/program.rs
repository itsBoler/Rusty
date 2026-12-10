fn main() {
    // Runs until Stop (or the activity is destroyed) — an animated triangle.
    let code = rusty::gfx::run_wgpu(|ctx| {
        let _ = ctx.render_triangle();
        std::thread::sleep(std::time::Duration::from_millis(16));
    });
    if let Ok(path) = std::env::var("RUSTY_RESULT_PATH") {
        let _ = std::fs::write(
            &path,
            format!("code={code} frames={}\n", rusty::frames_rendered()),
        );
    }
}
