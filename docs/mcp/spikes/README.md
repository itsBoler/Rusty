# M0/M1 spike scripts

Client environment: **OpenCode 2.5.1 inside the Alpine terminal of the Acode app**
(not Termux). Scripts are POSIX `sh` / busybox `ash` compatible. `curl` may need
`apk add curl`; `jq` is optional and not required by these scripts. The M0 agent has no
phone/adb access, so the device-side results must be pasted back by the user.

| Script | Needs | Purpose |
|---|---|---|
| `token-delivery.sh` | Alpine `sh`; optional `run-as`/`am` | Prints `uname -a`, `id`, `/proc/version`, tool availability, env-file permissions/export, cross-UID boundaries |
| `background-timer.sh` | `curl`; M1 server enabled | Poll `tools/list` for a duration (default 10 min) with the screen on/off/backgrounded; write a log |
| `offscreen-readback.md` | M4 PoC build | Manual procedure and measurements for the ImageReader offscreen render spike |

The token-delivery script is a **must** check for M0/M1 evidence. The background timer is
a **must** M1 check; the offscreen readback is a **must** M4 check (per the updated plan).

For the complete M6 client setup guide (Termux and Acode Alpine/OpenCode, token rotation,
port changes, troubleshooting) see [`../mcp-client-setup.md`](../mcp-client-setup.md).

## OpenCode 2.5.1 config (V2 shape)

`~/.config/opencode/opencode.json` (or the config path reported by the installed
version):

```json
{
  "mcp": {
    "servers": {
      "rusty": {
        "type": "remote",
        "url": "http://127.0.0.1:8765/mcp",
        "protocol": "legacy",
        "oauth": false,
        "headers": {
          "Authorization": "Bearer {env:RUSTY_MCP_TOKEN}"
        }
      }
    }
  }
}
```

`~/.rusty-mcp.env` must export the token, then be sourced before starting OpenCode:

```sh
chmod 600 ~/.rusty-mcp.env
cat > ~/.rusty-mcp.env <<'EOF'
export RUSTY_MCP_URL="http://127.0.0.1:8765/mcp"
export RUSTY_MCP_TOKEN="<token-from-Rusty-Settings>"
EOF
. ~/.rusty-mcp.env
```

Verify the installed version and the client view with:

```sh
opencode --version        # verified here: v2.5.1
opencode mcp list         # expect: ✓ rusty connected
```

`opencode mcp debug rusty` is **not a subcommand in 2.5.1** (`Unknown subcommand
"debug"`); use `opencode mcp list`/`/mcps` and the in-app MCP status screen instead.
`protocol: "legacy"` is required so OpenCode does not probe the modern `2026-07-28`
`server/discover` path first.

Do not paste the token into issues or reports. If the installed OpenCode version rejects
this config shape, use its `--help`/documented config path as the source of truth and
record the difference.