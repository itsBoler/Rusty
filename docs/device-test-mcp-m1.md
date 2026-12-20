# Device test checklist — MCP Phase M1.1

**Status (2026-12-20): M1 APPROVED on `v0.3.1-m1`** — all 27 M1 checks PASS on the
physical device (M1-01..M1-27; run A `PASS=20 FAIL=0 BLOCKED=0 NOT_TESTED=0`, manual
M1-17/20/21 PASS, manual B M1-16/M1-18 PASS). `v0.3.1-m1` remains the M1 baseline.
Evidence reports: `mcp-report-m1-0.3.1-m1-arm64-v8a-20261220-123006.md`,
`mcp-manual-m1-20261220-113738.md`, `mcp-manual-m1b-20261220-123103.md`.

**Build:** release-signed `rusty-v0.3.1-m1-arm64.apk` (patch over M1; same M1 scope).
**Device:** Xiaomi 220333QAG, Android 12 (API 31), arm64-v8a.
**Client environment:** OpenCode 2.5.1 inside the Alpine terminal of the Acode app (not
Termux; read "Termux" in `mcp.md` as this environment).
**Date:** ____________  **Result:** PASS / FAIL / NOT TESTED per row.

Only a user-reported run on this device can be recorded as PASS; CI green is not a
substitute. Paste the `scripts/mcp-test/run.sh m1` report and the in-app Copy report.

## 0. Install and configure

1. Install the M1 APK over the previous build (same release key; in-place).
2. Open **Settings → AI access (MCP)**.
   - [ ] MCP server shows **off** initially; **MCP active port** shows the fixed port
     `8765` (not running).
   - [ ] Token is masked; **Show** reveals it; **Copy token** works.
   - [ ] **Copy setup command** copies (ready to paste in Acode Alpine; no clipboard helper needed):
     `echo 'export RUSTY_MCP_TOKEN=<token>' > ~/.rusty-mcp.env && chmod 600 ~/.rusty-mcp.env && printf '%s' '<token>' > ~/.rusty-mcp-token && chmod 600 ~/.rusty-mcp-token`
3. Paste the setup command in the Acode Alpine terminal. Confirm `~/.rusty-mcp.env`
   contains `export RUSTY_MCP_TOKEN=...` and `~/.rusty-mcp-token` is a token-only file
   (no newline) with mode 600. In Acode Alpine, `~` is `/public`, so the absolute token
   file path is `/public/.rusty-mcp-token`.
4. Configure `~/.config/opencode/opencode.json` (V2 shape, final snippet for OpenCode 2.5.1):

```jsonc
{
  "mcp": {
    "servers": {
      "rusty": {
        "type": "remote",
        "url": "http://127.0.0.1:8765/mcp",
        "protocol": "legacy",
        "oauth": false,
        "headers": { "Authorization": "Bearer {file:/public/.rusty-mcp-token}" }
      }
    }
  }
}
```

`{file:<absolute path>}` is verified against OpenCode 2.5.1 with the real token and
server. **Two constraints (both verified):**

1. **Absolute path required:** `{file:~/.rusty-mcp-token}` returned 401 in this
   environment; use `{file:/public/.rusty-mcp-token}`.
2. **No trailing newline:** the token-only file must be written with `printf '%s'`
   (not `echo`); OpenCode 2.5.1 does not strip a trailing newline and sends it in the
   header, causing 401. The generated `~/.rusty-mcp-token` has length 43 and no newline/CR.

M1-13 (`opencode mcp list`) polls for up to 20 seconds so a cold OpenCode service/location
boot after Rusty restarts or the APK is replaced cannot produce a false FAIL; the report
records `attempts=` and `wait=`.
5. Verify `opencode --version` is 2.5.1 and run `opencode mcp list`: it must show
   `✓ rusty connected`. (`opencode mcp debug` is not a 2.5.1 subcommand; use `mcp list`
   and `/mcps`.)
