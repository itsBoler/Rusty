# Rusty MCP Server — Phase M2 Design and Test Plan

**Status:** **APPROVED (2026-12-20) with amendments** — implementation split into two
slices, **M2a** (no editor UI behavior changes) and **M2b** (editor UI behavior).
**M2a APPROVED on `v0.3.2-m2a` (2026-12-21)**; **M2b NOT APPROVED on `v0.3.3-m2b`;
M2b.2 patch (`v0.3.4-m2b2`) awaiting device re-verification** (see
`docs/device-test-mcp-m2b.md`).
**Date:** 2026-12-20
**Baseline:** M1 APPROVED on `v0.3.1-m1` (all 27 M1 checks PASS; see `mcp.md` and
`docs/device-test-mcp-m1.md`).
**Source plan:** [`mcp.md`](../../mcp.md) Phase M2.
**Client:** OpenCode 2.5.1 in the Acode Alpine terminal; legacy MCP `initialize` +
`Mcp-Session-Id`, JSON responses only, no SSE.

## 0. Scope and non-goals

**M2 scope:** project tools (`list_projects`, `create_project`, `open_project`,
`import_project`, `delete_project`); file tools (`file_tree`, `read_file`,
`write_file`, `patch_file`, `create_file`, `rename_file`, `delete_file`); separate
**Save** and **Run** buttons (Run builds from disk); editor file watcher/reload;
“AI active” indicator; path safety on every tool.

**M2 backlog folded in:** status-screen logging of method/path for every 404 and other
non-2xx response; missing-vs-invalid token counts/timestamps; config-writer helper for
OpenCode 2.5.1 using the token-only file; disk-vs-MCP project-list check.

**Non-goals (M3+):** `build`, `run`, `stop`, `get_logs`, `add_dependency`, analyzer,
diagnostics tools, screenshots/frame stats, benchmarks. No locking for user-vs-AI
conflicts; AI wins; the human yields. No click simulation/Accessibility. No app-process
split for MCP (it stays in the main process).

**Deletion decision (resolved):** policy **A** — `delete_project` and `delete_file` are
both in M2 with **no extra guard** (no `confirm` flag, no exact-name requirement, no
human confirmation dialogs). Reason: the user uses git for recovery. A correctness
check is still required: deleting or renaming something that is currently building or
running fails with a clear error (`project_busy`), as specified in §5.

**Implementation slices (approved 2026-12-20):** two slices, each with its own gate and
tagged pre-release APK; stop after each slice:

- **M2a — no editor UI behavior changes:** project tools (list/create/open/import/delete)
  and file tools (tree/read/write/patch/create/rename/delete), shared app-scoped
  `ProjectManager`, atomic temp+rename writes, strict UTF-8, limits/pagination,
  structured errors, project-relative paths; status screen non-2xx method/path logging;
  missing-vs-invalid token counts/timestamps; OpenCode config-writer helper; disk-vs-MCP
  project-list check; cumulative `run.sh m2a` with negative tests; guided script for
  any taps; tagged APK **`v0.3.2-m2a`**.
- **M2b — editor UI behavior:** Save/Run split, unsaved marker, ~500 ms polling file
  watcher + on-resume reload, dirty-buffer AI-wins reload (plus cheap “Restore my
  version” if feasible per amendment 1), AI active indicator, cumulative `run.sh m2b`,
  guided script; tagged APK **`v0.3.3-m2b`**.

No M3 work; no scope beyond these lists.

---

## 1. Shared domain layer and app-private project storage

### Current state

`MainActivity` constructs `ProjectManager(File(filesDir, "projects"))` and passes it to
Compose. `McpService` (main process, default) currently constructs its own
`ProjectManager` for `list_projects`. `ProjectManager` already owns:
`safeResolve` (canonical path confinement), `isEditable` (`Cargo.toml` + `src/*.rs`
except generated `src/lib.rs`), `isProtected`, `listFiles`, `readFile`, `writeFile`,
`createFile`, `renameFile`, `deleteFile`, `renameProject`, `delete`, recent tracking.
MCP file operations do **not** need a new filesystem layer; they need to call the same
domain methods with the same rules.

### Options

| Option | Approach | Pros | Cons | Verdict |
|---|---|---|---|---|
| **A. Extend `ProjectManager` and share one app-scoped instance** | Create one `ProjectStore`/`ProjectManager` in `RustyApp` (or a small `RustyDomain` object) and pass it to `MainActivity`, `McpService`, and any controller. MCP handlers call domain methods only; they never construct `File` paths themselves. Add the few missing domain methods (`tree`, `patch`, atomic write, `importFromFiles`, `projectSummary`). | No duplicate path rules; UI and MCP use identical behavior; pure JVM unit tests cover path/patch/limits; smallest change from current code; main process shares objects directly. | `ProjectManager` grows; must keep UI/MCP call sites consistent; need thread-safety for file ops/atomic writes (no locks required for conflicts, but atomic file writes must be safe). | **Recommended** |
| B. New repository/use-case layer | Introduce `ProjectRepository`, `FileService`, `PatchService`, `ProjectTools` wrappers around `ProjectManager`. | Cleaner boundaries; easier future non-UI clients. | More classes/indirection for a small app; risk of duplicating path safety if not disciplined; longer M2. | Rejected for M2; can refactor later |
| C. IPC/Binder/content provider to a separate process | MCP service in its own process accesses projects via IPC. | Process isolation. | Not needed (main process already hosts service); Binder client complexity; duplicates domain surface; no security gain (same UID). | Rejected |

