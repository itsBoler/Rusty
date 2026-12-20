#!/bin/sh
# Rusty MCP M1.1 guided manual checks for M1-17, M1-21 and M1-20.
# Run ONE command in Acode Alpine:  sh scripts/mcp-test/manual-m1.sh
# POSIX sh / busybox ash compatible; curl + python3 required; no jq.
# The script never reads or prints the MCP token.
set -u

ROOT=$(cd "$(dirname "$0")/../.." 2>/dev/null && pwd || pwd)
URL_PORT=8765
HOLDER_PID=""
REPORT_DIR="${RUSTY_MCP_REPORT_DIR:-$PWD}"
mkdir -p "$REPORT_DIR" 2>/dev/null || REPORT_DIR="$PWD"
TS=$(date -u +%Y%m%d-%H%M%S 2>/dev/null || echo unknown)
REPORT="$REPORT_DIR/mcp-manual-m1-$TS.md"
ROWS="$REPORT.rows.$$"
RAW="$REPORT.raw.$$"
: > "$ROWS"
: > "$RAW"
M17_STATUS="FAIL"
M20_STATUS="FAIL"
M21_STATUS="FAIL"

if ! command -v curl >/dev/null 2>&1; then
    echo "BLOCKED: curl is missing; in Alpine run: apk add curl" >&2
    exit 2
fi

record() {
    # id, status, description, evidence
    printf '| %s | %s | %s | %s |\n' "$1" "$2" "$3" "$4" >> "$ROWS"
    printf '[%s] %s: %s (%s)\n' "$2" "$1" "$3" "$4"
}
raw() {
    printf '\n### %s\n```\n%s\n```\n' "$1" "$2" >> "$RAW"
}

cleanup() {
    if [ -n "${HOLDER_PID:-}" ]; then
        kill "$HOLDER_PID" 2>/dev/null || true
        sleep 1
        kill -9 "$HOLDER_PID" 2>/dev/null || true
        wait "$HOLDER_PID" 2>/dev/null || true
        HOLDER_PID=""
    fi
}
trap cleanup 0 2 15

kill_stale_holders() {
    # Kill leftovers from earlier manual attempts (hold.py / holder processes).
    LIST=$(ps -ef 2>/dev/null || ps 2>/dev/null || true)
    for pid in $(printf '%s\n' "$LIST" | awk -v self="$$" '
        $2 != self && ($0 ~ /hold\.py/ || $0 ~ /manual-m1-holder/ || $0 ~ /mcp-port-holder/) { print $2 }
    '); do
        case "$pid" in ''|*[!0-9]*) continue ;; esac
        kill -9 "$pid" 2>/dev/null && echo "cleaned stale holder pid=$pid" || true
    done
}

probe() {
    # Sets P_HTTP, P_EXIT, P_STATE, P_BODY for http://127.0.0.1:<port>/mcp (no token).
    P_PORT="$1"
    P_TMP=$(mktemp 2>/dev/null || echo "/tmp/rusty-mcp-probe.$$")
    P_OUT=$(curl -sS --max-time 3 -o "$P_TMP" -w '%{http_code}' \
        -X POST -H 'Content-Type: application/json' --data-binary '{}' \
        "http://127.0.0.1:$P_PORT/mcp" 2>/dev/null)
    P_EXIT=$?
    P_HTTP=${P_OUT:-000}
    [ -n "$P_HTTP" ] || P_HTTP="000"
    P_BODY=$(cat "$P_TMP" 2>/dev/null || true)
    rm -f "$P_TMP"
    if [ "$P_HTTP" = "401" ] && [ "$P_EXIT" = "0" ]; then
        P_STATE="answering"
    elif [ "$P_HTTP" = "000" ] && [ "$P_EXIT" = "7" ]; then
        P_STATE="refused"
    elif [ "$P_HTTP" = "000" ] && [ "$P_EXIT" = "28" ]; then
        P_STATE="timeout"
    else
        P_STATE="other"
    fi
}

