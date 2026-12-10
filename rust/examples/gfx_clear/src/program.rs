fn main() {
    println!("rusty-wgpu: starting");
    let code = rusty::gfx::run_wgpu(|ctx| {
        let _ = ctx.clear(0.10, 0.20, 0.45);
        if rusty::frames_rendered() >= 4 {
            rusty::request_stop();
        }
    });
    println!(
        "rusty-wgpu: end code={code} frames={}",
        rusty::frames_rendered()
    );
}
