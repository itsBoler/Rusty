# Rusty MCP — Termux / Acode Alpine client setup guide

**Verified client environment:** OpenCode **2.5.1** inside the Alpine terminal of the
**Acode** app on the arm64 test device (Xiaomi 220333QAG, Android 12). The same steps
apply to Termux or another local MCP client on the same phone; substitute the local
client's config path/command as needed. Client behavior is device-verified for OpenCode
2.5.1; Termux/other clients are documented but not individually device-verified.

## 1. Prerequisites

- Rusty installed (sideloaded release APK), with **Settings → AI access (MCP)** available.
- In Acode Alpine (or Termux): `curl` and `python3` for the test kit/config helper.
  In Alpine: `apk add curl python3`.
- The client and Rusty run on the same Android device: the MCP server binds only
  `127.0.0.1` (default port **8765**, configurable 1024–65535 in Settings).

## 2. One-time token setup (app-private token → client env)

1. Open **Rusty → Settings → AI access (MCP)**.
2. Tap **Copy setup command** (the token stays app-private in Rusty; it is never put in a
   shared-storage file or report). The command writes two mode-600 files in your Alpine/Termux
   home:
   - `~/.rusty-mcp.env` (exported `RUSTY_MCP_TOKEN=...`; also set `RUSTY_MCP_URL` if you
     use a non-default port),
   - `~/.rusty-mcp-token` (token only, **no trailing newline**; OpenCode `{file:...}` uses
     this).
3. Paste that command into the Acode Alpine (or Termux) terminal and run it.
4. Verify permissions: `chmod 600 ~/.rusty-mcp.env ~/.rusty-mcp-token`.
   In Acode Alpine `~` is `/public`, so the absolute token path is
   `/public/.rusty-mcp-token`.

Security notes:
- Never paste the token into issues, reports, or shared storage; the setup command and
  config reference the token file/env, not a literal token.
- The token is a local bearer token for `127.0.0.1` only. Rusty rejects non-local Host /
  Origin headers and missing/invalid tokens with a clear 401 message.
- **Rotate token** in Settings generates a new token, restarts the MCP server, and
  invalidates old tokens/sessions. Re-copy the setup command, paste/run it again, and
  restart OpenCode if it cached the old token.

## 3. Working example config

After `~/.rusty-mcp.env` / `~/.rusty-mcp-token` exist, either let the helper write the
OpenCode V2 config (no literal token; preserves unrelated keys; atomic replace):

```sh
. ~/.rusty-mcp.env
sh scripts/mcp-test/write-opencode-config.sh --write
sh scripts/mcp-test/write-opencode-config.sh --check
```

Or write `~/.config/opencode/opencode.json` manually (V2 shape for OpenCode 2.5.1):

```jsonc
{
  "mcp": {
    "servers": {
      "rusty": {
        "type": "remote",
        "url": "http://127.0.0.1:8765/mcp",
        "protocol": "legacy",
        "oauth": false,
        "headers": {
          "Authorization": "Bearer {file:/public/.rusty-mcp-token}"
        }
      }
    }
  }
}
```

- `protocol: "legacy"` is required for OpenCode 2.5.1; the modern `2026-07-28` mode is
  not implemented.
- Use an **absolute** `{file:...}` path (in Acode Alpine `/public/.rusty-mcp-token`; in
  Termux the absolute path of `$HOME/.rusty-mcp-token`). The token file must have **no
  trailing newline** and mode 600.
- Equivalent env-based header (if your client expands env and you exported it before
  starting the client):
  `"Authorization": "Bearer {env:RUSTY_MCP_TOKEN}"`.
- For a changed port, update the URL in the config and in `~/.rusty-mcp.env`
  (`export RUSTY_MCP_URL="http://127.0.0.1:<port>/mcp"`).

Enable **AI access (MCP)** in Rusty Settings while Rusty is open; the ongoing notification
appears and Settings shows the active port (and reselected note if the configured port is
busy). Verify:

```sh
. ~/.rusty-mcp.env
opencode --version        # verified: v2.5.1
opencode mcp list         # expected: ✓ rusty connected
```

