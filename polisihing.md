# polishing.md: the road to Rusty 1.0.0

Baseline: `main` at `f5e9779` (latest pre-release `v0.3.30-ui`).
Order: **app polish (A to D), then repo polish (E), then release (F).**
Findings come from reading the code and unpacking the release APK. Nothing was run on a phone.

Priority: **P0** blocks 1.0.0, **P1** should ship in 1.0.0, **P2** only if cheap.

## Working rules
- One item per commit. Add or update a test for every behavior change.
- After each phase: green CI, a pre-release, then wait for the owner's phone test.
- Tick an item only after that test passes.
- Keep `targetSdk 28`, the SDK API, and existing user projects working.
- Keep the branch `archive/standard-winit`. No standard-winit work here.
- No new features beyond this file without owner approval.

UI reference for phases B and C: `docs/design_ref/design.md` (mockups in the same folder).
Items marked NEW there need owner approval.

## A. Data safety and release blockers
> Note: owner rejected auto-save; A1/A2 were accepted on `v0.3.32-ui` as in-memory unsaved buffers with Run disabled while dirty.
> Phase B was accepted on `v0.3.33-ui`.

- [x] **P0 Unsaved edits are lost on leaving the editor.** `BackHandler` calls `leaveProject()`
  (`EditorScreen.kt`), which clears `EditorBufferStore` without saving. Auto-save on leave,
  on tab switch and on `ON_STOP`. Show an error and stay if saving fails.
  Keep the existing handling of files changed or removed on disk (never overwrite blindly).
- [x] **P0 Run builds the old file.** `startRun()` does not save. Save before Run
  (and before MCP-independent manual build actions); abort Run if the save fails.
- [x] **P0 Developer tools are visible in release.** `MainActivity.kt` passes
  `showDeveloperTools = true`. Use `BuildConfig.DEBUG`. Remove "Phase 2.5 validation"
  wording from user messages (`ProjectRunnerController.kt`).
- [x] **P0 Release workflow marks tag builds as pre-release.** In `release.yml`, a tag push
  sets `PRE=true`. Make it pre-release only for `-rc`, `-beta`, `-alpha`, `-ui` tags.
- [x] **P1 Backup rules.** `allowBackup="true"` with no exclusions. Exclude the toolchain,
  build caches and `filesDir/rusty/mcp/token`, or disable backup.

## B. UI and UX
- [x] **P1 First run.** One clear setup screen: storage permission, toolchain size (~470 MB
  download), free space, warm-up progress, and what to do if it fails.
- [x] **P1 Errors say what to do next.** Toolchain missing, no storage access, build failed,
  program crashed: each gets one plain sentence and one action button.
- [x] **P1 Consistency pass** on top bars, buttons, spacing, dialogs and empty states, using
  `RustyComponents.kt`. Move stray hex colors into `RustyTheme.kt`.
- [x] **P1 Small screens and large font scale.** Check every screen at font scale 1.3 and in
  landscape. No truncated status text.
- [x] **P2 Accessibility.** 48 dp touch targets; descriptions on icon-only controls.
- [x] **P2** Move user-facing strings to `strings.xml` (there are no `stringResource` calls).

## C. Quality of life
> Phase C was accepted on `v0.3.34-ui`.

- [x] **P1 Find and replace** in the editor, plus go to line.
- [x] **P1 Tap a build error** to open the file at that line and column (verify and complete
  what already exists for diagnostics).
- [x] **P1 AI-ready projects.** Ship `docs/rusty-guide.md` in the app, add an `AGENTS.md`
  pointing to it in new projects, and expose it to MCP clients (tool or resource).
  Today the MCP `instructions` field is a single sentence.
- [x] **P1** Add the 3D template to MCP `create_project` (the UI has it, the enum does not).
- [x] **P2** Duplicate project; export a project as zip.
- [x] **P2** Warn before the toolchain download on a metered network.
  (Resume and free-space checks already exist.)

## D. Performance
Measure before and after on the owner's phone. Record the numbers in the PR.

APK baseline (`v0.3.30-ui`): **26.2 MB**; DEX 19.5 MB (stored uncompressed);
native libraries 14.0 MB unpacked.

- [ ] **P1 Enable R8** (`isMinifyEnabled = true`, `isShrinkResources = true`). Add keep rules
  for JNI, Termux, and anything loaded by name. Test export, MCP and terminal on the
  release build, not only debug.
- [ ] **P1 Demo libraries ship in release:** `libgfx_triangle.so` (5.3 MB),
  `libgfx_clear.so` (4.8 MB), `libgfx_probe`, `libspin`, `libhello`.
  `libgfx_triangle` is used by the MCP benchmark and as a `GraphicsActivity` fallback, and
  `libhello` by `ExecutionController`. Check each use and test, then remove from release
  or strip them.
- [ ] **P1 Polling.** The editor polls the open file every 400 ms and rebuilds the file tree
  every 600 ms; Home lists projects every 500 ms. Use one watcher, only rescan when
  something changed, and stop while not visible.
- [ ] **P1 Large files.** Each edit re-highlights the whole file
  (`RustSyntaxHighlight`), and the gutter is rebuilt from all lines. Test with a
  2,000-line file first; if typing lags, highlight and number incrementally.
- [ ] **P2** Cold start and editor open time: measure, then fix only what is slow.

## E. Repository polish
- [ ] **P0 Check `NOTICE` licensing.** It calls Termux `terminal-view`/`terminal-emulator`
  GPLv3. Upstream `termux-app/LICENSE.md` lists them as Apache-2.0 exceptions. Verify for
  v0.118.3, correct the notice, and include the license text. If they really are GPL,
  stop and ask the owner before releasing.
- [ ] **P1 README** still says "Status: MVP". Rewrite: what Rusty is, screenshots, install,
  requirements, quick start, limits, security note, link to the guide.
- [ ] **P1** Add `CHANGELOG.md`, `SECURITY.md`, `CONTRIBUTING.md`.
- [ ] **P1** Move old plans, specs and `device-test-*` files under `docs/archive/`.
  Fix links. Update or archive `PRD.md`, `ROADMAP.md`, `workflow.md`, `mcp.md`.
- [ ] **P1** Add `cargo fmt --check`, `cargo clippy` and Android lint to CI.
- [ ] **P2** Split very large files when touched anyway: `EditorScreen.kt` (2,000+ lines),
  `GraphicsViewport.kt` (1,200+). No behavior changes in the same commit.
- [ ] **P2 Branch cleanup:** list merged branches among the remote branches and ask the
  owner before deleting any.

## F. Release 1.0.0
- [ ] Remove the debug onboarding APK step from `release.yml`, or document why it stays.
- [ ] Release notes come from `CHANGELOG.md`, not the fixed one-line text.
- [ ] Publish `v1.0.0-rc.1` as a pre-release.
- [ ] Owner tests on the phone:
  - [ ] update over `v0.3.30-ui` keeps projects and toolchain;
  - [ ] clean install: setup, toolchain download, warm-up;
  - [ ] terminal project: run, stdin, stop;
  - [ ] graphics: triangle and 3D templates, touch, audio, saves;
  - [ ] APK export for terminal and graphics;
  - [ ] MCP: create, edit, build;
  - [ ] edit without saving, press Back, reopen: nothing lost.
- [ ] Fix all blockers, then ask the owner for approval.
- [ ] After approval only: tag `v1.0.0` (versionCode 10000), check that it is **not** marked
  pre-release, and verify the signature and `SHA256SUMS`.

## Not in 1.0.0
Google Play, other ABIs, new SDK APIs, light theme, translations, standard-winit support.
