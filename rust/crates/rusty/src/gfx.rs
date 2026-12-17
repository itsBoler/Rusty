//! wgpu bring-up for Rusty graphics programs (enabled with the `wgpu` feature).
//!
//! Rusty owns the Android `ANativeWindow`; this module builds a wgpu instance,
//! adapter, device/queue and surface from it, and exposes a minimal frame API
//! (clear and an animated triangle). Prefers Vulkan and falls back to GLES.

use std::ffi::c_void;
use std::ptr::NonNull;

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
            pipeline: None,
            bind_group: None,
            uniform: None,
            angle: 0.0,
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
                bind_group_layouts: &[&bind_group_layout],
                push_constant_ranges: &[],
            });
        let pipeline = self
            .device
            .create_render_pipeline(&wgpu::RenderPipelineDescriptor {
                label: Some("rusty-triangle-pipeline"),
                layout: Some(&layout),
                vertex: wgpu::VertexState {
                    module: &shader,
                    entry_point: "vs",
                    compilation_options: Default::default(),
                    buffers: &[],
                },
                fragment: Some(wgpu::FragmentState {
                    module: &shader,
                    entry_point: "fs",
                    compilation_options: Default::default(),
                    targets: &[Some(self.config.format.into())],
                }),
                primitive: wgpu::PrimitiveState::default(),
                depth_stencil: None,
                multisample: wgpu::MultisampleState::default(),
                multiview: None,
            });
        self.pipeline = Some(pipeline);
        self.bind_group = Some(bind_group);
        self.uniform = Some(uniform);
    }

    /// Render one frame: acquire a texture and clear it to `color`.
    pub fn render_clear(&mut self, color: wgpu::Color) -> Result<(), String> {
        let frame = self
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

    /// Render one frame: dark background + an animated (rotating) triangle.
    pub fn render_triangle(&mut self) -> Result<(), String> {
        self.ensure_pipeline();
        self.angle += 0.02;
        let mut data = [0u8; 16];
        data[0..4].copy_from_slice(&self.angle.to_ne_bytes());
        self.queue
            .write_buffer(self.uniform.as_ref().expect("uniform"), 0, &data);

        let pipeline = self.pipeline.as_ref().expect("pipeline");
        let bind_group = self.bind_group.as_ref().expect("bind group");
        let frame = self
            .surface
            .get_current_texture()
            .map_err(|e| format!("get_current_texture: {e}"))?;
        let view = frame.texture.create_view(&wgpu::TextureViewDescriptor::default());
        let mut encoder = self.device.create_command_encoder(&wgpu::CommandEncoderDescriptor {
            label: Some("rusty-triangle"),
        });
        {
            let mut pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("rusty-triangle-pass"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view: &view,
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
            });
            pass.set_pipeline(pipeline);
            pass.set_bind_group(0, bind_group, &[]);
            pass.draw(0..3, 0..1);
        }
        self.queue.submit(std::iter::once(encoder.finish()));
        frame.present();
        Ok(())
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
        if crate::frames_rendered() % 30 == 0 {
            crate::heartbeat();
        }
    }
    crate::record_result(&format!("ok frames={}", crate::frames_rendered()));
    0
}
