#!/bin/sh
# Rusty MCP M1.1 guided checks for M1-18 (agent alive while Rusty foreground)
# and M1-16 (status screen / Copy report).
# Run ONE command in Acode Alpine:  sh scripts/mcp-test/manual-m1b.sh
# POSIX sh / busybox ash compatible; curl + python3 required; no jq.
# Never prints or records the token; report contains no token.
set -u

ROOT=$(cd "$(dirname "$0")/../.." 2>/dev/null && pwd || pwd)
TOKEN_FILE="${HOME}/.rusty-mcp-token"
PORT=8765
POLLER_PID=""
REPORT_DIR="${RUSTY_MCP_REPORT_DIR:-$PWD}"
mkdir -p "$REPORT_DIR" 2>/dev/null || REPORT_DIR="$PWD"
TS=$(date -u +%Y%m%d-%H%M%S 2>/dev/null || echo unknown)
REPORT="$REPORT_DIR/mcp-manual-m1b-$TS.md"
TMP=$(mktemp -d 2>/dev/null || { d=".mcp-m1b.$$"; mkdir -p "$d" && echo "$d"; })
ROWS="$TMP/rows.md"
RAW="$TMP/raw.md"
: > "$ROWS"
: > "$RAW"
M18_STATUS="FAIL"
M16_STATUS="FAIL"
M18_SUMMARY="not-run"
M16_SUMMARY="not-run"
M16_ANSWER="none"

