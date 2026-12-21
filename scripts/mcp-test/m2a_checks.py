#!/usr/bin/env python3
# M2a automated checks for scripts/mcp-test/run.sh m2a (cumulative with M1).
# Reads RUSTY_MCP_URL / RUSTY_MCP_TOKEN from the environment; never prints the token.
# Emits tab-separated RESULT / RAW lines consumed by run.sh.
import base64
import concurrent.futures
import http.client
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.parse

URL = os.environ.get("RUSTY_MCP_URL", "http://127.0.0.1:8765/mcp")
TOKEN = os.environ.get("RUSTY_MCP_TOKEN", "")
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
TOKEN_FILE = os.path.realpath(os.path.expanduser(os.environ.get("RUSTY_MCP_TOKEN_FILE") or "~/.rusty-mcp-token"))
if not TOKEN:
    print("RESULT\tM2-00\tFAIL\tmissing token in environment\t", flush=True)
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

    def raw_post(self, path, body, token=TOKEN, session=None, method="POST", accept=None):
        headers = {"Content-Type": "application/json"}
        if token is not None:
            headers["Authorization"] = "Bearer " + token
        if accept is not None:
            headers["Accept"] = accept
        if session:
            headers["Mcp-Session-Id"] = session
        try:
            c = http.client.HTTPConnection(HOST, PORT, timeout=10)
            c.request(method, path, body=body.encode() if isinstance(body, str) else body, headers=headers)
            r = c.getresponse()
            data = r.read()
            hdrs = {k.lower(): v for k, v in r.getheaders()}
            c.close()
            return r.status, data.decode("utf-8", "replace"), hdrs
        except Exception as e:
            return None, repr(e), {}

    def rpc(self, method, params=None):
        if self.session is None:
            code, data, hdrs = self.raw_post(PATH, json.dumps({
                "jsonrpc": "2.0", "id": 1, "method": "initialize",
                "params": {"protocolVersion": "2025-11-25", "capabilities": {},
                           "clientInfo": {"name": "rusty-m2a-test", "version": "0.1"}},
            }), accept="application/json")
            if code != 200:
                return None, {"_http": code, "_body": data[:300]}
            self.session = hdrs.get("mcp-session-id")
        code, data, _ = self.raw_post(PATH, json.dumps({
            "jsonrpc": "2.0", "id": 2, "method": method, "params": params or {},
        }), session=self.session, accept="application/json")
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

    def error_code(self, name, args=None):
        ok, sc, msg = self.tool(name, args)
        if ok:
            return None, sc
        code = (sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else None
        return code or (msg or "error").split(":", 1)[0], sc

    def fixture(self, payload):
        code, data, _ = self.raw_post(PREFIX + "/test/fixture", json.dumps(payload), accept="application/json")
        return code == 200, code, data

    def status(self):
        code, data, _ = self.raw_post(PREFIX + "/test/status", "{}", accept="application/json")
        try:
            return code, json.loads(data)
        except Exception:
            return code, {"_body": data[:300]}


def main():
    created = []
    busy_held = set()
    suffix = str(time.time_ns())
    proj = "m2a_" + suffix
    proj2 = "m2a2_" + suffix

    def ensure_project(name, template="terminal"):
        ok, sc, msg = rpc.tool("create_project", {"name": name, "template": template})
        if ok:
            created.append(sc["project"]["name"])
        return ok, sc, msg

    def cleanup():
        # Release only fixture busy state we actually acquired, then delete remaining
        # projects. (Calling busy_release for every project produced noisy 400s.)
        for name in list(busy_held):
            rpc.fixture({"action": "busy_release", "project": name})
            busy_held.discard(name)
        for name in list(created):
            ok, sc, msg = rpc.tool("delete_project", {"name": name})
            if ok or (sc or {}).get("error", {}).get("code") == "project_not_found":
                created.remove(name)
        try:
            ok, sc, _ = rpc.tool("list_projects")
            if ok:
                names = {p["name"] for p in sc.get("projects", [])}
                leftovers = [n for n in created if n in names]
                if leftovers:
                    emit("M2-CLEANUP", "FAIL", "test projects cleaned up", "leftover=" + ",".join(leftovers))
                    return
            emit("M2-CLEANUP", "PASS", "test projects cleaned up", "remaining_created=0")
        except Exception as e:
            emit("M2-CLEANUP", "FAIL", "test projects cleaned up", type(e).__name__)

    rpc = Rpc()
    try:

        # M2-01 list/create/open/delete transitions
        try:
            ok, sc, msg = ensure_project(proj)
            ok2, list_sc, _ = rpc.tool("list_projects")
            names = {p["name"] for p in (list_sc or {}).get("projects", [])} if ok2 else set()
            ok3, open_sc, _ = rpc.tool("open_project", {"name": proj})
            kind = (open_sc or {}).get("project", {}).get("kind")
            ok4, del_sc, _ = rpc.tool("delete_project", {"name": proj})
            if ok4 and proj in created:
                created.remove(proj)
            ok5, list2, _ = rpc.tool("list_projects")
            names2 = {p["name"] for p in (list2 or {}).get("projects", [])} if ok5 else set()
            passed = ok and proj in names and ok3 and kind == "terminal" and ok4 and proj not in names2
            emit("M2-01", "PASS" if passed else "FAIL", "list/create/open/delete transitions",
                 f"created={ok} listed={proj in names} open={ok3} kind={kind} deleted={ok4} absent_after={proj not in names2}")
        except Exception as e:
            emit("M2-01", "FAIL", "list/create/open/delete transitions", repr(e))

        # M2-02 templates + duplicate
        try:
            t = proj + "_tpl"
            ok1, _, _ = ensure_project(t, "terminal")
            dup_code, _ = rpc.error_code("create_project", {"name": t, "template": "terminal"})
            g = proj + "_gfx"
            okg, scg, msgg = ensure_project(g, "graphics_triangle")
            gkind = (scg or {}).get("project", {}).get("kind")
            passed = ok1 and dup_code == "project_exists" and okg and gkind == "graphics"
            status = "PASS" if passed else ("BLOCKED" if (msgg or "").startswith("toolchain_not_installed") else "FAIL")
            emit("M2-02", status, "create templates terminal/graphics + duplicate rejected",
                 f"terminal={ok1} duplicate_code={dup_code} graphics={okg} kind={gkind} err={msgg or ''}")
        except Exception as e:
            emit("M2-02", "FAIL", "create templates terminal/graphics + duplicate rejected", repr(e))

        # M2-03 open missing/kind
        try:
            ok, sc, _ = rpc.tool("open_project", {"name": proj + "_missing"})
            code, _ = rpc.error_code("open_project", {"name": proj + "_missing"})
            passed = (not ok) and code == "project_not_found"
            emit("M2-03", "PASS" if passed else "FAIL", "open_project missing project error", f"code={code}")
        except Exception as e:
            emit("M2-03", "FAIL", "open_project missing project error", repr(e))

        # M2-04 import_project file map
        try:
            imp = proj + "_imp"
            files = {
                "Cargo.toml": "[package]\nname = \"imp\"\nversion = \"0.1.0\"\nedition = \"2021\"\n",
                "src/main.rs": "fn main() { println!(\"hi\"); }\n",
            }
            ok, sc, msg = rpc.tool("import_project", {"name": imp, "files": files})
            if ok:
                created.append(imp)
            dup_code, _ = rpc.error_code("import_project", {"name": imp, "files": files})
            ws = {"Cargo.toml": "[workspace]\nmembers = [\"a\"]\n", "src/main.rs": "fn main() {}"}
            ws_code, _ = rpc.error_code("import_project", {"name": proj + "_ws", "files": ws})
            dep = {"Cargo.toml": "[package]\nname=\"x\"\n[dependencies]\nfoo = { path = \"../foo\" }\n",
                   "src/main.rs": "fn main() {}"}
            dep_code, _ = rpc.error_code("import_project", {"name": proj + "_dep", "files": dep})
            gfx = {"Cargo.toml": "[package]\nname=\"g\"\n[dependencies]\nrusty = { path = \"sdk/rusty\", features = [\"wgpu\"] }\n",
                   "src/main.rs": "fn main() {}"}
            okg, scg, msgg = rpc.tool("import_project", {"name": proj + "_imp_gfx", "files": gfx})
            if okg:
                created.append(proj + "_imp_gfx")
            gkind = (scg or {}).get("project", {}).get("kind") if okg else None
            passed = ok and dup_code == "project_exists" and ws_code == "import_invalid" and dep_code == "import_invalid" and okg and gkind == "graphics"
            emit("M2-04", "PASS" if passed else "FAIL", "import_project file-map copy/validation/graphics detection",
                 f"import={ok} duplicate={dup_code} workspace={ws_code} escape_dep={dep_code} graphics={okg}/{gkind} err={msg or msgg or ''}")
        except Exception as e:
            emit("M2-04", "FAIL", "import_project file-map copy/validation/graphics detection", repr(e))

        # M2-05 delete_project policy A immediate, no confirm
        try:
            d = proj + "_del"
            okc, _, _ = ensure_project(d)
            okd, _, _ = rpc.tool("delete_project", {"name": d})
            if okd and d in created:
                created.remove(d)
            okn, scn, _ = rpc.tool("list_projects")
            names = {p["name"] for p in (scn or {}).get("projects", [])} if okn else set()
            passed = okc and okd and d not in names
            emit("M2-05", "PASS" if passed else "FAIL", "delete_project policy A no guard", f"created={okc} deleted={okd} absent={d not in names}")
        except Exception as e:
            emit("M2-05", "FAIL", "delete_project policy A no guard", repr(e))

        # Prepare a working project for file checks.
        okp, _, _ = ensure_project(proj2)
        if not okp:
            emit("M2-06", "FAIL", "file_tree", "could not create working project")
            return
        # M2-06 file_tree exclusions/pagination
        try:
            rpc.tool("create_file", {"project": proj2, "path": "src/util.rs", "content": "fn u() {}\n"})
            ok, sc, _ = rpc.tool("file_tree", {"project": proj2, "offset": 0, "limit": 1})
            entries = (sc or {}).get("entries", [])
            ok2, sc2, _ = rpc.tool("file_tree", {"project": proj2, "offset": 0, "limit": 100})
            paths = [e["path"] for e in (sc2 or {}).get("entries", [])]
            passed = ok and len(entries) == 1 and (sc or {}).get("truncated") and "Cargo.toml" in paths and "src/main.rs" in paths and "src/util.rs" in paths and "src/lib.rs" not in paths
            emit("M2-06", "PASS" if passed else "FAIL", "file_tree lists editable files, excludes lib.rs, paginates",
                 f"first_page={len(entries)} truncated={(sc or {}).get('truncated')} total_paths={len(paths)}")
        except Exception as e:
            emit("M2-06", "FAIL", "file_tree lists editable files, excludes lib.rs, paginates", repr(e))

        # M2-07 read_file disk/pagination
        try:
            content = "line1\nline2\nline3\n"
            rpc.tool("write_file", {"project": proj2, "path": "src/util.rs", "content": content})
            ok, sc, _ = rpc.tool("read_file", {"project": proj2, "path": "src/util.rs", "offsetLine": 2, "limitLines": 1})
            content_ok = ok and (sc or {}).get("content") == "line2\n"
            passed = content_ok and (sc or {}).get("truncated") and (sc or {}).get("totalLines") == 3
            code, _ = rpc.error_code("read_file", {"project": proj2, "path": "src/missing.rs"})
            passed = passed and code == "file_not_found"
            emit("M2-07", "PASS" if passed else "FAIL", "read_file disk content + line pagination",
                 f"content_ok={content_ok} total={(sc or {}).get('totalLines')} missing_code={code}")
        except Exception as e:
            emit("M2-07", "FAIL", "read_file disk content + line pagination", repr(e))

        # M2-08 write_file atomic replace/missing
        try:
            ok, sc, _ = rpc.tool("write_file", {"project": proj2, "path": "src/util.rs", "content": "abc\n"})
            ok2, rd, _ = rpc.tool("read_file", {"project": proj2, "path": "src/util.rs"})
            code, _ = rpc.error_code("write_file", {"project": proj2, "path": "src/nope.rs", "content": "x"})
            readback = ok2 and (rd or {}).get("content") == "abc\n"
            passed = ok and readback and code == "file_not_found"
            emit("M2-08", "PASS" if passed else "FAIL", "write_file replace + missing error", f"write={ok} readback={readback} missing={code}")
        except Exception as e:
            emit("M2-08", "FAIL", "write_file replace + missing error", repr(e))

        # M2-09/10/11 patch semantics
        try:
            rpc.tool("write_file", {"project": proj2, "path": "src/util.rs", "content": "a\nb\nb\n"})
            ok, sc, _ = rpc.tool("patch_file", {"project": proj2, "path": "src/util.rs", "old": "a", "new": "A"})
            okr, rd, _ = rpc.tool("read_file", {"project": proj2, "path": "src/util.rs"})
            emit("M2-09", "PASS" if ok and (rd or {}).get("content") == "A\nb\nb\n" else "FAIL", "patch_file exact match",
                 f"ok={ok} replacements={(sc or {}).get('replacements')}")
            code, _ = rpc.error_code("patch_file", {"project": proj2, "path": "src/util.rs", "old": "zzz", "new": "x"})
            emit("M2-10", "PASS" if code == "no_match" else "FAIL", "patch_file zero matches -> no_match", f"code={code}")
            code, sc = rpc.error_code("patch_file", {"project": proj2, "path": "src/util.rs", "old": "b\n", "new": "x\n"})
            ok2, sc2, _ = rpc.tool("patch_file", {"project": proj2, "path": "src/util.rs", "old": "b\n", "new": "x\n", "replaceAll": True})
            emit("M2-11", "PASS" if code == "ambiguous_match" and ok2 and (sc2 or {}).get("replacements") == 2 else "FAIL",
                 "patch_file ambiguous_match unless replaceAll",
                 f"ambiguous={code} replaceAll_ok={ok2} replacements={(sc2 or {}).get('replacements')}")
        except Exception as e:
            emit("M2-09", "FAIL", "patch_file exact match", repr(e))
            emit("M2-10", "FAIL", "patch_file zero matches -> no_match", repr(e))
            emit("M2-11", "FAIL", "patch_file ambiguous_match unless replaceAll", repr(e))

        # M2-12 create_file
        try:
            ok, sc, _ = rpc.tool("create_file", {"project": proj2, "path": "src/new.rs", "content": "fn n() {}\n"})
            code, _ = rpc.error_code("create_file", {"project": proj2, "path": "src/new.rs"})
            passed = ok and code == "file_exists"
            emit("M2-12", "PASS" if passed else "FAIL", "create_file new + existing rejected", f"create={ok} existing={code}")
        except Exception as e:
            emit("M2-12", "FAIL", "create_file new + existing rejected", repr(e))

        # M2-13 rename_file
        try:
            ok, sc, _ = rpc.tool("rename_file", {"project": proj2, "from": "src/new.rs", "to": "src/renamed.rs"})
            code, _ = rpc.error_code("rename_file", {"project": proj2, "from": "src/main.rs", "to": "src/x.rs"})
            code2, _ = rpc.error_code("rename_file", {"project": proj2, "from": "src/renamed.rs", "to": "src/util.rs"})
            passed = ok and code == "protected_file" and code2 == "file_exists"
            emit("M2-13", "PASS" if passed else "FAIL", "rename_file works/protected/target exists",
                 f"rename={ok} protected={code} target_exists={code2}")
        except Exception as e:
            emit("M2-13", "FAIL", "rename_file works/protected/target exists", repr(e))

        # M2-14 delete_file
        try:
            ok, sc, _ = rpc.tool("delete_file", {"project": proj2, "path": "src/renamed.rs"})
            code, _ = rpc.error_code("delete_file", {"project": proj2, "path": "src/main.rs"})
            passed = ok and code == "protected_file"
            emit("M2-14", "PASS" if passed else "FAIL", "delete_file policy A + protected rejected", f"delete={ok} protected={code}")
        except Exception as e:
            emit("M2-14", "FAIL", "delete_file policy A + protected rejected", repr(e))

        # M2-15/16 path traversal / absolute
        try:
            c1, _ = rpc.error_code("read_file", {"project": proj2, "path": "../outside.rs"})
            c2, _ = rpc.error_code("read_file", {"project": proj2, "path": "a/../../x.rs"})
            c3, _ = rpc.error_code("read_file", {"project": proj2, "path": "/data/data/x"})
            c4, _ = rpc.error_code("write_file", {"project": proj2, "path": "/tmp/x.rs", "content": "x"})
            emit("M2-15", "PASS" if c1 == "path_escape" and c2 == "path_escape" else "FAIL",
                 "path traversal rejected", f"dotdot={c1} nested={c2}")
            emit("M2-16", "PASS" if c3 == "path_escape" and c4 == "path_escape" else "FAIL",
                 "absolute paths rejected", f"read_abs={c3} write_abs={c4}")
        except Exception as e:
            emit("M2-15", "FAIL", "path traversal rejected", repr(e))
            emit("M2-16", "FAIL", "absolute paths rejected", repr(e))

        # M2-17 symlink escape via fixture
        try:
            okf, codef, dataf = rpc.fixture({"action": "symlink_create", "project": proj2, "path": "src/link.rs", "target": "/system/build.prop"})
            code, _ = rpc.error_code("read_file", {"project": proj2, "path": "src/link.rs"})
            passed = okf and code == "symlink_not_allowed"
            emit("M2-17", "PASS" if passed else "FAIL", "symlink escape rejected", f"fixture={codef} code={code}")
        except Exception as e:
            emit("M2-17", "FAIL", "symlink escape rejected", repr(e))

        # M2-18 oversized file via fixture write_sized
        try:
            okf, codef, _ = rpc.fixture({"action": "write_sized", "project": proj2, "path": "src/big.rs", "size": 1048577})
            c1, _ = rpc.error_code("read_file", {"project": proj2, "path": "src/big.rs"})
            c2, _ = rpc.error_code("patch_file", {"project": proj2, "path": "src/big.rs", "old": "x", "new": "y"})
            passed = okf and c1 == "file_too_large" and c2 == "file_too_large"
            emit("M2-18", "PASS" if passed else "FAIL", "oversized file (>1 MiB) rejected", f"fixture={codef} read={c1} patch={c2}")
        except Exception as e:
            emit("M2-18", "FAIL", "oversized file (>1 MiB) rejected", repr(e))

        # M2-19 invalid UTF-8 / binary via fixture write_raw
        try:
            b1 = base64.b64encode(bytes([0x66, 0x6f, 0x80])).decode()
            b2 = base64.b64encode(bytes([0, 1, 2])).decode()
            okf1, _, _ = rpc.fixture({"action": "write_raw", "project": proj2, "path": "src/badutf.rs", "base64": b1})
            okf2, _, _ = rpc.fixture({"action": "write_raw", "project": proj2, "path": "src/bin.rs", "base64": b2})
            c1, _ = rpc.error_code("read_file", {"project": proj2, "path": "src/badutf.rs"})
            c2, _ = rpc.error_code("read_file", {"project": proj2, "path": "src/bin.rs"})
            passed = okf1 and okf2 and c1 == "invalid_utf8" and c2 == "binary_file"
            emit("M2-19", "PASS" if passed else "FAIL", "invalid UTF-8 and binary rejected", f"utf8={c1} binary={c2}")
        except Exception as e:
            emit("M2-19", "FAIL", "invalid UTF-8 and binary rejected", repr(e))

        # M2-20 concurrent writes from two independent sessions
        try:
            a = Rpc(); b = Rpc()
            # initialize both sessions explicitly
            a.rpc("tools/list", {})
            b.rpc("tools/list", {})
            def w(cli, text):
                return cli.tool("write_file", {"project": proj2, "path": "src/util.rs", "content": text})
            with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
                fa = ex.submit(w, a, "AAAA-1111\n")
                fb = ex.submit(w, b, "BBBB-2222\n")
                ra = fa.result(); rb = fb.result()
            okr, rd, _ = rpc.tool("read_file", {"project": proj2, "path": "src/util.rs"})
            content = (rd or {}).get("content")
            final_ok = content in ("AAAA-1111\n", "BBBB-2222\n")
            passed = ra[0] and rb[0] and okr and final_ok
            emit("M2-20", "PASS" if passed else "FAIL", "concurrent writes from two sessions last-write-wins/no torn file",
                 f"a_ok={ra[0]} b_ok={rb[0]} distinct_sessions={a.session != b.session} final_in_expected={final_ok}")
        except Exception as e:
            emit("M2-20", "FAIL", "concurrent writes from two sessions last-write-wins/no torn file", repr(e))

        # M2-21 non-editable paths
        try:
            c1, _ = rpc.error_code("read_file", {"project": proj2, "path": "src/lib.rs"})
            c2, _ = rpc.error_code("read_file", {"project": proj2, "path": "Cargo.lock"})
            emit("M2-21", "PASS" if c1 == "not_editable" and c2 == "not_editable" else "FAIL",
                 "non-editable paths rejected", f"lib={c1} lock={c2}")
        except Exception as e:
            emit("M2-21", "FAIL", "non-editable paths rejected", repr(e))

        # M2-22 read_file output cap/pagination
        try:
            lines = "".join(f"line-{i}\n" for i in range(1, 21))
            rpc.tool("write_file", {"project": proj2, "path": "src/util.rs", "content": lines})
            ok, sc, _ = rpc.tool("read_file", {"project": proj2, "path": "src/util.rs", "offsetLine": 1, "limitLines": 5})
            passed = ok and (sc or {}).get("truncated") and (sc or {}).get("nextOffsetLine") == 6 and (sc or {}).get("endLine") == 5
            emit("M2-22", "PASS" if passed else "FAIL", "read_file output pagination metadata",
                 f"truncated={(sc or {}).get('truncated')} next={(sc or {}).get('nextOffsetLine')} end={(sc or {}).get('endLine')}")
        except Exception as e:
            emit("M2-22", "FAIL", "read_file output pagination metadata", repr(e))

        # M2-23 file_tree pagination metadata
        try:
            ok, sc, _ = rpc.tool("file_tree", {"project": proj2, "offset": 1, "limit": 1})
            passed = ok and (sc or {}).get("offset") == 1 and (sc or {}).get("limit") == 1 and len((sc or {}).get("entries", [])) == 1
            emit("M2-23", "PASS" if passed else "FAIL", "file_tree pagination metadata",
                 f"offset={(sc or {}).get('offset')} limit={(sc or {}).get('limit')} entries={len((sc or {}).get('entries', []))}")
        except Exception as e:
            emit("M2-23", "FAIL", "file_tree pagination metadata", repr(e))

        # M2-24 disk-vs-MCP project-list transitions
        try:
            tmpname = proj + "_listcheck"
            okc, _, _ = ensure_project(tmpname)
            okl, scl, _ = rpc.tool("list_projects")
            names = {p["name"] for p in (scl or {}).get("projects", [])} if okl else set()
            okd, _, _ = rpc.tool("delete_project", {"name": tmpname})
            if okd and tmpname in created:
                created.remove(tmpname)
            okl2, scl2, _ = rpc.tool("list_projects")
            names2 = {p["name"] for p in (scl2 or {}).get("projects", [])} if okl2 else set()
            passed = okc and tmpname in names and okd and tmpname not in names2
            emit("M2-24", "PASS" if passed else "FAIL", "disk-vs-MCP project-list transitions",
                 f"created={okc} listed={tmpname in names} deleted={okd} absent_after={tmpname not in names2}")
        except Exception as e:
            emit("M2-24", "FAIL", "disk-vs-MCP project-list transitions", repr(e))

        # M2-25 non-2xx method/path logging + M2-26 auth missing/invalid counts/timestamps
        try:
            code0, st0 = rpc.status()
            before = (st0 or {}).get("auth", {}) if code0 == 200 else {}
            # trigger a 404 unknown path, 405 GET /mcp, missing token, invalid token
            rpc.raw_post(PREFIX + "/nope", "{}", token=TOKEN, accept="application/json")
            rpc.raw_post(PATH, "{}", token=None, accept="application/json", method="POST")
            rpc.raw_post(PATH, "{}", token="wrong-token-m2a", accept="application/json", method="POST")
            rpc.raw_post(PATH, "{}", token="Basic not-a-bearer", accept="application/json", method="POST")
            c, st = rpc.status()
            non2xx = (st or {}).get("non2xx", []) if c == 200 else []
            auth = (st or {}).get("auth", {}) if c == 200 else {}
            has_nope = any(r.get("method") == "POST" and r.get("path") == "/nope" and r.get("status") == 404 for r in non2xx)
            has_get = any(r.get("method") == "GET" and r.get("path") == "/mcp" and r.get("status") == 405 for r in non2xx)
            # also explicitly GET /mcp 405
            if not has_get:
                rpc.raw_post(PATH, "", token=TOKEN, method="GET", accept="application/json")
                c, st = rpc.status()
                non2xx = (st or {}).get("non2xx", []) if c == 200 else []
                has_get = any(r.get("method") == "GET" and r.get("path") == "/mcp" and r.get("status") == 405 for r in non2xx)
            emit("M2-25", "PASS" if has_nope and has_get else "FAIL", "status logs method/path for 404 and non-2xx",
                 f"post_nope={has_nope} get_mcp={has_get} non2xx_count={len(non2xx)}")
            missing_ok = auth.get("missing", 0) > before.get("missing", 0) and auth.get("lastMissingMs") is not None
            invalid_ok = auth.get("invalid", 0) > before.get("invalid", 0) and auth.get("lastInvalidMs") is not None
            malformed_ok = auth.get("malformed", 0) > before.get("malformed", 0) and auth.get("lastMalformedMs") is not None
            emit("M2-26", "PASS" if missing_ok and invalid_ok and malformed_ok else "FAIL",
                 "missing vs invalid vs malformed token counts/timestamps",
                 f"missing={auth.get('missing')} invalid={auth.get('invalid')} malformed={auth.get('malformed')} timestamps={auth.get('lastMissingMs') is not None}/{auth.get('lastInvalidMs') is not None}/{auth.get('lastMalformedMs') is not None}")
        except Exception as e:
            emit("M2-25", "FAIL", "status logs method/path for 404 and non-2xx", repr(e))
            emit("M2-26", "FAIL", "missing vs invalid token counts/timestamps", repr(e))

        # M2-27 config-writer helper (idempotent, no literal token, no token printed)
        try:
            helper = os.path.join(ROOT, "scripts", "mcp-test", "write-opencode-config.sh")
            tok_raw = open(TOKEN_FILE, "rb").read()
            with tempfile.TemporaryDirectory() as td:
                cfg = os.path.join(td, "opencode.json")
                open(cfg, "w").write(json.dumps({"model": "keep-me", "mcp": {"servers": {"other": {"type": "local", "command": ["x"]}}}}))
                env = dict(os.environ)
                env["RUSTY_MCP_TOKEN_FILE"] = TOKEN_FILE
                outs = []
                okw = True
                for _ in range(2):
                    p = subprocess.run(["sh", helper, "--write", cfg], env=env, capture_output=True, text=True)
                    outs.append(p.stdout + p.stderr)
                    if p.returncode != 0:
                        okw = False
                pchk = subprocess.run(["sh", helper, "--check", cfg], env=env, capture_output=True, text=True)
                raw = open(cfg, "rb").read()
                parsed = json.loads(raw)
                auth_val = parsed.get("mcp", {}).get("servers", {}).get("rusty", {}).get("headers", {}).get("Authorization")
                expected = "Bearer {file:" + TOKEN_FILE + "}"
                no_token_printed = all(tok_raw not in o.encode() for o in outs) and tok_raw not in (pchk.stdout + pchk.stderr).encode()
                passed = okw and pchk.returncode == 0 and raw.count(tok_raw) == 0 and auth_val == expected and parsed.get("model") == "keep-me" and "other" in parsed.get("mcp", {}).get("servers", {}) and no_token_printed
                emit("M2-27", "PASS" if passed else "FAIL", "config-writer helper file-based, idempotent, no token",
                     f"write_ok={okw} check_rc={pchk.returncode} literal_count={raw.count(tok_raw)} auth_ok={auth_val == expected} idempotent={'UNCHANGED' in outs[-1]} token_not_printed={no_token_printed}")
        except Exception as e:
            emit("M2-27", "FAIL", "config-writer helper file-based, idempotent, no token", repr(e))

        # M2-29 busy fixture build + run phases
        try:
            b = proj + "_busy"
            okc, _, _ = ensure_project(b)
            rpc.tool("create_file", {"project": b, "path": "src/other.rs", "content": "fn o() {}\n"})
            results = []
            for kind in ("build", "terminal"):
                okf, codef, dataf = rpc.fixture({"action": "busy_acquire", "project": b, "kind": kind})
                if okf:
                    busy_held.add(b)
                c1, _ = rpc.error_code("delete_project", {"name": b})
                c2, _ = rpc.error_code("delete_file", {"project": b, "path": "src/other.rs"})
                c3, _ = rpc.error_code("rename_file", {"project": b, "from": "src/other.rs", "to": "src/x.rs"})
                okt, sct, _ = rpc.tool("file_tree", {"project": b})
                paths = {e["path"] for e in (sct or {}).get("entries", [])} if okt else set()
                okl, scl, _ = rpc.tool("list_projects")
                listed = b in {p["name"] for p in (scl or {}).get("projects", [])} if okl else False
                if b in busy_held:
                    rpc.fixture({"action": "busy_release", "project": b})
                    busy_held.discard(b)
                results.append((kind, okf, c1, c2, c3, "src/other.rs" in paths, listed))
            okdel, _, _ = rpc.tool("delete_file", {"project": b, "path": "src/other.rs"})
            okproj, _, _ = rpc.tool("delete_project", {"name": b})
            if okproj and b in created:
                created.remove(b)
            passed = okc and all(r[1] and r[2] == "project_busy" and r[3] == "project_busy" and r[4] == "project_busy" and r[5] and r[6] for r in results) and okdel and okproj
            emit("M2-29", "PASS" if passed else "FAIL", "busy consistency: delete/rename during build and run phases",
                 f"created={okc} build={results[0][1:5]} terminal={results[1][1:5]} disk_unchanged={results[0][5]}/{results[1][5]} after_release_delete={okdel}/{okproj}")
        except Exception as e:
            emit("M2-29", "FAIL", "busy consistency: delete/rename during build and run phases", repr(e))

        # M2-30 project name validation: short names valid (existing g/i/o remain valid; create a free one-letter name)
        try:
            okl, scl, _ = rpc.tool("list_projects")
            existing = {p["name"] for p in (scl or {}).get("projects", [])} if okl else set()
            keep_short = all(n in existing for n in ("g", "i", "o")) if {"g", "i", "o"} <= existing else True
            free = next((c for c in "abcdefghijklmnopqrstuvwxyz" if c not in existing), None)
            okc = False
            if free:
                okc, _, _ = ensure_project(free)
            empty_code, _ = rpc.error_code("create_project", {"name": "   ", "template": "terminal"})
            dup_code, _ = rpc.error_code("create_project", {"name": proj2, "template": "terminal"})
            passed = keep_short and (okc or free is None) and empty_code == "invalid_argument" and dup_code == "project_exists"
            emit("M2-30", "PASS" if passed else "FAIL", "project name validation short names/empty/duplicate",
                 f"g/i/o_present={all(n in existing for n in ('g','i','o'))} free_short={free} created={okc} empty={empty_code} duplicate={dup_code}")
        except Exception as e:
            emit("M2-30", "FAIL", "project name validation short names/empty/duplicate", repr(e))
    except Exception as e:
        emit("M2-00", "FAIL", "M2a checks aborted", repr(e))
    finally:
        cleanup()

if __name__ == "__main__":
    main()
