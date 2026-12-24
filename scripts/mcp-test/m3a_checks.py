#!/usr/bin/env python3
# M3a automated checks for scripts/mcp-test/run.sh m3a (cumulative M1+M2a+M2b+M3a).
# Requires MCP test mode ON for the headless /test/ui check; reads RUSTY_MCP_URL/TOKEN.
import http.client
import json
import os
import time
import urllib.parse

URL = os.environ.get("RUSTY_MCP_URL", "http://127.0.0.1:8765/mcp")
TOKEN = os.environ.get("RUSTY_MCP_TOKEN", "")
u = urllib.parse.urlparse(URL)
HOST = u.hostname or "127.0.0.1"
PORT = u.port or 80
PATH = u.path or "/mcp"
PREFIX = os.path.dirname(PATH)
if PREFIX == "/":
    PREFIX = ""


def emit(cid, status, desc, evidence, raw=None):
    ev = str(evidence).replace("\t", " ").replace("\n", " ").replace("\r", " ")[:1500]
    print(f"RESULT\t{cid}\t{status}\t{desc}\t{ev}", flush=True)
    if raw is not None:
        r = str(raw).replace("\n", " ").replace("\r", " ")[:1500]
        print(f"RAW\t{cid}\t{r}", flush=True)


def raw_request(path, body, session=None, method="POST", auth=True):
    headers = {"Content-Type": "application/json", "Accept": "application/json"}
    if auth:
        headers["Authorization"] = "Bearer " + TOKEN
    if session:
        headers["Mcp-Session-Id"] = session
    c = http.client.HTTPConnection(HOST, PORT, timeout=30)
    c.request(method, path, body=json.dumps(body).encode() if isinstance(body, (dict, list)) else body, headers=headers)
    r = c.getresponse()
    data = r.read().decode("utf-8", "replace")
    hdrs = {k.lower(): v for k, v in r.getheaders()}
    c.close()
    return r.status, data, hdrs


