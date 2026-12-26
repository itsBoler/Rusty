#!/bin/sh
# Rusty MCP M2b.1 guided checks — ONE state-driven pass on the final APK.
# Re-verifies carried M1 manual rows (M1-16, M1-17, M1-18, M1-20, M1-21, M1-23),
# M2a manual rows (M2-29L live busy, M2-31 status screen), and M2b UI rows
# (M2-32..M2-37).
#
# M2b.1 redesign: no fixed 5/6/8 s user-action timers. While MCP test mode is ON the
# script reads the read-only UI state route /test/ui, shows the current step as a banner
# inside Rusty, waits until the user's tap/action is detected, then performs the AI write
# and verifies the resulting UI state automatically. y/n is asked only for what state
# cannot prove (chip/button actually visible, no focus/keyboard jump, status summary).
#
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
        # All throwaway projects were already deleted and asserted absent during the
        # pass (e.g. UI project before M2-29L, busy project after idle delete).
        CLEANUP_ASSERT="gone"
        return 0
    fi
    if [ ! -f "$CLI" ] || [ ! -f "$TOKEN_FILE" ]; then
        CLEANUP_ASSERT="not-run"
        return 0
    fi
    for name in "$LIST_PROJECT" "$PROJECT" "$BUSY_PROJECT"; do
        [ -n "$name" ] || continue
        EX=$(python3 "$CLI" exists "$name" 2>/dev/null || echo error)
        [ "$EX" = "no" ] && continue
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
raw() { printf '\n### %s\n```\n%s\n```\n' "$1" "$2" >> "$RAW"; }
ask_yn() {
    # Prompts must go to stderr: callers capture stdout with $(ask_yn ...), and a
    # prompt printed to stdout would be swallowed into the captured answer.
    printf '%s y/n: ' "$1" >&2
    ASK=""
    read -r ASK || ASK=""
    ASK=$(printf '%s' "$ASK" | tr -d ' \r\n' | tr 'YN' 'yn')
    [ -n "$ASK" ] || ASK="n"
    printf '%s' "$ASK"
}
banner() { python3 "$CLI" banner "$1" >/dev/null 2>&1 || true; }

