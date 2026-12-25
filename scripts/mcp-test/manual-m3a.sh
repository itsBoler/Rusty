#!/bin/sh
# Rusty MCP M3a guided checks — ONE state-driven pass (test mode ON for /test/ui).
# Covers M3a-M1 headless/no visual disturbance, M3a-M2 UI conflict takeover notice,
# M3a-M3 screen-off build persistence, M3a-M4 Diagnostics screen vs cache tool values.
# No fixed timers; the script waits for taps/state. Never prints or records the token.
set -u

ROOT=$(cd "$(dirname "$0")/../.." 2>/dev/null && pwd || pwd)
TOKEN_FILE="${RUSTY_MCP_TOKEN_FILE:-${HOME}/.rusty-mcp-token}"
REPORT_DIR="${RUSTY_MCP_REPORT_DIR:-$PWD}"
mkdir -p "$REPORT_DIR" 2>/dev/null || REPORT_DIR="$PWD"
TS=$(date -u +%Y%m%d-%H%M%S 2>/dev/null || echo unknown)
REPORT="$REPORT_DIR/mcp-manual-m3a-$TS.md"
TMP=$(mktemp -d 2>/dev/null || { d=".mcp-m3a.$$"; mkdir -p "$d" && echo "$d"; })
ROWS="$TMP/rows.md"
RAW="$TMP/raw.md"
: > "$ROWS"; : > "$RAW"
CLI="$TMP/m3_cli.py"
PROJECT=""
CONFLICT=""
CLEANUP_ASSERT="not-run"
M1_STATUS="FAIL"; M1_SUMMARY="not-run"
M2_STATUS="FAIL"; M2_SUMMARY="not-run"
M3_STATUS="FAIL"; M3_SUMMARY="not-run"
M4_STATUS="FAIL"; M4_SUMMARY="not-run"