### Recommendation

**Option A.** Add an app-scoped domain object (working name `RustyDomain`) created in
`RustyApp`:

- owns `ProjectManager(File(filesDir, "projects"))`, `McpTokenStore`, toolchain paths;
- exposes `projects` (list/create/open/import/delete) and `files` operations;
- `MainActivity`/`ProjectsScreen`/`EditorScreen` and `McpService` both obtain it from the
  application object (or a tiny singleton initialized in `RustyApp`);
- `McpTools` (pure adapter) parses JSON arguments, calls domain methods, and maps
  domain exceptions to MCP error codes; it never touches `File` directly except through
  domain methods;
- project names are sanitized by `ProjectManager.sanitize`; all returned paths are
  project-relative (`/` separators);
- MCP `list_projects` keeps the existing `{name, kind}` shape (add `openedAt`? no; keep
  M1 compatibility; `open_project` updates recent/open state and returns metadata).

**Storage:** `filesDir/projects/<name>/` remains app-private; MCP runs in the same
process/UID, so no SAF/URI is needed for normal tools. `import_project` cannot use SAF
without UI (§9); M2 uses a file-map/JSON payload or a documented import staging path
(design below).

**UI changes:** Editor/project screens receive the shared domain object; no direct
`ProjectManager` construction in `MainActivity`. Keep Compose state separate from disk
state (the editor buffer is UI state; domain reads disk).

---

## 2. “Saved” vs editor buffer, atomic writes, partial/concurrent writes

### Definitions

- **Saved:** bytes currently in the file on disk. All MCP reads/writes/patch/tree and
  `Run` use disk only.
- **Buffer:** the editor’s in-memory `TextFieldValue`; never visible to MCP.
- `read_file`/`file_tree` always read disk; unsaved editor text is never returned.
- `Run` builds from disk; if the current buffer is dirty, the UI shows “unsaved changes
  are not included” and runs the last saved bytes.

### Atomic write protocol (shared by UI Save and MCP write/patch/create)

1. Validate path through `ProjectManager.safeResolve` and editability rules.
2. Validate size/encoding (§4).
3. Create a temp file in the **same directory** (`.<name>.rusty-tmp-<random>` or
   `.rusty-tmp-<random>`), write full bytes, `flush` and `fd.sync()` (best effort),
   close.
4. `renameTo(target)` (same-filesystem rename; atomic on Android ext4/f2fs). If rename
   fails, delete temp and return `write_failed`.
5. On failure/crash, target remains old or new complete content; temp files are excluded
   from `file_tree` and cleaned on startup/project open (`.rusty-tmp-*`).
6. `write_file`/`create_file`/`patch_file` all go through this protocol. `rename_file`
   uses same-directory rename; `delete_file` unlinks the target.

**Partial writes:** readers never observe a truncated target; they see old or new bytes.
A temp file left by a crash is never treated as a project file and is removed lazily.

**Concurrent writes (no locking by decision):** last atomic rename wins. Two MCP
sessions or UI+MCP writing concurrently can lose one writer’s change; no torn files;
the watcher reloads the winning bytes. Document that the human must yield while AI
writes; no lock/merge/conflict resolution. Optional: return `mtimeMs`/`size` in write
results so an agent can detect a later overwrite; not required for correctness.

**Watcher interplay:** each successful write updates mtime/content; watcher debounces
(e.g. 200–500 ms) and reloads the editor if that file is open.

---

## 3. Editor behavior when a file changes on disk (AI wins)

### Recommendation (simplest behavior)

Use a lightweight **polling watcher** while the editor is visible (and a check on
`onResume`): every ~500 ms compare the current file’s `(mtime, size)` and, when changed,
read disk bytes/hash; also refresh the file list on project-dir changes. `FileObserver`
is an alternative but has Android API/recursive-event quirks and may miss atomic-rename
events; polling is deterministic and cheap for small source files. Trade-off: up to
~0.5 s latency and a tiny periodic I/O cost; acceptable for local source files. Watch
only the open project; stop polling when editor is not visible/backgrounded; check on
resume.

When disk changes:

- **Current buffer clean:** silently reload `editor = TextFieldValue(diskText, …)`;
  show a subtle notice “reloaded from disk”; refresh file list if needed.
- **Current buffer dirty (unsaved):** **AI wins** — replace the buffer with disk
  content, discard unsaved edits, show a visible inline notice:
  **“reloaded from disk — unsaved edits discarded (file changed by AI/another app)”**.
  Do not show a blocking dialog and do not steal focus/keyboard. Preserve the current
  file selection and clamp cursor/scroll to valid positions; update the dirty marker.
  **Amendment 1 — “Restore my version” (cheap, included in M2b):** while the replaced
  disk version is still current (the file has not been saved/overwritten again) and
  the user has not navigated away or restored, keep the discarded buffer text in a
  local in-memory `remember` snapshot and show an inline `Restore my version` button in
  the same notice. Tapping it puts the discarded text back into the editor buffer
  (dirty, not saved) and hides the notice; it never saves to disk, never blocks, never
  opens a dialog, and never delays or involves the MCP server/AI. If disk changes again,
  the snapshot is replaced/cleared and AI wins again. This is local UI state only.
