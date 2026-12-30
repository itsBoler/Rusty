# rusty-guide.md: writing programs for Rusty

This guide is for AI assistants and developers. Read all of sections 1–4 before writing code.
It was written from the source of `itsBoler/Rusty` (SDK crates unchanged between `06b4d63` and `37ddd58`).

## 0. Rules for AI assistants
1. This is **not** a desktop Cargo project. Programs run **inside the Rusty Android app**.
2. Edit only `Cargo.toml` and `src/*.rs`. **Never edit `src/lib.rs`** (generated wrapper).
3. Do not add `winit`, `android-activity`, `android_main`, or your own window code.
4. Do not add your own `wgpu` dependency. Use `use rusty::wgpu;`.
5. Do not change the SDK `path = ...` entries in `Cargo.toml`.
6. Do not invent `rusty::` functions. Section 13 lists the public API you should use.
7. No `#![...]`, no `//!`, and no `crate::` paths in your code (section 3).
8. Build after every change and fix compiler errors before adding features.

## 1. What Rusty is
- An Android app (Android 9+, arm64) that compiles Rust **on the phone** and runs it.
- Toolchain: `rustc` 1.100.1. Graphics: `wgpu` **31.0.1** (Vulkan, with GLES fallback).
- Your program is compiled into a library that Rusty loads. You still write `fn main()`.
- Two project kinds: **Terminal** (text in/out) and **Graphics** (draws with `wgpu`).

## 2. Project layout
```
my_project/
  Cargo.toml      manifest (generated; you may add dependencies)
  src/lib.rs      generated wrapper, DO NOT EDIT
  src/main.rs     your entry point
  src/*.rs        your other modules
  assets/         read-only files your program loads
  saves/          created at runtime for save data
  .rusty-kind     "terminal" or "graphics" (managed by Rusty)
```

The wrapper is one line. Terminal projects use a small block that includes `main.rs`;
graphics projects contain:

```rust
rusty_wrapper::rusty_graphics_program!("main.rs");
```

A graphics `Cargo.toml` looks like this (Rusty fills in the real SDK path):

```toml
[package]
name = "my_project"
version = "0.1.0"
edition = "2021"
autobins = false

[lib]
crate-type = ["cdylib"]
path = "src/lib.rs"

[dependencies]
rusty-wrapper = { path = "<sdk>/rusty-wrapper" }
rusty = { path = "<sdk>/rusty", features = ["wgpu"] }
```

Keep the generated `[profile.dev]` sections. Create projects from Rusty's templates
(**Hello (terminal)**, **wgpu triangle**, **wgpu clear color**, **wgpu 3D scene**) rather than by hand.

## 3. Wrapper rules (the most common AI mistakes)
`main.rs` is **included inside a module**, so it is not the crate root.

| Wrong | Result | Do this |
|---|---|---|
| `#![allow(...)]` in `main.rs` | error: inner attribute not permitted | `#[allow(...)]` on each item |
| `//! file docs` in `main.rs` | inner doc comments are inner attributes | use `//` |
| `crate::thing` | error: cannot find in the crate root | `super::thing` from a submodule |
| `fn main(args)` or returning a value | wrapper expects `fn main()` returning `()` | plain `fn main()` |

Modules work normally: `mod game;` in `main.rs` loads `src/game.rs`.

`src/main.rs`:

```rust
mod game;

pub const TITLE: &str = "My game";

fn main() {
    let mut world = game::World::default();
    world.step();
    println!("{TITLE}: tick {}", world.tick);
}
```

`src/game.rs`:

```rust
#[derive(Default)]
pub struct World {
    pub tick: u64,
}

impl World {
    pub fn step(&mut self) {
        // Items declared in main.rs are reached with `super::`, not `crate::`.
        println!("stepping {}", super::TITLE);
        self.tick += 1;
    }
}
```

## 4. Choosing the project kind
- Need text, input lines, algorithms, files: **Terminal**.
- Need pixels, touch, games: **Graphics**. A terminal project has no screen and does not
  depend on the `rusty` crate, so `rusty::` paths do not compile there.

