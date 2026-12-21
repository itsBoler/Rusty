#!/bin/sh
# Rusty MCP M2b guided checks — ONE guided pass on the final APK.
# Re-verifies carried M1 manual rows (M1-16, M1-17, M1-18, M1-20, M1-21, M1-23),
# M2a manual rows (M2-29L live busy, M2-31 status screen), and M2b UI rows
# (M2-32..M2-37). The user only taps in Rusty and looks; typed input is limited to
# y/n confirmations, one pasted status report + END, and (M1-21) a port confirmation.
# Run ONE command in Acode Alpine:  sh scripts/mcp-test/manual-m2b.sh
# POSIX sh / busybox ash compatible; curl + python3 required; jq NOT required.
# Never prints or records the token; the report contains no token.
set -u

ROOT=$(cd "$(dirname "$0")/../.." 2>/dev/null && pwd || pwd)
TOKEN_FILE="${RUSTY_MCP_TOKEN_FILE:-${HOME}/.rusty-mcp-token}"
URL_PORT=8765
REPORT_DIR="${RUSTY_MCP_REPORT_DIR:-$PWD}"
mkdir -p "$REPORT_DIR" 2>/dev/null || REPORT_DIR="$PWD"
TS=$(date -u +%Y%m%d-%H%M%S 2>/dev/null || echo unknown)
REPORT="$REPORT_DIR/mcp-manual-m2b-$TS.md"
TMP=$(mktemp -d 2>/dev/null || { d=".mcp-m2b.$$"; mkdir -p "$d" && echo "$d"; })
ROWS="$TMP/rows.md"
RAW="$TMP/raw.md"
: > "$ROWS"
: > "$RAW"
CLI="$TMP/mcp_cli.py"
HOLDER_PID=""
POLLER_PID=""
PROJECT=""
BUSY_PROJECT=""
LIST_PROJECT=""
CLEANUP_ASSERT="not-run"
M18_STATUS="FAIL"; M18_SUMMARY="not-run"
M116_STATUS="FAIL"; M116_SUMMARY="not-run"
M117_STATUS="FAIL"; M117_SUMMARY="not-run"
M118_STATUS="FAIL"
M120_STATUS="FAIL"; M120_SUMMARY="not-run"
M121_STATUS="FAIL"; M121_SUMMARY="not-run"
M123_STATUS="FAIL"; M123_SUMMARY="not-run"
M229L_STATUS="FAIL"; M229L_SUMMARY="not-run"
M231_STATUS="FAIL"; M231_SUMMARY="not-run"
M232_STATUS="FAIL"; M232_SUMMARY="not-run"
M233_STATUS="FAIL"; M233_SUMMARY="not-run"
M234_STATUS="FAIL"; M234_SUMMARY="not-run"
M235_STATUS="FAIL"; M235_SUMMARY="not-run"
M236_STATUS="FAIL"; M236_SUMMARY="not-run"
M237_STATUS="FAIL"; M237_SUMMARY="not-run"

kill_holders() {
    if [ -n "${HOLDER_PID:-}" ]; then
        kill "$HOLDER_PID" 2>/dev/null || true
        sleep 1
        kill -9 "$HOLDER_PID" 2>/dev/null || true
        wait "$HOLDER_PID" 2>/dev/null || true
        HOLDER_PID=""
    fi
    LIST=$(ps -ef 2>/dev/null || ps 2>/dev/null || true)
    for pid in $(printf '%s\n' "$LIST" | awk -v self="$$" '
        $2 != self && ($0 ~ /manual-m1-holder/ || $0 ~ /manual-m2b-holder/) { print $2 }
    '); do
        case "$pid" in ''|*[!0-9]*) continue ;; esac
        kill -9 "$pid" 2>/dev/null || true
    done
}

kill_poller() {
    if [ -n "${POLLER_PID:-}" ]; then
        kill "$POLLER_PID" 2>/dev/null || true
        sleep 1
        kill -9 "$POLLER_PID" 2>/dev/null || true
        wait "$POLLER_PID" 2>/dev/null || true
        POLLER_PID=""
    fi
}

cleanup_project() {
    if [ -z "$PROJECT$BUSY_PROJECT$LIST_PROJECT" ]; then
        CLEANUP_ASSERT="not-needed"
        return 0
    fi
    if [ ! -f "$CLI" ] || [ ! -f "$TOKEN_FILE" ]; then
        CLEANUP_ASSERT="not-run"
        return 0
    fi
    for name in "$LIST_PROJECT" "$PROJECT" "$BUSY_PROJECT"; do
        [ -n "$name" ] || continue
        EX=$(python3 "$CLI" exists "$name" 2>/dev/null || echo error)
        if [ "$EX" = "no" ]; then continue; fi
        CODE=$(python3 "$CLI" error_code delete_project "{\"name\":\"$name\"}" 2>/dev/null || echo error)
        if [ "$CODE" = "project_busy" ]; then
            echo
            echo "TAP NOW: in Rusty tap Stop so throwaway project $name can be deleted."
            C_END=$(( $(date +%s) + 120 ))
            while [ "$(date +%s)" -lt "$C_END" ]; do
                sleep 2
                CODE=$(python3 "$CLI" error_code delete_project "{\"name\":\"$name\"}" 2>/dev/null || echo error)
                if [ "$CODE" = "ok" ] || [ "$CODE" = "project_not_found" ]; then break; fi
            done
        fi
    done
    BAD=""
    for name in "$LIST_PROJECT" "$PROJECT" "$BUSY_PROJECT"; do
        [ -n "$name" ] || continue
        EX=$(python3 "$CLI" exists "$name" 2>/dev/null || echo error)
        [ "$EX" = "no" ] || BAD="$BAD $name"
    done
    if [ -z "$BAD" ]; then CLEANUP_ASSERT="gone"; else CLEANUP_ASSERT="leftover:$BAD"; fi
    return 0
}

cleanup() {
    kill_poller 2>/dev/null || true
    kill_holders 2>/dev/null || true
    cleanup_project 2>/dev/null || true
    rm -rf "$TMP" 2>/dev/null || true
}
trap cleanup 0 2 15

record() {
    printf '| %s | %s | %s | %s |\n' "$1" "$2" "$3" "$4" >> "$ROWS"
    printf '[%s] %s: %s (%s)\n' "$2" "$1" "$3" "$4"
}
raw() {
    printf '\n### %s\n```\n%s\n```\n' "$1" "$2" >> "$RAW"
}
ask_yn() {
    printf '%s y/n: ' "$1"
    ASK=""
    read -r ASK || ASK=""
    ASK=$(printf '%s' "$ASK" | tr -d ' \r\n' | tr 'YN' 'yn')
    [ -n "$ASK" ] || ASK="n"
    printf '%s' "$ASK"
}