cleanup_project() {
    if [ -z "$PROJECT$CONFLICT" ]; then
        CLEANUP_ASSERT="gone"
        return 0
    fi
    if [ ! -f "$CLI" ] || [ ! -f "$TOKEN_FILE" ]; then
        CLEANUP_ASSERT="not-run"
        return 0
    fi
    for name in "$PROJECT" "$CONFLICT"; do
        [ -n "$name" ] || continue
        python3 "$CLI" stop_project "$name" >/dev/null 2>&1 || true
        python3 "$CLI" delete_project "$name" >/dev/null 2>&1 || true
    done
    BAD=""
    for name in "$PROJECT" "$CONFLICT"; do
        [ -n "$name" ] || continue
        EX=$(python3 "$CLI" exists "$name" 2>/dev/null || echo error)
        [ "$EX" = "no" ] || BAD="$BAD $name"
    done
    if [ -z "$BAD" ]; then CLEANUP_ASSERT="gone"; else CLEANUP_ASSERT="leftover:$BAD"; fi
    return 0
}
cleanup() {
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
        printf '# Rusty MCP manual report — M3a\n\n'
        printf -- '- timestamp: %s\n' "$TS"
        printf -- '- uname: %s\n' "$(uname -a 2>/dev/null || echo unknown)"
        printf -- '- id: %s\n' "$(id 2>/dev/null || echo unknown)"
        printf -- '- token: never printed or included by this script\n'
        printf -- '- cleanup assertion: %s\n\n' "$CLEANUP_ASSERT"
        printf '| check | status | description | evidence |\n'
        printf '|---|---|---|---|\n'
        cat "$ROWS"
        printf '\n## Raw evidence\n%s\n' "$(cat "$RAW")"
        printf '\n## Summary\n\nM3a-M1=%s M3a-M2=%s M3a-M3=%s M3a-M4=%s cleanup=%s\n' \
            "$M1_STATUS" "$M2_STATUS" "$M3_STATUS" "$M4_STATUS" "$CLEANUP_ASSERT"
        if [ "$M1_STATUS" = "PASS" ] && [ "$M2_STATUS" = "PASS" ] \
            && [ "$M3_STATUS" = "PASS" ] && [ "$M4_STATUS" = "PASS" ] \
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

cat > "$CLI" <<'PY'
import http.client, json, os, sys, time

TOKEN_FILE = os.environ["RUSTY_MCP_TOKEN_FILE"]
HOST = os.environ.get("RUSTY_MCP_HOST", "127.0.0.1")
PORT = int(os.environ.get("RUSTY_MCP_PORT", "8765"))
PATH = os.environ.get("RUSTY_MCP_PATH", "/mcp")
PREFIX = os.path.dirname(PATH)
if PREFIX == "/":
    PREFIX = ""

def token():
    return open(TOKEN_FILE, "rb").read().decode("utf-8")

def request(method, path, body=None, session=None):
    headers = {"Content-Type": "application/json", "Accept": "application/json",
               "Authorization": "Bearer " + token()}
    if session:
        headers["Mcp-Session-Id"] = session
    try:
        c = http.client.HTTPConnection(HOST, PORT, timeout=30)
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
        self.serial = 0
    def init(self):
        code, data, hdrs = request("POST", PATH, json.dumps({
            "jsonrpc": "2.0", "id": 1, "method": "initialize",
            "params": {"protocolVersion": "2025-11-25", "capabilities": {},
                       "clientInfo": {"name": "rusty-manual-m3a", "version": "0.1"}},
        }))
        if code != 200:
            return False, f"init-http={code}"
        self.session = hdrs.get("mcp-session-id")
        return self.session is not None, "ok"
    def call(self, tool, args=None):
        if not self.session:
            ok, why = self.init()
            if not ok: return False, None, why
        for attempt in (0, 1):
            self.serial += 1
            code, data, _ = request("POST", PATH, json.dumps({
                "jsonrpc": "2.0", "id": self.serial, "method": "tools/call",
                "params": {"name": tool, "arguments": args or {}},
            }), session=self.session)
            if code == 404 and attempt == 0:
                ok, why = self.init()
                if not ok: return False, None, why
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
    return s.get(aliases.get(key, key))

def cond_ok(s, cond):
    if "!~" in cond:
        key, val = cond.split("!~", 1)
        return val not in str(field(s, key) or "")
    if "~" in cond:
        key, val = cond.split("~", 1)
        return val in str(field(s, key) or "")
    if "=" in cond:
        key, val = cond.split("=", 1)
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
    return (f"screen={s.get('screen')} project={s.get('editorProject')} file={s.get('editorFile')} "
            f"resumed={s.get('appResumed')} aiNotice={str(s.get('aiNotice'))[:80]!r} "
            f"banner={str(s.get('banner'))[:60]!r}")

def main():
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    cli = Client()
    if cmd == "ui_wait":
        timeout = float(sys.argv[2])
        conds = sys.argv[3:]
        end = time.monotonic() + timeout
        last = None; err = None
        while True:
            s, err = ui_fetch(); last = s
            if s is not None and all(cond_ok(s, c) for c in conds):
                print("OK " + summary(s)); return 0
            if time.monotonic() >= end:
                print("TIMEOUT " + summary(last) + (f" err={err}" if err else "")); return 1
            time.sleep(0.3)
    if cmd == "ui_get":
        s, err = ui_fetch()
        if s is None:
            print(f"error:{err}"); return 1
        v = field(s, sys.argv[2] if len(sys.argv) > 2 else "")
        print("" if v is None else str(v))
        return 0
    if cmd == "banner":
        text = sys.argv[2] if len(sys.argv) > 2 else ""
        code, _, _ = request("POST", PREFIX + "/test/fixture", json.dumps({"action": "set_banner", "text": text}))
        return 0 if code == 200 else 1
    if cmd == "fixture_mode":
        code, _, _ = request("POST", PREFIX + "/test/fixture", json.dumps({"action": "busy_query", "project": "__probe__"}))
        print("on" if code == 200 else "off" if code == 404 else f"other-http={code}")
        return 0
    if cmd == "busy_query":
        code, data, _ = request("POST", PREFIX + "/test/fixture", json.dumps(
            {"action": "busy_query", "project": sys.argv[2] if len(sys.argv) > 2 else ""}))
        if code != 200:
            print(f"error-http={code}"); return 1
        try:
            active = json.loads(data).get("active")
            print(active if active else "none"); return 0
        except Exception:
            print("error-json"); return 1
    if cmd == "call":
        ok, sc, err = cli.call(sys.argv[2], json.loads(sys.argv[3]) if len(sys.argv) > 3 else {})
        print(json.dumps(sc if ok else {"error": (sc or {}).get("error", err)}, separators=(",", ":")))
        return 0 if ok else 1
    if cmd == "job_start":
        ok, sc, err = cli.call(sys.argv[2], json.loads(sys.argv[3]) if len(sys.argv) > 3 else {})
        if not ok:
            print("ERROR:" + str(err)); return 1
        print(sc.get("jobId", "")); return 0
    if cmd == "job_wait":
        job_id, timeout = sys.argv[2], float(sys.argv[3])
        end = time.monotonic() + timeout
        last = {}
        while True:
            ok, sc, err = cli.call("get_logs", {"jobId": job_id, "offset": 0, "limit": 1000})
            if not ok:
                print("ERROR:" + str(err)); return 1
            last = sc
            if sc.get("status") in ("succeeded", "failed", "cancelled", "stopped"):
                print(json.dumps(sc, separators=(",", ":")))
                return 0 if sc.get("status") == "succeeded" else 1
            if time.monotonic() >= end:
                print(json.dumps(sc, separators=(",", ":")))
                return 2
            time.sleep(0.3)
    if cmd == "job_json":
        ok, sc, err = cli.call("get_logs", {"jobId": sys.argv[2], "offset": 0, "limit": 1000})
        print(json.dumps(sc if ok else {"error": err}, separators=(",", ":")))
        return 0 if ok else 1
    if cmd == "stop_project":
        ok, sc, err = cli.call("stop", {"project": sys.argv[2]})
        return 0 if ok else 1
    if cmd == "delete_project":
        ok, sc, err = cli.call("delete_project", {"name": sys.argv[2]})
        return 0 if ok else 1
    if cmd == "exists":
        ok, sc, err = cli.call("list_projects")
        if not ok:
            print("error"); return 2
        names = {p.get("name", "") for p in sc.get("projects", [])}
        print("yes" if (sys.argv[2] if len(sys.argv) > 2 else "") in names else "no")
        return 0
    if cmd == "create":
        ok, sc, err = cli.call("create_project", {"name": sys.argv[2], "template": "terminal"})
        print(json.dumps(sc if ok else {"error": err}, separators=(",", ":")))
        return 0 if ok else 1
    if cmd == "write":
        content = open(sys.argv[4], "r", encoding="utf-8").read()
        ok, sc, err = cli.call("write_file", {"project": sys.argv[2], "path": sys.argv[3], "content": content})
        print(json.dumps(sc if ok else {"error": err}, separators=(",", ":")))
        return 0 if ok else 1
    if cmd == "read":
        ok, sc, err = cli.call("read_file", {"project": sys.argv[2], "path": sys.argv[3]})
        if not ok:
            print("ERROR " + str(err)); return 1
        sys.stdout.write(sc.get("content", ""))
        return 0
    if cmd == "error_code":
        ok, sc, err = cli.call(sys.argv[2], json.loads(sys.argv[3]) if len(sys.argv) > 3 else {})
        if ok:
            print("ok"); return 0
        code = (sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else None
        print(code or str(err).split(":", 1)[0] or "error")
        return 0
    print("unknown-command")
    return 2

if __name__ == "__main__":
    sys.exit(main())
PY
export RUSTY_MCP_TOKEN_FILE="$TOKEN_FILE"
# Auth preflight: fail fast if the client token file is stale (401) or server unreachable.
PF_CODE=$(sh "$ROOT/scripts/mcp-test/preflight.sh" "$TOKEN_FILE" "${RUSTY_MCP_URL:-http://127.0.0.1:8765/mcp}" 2>/dev/null || echo 000)
if [ "$PF_CODE" = "401" ]; then
    echo "BLOCKED: token file $TOKEN_FILE is stale (HTTP 401). In Rusty tap Settings → AI access (MCP) → Copy setup command (top; also shown on screen), paste/run it in the terminal, then rerun this script." >&2
    exit 2
elif [ "$PF_CODE" = "000" ]; then
    echo "BLOCKED: MCP server not reachable (enable AI access MCP in Rusty Settings)." >&2
    exit 2
fi

echo "Rusty MCP M3a state-driven manual pass"
echo "Environment: $(uname -a 2>/dev/null || echo unknown)"
echo "Keep the Acode terminal running; follow the TEST MODE banner in Rusty."

# Enable MCP test mode for /test/ui and fixture busy polling.
echo
echo "TAP NOW: open Rusty → Settings → AI access (MCP) and turn ON \"MCP test mode\"."
FM_END=$(( $(date +%s) + 120 ))
FM_STATE="off"
while [ "$(date +%s)" -lt "$FM_END" ]; do
    FM_STATE=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other)
    [ "$FM_STATE" = "on" ] && break
    sleep 1
done
if [ "$FM_STATE" != "on" ]; then
    echo "FAIL: MCP test mode not enabled; cannot run state-driven M3a checks." >&2
    exit 1
fi

SUFFIX=$(date +%s 2>/dev/null || echo $$)
PROJECT="mcp_test_m3_$SUFFIX"
CONFLICT="mcp_test_conflict_$SUFFIX"
printf 'fn main() {\n    println!("HEADLESS_OK");\n}\n' > "$TMP/main.rs"
python3 "$CLI" create "$PROJECT" >/dev/null 2>&1 || true
python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main.rs" >/dev/null 2>&1 || true

# ---------------------------------------------------------------------------------
# M3a-M1 headless: MCP build+run must not change screen/focus/keyboard
# ---------------------------------------------------------------------------------
banner "TAP: go to Rusty Home (or stay on a screen). Script starts an MCP build+run in the background."
python3 "$CLI" ui_wait 120 "screen=home" > "$TMP/ui_m1_before.out" 2>&1 || true
BEFORE=$(python3 "$CLI" call get_settings '{}' >/dev/null 2>&1; python3 "$CLI" ui_get screen 2>/dev/null || echo "")
M1_BEFORE_SCREEN=$(python3 "$CLI" ui_get screen 2>/dev/null || echo "")
M1_BEFORE_NOTICE=$(python3 "$CLI" ui_get aiNotice 2>/dev/null || echo "")
banner "HEADLESS CHECK: stay on Rusty's current screen; AI builds and runs $PROJECT (no tap needed)"
B1=$(python3 "$CLI" job_start build "{\"project\":\"$PROJECT\"}" 2>/dev/null || true)
M1_BUILD_OK="no"; M1_RUN_OK="no"; M1_OUT=""
if [ -n "$B1" ] && ! printf '%s' "$B1" | grep -q '^ERROR'; then
    if python3 "$CLI" job_wait "$B1" 300 > "$TMP/m1_build.json" 2>&1; then M1_BUILD_OK="yes"; fi
fi
R1=$(python3 "$CLI" job_start run "{\"project\":\"$PROJECT\"}" 2>/dev/null || true)
if [ -n "$R1" ] && ! printf '%s' "$R1" | grep -q '^ERROR'; then
    if python3 "$CLI" job_wait "$R1" 300 > "$TMP/m1_run.json" 2>&1; then M1_RUN_OK="yes"; fi
    if grep -q "HEADLESS_OK" "$TMP/m1_run.json" 2>/dev/null; then M1_OUT="yes"; fi
fi
python3 "$CLI" ui_wait 5 "screen=$M1_BEFORE_SCREEN" > "$TMP/ui_m1_after.out" 2>&1 || true
M1_AFTER_SCREEN=$(python3 "$CLI" ui_get screen 2>/dev/null || echo "")
M1_AFTER_NOTICE=$(python3 "$CLI" ui_get aiNotice 2>/dev/null || echo "")
M1_USER=$(ask_yn "Did Rusty stay on the same screen with no navigation, focus or keyboard change during the MCP build/run?")
if [ "$M1_BUILD_OK" = "yes" ] && [ "$M1_RUN_OK" = "yes" ] && [ "$M1_OUT" = "yes" ] \
    && [ "$M1_BEFORE_SCREEN" = "$M1_AFTER_SCREEN" ] && [ "$M1_BEFORE_NOTICE" = "$M1_AFTER_NOTICE" ] \
    && [ "$M1_USER" = "y" ]; then M1_STATUS="PASS"; fi
M1_SUMMARY="build=$M1_BUILD_OK run=$M1_RUN_OK output=$M1_OUT screen=$M1_BEFORE_SCREEN->$M1_AFTER_SCREEN notice=$M1_BEFORE_NOTICE->$M1_AFTER_NOTICE user=$M1_USER"
raw "M3a-M1 headless" "$M1_SUMMARY"
record "M3a-M1" "$M1_STATUS" "headless: MCP build+run does not change screen/focus/keyboard" "$M1_SUMMARY"

# ---------------------------------------------------------------------------------
# M3a-M2 conflict takeover: user taps Run on loop project; AI job takes over + notice
# ---------------------------------------------------------------------------------
printf 'fn main() {\n    loop {\n        std::thread::sleep(std::time::Duration::from_millis(500));\n    }\n}\n' > "$TMP/loop.rs"
python3 "$CLI" create "$CONFLICT" >/dev/null 2>&1 || true
python3 "$CLI" write "$CONFLICT" "src/main.rs" "$TMP/loop.rs" >/dev/null 2>&1 || true
banner "TAP: open project $CONFLICT in Rusty and tap RUN once; wait until it is running. Do NOT tap Stop."
python3 "$CLI" ui_wait 180 "screen=editor" "editorProject=$CONFLICT" > "$TMP/ui_m2_open.out" 2>&1 || true
echo "TAP NOW: in Rusty open project $CONFLICT and tap RUN once; waiting for the UI job to become busy..."
M2_BUSY="none"
M2_END=$(( $(date +%s) + 240 ))
while [ "$(date +%s)" -lt "$M2_END" ]; do
    CUR=$(python3 "$CLI" busy_query "$CONFLICT" 2>/dev/null || echo error)
    case "$CUR" in
        terminal) M2_BUSY="terminal"; break ;;
        build|graphics) M2_BUSY="$CUR" ;;
        *) M2_BUSY="none" ;;
    esac
    sleep 1
