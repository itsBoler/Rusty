#!/usr/bin/env python3
# M6 automated hardening checks for scripts/mcp-test/run.sh all|m6 (cumulative M1..M6).
# Reads RUSTY_MCP_URL / RUSTY_MCP_TOKEN; never prints the token.
import http.client
import json
import os
import sys
import time
import urllib.parse

URL = os.environ.get("RUSTY_MCP_URL", "http://127.0.0.1:8765/mcp")
TOKEN = os.environ.get("RUSTY_MCP_TOKEN", "")
TOKEN_FILE = os.path.realpath(os.path.expanduser(os.environ.get("RUSTY_MCP_TOKEN_FILE") or "~/.rusty-mcp-token"))
if not TOKEN:
    print("RESULT\tM6-00\tFAIL\tmissing token in environment\t", flush=True)
    sys.exit(2)
u = urllib.parse.urlparse(URL)
HOST = u.hostname or "127.0.0.1"
PORT = u.port or 80
PATH = u.path or "/mcp"
PREFIX = os.path.dirname(PATH)
if PREFIX == "/":
    PREFIX = ""
REPO_ROOT = os.environ.get("RUSTY_REPO_ROOT") or os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))

EXPECTED_TOOLS = {
    "list_projects": "M1-03/M2-01",
    "create_project": "M2-01/M2-02",
    "open_project": "M2-01/M2-03",
    "import_project": "M2-04",
    "delete_project": "M2-01/M2-05",
    "file_tree": "M2-06",
    "read_file": "M2-07",
    "write_file": "M2-08",
    "patch_file": "M2-09/M2-10/M2-11",
    "create_file": "M2-12",
    "rename_file": "M2-13",
    "delete_file": "M2-14",
    "build": "M3a-01/M3a-06",
    "run": "M3a-03/M3a-05/M4-09",
    "stop": "M3a-04/M4-09/M5-07",
    "get_logs": "M3a-01/M5-10",
    "add_dependency": "M3a-07/M3a-08",
    "get_diagnostics_screen": "M3a-12",
    "get_cache_status": "M3a-12/M3a-15",
    "get_last_exits": "M3a-13",
    "get_toolchain_info": "M3a-13",
    "get_settings": "M3a-13/M6-04",
    "clear_build_cache": "M3a-14",
    "warm_up": "M3a-10/M3a-15",
    "get_diagnostics": "M3b-02/M3b-03",
    "complete": "M3b-05",
    "goto_definition": "M3b-07",
    "screenshot_graphics": "M4-02/M4-03",
    "get_frame_stats": "M4-08",
    "get_gfx_status": "M4-10",
    "list_benchmarks": "M5-01",
    "run_benchmark": "M5-02/M5-06/M5-07",
    "get_benchmark_result": "M5-04/M5-08",
}


def emit(cid, status, desc, evidence, raw=None):
    ev = str(evidence).replace("\t", " ").replace("\n", " ").replace("\r", " ")[:1800]
    print(f"RESULT\t{cid}\t{status}\t{desc}\t{ev}", flush=True)
    if raw is not None:
        r = str(raw).replace("\n", " ").replace("\r", " ")[:1500]
        print(f"RAW\t{cid}\t{r}", flush=True)