write_report() {
    {
        printf '# Rusty MCP manual report — M2b (one guided pass)\n\n'
        printf -- '- timestamp: %s\n' "$TS"
        printf -- '- uname: %s\n' "$(uname -a 2>/dev/null || echo unknown)"
        printf -- '- id: %s\n' "$(id 2>/dev/null || echo unknown)"
        printf -- '- token: never printed or included by this script\n'
        printf -- '- cleanup assertion: %s\n\n' "$CLEANUP_ASSERT"
        printf '| check | status | description | evidence |\n'
        printf '|---|---|---|---|\n'
        cat "$ROWS"
        printf '\n## Raw evidence\n%s\n' "$(cat "$RAW")"
        printf '\n## Summary\n\n'
        printf 'M1-16=%s M1-17=%s M1-18=%s M1-20=%s M1-21=%s M1-23=%s\n' \
            "$M116_STATUS" "$M117_STATUS" "$M18_STATUS" "$M120_STATUS" "$M121_STATUS" "$M123_STATUS"
        printf 'M2-29L=%s M2-31=%s M2-32=%s M2-33=%s M2-34=%s M2-35=%s M2-36=%s M2-37=%s cleanup=%s\n' \
            "$M229L_STATUS" "$M231_STATUS" "$M232_STATUS" "$M233_STATUS" "$M234_STATUS" \
            "$M235_STATUS" "$M236_STATUS" "$M237_STATUS" "$CLEANUP_ASSERT"
        if [ "$M116_STATUS" = "PASS" ] && [ "$M117_STATUS" = "PASS" ] && [ "$M118_STATUS" = "PASS" ] \
            && [ "$M120_STATUS" = "PASS" ] && [ "$M121_STATUS" = "PASS" ] && [ "$M123_STATUS" = "PASS" ] \
            && [ "$M229L_STATUS" = "PASS" ] && [ "$M231_STATUS" = "PASS" ] \
            && [ "$M232_STATUS" = "PASS" ] && [ "$M233_STATUS" = "PASS" ] \
            && [ "$M234_STATUS" = "PASS" ] && [ "$M235_STATUS" = "PASS" ] \
            && [ "$M236_STATUS" = "PASS" ] && [ "$M237_STATUS" = "PASS" ] \
            && [ "$CLEANUP_ASSERT" = "gone" ]; then
            printf '\nRESULT: PASS (all manual rows)\n'
        else
            printf '\nRESULT: FAIL (see rows)\n'
        fi
    } > "$REPORT"
}

if ! command -v python3 >/dev/null 2>&1 || ! command -v curl >/dev/null 2>&1; then
    echo "BLOCKED: curl and python3 are required (in Alpine: apk add curl python3)" >&2
    exit 2
fi
if [ ! -f "$TOKEN_FILE" ]; then
    echo "BLOCKED: token file missing: $TOKEN_FILE (run Settings → Copy setup command first)" >&2
    exit 2
fi