probe_line() {
    printf 'port=%s http=%s exit=%s state=%s' "$P_PORT" "$P_HTTP" "$P_EXIT" "$P_STATE"
}

wait_for_state() {
    # port, expected state, timeout seconds
    W_PORT="$1"
    W_EXPECT="$2"
    W_TIMEOUT="${3:-60}"
    W_END=$(( $(date +%s) + W_TIMEOUT ))
    while :; do
        probe "$W_PORT"
        if [ "$P_STATE" = "$W_EXPECT" ]; then
            return 0
        fi
        [ "$(date +%s)" -ge "$W_END" ] && return 1
        sleep 1
    done
}

find_rusty_port() {
    # Scan loopback ports for the Rusty signature: 401 + unauthorized JSON body.
    # Excludes 8765 (the holder) and prints the first matching port.
    python3 - <<'PY'
import concurrent.futures, http.client, socket

EXCLUDE = 8765

def is_rusty(port):
    try:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=1.0)
        conn.request("POST", "/mcp", body=b"{}", headers={"Content-Type": "application/json"})
        resp = conn.getresponse()
        body = resp.read(600).decode("utf-8", "replace")
        conn.close()
        return resp.status == 401 and '"unauthorized"' in body
    except Exception:
        return False

def probe(port):
    if port == EXCLUDE:
        return None
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.settimeout(0.15)
    try:
        if s.connect_ex(("127.0.0.1", port)) != 0:
            return None
    finally:
        s.close()
    if is_rusty(port):
        return port
    return None

ports = list(range(32768, 65536)) + list(range(1024, 32768))
found = None
with concurrent.futures.ThreadPoolExecutor(max_workers=192) as ex:
    for result in ex.map(probe, ports):
        if result is not None:
            found = result
            break
if found is not None:
    print(found)
PY
}

write_report() {
    {
        printf '# Rusty MCP manual report — M1.17/M1.21/M1.20\n\n'
        printf -- '- timestamp: %s\n' "$TS"
        printf -- '- uname: %s\n' "$(uname -a 2>/dev/null || echo unknown)"
        printf -- '- id: %s\n' "$(id 2>/dev/null || echo unknown)"
        printf -- '- token: never read or included by this script\n\n'
        printf '| check | status | description | evidence |\n'
        printf '|---|---|---|---|\n'
        cat "$ROWS"
        if [ -s "$RAW" ]; then
            printf '\n## Raw evidence\n%s\n' "$(cat "$RAW")"
        fi
        printf '\n## Summary\n\nM1-17=%s M1-20=%s M1-21=%s\n' "$M17_STATUS" "$M20_STATUS" "$M21_STATUS"
        if [ "$M17_STATUS" = "PASS" ] && [ "$M20_STATUS" = "PASS" ] && [ "$M21_STATUS" = "PASS" ]; then
            printf '\nRESULT: PASS (all three manual rows)\n'
        else
            printf '\nRESULT: FAIL (see rows)\n'
        fi
    } > "$REPORT"
}

# ---------------------------------------------------------------------------------
# Start: cleanup stale holders and confirm the environment
# ---------------------------------------------------------------------------------
kill_stale_holders
echo "Rusty MCP guided manual checks (M1-17, M1-21, M1-20)"
echo "Environment: $(uname -a 2>/dev/null || echo unknown)"
echo "uid=$(id -u 2>/dev/null || echo unknown)"

# ---------------------------------------------------------------------------------
# M1-17: toggle off (port closed) / toggle on (same fixed port 8765 -> 401)
# ---------------------------------------------------------------------------------
echo
echo "TAP NOW: open Rusty → Settings → AI access (MCP) and make sure it is ON (port 8765)."
M17_INIT_OK=0
if wait_for_state "$URL_PORT" answering 60; then
    M17_INIT_OK=1
    M17_INIT=$(probe_line)
else
    M17_INIT=$(probe_line)
