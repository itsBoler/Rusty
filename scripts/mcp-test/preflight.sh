#!/bin/sh
# MCP auth preflight: initialize with the token file and print only the HTTP code
# (200/401/000/...). Never prints the token.
# Usage: sh scripts/mcp-test/preflight.sh [token-file] [url]
set -u
TOKEN_FILE="${1:-${RUSTY_MCP_TOKEN_FILE:-${HOME}/.rusty-mcp-token}}"
URL="${2:-${RUSTY_MCP_URL:-http://127.0.0.1:8765/mcp}}"
python3 - "$TOKEN_FILE" "$URL" <<'PY'
import http.client, json, os, sys, urllib.parse
token_file, url = sys.argv[1], sys.argv[2]
try:
    tok = open(os.path.expanduser(token_file), "rb").read().decode("utf-8").strip()
except Exception:
    print("000"); sys.exit(0)
u = urllib.parse.urlparse(url)
host = u.hostname or "127.0.0.1"; port = u.port or 80; path = u.path or "/mcp"
body = json.dumps({"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"rusty-preflight","version":"0.1"}}})
try:
    c = http.client.HTTPConnection(host, port, timeout=5)
    c.request("POST", path, body=body, headers={"Content-Type":"application/json","Accept":"application/json","Authorization":"Bearer "+tok})
    r = c.getresponse(); r.read(); code = r.status; c.close()
    print(code)
    if code == 401:
        print("Stale token: ~/.rusty-mcp.env / ~/.rusty-mcp-token do not match Rusty. In Rusty open Settings -> AI access (MCP), tap Copy setup command (top row; the full command appears on screen), paste/run it in this terminal, then rerun.", file=sys.stderr)
    elif code is None:
        print("Server not reachable: enable AI access (MCP) in Rusty Settings.", file=sys.stderr)
except Exception:
    print("000")
    print("Server not reachable at "+url+": enable AI access (MCP) in Rusty Settings.", file=sys.stderr)
PY