# --- probe helpers (M1-17 / M1-21 / M1-20) -----------------------------------------
probe() {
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
    if [ "$P_HTTP" = "401" ] && [ "$P_EXIT" = "0" ]; then P_STATE="answering"
    elif [ "$P_HTTP" = "000" ] && [ "$P_EXIT" = "7" ]; then P_STATE="refused"
    elif [ "$P_HTTP" = "000" ] && [ "$P_EXIT" = "28" ]; then P_STATE="timeout"
    else P_STATE="other"; fi
}
probe_line() { printf 'port=%s http=%s exit=%s state=%s' "$P_PORT" "$P_HTTP" "$P_EXIT" "$P_STATE"; }
wait_for_state() {
    W_PORT="$1"; W_EXPECT="$2"; W_TIMEOUT="${3:-60}"
    W_END=$(( $(date +%s) + W_TIMEOUT ))
    while :; do
        probe "$W_PORT"
        [ "$P_STATE" = "$W_EXPECT" ] && return 0
        [ "$(date +%s)" -ge "$W_END" ] && return 1
        sleep 1
    done
}
find_rusty_port() {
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
    return port if is_rusty(port) else None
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

cat > "$CLI" <<'PY'
import concurrent.futures, http.client, json, os, sys

TOKEN_FILE = os.environ["RUSTY_MCP_TOKEN_FILE"]
HOST = os.environ.get("RUSTY_MCP_HOST", "127.0.0.1")
PORT = int(os.environ.get("RUSTY_MCP_PORT", "8765"))
PATH = os.environ.get("RUSTY_MCP_PATH", "/mcp")
PREFIX = os.path.dirname(PATH)
if PREFIX == "/":
    PREFIX = ""

def token():
    return open(TOKEN_FILE, "rb").read().decode("utf-8")

def request(method, path, body=None, auth="token", token_value=None, session=None):
    headers = {"Content-Type": "application/json", "Accept": "application/json"}
    if auth == "token":
        headers["Authorization"] = "Bearer " + (token_value if token_value is not None else token())
    elif auth == "raw-basic":
        headers["Authorization"] = "Basic not-a-bearer"
    if session:
        headers["Mcp-Session-Id"] = session
    try:
        c = http.client.HTTPConnection(HOST, PORT, timeout=20)
        data = body.encode("utf-8") if isinstance(body, str) else body
        c.request(method, path, body=data, headers=headers)
        r = c.getresponse()
        raw = r.read()
        hdrs = {k.lower(): v for k, v in r.getheaders()}
        c.close()
        return r.status, raw.decode("utf-8", "replace"), hdrs
    except Exception as e:
        return None, repr(e), {}

class Client:
    def __init__(self):
        self.session = None
    def init(self):
        code, data, hdrs = request("POST", PATH, json.dumps({
            "jsonrpc": "2.0", "id": 1, "method": "initialize",
            "params": {"protocolVersion": "2025-11-25", "capabilities": {},
                       "clientInfo": {"name": "rusty-manual-m2b", "version": "0.1"}},
        }))
        if code != 200:
            return False, f"init-http={code}"
        sid = hdrs.get("mcp-session-id")
        if not sid:
            return False, "init-no-session"
        self.session = sid
        return True, "ok"
    def call(self, tool, args=None):
        ok, why = self.init()
        if not ok:
            return False, None, why
        for attempt in (0, 1):
            code, data, _ = request("POST", PATH, json.dumps({
                "jsonrpc": "2.0", "id": 2, "method": "tools/call",
                "params": {"name": tool, "arguments": args or {}},
            }), session=self.session)
            if code == 404 and attempt == 0:
                ok, why = self.init()
                if not ok:
                    return False, None, why
                continue
            break
        if code != 200:
            return False, None, f"http={code}"
        try:
            obj = json.loads(data)
        except Exception:
            return False, None, "bad-json"
        result = obj.get("result")
        if not isinstance(result, dict):
            err = obj.get("error") or {}
            return False, None, f"{err.get('code')}:{err.get('message')}"
        sc = result.get("structuredContent") or {}
        if result.get("isError"):
            err = sc.get("error") or {}
            return False, sc, f"{err.get('code')}:{err.get('message')}"
        return True, sc, None

def tool_out(cli, tool, args=None):
    ok, sc, err = cli.call(tool, args)
    if ok:
        print(json.dumps(sc, separators=(",", ":")))
        return 0
    code = (sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else None
    print(json.dumps({"error": code or err}, separators=(",", ":")))
    return 1

def parse_args(s):
    try:
        return json.loads(s)
    except Exception:
        return None

def main():
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    cli = Client()
    if cmd == "trigger_non2xx":
        r1 = request("POST", PREFIX + "/nope", "{}")
        r2 = request("GET", PATH, None)
        r3 = request("POST", PATH, "{}", auth="none")
        r4 = request("POST", PATH, "{}", token_value="wrong-token-manual-m2b")
        r5 = request("POST", PATH, "{}", auth="raw-basic")
        codes = [r1[0], r2[0], r3[0], r4[0], r5[0]]
        print(f"POST /nope={r1[0]} GET /mcp={r2[0]} missing={r3[0]} invalid={r4[0]} malformed={r5[0]}")
        return 0 if codes == [404, 405, 401, 401, 401] else 1
    if cmd == "projects":
        ok, sc, err = cli.call("list_projects")
        if not ok:
            print("ERROR " + str(err)); return 1
        for n in sorted(p.get("name", "") for p in sc.get("projects", [])):
            print(n)
        return 0
    if cmd == "exists":
        ok, sc, err = cli.call("list_projects")
        if not ok:
            print("error"); return 2
        names = {p.get("name", "") for p in sc.get("projects", [])}
        print("yes" if (sys.argv[2] if len(sys.argv) > 2 else "") in names else "no")
        return 0
    if cmd == "error_code":
        ok, sc, err = cli.call(sys.argv[2], parse_args(sys.argv[3]) if len(sys.argv) > 3 else {})
        if ok:
            print("ok"); return 0
        code = (sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else None
        print(code or str(err).split(":", 1)[0] or "error")
        return 0
    if cmd == "create":
        return tool_out(cli, "create_project", {"name": sys.argv[2], "template": "terminal"})
    if cmd == "delete_project":
        return tool_out(cli, "delete_project", {"name": sys.argv[2]})
    if cmd == "write":
        content = open(sys.argv[4], "r", encoding="utf-8").read()
        return tool_out(cli, "write_file", {"project": sys.argv[2], "path": sys.argv[3], "content": content})
    if cmd == "create_file":
        content = open(sys.argv[4], "r", encoding="utf-8").read()
        return tool_out(cli, "create_file", {"project": sys.argv[2], "path": sys.argv[3], "content": content})
    if cmd == "read":
        ok, sc, err = cli.call("read_file", {"project": sys.argv[2], "path": sys.argv[3]})
        if not ok:
            print("ERROR " + str((sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else err))
            return 1
        sys.stdout.write(sc.get("content", ""))
        return 0
    if cmd == "rename":
        return tool_out(cli, "rename_file", {"project": sys.argv[2], "from": sys.argv[3], "to": sys.argv[4]})
    if cmd == "delete_file":
        return tool_out(cli, "delete_file", {"project": sys.argv[2], "path": sys.argv[3]})
    if cmd == "tree":
        ok, sc, err = cli.call("file_tree", {"project": sys.argv[2], "offset": 0, "limit": 1000})
        if not ok:
            print("ERROR " + str((sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else err))
            return 1
        for p in sorted(e.get("path", "") for e in sc.get("entries", [])):
            print(p)
        return 0
    if cmd == "busy_query":
        proj = sys.argv[2] if len(sys.argv) > 2 else ""
        code, data, _ = request("POST", PREFIX + "/test/fixture", json.dumps(
            {"action": "busy_query", "project": proj}))
        if code != 200:
            print(f"error-http={code}"); return 1
        try:
            obj = json.loads(data)
            active = obj.get("active")
            print(active if active else "none")
            return 0
        except Exception:
            print("error-json"); return 1
    if cmd == "fixture_mode":
        code, data, _ = request("POST", PREFIX + "/test/fixture", json.dumps(
            {"action": "busy_query", "project": "__probe__"}))
        if code == 200:
            print("on"); return 0
        if code == 404:
            print("off"); return 0
        print(f"other-http={code}"); return 1
    if cmd == "two_clients":
        def one():
            c = Client()
            ok, sc, err = c.call("list_projects")
            return ok, c.session
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
            a, b = ex.submit(one), ex.submit(one)
            ra, rb = a.result(), b.result()
        ok = ra[0] and rb[0]
        print(f"client_a={'ok' if ra[0] else 'fail'} client_b={'ok' if rb[0] else 'fail'} distinct_sessions={ra[1] != rb[1]}")
        return 0 if ok else 1
    print("unknown-command")
    return 2

if __name__ == "__main__":
    sys.exit(main())
PY
export RUSTY_MCP_TOKEN_FILE="$TOKEN_FILE"

echo "Rusty MCP M2b guided pass (M1 carried + M2a manual + M2b UI)"
echo "Environment: $(uname -a 2>/dev/null || echo unknown)"
echo "uid=$(id -u 2>/dev/null || echo unknown)"
echo "This pass takes several minutes (including a 3-minute background poller)."
echo "Keep the Acode terminal running; switch to Rusty only for the TAP/LOOK prompts."

# ---------------------------------------------------------------------------------
# Initial server state + M1-17 toggle off/on
# ---------------------------------------------------------------------------------
echo
echo "TAP NOW: open Rusty → Settings → AI access (MCP) and make sure it is ON (port 8765)."
M17_INIT_OK=0
if wait_for_state "$URL_PORT" answering 60; then M17_INIT_OK=1; fi
M17_INIT=$(probe_line)
raw "M1-17 initial" "$M17_INIT"

echo "TAP NOW: tap Disable AI access (MCP) in Rusty Settings."
M17_OFF_OK=0
if wait_for_state "$URL_PORT" refused 60; then M17_OFF_OK=1; fi
M17_OFF=$(probe_line)
raw "M1-17 after Disable (expect refused)" "$M17_OFF"

echo "TAP NOW: tap Enable AI access (MCP) in Rusty Settings."
M17_ON_OK=0
if wait_for_state "$URL_PORT" answering 60; then M17_ON_OK=1; fi
M17_ON=$(probe_line)
raw "M1-17 after Enable (expect 401 on 8765)" "$M17_ON"
if [ "$M17_INIT_OK" = "1" ] && [ "$M17_OFF_OK" = "1" ] && [ "$M17_ON_OK" = "1" ]; then M117_STATUS="PASS"; fi
M117_SUMMARY="initial=[$M17_INIT] off=[$M17_OFF] on=[$M17_ON]"
record "M1-17" "$M117_STATUS" "toggle off closes port; toggle on returns to 8765 (401)" "$M117_SUMMARY"

# ---------------------------------------------------------------------------------
# M1-21 busy fixed port -> reselect; cross-check Settings port; return to 8765
# ---------------------------------------------------------------------------------
echo
echo "TAP NOW: tap Disable AI access (MCP) in Rusty Settings (needed before the busy-port test)."
M21_PRE_OK=0
if wait_for_state "$URL_PORT" refused 60; then M21_PRE_OK=1; fi
M21_PRE=$(probe_line)

M21_HOLDER_OK=0; M21_TIMEOUT_OK=0; M21_NEW_PORT=""; M21_USER_PORT=""; M21_MATCH="n/a"; M21_KILL_OK=0
M21_DISABLE_OK=0; M21_ENABLE_OK=0
if ! command -v python3 >/dev/null 2>&1; then
    M21_SUMMARY="python3-missing"
else
    python3 -c '# manual-m2b-holder
import socket, time
s = socket.socket()
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.bind(("127.0.0.1", 8765))
s.listen(128)
time.sleep(600)
' &
    HOLDER_PID=$!
    H_END=$(( $(date +%s) + 10 ))
    while :; do
        probe "$URL_PORT"
        if [ "$P_STATE" = "timeout" ]; then M21_TIMEOUT_OK=1; break; fi
        [ "$(date +%s)" -ge "$H_END" ] && break
        sleep 1
    done
    M21_HOLDER=$(probe_line)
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
        probe "$M21_NEW_PORT"
        M21_NEW_PROBE=$(probe_line)
        printf 'LOOK: Rusty Settings shows active port %s? Type the port shown (or press Enter to skip): ' "$M21_NEW_PORT"
        read -r M21_USER_PORT || M21_USER_PORT=""
        M21_USER_PORT=$(printf '%s' "$M21_USER_PORT" | tr -d ' \r\n')
        if [ "$M21_USER_PORT" = "$M21_NEW_PORT" ]; then M21_MATCH="yes"; else M21_MATCH="no"; fi
    fi
    kill "$HOLDER_PID" 2>/dev/null || true
    sleep 1
    kill -9 "$HOLDER_PID" 2>/dev/null || true
    wait "$HOLDER_PID" 2>/dev/null || true
    HOLDER_PID=""
    probe "$URL_PORT"
    M21_AFTER_KILL=$(probe_line)
    [ "$P_STATE" = "refused" ] && M21_KILL_OK=1

    echo "TAP NOW: tap Disable AI access (MCP) in Rusty Settings."
    if [ -n "$M21_NEW_PORT" ]; then
        D_END=$(( $(date +%s) + 60 ))
        while :; do
            probe "$M21_NEW_PORT"
            [ "$P_STATE" = "refused" ] && { M21_DISABLE_OK=1; break; }
            [ "$(date +%s)" -ge "$D_END" ] && break
            sleep 1
        done
    fi
    echo "TAP NOW: tap Enable AI access (MCP) in Rusty Settings."
    if wait_for_state "$URL_PORT" answering 60; then M21_ENABLE_OK=1; fi
    M21_ENABLE=$(probe_line)
    if [ "$M21_PRE_OK" = "1" ] && [ "$M21_HOLDER_OK" = "1" ] && [ -n "$M21_NEW_PORT" ] \
        && [ "$M21_NEW_PORT" != "$URL_PORT" ] && [ "$M21_MATCH" = "yes" ] \
        && [ "$M21_KILL_OK" = "1" ] && [ "$M21_DISABLE_OK" = "1" ] && [ "$M21_ENABLE_OK" = "1" ]; then
        M121_STATUS="PASS"
    fi
    M21_SUMMARY="holder=[$M21_HOLDER] new_port=$M21_NEW_PORT typed=$M21_USER_PORT match=$M21_MATCH after_kill=[$M21_AFTER_KILL] disable_ok=$M21_DISABLE_OK enable=[$M21_ENABLE]"
fi
record "M1-21" "$M121_STATUS" "busy 8765 -> reselect; Settings port cross-check; returns to 8765" "$M21_SUMMARY"

# ---------------------------------------------------------------------------------
# M1-20 swipe away -> observe -> relaunch
# ---------------------------------------------------------------------------------
echo
echo "TAP NOW: swipe Rusty away from recents now (do not reopen yet)."
SWIPE_OUTCOME="unknown"; SWIPE_SAW_401=0; SWIPE_SAW_7=0
SWIPE_END=$(( $(date +%s) + 15 ))
while :; do
    probe "$URL_PORT"
    case "$P_STATE" in
        answering) SWIPE_SAW_401=$((SWIPE_SAW_401 + 1)) ;;
        refused) SWIPE_SAW_7=$((SWIPE_SAW_7 + 1)) ;;
    esac
    if [ "$P_STATE" = "refused" ]; then SWIPE_OUTCOME="stopped"; break; fi
    [ "$(date +%s)" -ge "$SWIPE_END" ] && break
    sleep 1
done
if [ "$SWIPE_OUTCOME" = "unknown" ] && [ "$SWIPE_SAW_401" -gt 0 ]; then SWIPE_OUTCOME="survived"; fi
echo "TAP NOW: open Rusty again from the launcher/recents."
M20_RELAUNCH_OK=0
if wait_for_state "$URL_PORT" answering 45; then M20_RELAUNCH_OK=1; fi
M20_AFTER=$(probe_line)
if [ "$SWIPE_OUTCOME" != "unknown" ] && [ "$M20_RELAUNCH_OK" = "1" ]; then M120_STATUS="PASS"; fi
M120_SUMMARY="swipe_outcome=$SWIPE_OUTCOME saw_401=$SWIPE_SAW_401 saw_refused=$SWIPE_SAW_7 relaunch=[$M20_AFTER]"
raw "M1-20 swipe/relaunch" "$M120_SUMMARY"
record "M1-20" "$M120_STATUS" "swipe away behavior documented; relaunch restores reachability" "$M120_SUMMARY"

# ---------------------------------------------------------------------------------
# M1-23 two clients concurrently
# ---------------------------------------------------------------------------------
M23_OUT=$(python3 "$CLI" two_clients 2>/dev/null || true)
if printf '%s' "$M23_OUT" | grep -q "client_a=ok client_b=ok"; then M123_STATUS="PASS"; fi
M123_SUMMARY="${M23_OUT:-failed}"
record "M1-23" "$M123_STATUS" "two clients concurrently call list_projects" "$M123_SUMMARY"

# ---------------------------------------------------------------------------------
# M2-37 (project list part): AI create/delete updates Home without reopening
# ---------------------------------------------------------------------------------
SUFFIX=$(date +%s 2>/dev/null || echo $$)
LIST_PROJECT="mcp_test_list_$SUFFIX"
PROJECT="mcp_test_ui_$SUFFIX"
BUSY_PROJECT="mcp_test_busy_$SUFFIX"
echo
echo "TAP NOW: open Rusty to the Home project list. Script will create then delete a temporary"
echo "         project in 5 seconds; watch it appear and disappear without reopening Home."
sleep 5
python3 "$CLI" create "$LIST_PROJECT" > "$TMP/list_create.out" 2>&1 || true
sleep 4
python3 "$CLI" delete_project "$LIST_PROJECT" > "$TMP/list_delete.out" 2>&1 || true
LIST_GONE=$(python3 "$CLI" exists "$LIST_PROJECT" 2>/dev/null || echo error)
sleep 2
M37_LIST_CONFIRM=$(ask_yn "Did the temporary project appear and then disappear in the Home list without reopening it?")
raw "M2-37 project list create/delete" "create=$(cat "$TMP/list_create.out" 2>/dev/null) delete=$(cat "$TMP/list_delete.out" 2>/dev/null) gone=$LIST_GONE confirm=$M37_LIST_CONFIRM"
[ "$LIST_GONE" = "no" ] && LIST_PROJECT=""

# Prepare UI project and open it
printf 'fn main() {\n    println!("DISK_VERSION");\n}\n' > "$TMP/main_disk.rs"
python3 "$CLI" create "$PROJECT" > "$TMP/ui_create.out" 2>&1 || true
python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main_disk.rs" > "$TMP/ui_write.out" 2>&1 || true

# Start M1-18 background poller while user uses Rusty in the foreground for the UI checks.
cat > "$TMP/poller.py" <<'PY'
import sys, time, json, http.client
token_file, log_file, duration = sys.argv[1], sys.argv[2], float(sys.argv[3])
token = open(token_file, "r", encoding="utf-8").read()
def log(line):
    with open(log_file, "a", encoding="utf-8") as f:
        f.write(line + "\n")
def post(body, session=None):
    headers = {"Content-Type": "application/json", "Accept": "application/json",
               "Authorization": "Bearer " + token}
    if session:
        headers["Mcp-Session-Id"] = session
    conn = http.client.HTTPConnection("127.0.0.1", 8765, timeout=5)
    conn.request("POST", "/mcp", body=json.dumps(body).encode("utf-8"), headers=headers)
    resp = conn.getresponse()
    data = resp.read(200000).decode("utf-8", "replace")
    hdrs = {k.lower(): v for k, v in resp.getheaders()}
    conn.close()
    return resp.status, data, hdrs
def do_init():
    try:
        code, data, hdr = post({"jsonrpc": "2.0", "id": 1, "method": "initialize",
            "params": {"protocolVersion": "2025-11-25", "capabilities": {},
                       "clientInfo": {"name": "rusty-m2b-18-poller", "version": "0.1"}}})
        sid = hdr.get("mcp-session-id")
        ok = code == 200 and bool(sid)
        log(f"INIT {time.monotonic():.3f} {code} session={'yes' if ok else 'no'}")
        return sid if ok else None
    except Exception as e:
        log(f"INIT {time.monotonic():.3f} 0 session=no error={type(e).__name__}")
        return None
start = time.monotonic()
log(f"START {start:.3f}")
session = do_init()
call_body = {"jsonrpc": "2.0", "id": 2, "method": "tools/call",
             "params": {"name": "list_projects", "arguments": {}}}
next_t = start
while True:
    now = time.monotonic()
    if now - start >= duration:
        break
    ts = time.monotonic()
    try:
        if not session:
            session = do_init()
        if not session:
            log(f"CALL {ts:.3f} 0 fail no-session")
        else:
            code, data, hdr = post(call_body, session)
            ok = False
            try:
                obj = json.loads(data)
                result = obj.get("result", {})
                sc = result.get("structuredContent", {})
                ok = code == 200 and isinstance(sc.get("projects"), list) and not result.get("isError", False)
            except Exception:
                ok = False
            log(f"CALL {ts:.3f} {code} {'ok' if ok else 'fail'}")
            if code == 404:
                session = None
    except Exception as e:
        log(f"CALL {ts:.3f} 0 fail {type(e).__name__}")
    next_t += 2.0
    delay = next_t - time.monotonic()
    if delay > 0:
        time.sleep(delay)
PY
M18_SECONDS="${RUSTY_MCP_M18_SECONDS:-180}"
M18_LOG="$TMP/m18.log"
: > "$M18_LOG"
python3 "$TMP/poller.py" "$TOKEN_FILE" "$M18_LOG" "$M18_SECONDS" >/dev/null 2>&1 &
POLLER_PID=$!

echo
echo "TAP NOW: in Rusty open project $PROJECT (editor)."
echo "         The script is polling list_projects every 2 s in the background (M1-18)."
sleep 8

# ---------------------------------------------------------------------------------
# M2-32 clean reload + on-resume reload
# ---------------------------------------------------------------------------------
printf 'fn main() {\n    println!("RELOAD_1");\n}\n' > "$TMP/main_reload1.rs"
echo
echo "LOOK NOW: editor shows DISK_VERSION. In 6 seconds the script changes it to RELOAD_1;"
echo "          the editor should update without any tap (~500 ms watcher)."
sleep 6
python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main_reload1.rs" > "$TMP/reload1.out" 2>&1 || true
sleep 2
M32_A=$(ask_yn "Did the editor reload to RELOAD_1 without any tap (clean buffer)?")
raw "M2-32 clean reload" "write=$(cat "$TMP/reload1.out" 2>/dev/null) confirm=$M32_A"

printf 'fn main() {\n    println!("RELOAD_2");\n}\n' > "$TMP/main_reload2.rs"
echo
echo "TAP NOW: leave Rusty (tap Home or switch app). While Rusty is backgrounded the script"
echo "         writes RELOAD_2; then reopen Rusty to the editor — it must reload immediately on resume."
sleep 5
python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main_reload2.rs" > "$TMP/reload2.out" 2>&1 || true
sleep 2
echo "TAP NOW: reopen Rusty to the editor and look for RELOAD_2."
sleep 7
M32_B=$(ask_yn "After returning to Rusty, did the editor immediately show RELOAD_2 (on-resume check)?")
raw "M2-32 on-resume reload" "write=$(cat "$TMP/reload2.out" 2>/dev/null) confirm=$M32_B"
if [ "$M32_A" = "y" ] && [ "$M32_B" = "y" ]; then M232_STATUS="PASS"; fi
M232_SUMMARY="clean_reload=$M32_A on_resume=$M32_B"
record "M2-32" "$M232_STATUS" "editor reloads on AI edit (~500 ms) and on resume" "$M232_SUMMARY"

# ---------------------------------------------------------------------------------
# M2-33 dirty buffer AI wins + inline notice + Restore my version
# ---------------------------------------------------------------------------------
printf 'fn main() {\n    println!("AI_DIRTY_VERSION");\n}\n' > "$TMP/main_ai_dirty.rs"
echo
echo "TAP NOW: in the Rusty editor tap a snippet button (e.g. \"fn \") to make the buffer dirty"
echo "         (the unsaved marker should appear). In 8 seconds the script writes AI_DIRTY_VERSION."
sleep 8
python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main_ai_dirty.rs" > "$TMP/dirty.out" 2>&1 || true
sleep 2
M33_A=$(ask_yn "Did the buffer switch to AI_DIRTY_VERSION, show the inline notice about unsaved edits discarded, and show Restore my version (no dialog/focus change)?")
raw "M2-33 dirty reload" "write=$(cat "$TMP/dirty.out" 2>/dev/null) confirm=$M33_A"

echo
echo "TAP NOW: tap \"Restore my version\" in the inline notice. Your discarded text should come back"
echo "         as unsaved (marker visible) and the disk file must still be AI_DIRTY_VERSION."
sleep 8
DISK_AFTER_RESTORE=$(python3 "$CLI" read "$PROJECT" "src/main.rs" 2>/dev/null || echo error)
M33_B=$(ask_yn "Did your version return unsaved, while the disk still held AI_DIRTY_VERSION?")
raw "M2-33 restore" "disk_after_restore=$(printf '%s' "$DISK_AFTER_RESTORE" | tr '\n' ' ' | cut -c1-120) confirm=$M33_B"
if [ "$M33_A" = "y" ] && [ "$M33_B" = "y" ] && printf '%s' "$DISK_AFTER_RESTORE" | grep -q "AI_DIRTY_VERSION"; then
    M233_STATUS="PASS"
fi
M233_SUMMARY="notice_and_restore_button=$M33_A restored_unsaved=$M33_B disk_still_ai=$(printf '%s' "$DISK_AFTER_RESTORE" | grep -q 'AI_DIRTY_VERSION' && echo yes || echo no)"
record "M2-33" "$M233_STATUS" "dirty-buffer AI-wins reload + inline notice + Restore my version" "$M233_SUMMARY"

# ---------------------------------------------------------------------------------
# M2-34 Save/Run split: Run never saves, builds from disk; unsaved marker
# ---------------------------------------------------------------------------------
printf 'fn main() {\n    println!("DISK_RUN_VERSION");\n}\n' > "$TMP/main_run.rs"
echo
echo "TAP NOW: the script now writes DISK_RUN_VERSION to disk; the editor should reload it clean."
python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main_run.rs" > "$TMP/run_reset.out" 2>&1 || true
sleep 5
echo "TAP NOW: in the editor tap a snippet button (e.g. \"fn \") to make the buffer dirty;"
echo "         confirm the unsaved marker appears, then tap RUN (not Save) and wait for Status: Finished."
sleep 15
DISK_AFTER_RUN=$(python3 "$CLI" read "$PROJECT" "src/main.rs" 2>/dev/null || echo error)
M34_A=$(ask_yn "Did Run build/run the saved disk version (output DISK_RUN_VERSION), keep the unsaved marker visible, and NOT include the unsaved snippet text?")
raw "M2-34 Run" "disk_after_run=$(printf '%s' "$DISK_AFTER_RUN" | tr '\n' ' ' | cut -c1-120) confirm=$M34_A"

echo
echo "TAP NOW: tap Save. The unsaved marker should clear and no new build/run should start."
sleep 8
DISK_AFTER_SAVE=$(python3 "$CLI" read "$PROJECT" "src/main.rs" 2>/dev/null || echo error)
SAVE_CHANGED=0
if [ "$DISK_AFTER_SAVE" != "$DISK_AFTER_RUN" ]; then SAVE_CHANGED=1; fi
M34_B=$(ask_yn "Did Save write the buffer, clear the marker, and not start a build/run?")
raw "M2-34 Save" "save_changed_disk=$SAVE_CHANGED confirm=$M34_B"
if [ "$M34_A" = "y" ] && [ "$M34_B" = "y" ] && printf '%s' "$DISK_AFTER_RUN" | grep -q "DISK_RUN_VERSION" && [ "$SAVE_CHANGED" = "1" ]; then
    M234_STATUS="PASS"
fi
M234_SUMMARY="run_used_disk_and_kept_marker=$M34_A run_disk_unchanged=$(printf '%s' "$DISK_AFTER_RUN" | grep -q 'DISK_RUN_VERSION' && echo yes || echo no) save_wrote_buffer=$SAVE_CHANGED save_no_run=$M34_B"
record "M2-34" "$M234_STATUS" "Save/Run split: Run never saves/builds disk; unsaved marker; Save writes buffer only" "$M234_SUMMARY"

# Restore a clean main.rs for the remaining UI checks.
printf 'fn main() {\n    println!("CLEAN_AGAIN");\n}\n' > "$TMP/main_clean.rs"
python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main_clean.rs" > /dev/null 2>&1 || true
sleep 4

# ---------------------------------------------------------------------------------
# M2-35 AI active indicator (top bar, non-blocking)
# ---------------------------------------------------------------------------------
echo
echo "LOOK NOW: in Rusty's top bar, watch for the \"● AI active\" chip while the script calls"
echo "          MCP tools every second for 8 seconds. It must not block or change focus."
sleep 4
for i in 1 2 3 4 5 6 7 8; do
    python3 "$CLI" projects >/dev/null 2>&1 || true
    sleep 1
done
sleep 2
M35_A=$(ask_yn "Did the AI active chip appear in the top bar and stay non-blocking (no overlay/focus change)?")
M35_B=$(ask_yn "Does the chip stay visible briefly after the last call and fade on its own (60 s tail)?")
raw "M2-35 indicator" "visible_nonblocking=$M35_A tail=$M35_B"
if [ "$M35_A" = "y" ] && [ "$M35_B" = "y" ]; then M235_STATUS="PASS"; fi
M235_SUMMARY="visible_nonblocking=$M35_A tail_behavior=$M35_B"
record "M2-35" "$M235_STATUS" "AI active indicator (60 s session tail + active call), non-blocking" "$M235_SUMMARY"

# ---------------------------------------------------------------------------------
# M2-36/M2-37: no takeover; dropdown updates; open-file rename/delete notices
# ---------------------------------------------------------------------------------
printf 'fn ai_new() {}\n' > "$TMP/ai_new.rs"
echo
echo "LOOK NOW: script creates src/ai_new.rs, then after 5 s renames it to src/ai_renamed.rs."
echo "          Tap the file dropdown while watching: ai_new.rs should appear, then be replaced by ai_renamed.rs."
sleep 4
python3 "$CLI" create_file "$PROJECT" "src/ai_new.rs" "$TMP/ai_new.rs" > "$TMP/ai_new.out" 2>&1 || true
sleep 4
python3 "$CLI" rename "$PROJECT" "src/ai_new.rs" "src/ai_renamed.rs" > "$TMP/ai_rename.out" 2>&1 || true
sleep 4
M37_A=$(ask_yn "Did the file dropdown show src/ai_new.rs and then update to src/ai_renamed.rs without reopening the editor?")
raw "M2-37 dropdown create/rename" "create=$(cat "$TMP/ai_new.out" 2>/dev/null) rename=$(cat "$TMP/ai_rename.out" 2>/dev/null) confirm=$M37_A"

echo
echo "TAP NOW: select src/ai_renamed.rs in the file dropdown so it is the open file."
echo "         In 8 seconds the script renames it to src/ai_moved.rs; watch the inline notice"
echo "         (file removed from disk, Save disabled, editor stays open, list updates)."
sleep 8
python3 "$CLI" rename "$PROJECT" "src/ai_renamed.rs" "src/ai_moved.rs" > "$TMP/ai_rename_open.out" 2>&1 || true
sleep 3
M37_B=$(ask_yn "Did the open file show the removed-from-disk notice, disable Save, stay open, and update the dropdown to src/ai_moved.rs?")
raw "M2-37 open-file rename" "rename=$(cat "$TMP/ai_rename_open.out" 2>/dev/null) confirm=$M37_B"

echo
echo "TAP NOW: select src/ai_moved.rs in the file dropdown so it loads. In 8 seconds the script"
echo "         deletes it; watch the inline notice and list update."
sleep 8
python3 "$CLI" delete_file "$PROJECT" "src/ai_moved.rs" > "$TMP/ai_delete_open.out" 2>&1 || true
sleep 3
M37_C=$(ask_yn "Did deleting the open file show the notice, disable Save, keep the editor open without crash, and update the dropdown?")
raw "M2-37 open-file delete" "delete=$(cat "$TMP/ai_delete_open.out" 2>/dev/null) confirm=$M37_C"

M36_A=$(ask_yn "During all AI create/edit/rename/delete operations above, was there NO dialog, navigation change, keyboard/focus jump, or screen takeover?")
raw "M2-36 no takeover" "confirm=$M36_A"
if [ "$M36_A" = "y" ]; then M236_STATUS="PASS"; fi
M236_SUMMARY="no_dialog_navigation_focus_keyboard_takeover=$M36_A"
record "M2-36" "$M236_STATUS" "no focus/keyboard/screen takeover while AI creates/edits/renames/deletes" "$M236_SUMMARY"

if [ "$M37_A" = "y" ] && [ "$M37_B" = "y" ] && [ "$M37_C" = "y" ]; then M237_STATUS="PASS"; fi
M237_SUMMARY="project_list=$M37_LIST_CONFIRM dropdown_create_rename=$M37_A open_rename_notice=$M37_B open_delete_notice=$M37_C"
record "M2-37" "$M237_STATUS" "project tree/dropdown updates + open-file delete/rename notices" "$M237_SUMMARY"

# ---------------------------------------------------------------------------------
# M1-16 + M2-31: status screen last call/error + non-2xx/auth + Copy report paste
# ---------------------------------------------------------------------------------
echo
echo "Preparing recent calls/errors/non-2xx/auth entries for the status screen..."
python3 "$CLI" projects >/dev/null 2>&1 || true
python3 "$CLI" error_code read_file "{\"project\":\"$PROJECT\",\"path\":\"src/missing.rs\"}" >/dev/null 2>&1 || true
TRIGGER_SUMMARY=$(python3 "$CLI" trigger_non2xx 2>/dev/null || true)
raw "M1-16/M2-31 triggered" "non2xx=[${TRIGGER_SUMMARY:-failed}] last_error=read_file_missing"
echo
echo "TAP NOW: in Rusty open Settings → MCP status / report. Check: last call and last error"
echo "         show recent entries; non-2xx rows show POST /nope 404, GET /mcp 405, POST /mcp 401;"
echo "         auth shows missing/invalid/malformed counts + timestamps. Tap Copy report, return"
echo "         here, paste the copied report, then type a line containing only END."
PASTE="$TMP/status.paste"
: > "$PASTE"
while IFS= read -r P_LINE; do
    P_LINE=$(printf '%s' "$P_LINE" | tr -d '\r')
    if [ "$P_LINE" = "END" ]; then break; fi
    printf '%s\n' "$P_LINE" >> "$PASTE"
done
PASTE_LINES=$(wc -l < "$PASTE" 2>/dev/null | tr -d ' ')
PASTE_LINES=${PASTE_LINES:-0}
raw "M1-16/M2-31 paste" "lines=$PASTE_LINES (content intentionally not copied to this report)"

M16_CHECK_OK=0; M31_CHECK_OK=0
if python3 - "$PASTE" "$TOKEN_FILE" > "$TMP/status.check" <<'PY'
import sys, re
paste_path, token_path = sys.argv[1], sys.argv[2]
text = open(paste_path, "r", encoding="utf-8", errors="replace").read()
tok_raw = open(token_path, "rb").read()
tok_str = tok_raw.decode("utf-8", "replace")
token_occurrences = text.count(tok_str) if tok_str else -1
token_file_occurrences = text.encode("utf-8", "replace").count(tok_raw) if tok_raw else -1
def found(p): return re.search(p, text) is not None
def section(name): return found(r"(?m)^" + name + r":\s*\S+")
m = re.search(r"(?m)^tool calls:\s*(\d+)", text)
tool_calls = int(m.group(1)) if m else -1
m16 = {
    "app_version": section("app"),
    "server_state": section("server"),
    "port": section("port"),
    "last_error": found(r"(?m)^last error:\s*(?!none\b)\S+"),
    "sessions": section("sessions"),
    "tool_calls": tool_calls > 0,
}
m31 = {
    "auth_missing": found(r"(?m)^auth:.*missing=[1-9]\d*.*last=\d"),
    "auth_invalid": found(r"(?m)^auth:.*invalid=[1-9]\d*.*last=\d"),
    "auth_malformed": found(r"(?m)^auth:.*malformed=[1-9]\d*.*last=\d"),
    "non2xx_post_nope_404": found(r"(?m)^\s*-\s+\d+\s+POST\s+/nope\s+status=404\b"),
    "non2xx_get_mcp_405": found(r"(?m)^\s*-\s+\d+\s+GET\s+/mcp\s+status=405\b"),
    "non2xx_post_mcp_401": found(r"(?m)^\s*-\s+\d+\s+POST\s+/mcp\s+status=401\b"),
    "non2xx_section": found(r"(?m)^non-2xx responses:\s*\d+"),
}
miss16 = [k for k, v in m16.items() if not v]
miss31 = [k for k, v in m31.items() if not v]
tokens_ok = token_occurrences == 0 and token_file_occurrences == 0
print(
    f"m1_16_ok={'yes' if not miss16 else 'no'} missing16={','.join(miss16) or 'none'} "
    f"tool_calls={tool_calls} "
    f"m2_31_ok={'yes' if not miss31 else 'no'} missing31={','.join(miss31) or 'none'} "
    f"token_occurrences={token_occurrences} token_file_content_occurrences={token_file_occurrences}"
)
sys.exit(0 if (not miss16 and not miss31 and tokens_ok) else 1)
PY
then
    M16_CHECK_OK=1; M31_CHECK_OK=1
fi
STATUS_CHECK=$(tr '\n' ' ' < "$TMP/status.check")
raw "M1-16/M2-31 report verification" "$STATUS_CHECK"
M16_ANSWER=$(ask_yn "Do the last call, last error, non-2xx rows, and auth counts on the status screen look correct?")
if [ "$M16_CHECK_OK" = "1" ] && [ "$M16_ANSWER" = "y" ]; then
    M116_STATUS="PASS"; M231_STATUS="PASS"
fi
M116_SUMMARY="paste_lines=$PASTE_LINES $STATUS_CHECK user_confirm=$M16_ANSWER"
M231_SUMMARY="triggered=[${TRIGGER_SUMMARY:-failed}] $STATUS_CHECK user_confirm=$M16_ANSWER"
record "M1-16" "$M116_STATUS" "status screen last call/error + Copy report sections and token redaction" "$M116_SUMMARY"
record "M2-31" "$M231_STATUS" "status screen non-2xx method/path + auth counts; Copy report redacts token" "$M231_SUMMARY"

# ---------------------------------------------------------------------------------
# M2-29L live busy on the final APK (requires MCP test mode for busy polling only)
# ---------------------------------------------------------------------------------
echo
echo "TAP NOW: in Rusty Settings turn ON \"MCP test mode\" (needed only to poll busy state)."
echo "         Script is waiting for /test/fixture to answer 200..."
FM_END=$(( $(date +%s) + 60 ))
FM_STATE="off"
while [ "$(date +%s)" -lt "$FM_END" ]; do
    FM_STATE=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other)
    [ "$FM_STATE" = "on" ] && break
    sleep 1
done
if [ "$FM_STATE" = "on" ]; then
    printf 'fn main() {\n    loop {\n        std::thread::sleep(std::time::Duration::from_millis(500));\n    }\n}\n' > "$TMP/busy_main.rs"
    python3 "$CLI" create "$BUSY_PROJECT" > "$TMP/busy_create.out" 2>&1 || true
    python3 "$CLI" write "$BUSY_PROJECT" "src/main.rs" "$TMP/busy_main.rs" > /dev/null 2>&1 || true
    python3 "$CLI" create_file "$BUSY_PROJECT" "src/live.rs" "$TMP/busy_main.rs" > /dev/null 2>&1 || true
    python3 "$CLI" tree "$BUSY_PROJECT" > "$TMP/busy_tree.before" 2>&1 || true
    python3 "$CLI" projects > "$TMP/busy_projects.before" 2>&1 || true
    echo
    echo "TAP NOW: in Rusty open project $BUSY_PROJECT and tap RUN once (wait until it is running;"
    echo "         the program loops forever). Do NOT tap Stop yet. Script polls busy state..."
    WAIT_S="${RUSTY_MCP_M2B_BUSY_WAIT:-600}"
    B_END=$(( $(date +%s) + WAIT_S ))
    BUSY_KIND="none"
    while [ "$(date +%s)" -lt "$B_END" ]; do
        BUSY_KIND=$(python3 "$CLI" busy_query "$BUSY_PROJECT" 2>/dev/null || echo error)
        case "$BUSY_KIND" in
            build|terminal|graphics) break ;;
            *) BUSY_KIND="none"; sleep 1 ;;
        esac
    done
    if [ "$BUSY_KIND" != "none" ]; then
        DEL_PROJ=$(python3 "$CLI" error_code delete_project "{\"name\":\"$BUSY_PROJECT\"}" 2>/dev/null || echo error)
        REN_FILE=$(python3 "$CLI" error_code rename_file "{\"project\":\"$BUSY_PROJECT\",\"from\":\"src/live.rs\",\"to\":\"src/live2.rs\"}" 2>/dev/null || echo error)
        DEL_FILE=$(python3 "$CLI" error_code delete_file "{\"project\":\"$BUSY_PROJECT\",\"path\":\"src/live.rs\"}" 2>/dev/null || echo error)
        python3 "$CLI" tree "$BUSY_PROJECT" > "$TMP/busy_tree.busy" 2>&1 || true
        python3 "$CLI" projects > "$TMP/busy_projects.busy" 2>&1 || true
        tree_same="no"; cmp -s "$TMP/busy_tree.before" "$TMP/busy_tree.busy" && tree_same="yes"
        list_same="no"; cmp -s "$TMP/busy_projects.before" "$TMP/busy_projects.busy" && list_same="yes"
        echo
        echo "TAP NOW: in Rusty tap STOP to stop the running program."
        IDLE_OK=0
        I_END=$(( $(date +%s) + 180 ))
        while [ "$(date +%s)" -lt "$I_END" ]; do
            CUR=$(python3 "$CLI" busy_query "$BUSY_PROJECT" 2>/dev/null || echo error)
            if [ "$CUR" = "none" ]; then IDLE_OK=1; break; fi
            sleep 1
        done
        DEL_AFTER="not-run"; ABSENT_AFTER="no"
        if [ "$IDLE_OK" = "1" ]; then
            DEL_AFTER=$(python3 "$CLI" error_code delete_project "{\"name\":\"$BUSY_PROJECT\"}" 2>/dev/null || echo error)
            EX_AFTER=$(python3 "$CLI" exists "$BUSY_PROJECT" 2>/dev/null || echo error)
            [ "$EX_AFTER" = "no" ] && ABSENT_AFTER="yes"
        fi
        if [ "$DEL_PROJ" = "project_busy" ] && [ "$REN_FILE" = "project_busy" ] \
            && [ "$DEL_FILE" = "project_busy" ] && [ "$tree_same" = "yes" ] && [ "$list_same" = "yes" ] \
            && [ "$IDLE_OK" = "1" ] && [ "$DEL_AFTER" = "ok" ] && [ "$ABSENT_AFTER" = "yes" ]; then
            M229L_STATUS="PASS"
        fi
        M229L_SUMMARY="project=$BUSY_PROJECT busy_kind=$BUSY_KIND delete_project=$DEL_PROJ rename_file=$REN_FILE delete_file=$DEL_FILE tree_same=$tree_same list_same=$list_same idle=$IDLE_OK idle_delete=$DEL_AFTER absent_after=$ABSENT_AFTER"
        [ "$ABSENT_AFTER" = "yes" ] && BUSY_PROJECT=""
    else
        M229L_SUMMARY="project=$BUSY_PROJECT busy-not-observed-within=${WAIT_S}s"
    fi