fi
echo "  initial: $M17_INIT"
raw "M1-17 initial" "$M17_INIT"

echo "TAP NOW: tap Disable AI access (MCP) in Rusty Settings."
M17_OFF_OK=0
if wait_for_state "$URL_PORT" refused 60; then M17_OFF_OK=1; fi
M17_OFF=$(probe_line)
echo "  after Disable: $M17_OFF"
raw "M1-17 after Disable (expect http=000 exit=7 refused)" "$M17_OFF"

echo "TAP NOW: tap Enable AI access (MCP) in Rusty Settings."
M17_ON_OK=0
if wait_for_state "$URL_PORT" answering 60; then M17_ON_OK=1; fi
M17_ON=$(probe_line)
echo "  after Enable: $M17_ON"
raw "M1-17 after Enable (expect http=401 exit=0 answering on 8765)" "$M17_ON"

if [ "$M17_INIT_OK" = "1" ] && [ "$M17_OFF_OK" = "1" ] && [ "$M17_ON_OK" = "1" ]; then
    M17_STATUS="PASS"
fi
record "M1-17" "$M17_STATUS" "toggle off closes port; toggle on returns to 8765 (401)" \
    "initial=[$M17_INIT] off=[$M17_OFF] on=[$M17_ON]"

# ---------------------------------------------------------------------------------
# M1-21: busy fixed port -> reselect, cross-check Settings port, return to 8765
# ---------------------------------------------------------------------------------
echo
echo "TAP NOW: tap Disable AI access (MCP) in Rusty Settings (needed before the busy-port test)."
M21_PRE_OK=0
if wait_for_state "$URL_PORT" refused 60; then M21_PRE_OK=1; fi
M21_PRE=$(probe_line)
echo "  before holder: $M21_PRE"
raw "M1-21 server off before holder (expect http=000 exit=7 refused)" "$M21_PRE"

M21_HOLDER_OK=0
M21_TIMEOUT_OK=0
M21_NEW_PORT=""
M21_USER_PORT=""
M21_MATCH="n/a"
M21_KILL_OK=0
M21_DISABLE_OK=0
M21_ENABLE_OK=0
M21_EVIDENCE=""

if ! command -v python3 >/dev/null 2>&1; then
    M21_EVIDENCE="python3-missing"
else
    # Start the holder as our own child (tracked by $!, no pid file).
    python3 -c '# manual-m1-holder
