#!/bin/sh
# Rusty MCP M4 guided checks — ONE state-driven pass (test mode ON for /test/ui).
# Covers M4-M1 headless screenshot no visual disturbance, M4-M2 concurrent visible :gfx + :gfxshot,
# M4-M3 saved PNG opens, M4-M4 equal-window FPS/interval stats vs visible.
# No fixed timers; the script waits for taps/state. Never prints or records the token.
set -u

ROOT=$(cd "$(dirname "$0")/../.." 2>/dev/null && pwd || pwd)
TOKEN_FILE="${RUSTY_MCP_TOKEN_FILE:-${HOME}/.rusty-mcp-token}"
REPORT_DIR="${RUSTY_MCP_REPORT_DIR:-$PWD}"
mkdir -p "$REPORT_DIR" 2>/dev/null || REPORT_DIR="$PWD"
TS=$(date -u +%Y%m%d-%H%M%S 2>/dev/null || echo unknown)
REPORT="$REPORT_DIR/mcp-manual-m4-$TS.md"
TMP=$(mktemp -d 2>/dev/null || { d=".mcp-m4.$$"; mkdir -p "$d" && echo "$d"; })
ROWS="$TMP/rows.md"
RAW="$TMP/raw.md"
: > "$ROWS"; : > "$RAW"
CLI="$TMP/m4_cli.py"
PROJECT=""
CONFLICT=""
CLEANUP_ASSERT="not-run"
M4_1_STATUS="FAIL"; M4_1_SUMMARY="not-run"
M4_2_STATUS="FAIL"; M4_2_SUMMARY="not-run"
M4_3_STATUS="FAIL"; M4_3_SUMMARY="not-run"
M4_4_STATUS="FAIL"; M4_4_SUMMARY="not-run"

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
        printf '# Rusty MCP manual report — M4\n\n'
        printf -- '- timestamp: %s\n' "$TS"
        printf -- '- uname: %s\n' "$(uname -a 2>/dev/null || echo unknown)"
        printf -- '- id: %s\n' "$(id 2>/dev/null || echo unknown)"
        printf -- '- token: never printed or included by this script\n'
        printf -- '- cleanup assertion: %s\n\n' "$CLEANUP_ASSERT"
        printf '| check | status | description | evidence |\n'
        printf '|---|---|---|---|\n'
        cat "$ROWS"
        printf '\n## Raw evidence\n%s\n' "$(cat "$RAW")"
        printf '\n## Summary\n\nM4-M1=%s M4-M2=%s M4-M3=%s M4-M4=%s cleanup=%s\n' \
            "$M4_1_STATUS" "$M4_2_STATUS" "$M4_3_STATUS" "$M4_4_STATUS" "$CLEANUP_ASSERT"
        if [ "$M4_1_STATUS" = "PASS" ] && [ "$M4_2_STATUS" = "PASS" ] \
            && [ "$M4_3_STATUS" = "PASS" ] && [ "$M4_4_STATUS" = "PASS" ] \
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
    if cmd == "gfx_wait":
        timeout = float(sys.argv[2]); proj = sys.argv[3]; checks = sys.argv[4:]
        def path_get(d, path):
            cur = d
            for part in path.split("."):
                if not isinstance(cur, dict): return None
                cur = cur.get(part)
            return cur
        end = time.monotonic() + timeout; last = None; err = None
        while True:
            ok, sc, err = cli.call("get_gfx_status", {"project": proj})
            last = sc
            if ok:
                good = True
                for c in checks:
                    k, v = c.split("=", 1)
                    actual = path_get(sc, k)
                    if isinstance(actual, bool):
                        if actual != (v.lower() == "true"): good = False
                    elif "|" in v:
                        if str(actual) not in v.split("|"): good = False
                    elif str(actual) != v: good = False
                if good:
                    print("OK " + json.dumps(sc, separators=(",", ":"))); return 0
            if time.monotonic() >= end:
                print("TIMEOUT " + (json.dumps(last, separators=(",", ":")) if last else f"err={err}")); return 1
            time.sleep(0.25)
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

