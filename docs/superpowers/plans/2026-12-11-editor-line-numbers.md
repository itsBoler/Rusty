# Editor Line-Number Gutter Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a real line-number gutter down the left of the editor that stays aligned with the code and scrolls with it.

**Architecture:** Put the gutter and the code field inside one shared `Modifier.verticalScroll` container so vertical alignment is structural (there is only one scroll). Give the `BasicTextField` unbounded width via `horizontalScroll` so it never soft-wraps and one logical line is always one row. Keep the value-based `BasicTextField` so the existing `VisualTransformation` syntax highlighting is preserved. Add a horizontal auto-follow so the cursor cannot be typed off the right edge.

**Tech Stack:** Kotlin, Jetpack Compose (BOM `2024.09.03`, Foundation/UI 1.7.x), Material3, JUnit4.

**Spec:** `docs/superpowers/specs/2026-12-11-editor-line-numbers-design.md`

## Global Constraints

- Compose BOM `2024.09.03` (Foundation/UI 1.7.x); do not add new dependencies.
- Keep the **value-based** `BasicTextField(value, onValueChange, visualTransformation=…)`; it is required for syntax highlighting. Do not migrate to `TextFieldState`.
- Preserve editor behavior: syntax highlighting, auto-indent (`EditorLogic.autoIndent`), cursor Ln/Col (`EditorLogic.position`), completion bar (`EditorLogic.SNIPPETS`).
- One logical line must map to exactly one visual row (soft wrap must be off).
- All logic that can be pure lives in `EditorLogic` (unit-tested); UI is validated by the CI build + emulator suite and on the user's physical ARM64 device.
- Commits are small and per-task.
- **No local Android SDK/Gradle on this machine** (host is static musl). Kotlin/Ui cannot be built or unit-run locally. Automated verification runs in **CI** (`testDebugUnitTest` + emulator suite + ARM64 release). Pure Kotlin logic may be *pre-checked* with a throwaway Python equivalence, but CI is the authority.

## Review Focus

Inputs/conditions the spec implies that no task's unit test fully covers — check each on device:

1. **Empty document** (`""`): the gutter must show `1` and the editor must be usable.
2. **Trailing newline** (`"a\n"`): the gutter must show a number for the blank last line (`2`).
3. **Document with many lines**: the gutter column must widen for extra digits and never clip a number.
4. **Line long enough to exceed the screen**: it must not wrap; it must scroll sideways while the number stays aligned.
5. **Cursor typed at the right edge of a long line**: the view must scroll to keep the cursor visible.

Each is pinned to a test or a device check in the owning task below.

---

### Task 1: Pure line-count helper

**Files:**
- Modify: `app/src/main/java/org/rusty/app/projects/EditorLogic.kt`
- Test: `app/src/test/java/org/rusty/app/projects/EditorLogicTest.kt`

**Interfaces:**
- Consumes: nothing new.
- Produces: `EditorLogic.lineCount(text: String): Int` — 1-based number of lines; `count('\n') + 1`, so empty text is `1` and text ending in `\n` counts the blank final line.

- [ ] **Step 1: Write the failing tests**

Add to `EditorLogicTest.kt`:

```kotlin
@Test
fun lineCountMatchesNewlines() {
    assertEquals(1, EditorLogic.lineCount(""))
    assertEquals(1, EditorLogic.lineCount("fn main() {}"))
    assertEquals(2, EditorLogic.lineCount("a\nb"))
    assertEquals(2, EditorLogic.lineCount("a\n"))
    assertEquals(3, EditorLogic.lineCount("a\nb\n"))
}
```

- [ ] **Step 2: Pre-check the logic (throwaway) and commit the failing test**

There is no local Kotlin runner. Confirm the expected values with a throwaway Python equivalence (`len(s.split('\n'))`), then push so CI runs the real test:

