use std::ffi::c_void;
use std::io::Write;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::thread;
use std::time::Duration;

#[link(name = "android")]
extern "C" {
    fn ANativeActivity_finish(activity: *mut c_void);
}

#[no_mangle]
pub extern "C" fn ANativeActivity_onCreate(
    activity: *mut c_void,
    _saved_state: *mut c_void,
    _saved_state_size: usize,
) {
    let activity_addr = activity as usize;
    thread::spawn(move || {
        println!("std_panic: starting");
        let _ = std::io::stdout().flush();
        let result = catch_unwind(AssertUnwindSafe(|| {
            panic!("std_panic boom");
        }));
        if result.is_err() {
            eprintln!("std_panic: caught panic");
        }
        let _ = std::io::stderr().flush();
        thread::sleep(Duration::from_millis(80));
        unsafe { ANativeActivity_finish(activity_addr as *mut c_void) };
    });
}