- **File deleted externally:** keep editor open with a notice “file removed from disk”
  and a read-only/disabled Save state until the user picks another file; do not crash.
- **File list changes:** AI create/rename/delete updates the dropdown on next poll;
  no focus change, no navigation, no screen takeover. If the open file was renamed
  externally, show the notice and keep the old path until the user selects the new one
  (or reload the renamed path if unambiguous).
- **Delete/rename of the file open in the editor (amendment 3):** allowed (AI wins);
  the watcher detects the missing/renamed path and shows the inline notice, updates the
  file list, and leaves the editor open with Save disabled for the missing path; no
  crash, no focus/keyboard change. If the open file is renamed within the same project,
  the new path appears in the dropdown; the user can select it (no automatic focus).

### Save/Run split (amendment 2 — confirmed in M2b)

Two separate buttons, **Save** and **Run**:

- **Save** writes the current buffer to disk atomically (does not build/run).
- **Run** never saves the buffer; it builds from disk only. If the current buffer has
  unsaved changes, a visible unsaved-changes marker (e.g. `● unsaved changes — not
  included in Run`) is shown next to the buttons/status; Run proceeds with the last
  saved bytes and the marker remains visible.
- A clean buffer shows no marker; Save clears the marker on success; an external
  reload resets the buffer to disk and clears the marker.
- If a build/run is already active for the project, the existing single-run behavior
  applies (M2a adds the busy consistency check; M2b does not change build/run logic).
- **User Save race:** if the human saves a stale buffer before the watcher sees the AI
  write, the human’s save can overwrite the AI change (no locking; AI wins is not a
  lock). Document as a known race; watcher minimizes the window. If the watcher sees
  the AI write first, the buffer is replaced and a later Save writes the AI content.
- **Do not** auto-scroll or focus the editor from the watcher; updates are state-only.

### Alternatives considered

| Option | Pros | Cons | Verdict |
|---|---|---|---|
| Reload disk unconditionally (AI wins) + notice | Simple, matches decisions; no stale buffer overwrite | Unsaved human edits lost (by design) | **Recommended** |
| Conflict banner + block Save until user chooses | Safer for human data | Violates “AI wins”; adds UI/dialog/focus; more code | Rejected |
| Merge/three-way | Best data preservation | Complex, ambiguous for source code; not in scope | Rejected |

---

## 4. File tool semantics and limits

### Common conventions

- Arguments and result paths are **project-relative**, `/` separators, no leading `/`,
  no `..`, no NUL; resolve through `ProjectManager.safeResolve`/canonical check; reject
  symlink escapes; editable rules: `Cargo.toml` and `src/*.rs` except generated
  `src/lib.rs` (same as UI); `src/main.rs` is required entry, `Cargo.toml` protected
  from rename/delete.
- **Encoding:** strict UTF-8 for read/write/patch/create. Invalid UTF-8 → `invalid_utf8`;
  NUL byte or binary detection (e.g. NUL/control heuristic) → `binary_file`. No BOM
  stripping; preserve BOM if present? Recommend reject or preserve bytes; simplest:
  preserve exact text for read/write; line endings are **not normalized** (LF/CRLF
  preserved as stored).
- **Max file size:** **1 MiB** per editable file for read/write/patch/create; larger →
  `file_too_large` (checked on disk before read, on input string before write).
- **Output cap:** tool JSON/text responses capped at **256 KiB**; truncation is explicit
  (`truncated: true` + next cursor), never silent.
- **`file_tree`:** returns editable project files (plus `Cargo.toml`), excludes
  `target/`, `.git/`, `.cargo/`, `.rusty-*`, temp files; sorted deterministic; args
  `{offset?: int, limit?: int}` (default 200, max 1000); result
  `{entries:[{path,sizeBytes,kind:"file"}], total, offset, limit, truncated, nextOffset?}`.
  Symlinks skipped/never followed.
- **`read_file`:** args `{project, path, offsetLine?: int (1-based), limitLines?: int
  (default 400, max 2000)}`; result `{path, content, startLine, endLine, totalLines,
  eol:"lf"|"crlf"|"none", truncated, nextOffsetLine?}`; content is the exact line slice
  with original line endings (or normalized? **recommend preserve original EOL** in the
  returned slice; state in docs); never returns unsaved buffer.
- **`write_file`:** args `{project, path, content}`; atomic full replacement; creates
  parent dirs for new editable `src/*.rs`? Use `create_file` for new files; `write_file`
  may create if missing (same editability rules) or require existing? Recommend
  `write_file` requires existing editable file (`file_not_found` if missing), use
  `create_file` for new; `create_file` args `{project, path, content?=""}` rejects
  existing (`file_exists`).
- **`patch_file`:** args `{project, path, old, new, replaceAll?: boolean=false}`.
  - Exact string match on the **whole file content** (not regex, not fuzzy).
  - `old` must be non-empty; `new` may be empty (deletion) but result must remain
    valid UTF-8; size cap checked.
  - Exactly one match required by default; `0` → `no_match`; `>1` → `ambiguous_match`
    with `matches` count and line numbers (bounded), no change made; `replaceAll:true`
    replaces all matches only when explicitly requested.
  - No match normalization: `old` must match file bytes/text exactly including line
    endings/whitespace; response includes `replacements` and new `sizeBytes`/`mtimeMs`.
  - Trade-off vs unified diff: exact match is deterministic, easy for agents and tests;
    diffs are more complex and error-prone for M2. Revisit if needed.
