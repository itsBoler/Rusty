//! wgpu bring-up for Rusty graphics programs (enabled with the `wgpu` feature).
//!
//! Rusty owns the Android `ANativeWindow`; this module builds a wgpu instance,
//! adapter, device/queue and surface from it, and exposes a minimal frame API
//! (clear and an animated triangle). Prefers Vulkan and falls back to GLES.

use std::ffi::c_void;
use std::ptr::NonNull;
use std::time::{Duration, Instant};

use crate::HostWindow;

const TRIANGLE_WGSL: &str = r#"
struct Uniforms {
    angle: f32,
};
@group(0) @binding(0) var<uniform> u: Uniforms;

@vertex
fn vs(@builtin(vertex_index) index: u32) -> @builtin(position) vec4<f32> {
    var positions = array<vec2<f32>, 3>(
        vec2<f32>( 0.0,  0.7),
        vec2<f32>(-0.6, -0.5),
        vec2<f32>( 0.6, -0.5),
    );
    let a = u.angle;
    let c = cos(a);
    let s = sin(a);
    let p = positions[index];
    let rotated = vec2<f32>(p.x * c - p.y * s, p.x * s + p.y * c);
    return vec4<f32>(rotated, 0.0, 1.0);
}

@fragment
fn fs() -> @location(0) vec4<f32> {
    return vec4<f32>(1.0, 0.62, 0.22, 1.0);
}
"#;

/// Device limits: GLES/WebGL2 fallback uses conservative downlevel limits; native
/// Vulkan/other backends use wgpu defaults.
fn required_limits(backend: wgpu::Backend, adapter_limits: &wgpu::Limits) -> wgpu::Limits {
    if backend == wgpu::Backend::Gl {
        wgpu::Limits::downlevel_webgl2_defaults().using_resolution(adapter_limits.clone())
    } else {
        wgpu::Limits::default()
    }
}

/// A live wgpu context bound to Rusty's surface.
pub struct Context {
    pub device: wgpu::Device,
    pub queue: wgpu::Queue,
    surface: wgpu::Surface<'static>,
    config: wgpu::SurfaceConfiguration,
    pipeline: Option<wgpu::RenderPipeline>,
    bind_group: Option<wgpu::BindGroup>,
    uniform: Option<wgpu::Buffer>,
    angle: f32,
    /// Seconds elapsed since the previous frame (clamped to 0.25s).
    pub dt: f32,
    /// Touch events received since the previous frame, in surface pixels.
    pub touches: Vec<crate::TouchEvent>,
}

impl Context {
    /// Create the context from the host-provided native window.
    pub fn new(window: HostWindow) -> Result<Context, String> {
        let instance = wgpu::Instance::new(wgpu::InstanceDescriptor {
            backends: wgpu::Backends::VULKAN | wgpu::Backends::GL,
            ..wgpu::InstanceDescriptor::new_without_display_handle()
        });

        let handle = wgpu::rwh::AndroidNdkWindowHandle::new(
            NonNull::new(window.native_window as *mut c_void).ok_or("null native window")?,
        );
        let target = wgpu::SurfaceTargetUnsafe::RawHandle {
            raw_window_handle: wgpu::rwh::RawWindowHandle::AndroidNdk(handle),
            raw_display_handle: Some(wgpu::rwh::RawDisplayHandle::Android(
                wgpu::rwh::AndroidDisplayHandle::new(),
            )),
        };
        // SAFETY: the host guarantees the native window is valid for the surface's life.
        let surface = unsafe { instance.create_surface_unsafe(target) }
            .map_err(|e| format!("create_surface: {e}"))?;

        let adapter = pollster::block_on(instance.request_adapter(&wgpu::RequestAdapterOptions {
            power_preference: wgpu::PowerPreference::HighPerformance,
            compatible_surface: Some(&surface),
            force_fallback_adapter: false,
            apply_limit_buckets: false,
        }))
        .map_err(|e| format!("request_adapter: {e}"))?;

        let device_descriptor = wgpu::DeviceDescriptor {
            label: Some("rusty-device"),
            required_limits: required_limits(adapter.get_info().backend, &adapter.limits()),
            ..Default::default()
        };
        let (device, queue) = pollster::block_on(adapter.request_device(&device_descriptor))
            .map_err(|e| format!("request_device: {e}"))?;

        let config = surface
            .get_default_config(&adapter, window.width.max(1), window.height.max(1))
            .ok_or("surface has no default configuration")?;
        surface.configure(&device, &config);

        Ok(Context {
            device,
            queue,
            surface,
            config,
            pipeline: None,
            bind_group: None,
            uniform: None,
            angle: 0.0,
            dt: 0.0,
            touches: Vec::new(),
        })
    }

