# Rusty MCP Server — Phase M2 Design and Test Plan

**Status:** DESIGN ONLY — no production code; awaiting user approval before M2 implementation.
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

**Open question for the user (do not decide alone):** deletion policy (§5). Everything
else in this document is a recommendation for approval.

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
- **File deleted externally:** keep editor open with a notice “file removed from disk”
  and a read-only/disabled Save state until the user picks another file; do not crash.
- **File list changes:** AI create/rename/delete updates the dropdown on next poll;
  no focus change, no navigation, no screen takeover. If the open file was renamed
  externally, show the notice and keep the old path until the user selects the new one
  (or reload the renamed path if unambiguous).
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

## 5. Open question: deletion policy (user decision required)

`mcp.md` M2 lists `delete_project` and `delete_file`. The global decision says “no
locking or safety mechanism for user-vs-AI conflicts; the AI wins.” Deletion is
different: it is irreversible and can destroy work unrelated to a conflict. **Do not
decide alone; choose one:**

| Option | Behavior | Pros | Cons |
|---|---|---|---|
| **A. Both in M2, no extra guard** | `delete_file` and `delete_project` execute immediately; protected files still cannot be deleted; path safety still applies. | Matches “no safety mechanism” and the scope list; simplest; agent can clean up. | An agent mistake deletes a project/source irreversibly; no undo (no trash). |
| **B. Both in M2 with minimal machine guard** | Require explicit `confirm: true` and/or exact project name for `delete_project`; `delete_file` maybe no guard or `confirm:true` for existing non-empty file; still no interactive UI/lock. | Cheap, machine-readable, catches accidental calls; doesn’t require user interaction. | Agents must pass a flag; slightly more schema; not a true safety barrier. |
| **C. `delete_file` in M2, `delete_project` later (M3/M6)** | File deletion allowed (source cleanup); project deletion deferred until a backup/trash policy exists. | Limits blast radius of the most destructive operation. | Deviates from the M2 tool list; `delete_project` acceptance deferred. |

**Recommendation for discussion:** **B** is the smallest guard that still fits headless
“no safety” (no prompt/lock, just an explicit argument), with `delete_project` requiring
`confirm:true` and exact project name; if you prefer the literal scope/no-safety rule,
choose **A**. **C** is safest but narrows M2. Tests for M2-05/M2-14 are conditional on
this answer.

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
  `ambiguous_match`, `write_failed`, `import_invalid`, `unknown_tool`.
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
| `delete_project` | `{name, confirm?}` | **policy Q1**; never deletes outside `projectsDir` |
| `file_tree` | `{project, offset?, limit?}` | paginated editable files + metadata |
| `read_file` | `{project, path, offsetLine?, limitLines?}` | disk-only, exact line slice, pagination |
| `write_file` | `{project, path, content}` | atomic full replace; requires existing editable file |
| `patch_file` | `{project, path, old, new, replaceAll?}` | exact match; 0/ambiguous errors; atomic |
| `create_file` | `{project, path, content?}` | new editable file; rejects existing |
| `rename_file` | `{project, from, to}` | protected files rejected; atomic |
| `delete_file` | `{project, path, confirm?}` | **policy Q1**; protected rejected |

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
| R11 | Delete misuse (Q1) | User decision on guard; tests conditional on Q1 |
| R12 | AI active indicator flicker/stale | Session TTL 60 s + active call; manual check; report flag |

**PoC list (before/with implementation):** (1) shared domain + atomic write + watcher
reload on host/device; (2) patch exact-match/ambiguity/limits unit tests; (3) file_tree/
read_file pagination/UTF-8/binary/size tests; (4) two-session concurrent write/read test;
(5) UI Save/Run split + unsaved marker + AI-active + reload notice; (6) file-map
import_project test; (7) status logging/auth counters/config-writer tests; (8)
disk-vs-MCP project-list fixture test.

---

## 11. Test plan (extends M1 kit; same gating rules)

### 11.1 Automated kit: cumulative `scripts/mcp-test/run.sh m2`

- `run.sh m2` runs **all M1 checks + M2 checks** (cumulative), prints one line per check
  `[PASS|FAIL|BLOCKED] <id>: ... (<evidence>)`, writes
  `mcp-report-m2-<app-version>-<abi>-<timestamp>.md`, includes raw failure evidence
  (token redacted), non-zero exit if any `must` FAIL/BLOCKED/NOT TESTED. M1 rows remain
  must; M2 rows below are must unless marked should. `run.sh all` remains future.
- Check IDs (proposed; final list in implementation PR):

