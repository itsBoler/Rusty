fn phase_name(phase: rusty::TouchPhase) -> &'static str {
    match phase {
        rusty::TouchPhase::Down => "down",
        rusty::TouchPhase::Move => "move",
        rusty::TouchPhase::Up => "up",
        rusty::TouchPhase::Cancel => "cancel",
    }
}

fn main() {
    let code = rusty::run(|frame| {
        for touch in &frame.touches {
            println!(
                "touch {} pointer={} x={:.2} y={:.2} surface={}x{}",
                phase_name(touch.phase),
                touch.pointer_id,
                touch.x,
                touch.y,
                frame.width,
                frame.height,
            );
        }
        std::thread::sleep(std::time::Duration::from_millis(16));
    });
    if let Ok(path) = std::env::var("RUSTY_RESULT_PATH") {
        let _ = std::fs::write(&path, format!("code={code} frames={}\n", rusty::frames_rendered()));
    }
}
