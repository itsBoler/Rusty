# Rusty Visual Update — Audit, Direction and Verification (2026-12-25)

## 1. Direction

**Rusty Workbench**: one consistent, modern dark workbench across every screen —
graphite surfaces (`#0F1114` / `#171A1F` / `#1E232A`), warm rust accent (`#E58A5E`),
mint/amber semantic accents, consistent 8/12/16dp cards/rounded shapes, clear type
hierarchy, monospace for code/logs, consistent `← Back` headers, AI chip slot, cards for
settings/diagnostics/status, and an updated dark GraphicsActivity control bar.

All existing features, labels/tags used by M1–M6 device/emulator tests, Save/Run separation,
AI-active indicator, and security defaults are preserved.

## 2. Flicker root-cause audit (before)

1. **Editor watcher did full IO every 500 ms** — two `withContext(Dispatchers.IO)` hops,
   `listFiles()` and full `readText()` every poll even when nothing changed; external
   reloads recreated `TextFieldValue` and could trigger animated caret scroll.
2. **Variable inline rows moved the editor viewport** — the reload/discard notice row,
   `● unsaved changes` marker, per-keystroke completion row, and `stdin` row were inserted
   dynamically in the same Column as the editor (which has `weight`), resizing/jumping the
   editor while AI wrote files or state changed.
3. **Animated caret follow** (`animateScrollTo`) was keyed on `textLayout`, so external
   reloads (text layout change) could re-run scroll animation and jump the viewport.
4. **AI chip reflowed headers** — chip appeared/disappeared/changed tool label with
   variable width inside header Rows (shifting Settings/Diagnostics on Home), and a 1 s
   `now` timer + session-touch emissions recomposed the indicator even while idle.
5. **Parent-level heavy/state work** — ProjectsScreen refresh did `list()` + `recent()` on
   the main thread every 500 ms; MainActivity enumerated projects on root recomposition;
   Settings' 2 s resource `produceState` sat at screen root (recomposed the whole screen);
   Diagnostics collected the warm-up log at root.
6. **Visual inconsistency** — default Material light/purple theme, no custom typography or
   shapes, dense one-line monospace info rows, unstyled native GraphicsActivity controls.

## 3. Fixes

- **`EditorDiskWatcher`**: nanosecond `mtime + size` stamps; one IO poll per 400 ms;
  full file read/list only when a stamp changes; steady-state polls return null and write
  no Compose state. Unit test counts 1 listing + 1 read for 51 polls (old path: 51 + 51).
- **Stable editor layout**: notice/restore is a non-layout-shifting overlay card; dirty
  marker lives in a fixed-height status row; completions and snippets are two fixed-height
  horizontal strips (merged completion/snippet bar no longer inserts rows); output panel
  includes status/stdin; portrait/landscape adaptive two-pane/compact layout with log
  overlay when keyboard/compact height is active.
- **Caret/scroll stability**: external disk reloads never request caret-follow scrolling;
  user edits use non-animated `scrollTo` only when the layout matches the current text;
  selection is clamped and preserved; syntax highlighting caches the last text.
- **AI indicator**: fixed 156dp reserved slot on every screen; state is only written when
  the active boolean changes (poll checks session bool, no idle timer recomposition);
  SideEffect probe synced only when indicator recomposes.
- **Isolation/off-main-thread**: ProjectsScreen polling/actions on IO, LazyColumn list,
  isolated Toolchain/WarmUp cards; MainActivity remembers project lookup and shows the AI
  notice as an overlay (no content reflow); Settings resource sampling isolated in its own
  card; Diagnostics warm-up status card isolated.
- **Unified visual system**: `RustyTheme` (dark graphite + rust palette, type scale,
  shapes), `RustyComponents` (top bar, cards, section titles, info rows, badges, empty
  states), redesigned Home/Editor/Settings/Diagnostics/MCP status/Validation, styled
  GraphicsActivity, updated native window/launcher colors and syntax palette.

## 4. Before / after measurements

| Metric | Before | After |
|---|---|---|
| Idle editor watcher over 50 polls (10 s at 500 ms) | 50 `listFiles` + 50 full file `readText` + 100 IO dispatch hops (plus initial) | **0** listings, **0** reads, 50 stat-only IO polls (unit: `EditorDiskWatcherTest`; 1 list + 1 read total including first poll) |
| File edit detected with watcher | full read each poll | 1 read per real stamp change (unit-asserted: 2 reads after 1 edit) |
| Editor viewport geometry during AI reload / dirty marker / other-file edit | dynamic notice/completion/dirty rows could shrink viewport by ~20–64 dp | **0 px** change asserted (`UiPolishTest` asserts editor viewport bounds) |
| Home "Settings" button position when AI chip appears/tool changes | shifted by chip width (variable) | **0 px** change asserted (`UiPolishTest`) |
| AI indicator idle work | 1 `now` state write/second + recompositions on every session touch/tool call | **0** state writes while inactive; state only flips on active boundary; tool label updates only on call start/finish |
| Projects refresh | main-thread `list()` + `recent()` every 500 ms | IO-dispatched poll every 500 ms; state writes only on change |
| Settings resource sampling | whole screen recomposed every 2 s | isolated `ResourceStatsCard` recomposition only |
| MainActivity project lookup | `list()` on root recomposition | remembered by screen/editing name |
| Theme | default Material light/purple, no shapes/type scale | custom dark Rusty Workbench theme (graphite/rust/mint/amber), consistent cards/headers/type/shapes |
| Editor syntax transform | re-highlighted on each recomposition | cached by text |

(Device visual confirmation and additional frame-level observation are part of the manual
checklist; no device PASS is claimed until user reports results.)

## 5. Manual checklist — `scripts/mcp-test/manual-visual.sh` (UI taps + observation only)

State-driven, no fixed timers, token-protected, never prints token; creates a throwaway
project and cleans it up. Rows:
- `VIS-M1`: while the editor is open on the throwaway project, the script edits the open
  file repeatedly (write/patch/create/rename) and shows the AI-active chip; user watches
  and confirms no editor flash/jump/cursor/scroll loss and no navigation shift.
- `VIS-M2`: user taps Back → Settings → Diagnostics → Back Home; observes one consistent
  modern theme, readable cards/spacing/typography/empty/loading/error states.
- `VIS-M3`: user opens the project, taps the editor (keyboard), rotates landscape/portrait
  (and optional system large-font scale); observes editor/controls/logs usable, no clipping
  or overlap, Save/Run still separate, logs accessible.
- `VIS-CLEANUP`: throwaway project deleted; cleanup gone.

## 6. Emulator/unit verification

- `EditorDiskWatcherTest` (unit): steady-state zero content reads/listings, change detection.
- `UiPolishTest` (instrumented): AI chip fixed slot keeps Home actions static; AI edits
  keep editor bounds identical across reload/dirty/other-file changes.
- Existing M1–M6 unit, emulator and device test kit checks unchanged; all must stay green.