write_report() {
    {
        printf '# Rusty MCP manual report — M2b.1 (state-driven pass)\n\n'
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
        if [ "$M116_STATUS" = "PASS" ] && [ "$M117_STATUS" = "PASS" ] && [ "$M18_STATUS" = "PASS" ] \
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
import concurrent.futures, http.client, json, os, sys, time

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

def ui_fetch():
    code, data, _ = request("POST", PREFIX + "/test/ui", "{}")
    if code != 200:
        return None, f"http={code}"
    try:
        return json.loads(data), None
    except Exception:
        return None, "bad-json"

def field(s, key):
    aliases = {"content": "editorContent", "project": "editorProject", "file": "editorFile"}
    k = aliases.get(key, key)
    if key == "homeHas":
        return None
    if key == "homeNot":
        return None
    if key == "fileHas":
        return None
    if key == "fileNot":
        return None
    return s.get(k)

def cond_ok(s, cond):
    if "!~" in cond:
        key, val = cond.split("!~", 1)
        return val not in str(field(s, key) or "")
    if "~" in cond:
        key, val = cond.split("~", 1)
        return val in str(field(s, key) or "")
    if "=" in cond:
        key, val = cond.split("=", 1)
        if key == "homeHas":
            return val in (s.get("homeProjects") or [])
        if key == "homeNot":
            return val not in (s.get("homeProjects") or [])
        if key == "fileHas":
            return val in (s.get("editorFiles") or [])
        if key == "fileNot":
            return val not in (s.get("editorFiles") or [])
        actual = field(s, key)
        if isinstance(actual, bool):
            return actual == (val.lower() == "true")
        if isinstance(actual, list):
            return ",".join(str(x) for x in actual) == val
        return str(actual) == val
    return False

def summary(s):
    if s is None:
        return "ui=unavailable"
    return (
        f"screen={s.get('screen')} project={s.get('editorProject')} file={s.get('editorFile')} "
        f"dirty={s.get('dirty')} saveEnabled={s.get('saveEnabled')} missing={s.get('fileMissing')} "
        f"notice={str(s.get('notice'))[:80]!r} restore={s.get('restoreButton')}/{s.get('restoreButtonShown')} "
        f"chip={s.get('chip')}/{s.get('chipShown')} resumed={s.get('appResumed')} "
        f"runStatus={str(s.get('runStatus'))[:40]!r} files={','.join(s.get('editorFiles') or [])}"
    )

def main():
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    cli = Client()
    if cmd == "ui_wait":
        timeout = float(sys.argv[2])
        conds = sys.argv[3:]
        end = time.monotonic() + timeout
        last = None; last_err = None
        while True:
            s, err = ui_fetch()
            last = s; last_err = err
            if s is not None and all(cond_ok(s, c) for c in conds):
                print("OK " + summary(s))
                return 0
            if time.monotonic() >= end:
                print("TIMEOUT " + summary(last) + (f" err={last_err}" if last_err else ""))
                return 1
            time.sleep(0.3)
    if cmd == "ui_get":
        s, err = ui_fetch()
        if s is None:
            print(f"error:{err}"); return 1
        key = sys.argv[2] if len(sys.argv) > 2 else ""
        val = field(s, key)
        if isinstance(val, list):
            print(",".join(str(x) for x in val))
        elif isinstance(val, bool):
            print("true" if val else "false")
        elif val is None:
            print("")
        else:
            print(str(val))
        return 0
    if cmd == "banner":
        text = sys.argv[2] if len(sys.argv) > 2 else ""
        code, data, _ = request("POST", PREFIX + "/test/fixture", json.dumps({"action": "set_banner", "text": text}))
        return 0 if code == 200 else 1
    if cmd == "wait_disk_equals_content":
        project, path, timeout = sys.argv[2], sys.argv[3], float(sys.argv[4])
        end = time.monotonic() + timeout
        while True:
            s, _ = ui_fetch()
            ok, sc, _ = cli.call("read_file", {"project": project, "path": path})
            if s is not None and ok and sc.get("content") == s.get("editorContent"):
                print("OK disk_matches_editor=true")
                return 0
            if time.monotonic() >= end:
                print("TIMEOUT disk_matches_editor=false")
                return 1
            time.sleep(0.3)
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

echo "Rusty MCP M2b.1 state-driven guided pass"
echo "Environment: $(uname -a 2>/dev/null || echo unknown)"
echo "uid=$(id -u 2>/dev/null || echo unknown)"
echo "The script waits for your taps via the UI-state route; follow the TEST MODE banner in Rusty."
echo "Keep the Acode terminal running in the background."

# ---------------------------------------------------------------------------------
# Initial server state + M1-17 toggle off/on
# ---------------------------------------------------------------------------------
echo
echo "TAP NOW: open Rusty → Settings → AI access (MCP) and make sure it is ON (port 8765)."
M17_INIT_OK=0
if wait_for_state "$URL_PORT" answering 60; then M17_INIT_OK=1; fi
M17_INIT=$(probe_line)
echo "TAP NOW: tap Disable AI access (MCP) in Rusty Settings."
M17_OFF_OK=0
if wait_for_state "$URL_PORT" refused 60; then M17_OFF_OK=1; fi
M17_OFF=$(probe_line)
echo "TAP NOW: tap Enable AI access (MCP) in Rusty Settings."
M17_ON_OK=0
if wait_for_state "$URL_PORT" answering 60; then M17_ON_OK=1; fi
M17_ON=$(probe_line)
if [ "$M17_INIT_OK" = "1" ] && [ "$M17_OFF_OK" = "1" ] && [ "$M17_ON_OK" = "1" ]; then M117_STATUS="PASS"; fi
M117_SUMMARY="initial=[$M17_INIT] off=[$M17_OFF] on=[$M17_ON]"
raw "M1-17" "$M117_SUMMARY"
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
    [ "$M21_TIMEOUT_OK" = "1" ] && M21_HOLDER_OK=1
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
raw "M1-20" "$M120_SUMMARY"
record "M1-20" "$M120_STATUS" "swipe away behavior documented; relaunch restores reachability" "$M120_SUMMARY"

# ---------------------------------------------------------------------------------
# M1-23 two clients concurrently
# ---------------------------------------------------------------------------------
M23_OUT=$(python3 "$CLI" two_clients 2>/dev/null || true)
if printf '%s' "$M23_OUT" | grep -q "client_a=ok client_b=ok"; then M123_STATUS="PASS"; fi
M123_SUMMARY="${M23_OUT:-failed}"
record "M1-23" "$M123_STATUS" "two clients concurrently call list_projects" "$M123_SUMMARY"

# ---------------------------------------------------------------------------------
# Enable MCP test mode for the state-driven UI route + fixture busy polling
# ---------------------------------------------------------------------------------
echo
echo "TAP NOW: open Rusty → Settings → AI access (MCP) and turn ON \"MCP test mode\"."
echo "         The script waits for /test/ui to become available..."
FM_END=$(( $(date +%s) + 120 ))
FM_STATE="off"
while [ "$(date +%s)" -lt "$FM_END" ]; do
    FM_STATE=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other)
    [ "$FM_STATE" = "on" ] && break
    sleep 1
done
if [ "$FM_STATE" != "on" ]; then
    for pair in \
        "M2-32|$M232_STATUS" "M2-33|$M233_STATUS" "M2-34|$M234_STATUS" \
        "M2-35|$M235_STATUS" "M2-36|$M236_STATUS" "M2-37|$M237_STATUS" \
        "M2-29L|$M229L_STATUS"; do
        id=${pair%%|*}
        record "$id" "FAIL" "state-driven UI check" "test_mode=$FM_STATE (not enabled)"
    done
    record "M1-16" "FAIL" "status screen check" "test_mode=$FM_STATE (not enabled)"
    record "M2-31" "FAIL" "status screen check" "test_mode=$FM_STATE (not enabled)"
    write_report
    echo "report=$REPORT"
    echo "FAIL: MCP test mode not enabled; state-driven checks skipped."
    exit 1
fi

SUFFIX=$(date +%s 2>/dev/null || echo $$)
LIST_PROJECT="mcp_test_list_$SUFFIX"
PROJECT="mcp_test_ui_$SUFFIX"
BUSY_PROJECT="mcp_test_busy_$SUFFIX"
banner "MCP test mode ON — state-driven UI checks"

# ---------------------------------------------------------------------------------
# M2-37 (Home list part) — state-driven
# ---------------------------------------------------------------------------------
banner "TAP: go to Rusty Home (Back if needed). Watch a temporary project appear then disappear."
M37_HOME_OK=0
if python3 "$CLI" ui_wait 90 "screen=home" > "$TMP/ui_home.out" 2>&1; then
    python3 "$CLI" create "$LIST_PROJECT" > "$TMP/list_create.out" 2>&1 || true
    if python3 "$CLI" ui_wait 15 "homeHas=$LIST_PROJECT" > "$TMP/ui_home_add.out" 2>&1; then
        python3 "$CLI" delete_project "$LIST_PROJECT" > "$TMP/list_delete.out" 2>&1 || true
        if python3 "$CLI" ui_wait 15 "homeNot=$LIST_PROJECT" > "$TMP/ui_home_remove.out" 2>&1; then
            M37_HOME_OK=1
        fi
    fi
fi
LIST_GONE=$(python3 "$CLI" exists "$LIST_PROJECT" 2>/dev/null || echo error)
[ "$LIST_GONE" = "no" ] && LIST_PROJECT=""
raw "M2-37 Home list" "create=$(cat "$TMP/list_create.out" 2>/dev/null) delete=$(cat "$TMP/list_delete.out" 2>/dev/null) gone=$LIST_GONE add=$(cat "$TMP/ui_home_add.out" 2>/dev/null) remove=$(cat "$TMP/ui_home_remove.out" 2>/dev/null)"

# ---------------------------------------------------------------------------------
# Create and open UI project; start M1-18 poller
# ---------------------------------------------------------------------------------
printf 'fn main() {\n    println!("DISK_VERSION");\n}\n' > "$TMP/main_disk.rs"
python3 "$CLI" create "$PROJECT" > "$TMP/ui_create.out" 2>&1 || true
python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main_disk.rs" > "$TMP/ui_write.out" 2>&1 || true
banner "TAP: open project $PROJECT in Rusty"
M_OPEN_OK=0
if python3 "$CLI" ui_wait 120 "screen=editor" "editorProject=$PROJECT" > "$TMP/ui_open.out" 2>&1; then
    M_OPEN_OK=1
fi
raw "Open UI project" "project=$PROJECT open=$(cat "$TMP/ui_open.out" 2>/dev/null)"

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

# ---------------------------------------------------------------------------------
# M2-32 reload while open + on resume — state-driven
# ---------------------------------------------------------------------------------
M32_A="no"; M32_B="no"
if [ "$M_OPEN_OK" = "1" ]; then
    printf 'fn main() {\n    println!("RELOAD_1");\n}\n' > "$TMP/main_reload1.rs"
    banner "WATCH EDITOR: AI is changing main.rs to RELOAD_1 (no tap needed)"
    python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main_reload1.rs" > "$TMP/reload1.out" 2>&1 || true
    if python3 "$CLI" ui_wait 10 "content~RELOAD_1" > "$TMP/ui_reload1.out" 2>&1; then M32_A="yes"; fi
    raw "M2-32 clean reload" "write=$(cat "$TMP/reload1.out" 2>/dev/null) ui=$(cat "$TMP/ui_reload1.out" 2>/dev/null)"

    printf 'fn main() {\n    println!("RELOAD_2");\n}\n' > "$TMP/main_reload2.rs"
    banner "TAP: leave Rusty (Home or another app). Script writes RELOAD_2 while backgrounded, then reopen Rusty."
    echo "TAP NOW: leave Rusty (tap Home or switch app). Waiting for appResumed=false..."
    if python3 "$CLI" ui_wait 90 "appResumed=false" > "$TMP/ui_paused.out" 2>&1; then
        python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main_reload2.rs" > "$TMP/reload2.out" 2>&1 || true
        echo "TAP NOW: reopen Rusty to the editor; waiting for appResumed=true and RELOAD_2..."
        if python3 "$CLI" ui_wait 120 "appResumed=true" "content~RELOAD_2" > "$TMP/ui_reload2.out" 2>&1; then M32_B="yes"; fi
    fi
    raw "M2-32 on-resume" "paused=$(cat "$TMP/ui_paused.out" 2>/dev/null) reload2=$(cat "$TMP/ui_reload2.out" 2>/dev/null)"
fi
if [ "$M32_A" = "yes" ] && [ "$M32_B" = "yes" ]; then M232_STATUS="PASS"; fi
M232_SUMMARY="clean_reload=$M32_A on_resume=$M32_B open_project=$M_OPEN_OK"
record "M2-32" "$M232_STATUS" "editor reloads on AI edit (~500 ms) and on resume" "$M232_SUMMARY"

# ---------------------------------------------------------------------------------
# M2-33 dirty buffer AI wins + inline notice + Restore my version — state-driven
# ---------------------------------------------------------------------------------
M33_A="no"; M33_B="no"; M33_DISK_OK="no"; M33_CONFIRM="none"
printf 'fn main() {\n    println!("AI_DIRTY_VERSION");\n}\n' > "$TMP/main_ai_dirty.rs"
banner "TAP: tap the editor to open the keyboard, then tap a snippet button (e.g. \"fn \") to make the buffer dirty. Script waits for dirty=true."
if python3 "$CLI" ui_wait 120 "dirty=true" > "$TMP/ui_dirty.out" 2>&1; then
    banner "WATCH EDITOR: AI writes AI_DIRTY_VERSION; notice + Restore my version should appear"
    python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main_ai_dirty.rs" > "$TMP/dirty.out" 2>&1 || true
    if python3 "$CLI" ui_wait 15 "content~AI_DIRTY_VERSION" "notice~unsaved edits discarded" "restoreButton=true" "restoreButtonShown=true" > "$TMP/ui_dirty_result.out" 2>&1; then
        # State proves the notice + Restore button are rendered. Do NOT require a y/n
        # trip to the terminal before tapping: the user naturally taps the visible button.
        M33_A="yes"
        banner "TAP: tap Restore my version in the inline notice"
        if python3 "$CLI" ui_wait 180 "dirty=true" "content!~AI_DIRTY_VERSION" "notice~restored your version" "unsavedMarkerShown=true" "restoreButton=false" > "$TMP/ui_restore.out" 2>&1; then
            DISK_AFTER_RESTORE=$(python3 "$CLI" read "$PROJECT" "src/main.rs" 2>/dev/null || echo error)
            if printf '%s' "$DISK_AFTER_RESTORE" | grep -q "AI_DIRTY_VERSION"; then
                M33_DISK_OK="yes"; M33_B="yes"
                # Keep the restored state on screen until the user confirms; only then
                # does the next step write a new disk version.
                banner "Restored! Your version is back (unsaved). Confirm in terminal before the next step."
                M33_CONFIRM=$(ask_yn "Did Restore my version bring your version back in the editor as unsaved (Restore button disappeared)?")
                if [ "$M33_CONFIRM" != "y" ]; then M33_B="no"; fi
            fi
        fi
    fi
fi
raw "M2-33" "dirty=$(cat "$TMP/ui_dirty.out" 2>/dev/null) result=$(cat "$TMP/ui_dirty_result.out" 2>/dev/null) restore=$(cat "$TMP/ui_restore.out" 2>/dev/null) disk_still_ai=$M33_DISK_OK user_button_visible=$M33_A user_restore_confirm=${M33_CONFIRM:-none}"
if [ "$M33_A" = "yes" ] && [ "$M33_B" = "yes" ] && [ "$M33_DISK_OK" = "yes" ]; then M233_STATUS="PASS"; fi
M233_SUMMARY="button_visible_confirm=$M33_A restored_unsaved=$M33_B restore_confirm=${M33_CONFIRM:-none} disk_still_ai=$M33_DISK_OK"
record "M2-33" "$M233_STATUS" "dirty-buffer AI-wins reload + inline notice + Restore my version" "$M233_SUMMARY"

# ---------------------------------------------------------------------------------
# M2-34 Save/Run split — state-driven
# ---------------------------------------------------------------------------------
M34_RUN="no"; M34_SAVE="no"
printf 'fn main() {\n    println!("DISK_RUN_VERSION");\n}\n' > "$TMP/main_run.rs"
banner "WATCH EDITOR: AI resets main.rs to DISK_RUN_VERSION"
python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main_run.rs" > "$TMP/run_reset.out" 2>&1 || true
python3 "$CLI" ui_wait 15 "content~DISK_RUN_VERSION" "dirty=false" > "$TMP/ui_run_reset.out" 2>&1 || true

banner "TAP: tap the editor to open the keyboard, then tap a snippet button (e.g. \"fn \") to make the buffer dirty. Script waits for dirty=true."
if python3 "$CLI" ui_wait 120 "dirty=true" "unsavedMarkerShown=true" > "$TMP/ui_run_dirty.out" 2>&1; then
    banner "TAP: tap RUN (not Save) and wait for Status: Finished. Run must build disk; unsaved marker stays."
    if python3 "$CLI" ui_wait 240 "runOutput~DISK_RUN_VERSION" "runStatus~Finished" "dirty=true" "unsavedMarkerShown=true" > "$TMP/ui_run_done.out" 2>&1; then
        DISK_AFTER_RUN=$(python3 "$CLI" read "$PROJECT" "src/main.rs" 2>/dev/null || echo error)
        if printf '%s' "$DISK_AFTER_RUN" | grep -q "DISK_RUN_VERSION"; then M34_RUN="yes"; fi
        STATUS_BEFORE_SAVE=$(python3 "$CLI" ui_get runStatus 2>/dev/null || echo "")
        banner "TAP: tap SAVE. The unsaved marker should clear and no new build/run should start."
        if python3 "$CLI" ui_wait 60 "dirty=false" > "$TMP/ui_saved.out" 2>&1; then
            if python3 "$CLI" wait_disk_equals_content "$PROJECT" "src/main.rs" 15 > "$TMP/ui_disk_saved.out" 2>&1; then
                STATUS_AFTER_SAVE=$(python3 "$CLI" ui_get runStatus 2>/dev/null || echo "")
                if [ "$STATUS_BEFORE_SAVE" = "$STATUS_AFTER_SAVE" ]; then M34_SAVE="yes"; fi
            fi
        fi
    fi
fi
raw "M2-34" "run_reset=$(cat "$TMP/ui_run_reset.out" 2>/dev/null) dirty=$(cat "$TMP/ui_run_dirty.out" 2>/dev/null) run=$(cat "$TMP/ui_run_done.out" 2>/dev/null) saved=$(cat "$TMP/ui_saved.out" 2>/dev/null) disk_saved=$(cat "$TMP/ui_disk_saved.out" 2>/dev/null) run_disk_unchanged=$M34_RUN save_wrote_buffer_no_run=$M34_SAVE"
if [ "$M34_RUN" = "yes" ] && [ "$M34_SAVE" = "yes" ]; then M234_STATUS="PASS"; fi
M234_SUMMARY="run_built_disk_kept_marker=$M34_RUN save_wrote_buffer_no_new_run=$M34_SAVE"
record "M2-34" "$M234_STATUS" "Save/Run split: Run never saves/builds disk; unsaved marker; Save writes buffer only" "$M234_SUMMARY"

# ---------------------------------------------------------------------------------
# M2-35 AI active indicator — state + one y/n while state on screen
# ---------------------------------------------------------------------------------
M35="no"; M35_TAIL="no"
banner "LOOK: top bar should show the ● AI active chip while the script calls tools"
python3 "$CLI" projects >/dev/null 2>&1 || true
if python3 "$CLI" ui_wait 15 "chip=true" "chipShown=true" > "$TMP/ui_chip.out" 2>&1; then
    if python3 "$CLI" ui_wait 5 "chip=true" > "$TMP/ui_chip_tail.out" 2>&1; then M35_TAIL="yes"; fi
    python3 "$CLI" projects >/dev/null 2>&1 || true
    M35=$(ask_yn "Is the ● AI active chip visible in the top bar without blocking or stealing focus?")
fi
raw "M2-35" "chip=$(cat "$TMP/ui_chip.out" 2>/dev/null) tail=$(cat "$TMP/ui_chip_tail.out" 2>/dev/null) user_chip_visible=$M35"
if [ "$M35" = "y" ] && [ "$M35_TAIL" = "yes" ]; then M235_STATUS="PASS"; fi
M235_SUMMARY="chip_rendered_state=$M35_TAIL user_visible_nonblocking=$M35"
record "M2-35" "$M235_STATUS" "AI active indicator (60 s session tail + active call), non-blocking" "$M235_SUMMARY"

# ---------------------------------------------------------------------------------
# M2-36 / M2-37 file dropdown + open-file rename/delete notices — state-driven
# ---------------------------------------------------------------------------------
printf 'fn ai_new() {}\n' > "$TMP/ai_new.rs"
banner "WATCH: AI creates src/ai_new.rs then renames it to src/ai_renamed.rs (dropdown list updates)"
python3 "$CLI" create_file "$PROJECT" "src/ai_new.rs" "$TMP/ai_new.rs" > "$TMP/ai_new.out" 2>&1 || true
M37_FILES1="no"; M37_FILES2="no"; M37_RENAME="no"; M37_DELETE="no"
if python3 "$CLI" ui_wait 15 "fileHas=src/ai_new.rs" > "$TMP/ui_file_new.out" 2>&1; then
    python3 "$CLI" rename "$PROJECT" "src/ai_new.rs" "src/ai_renamed.rs" > "$TMP/ai_rename.out" 2>&1 || true
    if python3 "$CLI" ui_wait 15 "fileHas=src/ai_renamed.rs" "fileNot=src/ai_new.rs" > "$TMP/ui_file_renamed.out" 2>&1; then
        M37_FILES1="yes"
    fi
fi
# The user may have navigated Home while looking for the throwaway project:
# guide them back into the project before asking for the file dropdown.
banner "TAP: open project $PROJECT in Rusty (Home list), then open the file dropdown and select src/ai_renamed.rs"
if python3 "$CLI" ui_wait 180 "screen=editor" "editorProject=$PROJECT" "editorFile=src/ai_renamed.rs" "fileMissing=false" > "$TMP/ui_open_renamed.out" 2>&1; then
    M37_FILES2="yes"
    banner "WATCH: AI renames the open file to src/ai_moved.rs; notice + Save disabled + list update"
    python3 "$CLI" rename "$PROJECT" "src/ai_renamed.rs" "src/ai_moved.rs" > "$TMP/ai_rename_open.out" 2>&1 || true
    if python3 "$CLI" ui_wait 15 "screen=editor" "editorProject=$PROJECT" "fileMissing=true" "notice~file removed from disk" "saveEnabled=false" "editorFile=src/ai_renamed.rs" "fileHas=src/ai_moved.rs" "fileNot=src/ai_renamed.rs" > "$TMP/ui_rename_open.out" 2>&1; then
        M37_RENAME="yes"
    fi
    banner "TAP: in project $PROJECT open the file dropdown and select src/ai_moved.rs"
    if python3 "$CLI" ui_wait 180 "screen=editor" "editorProject=$PROJECT" "editorFile=src/ai_moved.rs" "fileMissing=false" "saveEnabled=true" > "$TMP/ui_open_moved.out" 2>&1; then
        banner "WATCH: AI deletes the open file src/ai_moved.rs; notice + Save disabled + list update"
        python3 "$CLI" delete_file "$PROJECT" "src/ai_moved.rs" > "$TMP/ai_delete_open.out" 2>&1 || true
        if python3 "$CLI" ui_wait 15 "screen=editor" "editorProject=$PROJECT" "fileMissing=true" "notice~file removed from disk" "saveEnabled=false" "editorFile=src/ai_moved.rs" "fileNot=src/ai_moved.rs" > "$TMP/ui_delete_open.out" 2>&1; then
            M37_DELETE="yes"
        fi
    fi
fi
raw "M2-37 files" "new=$(cat "$TMP/ui_file_new.out" 2>/dev/null) renamed=$(cat "$TMP/ui_file_renamed.out" 2>/dev/null) open_renamed=$(cat "$TMP/ui_open_renamed.out" 2>/dev/null) rename_open=$(cat "$TMP/ui_rename_open.out" 2>/dev/null) open_moved=$(cat "$TMP/ui_open_moved.out" 2>/dev/null) delete_open=$(cat "$TMP/ui_delete_open.out" 2>/dev/null)"
M36=$(ask_yn "During the AI create/rename/delete operations, did NO dialog open, no navigation happen, and no keyboard/focus jump occur?")
raw "M2-36" "user_no_takeover=$M36"
if [ "$M36" = "y" ]; then M236_STATUS="PASS"; fi
M236_SUMMARY="no_dialog_navigation_focus_keyboard_takeover=$M36"
record "M2-36" "$M236_STATUS" "no focus/keyboard/screen takeover while AI creates/edits/renames/deletes" "$M236_SUMMARY"

if [ "$M37_HOME_OK" = "1" ] && [ "$M37_FILES1" = "yes" ] && [ "$M37_FILES2" = "yes" ] && [ "$M37_RENAME" = "yes" ] && [ "$M37_DELETE" = "yes" ]; then
    M237_STATUS="PASS"
fi
M237_SUMMARY="home_list=$M37_HOME_OK dropdown_create_rename=$M37_FILES1 select_renamed=$M37_FILES2 open_rename_notice=$M37_RENAME open_delete_notice=$M37_DELETE"
record "M2-37" "$M237_STATUS" "project tree/dropdown updates + open-file delete/rename notices" "$M237_SUMMARY"

# ---------------------------------------------------------------------------------
# M1-16 + M2-31 status screen summary/newest-first + Copy report paste
# ---------------------------------------------------------------------------------
echo
echo "Preparing recent calls/errors/non-2xx/auth entries for the status screen..."
python3 "$CLI" projects >/dev/null 2>&1 || true
python3 "$CLI" error_code read_file "{\"project\":\"$PROJECT\",\"path\":\"src/missing.rs\"}" >/dev/null 2>&1 || true
TRIGGER_SUMMARY=$(python3 "$CLI" trigger_non2xx 2>/dev/null || true)
raw "M1-16/M2-31 triggered" "non2xx=[${TRIGGER_SUMMARY:-failed}] last_error=read_file_missing"
banner "TAP: Settings → MCP status / report. Check the summary at the top; tap Copy report, paste in terminal, type END."
echo "TAP NOW: open Settings → MCP status / report. Check the summary at the top (last call, last error,"
echo "         auth counts, latest non-2xx), tap Copy report, return here, paste, then type a line END."
python3 "$CLI" ui_wait 180 "screen=mcp" > "$TMP/ui_mcp.out" 2>&1 || true
PASTE="$TMP/status.paste"
: > "$PASTE"
while IFS= read -r P_LINE; do
    P_LINE=$(printf '%s' "$P_LINE" | tr -d '\r')
    if [ "$P_LINE" = "END" ]; then break; fi
    printf '%s\n' "$P_LINE" >> "$PASTE"
done
PASTE_LINES=$(wc -l < "$PASTE" 2>/dev/null | tr -d ' ')
PASTE_LINES=${PASTE_LINES:-0}
raw "M1-16/M2-31 paste" "lines=$PASTE_LINES screen=$(cat "$TMP/ui_mcp.out" 2>/dev/null) (content intentionally not copied to this report)"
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
    "summary": section("summary"),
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
    "summary_latest_non2xx": found(r"(?m)^\s+non-2xx:\s*[1-9]\d*\s+latest=POST /mcp status=401"),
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
M16_ANSWER=$(ask_yn "Does the top summary show the correct last call, last error, auth counts and latest non-2xx?")
if [ "$M16_CHECK_OK" = "1" ] && [ "$M16_ANSWER" = "y" ]; then
    M116_STATUS="PASS"; M231_STATUS="PASS"
fi
M116_SUMMARY="paste_lines=$PASTE_LINES $STATUS_CHECK user_confirm=$M16_ANSWER"
M231_SUMMARY="triggered=[${TRIGGER_SUMMARY:-failed}] $STATUS_CHECK user_confirm=$M16_ANSWER"
record "M1-16" "$M116_STATUS" "status screen summary/last call/error + Copy report sections and token redaction" "$M116_SUMMARY"
record "M2-31" "$M231_STATUS" "status screen non-2xx method/path + auth counts summary; Copy report redacts token" "$M231_SUMMARY"

# ---------------------------------------------------------------------------------
# M2-29L live busy on the final APK (test mode already ON for busy polling)
# ---------------------------------------------------------------------------------
# Delete the old UI project first so Home cannot be confused with its saved dirty
# fn fn main() test buffer; only the fresh busy project remains as the throwaway.
if [ -n "$PROJECT" ]; then
    python3 "$CLI" delete_project "$PROJECT" > "$TMP/ui_project_delete.out" 2>&1 || true
    UIP_GONE=$(python3 "$CLI" exists "$PROJECT" 2>/dev/null || echo error)
    raw "M2-29L cleanup old UI project" "project=$PROJECT gone=$UIP_GONE"
    if [ "$UIP_GONE" = "no" ]; then PROJECT=""; fi
fi
# If the MCP service restarted, test mode auto-off; ask for it again before using /test/ui.
FM_STATE=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other)
if [ "$FM_STATE" != "on" ]; then
    banner "TAP: MCP test mode is OFF — turn it ON in Settings → AI access (MCP) again"
    echo "TAP NOW: MCP test mode turned OFF (service restart?). In Rusty Settings → AI access (MCP)"
    echo "         turn ON \"MCP test mode\" again; waiting for /test/ui to become available..."
    FM_END=$(( $(date +%s) + 180 ))
    while [ "$(date +%s)" -lt "$FM_END" ]; do
        FM_STATE=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other)
        [ "$FM_STATE" = "on" ] && break
        sleep 1
    done