echo "Rusty MCP M4 state-driven manual pass"
echo "Environment: $(uname -a 2>/dev/null || echo unknown)"
echo "Keep the Acode terminal running; follow the TEST MODE banner in Rusty."

# Enable MCP test mode for /test/ui and fixture busy polling.
echo "Rusty MCP M4 state-driven manual pass"
echo "Environment: $(uname -a 2>/dev/null || echo unknown)"
echo "Keep the Acode terminal running; follow the TEST MODE banner in Rusty."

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
    echo "FAIL: MCP test mode not enabled; cannot run state-driven M4 checks." >&2
    exit 1
fi

SUFFIX=$(date +%s 2>/dev/null || echo $$)
PROJECT="mcp_test_m4_$SUFFIX"
python3 "$CLI" call create_project "{\"name\":\"$PROJECT\",\"template\":\"graphics_triangle\"}" >/dev/null 2>&1 || true
B=$(python3 "$CLI" job_start build "{\"project\":\"$PROJECT\"}" 2>/dev/null || true)
BUILD_OK="no"
if [ -n "$B" ] && ! printf '%s' "$B" | grep -q '^ERROR'; then
    if python3 "$CLI" job_wait "$B" 600 > "$TMP/build.json" 2>&1; then BUILD_OK="yes"; fi
fi
if [ "$BUILD_OK" != "yes" ]; then
    record "M4-SETUP" "FAIL" "throwaway graphics project build" "project=$PROJECT build=$BUILD_OK"
    write_report
    echo "report=$REPORT"
    exit 1
fi

# M4-M1 headless screenshot while another app is on screen
banner "TAP: switch to Home or another app and watch; script takes a headless screenshot without touching Rusty."
echo "TAP NOW: put another app (Home/notes) on screen and watch; script will trigger screenshot_graphics when Rusty is backgrounded."
python3 "$CLI" ui_wait 180 "appResumed=false" > "$TMP/ui_m1_bg.out" 2>&1 || true
SHOT1_OK="no"; SHOT1_PATH=""
OUT1=$(python3 "$CLI" call screenshot_graphics "{\"project\":\"$PROJECT\"}" 2>/dev/null || true)
if printf '%s' "$OUT1" | grep -q '"savedPath"' && ! printf '%s' "$OUT1" | grep -q '"error"'; then
    SHOT1_OK="yes"
    SHOT1_PATH=$(printf '%s' "$OUT1" | python3 -c 'import sys,json; print((json.load(sys.stdin) or {}).get("savedPath",""))' 2>/dev/null || true)
fi
raw "M4-M1 screenshot" "$(printf '%s' "$OUT1" | cut -c1-500)"
M4_1_USER=$(ask_yn "Did the screen stay undisturbed (no flicker/focus/keyboard change) while the headless screenshot ran?")
if [ "$SHOT1_OK" = "yes" ] && [ "$M4_1_USER" = "y" ]; then M4_1_STATUS="PASS"; fi
M4_1_SUMMARY="screenshot=$SHOT1_OK saved=$SHOT1_PATH user=$M4_1_USER"
raw "M4-M1" "$M4_1_SUMMARY"
record "M4-M1" "$M4_1_STATUS" "headless screenshot while another app on screen: no visual disturbance" "$M4_1_SUMMARY"

# M4-M2 concurrent visible :gfx + headless :gfxshot same project
banner "TAP: open project $PROJECT in Rusty and tap RUN once; script waits for visible :gfx then takes a headless screenshot. Do NOT tap Stop yet."
echo "TAP NOW: open project $PROJECT in Rusty and tap RUN once; keep watching the triangle."
python3 "$CLI" ui_wait 180 "screen=editor" "editorProject=$PROJECT" > "$TMP/ui_m2_open.out" 2>&1 || true
python3 "$CLI" gfx_wait 180 "$PROJECT" "visible.state=running" "visible.project=$PROJECT" > "$TMP/gfx_m2_run.out" 2>&1 || true
SHOT2_OK="no"; SHOT2_PATH="$SHOT1_PATH"
if grep -q '^OK ' "$TMP/gfx_m2_run.out" 2>/dev/null; then
    OUT2=$(python3 "$CLI" call screenshot_graphics "{\"project\":\"$PROJECT\"}" 2>/dev/null || true)
    if printf '%s' "$OUT2" | grep -q '"savedPath"' && ! printf '%s' "$OUT2" | grep -q '"error"'; then
        SHOT2_OK="yes"
        SHOT2_PATH=$(printf '%s' "$OUT2" | python3 -c 'import sys,json; print((json.load(sys.stdin) or {}).get("savedPath",""))' 2>/dev/null || true)
    fi
