# stdin Support Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Let the user send a line of text to a running program's stdin.

**Architecture:** Add `stdin: OutputStream` to `LaunchedProcess`; `ExecutionController.sendInput` frames a line and writes it; `ProjectRunnerController` delegates; `EditorScreen` shows an input field while running.

**Tech Stack:** Kotlin, kotlinx-coroutines-test, JUnit4.

**Spec:** `docs/superpowers/specs/2026-12-11-stdin-support-design.md`

## Global Constraints

- Don't change stdout/stderr draining or the Stop path.
- No local SDK/Gradle: verification is CI-only; a `FakeProcess` unit test covers the plumbing.

## Review Focus

1. Sending input after the program exits: safe no-op.
2. Empty input + Send: still sends a bare newline (a program reading a line gets "").
3. Stop while input buffered: still terminates.
4. Large/frequent sends: don't block the UI thread.
5. Newline framing: exactly one `\n` appended.

---

### Task 1: stdin plumbing + test

**Files:** Modify `app/src/main/java/org/rusty/app/exec/ProcessLauncher.kt`, `.../exec/ExecutionController.kt`, `.../projects/ProjectRunnerController.kt`; Test `app/src/test/java/org/rusty/app/exec/ExecutionControllerTest.kt`.

**Interfaces:**
- Produces: `LaunchedProcess.stdin: OutputStream`; `ExecutionController.sendInput(line: String)`; `ProjectRunnerController.sendInput(line: String)`.

- [ ] **Step 1: Failing test** — extend `FakeProcess` with a captured `stdin`; assert `sendInput("hello")` writes `"hello\n"` to it; assert `sendInput` with no running process is a no-op.
- [ ] **Step 2: Implement** `stdin` on the interface + `SystemProcessLauncher`; `sendInput` on `ExecutionController` (frame + flush, no-op when null) and `ProjectRunnerController`.
- [ ] **Step 3: CI green.**

### Task 2: UI input field

**Files:** Modify `app/src/main/java/org/rusty/app/ui/EditorScreen.kt`.

- [ ] **Step 1:** Add `input` state; while `status == "Running"`, show an `OutlinedTextField` + **Send** button that calls `runner.sendInput(input)` and clears the field.
- [ ] **Step 2: CI green.**

### Task 3: Docs + device

- [ ] Update `PRD.md` and the ledgers; push; give the user the APK with a program that reads a line.