done
M2_JOB_OK="no"; M2_NOTICE="no"; M2_USER="n"
if [ "$M2_BUSY" = "terminal" ]; then
    banner "AI is taking over your Run on $CONFLICT; watch for the non-blocking AI notice."
    M2_NOTICE_PROBE="no"
    C2=$(python3 "$CLI" job_start build "{\"project\":\"$CONFLICT\"}" 2>/dev/null || true)
    if [ -n "$C2" ] && ! printf '%s' "$C2" | grep -q '^ERROR'; then
        if python3 "$CLI" job_wait "$C2" 300 > "$TMP/m2_job.json" 2>&1; then M2_JOB_OK="yes"; fi
        # Authoritative notice-state evidence: the takeover job logs the same notice that
        # is posted to the UI, even if the user backgrounded Rusty while the job ran.
        if grep -q "AI stopped your" "$TMP/m2_job.json" 2>/dev/null; then M2_NOTICE="yes"; fi
    fi
    # Probe the UI field best-effort (Compose only mirrors it while the app is composing;
    # it may be absent if the user is currently in the terminal).
    PROBE_TEXT=$(python3 "$CLI" ui_get aiNotice 2>/dev/null || true)
    if printf '%s' "$PROBE_TEXT" | grep -q "AI stopped your"; then M2_NOTICE_PROBE="yes"; fi
    M2_USER=$(ask_yn "Did you see the non-blocking AI notice saying it stopped your Run, with no dialog/focus/keyboard takeover?")
    if [ "$M2_USER" = "y" ]; then banner "Tap Dismiss on the AI notice if still shown; cleanup will delete $CONFLICT"; fi