import socket, time
s = socket.socket()
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.bind(("127.0.0.1", 8765))
s.listen(128)
time.sleep(600)
' &
    HOLDER_PID=$!
    # Verify it is listening but not answering: 000 exit=28.
    H_END=$(( $(date +%s) + 10 ))
    while :; do
        probe "$URL_PORT"
        if [ "$P_STATE" = "timeout" ]; then M21_TIMEOUT_OK=1; break; fi
        [ "$(date +%s)" -ge "$H_END" ] && break
        sleep 1
    done
    M21_HOLDER=$(probe_line)
    echo "  holder on 8765: $M21_HOLDER"
    raw "M1-21 holder probe (expect http=000 exit=28 timeout)" "$M21_HOLDER"
    if [ "$M21_TIMEOUT_OK" = "1" ]; then M21_HOLDER_OK=1; fi

    echo "TAP NOW: tap Enable AI access (MCP) in Rusty Settings (port 8765 is busy)."
    echo "  scanning loopback for Rusty's new active port..."
    S_END=$(( $(date +%s) + 60 ))
    while :; do
        M21_NEW_PORT=$(find_rusty_port 2>/dev/null | head -n1)
        [ -n "$M21_NEW_PORT" ] && break
        [ "$(date +%s)" -ge "$S_END" ] && break
        sleep 1
    done
    if [ -n "$M21_NEW_PORT" ]; then
        echo "  Rusty found on active port $M21_NEW_PORT"
        probe "$M21_NEW_PORT"
        M21_NEW_PROBE=$(probe_line)
        raw "M1-21 new port probe (expect 401 unauthorized)" "$M21_NEW_PROBE"
        printf 'Type the port number shown in Rusty Settings → AI access (MCP): '
        read -r M21_USER_PORT || M21_USER_PORT=""
        M21_USER_PORT=$(printf '%s' "$M21_USER_PORT" | tr -d ' \r\n')
        if [ "$M21_USER_PORT" = "$M21_NEW_PORT" ]; then M21_MATCH="yes"; else M21_MATCH="no"; fi
        raw "M1-21 Settings port cross-check" "found=$M21_NEW_PORT typed=$M21_USER_PORT match=$M21_MATCH"
    else
        M21_EVIDENCE="new-port-not-found"
        raw "M1-21 new port scan" "no Rusty port found on loopback within 60s"
    fi

    # Kill the holder (our child) and verify no holder remains / 8765 is free.
    kill "$HOLDER_PID" 2>/dev/null || true
    sleep 1
    kill -9 "$HOLDER_PID" 2>/dev/null || true
    wait "$HOLDER_PID" 2>/dev/null || true
    HOLDER_PID=""
    probe "$URL_PORT"
    M21_AFTER_KILL=$(probe_line)
    raw "M1-21 after holder kill (expect http=000 exit=7 refused)" "$M21_AFTER_KILL"
    if [ "$P_STATE" = "refused" ]; then M21_KILL_OK=1; fi

    echo "TAP NOW: tap Disable AI access (MCP) in Rusty Settings."
    if [ -n "$M21_NEW_PORT" ]; then
        D_END=$(( $(date +%s) + 60 ))
        while :; do
            probe "$M21_NEW_PORT"
            if [ "$P_STATE" = "refused" ]; then M21_DISABLE_OK=1; break; fi
            [ "$(date +%s)" -ge "$D_END" ] && break
            sleep 1
        done
    fi
    M21_DISABLE=$(probe_line)
    raw "M1-21 after Disable on new port (expect http=000 exit=7 refused)" "$M21_DISABLE"

    echo "TAP NOW: tap Enable AI access (MCP) in Rusty Settings."
    if wait_for_state "$URL_PORT" answering 60; then M21_ENABLE_OK=1; fi
    M21_ENABLE=$(probe_line)
    raw "M1-21 after Enable (expect http=401 exit=0 answering on 8765)" "$M21_ENABLE"

    if [ "$M21_PRE_OK" = "1" ] && [ "$M21_HOLDER_OK" = "1" ] && [ -n "$M21_NEW_PORT" ] \
        && [ "$M21_NEW_PORT" != "$URL_PORT" ] && [ "$M21_MATCH" = "yes" ] \
        && [ "$M21_KILL_OK" = "1" ] && [ "$M21_DISABLE_OK" = "1" ] && [ "$M21_ENABLE_OK" = "1" ]; then
        M21_STATUS="PASS"
    fi
    M21_EVIDENCE="holder=[$M21_HOLDER] new_port=$M21_NEW_PORT typed_port=$M21_USER_PORT match=$M21_MATCH after_kill=[$M21_AFTER_KILL] after_disable=[$M21_DISABLE] after_enable=[$M21_ENABLE] ${M21_EVIDENCE}"
fi
cleanup
HOLDER_REMAINS="no"
if ps -ef 2>/dev/null | grep -F 'manual-m1-holder' | grep -v grep >/dev/null 2>&1; then
    HOLDER_REMAINS="yes"
    ps -ef 2>/dev/null | grep -F 'manual-m1-holder' | grep -v grep | awk '{print $2}' | while read -r hp; do
        kill -9 "$hp" 2>/dev/null || true
    done
fi
raw "holder cleanup assertion" "holder_pid=${HOLDER_PID:-none} holder_remains=$HOLDER_REMAINS"
if [ "$HOLDER_REMAINS" = "yes" ]; then
    M21_STATUS="FAIL"