- **`rename_file`:** args `{project, from, to}`; protected files (`Cargo.toml`,
  `src/main.rs`, `src/lib.rs`) cannot be renamed; target must not exist; same editability
  rules; atomic rename.
- **`delete_file`:** see §5.

### `import_project` without SAF

SAF requires a visible picker; MCP must not drive UI. M2 MCP `import_project` takes a
JSON **file map** `{name, files: {relativePath: textContent}, kind?}` (or `assets` base64
under a small cap) and runs the same `ProjectImporter` validation/layout rules: require
`Cargo.toml` + `src/main.rs`; reject workspace roots/path deps escaping project; skip
target/.git/.cargo/.rusty-*; detect graphics iff `rusty` enables `wgpu`; ensure
`autobins=false`, `[lib] crate-type=["cdylib"]`, `src/lib.rs` wrapper; never overwrite
existing project; size cap 50 MB total, 1 MiB per text file; tell caller it is a copy.
The UI SAF import remains unchanged. A shared-path import can be added later if needed.

---

## 5. Deletion and destructive operations — decision: policy A

**Approved decision (2026-12-20): policy A.** `delete_project` and `delete_file` are
both in M2 with **no extra safety guard**: no `confirm` flag, no exact-name requirement,
no human confirmation dialog. Reason: the user uses git for recovery; this matches the
“no locking or safety mechanism for user-vs-AI conflicts; AI wins” decision.

Still enforced (correctness rules, not safety guards):

- Protected files (`Cargo.toml`, `src/main.rs`, generated `src/lib.rs`) cannot be
  deleted or renamed (`protected_file`).
- Path safety applies to delete/rename exactly as to every other tool (no traversal,
  absolute paths, or symlink escapes).
- **Busy consistency check (required):** deleting or renaming something that is
  currently **building or running** must fail with a clear machine error
  `project_busy` and make no disk change. This covers:
  - `delete_project` while any build/warm-up/run of that project is active;
  - `rename_file` / `delete_file` while that project has an active build/warm-up or a
    running terminal/`:gfx` program (the active job is using the project files);
  - UI rename/delete of a project or file must apply the same domain check where the
    shared domain layer knows about an active job.
  “Active” means a cargo build/warm-up under `BuildForeground` for the project, a
  terminal run process, or a graphics run in `:gfx` that has not stopped/exited.
  `project_busy` includes a short reason/job kind in `details` (e.g.
  `{"active":"build"}` / `{"active":"run"}` / `{"active":"graphics"}`); no token/absolute
  paths. This requires a small shared **busy registry** in the domain/controllers
  (UI runner and MCP share it; see §10 PoC). No confirmation prompt, no lock held after
  the operation completes.
- Deleting a project forgets its recent entry and removes its directory under
  `projectsDir`; it never removes anything outside `projectsDir`; it does not delete
  shared caches or toolchain.
- Deleting/renaming a file that is open in the editor is allowed (AI wins); M2b's
  watcher shows the inline missing/renamed-file notice and refreshes the file list
  (§3).

### 5.1 Edge cases and validation rules (must be specified and tested)

- **Delete/rename a file open in the editor:** allowed; watcher detects; no crash/focus
  change; notice + file list update (M2b manual check).
- **Delete/rename/delete_project during build or run:** rejected with `project_busy`;
  no disk change; test via M2a script while a build/run is active (or with the shared
  busy registry fixture).
- **Project names:** use existing `ProjectManager.sanitize` rules. **Short single-letter
  names such as `g`, `i`, `o` are valid and must remain valid** (existing device
  projects use them). Empty/whitespace-only names are rejected
  (`invalid_argument`/`project_exists` as appropriate); leading digits get the existing
  `p` prefix; name becomes the directory name; duplicates rejected. No new minimum
  length.
- **Path traversal / absolute paths / symlinks:** every tool rejects `..`/traversal,
  absolute paths, NUL, and symlink escapes through `safeResolve`/canonical checks;
  symlinks are never followed; errors `path_escape`/`invalid_path`/
  `symlink_not_allowed`.
- **Non-editable/protected paths:** `src/lib.rs` and arbitrary files rejected;
  `Cargo.toml`/`src/main.rs` cannot be renamed/deleted.
- **Oversized/invalid/binary files:** 1 MiB cap, strict UTF-8, binary reject; explicit
  errors (§4).

---

## 6. Error codes and result conventions

- Every tool returns MCP `content` text (JSON string) + `structuredContent` object;
  success shape includes `ok: true` plus tool fields (or no `ok` for M1
  `list_projects` compatibility? Keep M1 `list_projects` shape unchanged; new tools use
  `structuredContent` with explicit fields and `isError:false`).
- Tool-level failures return `isError: true`, content text = message, structuredContent:
  `{"error":{"code":"<machine_code>","message":"...","details":{...}}}`. Protocol-level
  failures remain JSON-RPC errors (`-32600`, `-32601`, `-32602`, `-32700`); no token or
  app-private absolute paths in messages.
