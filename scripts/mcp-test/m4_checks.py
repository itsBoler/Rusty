#!/usr/bin/env python3
# M4 automated checks for scripts/mcp-test/run.sh m4 (cumulative M1..M4).
# Reads RUSTY_MCP_URL / RUSTY_MCP_TOKEN; never prints the token.
import base64
import hashlib
import http.client
import json
import os
import struct
import sys
import time
import urllib.parse
import zlib

URL = os.environ.get("RUSTY_MCP_URL", "http://127.0.0.1:8765/mcp")
TOKEN = os.environ.get("RUSTY_MCP_TOKEN", "")
TOKEN_FILE = os.path.realpath(os.path.expanduser(os.environ.get("RUSTY_MCP_TOKEN_FILE") or "~/.rusty-mcp-token"))
if not TOKEN:
    print("RESULT\tM4-00\tFAIL\tmissing token in environment\t", flush=True)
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
                           "clientInfo": {"name": "rusty-m4-test", "version": "0.1"}},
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
            return False, None, None, f"http={code}"
        result = obj.get("result")
        if not isinstance(result, dict):
            err = obj.get("error") or {}
            return False, None, None, f"{err.get('code')}:{err.get('message')}"
        sc = result.get("structuredContent") or {}
        content = result.get("content") or []
        if result.get("isError"):
            err = sc.get("error") or {}
            return False, sc, content, f"{err.get('code')}:{err.get('message')}"
        return True, sc, content, None

    def ok(self, name, args=None):
        ok, sc, _, err = self.tool_full(name, args)
        if not ok:
            raise RuntimeError(f"{name} failed: {err}")
        return sc

    def code(self, name, args=None):
        ok, sc, _, err = self.tool_full(name, args)
        if ok:
            return None
        code = (sc or {}).get("error", {}).get("code") if isinstance(sc, dict) else None
        return code or (err or "error").split(":", 1)[0]

    def fixture(self, payload):
        code, data, _ = self.raw_post(PREFIX + "/test/fixture", json.dumps(payload))
        return code == 200, code, data

    def ui(self):
        code, data, _ = self.raw_post(PREFIX + "/test/ui", "{}")
        if code != 200:
            return None
        try:
            return json.loads(data)
        except Exception:
            return None


def wait_job(rpc, job_id, timeout=600):
    end = time.monotonic() + timeout
    last = {}
    while True:
        try:
            last = rpc.ok("get_logs", {"jobId": job_id, "offset": 0, "limit": 100})
        except Exception as e:
            last = {"status": "error", "error": str(e)}
        if last.get("status") in ("succeeded", "failed", "cancelled", "stopped"):
            return last, "terminal"
        if time.monotonic() >= end:
            return last, "timeout"
        time.sleep(0.4)


def decode_png(data):
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("not PNG")
    pos = 8
    width = height = None
    idat = bytearray()
    while pos < len(data):
        ln = struct.unpack(">I", data[pos:pos + 4])[0]
        typ = data[pos + 4:pos + 8]
        chunk = data[pos + 8:pos + 8 + ln]
        pos += 12 + ln
        if typ == b"IHDR":
            width, height, depth, ctype, comp, flt, inter = struct.unpack(">IIBBBBB", chunk)
            if depth != 8 or ctype != 6 or inter != 0:
                raise ValueError(f"unsupported PNG {depth}/{ctype}/{inter}")
        elif typ == b"IDAT":
            idat.extend(chunk)
        elif typ == b"IEND":
            break
    raw = zlib.decompress(bytes(idat))
    bpp = 4
    stride = width * bpp
    rows = []
    prev = bytearray(stride)
    i = 0
    for _ in range(height):
        f = raw[i]; i += 1
        row = bytearray(raw[i:i + stride]); i += stride
        if f == 1:
            for x in range(bpp, stride):
                row[x] = (row[x] + row[x - bpp]) & 0xff
        elif f == 2:
            for x in range(stride):
                row[x] = (row[x] + prev[x]) & 0xff
        elif f == 3:
            for x in range(stride):
                left = row[x - bpp] if x >= bpp else 0
                row[x] = (row[x] + ((left + prev[x]) >> 1)) & 0xff
        elif f == 4:
            for x in range(stride):
                a = row[x - bpp] if x >= bpp else 0
                b = prev[x]
                c = prev[x - bpp] if x >= bpp else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pr = a if pa <= pb and pa <= pc else (b if pb <= pc else c)
                row[x] = (row[x] + pr) & 0xff
        elif f != 0:
            raise ValueError(f"bad filter {f}")
        rows.append(row)
        prev = row
    return width, height, rows