## 5. Terminal programs
Ordinary Rust: `println!`, `eprintln!`, stdin, threads, `std` collections.
Return from `main` to finish (avoid `std::process::exit`, so Rusty can record the result).
Join your threads before returning.

```rust
use std::io::BufRead;

fn main() {
    println!("What is your name?");
    let mut line = String::new();
    if std::io::stdin().lock().read_line(&mut line).is_ok() {
        println!("Hello, {}!", line.trim());
    }
}
```

The project folder is available as `std::env::var("RUSTY_PROJECT_DIR")`.

## 6. Graphics programs
### 6.1 Smallest program

```rust
use rusty::wgpu;

fn main() {
    let _ = rusty::gfx::run_wgpu(|ctx| {
        let color = wgpu::Color { r: 0.02, g: 0.05, b: 0.15, a: 1.0 };
        if let Err(error) = ctx.render_clear(color) {
            eprintln!("render: {error}");
        }
        std::thread::sleep(std::time::Duration::from_millis(16));
    });
}
```

### 6.2 How the loop works
- `rusty::gfx::run_wgpu(closure)` creates the device and surface, then calls your
  closure **once per frame** until Stop. It returns an `i32` (0 = ok).
- Never write your own `loop {}` inside the closure and never block it.
- Keep state in variables declared **before** `run_wgpu`, captured by the closure.
- Create GPU resources **once**, on the first frame (`Option` + `get_or_insert_with`).
- The surface resizes automatically. Recreate size-dependent textures (depth buffer)
  when `ctx.config().width/height` change.
- The templates sleep 16 ms per frame. Keeping that avoids busy-looping.
- Watchdog: Rusty records a heartbeat every 30 frames. If none arrives for about 10 s,
  the program is treated as stalled and killed. Move long work to a thread.

### 6.3 The `Context`
| Item | Meaning |
|---|---|
| `ctx.device`, `ctx.queue` | wgpu device and queue |
| `ctx.format()` | surface texture format, use it for pipeline targets |
| `ctx.config()` | surface configuration (`width`, `height` in pixels) |
| `ctx.dt` | seconds since the previous frame, capped at 0.25 |
| `ctx.touches` | touch events since the previous frame |
| `ctx.render(\|view, encoder\| ...)` | acquire, submit and present one frame; returns `Result` |
| `ctx.render_clear(color)`, `ctx.clear(r, g, b)` | clear the screen |
| `ctx.render_triangle()` | built-in spinning demo triangle |

Call **one** rendering method per frame (each one presents a frame).
The surface format may be sRGB (`ctx.format().is_srgb()`); then shader colors are
treated as linear and look lighter than the same raw numbers.

### 6.4 wgpu 31 differences that older knowledge gets wrong
Copy these forms; the examples below compile with them.
- `PipelineLayoutDescriptor`: `bind_group_layouts: &[Some(&layout)]`, `immediate_size: 0`
- `VertexState.buffers`: `&[Some(VertexBufferLayout { .. })]`
- `RenderPipelineDescriptor`: needs `multiview_mask: None`, `cache: None`
- `entry_point: Some("vs")`, plus `compilation_options: Default::default()`
- `DepthStencilState`: `depth_write_enabled: Some(true)`, `depth_compare: Some(..)`
- `RenderPassColorAttachment`: needs `depth_slice: None`
- `RenderPassDescriptor`: needs `multiview_mask: None`
- `TextureDescriptor`: needs `texture_binding_view_dimension: None`
- Texture upload uses `TexelCopyTextureInfo` and `TexelCopyBufferLayout`

## 7. Touch input
`rusty::TouchEvent { phase, pointer_id, x, y }`; `phase` is `rusty::TouchPhase::{Down, Move, Up, Cancel}`.
Coordinates are surface pixels with the origin at the top left, y down.
Use `pointer_id` to track several fingers. Convert to clip space:

```rust
let ndc_x = x / width * 2.0 - 1.0;
let ndc_y = 1.0 - y / height * 2.0;
```

There is no keyboard, mouse or gamepad API for graphics programs; draw on-screen buttons.