- Machine codes (stable, documented): `invalid_argument`, `invalid_path`,
  `path_escape`, `symlink_not_allowed`, `project_not_found`, `project_exists`,
  `file_not_found`, `file_exists`, `not_editable`, `protected_file`, `not_a_file`,
  `not_a_directory`, `file_too_large`, `invalid_utf8`, `binary_file`, `no_match`,
  `ambiguous_match`, `write_failed`, `import_invalid`, `unknown_tool`, `project_busy`.
- Paths are always project-relative; project names are validated/sanitized; no
  absolute `/data/...` paths in results or errors.
- M2 file/project tools are synchronous and bounded; no job IDs needed (M3 adds jobs).
- `open_project`: updates recent/active selection, returns `{name, kind, files?}`;
  does not change disk. Two clients allowed; last write wins.

---

## 7. “AI active” indicator

**Recommendation: per live session + active tool call, with a short idle tail.**

- Server tracks sessions in `McpStatusStore` (already has sessions + calls). A session is
  “active” if it has made a request within the last **60 s** (same threshold as M1
  status report `active=true`) or if a tool call is currently executing; indicator
  shows “AI active” while any session is active or any call is running.
- Show app-wide in the top bar/home/editor (a small chip/banner, not a blocking overlay;
  no focus/keyboard change). Include in MCP status report: active flag per session.
- Trade-offs: per-call would flicker on/off for every file edit and miss the “session
  live” meaning; per-session with idle timeout can show active for up to 60 s after last
  call (acceptable; makes the AI visibly present while OpenCode is connected).
  M2 can use 60 s; tune in M6 if noisy.
- Session expiry remains 30 days / 64 LRU from M1.1; indicator does not imply a lock.

---

## 8. M1 backlog folded into M2

### 8.1 Status screen logs method/path of every 404 and other non-2xx response

- Extend `McpStatusStore` with a bounded `non2xx` ring (e.g., 50 entries):
  `{timestampMs, method, path, httpStatus, jsonRpcCode?, message?, sessionIdShort?}`.
  Record every HTTP response with status not 2xx (400/401/403/404/405/413/500, etc.) and
  every unknown-path 404 before auth; **never record Authorization/token/body
  secrets**. Include method + path as received (bounded length), e.g.
  `POST /mcp`, `GET /mcp`, `POST /nope`.
- Status screen section “Recent non-2xx” with selectable rows; Copy report includes
  timestamp/method/path/status/code/message; no token. Cap and expose counts.
- Keep the **unreproduced 404 observation open** (M1: 1000 no-token live requests + 200
  curl + 600 harness requests all 401; no reproduction). This logging is how we capture
  it if it recurs; do not claim the 404 is solved.

### 8.2 Missing token vs invalid token

- In `McpHttpServer.authorize`: distinguish `missing` (no Authorization header),
  `malformed` (not `Bearer <token>`), and `invalid` (wrong token) while still returning
  the same plain 401 without `WWW-Authenticate`/OAuth challenge. Record counts and
  last timestamp for each in `McpStatusStore` (no token values).
- Status screen shows e.g. `auth: missing=3 (last 12:01:02) invalid=1 (last 12:05:10)`;
  Copy report includes counts/timestamps; tests assert no token values in report.
- Trade-off: slightly more state; no security leak because only classification/counts.

### 8.3 Config-writer helper for OpenCode 2.5.1

- Add a POSIX/busybox-compatible script (e.g. `scripts/mcp-test/write-opencode-config.sh`)
  that updates `~/.config/opencode/opencode.json` (or `$OPENCODE_CONFIG`) to set:
  `mcp.servers.rusty` = `{type:"remote", url:"http://127.0.0.1:8765/mcp",
  protocol:"legacy", oauth:false, headers:{Authorization:"Bearer
  {file:/public/.rusty-mcp-token}"}}`, preserving all unrelated config keys, with
  `--check`/dry-run and atomic write + backup; never embeds the literal token.
- Resolve the absolute token-file path with `readlink -f ~/.rusty-mcp-token` (Acode:
  `/public/.rusty-mcp-token`); verify the file exists, mode 600, and has **no trailing
  newline/CR**; if missing, instruct to run the Settings Copy setup command. Document
  both constraints (absolute path required; `printf '%s'`, no newline).
- Test: temporary HOME/config fixture; assert literal token count 0, exact snippet,
  preserves unrelated keys, idempotent; no token printed.

### 8.4 Disk-vs-MCP project-list check

- Because M2 adds file/project tools, verify `list_projects` against disk at two levels:
  1. **JVM/domain test:** fixture `projectsDir` with directories containing/without
     `Cargo.toml`; assert `list_projects` equals `ProjectManager.list()` and matches the
     expected on-disk set.
  2. **Device/MCP check:** via `create_project`/`delete_project`/`import_project` and
     `file_tree`, verify `list_projects` reflects the created/removed project; an
     agent in Acode cannot read Rusty's app-private directory directly (Android
     sandbox), so the device check uses MCP state transitions + the domain fixture test
     as the disk authority; report this limitation honestly.
- No absolute app-private paths in tool output.

---

## 9. Project and file tool contracts (summary)