class Rpc:
    def __init__(self):
        self.session = None
        self.serial = 0
        self.reinits = 0
        self.tool_calls = 0

    def raw_post(self, path, body, method="POST", session=None, token="__default__", headers_extra=None, timeout=60):
        headers = {"Content-Type": "application/json", "Accept": "application/json"}
        use_token = TOKEN if token == "__default__" else token
        if use_token:
            headers["Authorization"] = "Bearer " + use_token
        if session:
            headers["Mcp-Session-Id"] = session
        if headers_extra:
            headers.update(headers_extra)
        try:
            c = http.client.HTTPConnection(HOST, PORT, timeout=timeout)
            data = body.encode() if isinstance(body, str) else body
            c.request(method, path, body=data, headers=headers)
            r = c.getresponse()
            raw = r.read()
            hdrs = {k.lower(): v for k, v in r.getheaders()}
            c.close()
            return r.status, raw.decode("utf-8", "replace"), hdrs
        except Exception as e:
            return None, repr(e), {}

    def rpc(self, method, params=None):
        if self.session is None:
            code, data, hdrs = self.raw_post(PATH, json.dumps({
                "jsonrpc": "2.0", "id": 1, "method": "initialize",
                "params": {"protocolVersion": "2025-11-25", "capabilities": {},
                           "clientInfo": {"name": "rusty-m6-test", "version": "0.1"}},
            }))
            if code != 200:
                return None, {"_http": code, "_body": data[:300]}
            self.session = hdrs.get("mcp-session-id")
        self.serial += 1
        code, data, _ = self.raw_post(PATH, json.dumps({
            "jsonrpc": "2.0", "id": 100 + self.serial, "method": method, "params": params or {},
        }), session=self.session)
        if code == 404:
            self.session = None
            self.reinits += 1
            return self.rpc(method, params)
        try:
            return code, json.loads(data)
        except Exception:
            return code, {"_body": data[:300]}

    def tool_full(self, name, args=None, timeout=600):
        self.tool_calls += 1
        self.serial += 1
        if self.session is None:
            code, data, hdrs = self.raw_post(PATH, json.dumps({
                "jsonrpc": "2.0", "id": 1, "method": "initialize",
                "params": {"protocolVersion": "2025-11-25", "capabilities": {},
                           "clientInfo": {"name": "rusty-m6-test", "version": "0.1"}},
            }))
            if code != 200:
                return False, None, [], f"init-http={code}"
            self.session = hdrs.get("mcp-session-id")
        code, data, _ = self.raw_post(PATH, json.dumps({
            "jsonrpc": "2.0", "id": 100 + self.serial, "method": "tools/call",
            "params": {"name": name, "arguments": args or {}},
        }), session=self.session, timeout=timeout)
        if code == 404:
            self.session = None
            self.reinits += 1
            return self.tool_full(name, args, timeout)
        if code != 200:
            return False, None, [], f"http={code}"
        try:
            obj = json.loads(data)
        except Exception:
            return False, None, [], "bad-json"
        result = obj.get("result")
        if not isinstance(result, dict):
            err = obj.get("error") or {}
            return False, None, [], f"{err.get('code')}:{err.get('message')}"
        sc = result.get("structuredContent") or {}
        content = result.get("content") or []
        if result.get("isError"):
            err = sc.get("error") or {}
            return False, sc, content, f"{err.get('code')}:{err.get('message')}"
        return True, sc, content, None

    def ok(self, name, args=None, timeout=600):
        ok, sc, _, err = self.tool_full(name, args, timeout)
        if not ok:
            raise RuntimeError(f"{name} failed: {err}")
        return sc

    def code(self, name, args=None):
        ok, sc, _, err = self.tool_full(name, args)
        if ok:
            return None, None
        code = (sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else None
        return code or (err or "error").split(":", 1)[0], (sc or {}).get("error") if isinstance(sc, dict) else None

    def fixture(self, payload):
        code, data, _ = self.raw_post(PREFIX + "/test/fixture", json.dumps(payload))
        parsed = None
        try:
            parsed = json.loads(data)
        except Exception:
            pass
        return code == 200, code, parsed

    def status(self):
        code, data, _ = self.raw_post(PREFIX + "/test/status", "{}")
        if code != 200:
            return None, f"http={code}"
        try:
            return json.loads(data), None
        except Exception:
            return None, "bad-json"


def wait_job(rpc, job_id, timeout=600, poll=0.4):
    end = time.monotonic() + timeout
    last = {}
    while True:
        try:
            last = rpc.ok("get_logs", {"jobId": job_id, "offset": 0, "limit": 1000})
        except Exception as e:
            last = {"status": "error", "error": str(e)}
        if last.get("status") in ("succeeded", "failed", "cancelled", "stopped"):
            return last, "terminal"
        if time.monotonic() >= end:
            return last, "timeout"
        time.sleep(poll)


def logs_text(job):
    lines = (job.get("logs") or {}).get("lines") or []
    return "\n".join(x.get("text", "") for x in lines)


def first_result(job):
    return ((job.get("benchmark") or {}).get("results") or [{}])[0]


def wait_busy_free(rpc, project, timeout=4.0):
    end = time.monotonic() + timeout
    last = None
    while True:
        try:
            _, _, bq = rpc.fixture({"action": "busy_query", "project": project})
            last = (bq or {}).get("active")
        except Exception:
            last = "error"
        if last is None:
            return True
        if time.monotonic() >= end:
            return False
        time.sleep(0.15)


def main():
    rpc = Rpc()
    created = []
    suffix = str(time.time_ns())
    start_projects = set()

    def ensure_project(name, template, main_rs=None):
        ok, sc, _, err = rpc.tool_full("create_project", {"name": name, "template": template})
        if ok:
            created.append(sc["project"]["name"])
        elif (sc or {}).get("error", {}).get("code") != "project_exists":
            raise RuntimeError(f"create_project {name} failed: {err}")
        if main_rs is not None:
            rpc.ok("write_file", {"project": name, "path": "src/main.rs", "content": main_rs})

    def build_project(name, timeout=600):
        res = rpc.ok("build", {"project": name})
        job, why = wait_job(rpc, res["jobId"], timeout)
        return why != "timeout" and job.get("status") == "succeeded" and (job.get("build") or {}).get("success") is True, job

    try:
        rpc.status()  # ensure session/init before fixtures
        start_projects = {p.get("name") for p in rpc.ok("list_projects").get("projects", [])}
        ks_ok, ks_code, _ = rpc.fixture({"action": "keep_screen_on"})

        # --- M6-04 hardening API/state: session log, settings/config, redaction ----
        try:
            settings = rpc.ok("get_settings")
            rpc.ok("list_projects")
            rpc.ok("list_benchmarks")
            rpc.ok("get_gfx_status")
            st, serr = rpc.status()
            calls = (st or {}).get("calls") or []
            sessions = (st or {}).get("sessions") or []
            report = (st or {}).get("report") or ""
            tool_names = [c.get("tool") for c in calls]
            call_shape = bool(calls) and all(
                all(k in c for k in ("id", "timestampMs", "tool", "ok", "durationMs", "argsSummary", "error"))
                for c in calls
            )
            session_shape = bool(sessions) and all(
                "clientName" in s and "lastSeenMs" in s and "active" in s for s in sessions
            )
            recent_ok = all(t in tool_names for t in ("list_projects", "list_benchmarks", "get_gfx_status"))
            settings_ok = (
                isinstance(settings.get("mcpConfiguredPort"), int)
                and 1024 <= settings.get("mcpConfiguredPort") <= 65535
                and settings.get("mcpFixedPort") == settings.get("mcpConfiguredPort")
                and settings.get("mcpPortRange") == "1024-65535"
                and "mcpPort" in settings
                and "mcpReselected" in settings
            )
            report_ok = (
                "Rusty MCP status report" in report
                and "summary:" in report
                and "tool calls:" in report
                and "port:" in report
                and "sessions:" in report
            )
            blob = json.dumps(st or {}) + json.dumps(settings)
            token_file_val = open(TOKEN_FILE, "rb").read().decode("utf-8").strip() if os.path.isfile(TOKEN_FILE) else TOKEN
            redacted = (
                (not TOKEN or TOKEN not in blob)
                and (not token_file_val or token_file_val not in blob)
                and "/data/user/0/org.rusty.app" not in blob
                and "/public/.rusty-mcp-token" not in blob
            )
            passed = (
                st is not None and call_shape and session_shape and recent_ok
                and settings_ok and report_ok and redacted
                and st.get("aiActive") is True and isinstance(st.get("activeCalls"), list)
            )
            emit("M6-04", "PASS" if passed else "FAIL",
                 "M6 hardening state: session log + settings port config + redacted report (no token/paths)",
                 f"status_err={serr} calls={len(calls)} sessions={len(sessions)} call_shape={call_shape} session_shape={session_shape} recent={recent_ok} settings={settings_ok} report={report_ok} redacted={redacted} aiActive={(st or {}).get('aiActive')} configuredPort={settings.get('mcpConfiguredPort')}")
        except Exception as e:
            emit("M6-04", "FAIL", "M6 hardening state/session log/settings port config", repr(e))

        # --- M6-03 full tool matrix ------------------------------------------------
        try:
            code, obj = rpc.rpc("tools/list", {})
            tools = obj.get("result", {}).get("tools", []) if isinstance(obj, dict) else []
            listed = {t.get("name"): t for t in tools if isinstance(t, dict)}
            expected = set(EXPECTED_TOOLS.keys())
            got = set(listed.keys())
            missing = sorted(expected - got)
            extra = sorted(got - expected)
            schemas_ok = all(
                isinstance(t.get("description"), str) and len(t.get("description", "")) > 5
                and isinstance(t.get("inputSchema"), dict)
                and t.get("inputSchema", {}).get("type") == "object"
                for t in listed.values()
            )
            unmapped = sorted(name for name in expected if not EXPECTED_TOOLS.get(name))
            smokes = []
            for tool, args in (
                ("list_projects", {}),
                ("get_settings", {}),
                ("get_cache_status", {}),
                ("get_last_exits", {}),
                ("get_toolchain_info", {}),
                ("get_diagnostics_screen", {}),
                ("get_gfx_status", {}),
                ("list_benchmarks", {}),
            ):
                ok, _, _, err = rpc.tool_full(tool, args)
                smokes.append(f"{tool}={ok}")
                if not ok:
                    smokes[-1] += f"({err})"
            smoke_ok = all(x.endswith("=True") for x in smokes)
            passed = code == 200 and not missing and not extra and schemas_ok and not unmapped and smoke_ok
            emit("M6-03", "PASS" if passed else "FAIL",
                 "full tool matrix: tools/list has all 33 expected tools mapped + schema-valid + smoke calls",
                 f"count={len(got)} missing={missing} extra={extra} schemas={schemas_ok} unmapped={unmapped} smoke={','.join(smokes)}")
        except Exception as e:
            emit("M6-03", "FAIL", "full tool matrix", repr(e))

        # --- M6-05 error-message pass ---------------------------------------------
        try:
            err_proj = "m6_err_" + suffix
            ensure_project(err_proj, "terminal")
            tool_cases = [
                ("create_project", {}, "invalid_argument"),
                ("create_project", {"name": err_proj + "_x", "template": "bogus"}, "invalid_argument"),
                ("read_file", {"project": err_proj + "_missing", "path": "src/main.rs"}, "project_not_found"),
                ("read_file", {"project": err_proj, "path": "../escape.rs"}, "path_escape"),
                ("delete_file", {"project": err_proj, "path": "Cargo.toml"}, "protected_file"),
                ("delete_file", {"project": err_proj, "path": "src/missing.rs"}, "file_not_found"),
                ("patch_file", {"project": err_proj, "path": "src/main.rs", "old": "NOT_PRESENT_XYZ", "new": "x"}, "no_match"),
                ("create_file", {"project": err_proj, "path": "src/main.rs", "content": "x"}, "file_exists"),
                ("rename_file", {"project": err_proj, "from": "Cargo.toml", "to": "src/x.rs"}, "protected_file"),
                ("get_diagnostics", {"project": err_proj + "_missing"}, "project_not_found"),
                ("complete", {"project": err_proj + "_missing", "path": "src/main.rs", "line": 1, "column": 1}, "project_not_found"),
                ("goto_definition", {"project": err_proj + "_missing", "path": "src/main.rs", "line": 1, "column": 1}, "project_not_found"),
                ("screenshot_graphics", {"project": err_proj + "_missing"}, "project_not_found"),
                ("get_frame_stats", {"project": err_proj + "_missing"}, "project_not_found"),
                ("build", {"project": err_proj + "_missing"}, "project_not_found"),
                ("run", {"project": err_proj + "_missing"}, "project_not_found"),
                ("add_dependency", {"project": err_proj, "name": "bad name!"}, "invalid_argument"),
                ("get_logs", {"jobId": "job-missing"}, "job_not_found"),
                ("get_logs", {"jobId": "job-missing", "stream": "bogus"}, "invalid_argument"),
                ("stop", {}, "invalid_argument"),
                ("stop", {"jobId": "job-missing"}, "job_not_found"),
                ("run_benchmark", {"id": "3.5", "suite": "fast"}, "invalid_argument"),
                ("run_benchmark", {"id": "9.9"}, "invalid_argument"),
                ("run_benchmark", {"suite": "bogus"}, "invalid_argument"),
                ("get_benchmark_result", {}, "invalid_argument"),
                ("get_benchmark_result", {"jobId": "job-missing"}, "job_not_found"),
                ("get_benchmark_result", {"id": "9.9"}, "benchmark_not_run"),
            ]
            failures = []
            checked = 0
            for tool, args, expected_code in tool_cases:
                ok, sc, content, err = rpc.tool_full(tool, args)
                checked += 1
                if ok:
                    failures.append(f"{tool}:unexpected-ok")
                    continue
                eobj = (sc or {}).get("error") or {}
                code = eobj.get("code")
                msg = eobj.get("message") or ""
                hint = eobj.get("hint") or ""
                text = " ".join(c.get("text", "") for c in content if isinstance(c, dict))
                bad = []
                if code != expected_code:
                    bad.append(f"code={code}!={expected_code}")
                if not isinstance(msg, str) or len(msg.strip()) < 8 or msg.strip() == code:
                    bad.append("msg-not-specific")
                if not isinstance(hint, str) or len(hint.strip()) < 12:
                    bad.append("hint-missing")
                if hint and hint not in text and "hint:" not in text:
                    bad.append("hint-not-in-text")
                blob = json.dumps(eobj) + text
                token_file_val = open(TOKEN_FILE, "rb").read().decode("utf-8").strip() if os.path.isfile(TOKEN_FILE) else TOKEN
                if (TOKEN and TOKEN in blob) or (token_file_val and token_file_val in blob) or "/data/user/0/org.rusty.app" in blob:
                    bad.append("leak")
                if bad:
                    failures.append(f"{tool}[{','.join(bad)}]")

            # HTTP / JSON-RPC errors
            http_cases = []
            def norm(t):
                return (t or "").replace("\\/", "/")
            c, body, _ = rpc.raw_post(PATH, "{}", token=None)
            http_cases.append(("missing-token", c == 401 and "RUSTY_MCP_TOKEN" in norm(body) and "restart OpenCode" in norm(body), c))
            c, body, _ = rpc.raw_post(PATH, "{}", token="wrong-token")
            http_cases.append(("wrong-token", c == 401 and "Bearer token" in norm(body), c))
            c, body, _ = rpc.raw_post("/nope", "{}")
            http_cases.append(("unknown-path", c == 404 and "/mcp" in norm(body), c))
            c, body, _ = rpc.raw_post(PATH, "{}", method="GET")
            http_cases.append(("get-mcp", c == 405 and "POST /mcp" in norm(body), c))
            c, body, _ = rpc.raw_post(PATH, "{}", headers_extra={"Origin": "http://evil.example"})
            http_cases.append(("bad-origin", c == 403 and ("Origin" in norm(body) or "origin" in norm(body)) and ("127.0.0.1" in norm(body) or "localhost" in norm(body)), c))
            c, body, _ = rpc.raw_post(PATH, "{not-json")
            http_cases.append(("parse-error", c == 400 and "Parse error" in norm(body), c))
            c, body, _ = rpc.raw_post(PATH, json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/list", "params": {}}))
            http_cases.append(("missing-session", c == 400 and "initialize" in norm(body), c))
            c, body, _ = rpc.raw_post(PATH, json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/list", "params": {}}), session="bogus-session")
            http_cases.append(("unknown-session", c == 404 and "initialize" in norm(body), c))
            c, body, _ = rpc.raw_post(PATH, json.dumps({"jsonrpc": "2.0", "id": 9, "method": "server/discover", "params": {}}), session=rpc.session)
            http_cases.append(("unknown-method", c == 200 and "supported methods" in norm(body), c))
            c, body, _ = rpc.raw_post(PATH, json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/call", "params": {"name": "not_a_tool", "arguments": {}}}), session=rpc.session)
            http_cases.append(("unknown-tool", c == 200 and "tools/list" in norm(body), c))
            for name, good, code in http_cases:
                checked += 1
                if not good:
                    failures.append(f"http:{name}:code={code}")
            passed = not failures
            emit("M6-05", "PASS" if passed else "FAIL",
                 "error-message pass: every tested tool/HTTP failure has specific message + actionable hint/guidance",
                 f"checked={checked} failures={failures[:10]} count={len(failures)}")
        except Exception as e:
            emit("M6-05", "FAIL", "error-message pass", repr(e))

        # --- M6-02 low-memory / trim scenario ------------------------------------
        try:
            mem_proj = "m6_mem_" + suffix
            ensure_project(mem_proj, "terminal",
                           'fn main() {\n    println!("M6_MEM_START");\n    std::thread::sleep(std::time::Duration::from_secs(4));\n    println!("M6_MEM_OK");\n}\n')
            ok_b, bjob = build_project(mem_proj, 300)
            if not ok_b:
                raise RuntimeError(f"build failed: {bjob.get('status')}")
            res = rpc.ok("run", {"project": mem_proj})
            run_id = res["jobId"]
            running_seen = False
            end = time.monotonic() + 90
            while time.monotonic() < end:
                j = rpc.ok("get_logs", {"jobId": run_id, "offset": 0, "limit": 1000})
                text = logs_text(j)
                if "M6_MEM_START" in text and j.get("status") == "running":
                    running_seen = True
                    break
                if j.get("status") in ("succeeded", "failed", "cancelled", "stopped"):
                    break
                time.sleep(0.2)
            trims = 0
            trim_ok = True
            if running_seen:
                for _ in range(5):
                    ok_t, _, _ = rpc.fixture({"action": "trim_memory"})
                    if ok_t:
                        trims += 1
                    else:
                        trim_ok = False
                    time.sleep(0.15)
            else:
                # Still exercise trim even if marker race; then check result.
                for _ in range(3):
                    ok_t, _, _ = rpc.fixture({"action": "trim_memory"})
                    trims += 1 if ok_t else 0
            final, why = wait_job(rpc, run_id, 120)
            ftext = logs_text(final)
            alive = isinstance(rpc.ok("list_projects"), dict) and isinstance(rpc.ok("get_settings"), dict)
            passed = (ok_b and why != "timeout" and final.get("status") == "succeeded"
                      and "M6_MEM_OK" in ftext and trims >= 3 and trim_ok and alive
                      and wait_busy_free(rpc, mem_proj))
            emit("M6-02", "PASS" if passed else "FAIL",
                 "low-memory/trim scenario: trim_memory fixture during active program; job + MCP survive",
                 f"running_seen={running_seen} trims={trims} trim_ok={trim_ok} job={final.get('status')}/{why} marker_ok={'M6_MEM_OK' in ftext} alive={alive} busy_free={wait_busy_free(rpc, mem_proj)}")
        except Exception as e:
            emit("M6-02", "FAIL", "low-memory/trim scenario", repr(e))

        # --- M6-06 x86_64 status + known limitations documented -------------------
        try:
            doc_path = os.path.join(REPO_ROOT, "docs", "device-test-mcp-m6.md")
            doc = open(doc_path, "r", encoding="utf-8").read() if os.path.isfile(doc_path) else ""
            lower = doc.lower()
            x86_ok = "x86_64" in lower and ("not tested" in lower or "not_test" in lower)
            limits_ok = ("known limitations" in lower or "known gaps" in lower)
            matrix_tools_ok = all(name in doc for name in EXPECTED_TOOLS.keys())
            settings = rpc.ok("get_settings")
            abi = settings.get("androidAbi")
            passed = x86_ok and limits_ok and matrix_tools_ok and abi == "arm64-v8a"
            emit("M6-06", "PASS" if passed else "FAIL",
                 "x86_64 status listed NOT TESTED/next; known limitations + full tool matrix documented; ABI arm64",
                 f"doc_exists={bool(doc)} x86_64={x86_ok} known_limits={limits_ok} matrix_tools={matrix_tools_ok} abi={abi}")
        except Exception as e:
            emit("M6-06", "FAIL", "x86_64/known limitations documentation", repr(e))

        # --- M6-01 30-60 min soak (continuous agent activity) ---------------------
        try:
            raw_min = os.environ.get("RUSTY_MCP_SOAK_MINUTES", "30").strip()
            try:
                minutes = int(raw_min)
            except Exception:
                minutes = -1
            if minutes < 30 or minutes > 60:
                emit("M6-01", "FAIL",
                     "30-60 min continuous agent soak",
                     f"RUSTY_MCP_SOAK_MINUTES={raw_min} invalid; must be 30..60 (threshold fixed)")
            else:
                rpc.fixture({"action": "set_banner", "text": f"M6 soak {minutes} min: keep phone charging and untouched"})
                term = "m6_soak_t_" + suffix
                gfx = "m6_soak_g_" + suffix
                an = "m6_soak_a_" + suffix
                ensure_project(term, "terminal", 'fn main() {\n    println!("M6_SOAK_0");\n}\n')
                ensure_project(gfx, "graphics_triangle")
                ensure_project(an, "terminal",
                               "fn helper() -> u32 {\n    7\n}\nfn main() {\n    let v = helper();\n    println!(\"{}\", v);\n}\n")
                ok_tb, _ = build_project(term, 300)
                ok_gb, _ = build_project(gfx, 600)
                if not ok_tb or not ok_gb:
                    raise RuntimeError(f"soak setup build failed term={ok_tb} gfx={ok_gb}")
                duration = minutes * 60
                start = time.monotonic()
                end = start + duration
                cycles = builds = runs = analyzer = shots = frames = benchmarks = errors = 0
                calls_start = rpc.tool_calls
                reinit_start = rpc.reinits
                session_start = rpc.session
                last_err = ""
                cycle_sec = 15.0
                while time.monotonic() < end:
                    cycle_start = time.monotonic()
                    cycles += 1
                    try:
                        rpc.ok("list_projects")
                        rpc.ok("get_settings")
                        rpc.ok("get_gfx_status", {})
                        rot = cycles % 6
                        if rot == 1:
                            rpc.ok("get_cache_status")
                        elif rot == 2:
                            rpc.ok("get_last_exits")
                        elif rot == 3:
                            rpc.ok("get_toolchain_info")
                        elif rot == 4:
                            rpc.ok("get_diagnostics_screen")
                        elif rot == 5:
                            rpc.ok("list_benchmarks")
                    except Exception as e:
                        errors += 1
                        last_err = f"cycle {cycles} status: {e!r}"

                    if cycles % 4 == 0:
                        try:
                            val = f"M6_SOAK_{cycles}"
                            rpc.ok("write_file", {"project": term, "path": "src/main.rs",
                                                  "content": f'fn main() {{\n    println!("{val}");\n}}\n'})
                            bres = rpc.ok("build", {"project": term})
                            bjob, bwhy = wait_job(rpc, bres["jobId"], 240)
                            if bwhy == "timeout" or bjob.get("status") != "succeeded":
                                errors += 1
                                last_err = f"cycle {cycles} build {bjob.get('status')}/{bwhy}"
                            else:
                                builds += 1
                            rres = rpc.ok("run", {"project": term})
                            rjob, rwhy = wait_job(rpc, rres["jobId"], 180)
                            if rwhy == "timeout" or rjob.get("status") != "succeeded" or val not in logs_text(rjob):
                                errors += 1
                                last_err = f"cycle {cycles} run {rjob.get('status')}/{rwhy}"
                            else:
                                runs += 1
                        except Exception as e:
                            errors += 1
                            last_err = f"cycle {cycles} build/run: {e!r}"

                    # Keep the analyzer session warm (<45 s idle TTL): every 2 cycles (~30 s),
                    # on a dedicated unbuilt project; retry once if a stale session timed out.
                    if cycles % 2 == 0:
                        an_src = ("fn helper() -> u32 {\n    %d\n}\nfn main() {\n    let v = helper();\n"
                                  "    println!(\"{}\", v);\n}\n" % (cycles % 100))
                        try:
                            rpc.ok("write_file", {"project": an, "path": "src/main.rs", "content": an_src})
                            diag_ok = False
                            last_diag_err = ""
                            for attempt in (0, 1):
                                try:
                                    d = rpc.ok("get_diagnostics", {"project": an, "timeoutMs": 120000})
                                    if (d.get("summary") or {}).get("total") != 0:
                                        last_diag_err = f"total={(d.get('summary') or {}).get('total')}"
                                        time.sleep(1)
                                        continue
                                    diag_ok = True
                                    break
                                except Exception as de:
                                    last_diag_err = repr(de)
                                    time.sleep(1)
                            if diag_ok:
                                analyzer += 1
                            else:
                                errors += 1
                                last_err = f"cycle {cycles} analyzer {last_diag_err}"
                        except Exception as e:
                            errors += 1
                            last_err = f"cycle {cycles} analyzer setup: {e!r}"

                    if cycles % 16 == 0:
                        try:
                            ok_s, _, content, err_s = rpc.tool_full(
                                "screenshot_graphics",
                                {"project": gfx, "width": 320, "height": 200},
                                timeout=60,
                            )
                            has_img = any(isinstance(b, dict) and b.get("type") == "image"
                                          and b.get("mimeType") == "image/png" and len(b.get("data", "")) > 100
                                          for b in content)
                            if ok_s and has_img:
                                shots += 1
                            else:
                                errors += 1
                                last_err = f"cycle {cycles} screenshot {err_s}"
                        except Exception as e:
                            errors += 1
                            last_err = f"cycle {cycles} screenshot: {e!r}"

                    if cycles % 32 == 0:
                        try:
                            ok_f, _, _, err_f = rpc.tool_full(
                                "get_frame_stats",
                                {"project": gfx, "measurement_window_ms": 500},
                                timeout=60,
                            )
                            if ok_f:
                                frames += 1
                            else:
                                errors += 1
                                last_err = f"cycle {cycles} frame_stats {err_f}"
                        except Exception as e:
                            errors += 1
                            last_err = f"cycle {cycles} frame_stats: {e!r}"

                    if cycles % 40 == 0:
                        try:
                            r = rpc.ok("run_benchmark", {"id": "3.5", "repeats": 1, "wait_for_idle": False})
                            bjob, bwhy = wait_job(rpc, r["jobId"], 240)
                            if bwhy == "timeout" or bjob.get("status") != "succeeded":
                                errors += 1
                                last_err = f"cycle {cycles} benchmark {bjob.get('status')}/{bwhy}"
                            else:
                                benchmarks += 1
                        except Exception as e:
                            errors += 1
                            last_err = f"cycle {cycles} benchmark: {e!r}"

                    if rpc.reinits != reinit_start or rpc.session != session_start:
                        errors += 1
                        last_err = f"cycle {cycles} session reset/lost"
                        reinit_start = rpc.reinits
                        session_start = rpc.session
                    rem = cycle_sec - (time.monotonic() - cycle_start)
                    if rem > 0:
                        time.sleep(rem)
                elapsed = time.monotonic() - start
                calls = rpc.tool_calls - calls_start
                busy_ok = (wait_busy_free(rpc, term) and wait_busy_free(rpc, gfx)
                           and wait_busy_free(rpc, an) and wait_busy_free(rpc, "__rusty_cache__"))
                alive = isinstance(rpc.ok("list_projects"), dict) and isinstance(rpc.ok("get_settings"), dict)
                session_ok = rpc.session == session_start and rpc.reinits == reinit_start
                passed = (
                    elapsed >= duration and cycles >= 2 and errors == 0 and builds >= 1 and runs >= 1
                    and analyzer >= 1 and shots >= 1 and frames >= 1 and benchmarks >= 1
                    and busy_ok and alive and session_ok
                )
                emit("M6-01", "PASS" if passed else "FAIL",
                     "30-60 min continuous agent soak: repeated edits/builds/runs/analyzer/graphics/benchmark; session stable",
                     f"minutes={minutes} elapsed_s={int(elapsed)} cycles={cycles} calls={calls} builds={builds} runs={runs} analyzer={analyzer} screenshots={shots} frames={frames} benchmarks={benchmarks} errors={errors} last_err={last_err!r} busy_free={busy_ok} alive={alive} session_ok={session_ok}")
        except Exception as e:
            emit("M6-01", "FAIL", "30-60 min continuous agent soak", repr(e))

        # --- cleanup --------------------------------------------------------------
        try:
            leftovers = []
            for name in list(created):
                okd, _, _, _ = rpc.tool_full("delete_project", {"name": name})
                if not okd:
                    leftovers.append(name)
            names = {p.get("name") for p in rpc.ok("list_projects").get("projects", [])}
            left = [n for n in created if n in names]
            end_projects = names
            changed = end_projects != start_projects
            passed = not left and not changed
            emit("M6-CLEANUP", "PASS" if passed else "FAIL",
                 "M6 created/left no user projects (matrix/error/low-memory/soak throwaways cleaned)",
                 f"leftover={left} project_sets_equal={not changed} start={len(start_projects)} end={len(end_projects)}")
        except Exception as e:
            emit("M6-CLEANUP", "FAIL", "M6 cleanup", repr(e))
    except Exception as e:
        emit("M6-00", "FAIL", "M6 checks aborted", repr(e))
        for name in list(created):
            try:
                rpc.tool_full("delete_project", {"name": name})
            except Exception:
                pass
    finally:
        try:
            rpc.fixture({"action": "keep_screen_off"})
        except Exception:
            pass


if __name__ == "__main__":
    main()