fi
DEL2=$(python3 "$CLI" error_code delete_project "{\"name\":\"$CONFLICT\"}")
EX2=$(python3 "$CLI" exists "$CONFLICT" 2>/dev/null || echo error)
if [ "$DEL2" = "ok" ] && [ "$EX2" = "no" ]; then CONFLICT=""; fi
if [ "$M2_BUSY" = "terminal" ] && [ "$M2_JOB_OK" = "yes" ] && [ "$M2_NOTICE" = "yes" ] && [ "$M2_USER" = "y" ] && [ "$DEL2" = "ok" ] && [ "$EX2" = "no" ]; then
    M2_STATUS="PASS"
fi
M2_SUMMARY="ui_busy_kind=$M2_BUSY ai_job=$M2_JOB_OK notice=$M2_NOTICE notice_probe=$M2_NOTICE_PROBE user=$M2_USER delete_after=$DEL2 exists_after=$EX2"
raw "M3a-M2 takeover" "$M2_SUMMARY"
record "M3a-M2" "$M2_STATUS" "conflict takeover: AI stops user Run, non-blocking notice, AI job succeeds" "$M2_SUMMARY"

# ---------------------------------------------------------------------------------
# M3a-M3 screen-off build persistence (clear cache then warm_up while screen off)
# ---------------------------------------------------------------------------------
banner "Preparing screen-off build check: clearing shared cache (no tap needed)"
CC=$(python3 "$CLI" job_start clear_build_cache '{}' 2>/dev/null || true)
M3_CLEAR_OK="no"
if [ -n "$CC" ] && ! printf '%s' "$CC" | grep -q '^ERROR'; then
    if python3 "$CLI" job_wait "$CC" 180 > "$TMP/m3_clear.json" 2>&1; then M3_CLEAR_OK="yes"; fi
