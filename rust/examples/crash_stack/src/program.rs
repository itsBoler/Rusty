// Non-tail recursion with a large frame: overflows the worker thread's stack, which
// Rust's handler reports and turns into SIGABRT (recorded as "program crashed (signal 6)").
#[inline(never)]
fn recurse(n: u64) -> u64 {
    let pad = [0u8; 4096];
    std::hint::black_box(&pad);
    if n == u64::MAX {
        return 0;
    }
    recurse(n + 1) + std::hint::black_box(1)
}

fn main() {
    let _ = recurse(0);
}