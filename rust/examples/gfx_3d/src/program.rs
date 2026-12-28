use std::collections::HashMap;

use rusty::wgpu;

const SHADER: &str = r#"
struct Uniforms {
    view_proj: mat4x4<f32>,
};
@group(0) @binding(0) var<uniform> u: Uniforms;

struct VertexIn {
    @location(0) position: vec3<f32>,
    @location(1) color: vec3<f32>,
};

struct VertexOut {
    @builtin(position) clip_position: vec4<f32>,
    @location(0) color: vec3<f32>,
};

@vertex
fn vs_main(in: VertexIn) -> VertexOut {
    var out: VertexOut;
    out.clip_position = u.view_proj * vec4<f32>(in.position, 1.0);
    out.color = in.color;
    return out;
}

@fragment
fn fs_main(in: VertexOut) -> @location(0) vec4<f32> {
    return vec4<f32>(in.color, 1.0);
}
"#;

const CUBE: &[[f32; 6]] = &[
    // front (+z), red
    [-0.5, -0.5,  0.5, 0.90, 0.22, 0.22], [ 0.5, -0.5,  0.5, 0.90, 0.22, 0.22], [ 0.5,  0.5,  0.5, 0.90, 0.22, 0.22],
    [-0.5, -0.5,  0.5, 0.90, 0.22, 0.22], [ 0.5,  0.5,  0.5, 0.90, 0.22, 0.22], [-0.5,  0.5,  0.5, 0.90, 0.22, 0.22],
    // back (-z), green
    [ 0.5, -0.5, -0.5, 0.25, 0.80, 0.35], [-0.5, -0.5, -0.5, 0.25, 0.80, 0.35], [-0.5,  0.5, -0.5, 0.25, 0.80, 0.35],
    [ 0.5, -0.5, -0.5, 0.25, 0.80, 0.35], [-0.5,  0.5, -0.5, 0.25, 0.80, 0.35], [ 0.5,  0.5, -0.5, 0.25, 0.80, 0.35],
    // left (-x), blue
    [-0.5, -0.5, -0.5, 0.25, 0.45, 0.90], [-0.5, -0.5,  0.5, 0.25, 0.45, 0.90], [-0.5,  0.5,  0.5, 0.25, 0.45, 0.90],
    [-0.5, -0.5, -0.5, 0.25, 0.45, 0.90], [-0.5,  0.5,  0.5, 0.25, 0.45, 0.90], [-0.5,  0.5, -0.5, 0.25, 0.45, 0.90],
    // right (+x), yellow
    [ 0.5, -0.5,  0.5, 0.95, 0.80, 0.25], [ 0.5, -0.5, -0.5, 0.95, 0.80, 0.25], [ 0.5,  0.5, -0.5, 0.95, 0.80, 0.25],
    [ 0.5, -0.5,  0.5, 0.95, 0.80, 0.25], [ 0.5,  0.5, -0.5, 0.95, 0.80, 0.25], [ 0.5,  0.5,  0.5, 0.95, 0.80, 0.25],
    // top (+y), cyan
    [-0.5,  0.5,  0.5, 0.25, 0.85, 0.90], [ 0.5,  0.5,  0.5, 0.25, 0.85, 0.90], [ 0.5,  0.5, -0.5, 0.25, 0.85, 0.90],
    [-0.5,  0.5,  0.5, 0.25, 0.85, 0.90], [ 0.5,  0.5, -0.5, 0.25, 0.85, 0.90], [-0.5,  0.5, -0.5, 0.25, 0.85, 0.90],
    // bottom (-y), magenta
    [-0.5, -0.5, -0.5, 0.80, 0.30, 0.85], [ 0.5, -0.5, -0.5, 0.80, 0.30, 0.85], [ 0.5, -0.5,  0.5, 0.80, 0.30, 0.85],
    [-0.5, -0.5, -0.5, 0.80, 0.30, 0.85], [ 0.5, -0.5,  0.5, 0.80, 0.30, 0.85], [-0.5, -0.5,  0.5, 0.80, 0.30, 0.85],
];