fi
printf 'fn main() {\n    loop {\n        std::thread::sleep(std::time::Duration::from_millis(500));\n    }\n}\n' > "$TMP/busy_main.rs"
python3 "$CLI" create "$BUSY_PROJECT" > "$TMP/busy_create.out" 2>&1 || true
python3 "$CLI" write "$BUSY_PROJECT" "src/main.rs" "$TMP/busy_main.rs" > /dev/null 2>&1 || true
python3 "$CLI" create_file "$BUSY_PROJECT" "src/live.rs" "$TMP/busy_main.rs" > /dev/null 2>&1 || true
python3 "$CLI" tree "$BUSY_PROJECT" > "$TMP/busy_tree.before" 2>&1 || true
python3 "$CLI" projects > "$TMP/busy_projects.before" 2>&1 || true
# User may still be in Settings/MCP status or the old editor: guide back to Home
# first, verify the busy project is listed, then open it.
banner "TAP: go to Rusty Home (tap ☰ then ← All projects, or system Back until the project list is shown); the script will wait"
if ! python3 "$CLI" ui_wait 180 "screen=home" > "$TMP/ui_busy_home.out" 2>&1; then
    M229L_SUMMARY="project=$BUSY_PROJECT could-not-reach-home ($(cat "$TMP/ui_busy_home.out" 2>/dev/null))"
