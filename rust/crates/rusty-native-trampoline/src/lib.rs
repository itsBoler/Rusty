//! NativeActivity trampoline for standard `winit` + `android-activity` projects.
//!
//! The app's `StandardGraphicsActivity` declares `android.app.lib_name=rusty_trampoline`
//! and sets `RUSTY_USER_LIB` to the compiled user `.so` before `NativeActivity.onCreate`.
//! This library implements the NativeActivity entry point, loads the user library with
//! `dlopen`, resolves its own `ANativeActivity_onCreate`, and forwards the three arguments
//! unchanged. The handle is intentionally never closed.

#[cfg(target_os = "android")]
mod android {
    use std::ffi::{c_char, c_int, c_void, CStr, CString};
    use std::sync::atomic::{AtomicPtr, Ordering};

    #[repr(C)]
    pub struct ANativeActivity {
        _private: [u8; 0],
    }

    type OnCreateFn =
        unsafe extern "C" fn(*mut ANativeActivity, *mut c_void, usize);

    const RTLD_NOW: c_int = 2;
    const ANDROID_LOG_INFO: c_int = 4;
    const ANDROID_LOG_ERROR: c_int = 6;

    /// Result-file path for the async-signal-safe crash handler.
    static RESULT_PATH: AtomicPtr<c_char> = AtomicPtr::new(std::ptr::null_mut());

    #[link(name = "android")]
    extern "C" {
        fn ANativeActivity_finish(activity: *mut ANativeActivity);
    }

    extern "C" {
        fn dlopen(filename: *const c_char, flags: c_int) -> *mut c_void;
        fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
        fn dlerror() -> *mut c_char;
        fn __android_log_print(
            priority: c_int,
            tag: *const c_char,
            fmt: *const c_char,
            ...
        ) -> c_int;
    }

    fn log(priority: c_int, message: &str) {
        let text = match CString::new(message) {
            Ok(value) => value,
            Err(_) => return,
        };
        let tag = b"RustyTrampoline\0";
        let fmt = b"%s\0";
        unsafe {
            __android_log_print(
                priority,
                tag.as_ptr() as *const c_char,
                fmt.as_ptr() as *const c_char,
                text.as_ptr(),
            );
        }
    }

    fn dlerror_message() -> String {
        unsafe {
            let err = dlerror();
            if err.is_null() {
                "unknown dynamic loader error".to_string()
            } else {
                CStr::from_ptr(err).to_string_lossy().into_owned()
            }
        }
    }

    fn env_value(key: &str) -> Option<String> {
        std::env::var(key).ok().filter(|v| !v.trim().is_empty())
    }

    fn write_result(message: &str) {
        let Some(path) = env_value("RUSTY_RESULT_PATH") else { return };
        let Ok(cpath) = CString::new(path) else { return };
        unsafe {
            let fd = libc::open(
                cpath.as_ptr(),
                libc::O_WRONLY | libc::O_CREAT | libc::O_TRUNC,
                0o644,
            );
            if fd >= 0 {
                let bytes = message.as_bytes();
                libc::write(fd, bytes.as_ptr() as *const c_void, bytes.len());
                libc::close(fd);
            }
        }
    }

    /// Async-signal-safe crash record: `program crashed (signal N)`.
    extern "C" fn on_fatal_signal(sig: c_int) {
        let path = RESULT_PATH.load(Ordering::SeqCst);
        if path.is_null() {
            return;
        }
        let mut buf = [0u8; 48];
        let mut n = 0;
        for &b in b"program crashed (signal " {
            buf[n] = b;
            n += 1;
        }
        if sig >= 10 {
            buf[n] = b'0' + ((sig / 10) % 10) as u8;
            n += 1;
        }
        buf[n] = b'0' + (sig % 10) as u8;
        n += 1;
        buf[n] = b')';
        n += 1;
        buf[n] = b'\n';
        n += 1;
        unsafe {
            let fd = libc::open(path, libc::O_WRONLY | libc::O_CREAT | libc::O_TRUNC, 0o644);
            if fd >= 0 {
                libc::write(fd, buf.as_ptr() as *const c_void, n);
                libc::close(fd);
            }
            libc::signal(sig, libc::SIG_DFL);
            libc::raise(sig);
        }
    }

    fn install_signal_handlers() {
        let Some(result) = env_value("RUSTY_RESULT_PATH") else { return };
        let Ok(c_path) = CString::new(result) else { return };
        RESULT_PATH.store(c_path.into_raw(), Ordering::SeqCst);
        unsafe {
            for sig in [libc::SIGABRT, libc::SIGILL, libc::SIGFPE] {
                libc::signal(sig, on_fatal_signal as *const () as libc::sighandler_t);
            }
        }
    }

