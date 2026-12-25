#!/bin/sh
# Rusty MCP test kit — cumulative M1 / M2a / M2b / M3a / M3b checks.
# Client environment: OpenCode 2.5.1 inside Acode's Alpine terminal.
# POSIX sh / busybox ash compatible; requires curl (present in Acode Alpine) and
# python3 for M2a; jq NOT required.
#
# Usage: scripts/mcp-test/run.sh m1
#        scripts/mcp-test/run.sh m2a   (cumulative: M1 + M2a)
#        scripts/mcp-test/run.sh m2b   (cumulative: M1 + M2a + M2b, with MCP test mode TAPs)
#        scripts/mcp-test/run.sh m3a   (cumulative: M1 + M2a + M2b + M3a build/run/diagnostics)
#        scripts/mcp-test/run.sh m3b   (cumulative: M1 + M2a + M2b + M3a + M3b analyzer)
#        scripts/mcp-test/run.sh m4    (cumulative: M1 + M2a + M2b + M3a + M3b + M4 graphics)
#        scripts/mcp-test/run.sh m5    (cumulative: M1 + M2a + M2b + M3a + M3b + M4 + M5 benchmarks)
#        scripts/mcp-test/run.sh all   (M6; cumulative M1..M6: soak/low-memory/tool matrix/hardening; alias: m6)
# Reads env from ~/.rusty-mcp.env (or RUSTY_MCP_ENV_FILE):
#   export RUSTY_MCP_URL="http://127.0.0.1:8765/mcp"
#   export RUSTY_MCP_TOKEN="..."
# Report: mcp-report-<phase>-<app-version>-<abi>-<timestamp>.md
# Exit code: non-zero if any required check is FAIL / BLOCKED / NOT TESTED.
#
# The 10-minute background timer runs at the end (M1-15). Set
# RUSTY_MCP_BG_MINUTES=0 to skip it for a quick local check (it will be NOT TESTED).
set -u

PHASE="${1:-m1}"
case "$PHASE" in
    m1|m2a|m2b|m3a|m3b|m4|m5) ;;
    m6|all) PHASE="m6" ;;
    *)
        echo "Usage: scripts/mcp-test/run.sh [m1|m2a|m2b|m3a|m3b|m4|m5|m6|all]" >&2
        exit 2
        ;;
esac

ROOT=$(cd "$(dirname "$0")/../.." 2>/dev/null && pwd || pwd)
ENV_FILE="${RUSTY_MCP_ENV_FILE:-${HOME}/.rusty-mcp.env}"
if [ -f "$ENV_FILE" ]; then
    if command -v stat >/dev/null 2>&1; then
        MODE=$(stat -c '%a' "$ENV_FILE" 2>/dev/null || echo "")
        if [ -n "$MODE" ] && [ "$MODE" != "600" ] && [ "$MODE" != "400" ]; then
            echo "WARNING: $ENV_FILE mode is $MODE; run chmod 600 $ENV_FILE" >&2
        fi
    fi
    # shellcheck disable=SC1090
    . "$ENV_FILE"
fi
URL="${RUSTY_MCP_URL:-http://127.0.0.1:8765/mcp}"
TOKEN="${RUSTY_MCP_TOKEN:-}"
if [ -z "$TOKEN" ]; then
    echo "BLOCKED: RUSTY_MCP_TOKEN is not set/exported. Source ~/.rusty-mcp.env first." >&2
    exit 2
fi
export RUSTY_MCP_URL="$URL"
export RUSTY_MCP_TOKEN="$TOKEN"
if ! command -v curl >/dev/null 2>&1; then
    echo "BLOCKED: curl is missing. In Alpine run: apk add curl" >&2
    exit 2
fi
# Stale-token preflight: abort before any long timers/taps if the token was rotated and
# ~/.rusty-mcp.env / ~/.rusty-mcp-token were not updated yet.
if [ -f "${HOME}/.rusty-mcp-token" ]; then
    FILE_TOKEN=$(cat "${HOME}/.rusty-mcp-token" 2>/dev/null || true)
    if [ -n "$FILE_TOKEN" ] && [ "$FILE_TOKEN" != "$TOKEN" ]; then
        echo "WARNING: ~/.rusty-mcp-token and RUSTY_MCP_TOKEN in ~/.rusty-mcp.env differ; re-run Settings → Copy setup command and paste it in the terminal. Using RUSTY_MCP_TOKEN from the env file." >&2
    fi
fi
PREFLIGHT_CODE=$(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' -X POST \
    -H 'Content-Type: application/json' -H "Authorization: Bearer $TOKEN" \
    --data '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"rusty-preflight","version":"0.1"}}}' \
    "$URL" 2>/dev/null || true)
[ -n "$PREFLIGHT_CODE" ] || PREFLIGHT_CODE="000"
if [ "$PREFLIGHT_CODE" = "401" ]; then
    echo "BLOCKED: MCP token is stale/invalid (HTTP 401); the app token was rotated but ~/.rusty-mcp.env / ~/.rusty-mcp-token were not updated." >&2
    echo "TAP NOW: Rusty → Settings → AI access (MCP) → tap \"Copy setup command\" (top of AI access section; the command is also shown on screen), then paste/run it in the Acode Alpine terminal and rerun:" >&2
    echo "  . ~/.rusty-mcp.env && sh scripts/mcp-test/run.sh $PHASE" >&2
    exit 2
fi
if [ "$PREFLIGHT_CODE" = "000" ]; then
    echo "BLOCKED: MCP server is not reachable at ${URL}. Open Rusty → Settings → AI access (MCP) and turn Enable AI access (MCP) ON, then rerun." >&2
    exit 2
fi

TMP=$(mktemp -d 2>/dev/null || { d=".mcp-test.$$"; mkdir -p "$d" && echo "$d"; })
ROWS="$TMP/rows.md"
RAW="$TMP/raw.md"
: > "$ROWS"
: > "$RAW"
PASS_N=0
FAIL_N=0
BLOCKED_N=0
NOTTESTED_N=0
APP_VERSION="unknown"
APP_ABI="unknown"
SESSION=""
BODY_FILE="$TMP/body"
HDR_FILE="$TMP/hdr"
BASE="${URL%/mcp}"
if [ "$BASE" = "$URL" ]; then
    BASE=$(printf '%s' "$URL" | sed 's#\(/[^/]*\)$##')
fi

cleanup() {
    rm -rf "$TMP"
}
trap cleanup 0 2 15

record() {
    # id, description, status, evidence
    ID="$1"
    DESC="$2"
    STATUS="$3"
    EV="$4"
    printf '[%s] %s: %s (%s)\n' "$STATUS" "$ID" "$DESC" "$EV"
    printf '| %s | must | %s | %s | %s |\n' "$ID" "$STATUS" "$DESC" "$EV" >> "$ROWS"
    case "$STATUS" in
        PASS) PASS_N=$((PASS_N + 1)) ;;
        FAIL) FAIL_N=$((FAIL_N + 1)) ;;
        BLOCKED) BLOCKED_N=$((BLOCKED_N + 1)) ;;
        *) NOTTESTED_N=$((NOTTESTED_N + 1)) ;;
    esac
}

raw_failure() {
    # label, request description, body/headers summary (token redacted by construction)
    {
        printf '\n### %s\n' "$1"
        printf '```\n%s\n```\n' "$2"
    } >> "$RAW"
}

http() {
    # method, path, body-file-or-empty, auth(- for none), accept(- default), origin(- none)
    METHOD="$1"
    PATH_="$2"
    BODY="$3"
    AUTH="$4"
    ACCEPT="$5"
    ORIGIN="$6"
    set -- -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code} %{time_total}' -X "$METHOD"
    if [ "$BODY" != "-" ] && [ -n "$BODY" ]; then
        set -- "$@" -H 'Content-Type: application/json' --data-binary "@$BODY"
    fi
    if [ "$AUTH" != "-" ]; then
        set -- "$@" -H "Authorization: Bearer $AUTH"
    fi
    if [ "$ACCEPT" = "-" ]; then
        set -- "$@" -H 'Accept:'
    elif [ -n "$ACCEPT" ]; then
        set -- "$@" -H "Accept: $ACCEPT"
    fi
    if [ "$ORIGIN" != "-" ] && [ -n "$ORIGIN" ]; then
        set -- "$@" -H "Origin: $ORIGIN"
    fi
    RES=$(curl "$@" "$BASE$PATH_" 2>/dev/null || true)
    HTTP_CODE=$(printf '%s' "$RES" | awk '{print $1}')
    HTTP_TIME=$(printf '%s' "$RES" | awk '{print $2}')
    [ -n "$HTTP_CODE" ] || HTTP_CODE="000"
    HTTP_BODY=$(cat "$BODY_FILE" 2>/dev/null || true)
}