fi
banner "TAP: watch the visible triangle, then tap STOP in Rusty; script waits for the visible run to finish."
echo "TAP NOW: watch for flicker/device-loss during the headless screenshot, then tap STOP in Rusty."
python3 "$CLI" gfx_wait 120 "$PROJECT" "visible.state=stopped|finished|crashed" > "$TMP/gfx_m2_stop.out" 2>&1 || true
M4_2_USER=$(ask_yn "Did the visible triangle keep rendering smoothly (no flicker/freeze/focus change) during the headless screenshot?")
if grep -q '^OK ' "$TMP/gfx_m2_run.out" 2>/dev/null && grep -q '^OK ' "$TMP/gfx_m2_stop.out" 2>/dev/null && [ "$SHOT2_OK" = "yes" ] && [ "$M4_2_USER" = "y" ]; then M4_2_STATUS="PASS"; fi
M4_2_SUMMARY="visible_running=$(grep -q '^OK ' "$TMP/gfx_m2_run.out" 2>/dev/null && echo yes || echo no) shot=$SHOT2_OK visible_stopped=$(grep -q '^OK ' "$TMP/gfx_m2_stop.out" 2>/dev/null && echo yes || echo no) saved=$SHOT2_PATH user=$M4_2_USER"
raw "M4-M2" "$M4_2_SUMMARY"
record "M4-M2" "$M4_2_STATUS" "concurrent visible :gfx + headless :gfxshot screenshot (light triangle), no flicker; gfx_busy fallback remains implemented" "$M4_2_SUMMARY"

# M4-M3 saved PNG opens
banner "TAP: open Files/Downloads and open $SHOT2_PATH; confirm PNG renders correctly."
echo "TAP NOW: open $SHOT2_PATH in Files/gallery and confirm the triangle PNG renders correctly."
M4_3_USER=$(ask_yn "Does the saved PNG open and render correctly from Download/Rusty/screenshots?")
if [ -n "$SHOT2_PATH" ] && printf '%s' "$SHOT2_PATH" | grep -q '^Download/Rusty/screenshots/' && [ "$M4_3_USER" = "y" ]; then M4_3_STATUS="PASS"; fi
M4_3_SUMMARY="saved=$SHOT2_PATH user=$M4_3_USER"
raw "M4-M3" "$M4_3_SUMMARY"
record "M4-M3" "$M4_3_STATUS" "screenshot saved in openable Downloads/Rusty/screenshots folder" "$M4_3_SUMMARY"

# M4-M4 equal fixed window FPS/interval stats visible vs headless
banner "TAP: in Rusty tap RUN on $PROJECT again; wait for the fixed 3000ms measurement window; script will prompt STOP."
echo "TAP NOW: switch to Rusty project $PROJECT and tap RUN once; script waits for the visible fixed 3s window."
python3 "$CLI" gfx_wait 120 "$PROJECT" "visible.state=running" "visible.project=$PROJECT" > "$TMP/gfx_m4_run.out" 2>&1 || true
if grep -q '^OK ' "$TMP/gfx_m4_run.out" 2>/dev/null; then
    banner "Visible fixed 3000ms window measuring — keep watching; script will prompt STOP."
    python3 "$CLI" gfx_wait 40 "$PROJECT" "visible.lastFrameStats.windowComplete=true" > "$TMP/gfx_m4_win.out" 2>&1 || true
    banner "Window complete — TAP STOP in Rusty now; script compares visible vs headless stats."
    echo "TAP NOW: tap STOP in Rusty; script waits then compares visible vs headless FPS/frame-interval stats."
    python3 "$CLI" gfx_wait 120 "$PROJECT" "visible.state=stopped|finished|crashed" > "$TMP/gfx_m4_stop.out" 2>&1 || true
