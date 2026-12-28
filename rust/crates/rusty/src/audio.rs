//! Minimal game audio API: WAV PCM decoding and fire-and-forget playback.
//!
//! Playback uses Android `AAudio` (PCM float output) on device; host tests exercise the
//! pure WAV decoder/tone generator without touching audio hardware.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

/// Decoded PCM audio, normalized to interleaved `f32` samples in `[-1, 1]`.
#[derive(Debug, Clone, PartialEq)]
pub struct AudioClip {
    pub sample_rate: u32,
    pub channels: u16,
    pub samples: Vec<f32>,
}

impl AudioClip {
    /// Decode PCM 8/16-bit integer or 32-bit float WAV data (mono or stereo).
    pub fn from_wav(bytes: &[u8]) -> Result<AudioClip, String> {
        if bytes.len() < 12 || &bytes[0..4] != b"RIFF" || &bytes[8..12] != b"WAVE" {
            return Err("not a RIFF/WAVE file".to_string());
        }
        let mut pos = 12usize;
        let mut format_tag = 0u16;
        let mut channels = 0u16;
        let mut sample_rate = 0u32;
        let mut bits = 0u16;
        let mut data: Option<&[u8]> = None;
        while pos + 8 <= bytes.len() {
            let id = &bytes[pos..pos + 4];
            let size = u32::from_le_bytes(bytes[pos + 4..pos + 8].try_into().unwrap()) as usize;
            let start = pos + 8;
            let end = start.saturating_add(size).min(bytes.len());
            if id == b"fmt " && end - start >= 16 {
                let f = &bytes[start..end];
                format_tag = u16::from_le_bytes([f[0], f[1]]);
                channels = u16::from_le_bytes([f[2], f[3]]);
                sample_rate = u32::from_le_bytes([f[4], f[5], f[6], f[7]]);
                bits = u16::from_le_bytes([f[14], f[15]]);
                if format_tag == 0xFFFE && f.len() >= 26 {
                    format_tag = u16::from_le_bytes([f[24], f[25]]);
                }
            } else if id == b"data" && data.is_none() {
                data = Some(&bytes[start..end]);
            }
            pos = end + (size & 1); // chunks are word-aligned
        }
        let data = data.ok_or_else(|| "WAV has no data chunk".to_string())?;
        if channels == 0 || channels > 2 {
            return Err(format!("unsupported WAV channel count: {channels}"));
        }
        if sample_rate == 0 {
            return Err("WAV has zero sample rate".to_string());
        }
        let bytes_per_sample = (bits / 8) as usize;
        if bytes_per_sample == 0 {
            return Err(format!("unsupported WAV bit depth: {bits}"));
        }
        let frame_bytes = bytes_per_sample * channels as usize;
        if frame_bytes == 0 {
            return Err("invalid WAV frame size".to_string());
        }
        let frames = data.len() / frame_bytes;
        let mut samples = Vec::with_capacity(frames * channels as usize);
        for frame in 0..frames {
            for ch in 0..channels as usize {
                let off = frame * frame_bytes + ch * bytes_per_sample;
                let raw = &data[off..off + bytes_per_sample];
                let value = match (format_tag, bits) {
                    (1, 8) => (raw[0] as f32 - 128.0) / 128.0,
                    (1, 16) => i16::from_le_bytes([raw[0], raw[1]]) as f32 / 32768.0,
                    (3, 32) => f32::from_le_bytes([raw[0], raw[1], raw[2], raw[3]]),
                    _ => return Err(format!("unsupported WAV format tag={format_tag} bits={bits}")),
                };
                samples.push(value.clamp(-1.0, 1.0));
            }
        }
        Ok(AudioClip { sample_rate, channels, samples })
    }

    /// Read and decode a WAV file from the project's `assets/` folder.
    pub fn from_wav_asset(name: &str) -> Result<AudioClip, String> {
        let bytes = crate::read_asset(name)?;
        AudioClip::from_wav(&bytes)
    }

    /// Generate a simple mono sine-wave tone (useful for effects/UI feedback).
    pub fn tone(freq_hz: f32, duration_ms: u32) -> AudioClip {
        let sample_rate = 48_000u32;
        let frames = ((sample_rate as u64 * duration_ms as u64) / 1000).max(1) as usize;
        let mut samples = Vec::with_capacity(frames);
        for i in 0..frames {
            let t = i as f32 / sample_rate as f32;
            samples.push((2.0 * std::f32::consts::PI * freq_hz * t).sin() * 0.25);
        }
        AudioClip { sample_rate, channels: 1, samples }
    }

