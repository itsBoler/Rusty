fn main() {
    println!("gfx_probe: start");
    let code = rusty::run(|frame| {
        // Stop after a few frames so the lifecycle can be validated deterministically.
        let _ = (frame.width, frame.height);
        if rusty::frames_rendered() >= 4 {
            rusty::request_stop();
        }
    });
    println!("gfx_probe: end code={code} frames={}", rusty::frames_rendered());
}