fi
VIS_JSON=$(python3 "$CLI" call get_gfx_status "{\"project\":\"$PROJECT\"}" 2>/dev/null || echo '{}')
HEAD_JSON=$(python3 "$CLI" call get_frame_stats "{\"project\":\"$PROJECT\",\"measurement_window_ms\":3000}" 2>/dev/null || echo '{}')
CMP=$(python3 - "$VIS_JSON" "$HEAD_JSON" <<'PY'
import json, sys
try:
    vis = (json.loads(sys.argv[1]).get("visible") or {}).get("lastFrameStats") or {}
    head = json.loads(sys.argv[2])
    vf = float(vis.get("fps", 0)); hf = float(head.get("fps", 0))
    vi = vis.get("interval") or {}; hi = head.get("interval") or {}
    vp50 = float(vi.get("p50Ms", 0)); hp50 = float(hi.get("p50Ms", 0))
    vp90 = float(vi.get("p90Ms", 0)); hp90 = float(hi.get("p90Ms", 0))
    def close(a, b, pct, floor):
        return a > 0 and b > 0 and abs(b - a) <= max(a * pct, floor)
    ok = (vis.get("windowComplete") is True and head.get("windowComplete") is True
          and close(vf, hf, 0.35, 0) and close(vp50, hp50, 0.50, 12) and close(vp90, hp90, 0.50, 15))
    print(f"visible_fps={vf:.3f} headless_fps={hf:.3f} visible_p50={vp50:.3f} headless_p50={hp50:.3f} visible_p90={vp90:.3f} headless_p90={hp90:.3f} match={ok}")
except Exception as e:
    print("parse-error", e)
PY
)
echo "M4-M4 STATS: $CMP"
M4_4_USER=$(ask_yn "Did the visible graphics run behave normally (no flicker/crash) and do the printed equal-window FPS/interval stats look sane?")
if printf '%s' "$CMP" | grep -q "match=True" && [ "$M4_4_USER" = "y" ]; then M4_4_STATUS="PASS"; fi
M4_4_SUMMARY="$CMP user=$M4_4_USER"
raw "M4-M4" "$M4_4_SUMMARY"
record "M4-M4" "$M4_4_STATUS" "visible vs headless FPS and start-to-start frame interval over equal 3000ms window" "$M4_4_SUMMARY"

# cleanup + test mode off
banner "TAP: go Back to Home → Settings → AI access (MCP), turn OFF MCP test mode"
echo "TAP NOW: go Back to Home → Settings → AI access (MCP) and turn OFF \"MCP test mode\"."
FM_END=$(( $(date +%s) + 90 ))
FM_OFF="no"
while [ "$(date +%s)" -lt "$FM_END" ]; do
    FM_STATE=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other)
    if [ "$FM_STATE" = "off" ]; then FM_OFF="yes"; break; fi
    sleep 1
done
CLEANUP_ASSERT="not-run"
cleanup_project
record "M4-CLEANUP" "$([ "$CLEANUP_ASSERT" = "gone" ] && echo PASS || echo FAIL)" "M4 throwaway graphics project cleaned up" "cleanup=$CLEANUP_ASSERT test_mode_off=$FM_OFF"
write_report
echo
echo "report=$REPORT"
echo "M4-M1=$M4_1_STATUS M4-M2=$M4_2_STATUS M4-M3=$M4_3_STATUS M4-M4=$M4_4_STATUS cleanup=$CLEANUP_ASSERT"
if [ "$M4_1_STATUS" = "PASS" ] && [ "$M4_2_STATUS" = "PASS" ] && [ "$M4_3_STATUS" = "PASS" ] && [ "$M4_4_STATUS" = "PASS" ] && [ "$CLEANUP_ASSERT" = "gone" ]; then
    exit 0
else
    exit 1
fi