fi
banner "TAP: turn the SCREEN OFF now and leave it off while the AI warm-up build runs. Script waits for completion."
echo "TAP NOW: turn the screen OFF now; the script will wait for the warm-up build job to finish."
W3=$(python3 "$CLI" job_start warm_up '{"force":true}' 2>/dev/null || true)
M3_JOB_OK="no"
if [ -n "$W3" ] && ! printf '%s' "$W3" | grep -q '^ERROR'; then
    if python3 "$CLI" job_wait "$W3" 900 > "$TMP/m3_warm.json" 2>&1; then M3_JOB_OK="yes"; fi
fi
banner "Screen-off build finished (success=$M3_JOB_OK). Turn the screen ON and confirm in the terminal."
echo "TAP NOW: turn the screen ON; the warm-up job finished (success=$M3_JOB_OK)."
M3_USER=$(ask_yn "Was the screen OFF for the whole warm-up build (it completed successfully)?")
if [ "$M3_CLEAR_OK" = "yes" ] && [ "$M3_JOB_OK" = "yes" ] && [ "$M3_USER" = "y" ]; then M3_STATUS="PASS"; fi
M3_SUMMARY="clear_cache=$M3_CLEAR_OK warm_up_job=$M3_JOB_OK screen_off_confirm=$M3_USER"
raw "M3a-M3 screen-off" "$M3_SUMMARY"
record "M3a-M3" "$M3_STATUS" "build keeps running with screen off (foreground service); warm-up job completes" "$M3_SUMMARY"

