package org.rusty.app.projects

/** Pure editor helpers (unit-testable). */
object EditorLogic {

    /**
     * When the user presses Enter (inserting exactly one `\n`), copy the current
     * line's leading indentation onto the new line. Returns [newText] unchanged for
     * any other edit.
     */
    fun autoIndent(oldText: String, newText: String): String {
        if (newText.length != oldText.length + 1) return newText

        // Locate the single inserted character from the common suffix. Using the
        // first differing index is wrong here: pressing Enter at end-of-line inserts
        // a '\n' that equals the existing trailing '\n', so the diff scan slides one
        // character too far and measures an empty line.
        var suffix = 0
        while (suffix < oldText.length &&
            oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]
        ) {
            suffix++
        }
        val inserted = oldText.length - suffix
        if (inserted < 0 || inserted >= newText.length || newText[inserted] != '\n') {
            return newText
        }

        val lineStart = newText.lastIndexOf('\n', inserted - 1) + 1
        val indent = newText.substring(lineStart, inserted).takeWhile { it == ' ' || it == '\t' }
        if (indent.isEmpty()) return newText
        return newText.substring(0, inserted + 1) + indent + newText.substring(inserted + 1)
    }

    /** Insert [snippet] in place of the selection `[start, end)`. Returns text + cursor. */
    fun insert(source: String, start: Int, end: Int, snippet: String): Pair<String, Int> {
        val s = start.coerceIn(0, source.length)
        val e = end.coerceIn(s, source.length)
        val text = source.substring(0, s) + snippet + source.substring(e)
        return text to (s + snippet.length)
    }

    /** 1-based (line, column) of [cursor] in [source]. */
    fun position(source: String, cursor: Int): Pair<Int, Int> {
        val c = cursor.coerceIn(0, source.length)
        val line = source.take(c).count { it == '\n' } + 1
        val col = c - (source.lastIndexOf('\n', c - 1) + 1) + 1
        return line to col
    }

    /** 1-based number of lines in [source]; a trailing newline opens a final blank line. */
    fun lineCount(source: String): Int = source.count { it == '\n' } + 1

    /** Cursor offset for a 1-based ([line], [column]) in [source], clamped to its length. */
    fun offsetOf(source: String, line: Int, column: Int): Int {
        val target = line.coerceAtLeast(1)
        var i = 0
        var currentLine = 1
        while (i < source.length && currentLine < target) {
            if (source[i] == '\n') currentLine++
            i++
        }
        return (i + (column.coerceAtLeast(1) - 1)).coerceIn(0, source.length)
    }

    /**
     * Scroll offset that brings the content span `[start, end)` into a viewport of
     * [viewport] px currently scrolled to [scroll], or `null` if it already fits.
     * [start] and [end] are in content coordinates, so callers add any content padding
     * (e.g. the editor's 8dp) before calling. The result is never negative.
     */
    fun followScroll(start: Int, end: Int, viewport: Int, scroll: Int): Int? {
        if (viewport <= 0) return null
        return when {
            start < scroll -> start.coerceAtLeast(0)
            end > scroll + viewport -> (end - viewport).coerceAtLeast(0)
            else -> null
        }
    }

    /** The identifier run (letters/digits/`_`) ending at [cursor]: (start index, partial). */
    fun wordAt(source: String, cursor: Int): Pair<Int, String> {
        val c = cursor.coerceIn(0, source.length)
        var s = c
        while (s > 0 && isWordChar(source[s - 1])) s--
        return s to source.substring(s, c)
    }

    /**
     * Completion candidates for the word ending at [cursor]: [extra] plus every distinct
     * identifier in [source], filtered to those that start with the partial word and are
     * longer, de-duplicated, sorted, and capped at [limit].
     */
    fun suggestions(source: String, cursor: Int, extra: Set<String>, limit: Int = 6): List<String> {
        val prefix = wordAt(source, cursor).second
        if (prefix.isEmpty()) return emptyList()
        return (extra.asSequence() + IDENTIFIER.findAll(source).map { it.value })
            .filter { it.length > prefix.length && it.startsWith(prefix) }
            .distinct()
            .sorted()
            .take(limit)
            .toList()
    }

    /**
     * Split build/run output into the fixed header (`cache:` and `phase timing` lines) and
     * the human-readable body. The header is shown above diagnostics so the cache line is
     * always the very first thing, even on a failed build.
     */
    data class LogParts(val header: List<String>, val body: String)

    fun logParts(output: String): LogParts {
        val lines = output.lines()
        val header = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("cache:") || line.startsWith("lock:") || line.startsWith("phase timing")) {
                header.add(line)
                i++
            } else {
                break
            }
        }
        return LogParts(header, normalBody(lines.drop(i)))
    }

    /**
     * The human-readable log body: cargo's machine-readable JSON lines are dropped, blank
     * runs collapsed. The full log (JSON included) stays available behind the Raw toggle.
     */
    fun normalLog(output: String): String = logParts(output).body

    private fun normalBody(lines: List<String>): String {
        val kept = lines.filterNot { it.trimStart().startsWith("{") }
        val out = StringBuilder()
        var blank = false
        for (line in kept) {
            if (line.isBlank()) {
                if (!blank && out.isNotEmpty()) out.append('\n')
                blank = true
            } else {
                if (out.isNotEmpty() && !out.endsWith("\n")) out.append('\n')
                out.append(line).append('\n')
                blank = false
            }
        }
        return out.toString().trimEnd()
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

    private val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")

    /** Common Rust snippets offered by the editor's completion bar. */
    val SNIPPETS = listOf(
        "fn ",
        "let ",
        "mut ",
        "println!(\"\")",
        "if ",
        "else ",
        "loop ",
        "for ",
        "match ",
        "return ",
        "-> ",
        "&",
    )
}