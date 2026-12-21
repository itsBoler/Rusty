#!/bin/sh
# Rusty MCP M2a guided checks:
#   M2-31  status screen shows non-2xx method/path rows + missing/invalid token counts,
#          and Copy report contains them without the token.
#   M2-29L live busy check: a real throwaway project running an infinite loop rejects
#          delete_project/rename_file/delete_file with project_busy and leaves disk/list
#          unchanged; after the user taps Stop, delete succeeds and cleanup is asserted.
# Run ONE command in Acode Alpine:  sh scripts/mcp-test/manual-m2a.sh
# The user only taps in Rusty and pastes the copied status report (then END).
# POSIX sh / busybox ash compatible; python3 required; jq NOT required.
# Never prints or records the token; the report contains no token.
set -u

ROOT=$(cd "$(dirname "$0")/../.." 2>/dev/null && pwd || pwd)
TOKEN_FILE="${RUSTY_MCP_TOKEN_FILE:-${HOME}/.rusty-mcp-token}"
REPORT_DIR="${RUSTY_MCP_REPORT_DIR:-$PWD}"
mkdir -p "$REPORT_DIR" 2>/dev/null || REPORT_DIR="$PWD"
TS=$(date -u +%Y%m%d-%H%M%S 2>/dev/null || echo unknown)
REPORT="$REPORT_DIR/mcp-manual-m2a-$TS.md"
TMP=$(mktemp -d 2>/dev/null || { d=".mcp-m2a.$$"; mkdir -p "$d" && echo "$d"; })
ROWS="$TMP/rows.md"
RAW="$TMP/raw.md"
: > "$ROWS"
: > "$RAW"
PROJECT=""
M31_STATUS="FAIL"
M31_SUMMARY="not-run"
M29L_STATUS="FAIL"
M29L_SUMMARY="not-run"
CLEANUP_ASSERT="not-run"
CLI="$TMP/mcp_cli.py"