# ---------------------------------------------------------------------------------
# M3a-M4 Diagnostics screen vs get_cache_status/get_diagnostics_screen
# ---------------------------------------------------------------------------------
CACHE_JSON=$(python3 "$CLI" call get_cache_status '{}' 2>/dev/null || echo '{}')
SCREEN_JSON=$(python3 "$CLI" call get_diagnostics_screen '{}' 2>/dev/null || echo '{}')
M4_VALUES=$(python3 - "$CACHE_JSON" "$SCREEN_JSON" <<'PY'
import json, sys
try:
    c=json.loads(sys.argv[1]); s=json.loads(sys.argv[2])
    print(f"derived={s.get('cacheKeyDerived')} stored={s.get('cacheKeyStored')} size={s.get('cacheSizeBytes')} ({s.get('cacheSizeText')}) warmUpPending={s.get('warmUpPending')} match={s.get('cacheKeyDerived')==c.get('cacheKeyDerived') and s.get('cacheKeyStored')==c.get('cacheKeyStored') and s.get('cacheSizeBytes')==c.get('cacheSizeBytes') and s.get('warmUpPending')==c.get('warmUpPending')}")
except Exception as e:
    print('parse-error', e)
PY
)
echo "CACHE VALUES: $M4_VALUES"
banner "TAP: Home → Diagnostics; compare cache key/size/warm-up pending with the terminal values."
echo "TAP NOW: open Rusty Home → Diagnostics and compare cache key/size/warm-up pending with:"
echo "          $M4_VALUES"
python3 "$CLI" ui_wait 120 "screen=diagnostics" > "$TMP/ui_m4.out" 2>&1 || true
M4_USER=$(ask_yn "Do the Diagnostics screen cache key, size and warm-up pending match the values above?")
M4_MATCH="no"
if printf '%s' "$M4_VALUES" | grep -q "match=True"; then M4_MATCH="yes"; fi
if [ "$M4_MATCH" = "yes" ] && [ "$M4_USER" = "y" ]; then M4_STATUS="PASS"; fi
M4_SUMMARY="$M4_VALUES user_confirm=$M4_USER"
raw "M3a-M4 diagnostics" "$M4_SUMMARY"
record "M3a-M4" "$M4_STATUS" "Diagnostics screen cache values match MCP cache/diagnostics tools" "$M4_SUMMARY"

