use core::ffi::c_void;
use std::io::Write;
use std::thread;
use std::time::Duration;

#[no_mangle]
pub extern "C" fn ANativeActivity_onCreate(
    _activity: *mut c_void,
    _saved_state: *mut c_void,
    _saved_state_size: usize,
) {
    thread::spawn(move || {
        println!("std_loop: running");
        let _ = std::io::stdout().flush();
        loop {
            thread::sleep(Duration::from_millis(200));
        }
    });
}