    /// The current surface configuration.
    pub fn config(&self) -> &wgpu::SurfaceConfiguration {
        &self.config
    }

    /// The surface format frames are rendered into.
    pub fn format(&self) -> wgpu::TextureFormat {
        self.config.format
    }

    /// Reconfigure the surface after a resize.
    pub fn resize(&mut self, width: u32, height: u32) {
        if width > 0 && height > 0 {
            self.config.width = width;
            self.config.height = height;
            self.surface.configure(&self.device, &self.config);
        }
    }

    fn ensure_pipeline(&mut self) {
        if self.pipeline.is_some() {
            return;
        }
        let uniform = self.device.create_buffer(&wgpu::BufferDescriptor {
            label: Some("rusty-triangle-uniform"),
            size: 16,
            usage: wgpu::BufferUsages::UNIFORM | wgpu::BufferUsages::COPY_DST,
            mapped_at_creation: false,
        });
        let bind_group_layout =
            self.device
                .create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
                    label: Some("rusty-triangle-bgl"),
                    entries: &[wgpu::BindGroupLayoutEntry {
                        binding: 0,
                        visibility: wgpu::ShaderStages::VERTEX,
                        ty: wgpu::BindingType::Buffer {
                            ty: wgpu::BufferBindingType::Uniform,
                            has_dynamic_offset: false,
                            min_binding_size: None,
                        },
                        count: None,
                    }],
                });
        let bind_group = self.device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("rusty-triangle-bg"),
            layout: &bind_group_layout,
            entries: &[wgpu::BindGroupEntry {
                binding: 0,
                resource: uniform.as_entire_binding(),
            }],
        });
        let shader = self.device.create_shader_module(wgpu::ShaderModuleDescriptor {
            label: Some("rusty-triangle-shader"),
            source: wgpu::ShaderSource::Wgsl(TRIANGLE_WGSL.into()),
        });
        let layout = self
            .device
            .create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
                label: Some("rusty-triangle-layout"),
                bind_group_layouts: &[Some(&bind_group_layout)],
                immediate_size: 0,
            });
        let pipeline = self
            .device
            .create_render_pipeline(&wgpu::RenderPipelineDescriptor {
                label: Some("rusty-triangle-pipeline"),
                layout: Some(&layout),
                vertex: wgpu::VertexState {
                    module: &shader,
                    entry_point: Some("vs"),
                    compilation_options: Default::default(),
                    buffers: &[],
                },
                fragment: Some(wgpu::FragmentState {
                    module: &shader,
                    entry_point: Some("fs"),
                    compilation_options: Default::default(),
                    targets: &[Some(self.config.format.into())],
                }),
                primitive: wgpu::PrimitiveState::default(),
                depth_stencil: None,
                multisample: wgpu::MultisampleState::default(),
                multiview_mask: None,
                cache: None,
            });
        self.pipeline = Some(pipeline);
        self.bind_group = Some(bind_group);
        self.uniform = Some(uniform);
    }

    /// Acquire the next surface texture, reconfiguring after an outdated/lost surface.
    fn acquire_frame(&mut self) -> Result<wgpu::SurfaceTexture, String> {
        for attempt in 0..4 {
            match self.surface.get_current_texture() {
                wgpu::CurrentSurfaceTexture::Success(texture)
                | wgpu::CurrentSurfaceTexture::Suboptimal(texture) => return Ok(texture),
                wgpu::CurrentSurfaceTexture::Outdated | wgpu::CurrentSurfaceTexture::Lost => {
                    self.surface.configure(&self.device, &self.config);
                    if attempt == 3 {
                        return Err("surface outdated or lost".to_string());
                    }
                    continue;
                }
                wgpu::CurrentSurfaceTexture::Timeout => return Err("surface timeout".to_string()),
                wgpu::CurrentSurfaceTexture::Occluded => return Err("surface occluded".to_string()),
                wgpu::CurrentSurfaceTexture::Validation => {
                    return Err("surface validation error".to_string());
                }
            }
        }
        Err("surface unavailable".to_string())
    }

    /// Render one frame with a custom draw callback.
    ///
    /// Rusty acquires the current surface texture, creates its view and a command encoder,
    /// calls `draw(&view, &mut encoder)`, then submits and presents the frame. This avoids
    /// requiring programs to touch the raw surface or build their own swapchain.
    pub fn render<F>(&mut self, draw: F) -> Result<(), String>
    where
        F: FnOnce(&wgpu::TextureView, &mut wgpu::CommandEncoder),
    {
        let frame = self.acquire_frame()?;
        let view = frame.texture.create_view(&wgpu::TextureViewDescriptor::default());
        let mut encoder = self.device.create_command_encoder(&wgpu::CommandEncoderDescriptor {
            label: Some("rusty-frame"),
        });
        draw(&view, &mut encoder);
        self.queue.submit(std::iter::once(encoder.finish()));
        self.queue.present(frame);
        Ok(())
    }

    /// Render one frame: acquire a texture and clear it to `color`.
    pub fn render_clear(&mut self, color: wgpu::Color) -> Result<(), String> {
        self.render(|view, encoder| {
            let _pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("rusty-clear-pass"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view,
                    depth_slice: None,
                    resolve_target: None,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(color),
                        store: wgpu::StoreOp::Store,
                    },
                })],
                depth_stencil_attachment: None,
                timestamp_writes: None,
                occlusion_query_set: None,
                multiview_mask: None,
            });
        })
    }

    /// Clear the frame to an RGBA colour (`a` defaults to 1.0).
    pub fn clear(&mut self, r: f64, g: f64, b: f64) -> Result<(), String> {
        self.render_clear(wgpu::Color { r, g, b, a: 1.0 })
    }

    /// Render one frame: dark background + an animated (rotating) triangle.
    pub fn render_triangle(&mut self) -> Result<(), String> {
        self.ensure_pipeline();
        self.angle += 0.02;
        let mut data = [0u8; 16];
        data[0..4].copy_from_slice(&self.angle.to_ne_bytes());
        self.queue
            .write_buffer(self.uniform.as_ref().expect("uniform"), 0, &data);

        let pipeline = self.pipeline.as_ref().expect("pipeline").clone();
        let bind_group = self.bind_group.as_ref().expect("bind group").clone();
        self.render(move |view, encoder| {
            let mut pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("rusty-triangle-pass"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view,
                    depth_slice: None,
                    resolve_target: None,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(wgpu::Color {
                            r: 0.06,
                            g: 0.06,
                            b: 0.09,
                            a: 1.0,
                        }),
                        store: wgpu::StoreOp::Store,
                    },
                })],
                depth_stencil_attachment: None,
                timestamp_writes: None,
                occlusion_query_set: None,
                multiview_mask: None,
            });
            pass.set_pipeline(&pipeline);
            pass.set_bind_group(0, &bind_group, &[]);
            pass.draw(0..3, 0..1);
        })
    }
}

