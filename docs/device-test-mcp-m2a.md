# Device test checklist — MCP Phase M2a

**Status (2026-12-21): M2a APPROVED on `v0.3.2-m2a`** — automated run
`PASS=51 FAIL=0 BLOCKED=0 NOT_TESTED=0` (`mcp-report-m2a-0.3.2-m2a-arm64-v8a-20261221-052026.md`);
manual M2-31/M2-29L PASS after the harness fix (`mcp-manual-m2a-20261221-093057.md`);
carried M1 manual rows remain from `v0.3.1-m1` (re-verified in M2b's guided pass).
M2a implements the project/file MCP tools, shared app-scoped domain, atomic file writes,
busy consistency, status/auth logging, the OpenCode config-writer helper, and the
disk-vs-MCP project-list check. It has **no editor UI behavior changes** (Save/Run split,
watcher/reload, dirty-buffer notice, and AI-active indicator are M2b).

**Baseline:** M1 APPROVED on `v0.3.1-m1` (all 27 M1 checks PASS; see
`docs/device-test-mcp-m1.md`). The unreproduced 404 observation remains **open**; M2a's
non-2xx logging captures method/path if it recurs, and does not claim it is solved.

**Build:** release-signed `rusty-v0.3.2-m2a-arm64.apk` (prerelease).
**Device:** Xiaomi 220333QAG, Android 12 (API 31), arm64-v8a.
**Client environment:** OpenCode 2.5.1 inside the Alpine terminal of the Acode app (not
Termux; read "Termux" in `mcp.md` as this environment).
**Date:** ____________  **Result:** PASS / FAIL / BLOCKED / NOT TESTED per row.

Only a user-reported run on this device can be recorded as PASS; CI green is not a
substitute. Paste the `scripts/mcp-test/run.sh m2a` report and the
`scripts/mcp-test/manual-m2a.sh` report.

**Prerequisite:** the on-device Rust toolchain must be installed (needed for the
graphics-template check M2-02 and for the live busy check M2-29L, which taps **Save &
Run**). If a check reports `toolchain_not_installed`, install the toolchain and re-run the
full cumulative script.

## 0. Install and configure

1. Install the M2a APK over the M1 build (same release key; in-place).
2. Confirm the M1 token files still exist (mode 600, token-only file has no trailing
   newline):
   `ls -l ~/.rusty-mcp.env ~/.rusty-mcp-token`
   If missing, run **Settings → AI access (MCP) → Copy setup command** and paste it in
   Acode Alpine (same command as M1).
3. Use the new idempotent config-writer helper instead of hand-editing the OpenCode
   config. It resolves the absolute token path, refuses a trailing newline or bad mode,
   preserves unrelated keys, writes atomically with a backup, and never embeds or prints
   the literal token:

```sh
sh scripts/mcp-test/write-opencode-config.sh --check
sh scripts/mcp-test/write-opencode-config.sh --write
sh scripts/mcp-test/write-opencode-config.sh --write
sh scripts/mcp-test/write-opencode-config.sh --check
```

Expected: `--check` initially reports `MISMATCH` or `OK`; `--write` prints `UPDATED` the
first time and `UNCHANGED` the second (idempotent); final `--check` prints `OK` with
`Bearer {file:/public/.rusty-mcp-token}` and `literal token occurrences: 0`. Unrelated
config keys (for example `model`, other `mcp.servers` entries) remain present. The JSON
contains `"type": "remote"`, `"url": "http://127.0.0.1:8765/mcp"`,
`"protocol": "legacy"`, `"oauth": false`, and the file-based Authorization header.
4. Open **Settings → AI access (MCP)** and enable it while Rusty is open. Confirm the
   ongoing notification and active port `8765` (or the reselected port if busy).
5. Verify `opencode --version` is 2.5.1 and `opencode mcp list` shows
   `✓ rusty connected`.

## 1. Script checks — `scripts/mcp-test/run.sh m2a` (cumulative M1 + M2a)

Run in the Acode Alpine terminal:

```sh
. ~/.rusty-mcp.env
sh scripts/mcp-test/run.sh m2a
```

`run.sh m2a` is **cumulative**: it runs all M1 checks (including the M1 10-minute
background timer/screen-off prompt) and then all automated M2a checks. It writes
`mcp-report-m2a-<app-version>-<abi>-<timestamp>.md` and exits non-zero unless every
required check is PASS. Paste the generated report.

### Automated M2a checks

| ID | Check | Expected | Result |
|---|---|---|---|
| M2-01 | `list_projects`/create/open/delete transitions | Project appears/disappears; `kind=terminal` | |
| M2-02 | `create_project` terminal + graphics templates; duplicate rejected | Both templates return correct kind; duplicate → `project_exists` (requires toolchain) | |
| M2-03 | `open_project` kind + missing project error | Missing → `project_not_found` | |
| M2-04 | `import_project` file-map copy/validation/layout | Import ok; duplicate → `project_exists`; workspace and escaping path dep → `import_invalid`; graphics detection `graphics` | |
| M2-05 | `delete_project` policy A (no confirm/name guard/dialog) | Deletes immediately; absent from list | |
| M2-06 | `file_tree` editable files/exclusions/pagination | Lists `Cargo.toml`, `src/main.rs`, extra `.rs`; excludes `src/lib.rs`; first page truncated | |
| M2-07 | `read_file` disk content + line pagination | Disk lines only; offset/limit honored; missing → `file_not_found` | |
| M2-08 | `write_file` atomic replace, read-back, missing | Read-back matches; missing → `file_not_found` | |
| M2-09 | `patch_file` exact match | Replacement applied; rest unchanged | |
| M2-10 | `patch_file` zero matches | `no_match` | |
| M2-11 | `patch_file` multiple matches | `ambiguous_match` unless `replaceAll:true` | |
| M2-12 | `create_file` new + existing rejected | New created; existing → `file_exists` | |
| M2-13 | `rename_file` works/protected/target exists | Protected → `protected_file`; existing target → `file_exists` | |
| M2-14 | `delete_file` policy A + protected rejected | Deletes immediately; `src/main.rs` → `protected_file` | |
| M2-15 | Path traversal (`..`, nested `a/../..`) rejected | `path_escape` | |
| M2-16 | Absolute paths rejected | `path_escape` | |
| M2-17 | Symlink escape rejected | `symlink_not_allowed`; target never read | |
| M2-18 | Oversized file (>1 MiB) read/write/patch rejected | `file_too_large` | |
| M2-19 | Invalid UTF-8 and binary files rejected | `invalid_utf8` and `binary_file` | |
| M2-20 | Concurrent writes from two sessions | Both sessions work; final file is one complete version, no torn bytes | |
| M2-21 | Non-editable paths (`src/lib.rs`, `Cargo.lock`) rejected | `not_editable` | |
| M2-22 | `read_file` output pagination metadata | `truncated`, `nextOffsetLine`, `endLine` correct | |
| M2-23 | `file_tree` pagination metadata | `offset`, `limit`, entries correct | |
| M2-24 | Disk-vs-MCP project-list consistency | Create/delete transitions reflected in `list_projects` | |
| M2-25 | Status logs method/path for 404 and other non-2xx | `POST /nope status=404`, `GET /mcp status=405`, `POST /mcp status=401` in status store/report | |
| M2-26 | Missing vs invalid vs malformed token counts/timestamps | Counts >0 and last timestamps present; no token value | |
| M2-27 | Config-writer helper | File-based config, preserves keys, 0 literal token, idempotent, no token printed | |
| M2-28 | Token-redaction self-check on generated M2 report | Token occurrences = 0 | |
| M2-29 | Busy consistency: delete/rename during build and run phases | `delete_project`, `rename_file`, `delete_file` → `project_busy`; `file_tree`/`list_projects` unchanged; after release delete succeeds | |
| M2-30 | Project name validation | Short names (`g`, `i`, `o` if present, free one-letter name) valid; whitespace → `invalid_argument`; duplicate → `project_exists` | |

**Disk-vs-MCP limitation:** an agent in Acode cannot read Rusty's app-private
`filesDir/projects` directly (Android sandbox), so the device check uses MCP state
transitions plus the domain/JVM test as the disk authority. No absolute app-private paths
appear in tool output.

## 2. Guided manual checks — `scripts/mcp-test/manual-m2a.sh`

Run ONE command in Acode Alpine (after the `run.sh m2a` run):

```sh
sh scripts/mcp-test/manual-m2a.sh
```

The script reads the token file internally (never prints it) and writes
`mcp-manual-m2a-<timestamp>.md` with rows `M2-31` and `M2-29L`. Expected prompts:

1. It triggers non-2xx/auth requests (`POST /nope` 404, `GET /mcp` 405, missing/invalid/
   malformed token 401).
2. `TAP NOW: in Rusty open Settings → MCP status / report...` Check that the report on
   screen shows the recent non-2xx rows with method/path/status and the `auth:
   missing=... invalid=... malformed=...` counts/timestamps. Tap **Copy report**, paste
   it in the terminal, then type a line containing only `END`; answer `y/n` to the
   confirmation question. The script verifies the sections and that the token is absent.
3. The script creates a throwaway project `mcp_test_<timestamp>`, writes an infinite-loop
   `src/main.rs`, and prompts:
   `TAP NOW: in Rusty open project mcp_test_<timestamp> and tap "Save & Run" once. Wait until it is running... Do not tap Stop yet.`
   It polls the shared busy registry, then automatically checks `delete_project`,
   `rename_file`, and `delete_file` while running: all must return `project_busy`, and
   `file_tree`/`list_projects` snapshots must be unchanged.
4. `TAP NOW: in Rusty tap Stop to stop the running program.` After idle, the script
   deletes the project via MCP, asserts it is absent from `list_projects`, and records
   `cleanup=gone`. Its exit trap also attempts cleanup if the script is interrupted.
5. Paste the generated `mcp-manual-m2a-*.md` report.

| ID | Step | Expected | Result |
|---|---|---|---|
| M2-31 | Manual: open Settings → MCP status/report; tap Copy report; paste; confirm | Status screen shows recent non-2xx method/path rows and missing/invalid/malformed counts + timestamps; copied report contains them with 0 token occurrences | |
| M2-29L | Manual live busy: open throwaway project, tap **Save & Run**, wait, then tap **Stop** | While running: `delete_project`/`rename_file`/`delete_file` return `project_busy`, and `file_tree`/`list_projects` are unchanged; after Stop, delete succeeds; throwaway project is gone (`cleanup=gone`) | |

**Live busy note:** the script polls every second for up to 600 s by default
(`RUSTY_MCP_M2A_BUSY_WAIT` overrides; use a larger value if the first compile is slow).
Do not open another modal or edit the project during this check; only tap **Save & Run**
and later **Stop**. If the toolchain is missing, the run cannot start and M2-29L reports
FAIL/BLOCKED with evidence.

## 2b. Editable-file rules (`M2-06`, `M2-21`)

M2a deliberately exposes only the files the Rusty editor owns:

- **Editable** (`file_tree`, `read_file`, `write_file`, `patch_file`, `create_file`,
  `rename_file`, `delete_file`): `Cargo.toml` and `src/**/*.rs` **except**
  `src/lib.rs`. Paths are project-relative, `/`-separated, no `..`/absolute paths, and
  no symlink component is followed.
- **Protected** (rename/delete rejected with `protected_file`): `Cargo.toml`,
  `src/main.rs`, and `src/lib.rs`.
- **Non-editable** (`not_editable`): `src/lib.rs` (the generated Rusty `cdylib`
  wrapper that includes `src/main.rs`), `Cargo.lock`, `.rusty-*` metadata, `target/`,
  `.git/`, `.cargo/`, and arbitrary files outside `Cargo.toml`/`src/**/*.rs`.

`src/lib.rs` is intentionally non-editable because Rusty generates it (`include!(
"main.rs")` plus the terminal or graphics entry wrapper) and `ProjectManager.ensureWrapper`
/ `import_project` may regenerate it. Allowing user edits would let the AI break or be
silently overwritten by the generated wrapper. **Limitation:** general library-style
projects (hand-written `src/lib.rs`, workspace members, extra manifests under subcrates,
`tests/`, `benches/`) cannot be fully edited through M2a/M2b tools; the editable set is
the current single-crate app layout. A later phase could distinguish a user-owned
`lib.rs` from the generated wrapper, or expose additional manifests, without changing the
path-safety rules.

## 2c. Test fixture endpoint (`/test/fixture`, `/test/status`)

For deterministic device tests, the release app currently exposes token-protected
test routes on the same loopback server:

- `POST /test/fixture` actions: `busy_acquire`/`busy_release`/`busy_query` on the shared
  in-memory busy registry (used by M2-29 and the live busy check), `symlink_create`
  (M2-17), `write_raw` (invalid UTF-8/binary, M2-19), and `write_sized` (M2-18).
- `POST /test/status` returns the bounded non-2xx/auth counters as JSON (used by M2-25/
  M2-26).

Both require the same Bearer token as `/mcp` (401 otherwise), but are reachable in
normal operation on a release build. Repeated `busy_release` 400s in the M2a report are
**expected cleanup noise**: `m2a_checks.py` calls `busy_release` for every throwaway
project, and the fixture returns 400 (`fixture_failed`) when that project has no
fixture-held busy handle. They are not M2a tool failures. **M2b hardening:** a Settings
switch **“MCP test mode”** (OFF by default, auto-off on service/app restart) will gate
these routes; when OFF, `/test/fixture` and `/test/status` must return the same 404 as any
unknown path, and `run.sh m2b` must require the user to enable the switch (TAP) before
fixture checks and disable it afterwards, with must checks for OFF-404, ON-working, and
OFF-after-restart.

## 3. Pass criteria

- All cumulative M1 automated checks PASS; M1 manual rows remain covered by the approved
  `v0.3.1-m1` baseline.
- All M2a automated must checks **M2-01–M2-30** PASS, including M2-28 token redaction.
- Manual **M2-31** and **M2-29L** PASS, with `cleanup=gone`.
- No token appears in either report; paste both reports.
- The unreproduced 404 observation remains open; if it recurs, the new status rows should
  identify its method/path and are required evidence for follow-up.
- **SAF importer behavior unchanged:** `ProjectImporterTest` remains green (10 tests
  before, 10 after); the shared pure rules delegate to `ProjectImportRules` without
  changing messages or validation behavior.
- Stop after M2a device verification and wait for review; do not start M2b until approved.