| Tool | Arguments | Result / notes |
|---|---|---|
| `list_projects` | `{}` | M1 shape `{projects:[{name,kind}]}`; unchanged |
| `create_project` | `{name, template:"terminal"|"graphics_triangle"|"graphics_clear"}` | `{project:{name,kind}}`; sanitized name; reject existing |
| `open_project` | `{name}` | `{project:{name,kind}}`; updates recent; no disk change |
| `import_project` | `{name, files:{path:text}, assets?}` | copy/validate via `ProjectImporter` rules; reject existing; no SAF |
| `delete_project` | `{name}` | policy A: no guard/dialog; `project_busy` while building/running; never deletes outside `projectsDir` |
| `file_tree` | `{project, offset?, limit?}` | paginated editable files + metadata |
| `read_file` | `{project, path, offsetLine?, limitLines?}` | disk-only, exact line slice, pagination |
| `write_file` | `{project, path, content}` | atomic full replace; requires existing editable file |
| `patch_file` | `{project, path, old, new, replaceAll?}` | exact match; 0/ambiguous errors; atomic |
| `create_file` | `{project, path, content?}` | new editable file; rejects existing |
| `rename_file` | `{project, from, to}` | protected files rejected; `project_busy` while building/running; atomic |
| `delete_file` | `{project, path}` | policy A: no guard/dialog; protected rejected; `project_busy` while building/running |

---

## 10. Risks and PoC list

| ID | Risk | Mitigation / PoC |
|---|---|---|
| R1 | Watcher misses atomic-rename change or races Save | Polling + mtime/size/hash; PoC: AI write while editor open; test reload/notice; poll on resume |
| R2 | Unsaved human buffer overwritten by AI (by design) | Explicit notice + dirty discard; PoC UI check; document race window |
| R3 | Path/symlink escapes via new tools | Shared `safeResolve`/canonical checks; negative tests (`..`, absolute, symlink) |
| R4 | Large/binary/invalid UTF-8 content | 1 MiB cap, strict UTF-8/binary reject, output caps/pagination; unit tests |
| R5 | Concurrent writes from two sessions/UI | Atomic rename; last-write-wins; test no torn files; no locks |
| R6 | Focus/keyboard/screen takeover on reload/indicator | State-only Compose updates; no requestFocus/dialog; guided manual check |
| R7 | `import_project` without SAF | File-map JSON with same validation; PoC test terminal/graphics/rejections |
| R8 | Config writer breaks user's OpenCode config | Preserve keys, backup/atomic, `--check`, temp-HOME test, literal-token count 0 |
| R9 | Non-2xx logging leaks token/body | Log method/path/status/code/message only; redaction test; token count 0 |
| R10 | 404 observation recurs unnoticed | Add method/path logging; keep observation open; capture raw request/response |
| R11 | Delete misuse (policy A, no guard) | User accepted (git recovery); protected/path rules still apply; no confirmation dialogs |
| R12 | AI active indicator flicker/stale | Session TTL 60 s + active call; manual check; report flag |
| R13 | Busy consistency check missing race (delete/rename during build/run) | Shared domain busy registry across UI/MCP; PoC: build/run then delete/rename → `project_busy`; test no disk change |
| R14 | “Restore my version” snapshot becomes stale/leaks memory | Keep only current-file snapshot while disk version unchanged; clear on disk change/navigation/restore; no server involvement; manual check |
| R15 | Two slices drift (M2a/M2b) | Separate gates/tags `v0.3.2-m2a` and `v0.3.3-m2b`; cumulative `run.sh m2a`/`m2b`; no M2b UI changes in M2a |
| R16 | Triggering “delete/rename during a build/run” from automated `run.sh m2a` without M3 build tools | Pre-M2a PoC: shared busy registry + deterministic domain/instrumentation fixture, and/or guided tap to start Run while script calls delete/rename; exact mechanism to be agreed before M2a code |

**PoC list (before M2a code / during slices):** (1) **atomic temp-file + rename on
app-private storage** (ext4/f2fs) with concurrent reader/writer, and leftover-temp
cleanup; (2) shared domain + busy registry (UI/MCP) with build/run busy checks; (3)
patch exact-match/ambiguity/limits unit tests; (4) file_tree/read_file pagination/
UTF-8/binary/size tests; (5) two-session concurrent write/read test; (6) file-map
import_project test; (7) status logging/auth counters/config-writer tests; (8)
disk-vs-MCP project-list fixture test; (9) M2b watcher/reload/dirty restore-version +
Save/Run split UI checks; (10) delete/rename during build/run trigger for `run.sh m2a`
without M3 build tools (busy-fixture vs guided Run tap) — settle before M2a code.

---

## 11. Test plan (two slices; extends M1 kit; same gating rules)

### 11.1 Slice gates and tags

- **M2a** is implemented and released first (tag **`v0.3.2-m2a`**, prerelease). Gate:
  all M1 + M2a `must` checks PASS on the arm64 device as reported by the user; stop and
  wait for review/approval before starting M2b.
- **M2b** is implemented and released second (tag **`v0.3.3-m2b`**, prerelease). Gate:
  all M1 + M2a + M2b `must` checks PASS on the arm64 device as reported by the user;
  stop before M3.