/// Bounded frame-time recorder for M4 (render callback duration + start-to-start
/// frame interval over a fixed measurement window). Writes a small JSON file when
/// `RUSTY_GFX_STATS_PATH` is set; a Drop guard flushes partial stats on panic.
struct GfxStats {
    path: Option<String>,
    window_ms: u64,
    width: u32,
    height: u32,
    first_start: Option<Instant>,
    prev_start: Option<Instant>,
    last_start: Option<Instant>,
    renders: Vec<f64>,
    intervals: Vec<f64>,
    frames: u32,
    window_complete: bool,
    written: bool,
    last_partial: Option<Instant>,
}

impl GfxStats {
    fn from_env(width: u32, height: u32) -> Self {
        let path = std::env::var("RUSTY_GFX_STATS_PATH")
            .ok()
            .filter(|p| !p.is_empty());
        let window_ms = std::env::var("RUSTY_GFX_WINDOW_MS")
            .ok()
            .and_then(|v| v.trim().parse::<u64>().ok())
            .unwrap_or(3000)
            .clamp(500, 10_000);
        Self {
            path,
            window_ms,
            width,
            height,
            first_start: None,
            prev_start: None,
            last_start: None,
            renders: Vec::new(),
            intervals: Vec::new(),
            frames: 0,
            window_complete: false,
            written: false,
            last_partial: None,
        }
    }