`opencode mcp debug` does not exist in 2.5.1; use `opencode mcp list`, `/mcps`, and
**Settings → MCP status / report**.

## 4. Curl smoke test (no OpenCode required)

```sh
. ~/.rusty-mcp.env
TOKEN="$(cat ~/.rusty-mcp-token)"
URL="${RUSTY_MCP_URL:-http://127.0.0.1:8765/mcp}"
# 1) initialize (prints Mcp-Session-Id header)
curl -sS -D /tmp/rusty-hdr -o /tmp/rusty-init.json -X POST "$URL" \
  -H 'Content-Type: application/json' -H 'Accept: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  --data '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"smoke","version":"0.1"}}}'
SID="$(sed -n 's/^[Mm]cp-[Ss]ession-[Ii]d:[[:space:]]*//p' /tmp/rusty-hdr | tr -d '\r' | head -n1)"
# 2) list tools
curl -sS -X POST "$URL" -H 'Content-Type: application/json' -H 'Accept: application/json' \
  -H "Authorization: Bearer $TOKEN" -H "Mcp-Session-Id: $SID" \
  --data '{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}'
# 3) call list_projects
curl -sS -X POST "$URL" -H 'Content-Type: application/json' -H 'Accept: application/json' \
  -H "Authorization: Bearer $TOKEN" -H "Mcp-Session-Id: $SID" \
  --data '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"list_projects","arguments":{}}}'
```

## 5. Rotating token / changing port

- **Port:** Settings → AI access (MCP) → enter 1024–65535 in **MCP port** → **Apply port**.
  Invalid input shows `Invalid port: enter an integer 1024–65535 (default 8765)`. Applying
  while enabled restarts the server (test mode resets OFF) and shows the active port; if
  the configured port is busy, Rusty reselects an ephemeral port and Settings/status shows
  `reselected`. Update the client URL and restart OpenCode if needed.
- **Token:** Settings → **Rotate token** → confirm. Rusty automatically copies the new
  setup command to the clipboard and shows it at the top of the AI access section
  (**Copy setup command** is also at the top); paste it into `~/.rusty-mcp.env` /
  `~/.rusty-mcp-token` and restart OpenCode. Old clients/sessions receive 401/404 until
  updated. `scripts/mcp-test/run.sh` aborts immediately with a clear message on a stale
  token instead of running tests/timers.

## 6. Troubleshooting (error catalog)

Full machine-readable codes + hints are in `docs/mcp/error-catalog.md`; tool errors include
`code`, specific `message`, and `hint`.

| Symptom | Meaning / fix |
|---|---|
| HTTP 401 `Missing or invalid Bearer token` | Token missing/stale/malformed. Re-copy the setup command from Settings to update `~/.rusty-mcp.env` and `~/.rusty-mcp-token`, then restart OpenCode. |
| HTTP 403 `Invalid Host/Origin` | Use `127.0.0.1` or `localhost` with the active port; no remote host/origin. |
| HTTP 404 `Unknown or expired Mcp-Session-Id` | Re-run `initialize`; sessions expire after idle timeout or service restart. |
| HTTP 405 `Use POST /mcp` | Only `POST /mcp` (JSON; no SSE GET stream) and `DELETE /mcp` for sessions. |
| HTTP 400 `Parse error` / `Missing Mcp-Session-Id` | Send valid JSON-RPC JSON and call `initialize` first. |
| Connection refused | AI access (MCP) is off, or wrong port; enable it and check Settings active port. |
| `project_busy` / `project_not_found` / `path_escape` etc. | Read the error `hint`: wait/stop the active job, use `list_projects`/`file_tree`, use project-relative paths. |
| `toolchain_not_installed` / `analyzer_unavailable` | Install/reinstall the toolchain bundle in Rusty Settings (must include rust-analyzer + rust-src). |
| `build_required` / `project_not_graphics` | Build the graphics project first / use a graphics project for M4 tools. |
| `benchmark_not_run` / `job_not_found` | Call `run_benchmark`/returned jobId first; see `get_logs`/`get_benchmark_result`. |