cleanup_project() {
    # Idempotent: attempt deletion; if the UI runner is still busy, prompt the user to
    # tap Stop and keep trying; finally assert the project is gone from list_projects.
    if [ -z "$PROJECT" ]; then
        CLEANUP_ASSERT="not-needed"
        return 0
    fi
    if [ ! -f "$CLI" ] || [ ! -f "$TOKEN_FILE" ]; then
        CLEANUP_ASSERT="not-run"
        return 0
    fi
    EX=$(python3 "$CLI" exists "$PROJECT" 2>/dev/null || echo error)
    if [ "$EX" = "no" ]; then
        CLEANUP_ASSERT="gone"
        return 0
    fi
    CODE=$(python3 "$CLI" error_code delete_project "{\"name\":\"$PROJECT\"}" 2>/dev/null || echo error)
    if [ "$CODE" = "ok" ]; then
        EX2=$(python3 "$CLI" exists "$PROJECT" 2>/dev/null || echo error)
        if [ "$EX2" = "no" ]; then CLEANUP_ASSERT="gone"; else CLEANUP_ASSERT="still-listed"; fi
        return 0
    fi
    if [ "$CODE" = "project_busy" ]; then
        echo
        echo "TAP NOW: in Rusty tap Stop so throwaway project $PROJECT can be deleted."
        C_END=$(( $(date +%s) + 180 ))
        while [ "$(date +%s)" -lt "$C_END" ]; do
            sleep 2
            CODE=$(python3 "$CLI" error_code delete_project "{\"name\":\"$PROJECT\"}" 2>/dev/null || echo error)
            if [ "$CODE" = "ok" ] || [ "$CODE" = "project_not_found" ]; then break; fi
        done
        EX2=$(python3 "$CLI" exists "$PROJECT" 2>/dev/null || echo error)
        if [ "$EX2" = "no" ]; then CLEANUP_ASSERT="gone"; else CLEANUP_ASSERT="delete-failed:$CODE"; fi
    else
        EX2=$(python3 "$CLI" exists "$PROJECT" 2>/dev/null || echo error)
        if [ "$EX2" = "no" ]; then CLEANUP_ASSERT="gone"; else CLEANUP_ASSERT="delete-failed:$CODE"; fi
    fi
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
raw() {
    printf '\n### %s\n```\n%s\n```\n' "$1" "$2" >> "$RAW"
}

write_report() {
    {
        printf '# Rusty MCP manual report — M2a (M2-31, M2-29L)\n\n'
        printf -- '- timestamp: %s\n' "$TS"
        printf -- '- uname: %s\n' "$(uname -a 2>/dev/null || echo unknown)"
        printf -- '- id: %s\n' "$(id 2>/dev/null || echo unknown)"
        printf -- '- token: never printed or included by this script\n'
        printf -- '- cleanup assertion: %s\n\n' "$CLEANUP_ASSERT"
        printf '| check | status | description | evidence |\n'
        printf '|---|---|---|---|\n'
        cat "$ROWS"
        printf '\n## Raw evidence\n%s\n' "$(cat "$RAW")"
        printf '\n## Summary\n\nM2-31=%s M2-29L=%s cleanup=%s\n' "$M31_STATUS" "$M29L_STATUS" "$CLEANUP_ASSERT"
        if [ "$M31_STATUS" = "PASS" ] && [ "$M29L_STATUS" = "PASS" ] && [ "$CLEANUP_ASSERT" = "gone" ]; then
            printf '\nRESULT: PASS (all manual rows)\n'
        else
            printf '\nRESULT: FAIL (see rows)\n'
        fi
    } > "$REPORT"
}

if ! command -v python3 >/dev/null 2>&1; then
    echo "BLOCKED: python3 is required (in Alpine: apk add python3)" >&2
    exit 2
fi
if [ ! -f "$TOKEN_FILE" ]; then
    echo "BLOCKED: token file missing: $TOKEN_FILE (run Settings → Copy setup command first)" >&2
    exit 2
fi

cat > "$CLI" <<'PY'
import http.client, json, os, sys, socket

TOKEN_FILE = os.environ["RUSTY_MCP_TOKEN_FILE"]
HOST = os.environ.get("RUSTY_MCP_HOST", "127.0.0.1")
PORT = int(os.environ.get("RUSTY_MCP_PORT", "8765"))
PATH = os.environ.get("RUSTY_MCP_PATH", "/mcp")
PREFIX = os.path.dirname(PATH)
if PREFIX == "/":
    PREFIX = ""

def token():
    # Token-only file; never strip (must not invent/remove bytes) and never print.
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
        c = http.client.HTTPConnection(HOST, PORT, timeout=15)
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
                       "clientInfo": {"name": "rusty-manual-m2a", "version": "0.1"}},
        }), auth="token")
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
            }), auth="token", session=self.session)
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
        r4 = request("POST", PATH, "{}", token_value="wrong-token-manual-m2a")
        r5 = request("POST", PATH, "{}", auth="raw-basic")
        codes = [r1[0], r2[0], r3[0], r4[0], r5[0]]
        print(f"POST /nope={r1[0]} GET /mcp={r2[0]} missing={r3[0]} invalid={r4[0]} malformed={r5[0]}")
        return 0 if codes == [404, 405, 401, 401, 401] else 1
    if cmd == "projects":
        ok, sc, err = cli.call("list_projects")
        if not ok:
            print("ERROR " + str(err))
            return 1
        names = sorted(p.get("name", "") for p in sc.get("projects", []))
        for n in names:
            print(n)
        return 0
    if cmd == "exists":
        ok, sc, err = cli.call("list_projects")
        if not ok:
            print("error")
            return 2
        name = sys.argv[2] if len(sys.argv) > 2 else ""
        names = {p.get("name", "") for p in sc.get("projects", [])}
        print("yes" if name in names else "no")
        return 0
    if cmd == "error_code":
        ok, sc, err = cli.call(sys.argv[2], parse_args(sys.argv[3]) if len(sys.argv) > 3 else {})
        if ok:
            print("ok")
            return 0
        code = (sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else None
        # Always exit 0: callers capture the printed code and use `|| echo error` only
        # for process/connection failures. Returning 1 here used to append a second
        # line ("error") to the captured value and make M2-29L look FAIL.
        print(code or str(err).split(":", 1)[0] or "error")
        return 0
    if cmd == "create":
        return tool_out(cli, "create_project", {"name": sys.argv[2], "template": "terminal"})
    if cmd == "write":
        content = open(sys.argv[4], "r", encoding="utf-8").read()
        return tool_out(cli, "write_file", {"project": sys.argv[2], "path": sys.argv[3], "content": content})
    if cmd == "tree":
        ok, sc, err = cli.call("file_tree", {"project": sys.argv[2], "offset": 0, "limit": 1000})
        if not ok:
            print("ERROR " + str((sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else err))
            return 1
        paths = sorted(e.get("path", "") for e in sc.get("entries", []))
        for p in paths:
            print(p)
        return 0
    if cmd == "busy_query":
        proj = sys.argv[2] if len(sys.argv) > 2 else ""
        code, data, _ = request("POST", PREFIX + "/test/fixture", json.dumps(
            {"action": "busy_query", "project": proj}))
        if code != 200:
            print(f"error-http={code}")
            return 1
        try:
            obj = json.loads(data)
            active = obj.get("active")
            print(active if active else "none")
            return 0
        except Exception:
            print("error-json")
            return 1
    if cmd == "fixture_release":
        request("POST", PREFIX + "/test/fixture", json.dumps(
            {"action": "busy_release", "project": sys.argv[2]}))
        return 0
    print("unknown-command")
    return 2

if __name__ == "__main__":
    sys.exit(main())
PY
export RUSTY_MCP_TOKEN_FILE="$TOKEN_FILE"

echo "Rusty MCP guided manual checks (M2-31, M2-29L live busy)"
echo "Environment: $(uname -a 2>/dev/null || echo unknown)"
echo "uid=$(id -u 2>/dev/null || echo unknown)"

# ---------------------------------------------------------------------------------
# Trigger non-2xx and auth failures so the status screen has fresh rows
# ---------------------------------------------------------------------------------
TRIGGER_SUMMARY=$(python3 "$CLI" trigger_non2xx 2>/dev/null || true)
echo "  triggered: ${TRIGGER_SUMMARY:-failed}"
raw "M2-31 triggered requests" "${TRIGGER_SUMMARY:-failed} (expected POST /nope=404 GET /mcp=405 missing=401 invalid=401 malformed=401)"

# ---------------------------------------------------------------------------------
# M2-31: status screen + Copy report paste + token redaction
# ---------------------------------------------------------------------------------
echo
echo "TAP NOW: in Rusty open Settings → MCP status / report. Check that the report shows"
echo "         recent non-2xx rows (POST /nope status=404, GET /mcp status=405,"
echo "         POST /mcp status=401) and auth: missing/invalid/malformed counts + timestamps."
echo "         Then tap Copy report, return here, paste the copied report, and type END."
PASTE="$TMP/m31.paste"
: > "$PASTE"
while IFS= read -r P_LINE; do
    P_LINE=$(printf '%s' "$P_LINE" | tr -d '\r')
    if [ "$P_LINE" = "END" ]; then break; fi
    printf '%s\n' "$P_LINE" >> "$PASTE"
done
PASTE_LINES=$(wc -l < "$PASTE" 2>/dev/null | tr -d ' ')
PASTE_LINES=${PASTE_LINES:-0}
raw "M2-31 paste" "lines=$PASTE_LINES (content intentionally not copied to this report)"

M31_CHECK_OK=0
if python3 - "$PASTE" "$TOKEN_FILE" > "$TMP/m31.check" <<'PY'
import sys, re
paste_path, token_path = sys.argv[1], sys.argv[2]
text = open(paste_path, "r", encoding="utf-8", errors="replace").read()
tok_raw = open(token_path, "rb").read()
tok_str = tok_raw.decode("utf-8", "replace")
token_occurrences = text.count(tok_str) if tok_str else -1
token_file_occurrences = text.encode("utf-8", "replace").count(tok_raw) if tok_raw else -1

def found(pattern):
    return re.search(pattern, text) is not None

checks = {
    "auth_missing": found(r"(?m)^auth:.*missing=[1-9]\d*.*last=\d"),
    "auth_invalid": found(r"(?m)^auth:.*invalid=[1-9]\d*.*last=\d"),
    "auth_malformed": found(r"(?m)^auth:.*malformed=[1-9]\d*.*last=\d"),
    "non2xx_post_nope_404": found(r"(?m)^\s*-\s+\d+\s+POST\s+/nope\s+status=404\b"),
    "non2xx_get_mcp_405": found(r"(?m)^\s*-\s+\d+\s+GET\s+/mcp\s+status=405\b"),
    "non2xx_post_mcp_401": found(r"(?m)^\s*-\s+\d+\s+POST\s+/mcp\s+status=401\b"),
    "non2xx_section": found(r"(?m)^non-2xx responses:\s*\d+"),
}
missing = [k for k, v in checks.items() if not v]
tokens_ok = token_occurrences == 0 and token_file_occurrences == 0
passed = len(missing) == 0 and tokens_ok
print(
    f"sections_ok={'yes' if not missing else 'no'} missing={','.join(missing) if missing else 'none'} "
    f"token_occurrences={token_occurrences} token_file_content_occurrences={token_file_occurrences} "
    f"pass={'yes' if passed else 'no'}"
)
sys.exit(0 if passed else 1)
PY
then
    M31_CHECK_OK=1
fi
M31_CHECK=$(tr '\n' ' ' < "$TMP/m31.check")
raw "M2-31 report verification" "$M31_CHECK"

printf 'Does the status screen show the new non-2xx rows and auth missing/invalid counts? y/n: '
M31_ANSWER=""
read -r M31_ANSWER || M31_ANSWER=""
M31_ANSWER=$(printf '%s' "$M31_ANSWER" | tr -d ' \r\n' | tr 'YN' 'yn')
raw "M2-31 user confirmation" "status_screen_correct=${M31_ANSWER:-none}"

if [ "$M31_CHECK_OK" = "1" ] && [ "$M31_ANSWER" = "y" ]; then
    M31_STATUS="PASS"
fi
M31_SUMMARY="$M31_CHECK user_confirm=${M31_ANSWER:-none} paste_lines=$PASTE_LINES triggered=[${TRIGGER_SUMMARY:-failed}]"
record "M2-31" "$M31_STATUS" "status screen shows non-2xx method/path + auth counts; Copy report redacts token" "$M31_SUMMARY"

# ---------------------------------------------------------------------------------
# M2-29L: live busy check with a real throwaway project running an infinite loop
# ---------------------------------------------------------------------------------
PROJECT="mcp_test_$(date +%s 2>/dev/null || echo $$)"
[ "$(python3 "$CLI" exists "$PROJECT" 2>/dev/null || echo error)" = "yes" ] && PROJECT="${PROJECT}_$$"

echo
echo "Live busy check: preparing throwaway project $PROJECT ..."
raw "M2-29L project" "$PROJECT"

if python3 "$CLI" create "$PROJECT" > "$TMP/create.out" 2>&1; then
    CREATED_OK=1
else
    CREATED_OK=0
fi
raw "M2-29L create_project" "$(cat "$TMP/create.out" 2>/dev/null || true)"

if [ "$CREATED_OK" = "1" ]; then
    printf 'fn main() {\n    loop {\n        std::thread::sleep(std::time::Duration::from_millis(500));\n    }\n}\n' > "$TMP/main.rs"
    python3 "$CLI" write "$PROJECT" "src/main.rs" "$TMP/main.rs" > "$TMP/write.out" 2>&1 || true
    raw "M2-29L write_file src/main.rs" "$(cat "$TMP/write.out" 2>/dev/null || true)"
    python3 "$CLI" write "$PROJECT" "src/live.rs" "$TMP/main.rs" > "$TMP/write2.out" 2>&1 || true

    python3 "$CLI" tree "$PROJECT" > "$TMP/tree.before" 2>&1 || true
    python3 "$CLI" projects > "$TMP/projects.before" 2>&1 || true
    raw "M2-29L file_tree before" "$(tr '\n' ',' < "$TMP/tree.before")"
    raw "M2-29L list_projects before contains project" "$(grep -Fx "$PROJECT" "$TMP/projects.before" >/dev/null 2>&1 && echo yes || echo no)"

    echo
    echo "TAP NOW: in Rusty open project $PROJECT and tap \"Save & Run\" once."
    echo "         Wait until it is running (the program loops forever). Do not tap Stop yet."
    echo "         Polling project busy state every second..."
    WAIT_S="${RUSTY_MCP_M2A_BUSY_WAIT:-600}"
    B_END=$(( $(date +%s) + WAIT_S ))
    BUSY_KIND="none"
    while [ "$(date +%s)" -lt "$B_END" ]; do
        BUSY_KIND=$(python3 "$CLI" busy_query "$PROJECT" 2>/dev/null || echo error)
        case "$BUSY_KIND" in
            build|terminal|graphics) break ;;
            *) BUSY_KIND="none"; sleep 1 ;;
        esac
    done
    raw "M2-29L busy observed" "kind=$BUSY_KIND"

    if [ "$BUSY_KIND" != "none" ]; then
        DEL_PROJ=$(python3 "$CLI" error_code delete_project "{\"name\":\"$PROJECT\"}" 2>/dev/null || echo error)
        REN_FILE=$(python3 "$CLI" error_code rename_file "{\"project\":\"$PROJECT\",\"from\":\"src/live.rs\",\"to\":\"src/live2.rs\"}" 2>/dev/null || echo error)
        DEL_FILE=$(python3 "$CLI" error_code delete_file "{\"project\":\"$PROJECT\",\"path\":\"src/live.rs\"}" 2>/dev/null || echo error)
        KIND_AFTER=$(python3 "$CLI" busy_query "$PROJECT" 2>/dev/null || echo error)
        python3 "$CLI" tree "$PROJECT" > "$TMP/tree.busy" 2>&1 || true
        python3 "$CLI" projects > "$TMP/projects.busy" 2>&1 || true
        tree_same="no"; cmp -s "$TMP/tree.before" "$TMP/tree.busy" && tree_same="yes"
        list_same="no"; cmp -s "$TMP/projects.before" "$TMP/projects.busy" && list_same="yes"
        raw "M2-29L busy attempts" "delete_project=$DEL_PROJ rename_file=$REN_FILE delete_file=$DEL_FILE busy_kind=$BUSY_KIND->$KIND_AFTER tree_same=$tree_same list_same=$list_same"
        raw "M2-29L file_tree during busy" "$(tr '\n' ',' < "$TMP/tree.busy")"
        raw "M2-29L list_projects during busy matches before" "$list_same"

        echo
        echo "TAP NOW: in Rusty tap Stop to stop the running program."
        echo "         Waiting for the project to become idle..."
        IDLE_OK=0
        I_END=$(( $(date +%s) + 180 ))
        while [ "$(date +%s)" -lt "$I_END" ]; do
            CUR=$(python3 "$CLI" busy_query "$PROJECT" 2>/dev/null || echo error)
            if [ "$CUR" = "none" ]; then IDLE_OK=1; break; fi
            sleep 1
        done
        raw "M2-29L idle after Stop" "idle=$IDLE_OK last=$CUR"

        DEL_AFTER="not-run"
        ABSENT_AFTER="no"
        if [ "$IDLE_OK" = "1" ]; then
            DEL_AFTER=$(python3 "$CLI" error_code delete_project "{\"name\":\"$PROJECT\"}" 2>/dev/null || echo error)
            EX_AFTER=$(python3 "$CLI" exists "$PROJECT" 2>/dev/null || echo error)
            if [ "$EX_AFTER" = "no" ]; then ABSENT_AFTER="yes"; fi
        fi
        raw "M2-29L idle delete" "delete_project=$DEL_AFTER absent_after=$ABSENT_AFTER"

        PASSED=0
        if [ "$DEL_PROJ" = "project_busy" ] && [ "$REN_FILE" = "project_busy" ] \
            && [ "$DEL_FILE" = "project_busy" ] && [ "$tree_same" = "yes" ] \
            && [ "$list_same" = "yes" ] && [ "$IDLE_OK" = "1" ] \
            && [ "$DEL_AFTER" = "ok" ] && [ "$ABSENT_AFTER" = "yes" ]; then
            PASSED=1
        fi
        M29L_SUMMARY="project=$PROJECT busy_kind=$BUSY_KIND delete_project=$DEL_PROJ rename_file=$REN_FILE delete_file=$DEL_FILE tree_same=$tree_same list_same=$list_same idle=$IDLE_OK idle_delete=$DEL_AFTER absent_after=$ABSENT_AFTER"
        if [ "$PASSED" = "1" ]; then M29L_STATUS="PASS"; else M29L_STATUS="FAIL"; fi
    else
        M29L_SUMMARY="project=$PROJECT busy-not-observed-within=${WAIT_S}s (was Save & Run tapped? toolchain installed?)"
        M29L_STATUS="FAIL"
    fi
else
    M29L_SUMMARY="project=$PROJECT create_project failed: $(tr '\n' ' ' < "$TMP/create.out" 2>/dev/null | cut -c1-300)"
    M29L_STATUS="FAIL"
fi

# Cleanup must delete the throwaway project if still present and assert it is gone.
cleanup_project
if [ "$CLEANUP_ASSERT" != "gone" ]; then
    M29L_STATUS="FAIL"
fi
M29L_SUMMARY="$M29L_SUMMARY cleanup=$CLEANUP_ASSERT"
record "M2-29L" "$M29L_STATUS" "live busy: delete/rename project_busy with no change; idle delete succeeds; cleanup asserted" "$M29L_SUMMARY"

write_report
echo
echo "report=$REPORT"
echo "M2-31=$M31_STATUS M2-29L=$M29L_STATUS cleanup=$CLEANUP_ASSERT"
if [ "$M31_STATUS" = "PASS" ] && [ "$M29L_STATUS" = "PASS" ] && [ "$CLEANUP_ASSERT" = "gone" ]; then
    exit 0
else
    exit 1
fi