fi
record "M1-21" "$M21_STATUS" "busy 8765 -> reselect; Settings port cross-check; returns to 8765" "$M21_EVIDENCE"

# ---------------------------------------------------------------------------------
# M1-20: swipe away -> observe survived/stopped -> relaunch -> restored
# ---------------------------------------------------------------------------------
echo
echo "TAP NOW: swipe Rusty away from recents now (do not reopen yet)."
SWIPE_OUTCOME="unknown"
SWIPE_SAW_401=0
SWIPE_SAW_7=0
SWIPE_END=$(( $(date +%s) + 15 ))
while :; do
    probe "$URL_PORT"
    case "$P_STATE" in
        answering) SWIPE_SAW_401=$((SWIPE_SAW_401 + 1)) ;;
        refused) SWIPE_SAW_7=$((SWIPE_SAW_7 + 1)) ;;
    esac
    if [ "$P_STATE" = "refused" ]; then
        SWIPE_OUTCOME="stopped"
        break
    fi
    [ "$(date +%s)" -ge "$SWIPE_END" ] && break
    sleep 1
done
if [ "$SWIPE_OUTCOME" = "unknown" ] && [ "$SWIPE_SAW_401" -gt 0 ]; then
    SWIPE_OUTCOME="survived"
fi
SWIPE_RAW=$(probe_line)
echo "  after swipe: $SWIPE_OUTCOME ($SWIPE_RAW; 401s=$SWIPE_SAW_401 refused=$SWIPE_SAW_7)"
raw "M1-20 after swipe" "outcome=$SWIPE_OUTCOME $SWIPE_RAW saw_401=$SWIPE_SAW_401 saw_refused=$SWIPE_SAW_7"

echo "TAP NOW: open Rusty from the launcher to relaunch it."
RELAUNCH_OK=0
if wait_for_state "$URL_PORT" answering 60; then RELAUNCH_OK=1; fi
RELAUNCH=$(probe_line)
echo "  after relaunch: $RELAUNCH"
raw "M1-20 after relaunch (expect http=401 exit=0 answering on 8765)" "$RELAUNCH"

if [ "$RELAUNCH_OK" = "1" ] && { [ "$SWIPE_OUTCOME" = "survived" ] || [ "$SWIPE_OUTCOME" = "stopped" ]; }; then
    M20_STATUS="PASS"
fi
if [ "$SWIPE_OUTCOME" = "stopped" ] && [ "$RELAUNCH_OK" = "1" ]; then
    M20_OUTCOME="stopped then restored"
elif [ "$SWIPE_OUTCOME" = "survived" ] && [ "$RELAUNCH_OK" = "1" ]; then
    M20_OUTCOME="survived"
else
    M20_OUTCOME="$SWIPE_OUTCOME (relaunch_ok=$RELAUNCH_OK)"
fi
record "M1-20" "$M20_STATUS" "swipe away, relaunch: server reachable (401) on 8765" \
    "outcome=$M20_OUTCOME after_swipe=[$SWIPE_RAW] saw_401=$SWIPE_SAW_401 saw_refused=$SWIPE_SAW_7 after_relaunch=[$RELAUNCH]"

# ---------------------------------------------------------------------------------
# Final cleanup/assert and report
# ---------------------------------------------------------------------------------
cleanup
if [ "$HOLDER_REMAINS" = "no" ] && ps -ef 2>/dev/null | grep -F 'manual-m1-holder' | grep -v grep >/dev/null 2>&1; then
    HOLDER_REMAINS="yes"
fi
write_report
rm -f "$ROWS" "$RAW"
echo
echo "report=$REPORT"
echo "M1-17=$M17_STATUS M1-20=$M20_STATUS M1-21=$M21_STATUS holder_remains=$HOLDER_REMAINS"
if [ "$M17_STATUS" = "PASS" ] && [ "$M20_STATUS" = "PASS" ] && [ "$M21_STATUS" = "PASS" ]; then
    exit 0
else
    exit 1
fi
