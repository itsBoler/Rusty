# Rusty Workspace Update — Approval Record

**Status (2026-12-26): APPROVED by the user.**

The editor workspace rebuild shipped in **`v0.3.12-ui`** (versionCode `312`) was
reviewed and approved by the user. It updates in place over `v0.3.11-ui`.

## Approved scope
- Shared project storage at `/storage/emulated/0/Rusty/project/<name>` with permission
  handling and verified copy migration; originals remain app-private pending confirmation.
- `target/`, caches and toolchain kept app-private; MCP paths/path safety follow the
  active project root.
- Real PTY terminal (Termux terminal-emulator/view modules) with project cwd, `cargo` on
  PATH, Run output/stdin/Ctrl+C/Stop, copy/clear/restart/maximize, and a separate read-only
  AI log tab that never switches tabs or steals focus.
- Left file-explorer drawer with folder tree, new file/folder, rename, duplicate, move,
  copy path, delete with confirm + undo, search, markers, external refresh, hidden
  `target/`.
- Comfort rules: per-project persisted terminal state/height, open tabs, cursor/scroll,
  expanded folders; Back priority menu → drawer → keyboard → maximized terminal → leave;
  non-blocking `● unsaved · Save` hint; no editor resize on AI activity or completions.

## Approved artifact
- Tag: `v0.3.12-ui`
- Merge commit: `752e2d8` (PR #47)
- APK: `rusty-v0.3.12-ui-arm64.apk`
- Size: `25,593,353` bytes
- SHA-256: `b98b5185e5314a878a6760d744745736143d303c1adc261e25c54cec047e4b55`
- Signer: `CN=Rusty Release` (cert SHA-256
  `90dd2dcae30b1c70061a67f2341f8fb4d7245428ca783584d0b286a58f0ca128`)
- CI: Android CI green (48/48 emulator tests, unit tests, release signature verification).

## Follow-up noted with approval
- Cursor/selection handles and popups (e.g. the orange cursor teardrop) must hide while a
  drawer, menu, sheet or covering viewport is open, and restore when closed.
- Graphics viewport redesign (split/fullscreen, floating controls, lifecycle resilience,
  crash feedback) is the next task.
