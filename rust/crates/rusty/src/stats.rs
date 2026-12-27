//! Shared bounded frame-time/FPS recorder used by both `rusty::run` and
//! `rusty::gfx::run_wgpu` (M4/MCP stats contract).

use std::time::{Duration, Instant};

/// Bounded frame-time recorder for M4 (render callback duration + start-to-start
/// frame interval over a fixed measurement window). Writes a small JSON file when
/// `RUSTY_GFX_STATS_PATH` is set; a Drop guard flushes partial stats on panic.
pub(crate) struct GfxStats {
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
    pub(crate) fn from_env(width: u32, height: u32) -> Self {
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

    pub(crate) fn begin_frame(&mut self, start: Instant) {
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

    pub(crate) fn end_frame(&mut self, start: Instant, elapsed: Duration) {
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

    pub(crate) fn finish(&mut self) {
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

