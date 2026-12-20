#!/bin/sh
# Rusty MCP M0/M1 background-survival spike.
# Client environment: OpenCode 2.5.1 in Acode's Alpine terminal (not Termux).
# POSIX sh / busybox ash compatible. Requires curl (apk add curl if missing).
# Polls tools/list for a duration and logs one line per attempt.
# Reads ~/.rusty-mcp.env:
#   export RUSTY_MCP_URL=http://127.0.0.1:8765/mcp
#   export RUSTY_MCP_TOKEN=<token>
# Usage: sh background-timer.sh [minutes] [interval_seconds] [label]
set -u

MINUTES="${1:-10}"
INTERVAL="${2:-10}"
LABEL="${3:-manual}"
ENV_FILE="${HOME}/.rusty-mcp.env"

if ! command -v curl >/dev/null 2>&1; then
    echo "BLOCKED: curl is missing; install it in Alpine with: apk add curl"
    exit 2
fi

if [ -f "$ENV_FILE" ]; then
    # shellcheck disable=SC1090
    . "$ENV_FILE"
fi
URL="${RUSTY_MCP_URL:-http://127.0.0.1:8765/mcp}"
TOKEN="${RUSTY_MCP_TOKEN:-}"
if [ -z "$TOKEN" ]; then
    echo "BLOCKED: RUSTY_MCP_TOKEN is not set/exported (write ~/.rusty-mcp.env, chmod 600)"
    exit 2
fi

DURATION=$((MINUTES * 60))
START=$(date +%s)
END=$((START + DURATION))
OUT="mcp-background-$LABEL-$(date +%Y%m%d-%H%M%S).log"
SESS_FILE=".mcp-session.$$"
trap 'rm -f "$SESS_FILE" "$SESS_FILE.hdr" "$SESS_FILE.body"' 0 2 15

echo "# Rusty MCP background timer label=$LABEL duration_min=$MINUTES interval_s=$INTERVAL" > "$OUT"
echo "# start=$(date -u +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || echo unknown) url=$URL" >> "$OUT"
echo "# uname=$(uname -a 2>/dev/null || echo unknown)" >> "$OUT"
echo "# id=$(id 2>/dev/null || echo unknown)" >> "$OUT"

post() {
    # $1 = JSON body, $2 = optional session id
    if [ -n "${2:-}" ]; then
        curl -sS --max-time 15 -o "$SESS_FILE.body" -D "$SESS_FILE.hdr" \
            -w '%{http_code}' \
            -H "Authorization: Bearer $TOKEN" \
            -H "Content-Type: application/json" \
            -H "Accept: application/json, text/event-stream" \
            -H "MCP-Protocol-Version: 2025-11-25" \
            -H "Mcp-Session-Id: $2" \
            -d "$1" "$URL" 2>/dev/null
    else
        curl -sS --max-time 15 -o "$SESS_FILE.body" -D "$SESS_FILE.hdr" \
            -w '%{http_code}' \
            -H "Authorization: Bearer $TOKEN" \
            -H "Content-Type: application/json" \
            -H "Accept: application/json, text/event-stream" \
            -H "MCP-Protocol-Version: 2025-11-25" \
            -d "$1" "$URL" 2>/dev/null
    fi
}

init_body='{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"rusty-mcp-background-timer","version":"0.1"}}}'
INIT_CODE=$(post "$init_body")
SESSION=$(grep -i '^Mcp-Session-Id:' "$SESS_FILE.hdr" 2>/dev/null | tr -d '\r' | sed 's/^[^:]*:[[:space:]]*//' | head -n1)
echo "init_http=${INIT_CODE:-none} session=$([ -n "$SESSION" ] && echo present || echo none)" >> "$OUT"

PASS=0
FAIL=0
while :; do
    NOW=$(date +%s)
    [ "$NOW" -ge "$END" ] && break
    TS=$(date -u +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || echo unknown)
    # Poll a real tool call, not only initialize/list, so the 10-minute background check
    # exercises tools/call with the same session.
    BODY='{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"list_projects","arguments":{}}}'
    CODE=$(post "$BODY" "$SESSION")
    if [ "$CODE" = "200" ] && grep -q '"projects"' "$SESS_FILE.body" 2>/dev/null; then
        PASS=$((PASS + 1))
        echo "$TS PASS http=$CODE elapsed=$((NOW - START))s" >> "$OUT"
    else
        FAIL=$((FAIL + 1))
        echo "$TS FAIL http=${CODE:-none} elapsed=$((NOW - START))s" >> "$OUT"
        # Re-initialize on the next attempt if the session vanished.
        INIT_CODE=$(post "$init_body")
        SESSION=$(grep -i '^Mcp-Session-Id:' "$SESS_FILE.hdr" 2>/dev/null | tr -d '\r' | sed 's/^[^:]*:[[:space:]]*//' | head -n1)
    fi
    sleep "$INTERVAL"
done

echo "# summary pass=$PASS fail=$FAIL total=$((PASS + FAIL)) clean=$([ "$FAIL" -eq 0 ] && [ "$PASS" -gt 0 ] && echo yes || echo no)" >> "$OUT"
echo "report=$OUT pass=$PASS fail=$FAIL"
[ "$FAIL" -eq 0 ] && [ "$PASS" -gt 0 ] && exit 0 || exit 1