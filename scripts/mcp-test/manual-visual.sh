#!/bin/sh
# Rusty visual stability checklist (state-driven; taps + visual observation only).
# Drives AI MCP edits while the editor is open, checks editor bounds/content via
# /test/ui, and asks short y/n visual questions. Never prints the token.
set -u

ROOT=$(cd "$(dirname "$0")/../.." 2>/dev/null && pwd || pwd)
TOKEN_FILE="${RUSTY_MCP_TOKEN_FILE:-${HOME}/.rusty-mcp-token}"
REPORT_DIR="${RUSTY_MCP_REPORT_DIR:-$PWD}"
mkdir -p "$REPORT_DIR" 2>/dev/null || REPORT_DIR="$PWD"
TS=$(date -u +%Y%m%d-%H%M%S 2>/dev/null || echo unknown)
REPORT="$REPORT_DIR/mcp-manual-visual-$TS.md"
TMP=$(mktemp -d 2>/dev/null || { d=".mcp-visual.$$"; mkdir -p "$d" && echo "$d"; })
ROWS="$TMP/rows.md"; RAW="$TMP/raw.md"; : > "$ROWS"; : > "$RAW"
CLI="$TMP/cli.py"; PROJECT=""; CLEANUP_ASSERT="not-run"
VIS1="FAIL"; VIS2="FAIL"; VIS3="FAIL"
SS1=""; SS2=""; SS3=""

remove_project() {
    if [ -n "$PROJECT" ] && [ -f "$CLI" ] && [ -f "$TOKEN_FILE" ]; then
        python3 "$CLI" call stop "{\"project\":\"$PROJECT\"}" >/dev/null 2>&1 || true
        python3 "$CLI" call delete_project "{\"name\":\"$PROJECT\"}" >/dev/null 2>&1 || true
        EX=$(python3 "$CLI" exists "$PROJECT" 2>/dev/null || echo error)
        if [ "$EX" = "no" ]; then CLEANUP_ASSERT="gone"; else CLEANUP_ASSERT="leftover:$PROJECT"; fi
        PROJECT=""
    fi
}
cleanup() {
    remove_project
    rm -rf "$TMP" 2>/dev/null || true
}
trap cleanup 0 2 15
record() { printf '| %s | %s | %s | %s |\n' "$1" "$2" "$3" "$4" >> "$ROWS"; printf '[%s] %s: %s (%s)\n' "$2" "$1" "$3" "$4"; }
raw() { printf '\n### %s\n```\n%s\n```\n' "$1" "$2" >> "$RAW"; }
ask_yn() { printf '%s y/n: ' "$1" >&2; A=""; read -r A || A=""; A=$(printf '%s' "$A" | tr -d ' \r\n' | tr 'YN' 'yn'); [ -n "$A" ] || A="n"; printf '%s' "$A"; }
write_report() {
    {
        printf '# Rusty visual update manual report\n\n'
        printf -- '- timestamp: %s\n' "$TS"
        printf -- '- uname: %s\n' "$(uname -a 2>/dev/null || echo unknown)"
        printf -- '- token: never printed or included by this script\n'
        printf -- '- cleanup assertion: %s\n\n' "$CLEANUP_ASSERT"
        printf '| check | status | description | evidence |\n|---|---|---|---|\n'
        cat "$ROWS"
        printf '\n## Raw evidence\n%s\n' "$(cat "$RAW")"
        printf '\n## Summary\n\nVIS-M1=%s VIS-M2=%s VIS-M3=%s cleanup=%s\n' "$VIS1" "$VIS2" "$VIS3" "$CLEANUP_ASSERT"
        if [ "$VIS1" = "PASS" ] && [ "$VIS2" = "PASS" ] && [ "$VIS3" = "PASS" ] && [ "$CLEANUP_ASSERT" = "gone" ]; then
            printf '\nRESULT: PASS (all visual rows)\n'
        else
            printf '\nRESULT: FAIL (see rows)\n'
        fi
    } > "$REPORT"
}
if ! command -v python3 >/dev/null 2>&1 || ! command -v curl >/dev/null 2>&1; then
    echo "BLOCKED: curl and python3 are required (in Alpine: apk add curl python3)" >&2; exit 2
