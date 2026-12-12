#!/usr/bin/env python3
"""Build a Rusty on-device Rust toolchain bundle from Termux packages.

Downloads a pinned Rust version (plus its transitive Termux dependencies, including
an Android-native clang/lld/libllvm and the NDK sysroot), extracts the Debian data
archives, merges them into a single prefix, and writes a zip + manifest + sha256.

Usage:
  make_bundle.py --abi aarch64 --rust-version 1.100.1 --out-dir dist
  make_bundle.py --abi x86_64  --rust-version 1.100.1 --out-dir dist

Output: dist/rusty-toolchain-<abi>-<rust-version>.zip  and .zip.sha256
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import lzma
import os
import re
import shutil
import sys
import tarfile
import urllib.request
import zipfile

REPO_BASE = "https://packages.termux.dev/apt/termux-main"
# Root packages (dependencies are resolved transitively from the index).
ROOTS = ["rust", "rust-std-{triple}", "clang", "lld", "libllvm", "libc++", "zlib",
         "libffi", "libxml2", "ncurses", "libedit", "openssl", "zstd",
         "libandroid-execinfo", "ndk-sysroot", "libcompiler-rt", "libandroid-support",
         "termux-licenses", "ca-certificates", "libiconv", "libandroid-glob"]
# Packages we intentionally never ship (e.g. GPLv3 binutils).
EXCLUDE = {"binutils", "libgcc", "gcc-libs"}

TRIPLES = {"aarch64": "aarch64-linux-android", "x86_64": "x86_64-linux-android"}


def fetch(url: str) -> bytes:
    print(f"  GET {url}", file=sys.stderr)
    with urllib.request.urlopen(url, timeout=180) as r:
        return r.read()


def parse_index(text: str) -> dict[str, dict]:
    pkgs: dict[str, dict] = {}
    for stanza in text.split("\n\n"):
        if "Package:" not in stanza:
            continue
        fields = {}
        for line in stanza.splitlines():
            m = re.match(r"^([A-Za-z0-9-]+): (.*)$", line)
            if m:
                fields[m.group(1)] = m.group(2).strip()
        name = fields.get("Package")
        if name:
            pkgs[name] = {
                "version": fields.get("Version", "?"),
                "filename": fields.get("Filename", ""),
                "depends": fields.get("Depends", ""),
            }
    return pkgs


def dep_names(depends: str) -> list[str]:
    names = []
    for part in depends.split(","):
        part = part.strip()
        if not part:
            continue
        # strip version constraints like "libllvm (<< 22)" or "libc++ (>= 1)"
        name = re.split(r"[ (]", part, 1)[0]
        # strip alternatives "a | b"
        for alt in name.split("|"):
            alt = alt.strip()
            if alt:
                names.append(alt)
    return names


def resolve(pkgs: dict[str, dict], triples: str, rust_version: str) -> list[str]:
    roots = [p.format(triple=triples) for p in ROOTS]
    seen: set[str] = set()
    order: list[str] = []
    stack = list(roots)
    while stack:
        name = stack.pop()
        if name in seen or name in EXCLUDE:
            continue
        if name not in pkgs:
            print(f"  note: dependency '{name}' not in index; skipping", file=sys.stderr)
            continue
        seen.add(name)
        order.append(name)
        for d in dep_names(pkgs[name]["depends"]):
            if d not in seen:
                stack.append(d)
    return order


def ar_members(data: bytes) -> dict[str, bytes]:
    if data[:8] != b"!<arch>\n":
        raise ValueError("not an ar archive")
    off, out = 8, {}
    while off < len(data):
        hdr = data[off:off + 60]
        if len(hdr) < 60:
            break
        name = hdr[0:16].decode("ascii", "replace").strip().rstrip("/")
        size = int(hdr[48:58].decode().strip())
        out[name] = data[off + 60:off + 60 + size]
        off += 60 + size + (size % 2)
    return out


def deb_data_tar(deb: bytes) -> tarfile.TarFile:
    members = ar_members(deb)
    key = next(k for k in members if k.startswith("data.tar"))
    raw = members[key]
    if raw[:6] == b"\xfd7zXZ\x00":
        raw = lzma.decompress(raw)
    elif raw[:3] == b"BZh":
        import bz2
        raw = bz2.decompress(raw)
    elif raw[:2] == b"\x1f\x8b":
        import gzip
        raw = gzip.decompress(raw)
    # else assume plain tar
    return tarfile.open(fileobj=io.BytesIO(raw))


def strip_prefix(name: str, marker: str) -> str | None:
    idx = name.find(marker)
    if idx < 0:
        return None
    return name[idx + len(marker):].lstrip("/")


# Flattened manifests for the Rusty SDK crates so a user project can path-depend on
# them without the repo's workspace inheritance.
SDK_MANIFESTS = {
    "rusty-abi": (
        '[package]\nname = "rusty-abi"\nversion = "0.1.0"\nedition = "2021"\n'
        'license = "MIT OR Apache-2.0"\n'
        'description = "Stable execution ABI shared between Rusty and compiled user programs."\n\n'
        '[lib]\npath = "src/lib.rs"\n'
    ),
    "rusty-wrapper": (
        '[package]\nname = "rusty-wrapper"\nversion = "0.1.0"\nedition = "2021"\n'
        'license = "MIT OR Apache-2.0"\n'
        'description = "Generated-wrapper macro exposing the Rusty execution ABI for user programs."\n\n'
        '[dependencies]\n'
        'rusty-abi = { path = "../rusty-abi" }\n'
        'rusty = { path = "../rusty" }\n'
    ),
    "rusty": (
        '[package]\nname = "rusty"\nversion = "0.1.0"\nedition = "2021"\n'
        'license = "MIT OR Apache-2.0"\n'
        'description = "Rusty SDK: user-facing API for programs run inside Rusty (including graphics)."\n\n'
        '[features]\ndefault = []\n'
        'wgpu = ["dep:wgpu", "dep:pollster"]\n\n'
        '[dependencies]\n'
        'rusty-abi = { path = "../rusty-abi" }\n'
        'wgpu = { version = "0.20", optional = true }\n'
        'pollster = { version = "0.3", optional = true }\n'
    ),
}


def write_sdk(prefix: str, repo_root: str) -> None:
    """Vendor a flattened copy of the Rusty SDK crates into ``<prefix>/sdk``."""
    sdk = os.path.join(prefix, "sdk")
    for name, manifest in SDK_MANIFESTS.items():
        src = os.path.join(repo_root, "rust", "crates", name, "src")
        if not os.path.isdir(src):
            raise FileNotFoundError(f"SDK crate sources not found: {src}")
        dirty = os.path.join(sdk, name)
        if os.path.isdir(dirty):
            shutil.rmtree(dirty)
        os.makedirs(dirty, exist_ok=True)
        shutil.copytree(src, os.path.join(dirty, "src"))
        with open(os.path.join(dirty, "Cargo.toml"), "w") as f:
            f.write(manifest)
    print(f"  vendored SDK crates into {sdk}: {', '.join(SDK_MANIFESTS)}", file=sys.stderr)


def write_prebuilt(prefix: str, triple: str, prebuilt_dir: str | None) -> None:
    """Vendor prebuilt `.rlib` dependencies (for graphics) into ``<prefix>/sdk/prebuilt``.

    Shipping these lets the device compile a user graphics crate with `rustc` directly,
    without cargo running any crate `build.rs` (which Android blocks in app storage)."""
    if not prebuilt_dir:
        return
    if not os.path.isdir(prebuilt_dir):
        raise FileNotFoundError(f"prebuilt dir not found: {prebuilt_dir}")
    dest = os.path.join(prefix, "sdk", "prebuilt", triple, "deps")
    os.makedirs(dest, exist_ok=True)
    count = 0
    for fn in sorted(os.listdir(prebuilt_dir)):
        if fn.endswith(".rlib"):
            shutil.copy2(os.path.join(prebuilt_dir, fn), os.path.join(dest, fn))
            count += 1
    if count == 0:
        raise RuntimeError(f"no .rlib files found in {prebuilt_dir}")
    print(f"  vendored {count} prebuilt rlibs into {dest}", file=sys.stderr)



def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--abi", required=True, choices=sorted(TRIPLES))
    ap.add_argument("--rust-version", required=True)
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--repo-base", default=REPO_BASE)
    ap.add_argument("--prebuilt-dir", default=None,
                    help="Directory of prebuilt .rlib dependencies to vendor under sdk/prebuilt/.")
    args = ap.parse_args()

    triple = TRIPLES[args.abi]
    print(f"Building bundle for {args.abi} ({triple}), Rust {args.rust_version}", file=sys.stderr)

    index = parse_index(fetch(f"{args.repo_base}/dists/stable/main/binary-{args.abi}/Packages").decode("utf-8", "replace"))
    order = resolve(index, triple, args.rust_version)

    work = os.path.join(args.out_dir, "work", args.abi)
    prefix = os.path.join(work, "prefix")
    stage = os.path.join(work, "stage")
    os.makedirs(prefix, exist_ok=True)
    os.makedirs(stage, exist_ok=True)

    file_hashes: dict[str, str] = {}
    pkg_versions: dict[str, str] = {}

    for name in order:
        info = index[name]
        pkg_versions[name] = info["version"]
        deb_path = os.path.join(work, "debs", os.path.basename(info["filename"]))
        os.makedirs(os.path.dirname(deb_path), exist_ok=True)
        if not os.path.exists(deb_path):
            with open(deb_path, "wb") as f:
                f.write(fetch(f"{args.repo_base}/{info['filename']}"))
        with open(deb_path, "rb") as f:
            deb = f.read()
        tar = deb_data_tar(deb)
        # Extract to a shared staging tree, preserving symlinks on disk.
        tar.extractall(stage, filter="tar")
        tar.close()

    # Locate the Termux $PREFIX (…/com.termux/files/usr) inside the staging tree.
    termux_prefix = "/data/data/com.termux/files/usr"
    src_usr = os.path.join(stage, termux_prefix.lstrip("/"))
    if not os.path.isdir(src_usr):
        candidates = [d for d, _s, _f in os.walk(stage)
                      if os.path.basename(d) == "usr" and os.path.isdir(os.path.join(d, "bin"))]
        if not candidates:
            print("ERROR: could not locate the toolchain 'usr' prefix", file=sys.stderr)
            return 1
        src_usr = candidates[0]

    def resolve_link(path: str) -> str | None:
        """Follow a (possibly absolute Termux) symlink to a real file within stage."""
        seen: set[str] = set()
        cur = path
        while os.path.islink(cur):
            if cur in seen:
                return None
            seen.add(cur)
            link = os.readlink(cur)
            if link.startswith(termux_prefix):
                cur = os.path.join(stage, link[len(termux_prefix):].lstrip("/"))
            elif os.path.isabs(link):
                return None
            else:
                cur = os.path.normpath(os.path.join(os.path.dirname(cur), link))
        return cur if os.path.isfile(cur) else None

    # Merge into the final prefix, dereferencing symlinks so the bundle is plain files.
    for dirpath, dirnames, filenames in os.walk(src_usr, followlinks=False):
        dirnames[:] = [d for d in dirnames if not os.path.islink(os.path.join(dirpath, d))]
        for fn in filenames:
            p = os.path.join(dirpath, fn)
            rel = os.path.relpath(p, src_usr)
            real = resolve_link(p) if os.path.islink(p) else p
            if real is None:
                print(f"  warn: unresolved link skipped: {rel}", file=sys.stderr)
                continue
            dest = os.path.join(prefix, rel)
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            with open(real, "rb") as fsrc, open(dest, "wb") as fdst:
                fdst.write(fsrc.read())

    # Sanity check the essentials.
    for required in ("bin/rustc", "bin/cargo", "bin/clang", "bin/ld.lld"):
        if not os.path.exists(os.path.join(prefix, required)):
            print(f"  WARNING: expected {required} missing from bundle", file=sys.stderr)

    # Vendor the Rusty SDK crates so user projects can depend on them by path.
    repo_root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    write_sdk(prefix, repo_root)
    write_prebuilt(prefix, triple, args.prebuilt_dir)

    # Record per-file sha256.
    for root, _dirs, files in os.walk(prefix):
        for fn in files:
            p = os.path.join(root, fn)
            rel = os.path.relpath(p, prefix)
            with open(p, "rb") as f:
                file_hashes[rel] = hashlib.sha256(f.read()).hexdigest()

    manifest = {
        "abi": args.abi,
        "triple": triple,
        "rustVersion": args.rust_version,
        "packages": pkg_versions,
        "fileCount": len(file_hashes),
        "files": file_hashes,
    }
    with open(os.path.join(prefix, "rusty-manifest.json"), "w") as f:
        json.dump(manifest, f, indent=1, sort_keys=True)

    out_zip = os.path.join(args.out_dir, f"rusty-toolchain-{args.abi}-{args.rust_version}.zip")
    with zipfile.ZipFile(out_zip, "w", zipfile.ZIP_DEFLATED) as z:
        for root, _dirs, files in os.walk(prefix):
            for fn in files:
                p = os.path.join(root, fn)
                z.write(p, os.path.relpath(p, prefix))

    with open(out_zip, "rb") as f:
        digest = hashlib.sha256(f.read()).hexdigest()
    with open(out_zip + ".sha256", "w") as f:
        f.write(f"{digest}  {os.path.basename(out_zip)}\n")

    size = os.path.getsize(out_zip)
    print(f"\nBundle: {out_zip} ({size/1e6:.1f} MB)\nsha256: {digest}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
