# File explorer + Cargo.toml editing — design (2.4)

**Date:** 2026-12-13
**Status:** proposed
**Size:** project

## Intent / why

PRD §4.3 and §5.2 require multiple source files, a file explorer, and editing
`Cargo.toml` (to add dependencies). Today only `src/main.rs` is editable.

## Goals

- Browse the project's files (at minimum `src/*.rs` and `Cargo.toml`) and open/edit any of
  them. Create and delete files under `src/`.
- Edit `Cargo.toml` so users can add dependencies; the next build fetches/compiles them.
- Keep `src/main.rs` as the entry (the generated `src/lib.rs` wraps it); additional modules
  are allowed and referenced with `mod …;`.
- Tapping a structured diagnostic opens the diagnostic's file and positions the caret.

## Non-goals

- Full IDE, package search, editing the lockfile, renaming/moving directories, binary files.

## Anti-goals

- Any path that escapes the project directory (path traversal).
- Breaking the generated `src/lib.rs` wrapper or the build for the default project.

## Design

- **`ProjectManager`** gains path-safe file ops, all relative to the project dir and
  rejected if they escape it:
  - `listFiles(project): List<String>` — relative paths (exclude `target/`, `.rusty-*`).
  - `readFile/writeFile(project, relPath)`, `createFile(project, relPath)` (empty),
    `deleteFile(project, relPath)`.
  - `readCargoToml/writeCargoToml` (delegates to the file ops on `Cargo.toml`).
  - A `safeResolve(project, relPath)` guard (canonical path must start with the project dir).
- **Editor screen**: a compact file list/dropdown above the editor; selecting a file loads
  it; **Save** writes the current file; **Save & Run** writes the current file and builds.
  `src/main.rs` and `Cargo.toml` are always listed; `src/lib.rs` is hidden (generated).
  Editing `Cargo.toml` shows a short warning that a bad manifest fails the build.
- **Diagnostics tap**: resolve `diag.file` (e.g. `src/main.rs`) relative to the project,
  open that file, then position the caret at `line:col` and select the span.
- **Build** is unchanged: cargo builds the whole project directory.

## Left to the builder

- Exact file-list UI (dropdown vs side list), unsaved-changes handling, new-file-name prompt.

## Verification

- Unit: `safeResolve` rejects `../` escaping; list/read/write/create/delete round-trip.
- CI: unit + emulator suite.
- Device: add `src/util.rs` + `mod util;`, run; edit `Cargo.toml` to add a dependency,
  build; tap a diagnostic in another file and confirm it opens/positions.