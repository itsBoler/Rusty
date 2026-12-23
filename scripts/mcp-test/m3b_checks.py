#!/usr/bin/env python3
# M3b automated checks for scripts/mcp-test/run.sh m3b (cumulative with M1/M2a/M2b/M3a).
# Reads RUSTY_MCP_URL / RUSTY_MCP_TOKEN from the environment; never prints the token.
# Emits tab-separated RESULT / RAW lines consumed by run.sh.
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
    print("RESULT\tM3b-00\tFAIL\tmissing token in environment\t", flush=True)
    sys.exit(2)
u = urllib.parse.urlparse(URL)
HOST = u.hostname or "127.0.0.1"
PORT = u.port or 80
PATH = u.path or "/mcp"
PREFIX = os.path.dirname(PATH)
if PREFIX == "/":
    PREFIX = ""


def emit(cid, status, desc, evidence, raw=None):
    ev = str(evidence).replace("\t", " ").replace("\n", " ").replace("\r", " ")
    print(f"RESULT\t{cid}\t{status}\t{desc}\t{ev}", flush=True)
    if raw is not None:
        r = str(raw).replace("\n", " ").replace("\r", " ")[:1500]
        print(f"RAW\t{cid}\t{r}", flush=True)


class Rpc:
    def __init__(self):
        self.session = None
        self.serial = 0

    def raw_post(self, path, body, method="POST", session=None):
        headers = {"Content-Type": "application/json", "Accept": "application/json",
                   "Authorization": "Bearer " + TOKEN}
        if session:
            headers["Mcp-Session-Id"] = session
        try:
            c = http.client.HTTPConnection(HOST, PORT, timeout=120)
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
                           "clientInfo": {"name": "rusty-m3b-test", "version": "0.1"}},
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
            return self.rpc(method, params)
        try:
            return code, json.loads(data)
        except Exception:
            return code, {"_body": data[:300]}

    def tool(self, name, args=None):
        code, obj = self.rpc("tools/call", {"name": name, "arguments": args or {}})
        if code != 200 or not isinstance(obj, dict):
            return False, None, f"http={code}"
        result = obj.get("result")
        if not isinstance(result, dict):
            err = obj.get("error") or {}
            return False, None, f"{err.get('code')}:{err.get('message')}"
        sc = result.get("structuredContent") or {}
        if result.get("isError"):
            err = sc.get("error") or {}
            return False, sc, f"{err.get('code')}:{err.get('message')}"
        return True, sc, None

    def ok(self, name, args=None):
        ok, sc, err = self.tool(name, args)
        if not ok:
            raise RuntimeError(f"{name} failed: {err}")
        return sc

    def code(self, name, args=None):
        ok, sc, err = self.tool(name, args)
        if ok:
            return None
        code = (sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else None
        return code or (err or "error").split(":", 1)[0]

    def ui(self):
        code, data, _ = self.raw_post(PREFIX + "/test/ui", "{}")
        if code != 200:
            return None
        try:
            return json.loads(data)
        except Exception:
            return None

    def create(self, name, main):
        rpc.ok("create_project", {"name": name, "template": "terminal"})
        rpc.ok("write_file", {"project": name, "path": "src/main.rs", "content": main})


def main():
    created = []
    all_responses = []
    rpc = Rpc()
    suffix = str(time.time_ns())
    proj = "m3b_" + suffix
    clean = "m3b_clean_" + suffix

    def ensure_project(name, main):
        ok, sc, err = rpc.tool("create_project", {"name": name, "template": "terminal"})
        if ok:
            created.append(sc["project"]["name"])
        elif (sc or {}).get("error", {}).get("code") != "project_exists":
            raise RuntimeError(f"create_project failed: {err}")
        rpc.ok("write_file", {"project": name, "path": "src/main.rs", "content": main})

    try:
        # --- M3b-01 tools/list + toolchain analyzer presence -------------------
        try:
            code, obj = rpc.rpc("tools/list", {})
            names = [t.get("name") for t in obj.get("result", {}).get("tools", [])] if isinstance(obj, dict) else []
            tc = rpc.ok("get_toolchain_info", {})
            all_responses.append(tc)
            passed = (code == 200 and all(n in names for n in ("get_diagnostics", "complete", "goto_definition"))
                      and tc.get("rustAnalyzerPresent") is True and tc.get("rustSrcPresent") is True)
            status = "PASS" if passed else ("BLOCKED" if tc.get("rustAnalyzerPresent") is False else "FAIL")
            emit("M3b-01", status, "tools/list has analyzer tools; toolchain ships rust-analyzer + rust-src",
                 f"tools={[n for n in names if n in ('get_diagnostics','complete','goto_definition')]} "
                 f"analyzer={tc.get('rustAnalyzerPresent')} rust_src={tc.get('rustSrcPresent')}")
        except Exception as e:
            emit("M3b-01", "FAIL", "tools/list has analyzer tools; toolchain ships rust-analyzer + rust-src", repr(e))

        # Prepare a clean project and an error project.
        try:
            ensure_project(proj,
                           'fn helper() -> u32 {\n    7\n}\n\nfn main() {\n    let value = 42;\n'
                           '    let x: u32 = "oops";\n    let v = helper();\n    let _ = value;\n}\n')
            ensure_project(clean,
                           'fn helper() -> u32 {\n    7\n}\n\nfn main() {\n    let value = 42;\n'
                           '    let v = helper();\n    let _ = val;\n}\n')
        except Exception as e:
            emit("M3b-00", "FAIL", "M3b projects created", repr(e))
            return

        # --- M3b-02 clean project diagnostics = no errors ----------------------
        try:
            # Use the helper/value project with `val` removed for a real clean file.
            rpc.ok("write_file", {"project": clean, "path": "src/main.rs",
                                  "content": 'fn helper() -> u32 {\n    7\n}\n\nfn main() {\n'
                                             '    let value = 42;\n    let v = helper();\n'
                                             '    let _ = value;\n}\n'})
            res = rpc.ok("get_diagnostics", {"project": clean})
            all_responses.append(res)
            s = res.get("summary") or {}
            passed = s.get("total") == 0 and res.get("diagnostics") == []
            emit("M3b-02", "PASS" if passed else "FAIL",
                 "get_diagnostics on a clean project returns no diagnostics",
                 f"summary={s} elapsedMs={res.get('elapsedMs')}")
        except Exception as e:
            emit("M3b-02", "FAIL", "get_diagnostics on a clean project returns no diagnostics", repr(e))

        # --- M3b-03 type error file:line:column --------------------------------
        try:
            res = rpc.ok("get_diagnostics", {"project": proj, "path": "src/main.rs"})
            all_responses.append(res)
            diags = res.get("diagnostics") or []
            hit = [d for d in diags if d.get("code") == "E0308"
                   and d.get("file") == "src/main.rs" and d.get("line") == 7 and d.get("column") == 18]
            passed = len(hit) > 0 and (res.get("summary") or {}).get("errors", 0) >= 1
            emit("M3b-03", "PASS" if passed else "FAIL",
                 "get_diagnostics reports correct project-relative file:line:column",
                 f"hits={[(d.get('file'), d.get('line'), d.get('column'), d.get('code')) for d in hit[:3]]} "
                 f"summary={res.get('summary')}")
        except Exception as e:
            emit("M3b-03", "FAIL", "get_diagnostics reports correct project-relative file:line:column", repr(e))

        # --- M3b-04 diagnostics path validation --------------------------------
        try:
            c1 = rpc.code("get_diagnostics", {"project": proj, "path": "../escape.rs"})
            c2 = rpc.code("get_diagnostics", {"project": proj, "path": "src/missing.rs"})
            c3 = rpc.code("get_diagnostics", {"project": proj, "path": "Cargo.toml"})
            c4 = rpc.code("get_diagnostics", {"project": proj + "_missing"})
            passed = c1 == "path_escape" and c2 == "file_not_found" and c3 == "not_editable" and c4 == "project_not_found"
            emit("M3b-04", "PASS" if passed else "FAIL",
                 "analyzer path validation errors",
                 f"escape={c1} missing={c2} not_editable={c3} project={c4}")
        except Exception as e:
            emit("M3b-04", "FAIL", "analyzer path validation errors", repr(e))

        # --- M3b-05 completion --------------------------------------------------
        try:
            # Partial local identifier `val` completes to the local `value`.
            rpc.ok("write_file", {"project": clean, "path": "src/main.rs",
                                  "content": 'fn helper() -> u32 {\n    7\n}\n\nfn main() {\n'
                                             '    let value = 42;\n    let v = helper();\n'
                                             '    let _ = val;\n}\n'})
            res = rpc.ok("complete", {"project": clean, "path": "src/main.rs", "line": 8, "column": 16})
            all_responses.append(res)
            labels = [i.get("label") for i in res.get("items") or []]
            res2 = rpc.ok("complete", {"project": clean, "path": "src/main.rs", "line": 8, "column": 16, "limit": 3})
            all_responses.append(res2)
            passed = "value" in labels and len(res2.get("items") or []) <= 3 and res2.get("truncated") is True
            emit("M3b-05", "PASS" if passed else "FAIL",
                 "complete returns local symbol completions and honors limit/truncated",
                 f"has_value={'value' in labels} count={len(labels)} limited={len(res2.get('items') or [])} truncated={res2.get('truncated')}")
            # Restore the clean file for later goto/headless/repeat checks.
            rpc.ok("write_file", {"project": clean, "path": "src/main.rs",
                                  "content": 'fn helper() -> u32 {\n    7\n}\n\nfn main() {\n'
                                             '    let value = 42;\n    let v = helper();\n'
                                             '    let _ = value;\n}\n'})
        except Exception as e:
            emit("M3b-05", "FAIL", "complete returns local symbol completions and honors limit/truncated", repr(e))

        # --- M3b-06 completion position/argument validation ---------------------
        try:
            c1 = rpc.code("complete", {"project": clean, "path": "src/main.rs", "line": 999, "column": 1})
            c2 = rpc.code("complete", {"project": clean, "path": "src/main.rs", "line": 1, "column": 999})
            c3 = rpc.code("complete", {"project": clean, "path": "src/main.rs", "line": 1, "column": 1, "timeoutMs": 10})
            c4 = rpc.code("complete", {"project": clean, "path": "src/main.rs"})
            passed = c1 == "invalid_argument" and c2 == "invalid_argument" and c3 == "invalid_argument" and c4 == "invalid_argument"
            emit("M3b-06", "PASS" if passed else "FAIL",
                 "complete invalid line/column/timeout/missing args rejected",
                 f"line={c1} col={c2} timeout={c3} missing={c4}")
        except Exception as e:
            emit("M3b-06", "FAIL", "complete invalid line/column/timeout/missing args rejected", repr(e))

        # --- M3b-07 goto_definition ---------------------------------------------
        try:
            res = rpc.ok("goto_definition", {"project": clean, "path": "src/main.rs", "line": 7, "column": 15})
            all_responses.append(res)
            defs = res.get("definitions") or []
            first = defs[0] if defs else {}
            passed = (res.get("found") is True and first.get("file") == "src/main.rs"
                      and first.get("line") == 1 and first.get("column") == 4)
            emit("M3b-07", "PASS" if passed else "FAIL",
                 "goto_definition returns definition target (project-relative 1-based)",
                 f"found={res.get('found')} defs={defs[:2]}")
        except Exception as e:
            emit("M3b-07", "FAIL", "goto_definition returns definition target (project-relative 1-based)", repr(e))

        # --- M3b-08 goto_definition unknown symbol -> empty ---------------------
        try:
            rpc.ok("write_file", {"project": proj, "path": "src/main.rs",
                                  "content": 'fn main() {\n    missing_symbol();\n}\n'})
            res = rpc.ok("goto_definition", {"project": proj, "path": "src/main.rs", "line": 2, "column": 8})
            all_responses.append(res)
            passed = res.get("found") is False and (res.get("definitions") or []) == []
            emit("M3b-08", "PASS" if passed else "FAIL",
                 "goto_definition on unresolved symbol returns found=false empty list",
                 f"found={res.get('found')} definitions={res.get('definitions')}")
        except Exception as e:
            emit("M3b-08", "FAIL", "goto_definition on unresolved symbol returns found=false empty list", repr(e))

        # --- M3b-09 goto_definition path errors ---------------------------------
        try:
            c1 = rpc.code("goto_definition", {"project": proj, "path": "/abs/main.rs", "line": 1, "column": 1})
            c2 = rpc.code("goto_definition", {"project": proj, "path": "src/missing.rs", "line": 1, "column": 1})
            c3 = rpc.code("goto_definition", {"project": proj, "path": "../x.rs", "line": 1, "column": 1})
            passed = c1 == "path_escape" and c2 == "file_not_found" and c3 == "path_escape"
            emit("M3b-09", "PASS" if passed else "FAIL",
                 "goto_definition path errors",
                 f"absolute={c1} missing={c2} traversal={c3}")
        except Exception as e:
            emit("M3b-09", "FAIL", "goto_definition path errors", repr(e))

        # --- M3b-10 headless UI unchanged ---------------------------------------
        try:
            before = rpc.ui()
            if before is None:
                raise RuntimeError("ui-state-unavailable (test mode off?)")
            rpc.ok("get_diagnostics", {"project": clean})
            rpc.ok("complete", {"project": clean, "path": "src/main.rs", "line": 8, "column": 16})
            rpc.ok("goto_definition", {"project": clean, "path": "src/main.rs", "line": 7, "column": 15})
            after = rpc.ui()
            if after is None:
                raise RuntimeError("ui-state-unavailable after")
            fields = ["screen", "editorProject", "editorFile", "aiNotice", "banner"]
            same = all(before.get(f) == after.get(f) for f in fields)
            emit("M3b-10", "PASS" if same else "FAIL",
                 "analyzer tools are headless: UI screen/editor/banner/notice unchanged",
                 f"screen={after.get('screen')} same_fields={same}")
        except Exception as e:
            emit("M3b-10", "FAIL", "analyzer tools are headless: UI screen/editor/banner/notice unchanged", repr(e))

        # --- M3b-11 sanitization / no token -------------------------------------
        try:
            blob = json.dumps(all_responses)
            token = open(TOKEN_FILE, "rb").read().decode("utf-8") if os.path.isfile(TOKEN_FILE) else TOKEN
            clean_blob = ("/data/user/0/org.rusty.app" not in blob
                          and "/public/.rusty-mcp-token" not in blob
                          and (not token or token not in blob))
            passed = clean_blob
            emit("M3b-11", "PASS" if passed else "FAIL",
                 "analyzer responses sanitized (no app-private paths or token)",
                 f"no_app_path={'/data/user/0/org.rusty.app' not in blob} no_token={(not token or token not in blob)}")
        except Exception as e:
            emit("M3b-11", "FAIL", "analyzer responses sanitized (no app-private paths or token)", repr(e))

        # --- M3b-12 repeated calls stable ---------------------------------------
        try:
            r1 = rpc.ok("get_diagnostics", {"project": clean})
            r2 = rpc.ok("get_diagnostics", {"project": clean})
            passed = (r1.get("summary") == r2.get("summary")
                      and (r1.get("summary") or {}).get("total") == 0)
            emit("M3b-12", "PASS" if passed else "FAIL",
                 "repeated analyzer calls reuse session and stay consistent",
                 f"s1={r1.get('summary')} s2={r2.get('summary')}")
        except Exception as e:
            emit("M3b-12", "FAIL", "repeated analyzer calls reuse session and stay consistent", repr(e))

        # --- cleanup ------------------------------------------------------------
        ok, _, _ = rpc.tool("delete_project", {"name": clean})
        if ok and clean in created:
            created.remove(clean)
        ok, _, _ = rpc.tool("delete_project", {"name": proj})
        if ok and proj in created:
            created.remove(proj)
        leftovers = []
        lc = rpc.ok("list_projects")
        names = {p.get("name") for p in lc.get("projects", [])}
        leftovers = [n for n in created if n in names]
        emit("M3b-CLEANUP", "PASS" if not leftovers else "FAIL",
             "M3b throwaway projects cleaned up", f"leftover={','.join(leftovers) if leftovers else '0'}")
    except Exception as e:
        emit("M3B-00", "FAIL", "M3b checks aborted", repr(e))
        for name in list(created):
            rpc.tool("delete_project", {"name": name})


if __name__ == "__main__":
    main()