else
    M229L_SUMMARY="fixture_mode=$FM_STATE (test mode not enabled)"
fi
echo
echo "TAP NOW: in Rusty Settings turn OFF \"MCP test mode\" (leave AI access ON)."
FM_END=$(( $(date +%s) + 60 ))
FM_OFF="no"
while [ "$(date +%s)" -lt "$FM_END" ]; do
    FM_STATE=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other)
    if [ "$FM_STATE" = "off" ]; then FM_OFF="yes"; break; fi
    sleep 1
done
M229L_SUMMARY="$M229L_SUMMARY test_mode_off=$FM_OFF"
record "M2-29L" "$M229L_STATUS" "live busy: delete/rename project_busy with no change; idle delete succeeds; cleanup asserted" "$M229L_SUMMARY"

# ---------------------------------------------------------------------------------
# M1-18 poller result
# ---------------------------------------------------------------------------------
if [ -n "${POLLER_PID:-}" ]; then
    wait "$POLLER_PID"
    POLLER_RC=$?
    POLLER_PID=""
else
    POLLER_RC=0
fi
raw "M1-18 poller process" "duration_s=$M18_SECONDS exit_code=$POLLER_RC"
if python3 - "$M18_LOG" "$M18_SECONDS" "$POLLER_RC" > "$TMP/m18.summary" <<'PY'
import sys
log_path, duration_s, rc = sys.argv[1], float(sys.argv[2]), int(sys.argv[3])
lines = open(log_path, encoding="utf-8", errors="replace").read().splitlines()
start = None; init_ok = False; calls = []; failures = 0
for line in lines:
    p = line.split()
    if not p: continue
    if p[0] == "START" and len(p) >= 2:
        try: start = float(p[1])
        except ValueError: pass
    elif p[0] == "INIT":
        if "session=yes" in line: init_ok = True
    elif p[0] == "CALL" and len(p) >= 4:
        try: ts = float(p[1])
        except ValueError: continue
        ok = p[3] == "ok"
        calls.append(ts)
        if not ok: failures += 1
