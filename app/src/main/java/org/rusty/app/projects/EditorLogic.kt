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
}