- Each slice ships its own device checklist (`docs/device-test-mcp-m2a.md`,
  `docs/device-test-mcp-m2b.md`) and report files; status per check is
  `PASS` / `FAIL` / `BLOCKED` / `NOT TESTED`. Device PASS only from the user's reported
  runs; CI green is never a substitute. No M3 work.
- `run.sh m2a` runs **all M1 checks + M2a checks** (cumulative); `run.sh m2b` runs
  **all M1 + M2a + M2b checks** (cumulative). Reports:
  `mcp-report-m2a-<app-version>-<abi>-<timestamp>.md` and
  `mcp-report-m2b-<app-version>-<abi>-<timestamp>.md`; one line per check
  `[PASS|FAIL|BLOCKED] <id>: ... (<evidence>)`; raw failure evidence (token redacted);
  non-zero exit if any `must` FAIL/BLOCKED/NOT TESTED. A check that passes on curl but
  fails through OpenCode is **FAIL**.

### 11.2 Automated checks (`run.sh m2a` / `run.sh m2b`)

| ID | Slice | Check | Must? |
|---|---|---|---|
| M1-01..M1-27 | cumulative | All M1 checks (v0.3.1-m1 baseline) re-run as regression; M1-26 remains automated OpenCode tool call | must |
| M2-01 | M2a | `list_projects` returns disk projects; create/open/delete transitions reflected | must |
| M2-02 | M2a | `create_project` terminal + graphics templates; duplicate rejected | must |
| M2-03 | M2a | `open_project` marks recent/returns kind; missing project error | must |
| M2-04 | M2a | `import_project` file-map copy validates/layout; existing rejected; workspace/path-dep rejected | must |
| M2-05 | M2a | `delete_project` policy A: executes immediately (no confirm flag/dialog), forgets recent; protected/outside impossible | must |
| M2-06 | M2a | `file_tree` lists editable files, excludes target/.git/.cargo/.rusty-*/temp; pagination | must |
| M2-07 | M2a | `read_file` returns disk content only; line pagination/limits | must |
| M2-08 | M2a | `write_file` atomic replace; read-back matches; missing file error | must |
| M2-09 | M2a | `patch_file` exact match success; rest unchanged | must |
| M2-10 | M2a | `patch_file` zero matches → `no_match` | must |
| M2-11 | M2a | `patch_file` multiple matches → `ambiguous_match` unless `replaceAll:true` | must |
| M2-12 | M2a | `create_file` new empty/content; existing → `file_exists` | must |
| M2-13 | M2a | `rename_file` works; protected files rejected; target exists rejected | must |
| M2-14 | M2a | `delete_file` policy A: executes immediately (no confirm flag/dialog); protected files rejected | must |
| M2-15 | M2a | path traversal (`..`, nested `a/../..`) rejected | must |
| M2-16 | M2a | absolute paths and outside paths rejected | must |
| M2-17 | M2a | symlink escape rejected / not followed | must |
| M2-18 | M2a | oversized file (>1 MiB) read/write/patch rejected | must |
| M2-19 | M2a | invalid UTF-8 and binary files rejected | must |
| M2-20 | M2a | concurrent edits from two sessions: last-write-wins, no torn file, both sessions work | must |
| M2-21 | M2a | non-editable path (`src/lib.rs`, arbitrary file) rejected | must |
| M2-22 | M2a | `read_file` output cap/pagination (`truncated`, `nextOffsetLine`) | must |
| M2-23 | M2a | `file_tree` pagination/limits (`truncated`, `nextOffset`) | must |
| M2-24 | M2a | disk-vs-MCP project-list consistency (create/delete transitions + domain fixture) | must |
| M2-25 | M2a | status screen logs method/path for 404 and other non-2xx; no token | must |
| M2-26 | M2a | missing vs invalid token counts/timestamps; report no token | must |
| M2-27 | M2a | config-writer helper writes file-based config, preserves keys, 0 literal token, absolute path/no newline | must |
| M2-28 | M2a | token-redaction self-check on generated M2 report | must |
| M2-29 | M2a | busy consistency: `delete_project`/`rename_file`/`delete_file` while project is building or running → `project_busy`, no disk change | must |
| M2-30 | M2a | project name validation: short names `g`, `i`, `o` valid; empty/whitespace rejected; duplicate rejected | must |
| M2-31 | M2a | guided M2a UI check: status screen shows non-2xx method/path + missing/invalid token counts; Copy report | must/manual |
| M2-32 | M2b | editor reloads when AI edits the open file (~500 ms polling + on-resume) | must/manual |
| M2-33 | M2b | dirty-buffer AI-wins reload + inline notice (no dialog/focus) + “Restore my version” snapshot if disk version unchanged | must/manual |
| M2-34 | M2b | Save/Run split: Run never saves, builds from disk; unsaved marker visible and not included | must/manual |
| M2-35 | M2b | “AI active” indicator per live session (60 s tail) + active tool call, non-blocking | must/manual |
| M2-36 | M2b | no focus/keyboard/screen takeover while AI creates/edits/renames/deletes | must/manual |
| M2-37 | M2b | project tree/dropdown updates on AI create/rename/delete; delete/rename of open file notice + list update | must/manual |

- Negative tests mandatory in M2a: path traversal, absolute paths, symlinks, oversized
  files, invalid UTF-8/binary, ambiguous patch, two-session concurrent edits, delete/
  rename during build/run (`project_busy`), wrong/missing token (M1). M2b adds manual
  focus/keyboard/reload/unsaved checks.

