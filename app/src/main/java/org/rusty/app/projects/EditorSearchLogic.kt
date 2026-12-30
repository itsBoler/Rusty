package org.rusty.app.projects

/** Pure search, replace and go-to-line helpers for the editor (unit-testable). */
object EditorSearchLogic {
    data class Match(
        val start: Int,
        val end: Int,
        val line: Int,
        val column: Int,
        val lineText: String,
    )

    data class FileLocation(
        val path: String,
        val line: Int,
        val column: Int?,
    )

    private val FILE_LOCATION = Regex("([A-Za-z0-9_./-]+\\.(?:rs|toml)):(\\d+)(?::(\\d+))?")

    /** Extract a project source location from a compiler/terminal line. */
    fun parseFileLocation(line: String): FileLocation? {
        val m = FILE_LOCATION.find(line) ?: return null
        val lineNo = m.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val col = m.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull()?.takeIf { it > 0 }
        return FileLocation(m.groupValues[1], lineNo, col)
    }

    /** Parse a 1-based "line" or "line:column" target, or null when invalid. */
    fun parseLineTarget(input: String): Pair<Int, Int>? {
        val text = input.trim()
        if (text.isEmpty()) return null
        val parts = text.split(':')
        if (parts.size > 2) return null
        val line = parts[0].trim().toIntOrNull() ?: return null
        if (line < 1) return null
        val column = if (parts.size == 2) {
            parts[1].trim().toIntOrNull() ?: return null
        } else {
            1
        }
        if (column < 1) return null
        return line to column
    }

    /** Offset for a 1-based line/column, clamped to the actual line and source bounds. */
    fun offsetForLineColumn(source: String, line: Int, column: Int): Int {
        val lines = source.split('\n')
        val clampedLine = line.coerceIn(1, lines.size)
        val lineLength = lines[clampedLine - 1].length
        val clampedColumn = column.coerceIn(1, lineLength + 1)
        return EditorLogic.offsetOf(source, clampedLine, clampedColumn)
    }

    /** All non-overlapping literal matches of [query] in [source]. */
    fun findMatches(
        source: String,
        query: String,
        caseSensitive: Boolean,
        wholeWord: Boolean,
        limit: Int = Int.MAX_VALUE,
    ): List<Match> {
        if (query.isEmpty() || limit <= 0) return emptyList()
        val out = ArrayList<Match>()
        var from = 0
        while (from <= source.length - query.length && out.size < limit) {
            val index = source.indexOf(query, from, ignoreCase = !caseSensitive)
            if (index < 0) break
            val end = index + query.length
            if (!wholeWord || isWholeWord(source, index, end)) {
                val (line, col) = EditorLogic.position(source, index)
                out += Match(
                    start = index,
                    end = end,
                    line = line,
                    column = col,
                    lineText = lineText(source, line),
                )
                from = end
            } else {
                from = index + 1
            }
        }
        return out
    }

    /** Replace every literal match of [query] with [replacement]. */
    fun replaceAll(
        source: String,
        query: String,
        replacement: String,
        caseSensitive: Boolean,
        wholeWord: Boolean,
    ): String {
        val matches = findMatches(source, query, caseSensitive, wholeWord)
        if (matches.isEmpty()) return source
        val out = StringBuilder(source.length)
        var cursor = 0
        for (m in matches) {
            out.append(source, cursor, m.start)
            out.append(replacement)
            cursor = m.end
        }
        out.append(source, cursor, source.length)
        return out.toString()
    }

    /** Search a path-to-text snapshot (used by project-wide find). */
    fun searchFiles(
        files: List<Pair<String, String>>,
        query: String,
        caseSensitive: Boolean,
        wholeWord: Boolean,
        perFileLimit: Int = 200,
        totalLimit: Int = 500,
    ): List<Pair<String, Match>> {
        if (query.isEmpty() || totalLimit <= 0) return emptyList()
        val out = ArrayList<Pair<String, Match>>()
        for ((path, text) in files) {
            val matches = findMatches(text, query, caseSensitive, wholeWord, perFileLimit)
            for (m in matches) {
                out += path to m
                if (out.size >= totalLimit) return out
            }
        }
        return out
    }

    private fun isWholeWord(source: String, start: Int, end: Int): Boolean {
        val before = start > 0 && isWordChar(source[start - 1])
        val after = end < source.length && isWordChar(source[end])
        return !before && !after
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

    private fun lineText(source: String, line: Int): String {
        var start = 0
        var current = 1
        while (current < line && start < source.length) {
            val nl = source.indexOf('\n', start)
            if (nl < 0) break
            start = nl + 1
            current++
        }
        val end = source.indexOf('\n', start).let { if (it < 0) source.length else it }
        return source.substring(start, end).trimEnd('\r')
    }
}
