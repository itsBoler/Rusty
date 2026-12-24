#!/usr/bin/env python3
# M5 automated checks for scripts/mcp-test/run.sh m5 (cumulative M1..M5).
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
    print("RESULT\tM5-00\tFAIL\tmissing token in environment\t", flush=True)
    sys.exit(2)
u = urllib.parse.urlparse(URL)
HOST = u.hostname or "127.0.0.1"
PORT = u.port or 80
PATH = u.path or "/mcp"
PREFIX = os.path.dirname(PATH)
if PREFIX == "/":
    PREFIX = ""


def emit(cid, status, desc, evidence, raw=None):
    ev = str(evidence).replace("\t", " ").replace("\n", " ").replace("\r", " ")[:1600]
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
            c = http.client.HTTPConnection(HOST, PORT, timeout=60)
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
                           "clientInfo": {"name": "rusty-m5-test", "version": "0.1"}},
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

    def tool_full(self, name, args=None):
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
        ok, sc, err = self.tool_full(name, args)
        if not ok:
            raise RuntimeError(f"{name} failed: {err}")
        return sc

    def code(self, name, args=None):
        ok, sc, err = self.tool_full(name, args)
        if ok:
            return None
        code = (sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else None
        return code or (err or "error").split(":", 1)[0]

    def fixture(self, payload):
        code, data, _ = self.raw_post(PREFIX + "/test/fixture", json.dumps(payload))
        parsed = None
        try:
            parsed = json.loads(data)
        except Exception:
            pass
        return code == 200, code, parsed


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


def job_text(job):
    lines = (job.get("logs") or {}).get("lines") or []
    return "\n".join(x.get("text", "") for x in lines)


def wait_busy_free(rpc, timeout=4.0):
    end = time.monotonic() + timeout
    last = None
    while True:
        try:
            _, _, bq = rpc.fixture({"action": "busy_query", "project": "__rusty_cache__"})
            last = (bq or {}).get("active")
        except Exception:
            last = "error"
        if last is None:
            return True
        if time.monotonic() >= end:
            return False
        time.sleep(0.15)


def context_ok(c):
    required = [
        "timestampMs", "appVersion", "androidSdk", "abi", "deviceModel",
        "batteryLevelPct", "charging", "thermalStatus", "screenInteractive",
        "rustyForeground", "lastInputAgeMs", "availableMemoryBytes", "lowMemory",
        "inputCount", "appPauseCount", "foregroundApp",
    ]
    return isinstance(c, dict) and all(k in c for k in required)


def validate_result(r, expect_id=None, expect_mode=None, expect_units=None, expect_repeats=None):
    if not isinstance(r, dict):
        return False, "not-object"
    fields = ["id", "name", "mode", "units", "repeats", "samples", "summary",
              "varianceThresholdPct", "varianceOk", "target", "assisted", "instructions",
              "clean", "cleanFailed", "context", "contextEnd", "extra"]
    missing = [k for k in fields if k not in r]
    if missing:
        return False, f"missing={missing}"
    if expect_id is not None and r.get("id") != expect_id:
        return False, f"id={r.get('id')}"
    if expect_mode is not None and r.get("mode") != expect_mode:
        return False, f"mode={r.get('mode')}"
    if expect_units is not None and r.get("units") != expect_units:
        return False, f"units={r.get('units')}"
    if expect_repeats is not None and r.get("repeats") != expect_repeats:
        return False, f"repeats={r.get('repeats')}"
    if r.get("mode") not in ("visible", "headless"):
        return False, f"bad-mode={r.get('mode')}"
    if not isinstance(r.get("samples"), list):
        return False, "samples-not-list"
    if r.get("varianceThresholdPct") != 40:
        return False, f"threshold={r.get('varianceThresholdPct')}"
    if not isinstance(r.get("varianceOk"), bool):
        return False, "varianceOk-not-bool"
    if not isinstance(r.get("clean"), bool) or not isinstance(r.get("cleanFailed"), list):
        return False, "clean-shape"
    if not context_ok(r.get("context")) or not context_ok(r.get("contextEnd")):
        return False, "context-shape"
    return True, "ok"


def result_map(job):
    results = ((job.get("benchmark") or {}).get("results")) or []
    return {r.get("id"): r for r in results if isinstance(r, dict)}


def spread_of(r):
    if isinstance(r.get("spreadPct"), (int, float)):
        return float(r["spreadPct"])
    s = r.get("summary") or {}
    if isinstance(s.get("spreadPct"), (int, float)):
        return float(s["spreadPct"])
    if isinstance(s.get("pssMb"), dict) and isinstance(s["pssMb"].get("spreadPct"), (int, float)):
        return float(s["pssMb"]["spreadPct"])
    return None


def main():
    rpc = Rpc()
    all_sc = []
    fast_by = {}
    fast_job = {}
    fast_job_id = None
    try:
        # Acquire test-mode screen wake lock so screen stays interactive during M5.
        ks_ok, ks_code, _ = rpc.fixture({"action": "keep_screen_on"})
        all_sc.append({"keep_screen_on": ks_code})

        # Start project snapshot (M5 must not create/leave user projects).
        try:
            start_projects = {p.get("name") for p in rpc.ok("list_projects").get("projects", [])}
        except Exception:
            start_projects = set()

        # --- M5-01 list_benchmarks ---------------------------------------------
        try:
            res = rpc.ok("list_benchmarks")
            all_sc.append(res)
            defs = {b.get("id"): b for b in res.get("benchmarks", []) if isinstance(b, dict)}
            ids = set(defs.keys())
            expected = {"3.1", "3.2", "3.3", "3.4", "3.5", "3.6", "3.7"}
            fields_ok = all(all(k in b for k in ("id", "name", "description", "units", "mode",
                                                 "assisted", "defaultRepeats", "target", "metric"))
                            for b in defs.values())
            modes_ok = (defs.get("3.7", {}).get("mode") == "headless"
                        and (defs.get("3.6") or {}).get("mode") == "visible"
                        and (defs.get("3.1") or {}).get("mode") == "visible")
            repeats_ok = (defs.get("3.2", {}).get("defaultRepeats") == 1
                          and defs.get("3.3", {}).get("defaultRepeats") == 1
                          and defs.get("3.4", {}).get("defaultRepeats") == 3
                          and defs.get("3.5", {}).get("defaultRepeats") == 3
                          and defs.get("3.6", {}).get("defaultRepeats") == 3
                          and defs.get("3.7", {}).get("defaultRepeats") == 3)
            assisted_ok = bool((defs.get("3.1") or {}).get("assisted")) and not bool((defs.get("3.7") or {}).get("assisted"))
            passed = ids == expected and fields_ok and modes_ok and repeats_ok and assisted_ok
            emit("M5-01", "PASS" if passed else "FAIL",
                 "list_benchmarks contains 3.1-3.7 with ids/units/modes/assisted/default repeats; 3.7 headless",
                 f"ids={sorted(ids)} fields={fields_ok} modes_ok={modes_ok} repeats_ok={repeats_ok} assisted_ok={assisted_ok}")
        except Exception as e:
            emit("M5-01", "FAIL", "list_benchmarks definitions", repr(e))

        # --- M5-02 fast suite structured clean results --------------------------
        try:
            r = rpc.ok("run_benchmark", {"suite": "fast"})
            all_sc.append(r)
            fast_job_id = r.get("jobId")
            ret_ok = (r.get("kind") == "benchmark" and r.get("status") == "queued"
                      and r.get("benchmarks") == ["3.4", "3.5", "3.6", "3.7"])
            job, why = wait_job(rpc, fast_job_id, 900)
            fast_job = job
            all_sc.append(job)
            bench = job.get("benchmark") or {}
            results = {x.get("id"): x for x in bench.get("results", []) if isinstance(x, dict)}
            fast_by = results
            structure = {}
            for bid, mode, units in (("3.4", "headless", "ms"), ("3.5", "headless", "ms"),
                                     ("3.6", "visible", "MB, % (100%=1 core)"), ("3.7", "headless", "MB")):
                okr, why_r = validate_result(results.get(bid), bid, mode, units, 3)
                structure[bid] = (okr, why_r, len(results.get(bid, {}).get("samples", [])) if isinstance(results.get(bid), dict) else 0)
            all_ok = all(v[0] for v in structure.values())
            clean_ok = all((results.get(bid, {}).get("clean") is True and results.get(bid, {}).get("cleanFailed") == [])
                           for bid in ("3.4", "3.5", "3.6", "3.7"))
            labels_ok = (results.get("3.6", {}).get("mode") == "visible"
                         and results.get("3.7", {}).get("mode") == "headless")
            passed = (ret_ok and why != "timeout" and job.get("status") == "succeeded"
                      and len(results) == 4 and all_ok and clean_ok and labels_ok
                      and bench.get("allClean") is True)
            ev = " ".join(f"{k}:{v[0]}/{v[1]}/n={v[2]}" for k, v in sorted(structure.items()))
            clean_details = " ".join(
                f"{bid}:clean={results.get(bid, {}).get('clean')}/failed={results.get(bid, {}).get('cleanFailed')}/ctx={[(results.get(bid, {}).get('context') or {}).get(k) for k in ('batteryLevelPct', 'charging', 'rustyForeground', 'lastInputAgeMs', 'screenInteractive', 'thermalStatus')]}"
                for bid in ("3.4", "3.5", "3.6", "3.7")
            )
            emit("M5-02", "PASS" if passed else "FAIL",
                 "run_benchmark fast suite returns structured results; modes labeled; clean when idle",
                 f"job={fast_job_id} status={job.get('status')} why={why} ret={ret_ok} clean={clean_ok} labels={labels_ok} {ev} {clean_details}")
        except Exception as e:
            emit("M5-02", "FAIL", "run_benchmark fast suite structured clean results", repr(e))

        # --- M5-03 noisy run via benchmark_noise + wait_for_idle:false ----------
        try:
            r = rpc.ok("run_benchmark", {"id": "3.5", "repeats": 1, "wait_for_idle": False})
            all_sc.append(r)
            nid = r.get("jobId")
            # Inject fixture noise immediately so it lands during the run (or just before snapshot).
            nf1, ncode1, _ = rpc.fixture({"action": "benchmark_noise", "count": 2})
            njob, nwhy = wait_job(rpc, nid, 120)
            all_sc.append(njob)
            nres = result_map(njob).get("3.5") or {}
            allowed = {"test_noise", "user_input_during_run", "input_age_lt_30s",
                       "rusty_left_foreground_during_run"}
            failed = set(nres.get("cleanFailed") or [])
            passed = (nf1 and nwhy != "timeout" and njob.get("status") == "succeeded"
                      and nres.get("clean") is False and bool(failed & allowed))
            emit("M5-03", "PASS" if passed else "FAIL",
                 "noisy run via benchmark_noise + wait_for_idle:false is flagged clean:false",
                 f"fixture_ok={nf1} job={njob.get('status')} clean={nres.get('clean')} cleanFailed={sorted(failed)}")
        except Exception as e:
            emit("M5-03", "FAIL", "noisy run clean:false", repr(e))

        # --- M5-04 get_benchmark_result by jobId and id -------------------------
        try:
            by_job = rpc.ok("get_benchmark_result", {"jobId": fast_job_id})
            all_sc.append(by_job)
            by_id = rpc.ok("get_benchmark_result", {"id": "3.4"})
            all_sc.append(by_id)
            unknown_job = rpc.code("get_benchmark_result", {"jobId": "job-does-not-exist"})
            unknown_id = rpc.code("get_benchmark_result", {"id": "9.9"})
            job_match = (by_job.get("jobId") == fast_job_id
                         and by_job.get("status") == fast_job.get("status")
                         and result_map(by_job).get("3.4", {}).get("samples") == fast_by.get("3.4", {}).get("samples"))
            id_match = (by_id.get("id") == "3.4"
                        and by_id.get("mode") == "headless"
                        and by_id.get("samples") == fast_by.get("3.4", {}).get("samples")
                        and by_id.get("summary") == fast_by.get("3.4", {}).get("summary"))
            passed = (job_match and id_match and unknown_job == "job_not_found"
                      and unknown_id == "benchmark_not_run")
            emit("M5-04", "PASS" if passed else "FAIL",
                 "get_benchmark_result: jobId snapshot matches job; id returns persisted latest; unknown errors",
                 f"job_match={job_match} id_match={id_match} unknown_job={unknown_job} unknown_id={unknown_id}")
        except Exception as e:
            emit("M5-04", "FAIL", "get_benchmark_result lookup", repr(e))

        # --- M5-05 repeated idle variance from fast-suite results ---------------
        try:
            details = []
            passed = True
            for bid in ("3.4", "3.5", "3.7"):
                r = fast_by.get(bid) or {}
                n = len(r.get("samples") or [])
                sp = spread_of(r)
                vok = r.get("varianceOk") is True
                good = n >= 2 and sp is not None and sp <= 40.0 and vok
                details.append(f"{bid}:n={n},spread={sp},varianceOk={vok},samples={r.get('samples')}")
                passed = passed and good
            emit("M5-05", "PASS" if passed else "FAIL",
                 "repeated idle runs within stated variance (spreadPct<=40, varianceOk true) for 3.4/3.5/3.7",
                 " ".join(details))
        except Exception as e:
            emit("M5-05", "FAIL", "repeated idle variance", repr(e))

        # --- M5-06 heavy benchmarks end-to-end ----------------------------------
        try:
            details = []
            passed = True
            for bid in ("3.2", "3.3"):
                r = rpc.ok("run_benchmark", {"id": bid, "repeats": 1})
                all_sc.append(r)
                hjob, hwhy = wait_job(rpc, r.get("jobId"), 1200)
                all_sc.append(hjob)
                hr = result_map(hjob).get(bid) or {}
                vok, vwhy = validate_result(hr, bid, "headless", "ms", 1)
                smp = hr.get("samples") or []
                target = hr.get("target")
                target_ok = isinstance(target, dict) and target.get("value") == 120000 and isinstance(target.get("met"), bool)
                clean_ok = hr.get("clean") is True and hr.get("cleanFailed") == []
                sample_ok = len(smp) == 1 and isinstance(smp[0], (int, float)) and smp[0] > 0
                good = (hwhy != "timeout" and hjob.get("status") == "succeeded" and vok and sample_ok
                        and target_ok and clean_ok)
                details.append(f"{bid}:{hjob.get('status')}/{vwhy}/valid={vok}({vwhy})/sample={smp}/target={target}/clean={hr.get('clean')}/{hr.get('cleanFailed')}")
                passed = passed and good
            busy_free = wait_busy_free(rpc)
            passed = passed and busy_free
            emit("M5-06", "PASS" if passed else "FAIL",
                 "heavy benchmarks 3.2/3.3 run end-to-end with structured ms results, target/report, no busy leak",
                 f"busy_free={busy_free} " + " | ".join(details))
        except Exception as e:
            emit("M5-06", "FAIL", "heavy benchmarks 3.2/3.3 end-to-end", repr(e))

        # --- M5-07 cancellable benchmark job + busy release ---------------------
        try:
            r = rpc.ok("run_benchmark", {"id": "3.3", "repeats": 1})
            all_sc.append(r)
            cid = r.get("jobId")
            running = False
            end = time.monotonic() + 30
            while time.monotonic() < end:
                j = rpc.ok("get_logs", {"jobId": cid, "offset": 0, "limit": 50})
                if j.get("status") == "running":
                    running = True
                    break
                if j.get("status") in ("succeeded", "failed", "cancelled", "stopped"):
                    break
                time.sleep(0.1)
            time.sleep(0.5)
            stop_res = rpc.ok("stop", {"jobId": cid})
            all_sc.append(stop_res)
            final, fwhy = wait_job(rpc, cid, 30)
            all_sc.append(final)
            busy_free = wait_busy_free(rpc)
            quick = rpc.ok("run_benchmark", {"id": "3.5", "repeats": 1, "wait_for_idle": False})
            all_sc.append(quick)
            qjob, qwhy = wait_job(rpc, quick.get("jobId"), 600)
            all_sc.append(qjob)
            busy_free2 = wait_busy_free(rpc)
            cancelled = (running and stop_res.get("status") in ("cancelled", "stopped")
                         and final.get("status") in ("cancelled", "stopped"))
            passed = (cancelled and busy_free and busy_free2
                      and qwhy != "timeout" and qjob.get("status") == "succeeded")
            emit("M5-07", "PASS" if passed else "FAIL",
                 "3.3 benchmark cancellable: stop -> cancelled, busy released, next benchmark starts",
                 f"running={running} stop={stop_res.get('status')} final={final.get('status')}/{fwhy} busy_free={busy_free} quick={qjob.get('status')}/{qwhy} busy_free_after={busy_free2}")
        except Exception as e:
            emit("M5-07", "FAIL", "benchmark cancellable + busy release", repr(e))

        # --- M5-08 assisted 3.1 ------------------------------------------------
        try:
            r = rpc.ok("run_benchmark", {"id": "3.1"})
            all_sc.append(r)
            ajob, awhy = wait_job(rpc, r.get("jobId"), 30)
            all_sc.append(ajob)
            ar = result_map(ajob).get("3.1") or {}
            avok, avwhy = validate_result(ar, "3.1", "visible", "ms")
            assisted_ok = (ar.get("assisted") is True and isinstance(ar.get("instructions"), str)
                           and len(ar.get("instructions") or "") > 9 and isinstance(ar.get("samples"), list))
            live = rpc.ok("get_benchmark_result", {"id": "3.1"})
            all_sc.append(live)
            live_ok = (live.get("id") == "3.1" and live.get("assisted") is True
                       and live.get("mode") == "visible" and isinstance(live.get("samples"), list)
                       and context_ok(live.get("context")))
            passed = (awhy != "timeout" and ajob.get("status") == "succeeded" and avok
                      and assisted_ok and live_ok)
            emit("M5-08", "PASS" if passed else "FAIL",
                 "assisted 3.1 returns structured assisted/visible result; get id 3.1 live samples model",
                 f"job={ajob.get('status')} valid={avok}({avwhy}) assisted={assisted_ok} live={live_ok} samples={len(ar.get('samples') or [])}")
        except Exception as e:
            emit("M5-08", "FAIL", "assisted 3.1 shape + live result", repr(e))

        # --- M5-10 get_logs/stop on benchmark job ------------------------------
        try:
            logs = rpc.ok("get_logs", {"jobId": fast_job_id, "offset": 0, "limit": 50})
            all_sc.append(logs)
            total = (logs.get("logs") or {}).get("totalLines", 0)
            text = job_text(logs)
            stop_done = rpc.ok("stop", {"jobId": fast_job_id})
            all_sc.append(stop_done)
            passed = (total > 0 and "Benchmark 3.4" in text
                      and stop_done.get("status") == "succeeded" and stop_done.get("stopped") is False)
            emit("M5-10", "PASS" if passed else "FAIL",
                 "get_logs/stop on benchmark job works; earlier cumulative rows unchanged",
                 f"totalLines={total} hasBenchmarkLog={'Benchmark 3.4' in text} stop_terminal={stop_done.get('status')}/{stop_done.get('stopped')}")
        except Exception as e:
            emit("M5-10", "FAIL", "get_logs/stop on benchmark job", repr(e))

        # --- M5-09 sanitization + no user projects -----------------------------
        try:
            blob = json.dumps(all_sc)
            token = open(TOKEN_FILE, "rb").read().decode("utf-8") if os.path.isfile(TOKEN_FILE) else TOKEN
            no_app_path = "/data/user/0/org.rusty.app" not in blob
            no_token_file = "/public/.rusty-mcp-token" not in blob
            no_token = (not token) or token not in blob
            end_projects = {p.get("name") for p in rpc.ok("list_projects").get("projects", [])}
            no_new = end_projects == start_projects
            passed = no_app_path and no_token_file and no_token and no_new
            emit("M5-09", "PASS" if passed else "FAIL",
                 "M5 responses/logs sanitized: no app-private paths or token; no user projects created/left",
                 f"no_app_path={no_app_path} no_token={no_token} no_token_file={no_token_file} project_sets_equal={no_new} count={len(end_projects)}")
            emit("M5-CLEANUP", "PASS" if no_new else "FAIL",
                 "M5 created/left no user projects",
                 f"start={len(start_projects)} end={len(end_projects)} leftover={sorted(end_projects - start_projects)}")
        except Exception as e:
            emit("M5-09", "FAIL", "M5 sanitization / cleanup", repr(e))
            emit("M5-CLEANUP", "FAIL", "M5 cleanup", repr(e))
    except Exception as e:
        emit("M5-00", "FAIL", "M5 checks aborted", repr(e))
    finally:
        try:
            rpc.fixture({"action": "keep_screen_off"})
        except Exception:
            pass


if __name__ == "__main__":
    main()
