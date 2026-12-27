use rusty::wgpu;

const SHADER: &str = r#"
struct VertexIn {
    @location(0) position: vec3<f32>,
    @location(1) color: vec4<f32>,
};

struct VertexOut {
    @builtin(position) clip_position: vec4<f32>,
    @location(0) color: vec4<f32>,
};

@vertex
fn vs_main(in: VertexIn) -> VertexOut {
    var out: VertexOut;
    out.clip_position = vec4<f32>(in.position, 1.0);
    out.color = in.color;
    return out;
}

@fragment
fn fs_main(in: VertexOut) -> @location(0) vec4<f32> {
    return in.color;
}
"#;

// Two overlapping triangles at different depths (near/far) so the depth buffer is visible.
const VERTICES: &[f32] = &[
    // Far triangle (z = 0.7, red)
    -0.1, -0.1, 0.7, 0.9, 0.2, 0.2, 1.0,
    0.7, -0.1, 0.7, 0.9, 0.2, 0.2, 1.0,
    0.3, 0.6, 0.7, 0.9, 0.2, 0.2, 1.0,
    // Near triangle (z = 0.3, green) overlaps the far one
    -0.7, -0.6, 0.3, 0.2, 0.9, 0.4, 1.0,
    0.1, -0.6, 0.3, 0.2, 0.9, 0.4, 1.0,
    -0.3, 0.0, 0.3, 0.2, 0.9, 0.4, 1.0,
];

struct RenderState {
    pipeline: wgpu::RenderPipeline,
    vertex_buffer: wgpu::Buffer,
    depth_format: wgpu::TextureFormat,
    depth_size: (u32, u32),
    depth_view: wgpu::TextureView,
}

fn create_depth(device: &wgpu::Device, width: u32, height: u32, format: wgpu::TextureFormat) -> wgpu::TextureView {
    let texture = device.create_texture(&wgpu::TextureDescriptor {
        label: Some("rusty-depth"),
        size: wgpu::Extent3d {
            width: width.max(1),
            height: height.max(1),
            depth_or_array_layers: 1,
        },
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
        texture_binding_view_dimension: None,
        view_formats: &[],
    });
    texture.create_view(&wgpu::TextureViewDescriptor::default())
}

fn main() {
    let mut state: Option<RenderState> = None;
    let code = rusty::gfx::run_wgpu(|ctx| {
        if state.is_none() {
            let shader = ctx.device.create_shader_module(wgpu::ShaderModuleDescriptor {
                label: Some("rusty-depth-shader"),
                source: wgpu::ShaderSource::Wgsl(SHADER.into()),
            });
            let vertex_buffer = ctx.device.create_buffer(&wgpu::BufferDescriptor {
                label: Some("rusty-depth-vertices"),
                size: (VERTICES.len() * 4) as u64,
                usage: wgpu::BufferUsages::VERTEX | wgpu::BufferUsages::COPY_DST,
                mapped_at_creation: false,
            });
            let vertex_bytes: Vec<u8> = VERTICES.iter().flat_map(|v| v.to_ne_bytes()).collect();
            ctx.queue.write_buffer(&vertex_buffer, 0, &vertex_bytes);
            let depth_format = wgpu::TextureFormat::Depth24Plus;
            let layout = ctx.device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
                label: Some("rusty-depth-layout"),
                bind_group_layouts: &[],
                immediate_size: 0,
            });
            let attributes = [
                wgpu::VertexAttribute {
                    offset: 0,
                    shader_location: 0,
                    format: wgpu::VertexFormat::Float32x3,
                },
                wgpu::VertexAttribute {
                    offset: 12,
                    shader_location: 1,
                    format: wgpu::VertexFormat::Float32x4,
                },
            ];
            let pipeline = ctx.device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
                label: Some("rusty-depth-pipeline"),
                layout: Some(&layout),
                vertex: wgpu::VertexState {
                    module: &shader,
                    entry_point: Some("vs_main"),
                    compilation_options: Default::default(),
                    buffers: &[Some(wgpu::VertexBufferLayout {
                        array_stride: 28,
                        step_mode: wgpu::VertexStepMode::Vertex,
                        attributes: &attributes,
                    })],
                },
                fragment: Some(wgpu::FragmentState {
                    module: &shader,
                    entry_point: Some("fs_main"),
                    compilation_options: Default::default(),
                    targets: &[Some(ctx.format().into())],
                }),
                primitive: wgpu::PrimitiveState::default(),
                depth_stencil: Some(wgpu::DepthStencilState {
                    format: depth_format,
                    depth_write_enabled: Some(true),
                    depth_compare: Some(wgpu::CompareFunction::Less),
                    stencil: wgpu::StencilState::default(),
                    bias: wgpu::DepthBiasState::default(),
                }),
                multisample: wgpu::MultisampleState::default(),
                multiview_mask: None,
                cache: None,
            });
            let cfg = ctx.config();
            let depth_view = create_depth(&ctx.device, cfg.width, cfg.height, depth_format);
            state = Some(RenderState {
                pipeline,
                vertex_buffer,
                depth_format,
                depth_size: (cfg.width, cfg.height),
                depth_view,
            });
        }
        let s = state.as_mut().unwrap();
        let (width, height) = (ctx.config().width, ctx.config().height);
        if s.depth_size != (width, height) {
            s.depth_view = create_depth(&ctx.device, width, height, s.depth_format);
            s.depth_size = (width, height);
        }
        let depth_view = s.depth_view.clone();
        let pipeline = s.pipeline.clone();
        let vertex_buffer = s.vertex_buffer.clone();
        let _ = ctx.render(move |view, encoder| {
            let mut pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("rusty-depth-pass"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view,
                    depth_slice: None,
                    resolve_target: None,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(wgpu::Color { r: 0.05, g: 0.06, b: 0.09, a: 1.0 }),
                        store: wgpu::StoreOp::Store,
                    },
                })],
                depth_stencil_attachment: Some(wgpu::RenderPassDepthStencilAttachment {
                    view: &depth_view,
                    depth_ops: Some(wgpu::Operations {
                        load: wgpu::LoadOp::Clear(1.0),
                        store: wgpu::StoreOp::Store,
                    }),
                    stencil_ops: None,
                }),
                timestamp_writes: None,
                occlusion_query_set: None,
                multiview_mask: None,
            });
            pass.set_pipeline(&pipeline);
            pass.set_vertex_buffer(0, vertex_buffer.slice(..));
            pass.draw(0..6, 0..1);
        });
        std::thread::sleep(std::time::Duration::from_millis(16));
    });
    if let Ok(path) = std::env::var("RUSTY_RESULT_PATH") {
        let _ = std::fs::write(&path, format!("code={code} frames={}\n", rusty::frames_rendered()));
    }
}