    pub fn duration_secs(&self) -> f32 {
        if self.channels == 0 || self.sample_rate == 0 {
            return 0.0;
        }
        self.samples.len() as f32 / (self.channels as f32 * self.sample_rate as f32)
    }
}

/// Handle for stopping a sound started by [`play`]. Dropping the handle does not stop it.
pub struct AudioHandle {
    stop: Arc<AtomicBool>,
}

impl AudioHandle {
    pub fn stop(&self) {
        self.stop.store(true, Ordering::Relaxed);
    }
}

/// Play a decoded clip asynchronously. Returns a handle that can stop it early.
pub fn play(clip: AudioClip) -> Result<AudioHandle, String> {
    if clip.samples.is_empty() {
        return Err("audio clip is empty".to_string());
    }
    if clip.channels == 0 || clip.channels > 2 {
        return Err(format!("unsupported channel count: {}", clip.channels));
    }
    let stop = Arc::new(AtomicBool::new(false));
    let stop_thread = Arc::clone(&stop);

    #[cfg(target_os = "android")]
    {
        let api = aaudio::AaudioApi::load_library(b"libaaudio.so\0")
            .map_err(|e| format!("AAudio unavailable: {e}"))?;
        let stream = match aaudio::open_stream(&api, clip.sample_rate, clip.channels) {
            Ok(stream) => stream,
            Err(e) => {
                api.close_library();
                return Err(e);
            }
        };
        if let Err(e) = aaudio::start_stream(&api, stream) {
            aaudio::stop_and_close(&api, stream);
            api.close_library();
            return Err(e);
        }
        // AaudioApi is Copy (raw dlopen handle + function pointers) and Send/Sync.
        let api_for_thread = api;
        let spawned = std::thread::Builder::new()
            .name("rusty-audio".to_string())
            .spawn(move || {
                aaudio::write_and_close(&api_for_thread, stream, clip, stop_thread);
                api_for_thread.close_library();
            });
        if let Err(e) = spawned {
            aaudio::stop_and_close(&api, stream);
            api.close_library();
            return Err(format!("spawn audio thread: {e}"));
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        std::thread::Builder::new()
            .name("rusty-audio".to_string())
            .spawn(move || {
                let total = std::time::Duration::from_secs_f32(clip.duration_secs().max(0.0));
                let start = std::time::Instant::now();
                while !stop_thread.load(Ordering::Relaxed) && start.elapsed() < total {
                    std::thread::sleep(std::time::Duration::from_millis(10));
                }
            })
            .map_err(|e| format!("spawn audio thread: {e}"))?;
    }
    Ok(AudioHandle { stop })
}

/// Convenience: decode and play a WAV asset from `<project>/assets/`.
pub fn play_wav_asset(name: &str) -> Result<AudioHandle, String> {
    play(AudioClip::from_wav_asset(name)?)
}

#[cfg(any(target_os = "android", test))]
mod aaudio {
    use super::*;
    use std::ffi::{c_char, c_void, CStr};
    use std::os::raw::c_int;
    use std::ptr;

    type AaudioResult = i32;
    const AAUDIO_OK: AaudioResult = 0;
    const AAUDIO_DIRECTION_OUTPUT: i32 = 0;
    const AAUDIO_FORMAT_PCM_FLOAT: i32 = 2;
    const RTLD_NOW: c_int = 2;

    #[repr(C)]
    struct AAudioStreamBuilder {
        _private: [u8; 0],
    }
    #[repr(C)]
    struct AAudioStream {
        _private: [u8; 0],
    }

    extern "C" {
        fn dlopen(filename: *const c_char, flags: c_int) -> *mut c_void;
        fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
        fn dlclose(handle: *mut c_void) -> c_int;
        fn dlerror() -> *mut c_char;
    }

    /// Resolved AAudio entry points loaded with `dlopen`/`dlsym`.
    ///
    /// Dynamic loading avoids a link-time dependency on the toolchain's sysroot and
    /// lets `play()` return a useful error when AAudio is unavailable on a device.
    #[derive(Clone, Copy)]
    pub(super) struct AaudioApi {
        handle: *mut c_void,
        create_stream_builder:
            unsafe extern "C" fn(*mut *mut AAudioStreamBuilder) -> AaudioResult,
        set_direction: unsafe extern "C" fn(*mut AAudioStreamBuilder, i32),
        set_sample_rate: unsafe extern "C" fn(*mut AAudioStreamBuilder, i32),
        set_channel_count: unsafe extern "C" fn(*mut AAudioStreamBuilder, i32),
        set_format: unsafe extern "C" fn(*mut AAudioStreamBuilder, i32),
        open_stream: unsafe extern "C" fn(
            *mut AAudioStreamBuilder,
            *mut *mut AAudioStream,
        ) -> AaudioResult,
        delete_builder: unsafe extern "C" fn(*mut AAudioStreamBuilder),
        request_start: unsafe extern "C" fn(*mut AAudioStream) -> AaudioResult,
        write: unsafe extern "C" fn(
            *mut AAudioStream,
            *const c_void,
            i32,
            i64,
        ) -> c_int,
        request_stop: unsafe extern "C" fn(*mut AAudioStream) -> AaudioResult,
        close: unsafe extern "C" fn(*mut AAudioStream) -> AaudioResult,
    }

    // The handle and function pointers are safe to use from the playback thread.
    unsafe impl Send for AaudioApi {}
    unsafe impl Sync for AaudioApi {}

    unsafe fn last_error(context: &str) -> String {
        let err = dlerror();
        if err.is_null() {
            format!("{context}: unknown dynamic loader error")
        } else {
            format!("{context}: {}", CStr::from_ptr(err).to_string_lossy())
        }
    }

    unsafe fn resolve<T: Copy>(handle: *mut c_void, name: &[u8]) -> Result<T, String> {
        let ptr = dlsym(handle, name.as_ptr() as *const c_char);
        if ptr.is_null() {
            let symbol = String::from_utf8_lossy(&name[..name.len().saturating_sub(1)]);
            return Err(last_error(&format!("symbol {symbol} missing")));
        }
        Ok(std::mem::transmute_copy(&ptr))
    }

    impl AaudioApi {
        pub(super) fn load_library(path: &[u8]) -> Result<AaudioApi, String> {
            if !path.ends_with(&[0]) {
                return Err("AAudio library path must be NUL-terminated".to_string());
            }
            unsafe {
                let handle = dlopen(path.as_ptr() as *const c_char, RTLD_NOW);
                if handle.is_null() {
                    return Err(last_error("dlopen libaaudio.so"));
                }
                let result = (|| -> Result<AaudioApi, String> {
                    Ok(AaudioApi {
                        handle,
                        create_stream_builder: resolve(handle, b"AAudio_createStreamBuilder\0")?,
                        set_direction: resolve(handle, b"AAudioStreamBuilder_setDirection\0")?,
                        set_sample_rate: resolve(handle, b"AAudioStreamBuilder_setSampleRate\0")?,
                        set_channel_count: resolve(handle, b"AAudioStreamBuilder_setChannelCount\0")?,
                        set_format: resolve(handle, b"AAudioStreamBuilder_setFormat\0")?,
                        open_stream: resolve(handle, b"AAudioStreamBuilder_openStream\0")?,
                        delete_builder: resolve(handle, b"AAudioStreamBuilder_delete\0")?,
                        request_start: resolve(handle, b"AAudioStream_requestStart\0")?,
                        write: resolve(handle, b"AAudioStream_write\0")?,
                        request_stop: resolve(handle, b"AAudioStream_requestStop\0")?,
                        close: resolve(handle, b"AAudioStream_close\0")?,
                    })
                })();
                if result.is_err() {
                    dlclose(handle);
                }
                result
            }
        }

        pub(super) fn close_library(&self) {
            unsafe {
                if !self.handle.is_null() {
                    dlclose(self.handle);
                }
            }
        }
    }

    pub(super) fn open_stream(
        api: &AaudioApi,
        sample_rate: u32,
        channels: u16,
    ) -> Result<usize, String> {
        unsafe {
            let mut builder: *mut AAudioStreamBuilder = ptr::null_mut();
            let r = (api.create_stream_builder)(&mut builder);
            if r != AAUDIO_OK || builder.is_null() {
                return Err(format!("AAudio_createStreamBuilder failed: {r}"));
            }
            // AAudio builder setters return void.
            (api.set_direction)(builder, AAUDIO_DIRECTION_OUTPUT);
            (api.set_sample_rate)(builder, sample_rate as i32);
            (api.set_channel_count)(builder, channels as i32);
            (api.set_format)(builder, AAUDIO_FORMAT_PCM_FLOAT);
            let mut stream: *mut AAudioStream = ptr::null_mut();
            let r = (api.open_stream)(builder, &mut stream);
            (api.delete_builder)(builder);
            if r != AAUDIO_OK || stream.is_null() {
                return Err(format!("AAudioStreamBuilder_openStream failed: {r}"));
            }
            Ok(stream as usize)
        }
    }

    pub(super) fn start_stream(api: &AaudioApi, stream_addr: usize) -> Result<(), String> {
        let r = unsafe { (api.request_start)(stream_addr as *mut AAudioStream) };
        if r == AAUDIO_OK {
            Ok(())
        } else {
            Err(format!("AAudioStream_requestStart failed: {r}"))
        }
    }

    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub(super) fn stop_and_close(api: &AaudioApi, stream_addr: usize) {
        unsafe {
            let stream = stream_addr as *mut AAudioStream;
            let _ = (api.request_stop)(stream);
            let _ = (api.close)(stream);
        }
    }

    pub(super) fn write_and_close(
        api: &AaudioApi,
        stream_addr: usize,
        clip: AudioClip,
        stop: Arc<AtomicBool>,
    ) {
        let stream = stream_addr as *mut AAudioStream;
        unsafe {
            let channels = clip.channels as usize;
            let total = clip.samples.len();
            let mut offset = 0usize;
            while offset < total && !stop.load(Ordering::Relaxed) {
                let frames = ((total - offset) / channels).min(1024);
                if frames == 0 {
                    break;
                }
                let ptr = clip.samples[offset..].as_ptr() as *const c_void;
                let written = (api.write)(stream, ptr, frames as i32, 100_000_000);
                if written < 0 {
                    break;
                }
                if written == 0 {
                    continue;
                }
                offset += written as usize * channels;
            }
            let _ = (api.request_stop)(stream);
            let _ = (api.close)(stream);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wav_16_mono(samples: &[i16], rate: u32) -> Vec<u8> {
        let data_len = (samples.len() * 2) as u32;
        let mut out = Vec::new();
        out.extend_from_slice(b"RIFF");
        out.extend_from_slice(&(36 + data_len).to_le_bytes());
        out.extend_from_slice(b"WAVE");
        out.extend_from_slice(b"fmt ");
        out.extend_from_slice(&16u32.to_le_bytes());
        out.extend_from_slice(&1u16.to_le_bytes());
        out.extend_from_slice(&1u16.to_le_bytes());
        out.extend_from_slice(&rate.to_le_bytes());
        out.extend_from_slice(&(rate * 2).to_le_bytes());
        out.extend_from_slice(&2u16.to_le_bytes());
        out.extend_from_slice(&16u16.to_le_bytes());
        out.extend_from_slice(b"data");
        out.extend_from_slice(&data_len.to_le_bytes());
        for s in samples {
            out.extend_from_slice(&s.to_le_bytes());
        }
        out
    }

    #[test]
    fn decodes_pcm16_wav_and_generates_tone() {
        let wav = wav_16_mono(&[0, 16384, -16384], 8000);
        let clip = AudioClip::from_wav(&wav).unwrap();
        assert_eq!(clip.sample_rate, 8000);
        assert_eq!(clip.channels, 1);
        assert_eq!(clip.samples, vec![0.0, 0.5, -0.5]);
        assert_eq!(clip.samples.len(), 3);

        let tone = AudioClip::tone(440.0, 50);
        assert_eq!(tone.channels, 1);
        assert_eq!(tone.sample_rate, 48_000);
        assert!((tone.duration_secs() - 0.05).abs() < 0.001);
        assert!(tone.samples.iter().any(|s| s.abs() > 0.1));
    }

    #[test]
    fn rejects_invalid_wav() {
        assert!(AudioClip::from_wav(b"not a wav").is_err());
        assert!(AudioClip::from_wav(b"RIFF\0\0\0\0WAVE").is_err());
    }

    #[cfg(unix)]
    #[test]
    fn dynamic_aaudio_loader_uses_real_symbols_and_setters() {
        use std::ffi::{c_char, c_void, CString};
        use std::process::Command;
        use std::sync::atomic::AtomicBool;

        if Command::new("cc").arg("--version").output().is_err() {
            println!("cc not available; skipping fake AAudio loader test");
            return;
        }
        let dir = std::env::temp_dir().join(format!(
            "rusty-aaudio-fake-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let c_file = dir.join("fake_aaudio.c");
        let so_file = dir.join("libaaudio.so");
        std::fs::write(
            &c_file,
            r#"
#include <stdint.h>
typedef struct Builder { int unused; } Builder;
typedef struct Stream { int unused; } Stream;
static Builder g_builder;
static Stream g_stream;
static int g_direction = -1, g_rate = -1, g_channels = -1, g_format = -1;
static int g_open = 0, g_deleted = 0, g_started = 0, g_stopped = 0, g_closed = 0;
static int g_frames = 0, g_timeout = 0;
int fake_get(int index) {
    switch (index) {
        case 0: return g_direction;
        case 1: return g_rate;
        case 2: return g_channels;
        case 3: return g_format;
        case 4: return g_open;
        case 5: return g_deleted;
        case 6: return g_started;
        case 7: return g_stopped;
        case 8: return g_closed;
        case 9: return g_frames;
        case 10: return g_timeout;
        default: return -999;
    }
}
int AAudio_createStreamBuilder(Builder **builder) { *builder = &g_builder; return 0; }
void AAudioStreamBuilder_setDirection(Builder *b, int d) { (void)b; g_direction = d; }
void AAudioStreamBuilder_setSampleRate(Builder *b, int r) { (void)b; g_rate = r; }
void AAudioStreamBuilder_setChannelCount(Builder *b, int c) { (void)b; g_channels = c; }
void AAudioStreamBuilder_setFormat(Builder *b, int f) { (void)b; g_format = f; }
int AAudioStreamBuilder_openStream(Builder *b, Stream **s) { (void)b; g_open = 1; *s = &g_stream; return 0; }
void AAudioStreamBuilder_delete(Builder *b) { (void)b; g_deleted = 1; }
int AAudioStream_requestStart(Stream *s) { (void)s; g_started = 1; return 0; }
int32_t AAudioStream_write(Stream *s, const void *buf, int32_t frames, int64_t timeout) {
    (void)s; (void)buf; g_frames += frames; g_timeout = (int)timeout; return frames;
}
int AAudioStream_requestStop(Stream *s) { (void)s; g_stopped = 1; return 0; }
int AAudioStream_close(Stream *s) { (void)s; g_closed = 1; return 0; }
"#,
        )
        .unwrap();
        let status = Command::new("cc")
            .args(["-shared", "-fPIC", "-o"])
            .arg(&so_file)
            .arg(&c_file)
            .status()
            .unwrap();
        assert!(status.success(), "failed to build fake libaaudio.so");
        let path = CString::new(so_file.to_str().unwrap()).unwrap();
        let path_bytes = path.as_bytes_with_nul();
        let api = match aaudio::AaudioApi::load_library(path_bytes) {
            Ok(api) => api,
            Err(e) if e.contains("Dynamic loading not supported") => {
                println!("dlopen unsupported in this environment; skipping fake AAudio test");
                let _ = std::fs::remove_dir_all(&dir);
                return;
            }
            Err(e) => panic!("fake AAudio library failed to load: {e}"),
        };
        let stream = aaudio::open_stream(&api, 48_000, 2).unwrap();
        aaudio::start_stream(&api, stream).unwrap();
        let clip = AudioClip::tone(440.0, 10);
        let frames = clip.samples.len() as i32;
        aaudio::write_and_close(&api, stream, clip, Arc::new(AtomicBool::new(false)));

        // Query the fake library through a second handle before unloading it (dlclose
        // would reset the fake library's static counters).
        extern "C" {
            fn dlopen(filename: *const c_char, flags: i32) -> *mut c_void;
            fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
            fn dlclose(handle: *mut c_void) -> i32;
        }
        unsafe {
            let handle = dlopen(path.as_ptr(), 2);
            assert!(!handle.is_null());
            let sym = dlsym(handle, b"fake_get\0".as_ptr() as *const c_char);
            assert!(!sym.is_null());
            let fake_get: unsafe extern "C" fn(i32) -> i32 = std::mem::transmute(sym);
            assert_eq!(fake_get(0), 0, "direction OUTPUT");
            assert_eq!(fake_get(1), 48_000, "sample rate");
            assert_eq!(fake_get(2), 2, "channels");
            assert_eq!(fake_get(3), 2, "PCM float format");
            assert_eq!(fake_get(4), 1, "openStream called");
            assert_eq!(fake_get(5), 1, "builder deleted");
            assert_eq!(fake_get(6), 1, "requestStart called");
            assert_eq!(fake_get(7), 1, "requestStop called");
            assert_eq!(fake_get(8), 1, "stream closed");
            assert_eq!(fake_get(9), frames, "all frames written");
            assert_eq!(fake_get(10), 100_000_000, "write timeout");
            dlclose(handle);
        }
        api.close_library();
        let _ = std::fs::remove_dir_all(&dir);

        // Missing library must be reported, not panic.
        let missing = aaudio::AaudioApi::load_library(b"/nonexistent/libaaudio.so\0");
        assert!(missing.is_err());
    }
}
