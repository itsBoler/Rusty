#!/usr/bin/env python3
"""Fetch the Termux lld linker for an ABI and write it as a single executable file.

The linker must live in nativeLibraryDir (directly executable); the app then runs
it from `clang -fuse-ld=<path>`. Only the `lld` package is downloaded (~3 MB);
its runtime dependency `libLLVM.so` comes from the installed toolchain bundle.

Usage: fetch_lld.py --abi x86_64 --out app/src/main/jniLibs/x86_64/liblld.so
"""

from __future__ import annotations

import argparse
import io
import os
import sys

sys.path.insert(0, os.path.dirname(__file__))
import make_bundle as mb  # noqa: E402


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--abi", required=True, choices=("aarch64", "x86_64"))
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    index = mb.parse_index(
        mb.fetch(f"{mb.REPO_BASE}/dists/stable/main/binary-{args.abi}/Packages").decode("utf-8", "replace")
    )
    info = index.get("lld")
    if not info:
        print("ERROR: 'lld' package not in index", file=sys.stderr)
        return 1

    deb = mb.fetch(f"{mb.REPO_BASE}/{info['filename']}")
    stage = os.path.join(os.path.dirname(args.out) or ".", f".lld-stage-{args.abi}")
    os.makedirs(stage, exist_ok=True)
    tar = mb.deb_data_tar(deb)
    tar.extractall(stage, filter="tar")
    tar.close()

    usr = os.path.join(stage, "data/data/com.termux/files/usr")
    candidate = os.path.join(usr, "bin/ld.lld")
    real = os.path.realpath(candidate)
    if not os.path.isfile(real):
        # fall back to the multicall binary
        alt = os.path.join(usr, "bin/lld")
        real = os.path.realpath(alt)
    if not os.path.isfile(real):
        print("ERROR: could not locate ld.lld/lld in the package", file=sys.stderr)
        return 1

    os.makedirs(os.path.dirname(args.out) or ".", exist_ok=True)
    with open(real, "rb") as fsrc, open(args.out, "wb") as fdst:
        fdst.write(fsrc.read())
    print(f"wrote {args.out} ({os.path.getsize(args.out)/1e6:.1f} MB) from {real}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())