    fn redirect_output(activity: *mut ANativeActivity) -> bool {
        let Some(path) = env_value("RUSTY_OUTPUT_PATH") else { return true };
        let Ok(cpath) = CString::new(path.as_str()) else {
            fail(activity, "RUSTY_OUTPUT_PATH contains a NUL byte");
            return false;
        };
        unsafe {
            let fd = libc::open(
                cpath.as_ptr(),
                libc::O_WRONLY | libc::O_CREAT | libc::O_TRUNC,
                0o644,
            );
            if fd < 0 {
                fail(activity, &format!("cannot open output log {path}"));
                return false;
            }
            libc::dup2(fd, libc::STDOUT_FILENO);
            libc::dup2(fd, libc::STDERR_FILENO);
            if fd > libc::STDERR_FILENO {
                libc::close(fd);
            }
        }
        log(ANDROID_LOG_INFO, &format!("stdout/stderr -> {path}"));
        true
    }

    fn set_working_directory(activity: *mut ANativeActivity) -> bool {
        let Some(dir) = env_value("RUSTY_PROJECT_DIR") else { return true };
        if let Err(err) = std::env::set_current_dir(&dir) {
            fail(activity, &format!("cannot set working directory {dir}: {err}"));
            return false;
        }
        log(ANDROID_LOG_INFO, &format!("working directory: {dir}"));
        true
    }

    fn fail(activity: *mut ANativeActivity, message: &str) {
        log(ANDROID_LOG_ERROR, message);
        // After redirect_output this reaches the captured output log too, so a failed
        // launch is visible in Rusty's terminal without needing logcat.
        eprintln!("[rusty] failed: {message}");
        let _ = std::io::Write::flush(&mut std::io::stderr());
        write_result(&format!("Failed: {}", message));
        if !activity.is_null() {
            unsafe { ANativeActivity_finish(activity) };
        }
    }

    #[no_mangle]
    pub unsafe extern "C" fn ANativeActivity_onCreate(
        activity: *mut ANativeActivity,
        saved_state: *mut c_void,
        saved_state_size: usize,
    ) {
        let lib_path = match env_value("RUSTY_USER_LIB") {
            Some(value) => value,
            None => {
                fail(activity, "RUSTY_USER_LIB is not set; cannot load standard winit library");
                return;
            }
        };
        if !set_working_directory(activity) || !redirect_output(activity) {
            return;
        }
        install_signal_handlers();
        let launch_id = env_value("RUSTY_LAUNCH_ID").unwrap_or_else(|| "-".to_string());
        let load_line = format!(
            "[rusty] launch={} pid={} dlopen {}",
            launch_id,
            std::process::id(),
            lib_path
        );
        log(ANDROID_LOG_INFO, &load_line);
        eprintln!("{load_line}");
        let _ = std::io::Write::flush(&mut std::io::stderr());
        let c_path = match CString::new(lib_path.as_str()) {
            Ok(value) => value,
            Err(_) => {
                fail(activity, "RUSTY_USER_LIB contains a NUL byte");
                return;
            }
        };
        let handle = dlopen(c_path.as_ptr(), RTLD_NOW);
        if handle.is_null() {
            let err = dlerror_message();
            fail(
                activity,
                &format!("dlopen {lib_path} failed: {err}"),
            );
            return;
        }
        let symbol_name = b"ANativeActivity_onCreate\0";
        let symbol = dlsym(handle, symbol_name.as_ptr() as *const c_char);
        if symbol.is_null() {
            let err = dlerror_message();
            fail(
                activity,
                &format!("dlsym ANativeActivity_onCreate in {lib_path} failed: {err}"),
            );
            // Never dlclose the user library.
            return;
        }
        log(
            ANDROID_LOG_INFO,
            &format!("forwarding ANativeActivity_onCreate to {lib_path}"),
        );
        let on_create: OnCreateFn = std::mem::transmute(symbol);
        on_create(activity, saved_state, saved_state_size);
        // Intentionally never call dlclose(handle).
        let _ = handle;
    }
}

#[cfg(not(target_os = "android"))]
#[no_mangle]
pub extern "C" fn ANativeActivity_onCreate(
    _activity: *mut std::ffi::c_void,
    _saved_state: *mut std::ffi::c_void,
    _saved_state_size: usize,
) {
}
