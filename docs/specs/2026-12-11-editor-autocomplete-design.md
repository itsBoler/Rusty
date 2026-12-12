# Editor autocomplete — design

**Date:** 2026-12-11
**Status:** proposed
**Size:** small change (editor UI + pure helper)

## Intent / why

PRD §4.1 lists **Basic autocomplete** as an initial editor requirement (and Phase 5
repeats it). Today the editor only inserts whole snippets on tap. This adds **as-you-type
word completion**: while the caret sits after a partial identifier, offer a short list of
matching words and let the user tap one to complete it.

## Goals

- A horizontally scrolling row of completion chips appears while the caret is directly
  after a non-empty partial identifier (letters/digits/`_`).
- Candidates come from **Rust keywords + types** and from **identifiers already present
  in the file**, filtered to those that start with the partial word and are longer.
- Tapping a chip completes the word at the caret and leaves the caret after it.
- Reuse the existing tested `EditorLogic.insert` for the text change.

## Non-goals

- Type-aware/LSP completion, method/field completion, fuzzy matching, frequency ranking,
  a caret-anchored popup. All later.

## Anti-goals (failure even if it "works")

- Suggestions that corrupt text or misplace the caret.
- Suggesting when the word is already complete (no longer candidates) or when there is no
  partial word.
- Regressing the existing editor (highlighting, gutter, auto-indent, Ln/Col, snippet bar).

## Approaches considered

- **A — chip row above the completion bar, recomputed per keystroke from a pure function
  (chosen).** Simple, visible, reuses the tested insert path, fully unit-testable.
- **B — caret-anchored popup.** Needs overlay positioning tied to layout coordinates;
  heavier and fiddlier for marginal gain.
- **C — fold completions into the existing snippet bar.** Conflates two different features
  and confuses the UI.

## Decision: A.

## Design (what gets built)

- `EditorLogic.wordAt(source, cursor): Pair<Int, String>` — the identifier run ending at
  the caret: `(startIndex, partialWord)`; `(cursor, "")` when none.
- `EditorLogic.suggestions(source, cursor, extra, limit = 6): List<String>` — `extra`
  (Rust words) plus every distinct identifier in `source`, filtered to those that
  `startsWith(partialWord)` and are longer, de-duplicated, sorted, capped.
- Word source: expose `RustSyntaxHighlight.WORDS` (keywords + types) so the list lives in
  one place.
- UI: when `suggestions` is non-empty, show a horizontally scrolling chip row above the
  completion bar; tap → `EditorLogic.insert(text, start, caret, word)`.

## Left to the builder

- Chip styling, exact cap, sort order, whether to also match case-insensitively.

## Verification

- Unit: `wordAt` (start/empty/after punctuation) and `suggestions` (keyword match,
  document identifier match, excludes the exact word, empty prefix → none, cap).
- CI: unit tests + emulator suite stay green.
- Device (user): type `prin` → `print!`/`println!` etc. appear; type a prefix of a
  variable name used earlier → it appears; tap completes; highlighting/gutter/auto-indent
  still work.
