#!/usr/bin/env bash
# End-to-end smoke test: build the sample program, run it through the host,
# and assert its real output.
set -euo pipefail

cd "$(dirname "$0")/../rust"

echo "building sample program (hello)..."
cargo build -p hello

echo "running sample through rusty-runtime..."
out="$(cargo run -q -p rusty-runtime -- run --lib target/debug/libhello.so)"
echo "$out"

grep -q "Hello from Rusty!" <<<"$out"
grep -q "Result: 30" <<<"$out"

echo "smoke test passed."