fi
python3 "$CLI" ui_wait 30 "homeHas=$BUSY_PROJECT" > "$TMP/ui_busy_listed.out" 2>&1 || true
banner "TAP: open project $BUSY_PROJECT (the new throwaway project in Home; do NOT open other projects) and tap RUN once"
echo "TAP NOW: open project $BUSY_PROJECT in Home (do not open other projects) and tap RUN once."
if python3 "$CLI" ui_wait 240 "screen=editor" "editorProject=$BUSY_PROJECT" > "$TMP/ui_busy_open.out" 2>&1; then
    banner "TAP: tap RUN once (infinite loop). Do NOT tap Stop yet; script polls busy state."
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
        banner "TAP: tap STOP now to stop the running program"
        echo "TAP NOW: tap STOP in Rusty. Waiting for the project to become idle..."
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
    M229L_SUMMARY="project=$BUSY_PROJECT could-not-open-in-editor ($(cat "$TMP/ui_busy_open.out" 2>/dev/null))"
fi

# Disable test mode (also clears the banner)
banner "TAP: go Back to Home → Settings → AI access (MCP), turn OFF MCP test mode"
echo "TAP NOW: in Rusty go Back to Home → Settings → AI access (MCP) and turn OFF \"MCP test mode\" (leave AI access ON)."
FM_END=$(( $(date +%s) + 90 ))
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