6. Enable **AI access (MCP)** in Rusty Settings while Rusty is open. The ongoing
   notification "AI access active — MCP on 127.0.0.1" appears; Settings shows the active
   port (8765 unless that port was busy).

## 1. Script checks — `scripts/mcp-test/run.sh m1`

Run in the Acode Alpine terminal:

```sh
. ~/.rusty-mcp.env
sh scripts/mcp-test/run.sh m1
```

The script runs the 10-minute background timer at the end (`M1-15`). At that point it
prints **`turn the screen OFF now and leave it for 10 minutes`**: turn the screen off and
leave it off for the whole poll. After the poll ends it asks one typed question:
**`Was the screen off for the whole 10 minutes? y/n`**. `M1-19` is PASS only if the poll is
clean AND the answer is `y`. Paste the generated `mcp-report-m1-*.md`. Required checks:

| ID | Check | Result |
|---|---|---|
| M1-01 | initialize + serverInfo + session, under 5 s | |
| M1-02 | tools/list contains `list_projects`, under 5 s | |
| M1-03 | tools/call `list_projects` returns projects | |
| M1-04 | missing token → 401 | |
| M1-05 | wrong token → clear 401, no OAuth challenge | |
| M1-06 | bad Origin → 403 | |
| M1-07 | GET `/mcp` → 405 | |
| M1-08 | notification → 202 empty body | |
| M1-09 | oversized request → 413 | |
| M1-10 | unknown method `server/discover` → fast clean error (never hangs) | |
| M1-11 | unknown path → fast clean 404 | |
| M1-12 | missing/partial `Accept` tolerated | |
| M1-13 | OpenCode 2.5.1 connects and lists tools | |
| M1-14 | localhost reachable from Acode Alpine | |
| M1-15 | 10-minute background **tool-call** timer passes | |
| M1-19 | screen off for the whole 10 minutes (poll clean + user confirms `y`) | |
| M1-24 | missing session header → 400; unknown/expired session → 404; re-initialize tool call works | |
| M1-25 | same session after >6 min idle while another client polls: tool call works | |
| M1-26 | automated OpenCode tool call `list_projects` (non-interactive `opencode run`) | |
| M1-27 | token-redaction self-check on generated report (0 occurrences) | |

## 1b. Guided manual run (M1-17, M1-21, M1-20)

Run ONE command in Acode Alpine:

```sh
sh scripts/mcp-test/manual-m1.sh
```

The script manages helper processes and prints short `TAP NOW:` prompts; you only tap
Rusty's toggle, swipe Rusty from recents, and type the active port number shown in
Settings once (for the busy-port cross-check). Expected prompts in order:

1. `TAP NOW: open Rusty → Settings → AI access (MCP) and make sure it is ON (port 8765).`
2. `TAP NOW: tap Disable AI access (MCP) in Rusty Settings.` (script polls for port closed / curl exit=7)
3. `TAP NOW: tap Enable AI access (MCP) in Rusty Settings.` (script polls for 401 on 8765)
4. `TAP NOW: tap Disable AI access (MCP) in Rusty Settings (needed before the busy-port test).`
5. Script starts a throwaway listener on 127.0.0.1:8765 and verifies exit=28 (listening, not answering).
6. `TAP NOW: tap Enable AI access (MCP) in Rusty Settings (port 8765 is busy).`
7. Script reports the reselected loopback port and prompts:
   `Type the port number shown in Rusty Settings → AI access (MCP):`
8. Script kills the holder; asserts no holder remains; `TAP NOW: tap Disable AI access (MCP) in Rusty Settings.`
9. `TAP NOW: tap Enable AI access (MCP) in Rusty Settings.` (polls for 401 back on 8765)
10. `TAP NOW: swipe Rusty away from recents now (do not reopen yet).` (polls 15 s for 401=survived or exit=7=stopped)
11. `TAP NOW: open Rusty from the launcher to relaunch it.` (polls for 401 on 8765)

