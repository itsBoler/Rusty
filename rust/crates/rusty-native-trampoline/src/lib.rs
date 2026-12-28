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

    #[repr(C)]
    pub struct ANativeActivity {
        _private: [u8; 0],
    }

    type OnCreateFn =
        unsafe extern "C" fn(*mut ANativeActivity, *mut c_void, usize);

    const RTLD_NOW: c_int = 2;
    const ANDROID_LOG_INFO: c_int = 4;
    const ANDROID_LOG_ERROR: c_int = 6;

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

    fn fail(activity: *mut ANativeActivity, message: &str) {
        log(ANDROID_LOG_ERROR, message);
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
        let lib_path = match std::env::var("RUSTY_USER_LIB") {
            Ok(value) if !value.trim().is_empty() => value,
            _ => {
                fail(activity, "RUSTY_USER_LIB is not set; cannot load standard winit library");
                return;
            }
        };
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