    fn enabled(&self) -> bool {
        self.path.is_some()
    }

    fn begin_frame(&mut self, start: Instant) {
        if !self.enabled() {
            return;
        }
        if self.first_start.is_none() {
            self.first_start = Some(start);
        }
        let first = self.first_start.unwrap_or(start);
        let window_end = first + Duration::from_millis(self.window_ms);
        if self.window_complete {
            return;
        }
        if start >= window_end {
            self.window_complete = true;
            self.write_stats(true);
            return;
        }
        // Publish partial samples so the visible viewport can show frame stats (and
        // know the first frame arrived) before the measurement window completes.
        if start.duration_since(first) >= Duration::from_millis(300) {
            let due = self
                .last_partial
                .map(|t| start.duration_since(t) >= Duration::from_millis(300))
                .unwrap_or(true);
            if due {
                self.last_partial = Some(start);
                self.write_stats(false);
            }
        }
        if let Some(prev) = self.prev_start {
            let interval_ms = start.duration_since(prev).as_secs_f64() * 1000.0;
            if self.intervals.len() < 100_000 {
                self.intervals.push(interval_ms);
            }
        }
        self.prev_start = Some(start);
        self.last_start = Some(start);
    }

    fn end_frame(&mut self, start: Instant, elapsed: Duration) {
        if !self.enabled() || self.window_complete {
            return;
        }
        let render_ms = elapsed.as_secs_f64() * 1000.0;
        if self.renders.len() < 100_000 {
            self.renders.push(render_ms);
        }
        self.frames += 1;
        let _ = start;
    }

    fn finish(&mut self) {
        if self.enabled() && !self.written {
            self.write_stats(self.window_complete);
        }
    }

    fn write_stats(&mut self, complete: bool) {
        let Some(path) = self.path.clone() else { return };
        let actual_ms = match (self.first_start, self.last_start) {
            (Some(first), Some(last)) => last.duration_since(first).as_secs_f64() * 1000.0,
            _ => 0.0,
        };
        let window_secs = if complete && self.window_ms > 0 {
            self.window_ms as f64 / 1000.0
        } else {
            (actual_ms / 1000.0).max(0.001)
        };
        let fps = self.intervals.len() as f64 / window_secs;
        let interval = stats_json(&self.intervals);
        let render = stats_json(&self.renders);
        let json = format!(
            "{{\"version\":1,\"width\":{},\"height\":{},\"measurementWindowMs\":{},\"windowMs\":{:.3},\"windowComplete\":{},\"frames\":{},\"intervals\":{},\"fps\":{:.3},\"interval\":{},\"render\":{},\"sampled\":{},\"dropped\":0}}\n",
            self.width,
            self.height,
            self.window_ms,
            if complete { self.window_ms as f64 } else { actual_ms },
            if complete { "true" } else { "false" },
            self.frames,
            self.intervals.len(),
            fps,
            interval,
            render,
            self.renders.len()
        );
        let tmp = format!("{path}.tmp");
        if std::fs::write(&tmp, json).is_ok() {
            let _ = std::fs::rename(&tmp, &path);
        }
        self.written = complete;
    }
}