## 8. 2D example: vertex buffer, uniform, touch

```rust
use rusty::gfx::Context;
use rusty::wgpu;

const SHADER: &str = r#"
struct U { center: vec2<f32>, half: vec2<f32> }
@group(0) @binding(0) var<uniform> u: U;

@vertex
fn vs(@location(0) corner: vec2<f32>) -> @builtin(position) vec4<f32> {
    return vec4<f32>(u.center + corner * u.half, 0.0, 1.0);
}

@fragment
fn fs() -> @location(0) vec4<f32> {
    return vec4<f32>(1.0, 0.35, 0.1, 1.0);
}
"#;

// Two triangles forming a square from -1 to 1.
const QUAD: [f32; 12] = [-1.0, -1.0, 1.0, -1.0, 1.0, 1.0, -1.0, -1.0, 1.0, 1.0, -1.0, 1.0];

fn bytes(values: &[f32]) -> Vec<u8> {
    values.iter().flat_map(|v| v.to_ne_bytes()).collect()
}

struct State {
    pipeline: wgpu::RenderPipeline,
    vertices: wgpu::Buffer,
    uniform: wgpu::Buffer,
    bind: wgpu::BindGroup,
    center: [f32; 2],
}

impl State {
    fn new(ctx: &Context) -> Self {
        let device = &ctx.device;
        let shader = device.create_shader_module(wgpu::ShaderModuleDescriptor {
            label: None,
            source: wgpu::ShaderSource::Wgsl(SHADER.into()),
        });
        let attributes = [wgpu::VertexAttribute {
            format: wgpu::VertexFormat::Float32x2,
            offset: 0,
            shader_location: 0,
        }];
        let pipeline = device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: None,
            layout: None,
            vertex: wgpu::VertexState {
                module: &shader,
                entry_point: Some("vs"),
                compilation_options: Default::default(),
                buffers: &[Some(wgpu::VertexBufferLayout {
                    array_stride: 8,
                    step_mode: wgpu::VertexStepMode::Vertex,
                    attributes: &attributes,
                })],
            },
            fragment: Some(wgpu::FragmentState {
                module: &shader,
                entry_point: Some("fs"),
                compilation_options: Default::default(),
                targets: &[Some(ctx.format().into())],
            }),
            primitive: Default::default(),
            depth_stencil: None,
            multisample: Default::default(),
            multiview_mask: None,
            cache: None,
        });
        let vertices = device.create_buffer(&wgpu::BufferDescriptor {
            label: None,
            size: std::mem::size_of_val(&QUAD) as u64,
            usage: wgpu::BufferUsages::VERTEX | wgpu::BufferUsages::COPY_DST,
            mapped_at_creation: false,
        });
        ctx.queue.write_buffer(&vertices, 0, &bytes(&QUAD));
        let uniform = device.create_buffer(&wgpu::BufferDescriptor {
            label: None,
            size: 16,
            usage: wgpu::BufferUsages::UNIFORM | wgpu::BufferUsages::COPY_DST,
            mapped_at_creation: false,
        });
        let bind = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: None,
            layout: &pipeline.get_bind_group_layout(0),
            entries: &[wgpu::BindGroupEntry {
                binding: 0,
                resource: uniform.as_entire_binding(),
            }],
        });
        State { pipeline, vertices, uniform, bind, center: [0.0, 0.0] }
    }
}

fn main() {
    let mut state: Option<State> = None;
    let _ = rusty::gfx::run_wgpu(|ctx| {
        // Create GPU resources once, on the first frame.
        let s = state.get_or_insert_with(|| State::new(ctx));
        let width = ctx.config().width as f32;
        let height = ctx.config().height as f32;

        for t in &ctx.touches {
            if matches!(t.phase, rusty::TouchPhase::Down | rusty::TouchPhase::Move) {
                // Surface pixels (origin top-left) to clip space (origin center, y up).
                s.center = [t.x / width * 2.0 - 1.0, 1.0 - t.y / height * 2.0];
            }
        }

        // Keep the square square in portrait and landscape.
        let half = 0.15;
        let data = [s.center[0], s.center[1], half, half * width / height.max(1.0)];
        ctx.queue.write_buffer(&s.uniform, 0, &bytes(&data));

        let _ = ctx.render(|view, encoder| {
            let mut pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: None,
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view,
                    depth_slice: None,
                    resolve_target: None,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(wgpu::Color::BLACK),
                        store: wgpu::StoreOp::Store,
                    },
                })],
                depth_stencil_attachment: None,
                timestamp_writes: None,
                occlusion_query_set: None,
                multiview_mask: None,
            });
            pass.set_pipeline(&s.pipeline);
            pass.set_bind_group(0, &s.bind, &[]);
            pass.set_vertex_buffer(0, s.vertices.slice(..));
            pass.draw(0..6, 0..1);
        });
        std::thread::sleep(std::time::Duration::from_millis(16));
    });
}
```

