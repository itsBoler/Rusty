use core::ffi::c_void;
use std::thread;
use std::time::Duration;

#[no_mangle]
pub extern "C" fn ANativeActivity_onCreate(
    _activity: *mut c_void,
    _saved_state: *mut c_void,
    _saved_state_size: usize,
) {
    thread::spawn(move || {
        println!("std_crash: aborting");
        thread::sleep(Duration::from_millis(80));
        std::process::abort();
    });
}