class Rpc:
    def __init__(self):
        self.session = None
        self.serial = 0

    def init(self):
        code, data, hdrs = raw_request(PATH, {
            "jsonrpc": "2.0", "id": 1, "method": "initialize",
            "params": {"protocolVersion": "2025-11-25", "capabilities": {},
                       "clientInfo": {"name": "rusty-m3a-test", "version": "0.1"}},
        })
        if code != 200:
            return False, f"init-http={code}"
        self.session = hdrs.get("mcp-session-id")
        return (self.session is not None), "ok"

    def call_raw(self, name, args=None):
        if not self.session:
            ok, why = self.init()
            if not ok:
                return False, None, why
        self.serial += 1
        for attempt in (0, 1):
            code, data, _ = raw_request(PATH, {
                "jsonrpc": "2.0", "id": self.serial, "method": "tools/call",
                "params": {"name": name, "arguments": args or {}},
            }, session=self.session)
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

    def tool(self, name, args=None):
        return self.call_raw(name, args)

    def ok(self, name, args=None):
        ok, sc, err = self.tool(name, args)
        if not ok:
            raise RuntimeError(f"{name} failed: {err}")
        return sc

    def code(self, name, args=None):
        ok, sc, err = self.tool(name, args)
        if ok:
            return None, sc
        code = (sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else None
        return code or (err or "error").split(":", 1)[0], sc

    def ui(self):
        code, data, _ = raw_request(PREFIX + "/test/ui", {})
        if code != 200:
            return None
        try:
            return json.loads(data)
        except Exception:
            return None


def wait_job(rpc, job_id, timeout=180, until_text=None):
    deadline = time.monotonic() + timeout
    last = None
    while True:
        last = rpc.ok("get_logs", {"jobId": job_id, "offset": 0, "limit": 1000})
        if until_text and until_text in json.dumps(last):
            return last, "text"
        if last.get("status") in ("succeeded", "failed", "cancelled", "stopped"):
            return last, "terminal"
        if time.monotonic() >= deadline:
            return last, "timeout"
        time.sleep(0.3)


def logs_text(job_json):
    lines = (job_json.get("logs") or {}).get("lines") or []
    return "\n".join(x.get("text", "") for x in lines)


def main():
    created = []

    def ensure_project(name, template="terminal"):
        ok, sc, err = rpc.tool("create_project", {"name": name, "template": template})
        if ok:
            created.append(sc["project"]["name"])
        return ok, sc, err

    def cleanup():
        for name in list(created):
            try:
                rpc.tool("stop", {"project": name})
            except Exception:
                pass
            ok, sc, _ = rpc.tool("delete_project", {"name": name})
            if ok or (sc or {}).get("error", {}).get("code") == "project_not_found":
                created.remove(name)
        try:
            ok, sc, _ = rpc.tool("list_projects")
            if ok:
                names = {p["name"] for p in sc.get("projects", [])}
                left = [n for n in created if n in names]
                emit("M3A-CLEANUP", "PASS" if not left else "FAIL", "M3a throwaway projects cleaned up",
                     "leftover=" + (",".join(left) if left else "0"))
            else:
                emit("M3A-CLEANUP", "FAIL", "M3a throwaway projects cleaned up", "list_projects failed")
        except Exception as e:
            emit("M3A-CLEANUP", "FAIL", "M3a throwaway projects cleaned up", repr(e))

    rpc = Rpc()
    suffix = str(time.time_ns())
    term = "m3a_t_" + suffix
    loop_proj = "m3a_loop_" + suffix
    gfx = "m3a_gfx_" + suffix
    headless = "m3a_h_" + suffix
    all_responses = []
    known_job_id = None
    screen = {}

    try:
        # --- M3a-01 terminal build async + paginated logs -------------------------
        try:
            ok, sc, err = ensure_project(term)
            if not ok:
                raise RuntimeError(f"create_project failed: {err}")
            rpc.ok("write_file", {"project": term, "path": "src/main.rs",
                                  "content": 'fn main() {\n    println!("M3A_BUILD_OK");\n}\n'})
            t0 = time.monotonic()
            res = rpc.ok("build", {"project": term})
            start_ms = int((time.monotonic() - t0) * 1000)
            job_id = res.get("jobId")
            known_job_id = job_id
            job, why = wait_job(rpc, job_id, 180)
            all_responses.append(job)
            p1 = rpc.ok("get_logs", {"jobId": job_id, "offset": 0, "limit": 2})
            total = p1["logs"]["totalLines"]
            lines1 = len(p1["logs"]["lines"])
            paged = lines1 <= 2 and total > 0
            next_ok = True
            if total > 2:
                next_ok = p1["logs"].get("truncated") is True and p1["logs"].get("nextOffset") == 2
                p2 = rpc.ok("get_logs", {"jobId": job_id, "offset": 2, "limit": 2})
                next_ok = next_ok and len(p2["logs"]["lines"]) <= 2 and p2["logs"]["offset"] == 2
            passed = (
                job_id and start_ms < 5000 and why != "timeout" and job.get("status") == "succeeded"
                and (job.get("build") or {}).get("success") is True and paged and next_ok
            )
            emit("M3a-01", "PASS" if passed else "FAIL",
                 "build returns jobId quickly; terminal build succeeds; get_logs paginates",
                 f"job={job_id} start_ms={start_ms} status={job.get('status')} totalLines={total} page1={lines1} next_ok={next_ok}")
        except Exception as e:
            emit("M3a-01", "FAIL", "build returns jobId quickly; terminal build succeeds; get_logs paginates", repr(e))

        # --- M3a-02 build failure diagnostics file:line:column -------------------
        try:
            rpc.ok("write_file", {"project": term, "path": "src/main.rs",
                                  "content": 'fn main() {\n    let x: u32 = "oops";\n    let _ = x;\n}\n'})
            res = rpc.ok("build", {"project": term})
            job, why = wait_job(rpc, res["jobId"], 120)
            all_responses.append(job)
            diags = ((job.get("build") or {}).get("diagnostics")) or []
            err_diags = [d for d in diags if d.get("level") == "error"]
            good = any(
                d.get("file") == "src/main.rs" and d.get("line") == 2 and d.get("column") == 18
                for d in err_diags
            )
            passed = why != "timeout" and job.get("status") == "failed" and (job.get("build") or {}).get("success") is False and good
            emit("M3a-02", "PASS" if passed else "FAIL",
                 "build failure reports correct project-relative file:line:column",
                 f"status={job.get('status')} errors={[(d.get('file'), d.get('line'), d.get('column'), d.get('code')) for d in err_diags[:3]]}")
        except Exception as e:
            emit("M3a-02", "FAIL", "build failure reports correct project-relative file:line:column", repr(e))

        # --- M3a-03 terminal run job + program output ----------------------------
        try:
            rpc.ok("write_file", {"project": term, "path": "src/main.rs",
                                  "content": 'fn main() {\n    println!("M3A_RUN_OK");\n}\n'})
            res = rpc.ok("run", {"project": term})
            job, why = wait_job(rpc, res["jobId"], 180)
            all_responses.append(job)
            text = logs_text(job)
            run = job.get("run") or {}
            passed = why != "timeout" and job.get("status") == "succeeded" and run.get("exitCode") == 0 and "M3A_RUN_OK" in text
            emit("M3a-03", "PASS" if passed else "FAIL",
                 "run executes terminal program; output in logs; exit code 0",
                 f"job={res.get('jobId')} status={job.get('status')} exit={run.get('exitCode')} output_found={'M3A_RUN_OK' in text}")
        except Exception as e:
            emit("M3a-03", "FAIL", "run executes terminal program; output in logs; exit code 0", repr(e))

        # --- M3a-04 / M3a-09 stop loop {} + busy consistency ---------------------
        try:
            ok, sc, err = ensure_project(loop_proj)
            if not ok:
                raise RuntimeError(f"create_project failed: {err}")
            rpc.ok("write_file", {"project": loop_proj, "path": "src/main.rs",
                                  "content": 'fn main() {\n    loop {}\n}\n'})
            rpc.ok("create_file", {"project": loop_proj, "path": "src/other.rs", "content": "fn o() {}\n"})
            res = rpc.ok("run", {"project": loop_proj})
            job_id = res["jobId"]
            # Wait until the program is actually running (build finished).
            running_job = None
            deadline = time.monotonic() + 180
            while time.monotonic() < deadline:
                j = rpc.ok("get_logs", {"jobId": job_id, "offset": 0, "limit": 1000})
                if "running program" in logs_text(j) or j.get("status") == "running" and "Build succeeded" in logs_text(j):
                    running_job = j
                    break
                if j.get("status") in ("succeeded", "failed", "cancelled", "stopped"):
                    running_job = j
                    break
                time.sleep(0.3)
            all_responses.append(running_job)
            if running_job is None or "running program" not in logs_text(running_job):
                raise RuntimeError(f"loop program did not reach running state: status={running_job.get('status') if running_job else None}")
            c_del, _ = rpc.code("delete_project", {"name": loop_proj})
            c_ren, _ = rpc.code("rename_file", {"project": loop_proj, "from": "src/other.rs", "to": "src/x.rs"})
            c_delf, _ = rpc.code("delete_file", {"project": loop_proj, "path": "src/other.rs"})
            tree = rpc.ok("file_tree", {"project": loop_proj})
            paths = sorted(e["path"] for e in tree.get("entries", []))
            listed = any(p["name"] == loop_proj for p in rpc.ok("list_projects").get("projects", []))
            busy_ok = c_del == "project_busy" and c_ren == "project_busy" and c_delf == "project_busy" and "src/other.rs" in paths and listed
            emit("M3a-09", "PASS" if busy_ok else "FAIL",
                 "MCP run holds busy registry; delete/rename project/file -> project_busy",
                 f"delete_project={c_del} rename_file={c_ren} delete_file={c_delf} tree_has_other={'src/other.rs' in paths} listed={listed}")
            t0 = time.monotonic()
            stop_res = rpc.ok("stop", {"jobId": job_id})
            stop_ms = int((time.monotonic() - t0) * 1000)
            final, why = wait_job(rpc, job_id, 15)
            all_responses.append(final)
            del_after, _ = rpc.code("delete_project", {"name": loop_proj})
            if del_after is None and loop_proj in created:
                created.remove(loop_proj)
            stop_ok = (
                stop_res.get("status") == "stopped" and stop_res.get("stopped") is True
                and final.get("status") == "stopped" and del_after is None
            )
            emit("M3a-04", "PASS" if stop_ok else "FAIL",
                 "stop terminates loop {} reliably and releases busy",
                 f"stop_status={stop_res.get('status')} stop_ms={stop_ms} final={final.get('status')} delete_after={del_after}")
        except Exception as e:
            emit("M3a-04", "FAIL", "stop terminates loop {} reliably and releases busy", repr(e))
            emit("M3a-09", "FAIL", "MCP run holds busy registry; delete/rename project/file -> project_busy", repr(e))

        # --- M3a-05 graphics run: M3 rejects; M4+ accepts headless run job ------
        try:
            ok, sc, err = ensure_project(gfx, "graphics_triangle")
            if not ok:
                raise RuntimeError(f"create graphics failed: {err}")
            ok_run, sc_run, err_run = rpc.tool("run", {"project": gfx})
            if not ok_run:
                code = (sc_run or {}).get("error", {}).get("code")
                emit("M3a-05", "PASS" if code == "graphics_run_unsupported" else "FAIL",
                     "run on graphics project: M3 graphics_run_unsupported / M4 headless job",
                     f"code={code}")
            else:
                jid = sc_run.get("jobId")
                stop_res = rpc.ok("stop", {"jobId": jid}) if jid else {}
                if jid:
                    wait_job(rpc, jid, 15)
                passed = bool(jid) and stop_res.get("status") in ("cancelled", "stopped", "succeeded", "failed")
                emit("M3a-05", "PASS" if passed else "FAIL",
                     "run on graphics project: M3 graphics_run_unsupported / M4 headless job",
                     f"m4_headless_job={jid} stop_status={stop_res.get('status')}")
        except Exception as e:
            emit("M3a-05", "FAIL", "run on graphics project: M3 graphics_run_unsupported / M4 headless job", repr(e))

        # --- M3a-06 graphics build headless -------------------------------------
        try:
            res = rpc.ok("build", {"project": gfx})
            job, why = wait_job(rpc, res["jobId"], 600)
            all_responses.append(job)
            passed = why != "timeout" and job.get("status") == "succeeded" and (job.get("build") or {}).get("success") is True
            emit("M3a-06", "PASS" if passed else "FAIL",
                 "graphics project builds headless (build-only)",
                 f"status={job.get('status')} compiled={(job.get('build') or {}).get('compiled')} fresh={(job.get('build') or {}).get('fresh')} why={why}")
        except Exception as e:
            emit("M3a-06", "FAIL", "graphics project builds headless (build-only)", repr(e))

        # --- M3a-07 add_dependency cfg-if on graphics no wgpu rebuild ------------
        try:
            res = rpc.ok("add_dependency", {"project": gfx, "name": "cfg-if", "version": "1"})
            job, why = wait_job(rpc, res["jobId"], 300)
            all_responses.append(job)
            crates = (job.get("build") or {}).get("compiledCrates") or []
            bad = [c for c in crates if "wgpu" in c.lower() or "naga" in c.lower()]
            cargo_toml = rpc.ok("read_file", {"project": gfx, "path": "Cargo.toml"}).get("content", "")
            passed = (
                why != "timeout" and job.get("status") == "succeeded"
                and (job.get("build") or {}).get("success") is True and not bad
                and "cfg-if" in cargo_toml
            )
            emit("M3a-07", "PASS" if passed else "FAIL",
                 "add_dependency cfg-if on graphics project succeeds; no wgpu/naga rebuild",
                 f"status={job.get('status')} compiled={crates} wgpu_or_naga={bad} cfg_if_in_manifest={'cfg-if' in cargo_toml}")
        except Exception as e:
            emit("M3a-07", "FAIL", "add_dependency cfg-if on graphics project succeeds; no wgpu/naga rebuild", repr(e))

        # --- M3a-08 add_dependency validation -----------------------------------
        try:
            before = rpc.ok("read_file", {"project": gfx, "path": "Cargo.toml"}).get("content", "")
            c1, _ = rpc.code("add_dependency", {"project": gfx, "name": "../evil", "version": "1"})
            c2, _ = rpc.code("add_dependency", {"project": gfx, "name": "rusty", "version": "1"})
            c3, _ = rpc.code("add_dependency", {"project": gfx, "name": "x", "version": "1", "features": ["bad feature"]})
            c4, _ = rpc.code("add_dependency", {"project": gfx + "_missing", "name": "x", "version": "1"})
            after = rpc.ok("read_file", {"project": gfx, "path": "Cargo.toml"}).get("content", "")
            passed = c1 == "invalid_argument" and c2 == "dependency_exists" and c3 == "invalid_argument" and c4 == "project_not_found" and before == after
            emit("M3a-08", "PASS" if passed else "FAIL",
                 "add_dependency validation errors; no manifest change",
                 f"bad_name={c1} existing={c2} bad_feature={c3} missing={c4} unchanged={before == after}")
        except Exception as e:
            emit("M3a-08", "FAIL", "add_dependency validation errors; no manifest change", repr(e))

        # --- M3a-14 clear_build_cache job ---------------------------------------
        try:
            res = rpc.ok("clear_build_cache", {})
            job, why = wait_job(rpc, res["jobId"], 180)
            all_responses.append(job)
            cache = rpc.ok("get_cache_status", {})
            decisions = cache.get("cacheDecisions") or []
            last_cleared = bool(decisions) and decisions[-1].get("cleared") is True and decisions[-1].get("reason") == "cleared by MCP"
            passed = (
                why != "timeout" and job.get("status") == "succeeded"
                and cache.get("cacheSizeBytes") == 0 and cache.get("cacheKeyStored") == "(none)"
                and last_cleared
            )
            emit("M3a-14", "PASS" if passed else "FAIL",
                 "clear_build_cache job clears target and records cleared decision",
                 f"status={job.get('status')} clearedBytes={job.get('clearedBytes')} cacheSize={cache.get('cacheSizeBytes')} stored={cache.get('cacheKeyStored')} cleared_decision={last_cleared}")
        except Exception as e:
            emit("M3a-14", "FAIL", "clear_build_cache job clears target and records cleared decision", repr(e))

        # --- M3a-10 stop cancels in-progress warm_up job ------------------------
        try:
            res = rpc.ok("warm_up", {"force": True})
            job_id = res["jobId"]
            # Wait until it is actually running (cache was cleared, so warm-up is long).
            deadline = time.monotonic() + 30
            running = None
            while time.monotonic() < deadline:
                j = rpc.ok("get_logs", {"jobId": job_id, "offset": 0, "limit": 50})
                if j.get("status") == "running":
                    running = j
                    break
                if j.get("status") in ("succeeded", "failed", "cancelled", "stopped"):
                    running = j
                    break
                time.sleep(0.2)
            stop_res = rpc.ok("stop", {"jobId": job_id})
            final, why = wait_job(rpc, job_id, 15)
            all_responses.append(final)
            cancelled = stop_res.get("status") == "cancelled" and final.get("status") == "cancelled" and stop_res.get("stopped") is True
            # Busy must be released: a new warm_up job can start.
            res2 = rpc.ok("warm_up", {"force": True})
            busy_ok = bool(res2.get("jobId"))
            rpc.ok("stop", {"jobId": res2["jobId"]})
            wait_job(rpc, res2["jobId"], 15)
            emit("M3a-10", "PASS" if cancelled and busy_ok else "FAIL",
                 "stop cancels in-progress warm_up build job; busy released",
                 f"status_before={running.get('status') if running else None} stop={stop_res.get('status')} final={final.get('status')} next_job={res2.get('jobId')}")
        except Exception as e:
            emit("M3a-10", "FAIL", "stop cancels in-progress warm_up build job; busy released", repr(e))

        # --- M3a-15 warm_up job succeeds ----------------------------------------
        try:
            res = rpc.ok("warm_up", {"force": True})
            job, why = wait_job(rpc, res["jobId"], 600)
            all_responses.append(job)
            cache = rpc.ok("get_cache_status", {})
            passed = (
                why != "timeout" and job.get("status") == "succeeded" and job.get("ok") is True
                and cache.get("warmUpPending") is False
            )
            emit("M3a-15", "PASS" if passed else "FAIL",
                 "warm_up job succeeds and cache status shows warm-up complete",
                 f"status={job.get('status')} ok={job.get('ok')} warmUpPending={cache.get('warmUpPending')} cacheSize={cache.get('cacheSizeBytes')}")
        except Exception as e:
            emit("M3a-15", "FAIL", "warm_up job succeeds and cache status shows warm-up complete", repr(e))

        # --- M3a-12 diagnostics screen/cache values match -----------------------
        try:
            screen = rpc.ok("get_diagnostics_screen", {})
            cache = rpc.ok("get_cache_status", {})
            settings = rpc.ok("get_settings", {})
            keys_match = (
                screen.get("cacheKeyDerived") == cache.get("cacheKeyDerived")
                and screen.get("cacheKeyStored") == cache.get("cacheKeyStored")
                and screen.get("warmUpPending") == cache.get("warmUpPending")
                and screen.get("cacheSizeBytes") == cache.get("cacheSizeBytes")
                and screen.get("cacheSizeText") == cache.get("cacheSizeText")
                and screen.get("lastWarmUp") == cache.get("lastWarmUp")
                and len(screen.get("cacheDecisions") or []) == len(cache.get("cacheDecisions") or [])
                and settings.get("cacheSizeBytes") == cache.get("cacheSizeBytes")
                and screen.get("appVersion") == settings.get("appVersion")
            )
            emit("M3a-12", "PASS" if keys_match else "FAIL",
                 "get_diagnostics_screen/get_cache_status values match Diagnostics screen data",
                 f"derived={screen.get('cacheKeyDerived')} stored={screen.get('cacheKeyStored')} size={screen.get('cacheSizeBytes')} pending={screen.get('warmUpPending')} decisions={len(screen.get('cacheDecisions') or [])} match={keys_match}")
        except Exception as e:
            emit("M3a-12", "FAIL", "get_diagnostics_screen/get_cache_status values match Diagnostics screen data", repr(e))

        # --- M3a-13 last exits / toolchain / settings ---------------------------
        try:
            screen = rpc.ok("get_diagnostics_screen", {})
            exits = rpc.ok("get_last_exits", {})
            tc = rpc.ok("get_toolchain_info", {})
            settings = rpc.ok("get_settings", {})
            settings_raw = json.dumps(settings)
            token_ok = TOKEN not in settings_raw and "token" not in settings_raw.lower() or TOKEN not in settings_raw
            passed = (
                isinstance(exits.get("exits"), list)
                and tc.get("installed") is True and bool(tc.get("rustVersion")) and tc.get("sdkPresent") is True
                and settings.get("appVersion") == screen.get("appVersion")
                and TOKEN not in settings_raw and TOKEN not in json.dumps(tc)
                and settings.get("developerBuild") in (True, False)
            )
            emit("M3a-13", "PASS" if passed else "FAIL",
                 "get_last_exits/get_toolchain_info/get_settings read-only and token-free",
                 f"exits={len(exits.get('exits') or [])} installed={tc.get('installed')} rust={tc.get('rustVersion')} sdk={tc.get('sdkPresent')} settings_fields={sorted(settings.keys())}")
        except Exception as e:
            emit("M3a-13", "FAIL", "get_last_exits/get_toolchain_info/get_settings read-only and token-free", repr(e))

        # --- M3a-11 unknown job/limits/sanitization -----------------------------
        try:
            c1, _ = rpc.code("get_logs", {"jobId": "job-missing"})
            c2, _ = rpc.code("get_logs", {"jobId": known_job_id, "limit": 5000})
            c3, _ = rpc.code("stop", {"jobId": "job-missing"})
            c4, _ = rpc.code("stop", {"project": term})
            blob = json.dumps(all_responses)
            sanitized = "/data/user/0/org.rusty.app" not in blob and TOKEN not in blob and "/public/.rusty-mcp-token" not in blob
            passed = c1 == "job_not_found" and c2 == "invalid_argument" and c3 == "job_not_found" and c4 == "no_active_job" and sanitized
            emit("M3a-11", "PASS" if passed else "FAIL",
                 "unknown job/limits errors; logs/results sanitized (no app paths/token)",
                 f"unknown_logs={c1} bad_limit={c2} unknown_stop={c3} no_active={c4} sanitized={sanitized}")
        except Exception as e:
            emit("M3a-11", "FAIL", "unknown job/limits errors; logs/results sanitized (no app paths/token)", repr(e))

        # --- M3a-16 headless UI state unchanged ---------------------------------
        try:
            ok, sc, err = ensure_project(headless)
            if not ok:
                raise RuntimeError(f"create_project failed: {err}")
            rpc.ok("write_file", {"project": headless, "path": "src/main.rs",
                                  "content": 'fn main() {\n    println!("HEADLESS_OK");\n}\n'})
            before = rpc.ui()
            if before is None:
                raise RuntimeError("ui-state-unavailable (test mode off?)")
            b = rpc.ok("build", {"project": headless})
            bj, bw = wait_job(rpc, b["jobId"], 180)
            r = rpc.ok("run", {"project": headless})
            rj, rw = wait_job(rpc, r["jobId"], 180)
            after = rpc.ui()
            if after is None:
                raise RuntimeError("ui-state-unavailable after")
            fields = ["screen", "editorProject", "editorFile", "aiNotice", "banner"]
            same = all(before.get(f) == after.get(f) for f in fields)
            passed = (
                bw != "timeout" and rw != "timeout" and bj.get("status") == "succeeded"
                and rj.get("status") == "succeeded" and same
            )
            emit("M3a-16", "PASS" if passed else "FAIL",
                 "MCP build/run is headless: UI screen/editor/banner/notice unchanged",
                 f"build={bj.get('status')} run={rj.get('status')} screen={after.get('screen')} same_fields={same}")
        except Exception as e:
            emit("M3a-16", "FAIL", "MCP build/run is headless: UI screen/editor/banner/notice unchanged", repr(e))

    except Exception as e:
        emit("M3A-00", "FAIL", "M3a checks aborted", repr(e))
    finally:
        cleanup()


if __name__ == "__main__":
    main()