## 9. Textures and sprites
There is no sprite, image-decoding or text API. Upload RGBA8 pixels yourself.
To load PNG files, add a decoder crate (for example `png`), read the file with
`rusty::read_asset`, then upload the pixels as below. To show text, draw a bitmap font
from your own texture.

```rust
use rusty::gfx::Context;
use rusty::wgpu;

const SHADER: &str = r#"
@group(0) @binding(0) var tex: texture_2d<f32>;
@group(0) @binding(1) var smp: sampler;

struct V { @builtin(position) pos: vec4<f32>, @location(0) uv: vec2<f32> }

@vertex
fn vs(@builtin(vertex_index) i: u32) -> V {
    var p = array<vec2<f32>, 6>(
        vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(1.0, 1.0),
        vec2(0.0, 0.0), vec2(1.0, 1.0), vec2(0.0, 1.0));
    let uv = p[i];
    var v: V;
    v.pos = vec4<f32>((uv.x - 0.5) * 1.4, (0.5 - uv.y) * 0.8, 0.0, 1.0);
    v.uv = uv;
    return v;
}

@fragment
fn fs(v: V) -> @location(0) vec4<f32> {
    return textureSample(tex, smp, v.uv);
}
"#;

const SIZE: u32 = 8;

struct State {
    pipeline: wgpu::RenderPipeline,
    bind: wgpu::BindGroup,
}

impl State {
    fn new(ctx: &Context) -> Self {
        let device = &ctx.device;
        // A generated checkerboard. Replace with your own RGBA8 pixels.
        let mut pixels = Vec::new();
        for y in 0..SIZE {
            for x in 0..SIZE {
                let v = if (x + y) % 2 == 0 { 230 } else { 40 };
                pixels.extend_from_slice(&[v, v, v, 255]);
            }
        }
        let size = wgpu::Extent3d { width: SIZE, height: SIZE, depth_or_array_layers: 1 };
        let texture = device.create_texture(&wgpu::TextureDescriptor {
            label: None,
            size,
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: wgpu::TextureFormat::Rgba8UnormSrgb,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
            texture_binding_view_dimension: None,
        });
        ctx.queue.write_texture(
            wgpu::TexelCopyTextureInfo {
                texture: &texture,
                mip_level: 0,
                origin: wgpu::Origin3d::ZERO,
                aspect: wgpu::TextureAspect::All,
            },
            &pixels,
            wgpu::TexelCopyBufferLayout {
                offset: 0,
                bytes_per_row: Some(SIZE * 4),
                rows_per_image: Some(SIZE),
            },
            size,
        );
        let view = texture.create_view(&Default::default());
        // The default sampler uses nearest filtering (crisp pixel art).
        let sampler = device.create_sampler(&Default::default());
        let shader = device.create_shader_module(wgpu::ShaderModuleDescriptor {
            label: None,
            source: wgpu::ShaderSource::Wgsl(SHADER.into()),
        });
        let pipeline = device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: None,
            layout: None,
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
                targets: &[Some(ctx.format().into())],
            }),
            primitive: Default::default(),
            depth_stencil: None,
            multisample: Default::default(),
            multiview_mask: None,
            cache: None,
        });
        let bind = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: None,
            layout: &pipeline.get_bind_group_layout(0),
            entries: &[
                wgpu::BindGroupEntry { binding: 0, resource: wgpu::BindingResource::TextureView(&view) },
                wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::Sampler(&sampler) },
            ],
        });
        State { pipeline, bind }
    }
}

fn main() {
    let mut state: Option<State> = None;
    let _ = rusty::gfx::run_wgpu(|ctx| {
        let s = state.get_or_insert_with(|| State::new(ctx));
        let _ = ctx.render(|view, encoder| {
            let mut pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: None,
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view,
                    depth_slice: None,
                    resolve_target: None,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(wgpu::Color::BLACK),
                        store: wgpu::StoreOp::Store,
                    },
                })],
                depth_stencil_attachment: None,
                timestamp_writes: None,
                occlusion_query_set: None,
                multiview_mask: None,
            });
            pass.set_pipeline(&s.pipeline);
            pass.set_bind_group(0, &s.bind, &[]);
            pass.draw(0..6, 0..1);
        });
        std::thread::sleep(std::time::Duration::from_millis(16));
    });
}
```