post_json() {
    # path, json string, auth, accept, origin
    printf '%s' "$2" > "$TMP/req.json"
    http POST "$1" "$TMP/req.json" "$3" "$4" "$5"
}

session_header() {
    grep -i '^Mcp-Session-Id:' "$HDR_FILE" 2>/dev/null | tr -d '\r' | sed 's/^[^:]*:[[:space:]]*//' | head -n1
}

has_header() {
    grep -qi "^$1:" "$HDR_FILE" 2>/dev/null
}

# --- M2b test-mode probes (token-protected; token never printed) --------------------
probe_test_route() {
    # route, JSON body
    printf '%s' "$2" > "$TMP/probe.json"
    PROBE_CODE=$(curl -sS --max-time 5 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code}' -X POST \
        -H 'Content-Type: application/json' -H "Authorization: Bearer $TOKEN" \
        --data-binary "@$TMP/probe.json" "$BASE$1" 2>/dev/null || true)
    [ -n "$PROBE_CODE" ] || PROBE_CODE="000"
    PROBE_BODY=$(cat "$BODY_FILE" 2>/dev/null || true)
}
probe_fixture() {
    probe_test_route /test/fixture '{"action":"busy_query","project":"__probe__"}'
}
probe_test_status() {
    probe_test_route /test/status '{}'
}
probe_test_ui() {
    probe_test_route /test/ui '{}'
}
wait_fixture_code() {
    # desired code, timeout seconds
    WANT="$1"
    WEND=$(( $(date +%s) + $2 ))
    while :; do
        probe_fixture
        [ "$PROBE_CODE" = "$WANT" ] && return 0
        [ "$(date +%s)" -ge "$WEND" ] && return 1
        sleep 1
    done
}