fi
if [ ! -f "$TOKEN_FILE" ]; then echo "BLOCKED: token file missing: $TOKEN_FILE" >&2; exit 2; fi
PF=$(sh "$ROOT/scripts/mcp-test/preflight.sh" "$TOKEN_FILE" "${RUSTY_MCP_URL:-http://127.0.0.1:8765/mcp}" 2>/dev/null || echo 000)
if [ "$PF" = "401" ]; then echo "BLOCKED: token file is stale (401). Tap Settings → AI access (MCP) → Copy setup command, paste it in the terminal, then rerun." >&2; exit 2; fi
if [ "$PF" = "000" ]; then echo "BLOCKED: MCP server not reachable (enable AI access MCP in Settings)." >&2; exit 2; fi

cat > "$CLI" <<'PY'
import http.client, json, os, sys, time
TOKEN_FILE = os.environ["RUSTY_MCP_TOKEN_FILE"]
HOST = os.environ.get("RUSTY_MCP_HOST", "127.0.0.1")
PORT = int(os.environ.get("RUSTY_MCP_PORT", "8765"))
PATH = "/mcp"; PREFIX = ""
def tok(): return open(TOKEN_FILE, "rb").read().decode().strip()
def req(method, path, body=None, session=None):
    h = {"Content-Type":"application/json","Accept":"application/json","Authorization":"Bearer "+tok()}
    if session: h["Mcp-Session-Id"] = session
    try:
        c = http.client.HTTPConnection(HOST, PORT, timeout=30)
        c.request(method, path, body=body, headers=h)
        r = c.getresponse(); d = r.read().decode("utf-8","replace"); hs = {k.lower():v for k,v in r.getheaders()}; c.close()
        return r.status, d, hs
    except Exception as e:
        return None, repr(e), {}
