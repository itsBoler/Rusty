# Device test checklist — MCP Phase M3b

**Status (2026-12-24): M3b APPROVED on `v0.3.6-m3b2`** — cumulative `run.sh m3b`
`PASS=86 FAIL=0 BLOCKED=0 NOT_TESTED=0`
(`mcp-report-m3b-0.3.6-m3b2-arm64-v8a-20261223-192455.md`); manual pass all rows PASS
incl. M3a-M1..M4, `cleanup=gone` (`mcp-manual-m3a-20261223-192535.md`). `v0.3.6-m3b` and
`v0.3.6-m3b1` were not approved; `v0.3.6-m3b2` is the approved M3b build. **M3 is
complete; no M4 work.**
**Patch `v0.3.6-m3b2`:** refreshes the persisted warm-up project manifest to the active
toolchain SDK path (fixes M3a-15 after a toolchain import/reinstall), rejects missing
`line`/`column` in `complete`/`goto_definition` as `invalid_argument`, and makes analyzer
tools prefer the installed toolchain that actually ships rust-analyzer.
**Patch `v0.3.6-m3b1`:** adds release-visible **Import toolchain** in Settings (pick a
downloaded .zip; no network; manifest/layout verified) for users who already have the
bundle, exposes the developer/validation UI in release builds, fixes the resumable
toolchain download cache (keyed by bundle SHA; HTTP 416 now restarts cleanly; failed
checksum deletes the bad cache) and makes Reinstall keep the working toolchain until the
new bundle is verified.
M3b adds the three rust-analyzer tools: `get_diagnostics`, `complete`,
`goto_definition`, plus a managed headless rust-analyzer child process (LSP over stdio,
lazy per project, idle-stopped, bounded timeouts/output, sanitized results). M4 is not
started.

**Baseline:** M1 APPROVED on `v0.3.1-m1`; M2a APPROVED on `v0.3.2-m2a`; M2b APPROVED on
`v0.3.4-m2b2`; **M3a APPROVED on `v0.3.5-m3a1`**.

**Build:** release-signed `rusty-v0.3.6-m3b2-arm64.apk` (prerelease patch).
**Device:** Xiaomi 220333QAG, Android 12 (API 31), arm64-v8a.
**Client environment:** OpenCode 2.5.1 in Acode Alpine.

## 0. Install + required toolchain reinstall

1. Install the M3b APK in place over `v0.3.5-m3a1` (same release key; tokens/config kept).
2. **Install the M3b toolchain once** so it includes `rust-analyzer` + `rust-src`, either:
   - **Import (no network):** Rusty → **Settings → Import toolchain** → pick the
     `rusty-toolchain-aarch64-1.100.1.zip` bundle you already downloaded (from the M3b
     release assets); it installs from the file directly, or
   - **Reinstall (network):** Rusty → **Settings → Reinstall toolchain** → confirm
     **Reinstall** (~490 MB download; the working toolchain is kept until the new bundle
     verifies, and stale partial downloads/HTTP 416 are handled).
   Build cache is kept (the wrapper fingerprint changes once, so the first graphics
   check may re-warm the cache). If a button is disabled, a `Preparing graphics…` warm-up
   is still running — wait for it to finish first. `run.sh m3b` aborts immediately with a
   clear BLOCKED message if the analyzer is still missing, so you do not wait through the
   10-minute timer first.
3. `get_toolchain_info` must show `rustAnalyzerPresent: true` and `rustSrcPresent: true`.
   If not, analyzer tools return clear `analyzer_unavailable` instead of crashing.
4. Keep **AI access (MCP)** enabled; token files remain from M1/M2/M3a.

## 1. Cumulative script checks — `scripts/mcp-test/run.sh m3b`

```sh
sh scripts/mcp-test/write-opencode-config.sh --check
. ~/.rusty-mcp.env
sh scripts/mcp-test/run.sh m3b
```

Cumulative: all M1 checks (including the 10-minute timer/screen-off prompt), M2a checks,
M2b test-mode checks, M3a build/run/diagnostics checks, and the new M3b analyzer checks
(`M3b-01..M3b-12`, `M3b-CLEANUP`, token self-checks). It writes
`mcp-report-m3b-<version>-<abi>-<timestamp>.md`.

**MCP test-mode TAPs (same as before):** enable `MCP test mode` when prompted; disable;
enable again; then `Disable AI access (MCP)` → `Enable AI access (MCP)` for the service
restart auto-off check. The screen-off 10-minute timer asks for screen OFF then `y`.

## 2. Carried manual UI rows — `scripts/mcp-test/manual-m3a.sh`

M3b itself is backend/headless-only; the human-only UI/conflict/notice rows are carried
and should be re-run on the M3b APK in the same session:

```sh
sh scripts/mcp-test/manual-m3a.sh
```

Taps are the same as M3a-M1..M4: turn ON test mode → stay on screen (M3a-M1) → open the
`mcp_test_conflict_<ts>` project, tap RUN once, confirm notice (M3a-M2) → screen OFF/ON
during warm-up (M3a-M3) → Home → Diagnostics values (M3a-M4) → turn OFF test mode.
Pass criteria: all rows PASS and `cleanup=gone`.

## 3. M3b pass criteria

- `run.sh m3b`: all cumulative M1/M2a/M2b/M3a rows + `M3b-01..12` PASS; `PASS=... FAIL=0
  BLOCKED=0 NOT_TESTED=0`; token redaction rows PASS.
- Manual: `manual-m3a.sh` M3a-M1..M4 PASS, `cleanup=gone`; no token in reports.
- Analyzer acceptance: deliberate type error returns correct `src/main.rs:line:column`
  (E0308); `complete` returns the local symbol (`value`) and honors limits;
  `goto_definition` resolves the helper definition to `src/main.rs:1:4`; analyzer calls
  leave `/test/ui` state unchanged; responses contain no app-private paths/token.
- Stop after M3b device verification; **no M4 work until M3b is approved**.
