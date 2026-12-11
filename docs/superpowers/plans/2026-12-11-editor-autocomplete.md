# Editor Autocomplete Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Offer as-you-type word completions in the editor and complete on tap.

**Architecture:** Two pure functions in `EditorLogic` produce the candidate list; `EditorScreen` renders a chip row and reuses `EditorLogic.insert` to apply a completion. Word source is `RustSyntaxHighlight.WORDS`.

**Tech Stack:** Kotlin, Jetpack Compose (BOM `2024.09.03`), JUnit4.

**Spec:** `docs/superpowers/specs/2026-12-11-editor-autocomplete-design.md`

## Global Constraints

- Compose BOM `2024.09.03`; no new dependencies.
- Keep the value-based `BasicTextField` and all existing editor behavior.
- No local Android SDK/Gradle: automated verification is CI-only (`testDebugUnitTest` + emulator suite); pure logic pre-checked with a Python equivalence.

## Review Focus

1. Caret after a complete word (e.g. `let ` then a space): no chips.
2. Caret in a non-word context (after `.`/`)`): chips only for the current partial word.
3. File with many identifiers: cap holds; no duplicate chips.
4. Very long file: the per-keystroke scan stays acceptable (noted; virtualisation is out of scope).
5. Accepting a chip: text correct, caret after the word, no double-insert.

---

### Task 1: Pure word/suggestion helpers

**Files:** Modify `app/src/main/java/org/rusty/app/projects/EditorLogic.kt`; Test `app/src/test/java/org/rusty/app/projects/EditorLogicTest.kt`.

**Interfaces:**
- Produces: `wordAt(source: String, cursor: Int): Pair<Int, String>`; `suggestions(source: String, cursor: Int, extra: Set<String>, limit: Int = 6): List<String>`.

- [ ] **Step 1: Write failing tests** for `wordAt` (end-of-identifier → (start, word); cursor 0 → (0,""); after a `.` → rest of word) and `suggestions` (keyword prefix match; document identifier match; excludes the exact word; empty prefix → empty; cap).
- [ ] **Step 2: Pre-check logic** with a Python equivalence.
- [ ] **Step 3: Implement** `wordAt` and `suggestions`.
- [ ] **Step 4: CI green** (`Unit + Android Emulator Tests`).

### Task 2: Expose the word set + chip row

**Files:** Modify `app/src/main/java/org/rusty/app/ui/RustSyntaxHighlight.kt` (expose `WORDS`); Modify `app/src/main/java/org/rusty/app/ui/EditorScreen.kt`.

**Interfaces:**
- Consumes: `EditorLogic.wordAt`, `EditorLogic.suggestions`, `EditorLogic.insert`, `RustSyntaxHighlight.WORDS`.

- [ ] **Step 1:** Add `val WORDS: Set<String>` to `RustSyntaxHighlight`'s companion (keywords + types).
- [ ] **Step 2:** In `EditorScreen`, compute suggestions from the caret; when non-empty, render a horizontally scrolling chip row above the completion bar; tap → `EditorLogic.insert` replaces the partial word.
- [ ] **Step 3: CI green** (compiles; emulator suite passes).

### Task 3: Docs + ledger

- [ ] Update `PRD.md` (autocomplete note) and the ledgers; commit.

### Task 4: CI + on-device confirmation

- [ ] Push; await green; give the user the ARM64 APK and the device checks.
