//! wgpu bring-up for Rusty graphics programs (enabled with the `wgpu` feature).
//!
//! Rusty owns the Android `ANativeWindow`; this module builds a wgpu instance,
//! adapter, device/queue and surface from it, and exposes a minimal frame API.
//! Prefers Vulkan and falls back to GLES (the emulator's SwiftShader exposes GLES).

use std::ffi::c_void;
use std::ptr::NonNull;

use crate::HostWindow;

/// A live wgpu context bound to Rusty's surface.
pub struct Context {
    pub device: wgpu::Device,
    pub queue: wgpu::Queue,
    surface: wgpu::Surface<'static>,
    config: wgpu::SurfaceConfiguration,
}

impl Context {
    /// Create the context from the host-provided native window.
    pub fn new(window: HostWindow) -> Result<Context, String> {
        let instance = wgpu::Instance::new(wgpu::InstanceDescriptor {
            backends: wgpu::Backends::VULKAN | wgpu::Backends::GL,
            ..Default::default()
        });

        let handle = wgpu::rwh::AndroidNdkWindowHandle::new(
            NonNull::new(window.native_window as *mut c_void).ok_or("null native window")?,
        );
        let target = wgpu::SurfaceTargetUnsafe::RawHandle {
            raw_window_handle: wgpu::rwh::RawWindowHandle::AndroidNdk(handle),
            raw_display_handle: wgpu::rwh::RawDisplayHandle::Android(
                wgpu::rwh::AndroidDisplayHandle::new(),
            ),
        };
        // SAFETY: the host guarantees the native window is valid for the surface's life.
        let surface = unsafe { instance.create_surface_unsafe(target) }
            .map_err(|e| format!("create_surface: {e}"))?;

        let adapter = pollster::block_on(instance.request_adapter(&wgpu::RequestAdapterOptions {
            power_preference: wgpu::PowerPreference::HighPerformance,
            compatible_surface: Some(&surface),
            force_fallback_adapter: false,
        }))
        .ok_or_else(|| "request_adapter: no Vulkan/GLES adapter available".to_string())?;

        let (device, queue) = pollster::block_on(
            adapter.request_device(&wgpu::DeviceDescriptor::default(), None),
        )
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
        })
    }

    /// The current surface configuration.
    pub fn config(&self) -> &wgpu::SurfaceConfiguration {
        &self.config
    }

    /// Reconfigure the surface after a resize.
    pub fn resize(&mut self, width: u32, height: u32) {
        if width > 0 && height > 0 {
            self.config.width = width;
            self.config.height = height;
            self.surface.configure(&self.device, &self.config);
        }
    }

    /// Render one frame: acquire a texture and clear it to `color`.
    pub fn render_clear(&mut self, color: wgpu::Color) -> Result<(), String> {        let frame = self
            .surface
            .get_current_texture()
            .map_err(|e| format!("get_current_texture: {e}"))?;
        let view = frame.texture.create_view(&wgpu::TextureViewDescriptor::default());
        let mut encoder = self
            .device
            .create_command_encoder(&wgpu::CommandEncoderDescriptor { label: Some("rusty-clear") });
        {
            let _pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("rusty-clear-pass"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view: &view,
                    resolve_target: None,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(color),
                        store: wgpu::StoreOp::Store,
                    },
                })],
                depth_stencil_attachment: None,
                timestamp_writes: None,
                occlusion_query_set: None,
            });
        }
        self.queue.submit(std::iter::once(encoder.finish()));
        frame.present();
        Ok(())
    }

    /// Clear the frame to an RGBA colour (`a` defaults to 1.0).
    pub fn clear(&mut self, r: f64, g: f64, b: f64) -> Result<(), String> {
        self.render_clear(wgpu::Color { r, g, b, a: 1.0 })
    }
}

/// Run the wgpu loop: builds the context from the host window, then calls `render`
/// each frame until stopped, applying resize/pause/destroy events.
pub fn run_wgpu<F: FnMut(&mut Context)>(mut render: F) -> i32 {
    let window = match crate::host_window() {
        Some(w) => w,
        None => {
            eprintln!("rusty: no host window provided");
            return 1;
        }
    };
    crate::reset_run_state();
    let mut context = match Context::new(window) {
        Ok(context) => context,
        Err(error) => {
            eprintln!("rusty: wgpu init failed: {error}");
            return 2;
        }
    };
    while !crate::stop_requested() {
        if let Some((w, h)) = crate::take_pending_size() {
            context.resize(w, h);
        }
        if crate::is_paused() {
            std::thread::sleep(std::time::Duration::from_millis(16));
            continue;
        }
        render(&mut context);
        crate::count_frame();
    }
    0
}
