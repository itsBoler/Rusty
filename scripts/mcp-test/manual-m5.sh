#!/bin/sh
# Rusty MCP M5 guided checks — ONE state-driven pass (test mode ON for /test/ui + banner).
# Covers M5-M1 assisted cold start (3.1) and M5-M2 noisy run clean:false.
# No fixed timers; the script waits for taps/state. Never prints or records the token.
set -u

ROOT=$(cd "$(dirname "$0")/../.." 2>/dev/null && pwd || pwd)
TOKEN_FILE="${RUSTY_MCP_TOKEN_FILE:-${HOME}/.rusty-mcp-token}"
REPORT_DIR="${RUSTY_MCP_REPORT_DIR:-$PWD}"
mkdir -p "$REPORT_DIR" 2>/dev/null || REPORT_DIR="$PWD"
TS=$(date -u +%Y%m%d-%H%M%S 2>/dev/null || echo unknown)
REPORT="$REPORT_DIR/mcp-manual-m5-$TS.md"
TMP=$(mktemp -d 2>/dev/null || { d=".mcp-m5.$$"; mkdir -p "$d" && echo "$d"; })
ROWS="$TMP/rows.md"
RAW="$TMP/raw.md"
: > "$ROWS"; : > "$RAW"
CLI="$TMP/m5_cli.py"
BASELINE_PROJECTS=""
CLEANUP_ASSERT="not-run"
M5_1_STATUS="FAIL"; M5_1_SUMMARY="not-run"
M5_2_STATUS="FAIL"; M5_2_SUMMARY="not-run"

