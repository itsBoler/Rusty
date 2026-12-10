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
        val changed = newText.indices.firstOrNull { i ->
            i >= oldText.length || newText[i] != oldText[i]
        } ?: return newText
        if (newText.getOrNull(changed) != '\n') return newText

        val lineStart = newText.lastIndexOf('\n', changed - 1) + 1
        val indent = newText.substring(lineStart, changed).takeWhile { it == ' ' || it == '\t' }
        if (indent.isEmpty()) return newText
        return newText.substring(0, changed + 1) + indent + newText.substring(changed + 1)
    }
}