# Device test checklist — MCP Phase M2b

**Status (2026-12-23): M2b APPROVED on `v0.3.4-m2b2`** — cumulative `run.sh m2b`
`PASS=54 FAIL=0 BLOCKED=0 NOT_TESTED=0` (`mcp-report-m2b-0.3.4-m2b2-arm64-v8a-20261222-151337.md`);
manual pass all rows PASS incl. M2-29L/M2-31/M2-32..M2-37, `cleanup=gone`
(`mcp-manual-m2b-20261222-165438.md`). `v0.3.3-m2b` was not approved; M2b.2 is the
approved M2b build. **M2b.2 fix:** the editor buffer/notice/Restore
snapshot is kept in an app-scoped in-memory store (`EditorBufferStore`) and MainActivity's
editor/navigation state is saved, so both survive Activity recreation when switching to
the terminal; the manual script no longer asks a y/n before the user taps Restore and
waits for the restored-state confirmation before the next AI write (no overwrite race). M2b implements the editor UI behavior: Save/Run
split, unsaved marker, ~500 ms polling file watcher + on-resume reload, dirty-buffer
AI-wins reload + inline notice + “Restore my version”, “AI active” indicator, and
project/file-list updates; plus **MCP test mode** fixture hardening and the one-pass
guided re-verification of carried manual rows.

**M2b.1 fixes (2026-12-22):** the v0.3.3-m2b manual pass used fixed 5/6/8 s timers while
the user was still in the terminal, so the AI write often happened before the user
reached Rusty (and M2-33 could not prove the buffer was dirty). The manual pass is now
state-driven: while MCP test mode is ON it reads the read-only `/test/ui` route, shows
the current step as a banner inside Rusty, waits for the user's action (for example
`dirty=true`), then writes and verifies the resulting UI state. `/test/ui` returns the
unknown-path 404 when test mode is OFF. The status report now has a summary at the top and
newest-first lists. Emulator UI tests drive the real screens for M2-32..M2-37.

**Baseline:** M1 APPROVED on `v0.3.1-m1`; **M2a APPROVED on `v0.3.2-m2a`** (run report
`PASS=51 FAIL=0 BLOCKED=0 NOT_TESTED=0`; manual M2-31/M2-29L PASS after the harness fix;
see `docs/device-test-mcp-m2a.md`). The unreproduced M1 404 observation remains **open**;
non-2xx method/path logging is how we capture it if it recurs.

**Build:** release-signed `rusty-v0.3.4-m2b2-arm64.apk` (prerelease patch).
**Device:** Xiaomi 220333QAG, Android 12 (API 31), arm64-v8a.
**Client environment:** OpenCode 2.5.1 inside the Alpine terminal of the Acode app.

**Date:** ____________  **Result:** PASS / FAIL / BLOCKED / NOT TESTED per row.

Only a user-reported run on this device can be recorded as PASS; CI green is not a
substitute. Paste the `scripts/mcp-test/run.sh m2b` report and the
`scripts/mcp-test/manual-m2b.sh` report.

**Prerequisite:** the on-device Rust toolchain must be installed (needed by M2-34 Run
and M2-29L live busy; M2-02 graphics template).

## 0. Install and configure

1. Install the M2b APK over the M2a build (same release key; in-place).
2. Token files remain from M1/M2a (`~/.rusty-mcp.env` and `~/.rusty-mcp-token`, mode 600,
   token-only file no trailing newline). Re-run the config helper only if needed:
   `sh scripts/mcp-test/write-opencode-config.sh --check`.
3. Open **Settings → AI access (MCP)** and confirm **MCP test mode** is **OFF** by
   default (new switch; test-only `/test/fixture` and `/test/status` are unreachable when
   OFF and auto-off on service/app restart).
4. Enable **AI access (MCP)**; confirm `opencode mcp list` shows `✓ rusty connected`.

## 1. Script checks — `scripts/mcp-test/run.sh m2b` (cumulative M1 + M2a + M2b)

Run in the Acode Alpine terminal:

```sh
. ~/.rusty-mcp.env
sh scripts/mcp-test/run.sh m2b
```

`run.sh m2b` is **cumulative**: it runs all M1 checks (including the 10-minute background
timer/screen-off prompt), all M2a checks, and the new M2b test-mode must checks. It writes
`mcp-report-m2b-<app-version>-<abi>-<timestamp>.md`. M2-38/M2-39/M2-40 also cover
`/test/ui` (404 when test mode is OFF, 200 when ON, 404 after service restart).

**MCP test mode TAP prompts in `run.sh m2b`:**

1. Before fixture checks, script verifies `/test/fixture` and `/test/status` return the
   unknown-path 404 while test mode is OFF (`M2-38`), then prints:
   `TAP NOW: open Rusty → Settings → AI access (MCP) and turn ON "MCP test mode".`
   It waits for `/test/fixture` to answer 200 (`M2-39`).
2. After all fixture-based checks, it prints:
   `TAP NOW: in Rusty Settings turn OFF "MCP test mode" (leave AI access ON).`
   It waits for `/test/fixture` 404.
3. It then prints `TAP NOW: turn ON "MCP test mode" again...`, followed by
   `TAP NOW: in Rusty Settings tap "Disable AI access (MCP)" and then "Enable AI access (MCP)" to restart the service.`
   It waits for the restarted server to return `/test/fixture` 404 (`M2-40`); test mode is
   now OFF (auto-cleared by the service restart).

### Automated M2b must checks (in `run.sh m2b`)