The script writes `mcp-manual-m1-<timestamp>.md` (no token) with PASS/FAIL per row and raw
evidence, and prints a summary. No app changes are involved.

**Observed behavior on v0.3.1-m1 (M1-20):** swiping Rusty away from recents does **not**
stop the MCP server (the server survived the swipe; 14 consecutive probes returned
`http=401 exit=0`, 0 refused). Stopping the MCP server is done via the Settings toggle
(Disable AI access) or the service notification, not by swiping the task away.

## 1c. Guided manual run B (M1-18, M1-16)

Run ONE command in Acode Alpine (after the `run.sh m1` run):

```sh
sh scripts/mcp-test/manual-m1b.sh
```

- **M1-18:** starts a background poller calling `tools/call list_projects` every 2 s with
  monotonic timestamps. Prompt:
  `TAP NOW: open Rusty and use it in the foreground for about 3 minutes (open a project, scroll, open Settings). Leave this Acode terminal running in the background; polling tools/call every 2 s...`
  PASS only if there is no gap >10 s, no failure, and the expected number of calls
  (if Acode was frozen, the report shows the gaps honestly).
- **M1-16:** prompt:
  `TAP NOW: in Rusty open Settings → MCP status / report; check that the last call and last error areas show recent entries; tap Copy report; return here, paste the copied report, then type a line containing only END.`
  Then the script verifies the required sections, `tool calls > 0`, token value
  occurrences = 0 and token-file-content occurrences = 0, and asks:
  `Do the last call and last error on screen look correct? y/n`
- Writes `mcp-manual-m1b-<timestamp>.md` (no token) and prints `M1-18=... M1-16=...`.

## 2. Manual checks (not scriptable)

| ID | Step | Expected | Result |
|---|---|---|---|
| M1-16 | While server is on, call `list_projects` from OpenCode/curl; open **Settings → MCP status / report**. | Status shows server on, active port, session/client, last tool call + duration; **Copy report** copies selectable text; the token is **not** in the report. | |
| M1-17 | Toggle AI access **off**; run `curl` to `127.0.0.1:8765/mcp`. Toggle **on** again. | Off: connection refused/port released; on: server returns on the same fixed port 8765. | |
| M1-18 | Switch to Rusty (foreground) and interact with the app while OpenCode/agent is running in Acode Alpine. | Agent keeps running (not suspended/killed); it can still call `list_projects` while Rusty is foreground. | |
| M1-19 | Start the 10-minute timer, then turn the screen off. | Server stays reachable for 10 minutes; report/log shows no failed polls. | |
| M1-20 | Swipe Rusty away from recents while enabled; relaunch. | Document what happened: service kept running or stopped; re-enabling/launch restores reachability; no crash. | |
| M1-21 | Start another local process on port 8765 (or use a temporary test if possible), then enable MCP. | Server reselects a free port; Settings always shows the **active** port and notes fixed 8765 busy/reselected; OpenCode config uses the active port. | |
| M1-22 | Inspect `~/.rusty-mcp.env`, `~/.rusty-mcp-token` and Settings. | Both mode 600; env exports `RUSTY_MCP_TOKEN`; token-only file has no newline; token is not logged in the status/report/notification; token survives app restart (app-private storage). | |
| M1-23 | Two clients (e.g. OpenCode plus a curl initialize) call `list_projects` concurrently (optional/should). | Both sessions work; no crash; status lists sessions. | |

## 3. Pass criteria

- All `must` automated checks (M1-01–M1-15) and manual checks (M1-16–M1-22) are **PASS**
  on the device as reported by the user.
- `M1-15` and `M1-19` are the required 10-minute timers; `M1-18` is the Acode/Alpine
  foreground-agent check.
- `M1-23` is `should`; if not run, list it as a known gap.
- Stop after M1 and wait for review; do not start M2.