fn stats_json(samples: &[f64]) -> String {
    if samples.is_empty() {
        return "{\"minMs\":0,\"avgMs\":0,\"maxMs\":0,\"p50Ms\":0,\"p90Ms\":0,\"p99Ms\":0}".to_string();
    }
    let mut sorted = samples.to_vec();
    sorted.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
    let sum: f64 = sorted.iter().sum();
    let avg = sum / sorted.len() as f64;
    let pct = |p: f64| -> f64 {
        let rank = ((p / 100.0) * sorted.len() as f64).ceil() as isize - 1;
        let idx = rank.clamp(0, sorted.len() as isize - 1) as usize;
        sorted[idx]
    };
    format!(
        "{{\"minMs\":{:.3},\"avgMs\":{:.3},\"maxMs\":{:.3},\"p50Ms\":{:.3},\"p90Ms\":{:.3},\"p99Ms\":{:.3}}}",
        sorted[0],
        avg,
        sorted[sorted.len() - 1],
        pct(50.0),
        pct(90.0),
        pct(99.0)
    )
}

impl Drop for GfxStats {
    fn drop(&mut self) {
        self.finish();
    }
}

/// Run the wgpu loop: builds the context from the host window, then calls `render`
/// each frame until stopped, applying resize/pause/destroy events.
pub fn run_wgpu<F: FnMut(&mut Context)>(mut render: F) -> i32 {
    let window = match crate::host_window() {
        Some(w) => w,
        None => {
            eprintln!("rusty: no host window provided");
            crate::record_result("wgpu failed: no host window");
            return 1;
        }
    };
    crate::reset_run_state();
    let mut context = match Context::new(window) {
        Ok(context) => context,
        Err(error) => {
            eprintln!("rusty: wgpu init failed: {error}");
            crate::record_result(&format!("wgpu init failed: {error}"));
            return 2;
        }
    };
    let mut stats = GfxStats::from_env(window.width, window.height);
    let mut last_frame = Instant::now();
    while !crate::stop_requested() {
        if let Some((w, h)) = crate::take_pending_size() {
            context.resize(w, h);
        }
        if crate::is_paused() {
            std::thread::sleep(std::time::Duration::from_millis(16));
            last_frame = Instant::now();
            continue;
        }
        let frame_start = Instant::now();
        context.dt = frame_start
            .duration_since(last_frame)
            .as_secs_f32()
            .min(crate::MAX_DELTA_SECONDS);
        last_frame = frame_start;
        context.touches = crate::take_touch_events();
        stats.begin_frame(frame_start);
        render(&mut context);
        stats.end_frame(frame_start, frame_start.elapsed());
        crate::count_frame();
        if crate::frames_rendered() % 30 == 0 {
            crate::heartbeat();
        }
    }
    stats.finish();
    crate::record_result(&format!("ok frames={}", crate::frames_rendered()));
    0
}


#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gles_uses_downlevel_webgl2_limits() {
        let adapter = wgpu::Limits::default();
        let gl = required_limits(wgpu::Backend::Gl, &adapter);
        let expected = wgpu::Limits::downlevel_webgl2_defaults().using_resolution(adapter.clone());
        assert_eq!(gl, expected);
        let vk = required_limits(wgpu::Backend::Vulkan, &adapter);
        assert_eq!(vk, wgpu::Limits::default());
    }
}