cleanup() {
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
        printf '# Rusty MCP manual report — M5\n\n'
        printf -- '- timestamp: %s\n' "$TS"
        printf -- '- uname: %s\n' "$(uname -a 2>/dev/null || echo unknown)"
        printf -- '- id: %s\n' "$(id 2>/dev/null || echo unknown)"
        printf -- '- token: never printed or included by this script\n'
        printf -- '- cleanup assertion: %s\n\n' "$CLEANUP_ASSERT"
        printf '| check | status | description | evidence |\n'
        printf '|---|---|---|---|\n'
        cat "$ROWS"
        printf '\n## Raw evidence\n%s\n' "$(cat "$RAW")"
        printf '\n## Summary\n\nM5-M1=%s M5-M2=%s cleanup=%s\n' \
            "$M5_1_STATUS" "$M5_2_STATUS" "$CLEANUP_ASSERT"
        if [ "$M5_1_STATUS" = "PASS" ] && [ "$M5_2_STATUS" = "PASS" ] \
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
                       "clientInfo": {"name": "rusty-manual-m5", "version": "0.1"}},
        }))
        if code != 200:
            return False, f"init-http={code}"
        self.session = hdrs.get("mcp-session-id")
        return self.session is not None, "ok"
    def call(self, tool, args=None):
        if not self.session:
            ok, why = self.init()
            if not ok:
                return False, None, why
        for attempt in (0, 1):
            self.serial += 1
            code, data, _ = request("POST", PATH, json.dumps({
                "jsonrpc": "2.0", "id": self.serial, "method": "tools/call",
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

def fixture_mode():
    code, _, _ = request("POST", PREFIX + "/test/fixture", json.dumps({"action": "busy_query", "project": "__probe__"}))
    return "on" if code == 200 else "off" if code == 404 else f"other-http={code}"

def main():
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    cli = Client()
    if cmd == "banner":
        text = sys.argv[2] if len(sys.argv) > 2 else ""
        code, _, _ = request("POST", PREFIX + "/test/fixture", json.dumps({"action": "set_banner", "text": text}))
        return 0 if code == 200 else 1
    if cmd == "fixture_mode":
        print(fixture_mode()); return 0
    if cmd == "projects":
        ok, sc, err = cli.call("list_projects")
        if not ok:
            print("ERROR"); return 1
        names = sorted(p.get("name", "") for p in sc.get("projects", []))
        print(",".join(names)); return 0
    if cmd == "call":
        ok, sc, err = cli.call(sys.argv[2], json.loads(sys.argv[3]) if len(sys.argv) > 3 else {})
        print(json.dumps(sc if ok else {"error": (sc or {}).get("error", err)}, separators=(",", ":")))
        return 0 if ok else 1
    if cmd == "cold31":
        ok, sc, err = cli.call("get_benchmark_result", {"id": "3.1"})
        if not ok:
            print(json.dumps({"error": (sc or {}).get("error", err), "count": 0, "latestTs": 0}))
            return 0
        samples = sc.get("samples") or []
        extra = sc.get("extra") or {}
        cs = extra.get("coldStartSamples") or []
        latest = cs[-1] if cs else None
        ctx = (latest or {}).get("context") or {}
        out = {
            "count": len(samples),
            "assisted": sc.get("assisted"),
            "mode": sc.get("mode"),
            "units": sc.get("units"),
            "clean": sc.get("clean"),
            "hasContext": isinstance(sc.get("context"), dict),
            "latestTs": (latest or {}).get("timestampMs", 0),
            "latestMs": (latest or {}).get("ms", 0),
            "latestAssisted": (latest or {}).get("assisted"),
            "latestMode": (latest or {}).get("mode"),
            "latestContextFields": sorted(k for k in ("batteryLevelPct", "charging", "thermalStatus",
                                                       "screenInteractive", "rustyForeground", "abi",
                                                       "deviceModel", "availableMemoryBytes", "lowMemory")
                                           if k in ctx),
            "samples": samples[-3:],
        }
        print(json.dumps(out, separators=(",", ":")))
        return 0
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
            time.sleep(0.2)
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

echo "Rusty MCP M5 state-driven manual pass"
echo "Environment: $(uname -a 2>/dev/null || echo unknown)"
echo "Keep the Acode terminal running; follow the prompts and the TEST MODE banner in Rusty."

BASELINE_PROJECTS=$(python3 "$CLI" projects 2>/dev/null || echo "")
if [ -z "$BASELINE_PROJECTS" ]; then BASELINE_PROJECTS="__none__"; fi

# Baseline 3.1 count before the cold-start relaunch.
BASE_OUT=$(python3 "$CLI" cold31 2>/dev/null || echo '{"count":0,"latestTs":0}')
BASE_COUNT=$(printf '%s' "$BASE_OUT" | python3 -c 'import sys,json; d=json.load(sys.stdin); print(int(d.get("count",0)))' 2>/dev/null || echo 0)
BASE_TS=$(printf '%s' "$BASE_OUT" | python3 -c 'import sys,json; d=json.load(sys.stdin); print(int(d.get("latestTs",0) or 0))' 2>/dev/null || echo 0)
raw "M5-M1 baseline" "count=$BASE_COUNT latestTs=$BASE_TS"
echo "Baseline cold-start samples: count=$BASE_COUNT"

# M5-M1: assisted cold start.
echo
echo "TAPS NOW (M5-M1 cold start):"
echo "  1) Rusty → Settings → AI access (MCP): turn OFF \"AI access (MCP)\"."
echo "  2) Swipe Rusty away from recents."
echo "  3) Tap the Rusty app icon and wait for Home/projects to appear."
echo "  4) Turn AI access (MCP) ON, then turn ON \"MCP test mode\"."
echo "Script is waiting for MCP test mode to come back ON..."
FM_END=$(($(date +%s) + 300))
FM_STATE="off"
while [ "$(date +%s)" -lt "$FM_END" ]; do
    FM_STATE=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other)
    [ "$FM_STATE" = "on" ] && break
    sleep 1
done
if [ "$FM_STATE" != "on" ]; then
    record "M5-M1" "FAIL" "cold start assisted (3.1) recorded new sample after swipe/relaunch" "test_mode=off"
    write_report
    echo "report=$REPORT"
    exit 1
fi

NEW_OUT=$(python3 "$CLI" cold31 2>/dev/null || echo '{}')
raw "M5-M1 result" "$NEW_OUT"
M5_1_CHECK=$(python3 - "$NEW_OUT" "$BASE_COUNT" "$BASE_TS" <<'PY'
import json, sys
d = json.loads(sys.argv[1])
base_count = int(sys.argv[2]); base_ts = int(sys.argv[3])
count = int(d.get("count", 0))
latest_ts = int(d.get("latestTs", 0) or 0)
fields = d.get("latestContextFields") or []
new_sample = (count > base_count) or (latest_ts > base_ts and latest_ts > 0)
fields_ok = all(k in fields for k in ("batteryLevelPct", "thermalStatus", "abi", "deviceModel", "rustyForeground", "screenInteractive"))
ok = (new_sample and count > 0 and d.get("assisted") is True and d.get("mode") == "visible"
      and d.get("latestAssisted") is True and d.get("latestMode") == "visible"
      and int(d.get("latestMs", 0) or 0) > 0 and fields_ok and d.get("hasContext") is True)
print(f"new={new_sample} count={count} base={base_count} latest_ms={d.get('latestMs')} assisted={d.get('assisted')}/{d.get('latestAssisted')} mode={d.get('mode')}/{d.get('latestMode')} context_fields={fields_ok} ok={ok}")
print("OK" if ok else "NO")
PY
)
M5_1_OK=$(printf '%s\n' "$M5_1_CHECK" | tail -n1)
M5_1_EV=$(printf '%s\n' "$M5_1_CHECK" | head -n1)
M5_1_USER=$(ask_yn "After relaunching, did Rusty open to the Home/project list normally?")
if [ "$M5_1_OK" = "OK" ] && [ "$M5_1_USER" = "y" ]; then M5_1_STATUS="PASS"; fi
M5_1_SUMMARY="$M5_1_EV user=$M5_1_USER"
raw "M5-M1" "$M5_1_SUMMARY"
record "M5-M1" "$M5_1_STATUS" "assisted cold start 3.1: swipe/relaunch recorded a new visible sample with context" "$M5_1_SUMMARY"

# M5-M2: noisy run flagged clean:false.
banner "TAP: tap/switch apps during the noisy benchmark — script is starting it now."
echo
echo "M5-M2: starting run_benchmark id 3.5 repeats 1 wait_for_idle:false."
echo "TAP NOW: tap/switch apps (or go Home and back) while the benchmark runs."
JID=$(python3 "$CLI" job_start run_benchmark '{"id":"3.5","repeats":1,"wait_for_idle":false}' 2>/dev/null || echo "")
NOISY=""
if printf '%s' "$JID" | grep -q '^job-'; then
    NOISY=$(python3 "$CLI" job_wait "$JID" 180 2>/dev/null || echo '{}')
fi
raw "M5-M2 job" "$(printf '%s' "$NOISY" | cut -c1-1200)"
M5_2_CHECK=$(python3 - "$NOISY" <<'PY'
import json, sys
try:
    job = json.loads(sys.argv[1])
    results = ((job.get("benchmark") or {}).get("results") or [])
    r = next((x for x in results if x.get("id") == "3.5"), {})
    failed = r.get("cleanFailed") or []
    allowed = {"test_noise", "user_input_during_run", "input_age_lt_30s",
               "rusty_left_foreground_during_run", "rusty_not_foreground"}
    ok = (job.get("status") == "succeeded" and r.get("clean") is False and bool(set(failed) & allowed))
    print(f"status={job.get('status')} clean={r.get('clean')} cleanFailed={failed} ok={ok}")
    print("OK" if ok else "NO")
except Exception as e:
    print(f"parse-error={e}")
    print("NO")
PY
)
M5_2_OK=$(printf '%s\n' "$M5_2_CHECK" | tail -n1)
M5_2_EV=$(printf '%s\n' "$M5_2_CHECK" | head -n1)
M5_2_USER=$(ask_yn "Did you tap/switch apps or interact during/around the noisy benchmark run?")
if [ "$M5_2_OK" = "OK" ] && [ "$M5_2_USER" = "y" ]; then M5_2_STATUS="PASS"; fi
M5_2_SUMMARY="$M5_2_EV user=$M5_2_USER"
raw "M5-M2" "$M5_2_SUMMARY"
record "M5-M2" "$M5_2_STATUS" "noisy run 3.5 wait_for_idle:false flagged clean:false with failed activity criteria" "$M5_2_SUMMARY"

# Turn test mode off and assert no user projects changed.
banner "TAP: go Back to Home → Settings → AI access (MCP), turn OFF MCP test mode"
echo
echo "TAP NOW: go Back to Home → Settings → AI access (MCP) and turn OFF \"MCP test mode\"."
FM_END=$(($(date +%s) + 120))
FM_OFF="no"
while [ "$(date +%s)" -lt "$FM_END" ]; do
    FM_STATE=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other)
    if [ "$FM_STATE" = "off" ]; then FM_OFF="yes"; break; fi
    sleep 1
done
AFTER_PROJECTS=$(python3 "$CLI" projects 2>/dev/null || echo "")
if [ -n "$AFTER_PROJECTS" ] && [ "$AFTER_PROJECTS" = "$BASELINE_PROJECTS" ]; then
    CLEANUP_ASSERT="gone"
else
    CLEANUP_ASSERT="changed"
fi
record "M5-CLEANUP" "$([ "$CLEANUP_ASSERT" = "gone" ] && echo PASS || echo FAIL)" "M5 created no user projects; project list unchanged" "cleanup=$CLEANUP_ASSERT test_mode_off=$FM_OFF"
write_report
echo
echo "report=$REPORT"
echo "M5-M1=$M5_1_STATUS M5-M2=$M5_2_STATUS cleanup=$CLEANUP_ASSERT"
if [ "$M5_1_STATUS" = "PASS" ] && [ "$M5_2_STATUS" = "PASS" ] && [ "$CLEANUP_ASSERT" = "gone" ]; then
    exit 0
else
    exit 1
fi
