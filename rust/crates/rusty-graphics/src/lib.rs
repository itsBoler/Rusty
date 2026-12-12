//! Android JNI graphics host (`librusty_graphics.so`).
//!
//! Loaded by the app via `System.loadLibrary("rusty_graphics")`. It converts the
//! `SurfaceView`'s `Surface` into an `ANativeWindow`, `dlopen`s the user graphics
//! program, hands it the window, runs its loop on a worker thread, and forwards
//! lifecycle events (resize/pause/resume/destroy). On non-Android targets this crate
//! is empty so the workspace still builds.

#[cfg(target_os = "android")]
mod android {
    use std::path::Path;
    use std::sync::{Arc, Mutex};
    use std::thread::JoinHandle;

    use jni::objects::{JClass, JObject, JString};
    use jni::sys::{jboolean, jint, JNI_FALSE, JNI_TRUE};
    use jni::JNIEnv;
    use rusty_abi::{RustyGraphicsEvent, RUSTY_EVENT_DESTROYED};
    use rusty_graphics_host::GraphicsProgram;

    struct State {
        program: Arc<GraphicsProgram>,
        thread: JoinHandle<i32>,
        window: *mut ndk_sys::ANativeWindow,
    }
    // The ANativeWindow pointer and thread handle are only used under the mutex.
    unsafe impl Send for State {}

    static STATE: Mutex<Option<State>> = Mutex::new(None);

    /// `GraphicsHost.nativeStart(path, surface, width, height) -> Boolean`
    #[no_mangle]
    pub extern "system" fn Java_org_rusty_app_graphics_GraphicsHost_nativeStart(
        mut env: JNIEnv,
        _class: JClass,
        path: JString,
        surface: JObject,
        width: jint,
        height: jint,
        result_path: JString,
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
            std::env::set_var("RUSTY_RESULT_PATH", result);
        }
        // SAFETY: the JNI interface and surface object are valid for this call.
        let window = unsafe {
            ndk_sys::ANativeWindow_fromSurface(env.get_native_interface(), surface.as_raw())
        };
        if window.is_null() {
            eprintln!("rusty-graphics: ANativeWindow_fromSurface returned null");
            return JNI_FALSE;
        }

        let program = match GraphicsProgram::load(Path::new(&path)) {
            Ok(program) => program,
            Err(error) => {
                eprintln!("rusty-graphics: {error}");
                unsafe { ndk_sys::ANativeWindow_release(window) };
                return JNI_FALSE;
            }
        };

        let (w, h) = (width as u32, height as u32);
        program.set_host_window(window as usize, w, h);
        let program = Arc::new(program);
        let for_thread = Arc::clone(&program);
        let thread = std::thread::spawn(move || for_thread.main(w, h));

        *STATE.lock().expect("state lock") = Some(State {
            program,
            thread,
            window,
        });
        JNI_TRUE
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
            });
        }
    }

    /// `GraphicsHost.nativeStop()` — signals the program to stop and joins its thread.
    #[no_mangle]
    pub extern "system" fn Java_org_rusty_app_graphics_GraphicsHost_nativeStop(
        _env: JNIEnv,
        _class: JClass,
    ) {
        let state = STATE.lock().expect("state lock").take();
        if let Some(state) = state {
            let _ = state.program.event(RustyGraphicsEvent {
                kind: RUSTY_EVENT_DESTROYED,
                width: 0,
                height: 0,
            });
            let _ = state.thread.join();
            unsafe { ndk_sys::ANativeWindow_release(state.window) };
        }
    }
}