cleanup() {
    if [ -n "${POLLER_PID:-}" ]; then
        kill "$POLLER_PID" 2>/dev/null || true
        sleep 1
        kill -9 "$POLLER_PID" 2>/dev/null || true
        wait "$POLLER_PID" 2>/dev/null || true
        POLLER_PID=""
    fi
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

write_report() {
    {
        printf '# Rusty MCP manual report — M1.18/M1.16\n\n'
        printf -- '- timestamp: %s\n' "$TS"
        printf -- '- uname: %s\n' "$(uname -a 2>/dev/null || echo unknown)"
        printf -- '- id: %s\n' "$(id 2>/dev/null || echo unknown)"
        printf -- '- token: never printed or included by this script\n\n'
        printf '| check | status | description | evidence |\n'
        printf '|---|---|---|---|\n'
        cat "$ROWS"
        printf '\n## Raw evidence\n%s\n' "$(cat "$RAW")"
        printf '\n## Summary\n\nM1-18=%s M1-16=%s\n' "$M18_STATUS" "$M16_STATUS"
        if [ "$M18_STATUS" = "PASS" ] && [ "$M16_STATUS" = "PASS" ]; then
            printf '\nRESULT: PASS (both manual rows)\n'
        else
            printf '\nRESULT: FAIL (see rows)\n'
        fi
    } > "$REPORT"
}

if ! command -v curl >/dev/null 2>&1 || ! command -v python3 >/dev/null 2>&1; then
    echo "BLOCKED: curl and python3 are required (in Alpine: apk add curl python3)" >&2
    exit 2
fi
if [ ! -f "$TOKEN_FILE" ]; then
    echo "BLOCKED: token file missing: $TOKEN_FILE" >&2
    exit 2
fi

echo "Rusty MCP guided manual checks (M1-18, M1-16)"
echo "Environment: $(uname -a 2>/dev/null || echo unknown)"
echo "uid=$(id -u 2>/dev/null || echo unknown)"

# ---------------------------------------------------------------------------------
# M1-18: background poller every 2 s while the user uses Rusty in the foreground
# ---------------------------------------------------------------------------------
M18_SECONDS="${RUSTY_MCP_M18_SECONDS:-180}"
cat > "$TMP/poller.py" <<'PY'
import sys, time, json, http.client

token_file, log_file, duration = sys.argv[1], sys.argv[2], float(sys.argv[3])
try:
    token = open(token_file, "r", encoding="utf-8").read().strip()
except Exception:
    token = ""

def log(line):
    with open(log_file, "a", encoding="utf-8") as f:
        f.write(line + "\n")

def post(body, session=None):
    headers = {
        "Content-Type": "application/json",
        "Accept": "application/json",
        "Authorization": "Bearer " + token,
    }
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
        code, data, hdr = post({
            "jsonrpc": "2.0", "id": 1, "method": "initialize",
            "params": {
                "protocolVersion": "2025-11-25", "capabilities": {},
                "clientInfo": {"name": "rusty-m1-18-poller", "version": "0.1"},
            },
        })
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
call_body = {
    "jsonrpc": "2.0", "id": 2, "method": "tools/call",
    "params": {"name": "list_projects", "arguments": {}},
}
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

M18_LOG="$TMP/m18.log"
: > "$M18_LOG"
python3 "$TMP/poller.py" "$TOKEN_FILE" "$M18_LOG" "$M18_SECONDS" >/dev/null 2>&1 &
POLLER_PID=$!
echo
echo "TAP NOW: open Rusty and use it in the foreground for about 3 minutes"
echo "         (open a project, scroll, open Settings). Leave this Acode terminal"
echo "         running in the background; polling tools/call every 2 s..."
sleep 1
wait "$POLLER_PID"
POLLER_RC=$?
POLLER_PID=""
raw "M1-18 poller process" "duration_s=$M18_SECONDS exit_code=$POLLER_RC"

if python3 - "$M18_LOG" "$M18_SECONDS" "$POLLER_RC" > "$TMP/m18.summary" <<'PY'
import sys
log_path, duration_s, rc = sys.argv[1], float(sys.argv[2]), int(sys.argv[3])
lines = open(log_path, encoding="utf-8", errors="replace").read().splitlines()
start = None
init_ok = False
calls = []
failures = 0
for line in lines:
    p = line.split()
    if not p:
        continue
    if p[0] == "START" and len(p) >= 2:
        try: start = float(p[1])
        except ValueError: pass
    elif p[0] == "INIT":
        if "session=yes" in line:
            init_ok = True
    elif p[0] == "CALL" and len(p) >= 4:
        try: ts = float(p[1])
        except ValueError: continue
        ok = p[3] == "ok"
        calls.append(ts)
        if not ok:
            failures += 1
gaps = []
prev = start
for ts in calls:
    if prev is not None:
        gaps.append(max(0.0, ts - prev))
    prev = ts
max_gap = max(gaps) if gaps else 0.0
over10 = sum(1 for g in gaps if g > 10.0)
total = len(calls)
min_calls = max(1, int(duration_s / 2) - 5)
passed = (
    rc == 0 and init_ok and total > 0 and total >= min_calls
    and failures == 0 and over10 == 0
)
print(
    f"total_calls={total} failures={failures} init_ok={'yes' if init_ok else 'no'} "
    f"max_gap_s={max_gap:.2f} gaps_over_10s={over10} duration_s={duration_s:.0f} "
    f"min_expected_calls={min_calls} poller_exit={rc} pass={'yes' if passed else 'no'}"
)
sys.exit(0 if passed else 1)
PY
then
    M18_STATUS="PASS"
else
    M18_STATUS="FAIL"
fi
M18_SUMMARY=$(tr '\n' ' ' < "$TMP/m18.summary")
record "M1-18" "$M18_STATUS" "agent/OpenCode stays responsive while Rusty is foreground (2 s poller; no gap >10 s, no failure)" "$M18_SUMMARY"
raw "M1-18 poller summary" "$M18_SUMMARY"
raw "M1-18 poller log (monotonic timestamps, http code, ok/fail)" "$(tail -n 150 "$M18_LOG" 2>/dev/null || true)"

# ---------------------------------------------------------------------------------
# M1-16: MCP status screen + Copy report paste + token redaction + user confirmation
# ---------------------------------------------------------------------------------
echo
echo "TAP NOW: in Rusty open Settings → MCP status / report; check that the last call"
echo "         and last error areas show recent entries; tap Copy report; return here,"
echo "         paste the copied report, then type a line containing only END."
PASTE="$TMP/m16.paste"
: > "$PASTE"
while IFS= read -r P_LINE; do
    P_LINE=$(printf '%s' "$P_LINE" | tr -d '\r')
    if [ "$P_LINE" = "END" ]; then break; fi
    printf '%s\n' "$P_LINE" >> "$PASTE"
done
PASTE_LINES=$(wc -l < "$PASTE" 2>/dev/null | tr -d ' ')
PASTE_LINES=${PASTE_LINES:-0}
raw "M1-16 paste" "lines=$PASTE_LINES (content intentionally not copied to the report)"

M16_CHECK_OK=0
if python3 - "$PASTE" "$TOKEN_FILE" > "$TMP/m16.check" <<'PY'
import sys, re
paste_path, token_path = sys.argv[1], sys.argv[2]
text = open(paste_path, "r", encoding="utf-8", errors="replace").read()
tok_raw = open(token_path, "rb").read()
tok = tok_raw.strip()
tok_str = tok.decode("utf-8", "replace")
token_occurrences = text.count(tok_str) if tok_str else -1
token_file_occurrences = text.encode("utf-8", "replace").count(tok_raw) if tok_raw else -1

def section_ok(name, pattern):
    return re.search(r"(?m)^" + name + r":\s*\S+", text) is not None

sections = {
    "app_version": section_ok("app", r""),
    "server_state": section_ok("server", r""),
    "port": section_ok("port", r""),
    "last_error": section_ok("last error", r""),
    "sessions": section_ok("sessions", r""),
}
m = re.search(r"(?m)^tool calls:\s*(\d+)", text)
tool_calls = int(m.group(1)) if m else -1
if m is None:
    sections["tool_calls"] = False
else:
    sections["tool_calls"] = tool_calls > 0
missing = [k for k, v in sections.items() if not v]
sections_ok = len(missing) == 0
counts_ok = token_occurrences == 0 and token_file_occurrences == 0
passed = sections_ok and counts_ok
print(
    f"sections_ok={'yes' if sections_ok else 'no'} missing={','.join(missing) if missing else 'none'} "
    f"tool_calls={tool_calls} token_occurrences={token_occurrences} "
    f"token_file_content_occurrences={token_file_occurrences} pass={'yes' if passed else 'no'}"
)
sys.exit(0 if passed else 1)
PY
then
    M16_CHECK_OK=1
fi
M16_CHECK=$(tr '\n' ' ' < "$TMP/m16.check")
raw "M1-16 report verification" "$M16_CHECK"

printf 'Do the last call and last error on screen look correct? y/n: '
M16_ANSWER=""
read -r M16_ANSWER || M16_ANSWER=""
M16_ANSWER=$(printf '%s' "$M16_ANSWER" | tr -d ' \r\n' | tr 'YN' 'yn')
raw "M1-16 user confirmation" "last_call_and_last_error_correct=${M16_ANSWER:-none}"

if [ "$M16_CHECK_OK" = "1" ] && [ "$M16_ANSWER" = "y" ]; then
    M16_STATUS="PASS"
fi
M16_SUMMARY="$M16_CHECK user_confirm=${M16_ANSWER:-none} paste_lines=$PASTE_LINES"
record "M1-16" "$M16_STATUS" "MCP status screen recent entries + Copy report sections and token redaction" "$M16_SUMMARY"

# ---------------------------------------------------------------------------------
# Report / summary
# ---------------------------------------------------------------------------------
write_report
echo
echo "report=$REPORT"
echo "M1-18=$M18_STATUS M1-16=$M16_STATUS"
if [ "$M18_STATUS" = "PASS" ] && [ "$M16_STATUS" = "PASS" ]; then
    exit 0
else
    exit 1
fi