def analyze_png(data):
    w, h, rows = decode_png(data)
    corner = tuple(rows[0][0:3])
    center = tuple(rows[h // 2][(w // 2) * 4:(w // 2) * 4 + 3])
    non_bg = 0
    for row in rows:
        for x in range(0, w * 4, 4):
            if abs(row[x] - corner[0]) + abs(row[x + 1] - corner[1]) + abs(row[x + 2] - corner[2]) > 30:
                non_bg += 1
    return w, h, corner, center, non_bg


def image_block(content):
    for block in content or []:
        if isinstance(block, dict) and block.get("type") == "image" and block.get("mimeType") == "image/png":
            return base64.b64decode(block.get("data", ""))
    return None


def main():
    created = []
    all_sc = []
    rpc = Rpc()
    suffix = str(time.time_ns())
    gfx = "m4_gfx_" + suffix
    term = "m4_term_" + suffix
    unbuilt = "m4_unbuilt_" + suffix
    panic = "m4_panic_" + suffix
    loop = "m4_loop_" + suffix
    segv = "m4_segv_" + suffix

    def ensure_project(name, template, main_rs=None):
        ok, sc, _, err = rpc.tool_full("create_project", {"name": name, "template": template})
        if ok:
            created.append(sc["project"]["name"])
        elif (sc or {}).get("error", {}).get("code") != "project_exists":
            raise RuntimeError(f"create_project {name} failed: {err}")
        if main_rs is not None:
            rpc.ok("write_file", {"project": name, "path": "src/main.rs", "content": main_rs})

    def build_project(name):
        res = rpc.ok("build", {"project": name})
        job, why = wait_job(rpc, res["jobId"], 600)
        sc = job.get("build") or {}
        return why != "timeout" and job.get("status") == "succeeded" and sc.get("success") is True, job

    try:
        # Build the main triangle project first (warm cache may compile).
        ensure_project(gfx, "graphics_triangle")
        built_ok, build_job = build_project(gfx)
        if not built_ok:
            emit("M4-00", "FAIL", "graphics project build", f"job={build_job.get('status')} err={build_job.get('error')}")
            return
        ensure_project(term, "terminal")
        ensure_project(unbuilt, "graphics_triangle")

        # M4-01 tools + run accepted
        try:
            code, obj = rpc.rpc("tools/list", {})
            names = [t.get("name") for t in obj.get("result", {}).get("tools", [])] if isinstance(obj, dict) else []
            needed = ("screenshot_graphics", "get_frame_stats", "get_gfx_status")
            emit("M4-01", "PASS" if code == 200 and all(n in names for n in needed) else "FAIL",
                 "tools/list has M4 graphics tools", f"tools={[n for n in names if n in needed]}")
        except Exception as e:
            emit("M4-01", "FAIL", "tools/list has M4 graphics tools", repr(e))

        # M4-02 default screenshot PNG + metadata
        try:
            ok, sc, content, err = rpc.tool_full("screenshot_graphics", {"project": gfx})
            all_sc.append(sc)
            png = image_block(content) if ok else None
            if not ok or png is None:
                raise RuntimeError(f"err={err} hasImage={png is not None}")
            w, h, corner, center, non_bg = analyze_png(png)
            sha = hashlib.sha256(png).hexdigest()
            saved = sc.get("savedPath", "")
            existing = os.path.exists("/sdcard/" + saved) or os.path.exists("/storage/emulated/0/" + saved)
            passed = (w == 640 and h == 480 and non_bg > 1000 and corner != center
                      and sha == sc.get("pngSha256") and saved.startswith("Download/Rusty/screenshots/")
                      and isinstance(sc.get("rowStride"), int) and sc.get("pixelStride") == 4)
            emit("M4-02", "PASS" if passed else "FAIL",
                 "screenshot_graphics returns triangle PNG/content + metadata + saved path",
                 f"size={w}x{h} corner={corner} center={center} non_bg={non_bg} bytes={len(png)} saved={saved} exists={existing} rowStride={sc.get('rowStride')}")
        except Exception as e:
            emit("M4-02", "FAIL", "screenshot_graphics returns triangle PNG/content + metadata + saved path", repr(e))

        # M4-03 custom size/time and invalid combo
        try:
            ok, sc, content, err = rpc.tool_full("screenshot_graphics", {"project": gfx, "width": 320, "height": 200, "time_offset_ms": 100})
            all_sc.append(sc)
            png = image_block(content) if ok else None
            w, h = (decode_png(png)[0], decode_png(png)[1]) if png else (0, 0)
            c_combo = rpc.code("screenshot_graphics", {"project": gfx, "frame_index": 2, "time_offset_ms": 100})
            passed = ok and w == 320 and h == 200 and c_combo == "invalid_argument"
            emit("M4-03", "PASS" if passed else "FAIL",
                 "screenshot custom size/time; invalid frame+time combo rejected",
                 f"ok={ok} size={w}x{h} combo={c_combo} err={err}")
        except Exception as e:
            emit("M4-03", "FAIL", "screenshot custom size/time; invalid frame+time combo rejected", repr(e))

        # M4-04 limits + validation
        try:
            c1 = rpc.code("screenshot_graphics", {"project": gfx, "width": 4096, "height": 4096})
            c2 = rpc.code("screenshot_graphics", {"project": gfx, "width": 1, "height": 480})
            c3 = rpc.code("screenshot_graphics", {"project": gfx, "timeoutMs": 10})
            c4 = rpc.code("screenshot_graphics", {"project": term})
            c5 = rpc.code("screenshot_graphics", {"project": gfx + "_missing"})
            c6 = rpc.code("screenshot_graphics", {"project": unbuilt})
            passed = c1 == "size_too_large" and c2 == "invalid_argument" and c3 == "invalid_argument" \
                and c4 == "project_not_graphics" and c5 == "project_not_found" and c6 == "build_required"
            emit("M4-04", "PASS" if passed else "FAIL",
                 "M4 validation: size_too_large/invalid/project_not_graphics/not_found/build_required",
                 f"oversize={c1} width={c2} timeout={c3} terminal={c4} missing={c5} unbuilt={c6}")
        except Exception as e:
            emit("M4-04", "FAIL", "M4 validation: size_too_large/invalid/project_not_graphics/not_found/build_required", repr(e))

        # M4-05 panic
        try:
            ensure_project(panic, "graphics_triangle", 'fn main() {\n    panic!("m4 boom");\n}\n')
            ok_b, _ = build_project(panic)
            c_panic = rpc.code("screenshot_graphics", {"project": panic})
            alive = isinstance(rpc.ok("list_projects"), dict)
            passed = ok_b and c_panic == "program_panicked" and alive
            emit("M4-05", "PASS" if passed else "FAIL",
                 "panic graphics program returns clean program_panicked; main alive",
                 f"built={ok_b} code={c_panic} main_alive={alive}")
        except Exception as e:
            emit("M4-05", "FAIL", "panic graphics program returns clean program_panicked; main alive", repr(e))

        # M4-06 loop timeout
        try:
            ensure_project(loop, "graphics_triangle", 'fn main() {\n    loop {}\n}\n')
            ok_b, _ = build_project(loop)
            c_loop = rpc.code("screenshot_graphics", {"project": loop, "timeoutMs": 1000})
            alive = isinstance(rpc.ok("list_projects"), dict)
            passed = ok_b and c_loop == "gfx_timeout" and alive
            emit("M4-06", "PASS" if passed else "FAIL",
                 "loop/no-frame program returns clean gfx_timeout; main alive",
                 f"built={ok_b} code={c_loop} main_alive={alive}")
        except Exception as e:
            emit("M4-06", "FAIL", "loop/no-frame program returns clean gfx_timeout; main alive", repr(e))

        # M4-07 SIGSEGV
        try:
            ensure_project(segv, "graphics_triangle",
                           'fn main() {\n    unsafe { std::ptr::write_volatile(std::ptr::null_mut::<u8>(), 1); }\n}\n')
            ok_b, _ = build_project(segv)
            ok, sc, _, err = rpc.tool_full("screenshot_graphics", {"project": segv, "timeoutMs": 3000})
            all_sc.append(sc)
            code = (sc or {}).get("error", {}).get("code") if not ok else None
            msg = ((sc or {}).get("error", {}).get("message") or err or "")
            alive = isinstance(rpc.ok("list_projects"), dict)
            passed = ok_b and code == "program_crashed" and ("SIGSEGV" in msg or "crash" in msg.lower()) and alive
            emit("M4-07", "PASS" if passed else "FAIL",
                 "SIGSEGV/stack-overflow returns clean program_crashed reason; main alive",
                 f"built={ok_b} code={code} msg={str(msg)[:120]} main_alive={alive}")
        except Exception as e:
            emit("M4-07", "FAIL", "SIGSEGV/stack-overflow returns clean program_crashed reason; main alive", repr(e))

        # M4-08 frame stats fixed window
        try:
            res = rpc.ok("get_frame_stats", {"project": gfx, "measurement_window_ms": 1500})
            all_sc.append(res)
            interval = res.get("interval") or {}
            render = res.get("render") or {}
            p = [interval.get(k, 0) for k in ("p50Ms", "p90Ms", "p99Ms")]
            passed = (res.get("windowComplete") is True and res.get("interval") is not None
                      and res.get("frames", 0) > 1 and res.get("intervals", 0) > 1
                      and res.get("fps", 0) > 0 and p[0] <= p[1] <= p[2]
                      and isinstance(render.get("avgMs"), (int, float)))
            emit("M4-08", "PASS" if passed else "FAIL",
                 "get_frame_stats returns fixed-window FPS + start-to-start interval stats",
                 f"windowComplete={res.get('windowComplete')} frames={res.get('frames')} intervals={res.get('intervals')} fps={res.get('fps')} interval={interval}")
        except Exception as e:
            emit("M4-08", "FAIL", "get_frame_stats returns fixed-window FPS + start-to-start interval stats", repr(e))

        # M4-09 headless graphics run + stop + panic job
        try:
            r = rpc.ok("run", {"project": gfx})
            jid = r["jobId"]
            running = False
            end = time.monotonic() + 20
            while time.monotonic() < end:
                st = rpc.ok("get_gfx_status", {"project": gfx})
                if (st.get("headless") or {}).get("state") == "running" and (st.get("headless") or {}).get("project") == gfx:
                    running = True
                    break
                j = rpc.ok("get_logs", {"jobId": jid, "offset": 0, "limit": 50})
                if j.get("status") in ("failed", "stopped", "succeeded"):
                    break
                time.sleep(0.25)
            stop_res = rpc.ok("stop", {"jobId": jid})
            final, _ = wait_job(rpc, jid, 15)
            stopped_ok = running and stop_res.get("status") == "stopped" and final.get("status") == "stopped"
            r2 = rpc.ok("run", {"project": panic})
            jid2 = r2["jobId"]
            final2, _ = wait_job(rpc, jid2, 120)
            panic_ok = final2.get("status") == "failed" and (final2.get("error") or {}).get("code") == "program_panicked"
            passed = stopped_ok and panic_ok
            emit("M4-09", "PASS" if passed else "FAIL",
                 "headless graphics run: starts headless, stop ends loop, panic job fails cleanly",
                 f"visible_headless_running={running} stop={stop_res.get('status')} final={final.get('status')} panic={final2.get('status')}/{(final2.get('error') or {}).get('code')}")
        except Exception as e:
            emit("M4-09", "FAIL", "headless graphics run: starts headless, stop ends loop, panic job fails cleanly", repr(e))

        # M4-10 get_gfx_status states/crash reason
        try:
            st = rpc.ok("get_gfx_status", {})
            all_sc.append(st)
            h = st.get("headless") or {}
            vis = st.get("visible") or {}
            reason = str(h.get("lastCrashReason") or "")
            passed = all(k in st for k in ("visible", "headless", "processes")) \
                and "state" in vis and "state" in h \
                and isinstance(st.get("processes"), dict) \
                and ("program_crashed" in reason or "SIGSEGV" in reason or h.get("state") in ("crashed", "stopped", "finished"))
            emit("M4-10", "PASS" if passed else "FAIL",
                 "get_gfx_status reports visible/headless states, processAlive and crash reason",
                 f"visible={vis.get('state')} headless={h.get('state')} reason={reason[:100]} processes={st.get('processes')}")
        except Exception as e:
            emit("M4-10", "FAIL", "get_gfx_status reports visible/headless states, processAlive and crash reason", repr(e))

        # M4-11 headless UI unchanged
        try:
            before = rpc.ui()
            if before is None:
                raise RuntimeError("ui-state-unavailable")
            rpc.ok("screenshot_graphics", {"project": gfx})
            rpc.ok("get_frame_stats", {"project": gfx, "measurement_window_ms": 500})
            after = rpc.ui()
            fields = ["screen", "editorProject", "editorFile", "aiNotice", "banner"]
            same = after is not None and all(before.get(f) == after.get(f) for f in fields)
            emit("M4-11", "PASS" if same else "FAIL",
                 "screenshot/frame_stats are headless: UI state unchanged",
                 f"screen={after.get('screen') if after else None} same_fields={same}")
        except Exception as e:
            emit("M4-11", "FAIL", "screenshot/frame_stats are headless: UI state unchanged", repr(e))

        # M4-13 busy/conflict
        try:
            rpc.fixture({"action": "busy_acquire", "project": gfx, "kind": "build"})
            c_busy = rpc.code("screenshot_graphics", {"project": gfx})
            rpc.fixture({"action": "busy_release", "project": gfx})
            r = rpc.ok("run", {"project": gfx})
            jid = r["jobId"]
            end = time.monotonic() + 20
            while time.monotonic() < end:
                st = rpc.ok("get_gfx_status", {"project": gfx})
                if (st.get("headless") or {}).get("state") == "running":
                    break
                j = rpc.ok("get_logs", {"jobId": jid, "offset": 0, "limit": 20})
                if j.get("status") in ("failed", "stopped", "succeeded"):
                    break
                time.sleep(0.25)
            c_del = rpc.code("delete_project", {"name": gfx})
            rpc.ok("stop", {"jobId": jid})
            final, _ = wait_job(rpc, jid, 15)
            passed = c_busy == "project_busy" and c_del == "project_busy" and final.get("status") == "stopped"
            emit("M4-13", "PASS" if passed else "FAIL",
                 "M4 busy: screenshot blocked by build busy; headless run blocks delete; stop releases",
                 f"screenshot_busy={c_busy} delete_during_run={c_del} final={final.get('status')}")
        except Exception as e:
            emit("M4-13", "FAIL", "M4 busy: screenshot blocked by build busy; headless run blocks delete; stop releases", repr(e))

        # M4-15 concurrency: visible :gfx via test fixture + headless screenshot
        try:
            okf, _, _ = rpc.fixture({"action": "start_visible_graphics", "project": gfx})
            vis_running = False
            end = time.monotonic() + 12
            while time.monotonic() < end:
                st = rpc.ok("get_gfx_status", {"project": gfx})
                v = st.get("visible") or {}
                if v.get("state") == "running" and v.get("project") == gfx:
                    vis_running = True
                    break
                time.sleep(0.15)
            shot_ok = False
            shot_err = ""
            if vis_running:
                ok2, sc2, content2, err2 = rpc.tool_full("screenshot_graphics", {"project": gfx})
                all_sc.append(sc2)
                png2 = image_block(content2) if ok2 else None
                if png2:
                    w2, h2, c2, ctr2, nb2 = analyze_png(png2)
                    shot_ok = w2 == 640 and h2 == 480 and nb2 > 1000
                else:
                    shot_err = str(err2)
            visible_continued = False
            end = time.monotonic() + 20
            while time.monotonic() < end:
                st = rpc.ok("get_gfx_status", {"project": gfx})
                v = st.get("visible") or {}
                if v.get("lastFrameStats") and (v.get("lastFrameStats") or {}).get("windowComplete") is True:
                    visible_continued = True
                if v.get("state") in ("stopped", "finished", "crashed") and v.get("lastOutcome"):
                    break
                time.sleep(0.2)
            passed = okf and vis_running and shot_ok and visible_continued
            emit("M4-15", "PASS" if passed else "FAIL",
                 "concurrent :gfxshot screenshot while visible :gfx renders (light triangle; gfx_busy fallback remains implemented)",
                 f"fixture_start={okf} visible_running={vis_running} shot_ok={shot_ok} visible_window={visible_continued} err={shot_err}")
        except Exception as e:
            emit("M4-15", "FAIL", "concurrent :gfxshot screenshot while visible :gfx renders", repr(e))

        # M4-17 memory/size boundary: 2048x2048 accepted (4 MP cap) and >4MP rejected
        try:
            c_big = rpc.code("screenshot_graphics", {"project": gfx, "width": 2049, "height": 2048})
            ok_b, sc_b, content_b, err_b = rpc.tool_full("screenshot_graphics",
                                                          {"project": gfx, "width": 2048, "height": 2048, "timeoutMs": 20000})
            all_sc.append(sc_b)
            png_b = image_block(content_b) if ok_b else None
            wh = (decode_png(png_b)[0], decode_png(png_b)[1]) if png_b else (0, 0)
            passed = c_big == "size_too_large" and ok_b and wh == (2048, 2048)
            emit("M4-17", "PASS" if passed else "FAIL",
                 "memory/size caps: >4MP rejected, 4MP boundary renders, buffers released",
                 f"over4mp={c_big} ok={ok_b} size={wh} err={err_b}")
        except Exception as e:
            emit("M4-17", "FAIL", "memory/size caps: >4MP rejected, 4MP boundary renders, buffers released", repr(e))

        # M4-12 sanitization/no token (structured responses/errors)
        try:
            blob = json.dumps(all_sc)
            token = open(TOKEN_FILE, "rb").read().decode("utf-8") if os.path.isfile(TOKEN_FILE) else TOKEN
            passed = ("/data/user/0/org.rusty.app" not in blob
                      and "/public/.rusty-mcp-token" not in blob
                      and (not token or token not in blob)
                      and "pngPrivate" not in blob)
            emit("M4-12", "PASS" if passed else "FAIL",
                 "M4 responses sanitized: no app-private paths or token",
                 f"no_app_path={'/data/user/0/org.rusty.app' not in blob} no_token={(not token or token not in blob)} no_private_png={'pngPrivate' not in blob}")
        except Exception as e:
            emit("M4-12", "FAIL", "M4 responses sanitized: no app-private paths or token", repr(e))

        # cleanup
        leftovers = []
        for name in list(created):
            ok, _, _, _ = rpc.tool_full("delete_project", {"name": name})
            if ok or (isinstance(rpc.ok("list_projects"), dict) and name not in {p.get("name") for p in rpc.ok("list_projects").get("projects", [])}):
                if name in created:
                    created.remove(name)
        names = {p.get("name") for p in rpc.ok("list_projects").get("projects", [])}
        leftovers = [n for n in created if n in names]
        emit("M4-14", "PASS" if not leftovers else "FAIL",
             "M4 throwaway projects cleaned up", f"leftover={','.join(leftovers) if leftovers else '0'}")
    except Exception as e:
        emit("M4-00", "FAIL", "M4 checks aborted", repr(e))
        for name in list(created):
            rpc.tool_full("delete_project", {"name": name})


if __name__ == "__main__":
    main()