gaps = []
prev = start
for ts in calls:
    if prev is not None: gaps.append(max(0.0, ts - prev))
    prev = ts
max_gap = max(gaps) if gaps else 0.0
over10 = sum(1 for g in gaps if g > 10.0)
total = len(calls)
min_calls = max(1, int(duration_s / 2) - 5)
passed = rc == 0 and init_ok and total > 0 and total >= min_calls and failures == 0 and over10 == 0
print(f"total_calls={total} failures={failures} init_ok={'yes' if init_ok else 'no'} max_gap_s={max_gap:.2f} gaps_over_10s={over10} duration_s={duration_s:.0f} min_expected_calls={min_calls} poller_exit={rc} pass={'yes' if passed else 'no'}")
sys.exit(0 if passed else 1)
PY
then
    M18_STATUS="PASS"
fi
M18_SUMMARY=$(tr '\n' ' ' < "$TMP/m18.summary")
raw "M1-18 poller summary" "$M18_SUMMARY"
record "M1-18" "$M18_STATUS" "agent/OpenCode stays responsive while Rusty is foreground (2 s poller; no gap >10 s, no failure)" "$M18_SUMMARY"

# ---------------------------------------------------------------------------------
# Cleanup + report
# ---------------------------------------------------------------------------------
cleanup_project
if [ "$CLEANUP_ASSERT" != "gone" ]; then
    M237_STATUS="FAIL"
