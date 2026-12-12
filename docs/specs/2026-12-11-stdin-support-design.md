# Standard input (stdin) — design

**Date:** 2026-12-11
**Status:** proposed
**Size:** small change (exec plumbing + a UI field)

## Intent / why

PRD §4.2 requires "Support standard input (`stdin`) where practical". Today a compiled
program that calls `read_line()` **blocks until Stop**: the runtime host inherits stdio,
`ProcessBuilder` gives it a stdin pipe, but Rusty never writes to it. This wires a line of
user input from the editor to the running program's stdin.

## Goals

- While a program is running, offer a one-line **input field + Send**.
- Send writes the text plus a trailing newline to the program's stdin.
- Expose the child's stdin through the existing injectable launch layer so it stays
  unit-testable.

## Non-goals

- A full terminal emulator (raw keymode, echo, curses), multiline stdin, stdin for the
  graphics mode.

## Anti-goals

- Changing stdout/stderr behavior or the Stop path.
- Writing to a finished process (must be a safe no-op).
- Blocking the UI thread while writing.

## Approach

- `LaunchedProcess` gains `stdin: OutputStream`; `SystemProcessLauncher` returns
  `process.outputStream`.
- `ExecutionController.sendInput(line: String)` writes `line + "\n"` to the current
  process's stdin (no-op if none), flushed.
- `ProjectRunnerController.sendInput(line)` delegates.
- `EditorScreen` shows the field + Send only while status is "Running".

## Verification

- Unit: `ExecutionControllerTest` — a `FakeProcess` captures stdin; `sendInput` writes
  `"hello\n"`; sending with no process is a no-op.
- CI: unit tests + emulator suite.
- Device: run a program that reads a line and prints it back; confirm it unblocks and
  echoes the typed value.