class C:
    def __init__(self): self.session = None; self.serial = 0
    def init(self):
        code, data, hs = req("POST", PATH, json.dumps({"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"rusty-manual-visual","version":"0.1"}}}))
        if code != 200: return False, f"http={code}"
        self.session = hs.get("mcp-session-id"); return self.session is not None, "ok"
    def call(self, tool, args=None):
        if not self.session:
            ok, why = self.init()
            if not ok: return False, None, why
        for a in (0,1):
            self.serial += 1
            code, data, _ = req("POST", PATH, json.dumps({"jsonrpc":"2.0","id":self.serial,"method":"tools/call","params":{"name":tool,"arguments":args or {}}}), self.session)
            if code == 404 and a == 0:
                ok, why = self.init()
                if not ok: return False, None, why
                continue
            break
        if code != 200: return False, None, f"http={code}"
        try: obj = json.loads(data)
        except Exception: return False, None, "bad-json"
        res = obj.get("result")
        if not isinstance(res, dict): return False, None, "no-result"
        sc = res.get("structuredContent") or {}
        if res.get("isError"): return False, sc, ((sc.get("error") or {}).get("code") or "error")
        return True, sc, None
def ui_fetch():
    code, data, _ = req("POST", "/test/ui", "{}")
    if code != 200: return None
    try: return json.loads(data)
    except Exception: return None
def cmd():
    c = C(); what = sys.argv[1] if len(sys.argv) > 1 else ""
    if what == "fixture_mode":
        code, _, _ = req("POST", "/test/fixture", json.dumps({"action":"busy_query","project":"__probe__"}))
        print("on" if code == 200 else "off" if code == 404 else f"other-http={code}"); return 0
    if what == "banner":
        code, _, _ = req("POST", "/test/fixture", json.dumps({"action":"set_banner","text":sys.argv[2] if len(sys.argv)>2 else ""}))
        return 0 if code == 200 else 1
    if what == "call":
        ok, sc, err = c.call(sys.argv[2], json.loads(sys.argv[3]) if len(sys.argv)>3 else {})
        print(json.dumps(sc if ok else {"error": err}, separators=(",",":"))); return 0 if ok else 1
    if what == "exists":
        ok, sc, _ = c.call("list_projects")
        if not ok: print("error"); return 2
        names = {p.get("name","") for p in sc.get("projects",[])}
        print("yes" if sys.argv[2] in names else "no"); return 0
    if what == "ui_wait":
        timeout = float(sys.argv[2]); conds = sys.argv[3:]; end = time.monotonic()+timeout
        def field(s,k): return s.get({"content":"editorContent","project":"editorProject","file":"editorFile"}.get(k,k))
        def okc(s, cond):
            if cond.startswith("fileHas="):
                return cond.split("=",1)[1] in (s.get("editorFiles") or [])
            if cond.startswith("fileNot="):
                return cond.split("=",1)[1] not in (s.get("editorFiles") or [])
            if "~" in cond:
                k,v = cond.split("~",1); return v in str(field(s,k) or "")
            if "=" in cond:
                k,v = cond.split("=",1); a = field(s,k)
                if isinstance(a,bool): return a == (v.lower()=="true")
                return str(a) == v
            return False
        last = None
        while True:
            last = ui_fetch()
            if last is not None and all(okc(last, x) for x in conds):
                print("OK"); return 0
            if time.monotonic() >= end:
                print("TIMEOUT rise="+str((last or {}).get("appResumed"))+" screen="+str((last or {}).get("screen"))); return 1
            time.sleep(0.25)
    print("unknown"); return 2
sys.exit(cmd())
PY
export RUSTY_MCP_TOKEN_FILE="$TOKEN_FILE"
echo "Rusty visual update manual pass"
echo "Environment: $(uname -a 2>/dev/null || echo unknown)"

echo
echo "TAP NOW: Rusty → Settings → AI access (MCP) → turn ON \"MCP test mode\"."
END=$(($(date +%s) + 180)); FM="off"
while [ "$(date +%s)" -lt "$END" ]; do FM=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other); [ "$FM" = "on" ] && break; sleep 1; done
if [ "$FM" != "on" ]; then echo "FAIL: MCP test mode not enabled." >&2; write_report; exit 1; fi

PROJECT="ui_visual_$(date +%s 2>/dev/null || echo $$)"
python3 "$CLI" call create_project "{\"name\":\"$PROJECT\",\"template\":\"terminal\"}" >/dev/null 2>&1 || true
python3 "$CLI" call write_file "{\"project\":\"$PROJECT\",\"path\":\"src/main.rs\",\"content\":\"fn main() {\\n    println!(\\\"UI_VISUAL_0\\\");\\n}\\n\"}" >/dev/null 2>&1 || true
python3 "$CLI" banner "TAP: go Home and open project $PROJECT" >/dev/null 2>&1 || true
echo "TAP NOW: go Back to Home (if needed) and open project $PROJECT in Rusty."
if ! python3 "$CLI" ui_wait 180 "screen=editor" "editorProject=$PROJECT" > "$TMP/open.out" 2>&1; then
    record "VIS-M1" "FAIL" "AI edits while editor open: no flicker/jump/scroll loss" "editor did not open: $(cat "$TMP/open.out")"
    write_report; echo "report=$REPORT"; exit 1
fi
python3 "$CLI" banner "UI VISUAL: watch the editor while AI edits it" >/dev/null 2>&1 || true
sleep 1
# AI activity: repeated writes + patch-like edits + create/rename while user watches.
for k in 1 2 3 4 5 6; do
    python3 "$CLI" call write_file "{\"project\":\"$PROJECT\",\"path\":\"src/main.rs\",\"content\":\"fn main() {\\n    println!(\\\"UI_VISUAL_$k\\\");\\n}\\n\"}" >/dev/null 2>&1 || true
    python3 "$CLI" call list_projects >/dev/null 2>&1 || true
    python3 "$CLI" ui_wait 10 "content~UI_VISUAL_$k" >/dev/null 2>&1 || true
    sleep 0.25
done
python3 "$CLI" call create_file "{\"project\":\"$PROJECT\",\"path\":\"src/visual_extra.rs\",\"content\":\"fn extra() {}\\n\"}" >/dev/null 2>&1 || true
python3 "$CLI" call write_file "{\"project\":\"$PROJECT\",\"path\":\"src/visual_extra.rs\",\"content\":\"fn extra() { let _ = 1; }\\n\"}" >/dev/null 2>&1 || true
python3 "$CLI" call rename_file "{\"project\":\"$PROJECT\",\"from\":\"src/visual_extra.rs\",\"to\":\"src/visual_moved.rs\"}" >/dev/null 2>&1 || true
python3 "$CLI" call write_file "{\"project\":\"$PROJECT\",\"path\":\"src/main.rs\",\"content\":\"fn main() {\\n    println!(\\\"UI_VISUAL_FINAL\\\");\\n}\\n\"}" >/dev/null 2>&1 || true
python3 "$CLI" ui_wait 15 "content~UI_VISUAL_FINAL" "fileHas=src/visual_moved.rs" > "$TMP/final.out" 2>&1 || true
FINAL_OK=$(grep -c '^OK' "$TMP/final.out" 2>/dev/null || true)
A1=$(ask_yn "While AI edited the open file, did the editor stay stable (no flash/jump/cursor or scroll loss) and the AI chip/nav not shift?")
if [ "$FINAL_OK" = "1" ] && [ "$A1" = "y" ]; then VIS1="PASS"; fi
SS1="ai_edits_reloaded=$FINAL_OK user=$A1"
raw "VIS-M1" "$SS1"; record "VIS-M1" "$VIS1" "AI edits while editor open: no flicker/jump/scroll loss; AI chip fixed slot" "$SS1"

# Theme/visual consistency walk: Back -> Home -> Settings -> Diagnostics -> Home.
python3 "$CLI" banner "TAP: Back to Home, then open Settings" >/dev/null 2>&1 || true
echo "TAP NOW: tap ← Back to Home, then open Settings."
python3 "$CLI" banner "TAP: open Settings, look at cards; then go Back and open Diagnostics" >/dev/null 2>&1 || true
echo "TAP NOW: open Settings and look at the cards/controls, then go Back and open Diagnostics."
python3 "$CLI" ui_wait 240 "screen=settings" > "$TMP/settings.out" 2>&1 || true
SET_OK=$(grep -c '^OK' "$TMP/settings.out" 2>/dev/null || true)
python3 "$CLI" ui_wait 240 "screen=diagnostics" > "$TMP/diag.out" 2>&1 || true
DIAG_OK=$(grep -c '^OK' "$TMP/diag.out" 2>/dev/null || true)
A2=$(ask_yn "Do Home/Editor/Settings/Diagnostics share one consistent modern look (theme, cards, spacing, typography, readable states)?")
if [ "$SET_OK" = "1" ] && [ "$DIAG_OK" = "1" ] && [ "$A2" = "y" ]; then VIS2="PASS"; fi
SS2="settings_seen=$SET_OK diagnostics_seen=$DIAG_OK user=$A2"
raw "VIS-M2" "$SS2"; record "VIS-M2" "$VIS2" "consistent modern visual system across screens (cards/typography/spacing/states)" "$SS2"

# Layout: editor with keyboard/landscape/large font.
python3 "$CLI" banner "TAP: Back Home, open project $PROJECT, tap editor; try rotation/keyboard" >/dev/null 2>&1 || true
echo "TAP NOW: go Back Home, open project $PROJECT, tap the editor (keyboard), and rotate the phone (optional: system large font scale). Check editor/controls/logs remain usable."
python3 "$CLI" ui_wait 180 "screen=home" >/dev/null 2>&1 || true
python3 "$CLI" ui_wait 180 "screen=editor" "editorProject=$PROJECT" > "$TMP/reopen.out" 2>&1 || true
REOPEN_OK=$(grep -c '^OK' "$TMP/reopen.out" 2>/dev/null || true)
A3=$(ask_yn "Are editor, Save/Run/Stop, snippets and logs usable in portrait/landscape, with the keyboard open, and with large font scale (no clipping/overlap)?")
if [ "$REOPEN_OK" = "1" ] && [ "$A3" = "y" ]; then VIS3="PASS"; fi
SS3="editor_reopened=$REOPEN_OK user=$A3"
raw "VIS-M3" "$SS3"; record "VIS-M3" "$VIS3" "portrait/landscape/keyboard/large-font layout usable; Save/Run separate; logs accessible" "$SS3"

python3 "$CLI" banner "TAP: Back to Home, Settings, turn OFF MCP test mode" >/dev/null 2>&1 || true
echo "TAP NOW: go Back to Home → Settings → AI access (MCP) and turn OFF \"MCP test mode\"."
END=$(($(date +%s) + 120)); FM_OFF="no"
while [ "$(date +%s)" -lt "$END" ]; do FM=$(python3 "$CLI" fixture_mode 2>/dev/null || echo other); if [ "$FM" = "off" ]; then FM_OFF="yes"; break; fi; sleep 1; done
remove_project
record "VIS-CLEANUP" "$([ "$CLEANUP_ASSERT" = "gone" ] && echo PASS || echo FAIL)" "visual test project cleaned up" "cleanup=$CLEANUP_ASSERT test_mode_off=$FM_OFF"
write_report
echo "report=$REPORT"
echo "VIS-M1=$VIS1 VIS-M2=$VIS2 VIS-M3=$VIS3 cleanup=$CLEANUP_ASSERT"
if [ "$VIS1" = "PASS" ] && [ "$VIS2" = "PASS" ] && [ "$VIS3" = "PASS" ] && [ "$CLEANUP_ASSERT" = "gone" ]; then exit 0; else exit 1; fi