```bash
python3 -c "print(len(''.split(chr(10))), len('a'+chr(10)+'b'), len('a'+chr(10)))"   # 1 2 2
git add app/src/test/java/org/rusty/app/projects/EditorLogicTest.kt
git commit -m "test(editor): lineCount (failing)"
git push
gh run watch "$(gh run list --limit 1 --json databaseId --jq '.[0].databaseId')" --exit-status
```
Expected: the `Unit + Android Emulator Tests` job **fails to compile** (`lineCount` unresolved).

- [ ] **Step 3: Implement `lineCount`**

In `EditorLogic`, add next to `position`:

```kotlin
/** 1-based number of lines in [source]; a trailing newline opens a final blank line. */
fun lineCount(source: String): Int = source.count { it == '\n' } + 1
```

- [ ] **Step 4: Run the tests to verify they pass (CI)**

```bash
git add app/src/main/java/org/rusty/app/projects/EditorLogic.kt
git commit -m "feat(editor): EditorLogic.lineCount"
git push
gh run watch "$(gh run list --limit 1 --json databaseId --jq '.[0].databaseId')" --exit-status
```
Expected: `Unit + Android Emulator Tests` job **success** (all `EditorLogicTest` cases pass).

- [ ] **Step 5: Commit**

(Combined into the two commits above; no extra commit.)

---

### Task 2: Gutter in a shared vertical scroll container

**Files:**
- Modify: `app/src/main/java/org/rusty/app/ui/EditorScreen.kt`
- Test: none (UI); verified by CI build + emulator suite, then on device.

**Interfaces:**
- Consumes: `EditorLogic.lineCount(String): Int` (Task 1); existing `EditorLogic.autoIndent`, `RustSyntaxHighlight`.
- Produces: no new public API; the editor field is now a `BasicTextField` inside the gutter layout.

- [ ] **Step 1: Replace the `OutlinedTextField` with the shared-scroll gutter layout**

Replace the `OutlinedTextField(...)` block (currently lines ~57–73) with a layout that:
- has one `val vScroll = rememberScrollState()` and one `val hScroll = rememberScrollState()`;
- is a `Column`/`Box` with `Modifier.fillMaxWidth().weight(1.2f).verticalScroll(vScroll)`;
- inside it, a `Row` containing (a) the gutter and (b) the code field:

```kotlin
val gutterDigits = EditorLogic.lineCount(editor.text).toString().length
val codeStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)

Column(
    Modifier.fillMaxWidth().weight(1.2f)
        .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
        .verticalScroll(vScroll)
) {
    Row {
        // Gutter: one number per line, right-aligned, same line height as the code.
        Column(Modifier.padding(horizontal = 6.dp)) {
            for (n in 1..EditorLogic.lineCount(editor.text)) {
                Text(
                    text = n.toString().padStart(gutterDigits),
                    style = codeStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                )
            }
        }
        VerticalDivider()
        // Code: unbounded width (horizontalScroll) so it never soft-wraps.
        Box(Modifier.horizontalScroll(hScroll)) {
            BasicTextField(
                value = editor,
                onValueChange = { newValue ->
                    val adjusted = EditorLogic.autoIndent(editor.text, newValue.text)
                    editor = if (adjusted == newValue.text) {
                        newValue
                    } else {
                        val delta = adjusted.length - newValue.text.length
                        TextFieldValue(adjusted, selection = TextRange(newValue.selection.end + delta))
                    }
                },
                textStyle = codeStyle,
                visualTransformation = highlight,
                modifier = Modifier.padding(8.dp),
            )
        }
    }
}
```

Add imports: `androidx.compose.foundation.BorderStroke`/`border`, `androidx.compose.foundation.ScrollState` (if needed), `androidx.compose.foundation.text.BasicTextField`, `androidx.compose.material3.VerticalDivider`, `androidx.compose.ui.text.style.TextAlign`; remove now-unused `OutlinedTextField` import.

- [ ] **Step 2: Build to verify it compiles (CI)**

