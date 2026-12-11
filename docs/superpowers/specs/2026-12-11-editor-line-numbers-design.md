# Editor line-number gutter — design

**Date:** 2026-12-11
**Status:** proposed (awaiting approval)
**Size:** small change (one screen + a small pure helper)

## Intent / why

PRD §4.1 lists **line numbers** as an initial editor requirement. Today the editor
shows a cursor **Ln/Col** readout instead of a real gutter. This adds a proper
line-number gutter beside the code.

## Goals

- A reading-order column of numbers (`1…N`) down the left of the editor, one
  number per code row.
- The gutter and the code stay **aligned at all times** (no drift), and the gutter
  scrolls **with** the code.
- Preserve everything the editor does today: Rust **syntax highlighting**,
  **auto-indent**, cursor **Ln/Col**, and the **completion bar**.
- Long lines scroll **sideways** instead of soft-wrapping (chosen approach A), so
  one logical line is always exactly one row and the gutter cannot drift.

## Non-goals

- Line wrapping / soft-wrap toggle. Brace folding, minimap, indent guides, current
  line highlight, per-line gutter interaction (tap-to-select-line). Any of these is
  a later change.

## Anti-goals (this is a failure even if it "works")

- A gutter that drifts out of alignment on any line.
- Regressing syntax highlighting, auto-indent, Ln/Col, or the completion bar.
- A cursor that can be typed out of view with no automatic horizontal follow.

## Constraints / what we found

- Compose BOM `2024.09.03` → Foundation/UI **1.7.x**. `BasicTextField` is the only
  text field with `onTextLayout`/`visualTransformation` we rely on.
- The **value-based** `BasicTextField(value, onValueChange, visualTransformation=…)`
  is required for the current syntax highlighting (a `VisualTransformation`). The newer
  state-based overload (`TextFieldState`) exposes a hoistable `scrollState` but does
  **not** take a `VisualTransformation`, so migrating would mean rebuilding
  highlighting as a decorator — out of scope.
- The value-based overload has **no hoistable scroll state**, so we cannot read the
  field's internal vertical scroll to move a separate gutter.
- `BasicTextField` has **no "soft wrap off" flag**. Wrapping stops only when the field
  is measured with unbounded width (i.e. wrapped in `horizontalScroll`).
- Building/testing is CI-only (no local Android SDK/Gradle); visual alignment is
  confirmed on the user's physical ARM64 device.

## Approaches considered

- **A — one shared vertical scroll container (chosen).** Put the gutter and the code
  field inside the same `Modifier.verticalScroll` container, and give the field
  unbounded width via `horizontalScroll`. Vertical alignment is then *structural*
  (there is only one scroll), and one logical line is one row (no wrap → no drift).
  Trade-off accepted: long lines need a horizontal swipe.
- **B — gutter from `onTextLayout` line tops.** Place numbers with `offset(y = …)`
  from `getLineTop()`. Guarantees alignment with wrapping but needs visual-line→logical
  -line mapping and is fiddly; rejected because A gives structural alignment for less code.
- **C — two text fields with scroll-state sync (`LaunchedEffect{scrollTo}`).** Works but
  jittery and style-fragile; rejected.

## Decision

**Approach A.**

## Design (what gets built)

In `EditorScreen`:

- Replace the decorated `OutlinedTextField` with a `BasicTextField` (value-based,
  keeping `value`/`onValueChange`/`visualTransformation`) so we control layout, and
  wrap it to look like a field (border/background via a surrounding `Surface`/box, or
  a simple `decorator`).
- Layout:
  ```
  Box(Modifier.weight(...).verticalScroll(vScroll)) {   // single vertical scroll
      Row {
          GutterColumn(lineCount)                        // Text per line, right-aligned
          VerticalDivider()
          Box(Modifier.horizontalScroll(hScroll)) {      // unbounded width → no wrap
              BasicTextField(... same monospace textStyle, visualTransformation ...)
          }
      }
  }
  ```
  The parent `verticalScroll` gives the field unbounded height, so the field does not
  scroll internally and both children live in one scroll — alignment is automatic.
- **Gutter width** sized to the digit count of the line count (e.g. `2`–`4` digits),
  right-aligned monospace with the **same line height** as the code.
- **Horizontal cursor follow:** `onTextLayout` gives the cursor rect; a
  `LaunchedEffect(selection, layout)` scrolls `hScroll` so the cursor stays visible
  while typing near the right edge.
- New pure helper in `EditorLogic`: `lineNumbers(text): IntRange` (or `List<Int>`),
  unit-tested. Everything else (`autoIndent`, `insert`, `position`, `SNIPPETS`) is
  unchanged.

## Left to the builder

- Exact colors/paddings/border styling and the field's focus appearance.
- Whether `lineCount` comes from `text.count { it == '\n' } + 1` or from `onTextLayout`.
- Precise horizontal-follow threshold and animation.

## Verification

- **Unit:** `EditorLogic.lineNumbers` cases (empty text → 1 line; trailing newline;
  multi-line). CI: `testDebugUnitTest` + the emulator suite must stay green.
- **On device (user):** numbers appear and stay aligned while typing/scrolling; long
  lines scroll sideways; the cursor stays visible while typing at the right edge;
  syntax highlighting, auto-indent, Ln/Col, and the completion bar still work.
