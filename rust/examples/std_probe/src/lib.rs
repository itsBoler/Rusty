use std::io::Write;
use std::thread;
use std::time::Duration;

#[cfg(target_os = "android")]
#[link(name = "android")]
extern "C" {
    fn ANativeActivity_finish(activity: *mut core::ffi::c_void);
}

fn finish_activity(activity: usize) {
    #[cfg(target_os = "android")]
    unsafe {
        ANativeActivity_finish(activity as *mut core::ffi::c_void);
    }
    #[cfg(not(target_os = "android"))]
    let _ = activity;
}

#[no_mangle]
pub extern "C" fn ANativeActivity_onCreate(
    activity: *mut core::ffi::c_void,
    _saved_state: *mut core::ffi::c_void,
    _saved_state_size: usize,
) {
    let activity_addr = activity as usize;
    thread::spawn(move || {
        println!("std_probe: stdout");
        eprintln!("std_probe: stderr");
        let cwd = std::env::current_dir()
            .map(|p| p.display().to_string())
            .unwrap_or_else(|e| format!("ERROR {e}"));
        println!("std_probe: cwd={cwd}");
        match std::fs::read_to_string("marker.txt") {
            Ok(text) => println!("std_probe: marker={}", text.trim()),
            Err(e) => println!("std_probe: marker_err={e}"),
        }
        let _ = std::io::stdout().flush();
        let _ = std::io::stderr().flush();
        thread::sleep(Duration::from_millis(80));
        finish_activity(activity_addr);
    });
}