```bash
git add app/src/main/java/org/rusty/app/ui/EditorScreen.kt
git commit -m "feat(editor): line-number gutter in a shared vertical scroll container"
git push
gh run watch "$(gh run list --limit 1 --json databaseId --jq '.[0].databaseId')" --exit-status
```
Expected: `Unit + Android Emulator Tests` job **success** (Kotlin compiles; UI is not unit-tested).

- [ ] **Step 3: Commit** — included in Step 2.

---

### Task 3: Horizontal cursor follow

**Files:**
- Modify: `app/src/main/java/org/rusty/app/ui/EditorScreen.kt`

**Interfaces:**
- Consumes: `hScroll: ScrollState` and `editor: TextFieldValue` from Task 2.
- Produces: no new public API.

- [ ] **Step 1: Track the cursor rect and scroll it into view**

Add state and an effect so that when the cursor moves beyond the visible width, `hScroll` follows:
- add `var layout by remember { mutableStateOf<TextLayoutResult?>(null) }` and
  `var viewportWidth by remember { mutableStateOf(0) }`;
- set `onTextLayout = { layout = it }` on the `BasicTextField`, and capture the code
  `Box` width with `Modifier.onGloballyPositioned { viewportWidth = it.size.width }`;
- add:

```kotlin
LaunchedEffect(editor.selection, layout, viewportWidth) {
    val rect = layout?.getCursorRect(editor.selection.start.coerceIn(0, editor.text.length)) ?: return@LaunchedEffect
    val visibleLeft = hScroll.value
    val visibleRight = hScroll.value + viewportWidth
    when {
        rect.left < visibleLeft -> hScroll.animateScrollTo(rect.left.toInt())
        rect.right > visibleRight -> hScroll.animateScrollTo(rect.right.toInt() - viewportWidth)
    }
}
```

Add imports: `androidx.compose.runtime.LaunchedEffect`, `androidx.compose.ui.layout.onGloballyPositioned`, `androidx.compose.ui.text.TextLayoutResult`.

- [ ] **Step 2: Build to verify it compiles (CI)**

```bash
git add app/src/main/java/org/rusty/app/ui/EditorScreen.kt
git commit -m "feat(editor): keep cursor visible horizontally in the code field"
git push
gh run watch "$(gh run list --limit 1 --json databaseId --jq '.[0].databaseId')" --exit-status
```
Expected: `Unit + Android Emulator Tests` job **success**.

- [ ] **Step 3: Commit** — included in Step 2.

---

### Task 4: Docs + progress ledger

**Files:**
- Modify: `PRD.md` (§4.1 editor status; §9 checklists)
- Modify: `.superpowers/sdd/2026-12-09-phase-1-foundation-and-terminal-core/progress.md`

- [ ] **Step 1: Update docs**

- In `PRD.md`, remove "line numbers" from the follow-ups sentence added 2026-12-10 and note the gutter is implemented.
- Append an "Editor: line-number gutter" entry to `progress.md` describing the shared-scroll approach and the no-wrap trade-off.

- [ ] **Step 2: Commit**

```bash
git add PRD.md .superpowers/sdd/2026-12-09-phase-1-foundation-and-terminal-core/progress.md
git commit -m "docs: editor line-number gutter"
```

---

### Task 5: CI green + on-device confirmation

**Files:** none (verification only).

- [ ] **Step 1: Push and watch CI**

Run: `git push` then `gh run watch <id> --exit-status`
Expected: all jobs success (`testDebugUnitTest`, emulator suite, ARM64 release).

- [ ] **Step 2: On-device check (user)**

Give the user the `android-arm64-debug-apk` artifact link and ask them to confirm the Review Focus list: `1` on empty, number on trailing blank line, numbers stay aligned while typing/scrolling, long lines scroll sideways, cursor stays visible at the right edge, and highlighting/auto-indent/Ln/Col/completion bar still work.