fi
record "M2-CLEANUP" "$([ "$CLEANUP_ASSERT" = "gone" ] && echo PASS || echo FAIL)" "throwaway projects cleaned up and asserted gone" "cleanup=$CLEANUP_ASSERT"
write_report
echo
echo "report=$REPORT"
echo "M1-16=$M116_STATUS M1-17=$M117_STATUS M1-18=$M18_STATUS M1-20=$M120_STATUS M1-21=$M121_STATUS M1-23=$M123_STATUS"
echo "M2-29L=$M229L_STATUS M2-31=$M231_STATUS M2-32=$M232_STATUS M2-33=$M233_STATUS M2-34=$M234_STATUS M2-35=$M235_STATUS M2-36=$M236_STATUS M2-37=$M237_STATUS cleanup=$CLEANUP_ASSERT"
if [ "$M116_STATUS" = "PASS" ] && [ "$M117_STATUS" = "PASS" ] && [ "$M18_STATUS" = "PASS" ] \
    && [ "$M120_STATUS" = "PASS" ] && [ "$M121_STATUS" = "PASS" ] && [ "$M123_STATUS" = "PASS" ] \
    && [ "$M229L_STATUS" = "PASS" ] && [ "$M231_STATUS" = "PASS" ] \
    && [ "$M232_STATUS" = "PASS" ] && [ "$M233_STATUS" = "PASS" ] \
    && [ "$M234_STATUS" = "PASS" ] && [ "$M235_STATUS" = "PASS" ] \
    && [ "$M236_STATUS" = "PASS" ] && [ "$M237_STATUS" = "PASS" ] \
    && [ "$CLEANUP_ASSERT" = "gone" ]; then
    exit 0
else
    exit 1
fi