# --- M1-01 initialize ---------------------------------------------------------------
post_json "/mcp" '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"OpenCode","version":"2.5.1"}}}' "$TOKEN" "application/json, text/event-stream" "-"
SESSION=$(session_header)
APP_VERSION=$(printf '%s' "$HTTP_BODY" | sed -n 's/.*"version"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n1)
APP_ABI=$(printf '%s' "$HTTP_BODY" | tr -d '\\' | sed -n 's/.*"org\.rusty\/abi"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n1)
[ -n "$APP_VERSION" ] || APP_VERSION="unknown"
[ -n "$APP_ABI" ] || APP_ABI="unknown"
if [ "$HTTP_CODE" = "200" ] && printf '%s' "$HTTP_BODY" | grep -q '"protocolVersion"' && printf '%s' "$HTTP_BODY" | grep -q '"serverInfo"' && [ -n "$SESSION" ]; then
    FAST=$(awk -v t="${HTTP_TIME:-99}" 'BEGIN { print (t < 5.0) ? "yes" : "no" }')
    if [ "$FAST" = "yes" ]; then
        record "M1-01" "initialize + serverInfo + session" "PASS" "http=$HTTP_CODE time=${HTTP_TIME}s session=present"
    else
        record "M1-01" "initialize + serverInfo + session" "FAIL" "http=$HTTP_CODE time=${HTTP_TIME}s (must be <5s)"
        raw_failure "M1-01" "POST /mcp initialize" "$HTTP_BODY"
    fi
else
    record "M1-01" "initialize + serverInfo + session" "FAIL" "http=$HTTP_CODE"
    raw_failure "M1-01" "POST /mcp initialize" "code=$HTTP_CODE body=$HTTP_BODY"
fi

# --- M3b preflight: analyzer must be installed in the toolchain ----------------------
if { [ "$PHASE" = "m3b" ] || [ "$PHASE" = "m4" ] || [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; } && [ -n "$SESSION" ]; then
    printf '%s' '{"jsonrpc":"2.0","id":901,"method":"tools/call","params":{"name":"get_toolchain_info","arguments":{}}}' > "$TMP/req.json"
    curl -sS --max-time 15 -o "$BODY_FILE" -X POST -H 'Content-Type: application/json'         --data-binary "@$TMP/req.json" -H "Authorization: Bearer $TOKEN"         -H "Mcp-Session-Id: $SESSION" -H 'Accept: application/json, text/event-stream'         "$URL" >/dev/null 2>&1 || true
    PREFLIGHT_BODY=$(cat "$BODY_FILE" 2>/dev/null || true)
    if ! printf '%s' "$PREFLIGHT_BODY" | grep -q '"rustAnalyzerPresent":true' \
        || ! printf '%s' "$PREFLIGHT_BODY" | grep -q '"rustSrcPresent":true'; then
        echo
        echo "BLOCKED: the installed toolchain is missing rust-analyzer / rust-src."
        echo "TAP NOW: Rusty → Settings → Reinstall toolchain → confirm Reinstall."
        echo "         If the Reinstall button is disabled, wait for the 'Preparing graphics…'"
        echo "         warm-up to finish first, then tap Reinstall toolchain."
        echo "         The M3b bundle is ~490 MB; wait until Settings shows the toolchain installed."
        echo "Then rerun: sh scripts/mcp-test/run.sh $PHASE"
        echo
        exit 2
    fi
fi

# --- M1-02 tools/list ---------------------------------------------------------------
HTTP_CODE="000"
HTTP_TIME="99"
HTTP_BODY=""
if [ -n "$SESSION" ]; then
    printf '%s' '{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}' > "$TMP/req.json"
    RES=$(curl -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code} %{time_total}' \
        -X POST -H 'Content-Type: application/json' --data-binary "@$TMP/req.json" \
        -H "Authorization: Bearer $TOKEN" -H "Mcp-Session-Id: $SESSION" \
        -H 'Accept: application/json, text/event-stream' "$URL" 2>/dev/null || true)
    HTTP_CODE=$(printf '%s' "$RES" | awk '{print $1}')
    HTTP_TIME=$(printf '%s' "$RES" | awk '{print $2}')
    HTTP_BODY=$(cat "$BODY_FILE" 2>/dev/null || true)
fi
if [ "$HTTP_CODE" = "200" ] && printf '%s' "$HTTP_BODY" | grep -q '"list_projects"' && awk -v t="${HTTP_TIME:-99}" 'BEGIN { exit !(t < 5.0) }'; then
    record "M1-02" "tools/list contains list_projects" "PASS" "http=$HTTP_CODE time=${HTTP_TIME}s"
else
    record "M1-02" "tools/list contains list_projects" "FAIL" "http=$HTTP_CODE time=${HTTP_TIME:-?}s"
    raw_failure "M1-02" "POST /mcp tools/list" "$HTTP_BODY"
fi

# --- M1-03 tools/call list_projects --------------------------------------------------
if [ -n "$SESSION" ]; then
    printf '%s' '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"list_projects","arguments":{}}}' > "$TMP/req.json"
    RES=$(curl -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code} %{time_total}' \
        -X POST -H 'Content-Type: application/json' --data-binary "@$TMP/req.json" \
        -H "Authorization: Bearer $TOKEN" -H "Mcp-Session-Id: $SESSION" \
        -H 'Accept: application/json, text/event-stream' "$URL" 2>/dev/null || true)
    HTTP_CODE=$(printf '%s' "$RES" | awk '{print $1}')
    HTTP_BODY=$(cat "$BODY_FILE" 2>/dev/null || true)
fi
if [ "$HTTP_CODE" = "200" ] && printf '%s' "$HTTP_BODY" | grep -q '"structuredContent"' && printf '%s' "$HTTP_BODY" | grep -q '"projects"'; then
    record "M1-03" "tools/call list_projects returns projects" "PASS" "http=$HTTP_CODE projects-field=present"
else
    record "M1-03" "tools/call list_projects returns projects" "FAIL" "http=$HTTP_CODE"
    raw_failure "M1-03" "POST /mcp tools/call" "$HTTP_BODY"
fi

# --- M1-04 missing token ------------------------------------------------------------
post_json "/mcp" '{"jsonrpc":"2.0","id":4,"method":"tools/list","params":{}}' "-" "application/json" "-"
if [ "$HTTP_CODE" = "401" ] && printf '%s' "$HTTP_BODY" | grep -qi 'unauthorized'; then
    record "M1-04" "missing token -> 401" "PASS" "http=$HTTP_CODE"
else
    record "M1-04" "missing token -> 401" "FAIL" "http=$HTTP_CODE"
    raw_failure "M1-04" "POST /mcp without Authorization" "$HTTP_BODY"
fi

# --- M1-05 wrong token -> clear 401, no OAuth --------------------------------------
printf '%s' '{"jsonrpc":"2.0","id":5,"method":"tools/list","params":{}}' > "$TMP/req.json"
RES=$(curl -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code}' \
    -X POST -H 'Content-Type: application/json' --data-binary "@$TMP/req.json" \
    -H "Authorization: Bearer wrong-token-$$" -H 'Accept: application/json' "$URL" 2>/dev/null || true)
HTTP_CODE=$(printf '%s' "$RES" | awk '{print $1}')
HTTP_BODY=$(cat "$BODY_FILE" 2>/dev/null || true)
if [ "$HTTP_CODE" = "401" ] && printf '%s' "$HTTP_BODY" | grep -qi 'RUSTY_MCP_TOKEN' && ! has_header 'www-authenticate' && ! printf '%s' "$HTTP_BODY" | grep -qi 'oauth'; then
    record "M1-05" "wrong token -> clear 401 without OAuth challenge" "PASS" "http=401 no-WWW-Authenticate no-oauth-body"
else
    record "M1-05" "wrong token -> clear 401 without OAuth challenge" "FAIL" "http=$HTTP_CODE"
    raw_failure "M1-05" "POST /mcp wrong token" "code=$HTTP_CODE body=$HTTP_BODY headers=$(tr '\r\n' ' ' < "$HDR_FILE" 2>/dev/null)"
fi

# --- M1-06 bad Origin ---------------------------------------------------------------
post_json "/mcp" '{"jsonrpc":"2.0","id":6,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"x","version":"1"}}}' "$TOKEN" "application/json" "http://evil.example"
if [ "$HTTP_CODE" = "403" ]; then
    record "M1-06" "bad Origin -> 403" "PASS" "http=403"
else
    record "M1-06" "bad Origin -> 403" "FAIL" "http=$HTTP_CODE"
    raw_failure "M1-06" "POST /mcp bad Origin" "$HTTP_BODY"
fi

# --- M1-07 GET /mcp -> 405 ----------------------------------------------------------
RES=$(curl -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code}' -X GET "$URL" 2>/dev/null || true)
HTTP_CODE=$(printf '%s' "$RES" | awk '{print $1}')
if [ "$HTTP_CODE" = "405" ]; then
    record "M1-07" "GET /mcp -> 405" "PASS" "http=405"
else
    record "M1-07" "GET /mcp -> 405" "FAIL" "http=$HTTP_CODE"
    raw_failure "M1-07" "GET /mcp" "body=$(cat "$BODY_FILE" 2>/dev/null || true)"
fi

# --- M1-08 notification -> 202 empty -------------------------------------------------
HTTP_CODE="000"
if [ -n "$SESSION" ]; then
    printf '%s' '{"jsonrpc":"2.0","method":"notifications/initialized"}' > "$TMP/req.json"
    RES=$(curl -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code}' \
        -X POST -H 'Content-Type: application/json' --data-binary "@$TMP/req.json" \
        -H "Authorization: Bearer $TOKEN" -H "Mcp-Session-Id: $SESSION" "$URL" 2>/dev/null || true)
    HTTP_CODE=$(printf '%s' "$RES" | awk '{print $1}')
fi
if [ "$HTTP_CODE" = "202" ] && [ ! -s "$BODY_FILE" ]; then
    record "M1-08" "notification -> 202 empty body" "PASS" "http=202 empty=yes"
else
    record "M1-08" "notification -> 202 empty body" "FAIL" "http=$HTTP_CODE"
    raw_failure "M1-08" "POST notifications/initialized" "$(cat "$BODY_FILE" 2>/dev/null || true)"
fi

# --- M1-09 oversized request -> 413 --------------------------------------------------
dd if=/dev/zero bs=1024 count=1100 2>/dev/null | tr '\0' 'x' > "$TMP/big.json" 2>/dev/null || {
    # fallback if tr/dd unavailable: awk makes 1.1MiB
    awk 'BEGIN { for (i = 0; i < 1126400; i++) printf "x" }' > "$TMP/big.json"
}
HTTP_CODE="000"
RES=$(curl -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code}' \
    -X POST -H 'Content-Type: application/json' --data-binary "@$TMP/big.json" \
    -H "Authorization: Bearer $TOKEN" "$URL" 2>/dev/null || true)
HTTP_CODE=$(printf '%s' "$RES" | awk '{print $1}')
if [ "$HTTP_CODE" = "413" ]; then
    record "M1-09" "oversized request -> 413" "PASS" "http=413"
else
    record "M1-09" "oversized request -> 413" "FAIL" "http=$HTTP_CODE"
    raw_failure "M1-09" "POST 1.1MiB body" "code=$HTTP_CODE"
fi

# --- M1-10 unknown method probe (server/discover) fast clean error -------------------
HTTP_CODE="000"
HTTP_TIME="99"
if [ -n "$SESSION" ]; then
    printf '%s' '{"jsonrpc":"2.0","id":10,"method":"server/discover","params":{}}' > "$TMP/req.json"
    RES=$(curl -sS --max-time 5 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code} %{time_total}' \
        -X POST -H 'Content-Type: application/json' --data-binary "@$TMP/req.json" \
        -H "Authorization: Bearer $TOKEN" -H "Mcp-Session-Id: $SESSION" \
        -H 'Accept: application/json' "$URL" 2>/dev/null || true)
    HTTP_CODE=$(printf '%s' "$RES" | awk '{print $1}')
    HTTP_TIME=$(printf '%s' "$RES" | awk '{print $2}')
    HTTP_BODY=$(cat "$BODY_FILE" 2>/dev/null || true)
fi
if [ "$HTTP_CODE" = "200" ] || [ "$HTTP_CODE" = "404" ]; then
    if printf '%s' "$HTTP_BODY" | grep -q '"error"' && (printf '%s' "$HTTP_BODY" | grep -q -- '-32601' || printf '%s' "$HTTP_BODY" | grep -q 'Method not found') && awk -v t="${HTTP_TIME:-99}" 'BEGIN { exit !(t < 5.0) }'; then
        record "M1-10" "unknown method server/discover -> fast clean error" "PASS" "http=$HTTP_CODE time=${HTTP_TIME}s"
    else
        record "M1-10" "unknown method server/discover -> fast clean error" "FAIL" "http=$HTTP_CODE bad-body"
        raw_failure "M1-10" "POST server/discover" "$HTTP_BODY"
    fi
else
    record "M1-10" "unknown method server/discover -> fast clean error" "FAIL" "http=$HTTP_CODE time=${HTTP_TIME:-?}s"
    raw_failure "M1-10" "POST server/discover" "code=$HTTP_CODE body=$HTTP_BODY"
fi

# --- M1-11 unknown path fast 404 -----------------------------------------------------
RES=$(curl -sS --max-time 5 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code} %{time_total}' \
    -X POST -H 'Content-Type: application/json' -H "Authorization: Bearer $TOKEN" \
    --data-binary '{}' "$BASE/nope" 2>/dev/null || true)
HTTP_CODE=$(printf '%s' "$RES" | awk '{print $1}')
HTTP_TIME=$(printf '%s' "$RES" | awk '{print $2}')
if [ "$HTTP_CODE" = "404" ] && awk -v t="${HTTP_TIME:-99}" 'BEGIN { exit !(t < 5.0) }'; then
    record "M1-11" "unknown path -> fast clean 404" "PASS" "http=404 time=${HTTP_TIME}s"
else
    record "M1-11" "unknown path -> fast clean 404" "FAIL" "http=$HTTP_CODE time=${HTTP_TIME:-?}s"
    raw_failure "M1-11" "POST $BASE/nope" "code=$HTTP_CODE"
fi

# --- M1-12 missing/partial Accept tolerated -----------------------------------------
post_json "/mcp" '{"jsonrpc":"2.0","id":12,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"rusty-mcp-test","version":"0.1"}}}' "$TOKEN" "application/json" "-"
if [ "$HTTP_CODE" = "200" ] && printf '%s' "$HTTP_BODY" | grep -q '"protocolVersion"'; then
    PARTIAL_SESSION=$(session_header)
    if [ -n "$PARTIAL_SESSION" ]; then
        printf '%s' '{"jsonrpc":"2.0","id":13,"method":"tools/list","params":{}}' > "$TMP/req.json"
        RES=$(curl -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code}' \
            -X POST -H 'Content-Type: application/json' --data-binary "@$TMP/req.json" \
            -H "Authorization: Bearer $TOKEN" -H "Mcp-Session-Id: $PARTIAL_SESSION" \
            -H 'Accept: application/json' "$URL" 2>/dev/null || true)
        HTTP_CODE=$(printf '%s' "$RES" | awk '{print $1}')
        HTTP_BODY=$(cat "$BODY_FILE" 2>/dev/null || true)
        HTTP_TIME=$(printf '%s' "$RES" | awk '{print $2}')
    fi
fi
if [ "$HTTP_CODE" = "200" ] && printf '%s' "$HTTP_BODY" | grep -q 'list_projects'; then
    record "M1-12" "missing/partial Accept tolerated" "PASS" "http=200 partial-Accept=ok"
else
    record "M1-12" "missing/partial Accept tolerated" "FAIL" "http=$HTTP_CODE"
    raw_failure "M1-12" "initialize/tools-list with partial Accept" "$HTTP_BODY"
fi

# --- M1-13 OpenCode connects and lists tools ----------------------------------------
# Poll for up to 20 seconds: a cold OpenCode background service/location boot can take
# a few seconds to reconnect after Rusty restarts or the APK is replaced.
if command -v opencode >/dev/null 2>&1; then
    OC_VER=$(opencode --version 2>/dev/null | head -n1)
    OC_CLEAN=""
    OC_OK=0
    OC_ATTEMPTS=0
    OC_START=$(date +%s 2>/dev/null || echo 0)
    OC_DEADLINE=$((OC_START + 20))
    while :; do
        OC_ATTEMPTS=$((OC_ATTEMPTS + 1))
        OC_LIST=$(opencode mcp list 2>&1 || true)
        # Strip ANSI escapes if any, then look for a connected rusty line.
        OC_CLEAN=$(printf '%s' "$OC_LIST" | sed 's/\x1b\[[0-9;]*m//g')
        if printf '%s' "$OC_CLEAN" | grep -q 'rusty' && printf '%s' "$OC_CLEAN" | grep -q 'connected'; then
            OC_OK=1
            break
        fi
        NOW=$(date +%s 2>/dev/null || echo 0)
        if [ "$NOW" -ge "$OC_DEADLINE" ] || [ "$OC_ATTEMPTS" -ge 20 ]; then break; fi
        sleep 1
    done
    OC_WAIT=$(( $(date +%s 2>/dev/null || echo 0) - OC_START ))
    [ "$OC_WAIT" -ge 0 ] || OC_WAIT=0
    if [ "$OC_OK" = "1" ]; then
        record "M1-13" "OpenCode 2.5.1 connects and lists tools" "PASS" "version=$OC_VER rusty-connected=yes attempts=$OC_ATTEMPTS wait=${OC_WAIT}s"
    else
        record "M1-13" "OpenCode 2.5.1 connects and lists tools" "FAIL" "version=${OC_VER:-unknown} rusty-connected=no attempts=$OC_ATTEMPTS wait=${OC_WAIT}s"
        raw_failure "M1-13" "opencode mcp list (20s retry window)" "$OC_CLEAN"
    fi
else
    record "M1-13" "OpenCode 2.5.1 connects and lists tools" "BLOCKED" "opencode-not-found"
fi

# --- M1-14 localhost reachable from Acode Alpine ------------------------------------
RES=$(curl -sS --max-time 5 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code} %{time_total}' \
    -X POST -H 'Content-Type: application/json' --data-binary '{}' "$URL" 2>/dev/null || true)
HTTP_CODE=$(printf '%s' "$RES" | awk '{print $1}')
HTTP_TIME=$(printf '%s' "$RES" | awk '{print $2}')
if [ "$HTTP_CODE" = "401" ] || [ "$HTTP_CODE" = "200" ] || [ "$HTTP_CODE" = "400" ]; then
    record "M1-14" "localhost reachable from Acode Alpine" "PASS" "http=$HTTP_CODE time=${HTTP_TIME:-?}s"
else
    record "M1-14" "localhost reachable from Acode Alpine" "FAIL" "http=$HTTP_CODE"
    raw_failure "M1-14" "curl to $URL from Alpine" "code=$HTTP_CODE"
fi

# --- M1-24 session lifecycle: missing 400, unknown 404, reinit works ----------------
HTTP_CODE="000"
printf '%s' '{"jsonrpc":"2.0","id":24,"method":"tools/list","params":{}}' > "$TMP/req.json"
RES=$(curl -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code}' \
    -X POST -H 'Content-Type: application/json' --data-binary "@$TMP/req.json" \
    -H "Authorization: Bearer $TOKEN" "$URL" 2>/dev/null || true)
MISSING_CODE=$(printf '%s' "$RES" | awk '{print $1}')
RES=$(curl -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code}' \
    -X POST -H 'Content-Type: application/json' --data-binary "@$TMP/req.json" \
    -H "Authorization: Bearer $TOKEN" -H 'Mcp-Session-Id: expired-or-unknown-session' "$URL" 2>/dev/null || true)
UNKNOWN_CODE=$(printf '%s' "$RES" | awk '{print $1}')
UNKNOWN_BODY=$(cat "$BODY_FILE" 2>/dev/null || true)
# Re-initialize after the 404 and make a tool call with the new session.
post_json "/mcp" '{"jsonrpc":"2.0","id":25,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"rusty-mcp-test-reinit","version":"0.1"}}}' "$TOKEN" "application/json" "-"
REINIT_CODE="$HTTP_CODE"
REINIT_SESSION=$(session_header)
REINIT_CALL_CODE="000"
if [ -n "$REINIT_SESSION" ]; then
    printf '%s' '{"jsonrpc":"2.0","id":26,"method":"tools/call","params":{"name":"list_projects","arguments":{}}}' > "$TMP/req.json"
    RES=$(curl -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code}' \
        -X POST -H 'Content-Type: application/json' --data-binary "@$TMP/req.json" \
        -H "Authorization: Bearer $TOKEN" -H "Mcp-Session-Id: $REINIT_SESSION" "$URL" 2>/dev/null || true)
    REINIT_CALL_CODE=$(printf '%s' "$RES" | awk '{print $1}')
    HTTP_BODY=$(cat "$BODY_FILE" 2>/dev/null || true)
fi
if [ "$MISSING_CODE" = "400" ] && [ "$UNKNOWN_CODE" = "404" ] && [ "$REINIT_CODE" = "200" ] && [ "$REINIT_CALL_CODE" = "200" ] && printf '%s' "$HTTP_BODY" | grep -q '"projects"'; then
    record "M1-24" "session lifecycle: missing 400, unknown 404, reinit tool call works" "PASS" "missing=$MISSING_CODE unknown=$UNKNOWN_CODE reinit=$REINIT_CODE call=$REINIT_CALL_CODE"
else
    record "M1-24" "session lifecycle: missing 400, unknown 404, reinit tool call works" "FAIL" "missing=$MISSING_CODE unknown=$UNKNOWN_CODE reinit=$REINIT_CODE call=$REINIT_CALL_CODE"
    raw_failure "M1-24" "missing/unknown session then reinitialize" "missing=$MISSING_CODE unknown=$UNKNOWN_CODE unknownBody=$UNKNOWN_BODY reinit=$REINIT_CODE call=$REINIT_CALL_CODE"
fi

# Initialize an idle session that must survive >6 minutes while the background timer
# (another client/session) polls tool calls.
IDLE_SESSION=""
post_json "/mcp" '{"jsonrpc":"2.0","id":27,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"rusty-mcp-test-idle","version":"0.1"}}}' "$TOKEN" "application/json" "-"
if [ "$HTTP_CODE" = "200" ]; then IDLE_SESSION=$(session_header); fi

# --- M1-15 10-minute background timer + M1-19 screen-off confirmation ---------------
BG_MIN="${RUSTY_MCP_BG_MINUTES:-10}"
BG_OK=0
BG_POLL_CLEAN=0
if [ "$BG_MIN" = "0" ]; then
    record "M1-15" "10-minute background tool-call timer" "NOT TESTED" "skipped via RUSTY_MCP_BG_MINUTES=0"
    record "M1-19" "screen-off 10-minute timer" "NOT TESTED" "skipped via RUSTY_MCP_BG_MINUTES=0"
else
    echo "M1-15: turn the screen OFF now and leave it for ${BG_MIN} minutes; polling tools/call every 10 s..."
    sleep 3
    BG_LOG="$TMP/bg.log"
    export RUSTY_MCP_URL RUSTY_MCP_TOKEN
    if sh "$ROOT/docs/mcp/spikes/background-timer.sh" "$BG_MIN" 10 background > "$BG_LOG" 2>&1; then
        BG_OK=1
        BG_POLL_CLEAN=1
        BG_SUM=$(tail -n1 "$BG_LOG")
        record "M1-15" "10-minute background tool-call timer" "PASS" "${BG_SUM:-exit=0}"
    else
        BG_SUM=$(tail -n1 "$BG_LOG")
        record "M1-15" "10-minute background tool-call timer" "FAIL" "${BG_SUM:-exit=1}"
        raw_failure "M1-15" "background-timer.sh ${BG_MIN} 10 background" "$(cat "$BG_LOG" 2>/dev/null || true)"
    fi
    printf 'M1-19: Was the screen off for the whole %s minutes? y/n: ' "$BG_MIN"
    SCREEN_OFF_ANSWER=""
    read -r SCREEN_OFF_ANSWER || SCREEN_OFF_ANSWER=""
    SCREEN_OFF_ANSWER=$(printf '%s' "$SCREEN_OFF_ANSWER" | tr -d ' \r\n' | tr 'YN' 'yn')
    if [ "$BG_POLL_CLEAN" = "1" ] && [ "$SCREEN_OFF_ANSWER" = "y" ]; then
        record "M1-19" "screen-off 10-minute timer" "PASS" "poll clean; user-confirmed screen off=y (${BG_MIN} min)"
    else
        record "M1-19" "screen-off 10-minute timer" "FAIL" "poll_clean=$BG_POLL_CLEAN user-confirmed=${SCREEN_OFF_ANSWER:-none} (${BG_MIN} min)"
        raw_failure "M1-19" "screen-off confirmation" "poll_clean=$BG_POLL_CLEAN user-confirmed=${SCREEN_OFF_ANSWER:-none}"
    fi
fi

# --- M1-25 same session >6 min idle while another client polls ----------------------
if [ -n "$IDLE_SESSION" ] && [ "$BG_MIN" -ge 7 ] && [ "$BG_OK" = "1" ]; then
    printf '%s' '{"jsonrpc":"2.0","id":28,"method":"tools/call","params":{"name":"list_projects","arguments":{}}}' > "$TMP/req.json"
    RES=$(curl -sS --max-time 8 -o "$BODY_FILE" -D "$HDR_FILE" -w '%{http_code}' \
        -X POST -H 'Content-Type: application/json' --data-binary "@$TMP/req.json" \
        -H "Authorization: Bearer $TOKEN" -H "Mcp-Session-Id: $IDLE_SESSION" "$URL" 2>/dev/null || true)
    IDLE_CODE=$(printf '%s' "$RES" | awk '{print $1}')
    IDLE_BODY=$(cat "$BODY_FILE" 2>/dev/null || true)
    if [ "$IDLE_CODE" = "200" ] && printf '%s' "$IDLE_BODY" | grep -q '"projects"'; then
        record "M1-25" "same session >6 min idle (another client polling) tool call works" "PASS" "http=200 idle_min=${BG_MIN} projects-field=present"
    else
        record "M1-25" "same session >6 min idle (another client polling) tool call works" "FAIL" "http=$IDLE_CODE"
        raw_failure "M1-25" "tools/call with idle session after background timer" "$IDLE_BODY"
    fi
else
    record "M1-25" "same session >6 min idle (another client polling) tool call works" "NOT TESTED" "requires background timer >=7 min (BG_MIN=$BG_MIN idle_session=$([ -n "$IDLE_SESSION" ] && echo present || echo missing))"
fi

# --- M1-26 automated OpenCode tool call (non-interactive: opencode run) -------------
# OpenCode 2.5.1 has no deterministic `mcp call` CLI; `opencode run --format json`
# invokes the configured agent/model non-interactively, which calls tools.rusty.*.
if command -v opencode >/dev/null 2>&1; then
    OC_FILE="$TMP/opencode-run.log"
    OC_PROMPT='Call the tool tools.rusty.list_projects() (or rusty_list_projects) and reply with only its JSON output. Do not call search or any other tool.'
    if command -v timeout >/dev/null 2>&1; then
        timeout 90 opencode run --format json "$OC_PROMPT" > "$OC_FILE" 2>&1 || true
    else
        opencode run --format json "$OC_PROMPT" > "$OC_FILE" 2>&1 || true
    fi
    if grep -q -E 'rusty[._]list_projects' "$OC_FILE" 2>/dev/null && grep -q 'projects' "$OC_FILE" 2>/dev/null && ! grep -q '"status":"error"' "$OC_FILE" 2>/dev/null; then
        record "M1-26" "automated OpenCode tool call list_projects" "PASS" "opencode-run=ok tool=rusty.list_projects"
    elif grep -q -E 'Missing or invalid Mcp-Session-Id|lost its connection|status.*error' "$OC_FILE" 2>/dev/null; then
        record "M1-26" "automated OpenCode tool call list_projects" "FAIL" "opencode-run=tool-call-error"
        raw_failure "M1-26" "opencode run tool call" "$(head -c 1500 "$OC_FILE" 2>/dev/null || true)"
    else
        REASON=$(tr '\n' ' ' < "$OC_FILE" 2>/dev/null | head -c 400 | grep -i -o -E 'model|provider|auth|network|timeout|ECONN|fetch failed|API key|no .* configured|status[^,]*error' | head -n1)
        record "M1-26" "automated OpenCode tool call list_projects" "BLOCKED" "${REASON:-opencode run gave no rusty tool-call result; check model/provider config}"
    fi
else
    record "M1-26" "automated OpenCode tool call list_projects" "BLOCKED" "opencode-not-found"
fi

# --- M2a/M2b cumulative checks ------------------------------------------------------
if [ "$PHASE" = "m2a" ] || [ "$PHASE" = "m2b" ] || [ "$PHASE" = "m3a" ] || [ "$PHASE" = "m3b" ] || [ "$PHASE" = "m4" ] || [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
    if ! command -v python3 >/dev/null 2>&1; then
        record "M2-00" "M2a/M2b/M3a automated checks" "BLOCKED" "python3-missing (in Alpine: apk add python3)"
    else
        if [ "$PHASE" = "m2b" ] || [ "$PHASE" = "m3a" ] || [ "$PHASE" = "m3b" ] || [ "$PHASE" = "m4" ] || [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
            # M2-38: test mode must be OFF by default; /test/* must be indistinguishable
            # from an unknown path (404 + error=not_found).
            probe_fixture
            OFF_FIX_CODE="$PROBE_CODE"
            OFF_FIX_BODY="$PROBE_BODY"
            probe_test_status
            OFF_STATUS_CODE="$PROBE_CODE"
            OFF_STATUS_BODY="$PROBE_BODY"
            probe_test_ui
            OFF_UI_CODE="$PROBE_CODE"
            OFF_UI_BODY="$PROBE_BODY"
            OFF_OK=0
            if [ "$OFF_FIX_CODE" = "404" ] && [ "$OFF_STATUS_CODE" = "404" ] && [ "$OFF_UI_CODE" = "404" ] \
                && printf '%s' "$OFF_FIX_BODY" | grep -q '"error":"not_found"' \
                && printf '%s' "$OFF_STATUS_BODY" | grep -q '"error":"not_found"' \
                && printf '%s' "$OFF_UI_BODY" | grep -q '"error":"not_found"'; then
                OFF_OK=1
            fi
            record "M2-38" "fixture/status/ui return unknown-path 404 when MCP test mode is OFF" \
                "$([ "$OFF_OK" = "1" ] && echo PASS || echo FAIL)" \
                "fixture=$OFF_FIX_CODE status=$OFF_STATUS_CODE ui=$OFF_UI_CODE body_not_found=$(printf '%s' "$OFF_FIX_BODY" | grep -q '"error":"not_found"' && echo yes || echo no)"

            echo
            echo "TAP NOW: open Rusty → Settings → AI access (MCP) and turn ON \"MCP test mode\"."
            echo "         (Test mode is OFF by default; script is waiting for /test/fixture to answer 200...)"
            wait_fixture_code 200 90
            ON_FIX_CODE="$PROBE_CODE"
            probe_test_status
            ON_STATUS_CODE="$PROBE_CODE"
            probe_test_ui
            ON_UI_CODE="$PROBE_CODE"
            ON_OK=0
            if [ "$ON_FIX_CODE" = "200" ] && [ "$ON_STATUS_CODE" = "200" ] && [ "$ON_UI_CODE" = "200" ]; then ON_OK=1; fi
            record "M2-39" "fixture/status/ui work when MCP test mode is ON" \
                "$([ "$ON_OK" = "1" ] && echo PASS || echo FAIL)" \
                "fixture=$ON_FIX_CODE status=$ON_STATUS_CODE ui=$ON_UI_CODE"
        fi

        M2A_OUT="$TMP/m2a.out"
        M2A_ERR="$TMP/m2a.err"
        python3 "$ROOT/scripts/mcp-test/m2a_checks.py" > "$M2A_OUT" 2> "$M2A_ERR" || true
        TAB=$(printf '\t')
        while IFS="$TAB" read -r KIND CID STATUS DESC EV; do
            case "$KIND" in
                RESULT) record "$CID" "$DESC" "$STATUS" "$EV" ;;
                RAW) raw_failure "$CID" "$EV" ;;
            esac
        done < "$M2A_OUT"
        if ! grep -q "^RESULT${TAB}M2-01${TAB}" "$M2A_OUT" 2>/dev/null; then
            M2A_ERR_TEXT=$(tr '\n' ' ' < "$M2A_ERR" 2>/dev/null | cut -c1-300)
            record "M2-00" "M2a checks produced results" "FAIL" "${M2A_ERR_TEXT:-no-results}"
            raw_failure "M2-00" "m2a_checks.py failure" "${M2A_ERR_TEXT:-no output}"
        fi

        if [ "$PHASE" = "m3a" ] || [ "$PHASE" = "m3b" ] || [ "$PHASE" = "m4" ] || [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
            M3A_OUT="$TMP/m3a.out"
            M3A_ERR="$TMP/m3a.err"
            python3 "$ROOT/scripts/mcp-test/m3a_checks.py" > "$M3A_OUT" 2> "$M3A_ERR" || true
            while IFS="$TAB" read -r KIND CID STATUS DESC EV; do
                case "$KIND" in
                    RESULT) record "$CID" "$DESC" "$STATUS" "$EV" ;;
                    RAW) raw_failure "$CID" "$EV" ;;
                esac
            done < "$M3A_OUT"
            if ! grep -q "^RESULT${TAB}M3a-01${TAB}" "$M3A_OUT" 2>/dev/null; then
                M3A_ERR_TEXT=$(tr '\n' ' ' < "$M3A_ERR" 2>/dev/null | cut -c1-300)
                record "M3a-00" "M3a checks produced results" "FAIL" "${M3A_ERR_TEXT:-no-results}"
                raw_failure "M3a-00" "m3a_checks.py failure" "${M3A_ERR_TEXT:-no output}"
            fi
        fi

        if [ "$PHASE" = "m3b" ] || [ "$PHASE" = "m4" ] || [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
            M3B_OUT="$TMP/m3b.out"
            M3B_ERR="$TMP/m3b.err"
            python3 "$ROOT/scripts/mcp-test/m3b_checks.py" > "$M3B_OUT" 2> "$M3B_ERR" || true
            while IFS="$TAB" read -r KIND CID STATUS DESC EV; do
                case "$KIND" in
                    RESULT) record "$CID" "$DESC" "$STATUS" "$EV" ;;
                    RAW) raw_failure "$CID" "$EV" ;;
                esac
            done < "$M3B_OUT"
            if ! grep -q "^RESULT${TAB}M3b-01${TAB}" "$M3B_OUT" 2>/dev/null; then
                M3B_ERR_TEXT=$(tr '\n' ' ' < "$M3B_ERR" 2>/dev/null | cut -c1-300)
                record "M3b-00" "M3b checks produced results" "FAIL" "${M3B_ERR_TEXT:-no-results}"
                raw_failure "M3b-00" "m3b_checks.py failure" "${M3B_ERR_TEXT:-no output}"
            fi
        fi

        if [ "$PHASE" = "m4" ] || [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
            echo
            echo "M4-15: a brief visible Rusty graphics viewport may appear for the automated concurrency check (~6s); no tap needed."
            M4_OUT="$TMP/m4.out"
            M4_ERR="$TMP/m4.err"
            python3 "$ROOT/scripts/mcp-test/m4_checks.py" > "$M4_OUT" 2> "$M4_ERR" || true
            while IFS="$TAB" read -r KIND CID STATUS DESC EV; do
                case "$KIND" in
                    RESULT) record "$CID" "$DESC" "$STATUS" "$EV" ;;
                    RAW) raw_failure "$CID" "$EV" ;;
                esac
            done < "$M4_OUT"
            if ! grep -q "^RESULT${TAB}M4-01${TAB}" "$M4_OUT" 2>/dev/null; then
                M4_ERR_TEXT=$(tr '\n' ' ' < "$M4_ERR" 2>/dev/null | cut -c1-300)
                record "M4-00" "M4 checks produced results" "FAIL" "${M4_ERR_TEXT:-no-results}"
                raw_failure "M4-00" "m4_checks.py failure" "${M4_ERR_TEXT:-no output}"
            fi
        fi

        if [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
            echo
            echo "M5 TAP NOW: PLUG IN THE CHARGER (or charge battery >=30%) and bring Rusty to the foreground Home screen."
            echo "         Leave the phone untouched while the M5 benchmarks run (test mode keeps the screen on;"
            echo "         3.2/3.3 cold builds may take a few minutes). Script waits for Rusty Home to be foreground..."
            probe_test_route /test/fixture '{"action":"set_banner","text":"M5 benchmarks: keep Rusty open, device charged/plugged in, phone untouched"}'
            M5_UI_OK=0
            M5_UI_END=$(($(date +%s) + 180))
            while [ "$(date +%s)" -lt "$M5_UI_END" ]; do
                probe_test_ui
                if [ "$PROBE_CODE" = "200" ] && printf '%s' "$PROBE_BODY" | python3 -c 'import sys,json; d=json.load(sys.stdin); sys.exit(0 if d.get("appResumed") and d.get("screen")=="home" else 1)' 2>/dev/null; then
                    M5_UI_OK=1
                    break
                fi
                sleep 1
            done
            if [ "$M5_UI_OK" != "1" ]; then
                echo "WARNING: Rusty Home was not foreground when M5 started; clean checks may fail."
            fi
            M5_OUT="$TMP/m5.out"
            M5_ERR="$TMP/m5.err"
            python3 "$ROOT/scripts/mcp-test/m5_checks.py" > "$M5_OUT" 2> "$M5_ERR" || true
            while IFS="$TAB" read -r KIND CID STATUS DESC EV; do
                case "$KIND" in
                    RESULT) record "$CID" "$DESC" "$STATUS" "$EV" ;;
                    RAW) raw_failure "$CID" "$EV" ;;
                esac
            done < "$M5_OUT"
            if ! grep -q "^RESULT${TAB}M5-01${TAB}" "$M5_OUT" 2>/dev/null; then
                M5_ERR_TEXT=$(tr '\n' ' ' < "$M5_ERR" 2>/dev/null | cut -c1-300)
                record "M5-00" "M5 checks produced results" "FAIL" "${M5_ERR_TEXT:-no-results}"
                raw_failure "M5-00" "m5_checks.py failure" "${M5_ERR_TEXT:-no output}"
            fi
            probe_test_route /test/fixture '{"action":"set_banner","text":"M5 checks finished — follow terminal prompts to finish"}'
        fi

        if [ "$PHASE" = "m6" ]; then
            echo
            echo "M6 TAP NOW: M6 runs a ${RUSTY_MCP_SOAK_MINUTES:-30}-minute soak plus low-memory/matrix/error checks."
            echo "         Keep the charger connected and leave the phone untouched (Rusty can stay in foreground)."
            echo "         This is the long M6 phase; the script reports progress only at the end."
            probe_test_route /test/fixture '{"action":"set_banner","text":"M6 hardening: soak/low-memory checks running — keep device charging and untouched"}'
            M6_OUT="$TMP/m6.out"
            M6_ERR="$TMP/m6.err"
            python3 "$ROOT/scripts/mcp-test/m6_checks.py" > "$M6_OUT" 2> "$M6_ERR" || true
            while IFS="$TAB" read -r KIND CID STATUS DESC EV; do
                case "$KIND" in
                    RESULT) record "$CID" "$DESC" "$STATUS" "$EV" ;;
                    RAW) raw_failure "$CID" "$EV" ;;
                esac
            done < "$M6_OUT"
            if ! grep -q "^RESULT${TAB}M6-04${TAB}" "$M6_OUT" 2>/dev/null; then
                M6_ERR_TEXT=$(tr '\n' ' ' < "$M6_ERR" 2>/dev/null | cut -c1-300)
                record "M6-00" "M6 checks produced results" "FAIL" "${M6_ERR_TEXT:-no-results}"
                raw_failure "M6-00" "m6_checks.py failure" "${M6_ERR_TEXT:-no output}"
            fi
            probe_test_route /test/fixture '{"action":"set_banner","text":"M6 checks finished — follow terminal prompts to finish"}'
        fi

        if [ "$PHASE" = "m2b" ] || [ "$PHASE" = "m3a" ] || [ "$PHASE" = "m3b" ] || [ "$PHASE" = "m4" ] || [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
            echo
            echo "TAP NOW: in Rusty Settings turn OFF \"MCP test mode\" (leave AI access ON)."
            echo "         Script is waiting for /test/fixture to return 404..."
            probe_test_route /test/fixture '{"action":"set_banner","text":"TAP: turn OFF MCP test mode in Settings now"}'
            wait_fixture_code 404 300
            DISABLE_CODE="$PROBE_CODE"

            echo "TAP NOW: turn ON \"MCP test mode\" again (needed for the service-restart auto-off check)."
            wait_fixture_code 200 300
            REON_CODE="$PROBE_CODE"

            echo "TAP NOW: in Rusty Settings tap \"Disable AI access (MCP)\" (wait until the server stops)."
            probe_test_route /test/fixture '{"action":"set_banner","text":"TAP: Disable AI access (MCP) in Settings now"}'
            DISABLED_OK=0
            DIS_END=$(( $(date +%s) + 240 ))
            while [ "$(date +%s)" -lt "$DIS_END" ]; do
                OFF_CODE=$(curl -sS --max-time 2 -o "$BODY_FILE" -w '%{http_code}' -X POST \
                    -H 'Content-Type: application/json' --data-binary '{}' "$BASE/mcp" 2>/dev/null || true)
                [ -n "$OFF_CODE" ] || OFF_CODE="000"
                if [ "$OFF_CODE" = "000" ]; then DISABLED_OK=1; break; fi
                sleep 1
            done
            echo "TAP NOW: in Rusty Settings tap \"Enable AI access (MCP)\" to restart the service."
            echo "         Script is waiting for the restarted server to answer with /test/fixture 404..."
            RESTART_OK=0
            if wait_fixture_code 404 300; then RESTART_OK=1; fi
            RESTART_CODE="$PROBE_CODE"
            probe_test_status
            RESTART_STATUS="$PROBE_CODE"
            probe_test_ui
            RESTART_UI="$PROBE_CODE"
            MCP_CODE=$(curl -sS --max-time 5 -o "$BODY_FILE" -w '%{http_code}' -X POST \
                -H 'Content-Type: application/json' --data-binary '{}' "$BASE/mcp" 2>/dev/null || true)
            [ -n "$MCP_CODE" ] || MCP_CODE="000"
            RESTART_PASS=0
            if [ "$DISABLE_CODE" = "404" ] && [ "$REON_CODE" = "200" ] && [ "$DISABLED_OK" = "1" ] && [ "$RESTART_OK" = "1" ] \
                && [ "$RESTART_STATUS" = "404" ] && [ "$RESTART_UI" = "404" ] && [ "$MCP_CODE" = "401" ]; then
                RESTART_PASS=1
            fi
            record "M2-40" "MCP test mode auto-off after service restart; fixture/status/ui return 404" \
                "$([ "$RESTART_PASS" = "1" ] && echo PASS || echo FAIL)" \
                "after_disable=$DISABLE_CODE reenabled=$REON_CODE server_stopped=$DISABLED_OK after_restart=$RESTART_CODE status=$RESTART_STATUS ui=$RESTART_UI mcp_unauth=$MCP_CODE"
        fi
    fi
fi

# --- report --------------------------------------------------------------------------
REPORT_DIR="${RUSTY_MCP_REPORT_DIR:-$PWD}"
mkdir -p "$REPORT_DIR" 2>/dev/null || REPORT_DIR="$PWD"
TS=$(date -u +%Y%m%d-%H%M%S 2>/dev/null || echo "unknown")
SAFE_VER=$(printf '%s' "$APP_VERSION" | sed 's#[^A-Za-z0-9._-]#_#g')
SAFE_ABI=$(printf '%s' "$APP_ABI" | sed 's#[^A-Za-z0-9._-]#_#g')
REPORT="$REPORT_DIR/mcp-report-${PHASE}-${SAFE_VER}-${SAFE_ABI}-${TS}.md"

write_report() {
    {
        if [ "$PHASE" = "m4" ]; then
            printf '# Rusty MCP report — M4 (cumulative M1 + M2a + M2b + M3a + M3b + M4)\n\n'
        elif [ "$PHASE" = "m3b" ]; then
            printf '# Rusty MCP report — M3b (cumulative M1 + M2a + M2b + M3a + M3b)\n\n'
        elif [ "$PHASE" = "m3a" ]; then
            printf '# Rusty MCP report — M3a (cumulative M1 + M2a + M2b + M3a)\n\n'
        elif [ "$PHASE" = "m2b" ]; then
            printf '# Rusty MCP report — M2b (cumulative M1 + M2a + M2b)\n\n'
        elif [ "$PHASE" = "m2a" ]; then
            printf '# Rusty MCP report — M2a (cumulative M1 + M2a)\n\n'
        else
            printf '# Rusty MCP report — MCP test kit (%s)\n\n' "$PHASE"
        fi
        printf -- '- phase: %s\n' "$PHASE"
        printf -- '- app version: %s\n' "$APP_VERSION"
        printf -- '- abi: %s\n' "$APP_ABI"
        printf -- '- url: %s\n' "$URL"
        printf -- '- timestamp: %s\n' "$TS"
        printf -- '- client env: OpenCode (Acode Alpine)\n'
        printf -- '- script: scripts/mcp-test/run.sh\n'
        printf -- '- regression note: M1-13 polls opencode mcp list up to 20s for a cold OpenCode service/location boot\n\n'
        printf '| check | required | status | description | evidence |\n'
        printf '|---|---|---|---|---|\n'
        cat "$ROWS"
        printf '\n## Summary\n\n'
        printf 'PASS=%s FAIL=%s BLOCKED=%s NOT_TESTED=%s\n' "$PASS_N" "$FAIL_N" "$BLOCKED_N" "$NOTTESTED_N"
        if [ "$FAIL_N" -eq 0 ] && [ "$BLOCKED_N" -eq 0 ] && [ "$NOTTESTED_N" -eq 0 ] && [ "$PASS_N" -gt 0 ]; then
            printf '\nRESULT: PASS (all required checks)\n'
        else
            printf '\nRESULT: FAIL/BLOCKED (required checks not all PASS)\n'
        fi
        if [ -s "$RAW" ]; then
            printf '\n## Raw failure evidence\n%s\n' "$(cat "$RAW")"
        fi
        if [ "$PHASE" = "m6" ]; then
            printf '\n## Manual checks (not scriptable; see docs/device-test-mcp-m6.md)\n'
            printf -- '- M6-M1..M3 session log/port/token rotation: run scripts/mcp-test/manual-m6.sh (state-driven) on the final APK\n'
            printf -- '- Carried human-only rows: rerun scripts/mcp-test/manual-m5.sh, manual-m4.sh, manual-m3a.sh on this APK\n'
            printf -- '- Known limitations/unverified items (incl. x86_64 NOT TESTED, heavy concurrency, real kernel OOM) are listed in docs/device-test-mcp-m6.md\n'
        elif [ "$PHASE" = "m5" ]; then
            printf '\n## Manual checks (not scriptable; see docs/device-test-mcp-m5.md)\n'
            printf -- '- M5-M1 cold start assisted (3.1) and M5-M2 noisy run (clean:false): run scripts/mcp-test/manual-m5.sh (state-driven)\n'
            printf -- '- Carried human-only rows: rerun scripts/mcp-test/manual-m4.sh and scripts/mcp-test/manual-m3a.sh on this APK\n'
            printf -- '- Benchmark results carry mode headless|visible; never compare headless :gfxshot performance with visible rendering\n'
        elif [ "$PHASE" = "m4" ]; then
            printf '\n## Manual checks (not scriptable; see docs/device-test-mcp-m4.md)\n'
            printf -- '- M4-M1..M4 visual/no-flicker/concurrency/saved-PNG/frame-stats rows: run scripts/mcp-test/manual-m4.sh (state-driven)\n'
            printf -- '- Carried human-only M3a UI rows: rerun scripts/mcp-test/manual-m3a.sh on this APK\n'
            printf -- '- Concurrency is verified for the light triangle workload on this device; gfx_busy/device-loss fallback remains implemented\n'
        elif [ "$PHASE" = "m3b" ]; then
            printf '\n## Manual checks (not scriptable; see docs/device-test-mcp-m3b.md)\n'
            printf -- '- M3b analyzer rows are automated above (M3b-01..M3b-12); carried M3a automated rows are re-run on this APK\n'
            printf -- '- Human-only carried UI rows (M3a-M1..M4) are re-run with scripts/mcp-test/manual-m3a.sh on this APK\n'
            printf -- '- One-time toolchain tap: Settings → Reinstall toolchain so rust-analyzer + rust-src are installed\n'
        elif [ "$PHASE" = "m3a" ]; then
            printf '\n## Manual checks (not scriptable; see docs/device-test-mcp-m3a.md)\n'
            printf -- '- M3a-M1 headless/no visual disturbance (scripts/mcp-test/manual-m3a.sh): MCP build+run leaves screen/focus/keyboard unchanged\n'
            printf -- '- M3a-M2 conflict takeover: user-started Run is stopped by AI job; non-blocking AI notice shown; AI job succeeds\n'
            printf -- '- M3a-M3 screen-off build persistence: clear cache + warm_up job completes while screen is off\n'
            printf -- '- M3a-M4 Diagnostics screen cache values match get_cache_status/get_diagnostics_screen\n'
        elif [ "$PHASE" = "m2b" ]; then
            printf '\n## Manual checks (not scriptable; see docs/device-test-mcp-m2b.md)\n'
            printf -- '- M2-32..M2-37 guided M2b UI checks (scripts/mcp-test/manual-m2b.sh): reload, dirty AI-wins + Restore my version, Save/Run split + unsaved marker, AI-active indicator, no focus takeover, tree/dropdown + open-file delete/rename notices\n'
            printf -- '- Carried M1 manual rows re-verified in the same manual-m2b pass: M1-16, M1-17, M1-18, M1-20, M1-21, M1-23 (plus M2-29L live busy and M2-31 status screen in the same pass)\n'
            printf -- '- M2-38..M2-40 are automated above with the MCP test mode TAPs (OFF-404, ON-works, auto-off after service restart)\n'
        elif [ "$PHASE" = "m2a" ]; then
            printf '\n## Manual checks (not scriptable; see docs/device-test-mcp-m2a.md)\n'
            printf -- '- M2-31 guided status screen check (scripts/mcp-test/manual-m2a.sh): non-2xx method/path rows + missing/invalid token counts; Copy report redacts token\n'
            printf -- '- M2-29L live busy check (scripts/mcp-test/manual-m2a.sh): throwaway project running infinite loop -> delete/rename project_busy with no disk/list change; Stop then idle delete succeeds; cleanup asserted\n'
            printf -- '- M1 manual checks remain covered by the approved v0.3.1-m1 baseline (see docs/device-test-mcp-m1.md)\n'
        else
            printf '\n## Manual checks (not scriptable; see docs/device-test-mcp-m1.md)\n'
            printf -- '- M1-16 in-app status screen shows last call/error; Copy report redacts token\n'
            printf -- '- M1-17 toggle off closes the port; toggle on restarts on the same fixed port\n'
            printf -- '- M1-18 agent keeps running while Rusty is in the foreground\n'
            printf -- '- M1-20 app swiped away behavior documented\n'
            printf -- '- M1-21 fixed port busy -> reselects and settings shows active port\n'
            printf -- '- M1-22 env file mode 600 + exported token/token-only file; no token in report/log\n'
            printf -- '- M1-23 two clients concurrently (should)\n'
        fi
    } > "$REPORT"
}

write_report
# --- token-redaction self-checks on the generated report -----------------------------
TOKEN_HITS=$(grep -F -c -- "$TOKEN" "$REPORT" 2>/dev/null || true)
[ -n "$TOKEN_HITS" ] || TOKEN_HITS="0"
if [ "$PHASE" = "m2a" ] || [ "$PHASE" = "m2b" ] || [ "$PHASE" = "m3a" ] || [ "$PHASE" = "m3b" ] || [ "$PHASE" = "m4" ] || [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
    if [ "$TOKEN_HITS" = "0" ]; then
        record "M2-28" "token-redaction self-check on generated M2 report" "PASS" "token occurrences=0"
    else
        record "M2-28" "token-redaction self-check on generated M2 report" "FAIL" "token occurrences=$TOKEN_HITS"
    fi
fi
if [ "$PHASE" = "m3a" ] || [ "$PHASE" = "m3b" ] || [ "$PHASE" = "m4" ] || [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
    if [ "$TOKEN_HITS" = "0" ]; then
        record "M3a-18" "token-redaction self-check on generated M3a report" "PASS" "token occurrences=0"
    else
        record "M3a-18" "token-redaction self-check on generated M3a report" "FAIL" "token occurrences=$TOKEN_HITS"
    fi
fi
if [ "$PHASE" = "m3b" ] || [ "$PHASE" = "m4" ] || [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
    if [ "$TOKEN_HITS" = "0" ]; then
        record "M3b-18" "token-redaction self-check on generated M3b report" "PASS" "token occurrences=0"
    else
        record "M3b-18" "token-redaction self-check on generated M3b report" "FAIL" "token occurrences=$TOKEN_HITS"
    fi
fi
if [ "$PHASE" = "m4" ] || [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
    if [ "$TOKEN_HITS" = "0" ]; then
        record "M4-18" "token-redaction self-check on generated M4 report" "PASS" "token occurrences=0"
    else
        record "M4-18" "token-redaction self-check on generated M4 report" "FAIL" "token occurrences=$TOKEN_HITS"
    fi
fi
if [ "$PHASE" = "m5" ] || [ "$PHASE" = "m6" ]; then
    if [ "$TOKEN_HITS" = "0" ]; then
        record "M5-18" "token-redaction self-check on generated M5 report" "PASS" "token occurrences=0"
    else
        record "M5-18" "token-redaction self-check on generated M5 report" "FAIL" "token occurrences=$TOKEN_HITS"
    fi
fi
if [ "$PHASE" = "m6" ]; then
    if [ "$TOKEN_HITS" = "0" ]; then
        record "M6-18" "token-redaction self-check on generated M6 report" "PASS" "token occurrences=0"
    else
        record "M6-18" "token-redaction self-check on generated M6 report" "FAIL" "token occurrences=$TOKEN_HITS"
    fi
fi
if [ "$TOKEN_HITS" = "0" ]; then
    record "M1-27" "token-redaction self-check on generated report" "PASS" "token occurrences=0"
else
    if command -v python3 >/dev/null 2>&1; then
        TOKEN_VALUE="$TOKEN" python3 - "$REPORT" "$ROWS" "$RAW" <<'PY'
import os, sys
tok = os.environ.get("TOKEN_VALUE", "").encode()
if tok:
    for path in sys.argv[1:]:
        try:
            data = open(path, "rb").read()
        except OSError:
            continue
        if tok in data:
            open(path, "wb").write(data.replace(tok, b"[REDACTED]"))
PY
    fi
    record "M1-27" "token-redaction self-check on generated report" "FAIL" "token occurrences=$TOKEN_HITS; redacted=$([ -f "$REPORT" ] && echo attempted || echo no)"
fi
write_report

echo "report=$REPORT"
echo "PASS=$PASS_N FAIL=$FAIL_N BLOCKED=$BLOCKED_N NOT_TESTED=$NOTTESTED_N"
if [ "$FAIL_N" -eq 0 ] && [ "$BLOCKED_N" -eq 0 ] && [ "$NOTTESTED_N" -eq 0 ] && [ "$PASS_N" -gt 0 ]; then
    exit 0
else
    exit 1
fi