| ID | Check | Expected | Result |
|---|---|---|---|
| M2-38 | Fixture/status/ui 404 with MCP test mode OFF | All return 404 with `error=not_found` (same as unknown path) | |
| M2-39 | Fixture/status/ui work with MCP test mode ON | All return 200 after the user enables the switch | |
| M2-40 | MCP test mode auto-off after service restart | After disable-then-enable of AI access, fixture/status/ui return 404 and `/mcp` is up (401 without token) | |

All cumulative M1 (M1-01..M1-27) and M2a (M2-01..M2-31) automated rows are re-run by
`run.sh m2b`; the M2a fixture-dependent checks (M2-17/M2-18/M2-19/M2-29) run while test
mode is ON and are re-verified on the final APK.

## 2. Guided manual pass — `scripts/mcp-test/manual-m2b.sh`

Run ONE command in Acode Alpine after `run.sh m2b`:

```sh
sh scripts/mcp-test/manual-m2b.sh
```

The script reads the token file internally (never prints it), performs the MCP file
operations itself, and writes `mcp-manual-m2b-<timestamp>.md`. **M2b.1 has no fixed
5/6/8 s user-action timers:** it enables MCP test mode, reads the read-only `/test/ui`
route, shows the current step as a **banner inside Rusty**, and waits until the user's
tap/action is detected (for example `screen=editor`, `dirty=true`, `editorFile=...`)
before writing/verifying. y/n is asked only for state that cannot prove visual rendering
(Restore button visible, AI-active chip visible/non-blocking, no focus/keyboard takeover,
status summary correctness), and only while that state is still on screen. Keep the Acode
terminal running in the background while tapping/looking in Rusty. It takes several
minutes (includes the 3-minute M1-18 background poller and a live busy run).

### Re-verified carried M1/M2a manual rows in the same pass

| ID | Step | Expected | Result |
|---|---|---|---|
| M1-17 | Script polls; tap Disable then Enable AI access (MCP) | Off: port refused; on: 401 on fixed 8765 | |
| M1-21 | Script occupies 8765; tap Enable; type the port shown in Settings when prompted; tap Disable then Enable | Server reselects a free port; Settings matches the found port; returns to 8765 | |
| M1-20 | Swipe Rusty away from recents; reopen from launcher/recents | Behavior documented; relaunch restores reachability | |
| M1-23 | Automated by script: two sessions call `list_projects` concurrently | Both succeed; distinct sessions | |
| M1-16 | Status screen shows last call/last error; tap Copy report, paste, type `END`, answer y/n | Sections present; token occurrences 0; last call/error correct | |
| M2-31 | Same status report paste: non-2xx rows + auth counts | `POST /nope 404`, `GET /mcp 405`, `POST /mcp 401`; missing/invalid/malformed counts + timestamps; token 0 | |
| M2-29L | Live busy: script enables MCP test mode only to poll; open throwaway `mcp_test_busy_<ts>`, tap **Run** once (infinite loop), then **Stop**; disable test mode afterwards | `delete_project`/`rename_file`/`delete_file` → `project_busy`, tree/list unchanged; idle delete succeeds; throwaway gone (`cleanup=gone`) | |

### M2b UI rows (user only taps and looks; y/n confirmations)

| ID | Step | Expected | Result |
|---|---|---|---|
| M2-32 | Script edits open `src/main.rs` while editor visible (clean buffer), then again while Rusty is backgrounded; reopen Rusty | Editor reloads within ~500 ms without tapping; on resume it reloads immediately | |
| M2-33 | Tap a snippet button; **wait for the banner/state to confirm dirty=true**; script writes AI version; tap **Restore my version**; confirm restored state before next step | Buffer switches to AI version, inline notice says unsaved edits discarded, Restore button visible and survives Activity recreation while switching apps (no dialog/focus change); tapping Restore puts old text back unsaved and disk remains AI version | |
| M2-34 | Dirty buffer via snippet; tap **Run**; wait for `Status: Finished`; then tap **Save** | Run builds disk (`DISK_RUN_VERSION`), unsaved marker remains, snippet not included, disk unchanged; Save writes buffer, clears marker, starts no build/run | |
| M2-35 | Script calls tools every second for 8 s; look at top bar | `● AI active` chip appears, non-blocking; stays briefly after last call and fades on its own (~60 s tail) | |
| M2-36 | During AI create/edit/rename/delete operations, watch Rusty | No dialog, navigation change, keyboard/focus jump, or screen takeover | |
| M2-37 | Home project list: script creates/deletes temp project; editor: script creates/renames `src/ai_new.rs`; open `src/ai_renamed.rs` then script renames it; open `src/ai_moved.rs` then script deletes it | Home updates without reopening; dropdown updates; open-file rename/delete shows removed-from-disk notice, Save disabled, editor stays open, list updates | |

**Typed inputs expected in `manual-m2b.sh`:** y/n confirmations for the LOOK/TAP
checks, one pasted status report followed by a line `END`, and (M1-21 only) the active
port number shown in Settings (press Enter to skip → FAIL). No token is ever printed or
included in the report.

## 3. Pass criteria

- `run.sh m2b`: all cumulative M1 + M2a automated checks PASS, plus M2-38, M2-39, M2-40
  PASS; `PASS=... FAIL=0 BLOCKED=0 NOT_TESTED=0`; token redaction self-checks (M1-27,
  M2-28) PASS.
- `manual-m2b.sh`: all rows M1-16, M1-17, M1-18, M1-20, M1-21, M1-23, M2-29L, M2-31,
  M2-32..M2-37 PASS and `cleanup=gone`; no token in either report.
- No focus/keyboard/screen takeover observed.
- Stop after M2b device verification and wait for review; **no M3 work**.