### 11.3 Guided scripts (style of `manual-m1.sh`; user only taps or looks)

- **`scripts/mcp-test/manual-m2a.sh`** (POSIX/busybox, no jq, no token in report):
  performs non-2xx/auth requests and prompts the user to open Settings → MCP status /
  report, check the new non-2xx method/path rows and missing/invalid token counts, tap
  Copy report and paste until `END`; verifies sections and token redaction. Covers
  M2-31; other M2a checks are automated by `run.sh m2a`.
- **`scripts/mcp-test/manual-m2b.sh`**: script performs MCP file operations itself
  (reads token file internally, never prints it), prints short `TAP NOW:` / `LOOK NOW:`
  prompts and polls where possible; user only taps/looks, no multi-line typing/helper
  processes. Covers M2-32..M2-37: editor reload while AI edits open file; dirty-buffer
  notice + Restore my version; Save vs Run split and unsaved marker; AI-active
  indicator; no focus/keyboard/screen takeover; project tree updates and open-file
  delete/rename notice. Writes `mcp-manual-m2b-<timestamp>.md`.

### 11.4 Device checklists and APKs

- **M2a:** `docs/device-test-mcp-m2a.md`, release `v0.3.2-m2a` (signed prerelease APK),
  `run.sh m2a` + `manual-m2a.sh`; stop after device run.
- **M2b:** `docs/device-test-mcp-m2b.md`, release `v0.3.3-m2b` (signed prerelease APK),
  `run.sh m2b` + `manual-m2b.sh`; stop after device run.
- Each report states app version and ABI; device PASS only from the user's reported
  runs; known gaps listed explicitly and approved by the user. No M2 production code
  before this design is approved; no M3 work during M2.

---

## 12. M2b amendments (2026-12-21, user-requested)

These are folded into M2b (`v0.3.3-m2b`) and do not change M2a tool contracts:

1. **MCP test mode (fixture hardening).** Test-only routes (`/test/fixture`,
   `/test/status`) must not be reachable in normal operation. Add a Settings switch
   **“MCP test mode”**, OFF by default and auto-off on service/app restart. When OFF,
   `/test/fixture` (and `/test/status`) must return the same 404 as any unknown path.
   `run.sh m2b` must prompt the user to enable test mode (TAP) before fixture-based
   checks and disable it afterwards, and include must checks: fixture 404 with test mode
   off; fixture works with test mode on; test mode is off after a service restart.
   Consider also making `busy_release` idempotent/quiet or only calling it for projects
   that acquired fixture busy state.
2. **Carried manual rows re-verified in one guided pass.** `manual-m2b.sh` must
   re-verify the M1 manual rows carried from `v0.3.1-m1` (M1-16, M1-17, M1-18, M1-20,
   M1-21, M1-23) in addition to M2b UI rows (M2-32..M2-37) in one guided pass on the
   final APK. The user only taps and looks. `run.sh m2b` stays cumulative and includes
   the 10-minute screen-off timer.
3. **Editable-file rules documented.** `lib.rs` remains intentionally non-editable
   (generated wrapper); editable set is `Cargo.toml` + `src/**/*.rs` except
   `src/lib.rs`; protected rename/delete set is `Cargo.toml`, `src/main.rs`,
   `src/lib.rs` (documented in `docs/device-test-mcp-m2a.md` §2b).


---

## 13. M2b.1 patch amendments (2026-12-22)

1. **State-driven manual test.** Replace fixed user-action timers with a read-only
   `/test/ui` route (MCP test mode ON only; otherwise unknown-path 404) exposing open
   project/file, dirty, content, notice, Restore-button state, chip state, run status,
   dropdown/Home lists, app-resumed, and a step banner. `manual-m2b.sh` waits for the
   user's actual action, shows the step in an in-app TEST MODE banner, and asks y/n only
   for visual/no-focus facts while that state is still on screen.
2. **Status screen usability.** Copy report has a top summary (last call, last error,
   auth counts, latest non-2xx, active sessions/tool calls) and newest-first non-2xx/tool
   call lists, so M1-16/M2-31 can be checked without scrolling through 50 entries.
3. **Emulator UI tests.** Drive the real Compose screens for M2-32..M2-37 (reload while
   open/on resume, dirty AI-wins + Restore, Save/Run split, AI-active chip, Home/file
   dropdown updates, open-file rename/delete notices, no dialogs/focus takeover).
4. **Release.** Signed patch APK `v0.3.4-m2b1`; full cumulative `run.sh m2b` + state-driven
   `manual-m2b.sh` must run again on that APK.


### 13.1 M2b.2 patch (2026-12-22)

- `EditorBufferStore` keeps the current buffer, notice and Restore-my-version snapshot
  in app-scoped memory (never disk/MCP) so they survive MainActivity recreation when the
  user switches to the Acode terminal; cleared on Back/Save/restore/disk change.
- `manual-m2b.sh` waits for the user's confirmation after Restore and does not advance
  to the next AI write until that restored state has been observed, eliminating the
  overwrite race that made Restore disappear.
- Emulator UI test recreates the Activity while the Restore button is showing and
  verifies the button still restores the unsaved version.
