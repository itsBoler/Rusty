# Device test script — v0.2.11

**Build:** release-signed `rusty-v0.2.11-arm64.apk` (in-place over v0.2.10).
**Device:** Xiaomi 220333QAG, Android 12 (API 31), arm64-v8a. **All steps are
release-build compatible.** Record PASS / FAIL / PENDING / NOT TESTED in
`docs/device-test-matrix.md`; performance numbers go into `docs/device-test-matrix.md` and
PRD §12.

**Execution status (2026-12-20):** §0–§2 were run on the device and all PASS (2.5 optional;
all as reported by the tester). **§3 is PENDING** (benchmark on hold, not cancelled) and is
kept as the plan to run later; only 3.6 passed, **within target, value not recorded**.

---

## 0. Update

1. Install v0.2.11 over v0.2.10 (in place; toolchain kept).
2. Diagnostics: no new Slow builds entry; **cache kept / warm-up not needed** (cache reused).

## 1. New features

### 1.1 Sizes off the UI thread
- Open **Settings** and **Diagnostics**: sizes/key briefly show **“calculating…”**, then the
  values; the screen stays responsive (no freeze on a ~400 MB cache). PASS/FAIL.

### 1.2 Recent Projects (+ rename/delete)
1. Create/open three projects A, B, C in that order; return home → **Recent** shows C, B, A.
2. **Rename** B on home → Recent shows the new name (same position).
3. **Delete** A (confirm) → A is gone from the list and Recent.
4. Kill/relaunch the app → Recent is still persisted. PASS/FAIL.

### 1.3 Import project (copy, never in place)
Prepare on the phone a small Cargo folder `term_demo/` with `Cargo.toml` + `src/main.rs`
(prints hello), plus a `target/`, `.git/` and `.cargo/config.toml` inside it.

1. Home → **Import project** → pick `term_demo` → keep/confirm the name → **Import**.
   - Dialog says it imports a **copy**; edits in Rusty must not change `term_demo/`.
   - Notice shows imported; `.cargo/` is reported as ignored (warning).
   - The imported project runs (terminal, prints hello); `target/`, `.git/`, `.cargo/` are
     not in the copy; `src/lib.rs` wrapper exists.
2. **Graphics detection:** import a small Rusty graphics project (Cargo.toml has
   `rusty = { path = ..., features = ["wgpu"] }`). It is classified **graphics** and runs in
   the `:wgpu`/`:gfx` viewport. A terminal manifest is classified **terminal**.
3. **Rejections** (the dialog stays open with an error):
   - folder without `src/main.rs`;
   - a workspace root (`[workspace]`, no `[package]`);
   - a manifest with `foo = { path = "../foo" }`;
   - importing again with an existing project name (choose another name).
4. Original folder is unchanged after editing the copy. PASS/FAIL per item.

### 1.4 CPU/RAM stats in Settings
- Open **Settings**: shows **App memory (main, PSS)**, **App memory (:gfx, PSS)** (or “not
  running”), **System memory** (free/total + low flag), **Main-process CPU** (100% = one
  core). Values update every ~2 s while the screen is open; leaving Settings stops sampling.
- Run a graphics program, then check Settings again: `:gfx` shows a number if the process is
  still around, otherwise “not running” (both are valid). PASS/FAIL.

### 1.5 onTrimMemory (memo/log trim only)
- Put the app in the background / run the phone's memory cleaner; return to the app: it
  stays responsive; any pending warm-up is **not** cancelled; the build cache size in
  Settings is unchanged; no crash.
- Note: the trim itself is not directly visible (Diagnostics shows no new crash). PASS/FAIL.

## 2. 3.2 plan — long-session / low-memory recovery

### 2.1 Background build/warm-up survival
- Clear build cache → the warm-up starts (notification “Rusty” appears) → switch apps for
  >5 minutes → return: the warm-up finished, Diagnostics shows a warm-up record, no crash.
- PASS/FAIL.

### 2.2 Killed-build recovery
- Start a build (e.g., a new graphics project right after Clear cache) → swipe the app away
  / force-stop mid-build → relaunch → run the project again.
- Expect: the build succeeds (the cache is safe; a warm-up marker is only written after
  success). Diagnostics → Last exits shows the old process as **killed in background**, not
  a crash. PASS/FAIL.

### 2.3 Killed-`:gfx` recovery
- Run a graphics program → background the app → trigger memory pressure / phone cleaner so
  `:gfx` is killed → return.
- Expect: editor stays open with a **“killed in background (…)”** outcome; **Run again**
  works. PASS/FAIL.

### 2.4 Long session
- ~20 alternating build+run cycles (terminal and graphics) plus graphics Stop/Restart;
  watch for slowdowns, ANRs, or memory growth; the warm-up must not retrigger; Diagnostics
  history stays sane. PASS/FAIL.

### 2.5 Low storage (optional)
- Bring free space near 2.5 GB → Settings shows the low-storage warning; a build still
  works or fails with a clear message. PASS/FAIL.

## 3. Performance measurements (3 runs each; median)

Targets are the **single-device baselines** in PRD §8 (Xiaomi 220333QAG, Android 12), not
general claims. **The 150 MB PSS target covers the main process only**; `:gfx` PSS is
reported separately; cargo/rustc child processes are not included.

| Metric | Run 1 | Run 2 | Run 3 | Median | Target | PASS? |
|---|---|---|---|---|---|---|
| Cold start (tap → home usable), stopwatch | | | | | < 2.0 s | |
| Warm-up cold (Clear cache → auto warm-up), Diagnostics Last warm-up `wall` | | | | | < 120 s | |
| First graphics build from cleared cache (status compile/launch ms) | | | | | < 120 s | |
| Warm project build (deps cached; edit + Save & Run), status compile ms | | | | | < 5 s | |
| Warm-up warm (Retry warm-up, warm cache), Last warm-up `wall` | | | | | < 2 s | |
| Main-process PSS, idle on home (Settings, MB) — 3 samples | | | | | < 150 MB | |
| Main-process CPU, idle home/Settings (%, median of samples) | | | | | < 5% | |
| `:gfx`-process PSS when present (Settings, MB) — reported separately | | | | | no target yet | |

Procedure notes:
- **Cold start:** swipe the app away; start a stopwatch on the launcher tap and stop when the
  project list is usable. Repeat 3 times (swipe away between runs).
- **Warm-up cold:** Settings → Clear build cache (confirm) → wait until “Preparing graphics…”
  finishes → Diagnostics → Last warm-up `wall`. Repeat 3 times (Clear each time).
- **First graphics build from cleared cache:** immediately after Clear, open a graphics
  project and Save & Run; the warm-up runs and the build waits; read the compile/launch ms.
- **Warm project build:** with a warm cache, change one character in `main.rs` and Save &
  Run; read the compile ms from the status. 3 runs.
- **Warm-up warm:** Diagnostics → Retry warm-up → Last warm-up `wall`. 3 runs.
- **PSS/CPU:** open Settings, wait ~10 s for two samples, read the values; the 150 MB target
  is the **main process**, `:gfx` is reported separately (no target yet).
- Record the medians in PRD §12 and the PASS/FAIL rows in `docs/device-test-matrix.md`.
