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
        let stream = android::open_stream(clip.sample_rate, clip.channels)?;
        std::thread::Builder::new()
            .name("rusty-audio".to_string())
            .spawn(move || android::write_and_close(stream, clip, stop_thread))
            .map_err(|e| format!("spawn audio thread: {e}"))?;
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

#[cfg(target_os = "android")]
mod android {
    use super::*;
    use std::ffi::c_void;
    use std::os::raw::c_int;
    use std::ptr;

    type AaudioResult = i32;
    const AAUDIO_OK: AaudioResult = 0;
    const AAUDIO_DIRECTION_OUTPUT: i32 = 0;
    const AAUDIO_FORMAT_PCM_FLOAT: i32 = 2;

    #[repr(C)]
    struct AAudioStreamBuilder {
        _private: [u8; 0],
    }
    #[repr(C)]
    struct AAudioStream {
        _private: [u8; 0],
    }

    #[link(name = "aaudio")]
    extern "C" {
        fn AAudioStreamBuilder_create(builder: *mut *mut AAudioStreamBuilder) -> AaudioResult;
        fn AAudioStreamBuilder_setDirection(builder: *mut AAudioStreamBuilder, direction: i32) -> AaudioResult;
        fn AAudioStreamBuilder_setSampleRate(builder: *mut AAudioStreamBuilder, sample_rate: i32) -> AaudioResult;
        fn AAudioStreamBuilder_setChannelCount(builder: *mut AAudioStreamBuilder, channel_count: i32) -> AaudioResult;
        fn AAudioStreamBuilder_setFormat(builder: *mut AAudioStreamBuilder, format: i32) -> AaudioResult;
        fn AAudioStreamBuilder_openStream(
            builder: *mut AAudioStreamBuilder,
            stream: *mut *mut AAudioStream,
        ) -> AaudioResult;
        fn AAudioStreamBuilder_delete(builder: *mut AAudioStreamBuilder);
        fn AAudioStream_requestStart(stream: *mut AAudioStream) -> AaudioResult;
        fn AAudioStream_write(
            stream: *mut AAudioStream,
            buffer: *const c_void,
            num_frames: i32,
            timeout_nanoseconds: i64,
        ) -> c_int;
        fn AAudioStream_requestStop(stream: *mut AAudioStream) -> AaudioResult;
        fn AAudioStream_close(stream: *mut AAudioStream) -> AaudioResult;
    }

    pub fn open_stream(sample_rate: u32, channels: u16) -> Result<usize, String> {
        unsafe {
            let mut builder: *mut AAudioStreamBuilder = ptr::null_mut();
            let r = AAudioStreamBuilder_create(&mut builder);
            if r != AAUDIO_OK || builder.is_null() {
                return Err(format!("AAudioStreamBuilder_create failed: {r}"));
            }
            let mut check = |r: AaudioResult| -> Result<(), String> {
                if r == AAUDIO_OK { Ok(()) } else { Err(format!("AAudio builder config failed: {r}")) }
            };
            let result = (|| {
                check(AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT))?;
                check(AAudioStreamBuilder_setSampleRate(builder, sample_rate as i32))?;
                check(AAudioStreamBuilder_setChannelCount(builder, channels as i32))?;
                check(AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT))?;
                let mut stream: *mut AAudioStream = ptr::null_mut();
                check(AAudioStreamBuilder_openStream(builder, &mut stream))?;
                if stream.is_null() {
                    return Err("AAudioStreamBuilder_openStream returned null".to_string());
                }
                Ok(stream as usize)
            })();
            AAudioStreamBuilder_delete(builder);
            result
        }
    }

    pub fn write_and_close(stream_addr: usize, clip: AudioClip, stop: Arc<AtomicBool>) {
        let stream = stream_addr as *mut AAudioStream;
        unsafe {
            if AAudioStream_requestStart(stream) != AAUDIO_OK {
                AAudioStream_close(stream);
                return;
            }
            let channels = clip.channels as usize;
            let total = clip.samples.len();
            let mut offset = 0usize;
            while offset < total && !stop.load(Ordering::Relaxed) {
                let frames = ((total - offset) / channels).min(1024);
                if frames == 0 {
                    break;
                }
                let ptr = clip.samples[offset..].as_ptr() as *const c_void;
                let written = AAudioStream_write(stream, ptr, frames as i32, 100_000_000);
                if written < 0 {
                    break;
                }
                if written == 0 {
                    continue;
                }
                offset += written as usize * channels;
            }
            AAudioStream_requestStop(stream);
            AAudioStream_close(stream);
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
}