# Disable test mode (also clears banner)
banner "TAP: go Back to Home → Settings → AI access (MCP), turn OFF MCP test mode"
echo "TAP NOW: go Back to Home → Settings → AI access (MCP) and turn OFF \"MCP test mode\"."
FM_END=$(( $(date +%s) + 90 ))
FM_OFF="no"
while [ "$(date +%s)" -lt "$FM_END" ]; do
    FM_STATE=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other)
    if [ "$FM_STATE" = "off" ]; then FM_OFF="yes"; break; fi
    sleep 1
done
raw "test mode off" "test_mode_off=$FM_OFF"
cleanup_project
if [ "$CLEANUP_ASSERT" != "gone" ]; then
    M4_STATUS="FAIL"
fi
record "M3a-CLEANUP" "$([ "$CLEANUP_ASSERT" = "gone" ] && echo PASS || echo FAIL)" "M3a throwaway projects cleaned up" "cleanup=$CLEANUP_ASSERT test_mode_off=$FM_OFF"
write_report
echo
echo "report=$REPORT"
echo "M3a-M1=$M1_STATUS M3a-M2=$M2_STATUS M3a-M3=$M3_STATUS M3a-M4=$M4_STATUS cleanup=$CLEANUP_ASSERT"
if [ "$M1_STATUS" = "PASS" ] && [ "$M2_STATUS" = "PASS" ] && [ "$M3_STATUS" = "PASS" ] && [ "$M4_STATUS" = "PASS" ] && [ "$CLEANUP_ASSERT" = "gone" ]; then
    exit 0
else
    exit 1
fi