## 10. 3D example: camera, depth buffer, orbit and pinch zoom
This is the **wgpu 3D scene** template. Matrices are column-major `m[column][row]`,
and wgpu clip depth is **0..1** (not OpenGL's -1..1).

```rust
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
```

## 11. Saves and assets
Sections 11 and 12 need the `rusty` crate, which graphics projects include.

| Function | Use |
|---|---|
| `rusty::write_save(name, bytes)` | atomic write into `saves/` |
| `rusty::read_save(name)` | `Ok(None)` if the file does not exist |
| `rusty::read_asset(name)` | bytes of a file in `assets/` |
| `rusty::list_assets()` | all asset paths, sorted |
| `rusty::project_dir()`, `asset_dir()`, `asset_path()`, `save_dir()`, `save_path()` | paths |

Paths must be relative; `..`, absolute paths and symlinks are rejected.
All functions that can fail return `Result<_, String>`.
State is lost on Stop or restart, so save what matters when it changes.

## 12. Audio
- `audio::AudioClip::tone(freq_hz, duration_ms)` or `AudioClip::from_wav(bytes)`
- `audio::play(clip)` returns an `AudioHandle`; `handle.stop()` stops it. Dropping it does not.
- `audio::play_wav_asset("jump.wav")` plays from `assets/`.
- WAV only: 8/16-bit PCM or 32-bit float, mono or stereo.
- No looping or mixer API. Each `play` opens its own stream, so do not call it every frame.

```rust
use rusty::audio::{self, AudioClip};
use rusty::wgpu;

fn load_count() -> u32 {
    match rusty::read_save("taps.txt") {
        Ok(Some(bytes)) => String::from_utf8_lossy(&bytes).trim().parse().unwrap_or(0),
        Ok(None) => 0,
        Err(error) => {
            eprintln!("load: {error}");
            0
        }
    }
}

fn main() {
    let mut taps = load_count();
    println!("saved taps: {taps}");
    let _ = rusty::gfx::run_wgpu(move |ctx| {
        for t in &ctx.touches {
            if t.phase == rusty::TouchPhase::Down {
                taps += 1;
                if let Err(error) = rusty::write_save("taps.txt", taps.to_string().as_bytes()) {
                    eprintln!("save: {error}");
                }
                // Short beep. For a file: audio::play_wav_asset("jump.wav")
                if let Err(error) = audio::play(AudioClip::tone(660.0, 120)) {
                    eprintln!("audio: {error}");
                }
                println!("taps: {taps}");
            }
        }
        let level = (taps % 10) as f64 / 10.0;
        let _ = ctx.render_clear(wgpu::Color { r: level, g: 0.1, b: 0.2, a: 1.0 });
        std::thread::sleep(std::time::Duration::from_millis(16));
    });
}
```

## 13. Public API summary
- `rusty`: `request_stop()`, `stop_requested()`, `is_paused()`, `frames_rendered()`,
  `TouchEvent`, `TouchPhase`, `wgpu`, storage functions (section 11), `audio`.
- `rusty::gfx`: `run_wgpu`, `Context` (section 6.3).
- `rusty::run(|frame| ..)`: a loop **without** wgpu, with `frame.width`, `height`, `dt`,
  `touches`. It cannot draw by itself; use `run_wgpu` for visuals.

Everything else in the SDK (ABI, host window, event decoding) is internal. Do not call it.

## 14. Output, errors, stopping
- `println!` / `eprintln!` appear in Rusty's terminal panel.
- A panic is caught and reported with message and source location.
- A native crash (for example bad `unsafe` code) ends the program process.
- `rusty::request_stop()` ends the loop from your code.

## 15. Adding crates
```toml
[dependencies]
# keep the two rusty entries, then add:
fastrand = "2"
```
- The first build needs internet and can take minutes.
- Prefer pure-Rust crates. Crates that compile C/C++ may fail on the phone (not verified).
- Crates that expect to own a window (`winit`, `bevy`, `macroquad`, `eframe`) do not fit
  this model.
- Give every project a **unique package name**; same-named imported projects can clash
  in the shared build cache.

## 16. Export to APK
Editor menu (⋮) → **Export APK**. Output: `<project>/export/<name>.apk`.
The app is named after the project. A graphics app shows only the program, fullscreen.
Its saves are kept in the app's private storage, separate from the project's `saves/`.

## 17. Using Rusty through MCP (AI agents)
Files on disk are the source of truth.

| Purpose | Tools |
|---|---|
| Projects | `list_projects`, `create_project`, `open_project`, `import_project`, `delete_project` |
| Files | `file_tree`, `read_file`, `write_file`, `patch_file`, `create_file`, `rename_file`, `delete_file` |
| Build and run | `build`, `run`, `stop`, `get_logs`, `add_dependency`, `warm_up`, `clear_build_cache` |
| Code help | `get_diagnostics`, `complete`, `goto_definition` |
| Graphics | `screenshot_graphics`, `get_frame_stats`, `get_gfx_status` |
| Device info | `get_toolchain_info`, `get_settings`, `get_cache_status`, `get_last_exits`, `get_diagnostics_screen` |
| Benchmarks | `list_benchmarks`, `run_benchmark`, `get_benchmark_result` |

- File tools work on `Cargo.toml` and `src/*.rs` except `src/lib.rs`. Keep shaders as
  WGSL strings inside `.rs` files. Binary assets cannot be written with these tools.
- `create_project` templates: `terminal` (default), `graphics_triangle`, `graphics_clear`.
- `build` and `run` are asynchronous; poll `get_logs` with the job id.
- `run` is for terminal projects only. For graphics: `build`, then `screenshot_graphics`
  or `get_frame_stats`; ask the user to press Run to test touch and sound.
- `delete_project` and `delete_file` are destructive: only on the user's request.

Workflow: `file_tree` → `read_file` → `patch_file`/`write_file` → `build` → `get_logs` →
fix until it builds → verify → report what was and was not tested.

## 18. Troubleshooting
| Symptom | Fix |
|---|---|
| "inner attribute is not permitted" | remove `#![..]` / `//!` |
| "cannot find .. in the crate root" | replace `crate::` with `super::` |
| "missing field .." in a wgpu struct | section 6.4 |
| "unresolved crate `rusty`" | create a Graphics project |
| Black screen | check that a render method is called every frame and check the log |
| 3D object invisible | check matrix layout and 0..1 depth (section 10), and culling |
| Program killed while loading | do heavy work in a thread and keep frames flowing |

## 19. Checklist before saying "done"
- [ ] `src/lib.rs` and the SDK paths are untouched.
- [ ] The project builds with no errors.
- [ ] No per-frame resource creation and no blocking in the frame closure.
- [ ] Portrait and landscape both handled.
- [ ] Errors from saves, assets and audio are printed, not ignored.
- [ ] You stated clearly what was tested on the phone and what was not.

## Verification status of this guide
The Rust examples in sections 3, 5, 6.1, 8, 9, 10 and 12 passed `cargo check` for
`aarch64-linux-android` against the real SDK. They were **not** linked or run on a phone.
The behavior notes come from reading the source.
