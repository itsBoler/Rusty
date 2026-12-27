//! Android JNI graphics host (`librusty_graphics.so`).
//!
//! Loaded by the app via `System.loadLibrary("rusty_graphics")`. It converts the
//! `SurfaceView`'s `Surface` into an `ANativeWindow`, `dlopen`s the user graphics
//! program, hands it the window, runs its loop on a worker thread, and forwards
//! lifecycle events (resize/pause/resume/destroy).
//!
//! Stop only *signals* the program; it never joins on the caller (UI) thread. A
//! supervisor thread joins the loop, releases the window and sets the `exited` flag.
//! If the user program hangs, the app kills the whole graphics process (see
//! `GraphicsActivity`), which is why the host runs in a separate `:gfx` process.

#[cfg(target_os = "android")]
mod android {
    use std::ffi::CString;
    use std::os::raw::c_int;
    use std::path::Path;
    use std::sync::atomic::{AtomicBool, AtomicPtr, Ordering};
    use std::sync::{Arc, Mutex};

    use jni::objects::{JClass, JObject, JString};
    use jni::sys::{jboolean, jfloat, jint, JNI_FALSE, JNI_TRUE};
    use jni::JNIEnv;
    use rusty_abi::{RustyGraphicsEvent, RUSTY_EVENT_DESTROYED};
    use rusty_graphics_host::GraphicsProgram;

    struct State {
        program: Arc<GraphicsProgram>,
    }

    static STATE: Mutex<Option<State>> = Mutex::new(None);
    static EXITED: AtomicBool = AtomicBool::new(true);
    /// Result-file path (leaked `CString`) for the async-signal-safe crash handler.
    static RESULT_PATH: AtomicPtr<libc::c_char> = AtomicPtr::new(std::ptr::null_mut());

