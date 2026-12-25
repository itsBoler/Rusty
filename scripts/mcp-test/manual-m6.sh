#!/bin/sh
# Rusty MCP M6 guided hardening checks (state-driven, no fixed timers).
# M6-M1 MCP status session log visibility; M6-M2 configurable port 8765->18765->8765;
# M6-M3 token rotation + setup command update + old 401/new works.
# Never prints or records the token. Taps/observation only (plus pasting the copied
# setup command once for token rotation, because the token is app-private).
set -u

ROOT=$(cd "$(dirname "$0")/../.." 2>/dev/null && pwd || pwd)
TOKEN_FILE="${RUSTY_MCP_TOKEN_FILE:-${HOME}/.rusty-mcp-token}"
ENV_FILE="${RUSTY_MCP_ENV_FILE:-${HOME}/.rusty-mcp.env}"
REPORT_DIR="${RUSTY_MCP_REPORT_DIR:-$PWD}"
mkdir -p "$REPORT_DIR" 2>/dev/null || REPORT_DIR="$PWD"
TS=$(date -u +%Y%m%d-%H%M%S 2>/dev/null || echo unknown)
REPORT="$REPORT_DIR/mcp-manual-m6-$TS.md"
TMP=$(mktemp -d 2>/dev/null || { d=".mcp-m6.$$"; mkdir -p "$d" && echo "$d"; })
ROWS="$TMP/rows.md"
RAW="$TMP/raw.md"
: > "$ROWS"; : > "$RAW"
CLI="$TMP/m6_cli.py"
BASELINE_PROJECTS=""
CLEANUP_ASSERT="not-run"
M6_1_STATUS="FAIL"; M6_1_SUMMARY="not-run"
M6_2_STATUS="FAIL"; M6_2_SUMMARY="not-run"
M6_3_STATUS="FAIL"; M6_3_SUMMARY="not-run"
TEST_PORT="18765"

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
write_report() {
    {
        printf '# Rusty MCP manual report — M6\n\n'
        printf -- '- timestamp: %s\n' "$TS"
        printf -- '- uname: %s\n' "$(uname -a 2>/dev/null || echo unknown)"
        printf -- '- id: %s\n' "$(id 2>/dev/null || echo unknown)"
        printf -- '- token: never printed or included by this script\n'
        printf -- '- cleanup assertion: %s\n\n' "$CLEANUP_ASSERT"
        printf '| check | status | description | evidence |\n'
        printf '|---|---|---|---|\n'
        cat "$ROWS"
        printf '\n## Raw evidence\n%s\n' "$(cat "$RAW")"
        printf '\n## Summary\n\nM6-M1=%s M6-M2=%s M6-M3=%s cleanup=%s\n' \
            "$M6_1_STATUS" "$M6_2_STATUS" "$M6_3_STATUS" "$CLEANUP_ASSERT"
        if [ "$M6_1_STATUS" = "PASS" ] && [ "$M6_2_STATUS" = "PASS" ] \
            && [ "$M6_3_STATUS" = "PASS" ] && [ "$CLEANUP_ASSERT" = "gone" ]; then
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
import hashlib, http.client, json, os, sys, time

TOKEN_FILE = os.environ["RUSTY_MCP_TOKEN_FILE"]
ENV_FILE = os.environ["RUSTY_MCP_ENV_FILE"]
HOST = os.environ.get("RUSTY_MCP_HOST", "127.0.0.1")
PATH = "/mcp"
PREFIX = ""

def token(path=None):
    return open(path or TOKEN_FILE, "rb").read().decode("utf-8").strip()

def token_hash():
    return hashlib.sha256(open(TOKEN_FILE, "rb").read()).hexdigest()

def request(port, method, path, body=None, session=None, tok="__default__", timeout=20):
    use = token() if tok == "__default__" else tok
    headers = {"Content-Type": "application/json", "Accept": "application/json"}
    if use:
        headers["Authorization"] = "Bearer " + use
    if session:
        headers["Mcp-Session-Id"] = session
    try:
        c = http.client.HTTPConnection(HOST, port, timeout=timeout)
        data = body.encode("utf-8") if isinstance(body, str) else body
        c.request(method, path, body=data, headers=headers)
        r = c.getresponse()
        raw = r.read().decode("utf-8", "replace")
        hdrs = {k.lower(): v for k, v in r.getheaders()}
        c.close()
        return r.status, raw, hdrs
    except Exception as e:
        return None, repr(e), {}

def rpc_call(port, tool, args=None):
    code, data, hdrs = request(port, "POST", PATH, json.dumps({
        "jsonrpc": "2.0", "id": 1, "method": "initialize",
        "params": {"protocolVersion": "2025-11-25", "capabilities": {},
                   "clientInfo": {"name": "rusty-manual-m6", "version": "0.1"}},
    }))
    if code != 200:
        return False, None, f"init-http={code}"
    session = hdrs.get("mcp-session-id")
    code, data, _ = request(port, "POST", PATH, json.dumps({
        "jsonrpc": "2.0", "id": 2, "method": "tools/call",
        "params": {"name": tool, "arguments": args or {}},
    }), session=session)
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

def server_up(port, timeout=3):
    code, _, _ = request(port, "POST", PATH, json.dumps({
        "jsonrpc": "2.0", "id": 1, "method": "initialize",
        "params": {"protocolVersion": "2025-11-25", "capabilities": {},
                   "clientInfo": {"name": "rusty-manual-m6-probe", "version": "0.1"}},
    }), timeout=timeout)
    return code == 200

def server_any(port, timeout=2):
    try:
        import socket
        s = socket.create_connection((HOST, port), timeout=timeout)
        s.close()
        return True
    except Exception:
        return False

def fixture_mode(port):
    code, _, _ = request(port, "POST", PREFIX + "/test/fixture", json.dumps(
        {"action": "busy_query", "project": "__probe__"}))
    return "on" if code == 200 else "off" if code == 404 else f"other-http={code}"

def main():
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    if cmd == "banner":
        code, _, _ = request(8765, "POST", PREFIX + "/test/fixture", json.dumps(
            {"action": "set_banner", "text": sys.argv[2] if len(sys.argv) > 2 else ""}))
        return 0 if code == 200 else 1
    if cmd == "fixture_mode":
        print(fixture_mode(int(sys.argv[2]) if len(sys.argv) > 2 else 8765)); return 0
    if cmd == "projects":
        ok, sc, err = rpc_call(8765, "list_projects")
        if not ok:
            print("ERROR:" + str(err)); return 1
        print(",".join(sorted(p.get("name", "") for p in sc.get("projects", []))))
        return 0
    if cmd == "call":
        ok, sc, err = rpc_call(8765, sys.argv[2], json.loads(sys.argv[3]) if len(sys.argv) > 3 else {})
        print(json.dumps(sc if ok else {"error": (sc or {}).get("error", err)}, separators=(",", ":")))
        return 0 if ok else 1
    if cmd == "call_on":
        port = int(sys.argv[2])
        ok, sc, err = rpc_call(port, sys.argv[3], json.loads(sys.argv[4]) if len(sys.argv) > 4 else {})
        print(json.dumps(sc if ok else {"error": (sc or {}).get("error", err)}, separators=(",", ":")))
        return 0 if ok else 1
    if cmd == "status":
        ok, sc, err = rpc_call(8765, "list_projects")
        # fetch /test/status within the same session? use fresh accepted token request
        code, data, _ = request(8765, "POST", PREFIX + "/test/status", "{}")
        if code != 200:
            print(json.dumps({"error": f"http={code}"})); return 1
        d = json.loads(data)
        calls = d.get("calls") or []
        sessions = d.get("sessions") or []
        tools = [c.get("tool") for c in calls]
        out = {
            "calls": len(calls),
            "sessions": len(sessions),
            "aiActive": d.get("aiActive"),
            "recent_tools": tools[-6:],
            "call_shape": bool(calls) and all(all(k in c for k in ("id", "timestampMs", "tool", "ok", "durationMs", "argsSummary", "error")) for c in calls),
            "report_ok": "Rusty MCP status report" in (d.get("report") or "") and "tool calls:" in (d.get("report") or ""),
        }
        print(json.dumps(out, separators=(",", ":")))
        return 0
    if cmd == "prep":
        results = []
        for tool, args in (("list_projects", {}), ("get_settings", {}), ("list_benchmarks", {})):
            ok, _, err = rpc_call(8765, tool, args)
            results.append(f"{tool}={ok}")
        print(",".join(results))
        return 0
    if cmd == "wait_server":
        port, timeout = int(sys.argv[2]), float(sys.argv[3])
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            if server_up(port):
                print(f"up={port}"); return 0
            time.sleep(0.5)
        print(f"timeout={port}"); return 1
    if cmd == "wait_closed":
        port, timeout = int(sys.argv[2]), float(sys.argv[3])
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            if not server_any(port):
                print(f"closed={port}"); return 0
            time.sleep(0.3)
        print(f"still-open={port}"); return 1
    if cmd == "token_hash":
        print(token_hash()); return 0
    if cmd == "wait_token_change":
        old, timeout = sys.argv[2], float(sys.argv[3])
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            if token_hash() != old:
                print("changed=yes"); return 0
            time.sleep(0.5)
        print("changed=no"); return 1
    if cmd == "old_token_init":
        old_file, port = sys.argv[2], int(sys.argv[3])
        old_tok = open(old_file, "rb").read().decode("utf-8").strip()
        code, _, _ = request(port, "POST", PATH, json.dumps({
            "jsonrpc": "2.0", "id": 1, "method": "initialize",
            "params": {"protocolVersion": "2025-11-25", "capabilities": {},
                       "clientInfo": {"name": "rusty-manual-m6-old", "version": "0.1"}},
        }), tok=old_tok)
        print(f"old_init_http={code}"); return 0
    if cmd == "env_has_token":
        try:
            env = open(ENV_FILE, "rb").read().decode("utf-8", "replace")
            tok = token()
            mode = oct(os.stat(ENV_FILE).st_mode & 0o777)
            tm = oct(os.stat(TOKEN_FILE).st_mode & 0o777)
            print(f"env_has_token={tok in env} env_mode={mode} token_mode={tm}")
            return 0 if (tok in env and tm in ("0o600", "0o400")) else 1
        except Exception as e:
            print(f"error={e}"); return 1
    print("unknown-command")
    return 2

if __name__ == "__main__":
    sys.exit(main())
PY
export RUSTY_MCP_TOKEN_FILE="$TOKEN_FILE"
export RUSTY_MCP_ENV_FILE="$ENV_FILE"
# Auth preflight: fail fast if the client token file is stale (401) or server unreachable.
PF_CODE=$(sh "$ROOT/scripts/mcp-test/preflight.sh" "$TOKEN_FILE" "${RUSTY_MCP_URL:-http://127.0.0.1:8765/mcp}" 2>/dev/null || echo 000)
if [ "$PF_CODE" = "401" ]; then
    echo "BLOCKED: token file $TOKEN_FILE is stale (HTTP 401). In Rusty tap Settings → AI access (MCP) → Copy setup command (top; also shown on screen), paste/run it in the terminal, then rerun this script." >&2
    exit 2
elif [ "$PF_CODE" = "000" ]; then
    echo "BLOCKED: MCP server not reachable (enable AI access MCP in Rusty Settings)." >&2
    exit 2
fi

echo "Rusty MCP M6 state-driven manual pass"
echo "Environment: $(uname -a 2>/dev/null || echo unknown)"
echo "Keep the Acode terminal running; follow prompts and the TEST MODE banner in Rusty."
BASELINE_PROJECTS=$(python3 "$CLI" projects 2>/dev/null || echo "")
if [ -z "$BASELINE_PROJECTS" ]; then BASELINE_PROJECTS="__none__"; fi

echo
echo "TAP NOW: open Rusty → Settings → AI access (MCP) and turn ON \"MCP test mode\"."
FM_END=$(($(date +%s) + 180))
FM_STATE="off"
while [ "$(date +%s)" -lt "$FM_END" ]; do
    FM_STATE=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other)
    [ "$FM_STATE" = "on" ] && break
    sleep 1
done
if [ "$FM_STATE" != "on" ]; then
    echo "FAIL: MCP test mode not enabled; cannot run state-driven M6 checks." >&2
    exit 1
fi

# M6-M1: MCP status screen shows sessions + session log of recent tool calls.
python3 "$CLI" banner "M6-M1: open Settings → MCP status / report; check Sessions + Session log" >/dev/null 2>&1 || true
PREP_OUT=$(python3 "$CLI" prep 2>/dev/null || echo "prep-error")
STATUS_OUT=$(python3 "$CLI" status 2>/dev/null || echo '{}')
raw "M6-M1 prep" "$PREP_OUT"
raw "M6-M1 status" "$STATUS_OUT"
M6_1_CHECK=$(python3 - "$STATUS_OUT" <<'PY'
import json, sys
try:
    d = json.loads(sys.argv[1])
    ok = (d.get("calls", 0) >= 3 and d.get("sessions", 0) >= 1 and d.get("aiActive") is True
          and d.get("call_shape") is True and d.get("report_ok") is True
          and "list_benchmarks" in (d.get("recent_tools") or []))
    print(f"calls={d.get('calls')} sessions={d.get('sessions')} aiActive={d.get('aiActive')} call_shape={d.get('call_shape')} report_ok={d.get('report_ok')} recent={d.get('recent_tools')} ok={ok}")
    print("OK" if ok else "NO")
except Exception as e:
    print(f"parse-error={e}"); print("NO")
PY
)
M6_1_OK=$(printf '%s\n' "$M6_1_CHECK" | tail -n1)
M6_1_EV=$(printf '%s\n' "$M6_1_CHECK" | head -n1)
echo "TAP NOW: open Settings → MCP status / report; default Report lists sessions/tool calls, and the Session log button shows Sessions + recent tool calls (tool, ok/error, duration)."
M6_1_USER=$(ask_yn "Does MCP status show Sessions + Session log of recent tool calls (tap the Session log button if needed) and Copy report?")
if [ "$M6_1_OK" = "OK" ] && [ "$M6_1_USER" = "y" ]; then M6_1_STATUS="PASS"; fi
M6_1_SUMMARY="prep=$PREP_OUT $M6_1_EV user=$M6_1_USER"
raw "M6-M1" "$M6_1_SUMMARY"
record "M6-M1" "$M6_1_STATUS" "MCP status screen shows Sessions + Session log of recent tool calls (cross-checked)" "$M6_1_SUMMARY"

# M6-M2: configurable port 8765 -> 18765 -> 8765.
echo
echo "TAP NOW (M6-M2): go to Rusty Settings → AI access (MCP); type port $TEST_PORT in the MCP port field and tap Apply port."
echo "Settings restarts the MCP server on the new port (test mode resets off; no need to re-enable it). Script waits for port $TEST_PORT..."
S0=$(python3 "$CLI" call get_settings 2>/dev/null || echo '{}')
S1="{}"; S2="{}"
S0_OK=$(printf '%s' "$S0" | python3 -c 'import sys,json; d=json.load(sys.stdin); print("yes" if d.get("mcpFixedPort")==8765 and d.get("mcpPort")==8765 and d.get("mcpReselected") is False else "no")' 2>/dev/null || echo no)
UP_NEW="no"; CLOSED_OLD="no"; S1_OK="no"; UP_RESTORE="no"; CLOSED_NEW="no"; S2_OK="no"
if python3 "$CLI" wait_server "$TEST_PORT" 240 > "$TMP/m2_newport.out" 2>&1; then UP_NEW="yes"; fi
if python3 "$CLI" wait_closed 8765 10 > "$TMP/m2_oldclosed.out" 2>&1; then CLOSED_OLD="yes"; fi
if [ "$UP_NEW" = "yes" ]; then
    S1=$(python3 "$CLI" call_on "$TEST_PORT" get_settings 2>/dev/null || echo '{}')
    S1_OK=$(printf '%s' "$S1" | python3 -c 'import sys,json; d=json.load(sys.stdin); print("yes" if d.get("mcpFixedPort")==18765 and d.get("mcpPort")==18765 and d.get("mcpReselected") is False else "no")' 2>/dev/null || echo no)
fi
raw "M6-M2 settings before" "$S0"
raw "M6-M2 settings on 18765" "$S1"
if [ "$UP_NEW" = "yes" ] && [ "$CLOSED_OLD" = "yes" ] && [ "$S1_OK" = "yes" ]; then
    echo "TAP NOW (M6-M2): port $TEST_PORT is active. Change the MCP port back to 8765 and tap Apply port."
    if python3 "$CLI" wait_server 8765 240 > "$TMP/m2_back.out" 2>&1; then UP_RESTORE="yes"; fi
    if python3 "$CLI" wait_closed "$TEST_PORT" 10 > "$TMP/m2_newclosed.out" 2>&1; then CLOSED_NEW="yes"; fi
    if [ "$UP_RESTORE" = "yes" ]; then
        S2=$(python3 "$CLI" call_on 8765 get_settings 2>/dev/null || echo '{}')
        S2_OK=$(printf '%s' "$S2" | python3 -c 'import sys,json; d=json.load(sys.stdin); print("yes" if d.get("mcpFixedPort")==8765 and d.get("mcpPort")==8765 and d.get("mcpReselected") is False else "no")' 2>/dev/null || echo no)
        raw "M6-M2 settings restored" "$S2"
    fi
fi
M6_2_USER=$(ask_yn "Did the port changes apply cleanly in Settings (no crash/error, server back on 8765)?")
if [ "$S0_OK" = "yes" ] && [ "$UP_NEW" = "yes" ] && [ "$CLOSED_OLD" = "yes" ] && [ "$S1_OK" = "yes" ] \
    && [ "$UP_RESTORE" = "yes" ] && [ "$CLOSED_NEW" = "yes" ] && [ "$S2_OK" = "yes" ] && [ "$M6_2_USER" = "y" ]; then
    M6_2_STATUS="PASS"
fi
M6_2_SUMMARY="before=$S0_OK new_port_up=$UP_NEW old_closed=$CLOSED_OLD new_settings=$S1_OK restore_up=$UP_RESTORE new_closed=$CLOSED_NEW restored_settings=$S2_OK user=$M6_2_USER"
raw "M6-M2" "$M6_2_SUMMARY"
record "M6-M2" "$M6_2_STATUS" "configurable port Settings apply: 8765 -> 18765 -> 8765 (server moves, old port closed)" "$M6_2_SUMMARY"

# M6-M3: token rotation in Settings; old token 401, new token works after setup command paste.
echo
echo "M6-M3: token rotation. Old token is kept only in a temporary private file and never printed."
cp "$TOKEN_FILE" "$TMP/oldtoken"
chmod 600 "$TMP/oldtoken" 2>/dev/null || true
OLD_HASH=$(python3 "$CLI" token_hash 2>/dev/null || echo none)
echo "TAP NOW (M6-M3): Settings → AI access (MCP) → tap Rotate token → confirm Rotate."
echo "The new setup command is copied to the clipboard automatically and shown at the top of the AI access section (Copy setup command is also at the top)."
echo "Paste it in this Acode Alpine terminal and press Enter (updates ~/.rusty-mcp.env and ~/.rusty-mcp-token)."
TOK_CHANGED="no"
if python3 "$CLI" wait_token_change "$OLD_HASH" 300 > "$TMP/m3_tokenchange.out" 2>&1; then TOK_CHANGED="yes"; fi
UP_AFTER="no"; OLD_CODE="none"; NEW_OK="no"; ENV_OK="no"; FM_AFTER="not-run"
if [ "$TOK_CHANGED" = "yes" ]; then
    if python3 "$CLI" wait_server 8765 120 > "$TMP/m3_up.out" 2>&1; then UP_AFTER="yes"; fi
    OLD_CODE=$(python3 "$CLI" old_token_init "$TMP/oldtoken" 8765 2>/dev/null | sed 's/^old_init_http=//' || echo none)
    NEW_CALL=$(python3 "$CLI" call_on 8765 list_projects 2>/dev/null || echo '{}')
    NEW_OK=$(printf '%s' "$NEW_CALL" | python3 -c 'import sys,json; d=json.load(sys.stdin); print("yes" if "projects" in d and "error" not in d else "no")' 2>/dev/null || echo no)
    ENV_OUT=$(python3 "$CLI" env_has_token 2>/dev/null || echo "env_has_token=no")
    if printf '%s' "$ENV_OUT" | grep -q 'env_has_token=True' && printf '%s' "$ENV_OUT" | grep -q 'token_mode=0o600'; then ENV_OK="yes"; fi
    FM_AFTER=$(python3 "$CLI" fixture_mode 8765 2>/dev/null || echo other)
    raw "M6-M3" "changed=$TOK_CHANGED old_init_http=$OLD_CODE new_ok=$NEW_OK $ENV_OUT test_mode=$FM_AFTER"
fi
M6_3_USER=$(ask_yn "Did Settings show a rotated-token notice/new masked token, and did you paste the new setup command?")
if [ "$TOK_CHANGED" = "yes" ] && [ "$UP_AFTER" = "yes" ] && [ "$OLD_CODE" = "401" ] && [ "$NEW_OK" = "yes" ] \
    && [ "$ENV_OK" = "yes" ] && [ "$FM_AFTER" = "off" ] && [ "$M6_3_USER" = "y" ]; then
    M6_3_STATUS="PASS"
fi
M6_3_SUMMARY="token_file_changed=$TOK_CHANGED server_up=$UP_AFTER old_token_http=$OLD_CODE new_token_ok=$NEW_OK env_and_mode=$ENV_OK test_mode_after=$FM_AFTER user=$M6_3_USER"
raw "M6-M3" "$M6_3_SUMMARY"
record "M6-M3" "$M6_3_STATUS" "token rotation: old token 401, new token works after setup command paste, files 600, test mode OFF" "$M6_3_SUMMARY"

AFTER_PROJECTS=$(python3 "$CLI" projects 2>/dev/null || echo "")
if [ -n "$AFTER_PROJECTS" ] && [ "$AFTER_PROJECTS" = "$BASELINE_PROJECTS" ]; then
    CLEANUP_ASSERT="gone"
else
    CLEANUP_ASSERT="changed"
fi
record "M6-CLEANUP" "$([ "$CLEANUP_ASSERT" = "gone" ] && echo PASS || echo FAIL)" "M6 created no user projects; project list unchanged" "cleanup=$CLEANUP_ASSERT"
write_report
echo
echo "report=$REPORT"
echo "M6-M1=$M6_1_STATUS M6-M2=$M6_2_STATUS M6-M3=$M6_3_STATUS cleanup=$CLEANUP_ASSERT"
if [ "$M6_1_STATUS" = "PASS" ] && [ "$M6_2_STATUS" = "PASS" ] && [ "$M6_3_STATUS" = "PASS" ] && [ "$CLEANUP_ASSERT" = "gone" ]; then
    exit 0
else
    exit 1
fi