| ID | Check | Must? |
|---|---|---|
| M2-01 | `list_projects` returns disk projects; create/open/delete transitions reflected | must |
| M2-02 | `create_project` terminal + graphics templates; existing name rejected | must |
| M2-03 | `open_project` marks recent/returns kind; missing project error | must |
| M2-04 | `import_project` file-map copy validates/runs layout; existing rejected; workspace/path-dep rejected | must |
| M2-05 | `delete_project` policy per Q1 (exact behavior tested) | must (Q1) |
| M2-06 | `file_tree` lists editable files, excludes target/.git/.cargo/.rusty-*; pagination | must |
| M2-07 | `read_file` returns disk content only; line pagination/limits | must |
| M2-08 | `write_file` atomic replace; read-back matches; missing file error | must |
| M2-09 | `patch_file` exact match success; rest unchanged | must |
| M2-10 | `patch_file` zero matches → `no_match` | must |
| M2-11 | `patch_file` multiple matches → `ambiguous_match` unless `replaceAll:true` | must |
| M2-12 | `create_file` new empty/content; existing → `file_exists` | must |
| M2-13 | `rename_file` works; protected files rejected; target exists rejected | must |
| M2-14 | `delete_file` policy per Q1; protected files rejected | must (Q1) |
| M2-15 | path traversal (`..`, nested `a/../..`) rejected | must |
| M2-16 | absolute paths and outside paths rejected | must |
| M2-17 | symlink escape rejected / not followed | must |
| M2-18 | oversized file (>1 MiB) read/write/patch rejected | must |
| M2-19 | invalid UTF-8 and binary files rejected | must |
| M2-20 | concurrent edits from two sessions: last-write-wins, no torn file, both sessions work | must |
| M2-21 | non-editable path (`src/lib.rs`, arbitrary file) rejected | must |
| M2-22 | `read_file` output cap/pagination (`truncated`, `nextOffsetLine`) | must |
| M2-23 | `file_tree` pagination/limits (`truncated`, `nextOffset`) | must |
| M2-24 | disk-vs-MCP project-list consistency (create/delete + fixture) | must |
| M2-25 | status screen logs method/path for 404 and other non-2xx; no token | must |
| M2-26 | missing vs invalid token counts/timestamps; report no token | must |
| M2-27 | config-writer helper writes file-based config, preserves keys, 0 literal token | must |
| M2-28 | token-redaction self-check on M2 report | must |
| M2-29 | M1 regression suite (all M1 checks in cumulative m2 run) | must |

- Negative tests mandatory: path traversal, absolute paths, symlinks, oversized files,
  invalid UTF-8, binary, ambiguous patch, two-session concurrent edits, wrong/missing
  token (M1).
- A check that passes on curl but fails through OpenCode is **FAIL**.

### 11.2 Guided UI script (manual, style of `manual-m1.sh`)

Add `scripts/mcp-test/manual-m2.sh` (POSIX/busybox, no jq, no token in report): the
script performs MCP file/project operations itself (via token file, never printing it)
and prints short `TAP NOW:` / `LOOK NOW:` prompts; the user only taps or looks (no
multi-line typing/helper processes). It records PASS/FAIL from user visual confirmation
or reports “USER VISUAL REQUIRED” for the final report; user replies PASS/FAIL per row.

Rows: M2-30 editor reload when AI edits open file (script writes marker via
`write_file`; user sees reload); M2-31 dirty-buffer AI-wins notice (script edits while
user has unsaved text; notice appears, no dialog/focus change); M2-32 Save vs Run split
+ unsaved marker (user edits without Save, taps Run; build uses disk; marker shows
unsaved not included); M2-33 AI active indicator while session live; M2-34 no focus/
keyboard/screen takeover while AI creates/edits/renames/deletes; M2-35 project tree
updates in UI. Report file `mcp-manual-m2-<timestamp>.md`.

### 11.3 Manual device checklist + APK

- `docs/device-test-mcp-m2.md` (same style as M1): install, enable MCP, run `run.sh m2`
  (cumulative), run guided UI script, record PASS/FAIL/NOT TESTED, paste reports.
- One tagged signed APK for M2 (proposed tag **`v0.3.2-m2`**, prerelease true, based on
  `v0.3.1-m1` baseline; final tag decided at release). Every report states app version
  and ABI; device PASS only from the user's reported run; CI green is not a substitute.
- Gate: all M2 `must` checks PASS on arm64 device before M3; known gaps listed
  explicitly and approved by user. No M2 production code before this design is
  approved.