    /// Record `program crashed (signal N)` before the crashing signal terminates us.
    ///
    /// Only the terminating signals whose default action is a clean process death are
    /// hooked (abort / illegal-instruction / arithmetic). SIGSEGV is deliberately left to
    /// Rust's own stack-overflow handler, which prints a message and then raises SIGABRT —
    /// which this handler records. Writes use only async-signal-safe `open`/`write`/`close`.
    extern "C" fn on_fatal_signal(sig: c_int) {
        let path = RESULT_PATH.load(Ordering::SeqCst) as *const libc::c_char;
        if !path.is_null() {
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
                    libc::write(fd, buf.as_ptr() as *const libc::c_void, n);
                    libc::close(fd);
                }
                libc::signal(sig, libc::SIG_DFL);
                libc::raise(sig);
            }
        }
    }

    fn install_signal_handlers(result: &str) {
        if result.is_empty() {
            return;
        }
        let Ok(c_path) = CString::new(result) else {
            return;
        };
        RESULT_PATH.store(c_path.into_raw(), Ordering::SeqCst);
        unsafe {
            for &sig in &[libc::SIGABRT, libc::SIGILL, libc::SIGFPE] {
                libc::signal(sig, on_fatal_signal as *const () as libc::sighandler_t);
            }
        }
    }

    /// `GraphicsHost.nativeStart(path, surface, width, height, resultPath, statsPath, windowMs) -> Boolean`
    #[no_mangle]
    pub extern "system" fn Java_org_rusty_app_graphics_GraphicsHost_nativeStart(
        mut env: JNIEnv,
        _class: JClass,
        path: JString,
        surface: JObject,
        width: jint,
        height: jint,
        result_path: JString,
        stats_path: JString,
        window_ms: jint,
    ) -> jboolean {
        let path: String = match env.get_string(&path) {
            Ok(value) => value.into(),
            Err(_) => return JNI_FALSE,
        };
        let result: String = env
            .get_string(&result_path)
            .map(|value| value.into())
            .unwrap_or_default();
        if !result.is_empty() {
            std::env::set_var("RUSTY_RESULT_PATH", &result);
            if let Some(parent) = Path::new(&result).parent() {
                std::env::set_var("RUSTY_PROJECT_DIR", parent);
            }
            install_signal_handlers(&result);
        } else {
            std::env::remove_var("RUSTY_PROJECT_DIR");
        }
        let stats: String = env
            .get_string(&stats_path)
            .map(|value| value.into())
            .unwrap_or_default();
        if !stats.is_empty() {
            std::env::set_var("RUSTY_GFX_STATS_PATH", &stats);
        } else {
            std::env::remove_var("RUSTY_GFX_STATS_PATH");
        }
        let win = if window_ms > 0 { window_ms } else { 3000 };
        std::env::set_var("RUSTY_GFX_WINDOW_MS", win.to_string());
        let window = unsafe {
            ndk_sys::ANativeWindow_fromSurface(env.get_native_interface(), surface.as_raw())
        };
        if window.is_null() {
            eprintln!("rusty-graphics: ANativeWindow_fromSurface returned null");
            return JNI_FALSE;
        }
        match start(window, &path, width as u32, height as u32) {
            Ok(()) => JNI_TRUE,
            Err(error) => {
                eprintln!("rusty-graphics: {error}");
                unsafe { ndk_sys::ANativeWindow_release(window) };
                JNI_FALSE
            }
        }
    }

    fn start(
        window: *mut ndk_sys::ANativeWindow,
        path: &str,
        width: u32,
        height: u32,
    ) -> Result<(), String> {
        let program = GraphicsProgram::load(Path::new(path)).map_err(|e| e.to_string())?;
        program.set_host_window(window as usize, width, height);
        let program = Arc::new(program);
        EXITED.store(false, Ordering::SeqCst);
        *STATE.lock().expect("state lock") = Some(State {
            program: Arc::clone(&program),
        });

        let handle = std::thread::spawn(move || program.main(width, height));
        // Supervisor: join the loop off the caller thread, release the window, mark exited.
        // The raw pointer is carried as a usize because `*mut ANativeWindow` is not `Send`.
        let window_addr = window as usize;
        std::thread::spawn(move || {
            let _ = handle.join();
            unsafe { ndk_sys::ANativeWindow_release(window_addr as *mut ndk_sys::ANativeWindow) };
            EXITED.store(true, Ordering::SeqCst);
        });
        Ok(())
    }

    /// `GraphicsHost.nativeRedirectOutput(path)` — capture program println/stderr to a file.
    #[no_mangle]
    pub extern "system" fn Java_org_rusty_app_graphics_GraphicsHost_nativeRedirectOutput(
        mut env: JNIEnv,
        _class: JClass,
        path: JString,
    ) {
        let Ok(path): Result<String, _> = env.get_string(&path).map(|v| v.into()) else {
            return;
        };
        if path.is_empty() {
            return;
        }
        let Ok(c_path) = CString::new(path) else {
            return;
        };
        unsafe {
            let fd = libc::open(
                c_path.as_ptr(),
                libc::O_WRONLY | libc::O_CREAT | libc::O_TRUNC,
                0o644,
            );
            if fd >= 0 {
                libc::dup2(fd, libc::STDOUT_FILENO);
                libc::dup2(fd, libc::STDERR_FILENO);
                if fd > libc::STDERR_FILENO {
                    libc::close(fd);
                }
            }
        }
    }

    /// `GraphicsHost.nativeEvent(kind, width, height)`
    #[no_mangle]
    pub extern "system" fn Java_org_rusty_app_graphics_GraphicsHost_nativeEvent(
        _env: JNIEnv,
        _class: JClass,
        kind: jint,
        width: jint,
        height: jint,
    ) {
        if let Some(state) = STATE.lock().expect("state lock").as_ref() {
            let _ = state.program.event(RustyGraphicsEvent {
                kind: kind as u32,
                width: width as u32,
                height: height as u32,
                pointer_id: 0,
                x: 0.0,
                y: 0.0,
            });
        }
    }

    /// `GraphicsHost.nativeTouch(kind, pointerId, x, y)` — forward a touch event.
    #[no_mangle]
    pub extern "system" fn Java_org_rusty_app_graphics_GraphicsHost_nativeTouch(
        _env: JNIEnv,
        _class: JClass,
        kind: jint,
        pointer_id: jint,
        x: jfloat,
        y: jfloat,
    ) {
        if let Some(state) = STATE.lock().expect("state lock").as_ref() {
            let _ = state.program.event(RustyGraphicsEvent {
                kind: kind as u32,
                width: 0,
                height: 0,
                pointer_id: pointer_id as u32,
                x,
                y,
            });
        }
    }

    /// `GraphicsHost.nativeStop()` — signal the program to stop; never joins here.
    #[no_mangle]
    pub extern "system" fn Java_org_rusty_app_graphics_GraphicsHost_nativeStop(
        _env: JNIEnv,
        _class: JClass,
    ) {
        if let Some(state) = STATE.lock().expect("state lock").as_ref() {
            let _ = state.program.event(RustyGraphicsEvent {
                kind: RUSTY_EVENT_DESTROYED,
                width: 0,
                height: 0,
                pointer_id: 0,
                x: 0.0,
                y: 0.0,
            });
        }
    }

    /// `GraphicsHost.nativeExited()` — whether the loop thread has finished.
    #[no_mangle]
    pub extern "system" fn Java_org_rusty_app_graphics_GraphicsHost_nativeExited(
        _env: JNIEnv,
        _class: JClass,
    ) -> jboolean {
        if EXITED.load(Ordering::SeqCst) { JNI_TRUE } else { JNI_FALSE }
    }

    /// `GraphicsHost.nativeReset()` — forget the previous program and mark "not running".
    ///
    /// The `:gfx` process is reused across activities; without this, a new activity could
    /// see `started`/`exited` from the previous run, skip starting, and read a stale
    /// outcome ("program finished" / "stopped by user"). A worker thread that is still
    /// alive keeps its own `Arc`, so dropping the handle here is safe.
    #[no_mangle]
    pub extern "system" fn Java_org_rusty_app_graphics_GraphicsHost_nativeReset(
        _env: JNIEnv,
        _class: JClass,
    ) {
        *STATE.lock().expect("state lock") = None;
        EXITED.store(true, Ordering::SeqCst);
    }
}