fn create_depth(device: &wgpu::Device, width: u32, height: u32, format: wgpu::TextureFormat) -> wgpu::TextureView {
    let texture = device.create_texture(&wgpu::TextureDescriptor {
        label: Some("rusty-3d-depth"),
        size: wgpu::Extent3d { width: width.max(1), height: height.max(1), depth_or_array_layers: 1 },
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

// Column-major matrix (m[column][row]), depth 0..1 as wgpu expects.
fn perspective(aspect: f32, fov_y: f32, znear: f32, zfar: f32) -> [[f32; 4]; 4] {
    let f = 1.0 / (fov_y / 2.0).tan();
    [
        [f / aspect, 0.0, 0.0, 0.0],
        [0.0, f, 0.0, 0.0],
        [0.0, 0.0, zfar / (znear - zfar), -1.0],
        [0.0, 0.0, (znear * zfar) / (znear - zfar), 0.0],
    ]
}

fn look_at(eye: [f32; 3], target: [f32; 3], up: [f32; 3]) -> [[f32; 4]; 4] {
    let sub = |a: [f32; 3], b: [f32; 3]| [a[0] - b[0], a[1] - b[1], a[2] - b[2]];
    let dot = |a: [f32; 3], b: [f32; 3]| a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    let cross = |a: [f32; 3], b: [f32; 3]| [
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    ];
    let norm = |a: [f32; 3]| {
        let l = dot(a, a).sqrt().max(1e-6);
        [a[0] / l, a[1] / l, a[2] / l]
    };
    let f = norm(sub(target, eye));
    let s = norm(cross(f, up));
    let u = cross(s, f);
    [
        [s[0], u[0], -f[0], 0.0],
        [s[1], u[1], -f[1], 0.0],
        [s[2], u[2], -f[2], 0.0],
        [-dot(s, eye), -dot(u, eye), dot(f, eye), 1.0],
    ]
}

fn mul(a: [[f32; 4]; 4], b: [[f32; 4]; 4]) -> [[f32; 4]; 4] {
    let mut out = [[0.0f32; 4]; 4];
    for c in 0..4 {
        for r in 0..4 {
            out[c][r] = (0..4).map(|k| a[k][r] * b[c][k]).sum();
        }
    }
    out
}

fn flat(m: [[f32; 4]; 4]) -> [f32; 16] {
    let mut out = [0.0f32; 16];
    for c in 0..4 {
        for r in 0..4 {
            out[c * 4 + r] = m[c][r];
        }
    }
    out
}

struct Scene {
    pipeline: wgpu::RenderPipeline,
    bind_group: wgpu::BindGroup,
    uniform: wgpu::Buffer,
    vertex_buffer: wgpu::Buffer,
    depth_format: wgpu::TextureFormat,
    depth_size: (u32, u32),
    depth_view: wgpu::TextureView,
    yaw: f32,
    pitch: f32,
    distance: f32,
    active: HashMap<u32, (f32, f32)>,
    pinch: Option<f32>,
}

fn main() {
    let mut scene: Option<Scene> = None;
    let code = rusty::gfx::run_wgpu(|ctx| {
        if scene.is_none() {
            let shader = ctx.device.create_shader_module(wgpu::ShaderModuleDescriptor {
                label: Some("rusty-3d-shader"),
                source: wgpu::ShaderSource::Wgsl(SHADER.into()),
            });
            let uniform = ctx.device.create_buffer(&wgpu::BufferDescriptor {
                label: Some("rusty-3d-uniform"),
                size: 64,
                usage: wgpu::BufferUsages::UNIFORM | wgpu::BufferUsages::COPY_DST,
                mapped_at_creation: false,
            });
            let vertex_buffer = ctx.device.create_buffer(&wgpu::BufferDescriptor {
                label: Some("rusty-3d-vertices"),
                size: (CUBE.len() * 6 * 4) as u64,
                usage: wgpu::BufferUsages::VERTEX | wgpu::BufferUsages::COPY_DST,
                mapped_at_creation: false,
            });
            let bytes: Vec<u8> = CUBE.iter().flat_map(|v| v.iter()).flat_map(|f| f.to_ne_bytes()).collect();
            ctx.queue.write_buffer(&vertex_buffer, 0, &bytes);
            let bgl = ctx.device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
                label: Some("rusty-3d-bgl"),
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
            let bind_group = ctx.device.create_bind_group(&wgpu::BindGroupDescriptor {
                label: Some("rusty-3d-bg"),
                layout: &bgl,
                entries: &[wgpu::BindGroupEntry { binding: 0, resource: uniform.as_entire_binding() }],
            });
            let layout = ctx.device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
                label: Some("rusty-3d-layout"),
                bind_group_layouts: &[Some(&bgl)],
                immediate_size: 0,
            });
            let attributes = [
                wgpu::VertexAttribute { offset: 0, shader_location: 0, format: wgpu::VertexFormat::Float32x3 },
                wgpu::VertexAttribute { offset: 12, shader_location: 1, format: wgpu::VertexFormat::Float32x3 },
            ];
            let pipeline = ctx.device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
                label: Some("rusty-3d-pipeline"),
                layout: Some(&layout),
                vertex: wgpu::VertexState {
                    module: &shader,
                    entry_point: Some("vs_main"),
                    compilation_options: Default::default(),
                    buffers: &[Some(wgpu::VertexBufferLayout {
                        array_stride: 24,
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
                primitive: wgpu::PrimitiveState {
                    cull_mode: Some(wgpu::Face::Back),
                    ..Default::default()
                },
                depth_stencil: Some(wgpu::DepthStencilState {
                    format: wgpu::TextureFormat::Depth24Plus,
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
            let depth_format = wgpu::TextureFormat::Depth24Plus;
            let depth_view = create_depth(&ctx.device, cfg.width, cfg.height, depth_format);
            scene = Some(Scene {
                pipeline, bind_group, uniform, vertex_buffer, depth_format,
                depth_size: (cfg.width, cfg.height), depth_view,
                yaw: 0.6, pitch: 0.45, distance: 4.5,
                active: HashMap::new(), pinch: None,
            });
        }
        let s = scene.as_mut().unwrap();
        // Touch controls: one finger orbits, two fingers pinch to zoom.
        for touch in &ctx.touches {
            match touch.phase {
                rusty::TouchPhase::Down => {
                    s.active.insert(touch.pointer_id, (touch.x, touch.y));
                    s.pinch = None;
                }
                rusty::TouchPhase::Move => {
                    let single = s.active.len() == 1;
                    if let Some((px, py)) = s.active.get_mut(&touch.pointer_id) {
                        let dx = touch.x - *px;
                        let dy = touch.y - *py;
                        if single {
                            s.yaw -= dx * 0.01;
                            s.pitch = (s.pitch + dy * 0.01).clamp(-1.35, 1.35);
                        }
                        *px = touch.x;
                        *py = touch.y;
                    }
                }
                rusty::TouchPhase::Up | rusty::TouchPhase::Cancel => {
                    s.active.remove(&touch.pointer_id);
                    s.pinch = None;
                }
            }
        }
        if s.active.len() >= 2 {
            let pts: Vec<(f32, f32)> = s.active.values().copied().collect();
            let d = ((pts[0].0 - pts[1].0).powi(2) + (pts[0].1 - pts[1].1).powi(2)).sqrt();
            if let Some(prev) = s.pinch {
                s.distance = (s.distance * prev / d.max(1.0)).clamp(2.2, 12.0);
            }
            s.pinch = Some(d);
        } else {
            s.yaw += ctx.dt * 0.15;
        }
        let cfg = ctx.config();
        if s.depth_size != (cfg.width, cfg.height) {
            s.depth_view = create_depth(&ctx.device, cfg.width, cfg.height, s.depth_format);
            s.depth_size = (cfg.width, cfg.height);
        }
        let aspect = cfg.width as f32 / cfg.height.max(1) as f32;
        let eye = [
            s.distance * s.pitch.cos() * s.yaw.sin(),
            s.distance * s.pitch.sin(),
            s.distance * s.pitch.cos() * s.yaw.cos(),
        ];
        let view = look_at(eye, [0.0, 0.0, 0.0], [0.0, 1.0, 0.0]);
        let proj = perspective(aspect, 60.0f32.to_radians(), 0.1, 100.0);
        let data = flat(mul(proj, view));
        let uniform_bytes: Vec<u8> = data.iter().flat_map(|f| f.to_ne_bytes()).collect();
        ctx.queue.write_buffer(&s.uniform, 0, &uniform_bytes);
        let depth_view = s.depth_view.clone();
        let pipeline = s.pipeline.clone();
        let bind_group = s.bind_group.clone();
        let vertex_buffer = s.vertex_buffer.clone();
        let _ = ctx.render(move |view, encoder| {
            let mut pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("rusty-3d-pass"),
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
            pass.set_bind_group(0, &bind_group, &[]);
            pass.set_vertex_buffer(0, vertex_buffer.slice(..));
            pass.draw(0..CUBE.len() as u32, 0..1);
        });
        std::thread::sleep(std::time::Duration::from_millis(16));
    });
    if let Ok(path) = std::env::var("RUSTY_RESULT_PATH") {
        let _ = std::fs::write(&path, format!("code={code} frames={}\n", rusty::frames_rendered()));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn transform(m: [[f32; 4]; 4], v: [f32; 4]) -> [f32; 4] {
        let mut out = [0.0f32; 4];
        for r in 0..4 {
            out[r] = (0..4).map(|c| m[c][r] * v[c]).sum();
        }
        out
    }

    #[test]
    fn perspective_maps_near_and_far_to_wgpu_depth_range() {
        let proj = perspective(16.0 / 9.0, 60.0f32.to_radians(), 0.1, 100.0);
        let near = transform(proj, [0.0, 0.0, -0.1, 1.0]);
        let far = transform(proj, [0.0, 0.0, -100.0, 1.0]);
        let mid = transform(proj, [0.0, 0.0, -4.5, 1.0]);
        assert!(near[3] > 0.0 && far[3] > 0.0 && mid[3] > 0.0);
        assert!((near[2] / near[3]).abs() < 1e-5, "near={near:?}");
        assert!((far[2] / far[3] - 1.0).abs() < 1e-4, "far={far:?}");
        let mid_z = mid[2] / mid[3];
        assert!(mid_z > 0.0 && mid_z < 1.0, "mid={mid:?}");
    }

    #[test]
    fn cube_vertices_are_inside_clip_space_for_default_camera() {
        let yaw = 0.6f32;
        let pitch = 0.45f32;
        let distance = 4.5f32;
        let eye = [
            distance * pitch.cos() * yaw.sin(),
            distance * pitch.sin(),
            distance * pitch.cos() * yaw.cos(),
        ];
        let view = look_at(eye, [0.0, 0.0, 0.0], [0.0, 1.0, 0.0]);
        let proj = perspective(16.0 / 9.0, 60.0f32.to_radians(), 0.1, 100.0);
        let vp = mul(proj, view);
        for vertex in CUBE {
            let clip = transform(vp, [vertex[0], vertex[1], vertex[2], 1.0]);
            assert!(clip[3] > 0.0, "vertex {vertex:?} clip {clip:?}");
            assert!(clip[0].abs() <= clip[3] && clip[1].abs() <= clip[3], "vertex {vertex:?} clip {clip:?}");
            assert!(clip[2] >= 0.0 && clip[2] <= clip[3], "vertex {vertex:?} clip {clip:?}");
        }
    }
}
