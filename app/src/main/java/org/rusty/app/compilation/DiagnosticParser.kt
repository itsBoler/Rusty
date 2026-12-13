package org.rusty.app.compilation

import org.json.JSONObject

/** A compiler/linker diagnostic extracted from `cargo --message-format=json`. */
data class Diagnostic(
    val level: String,
    val message: String,
    val code: String? = null,
    val file: String? = null,
    val line: Int? = null,
    val column: Int? = null,
    val endLine: Int? = null,
    val endColumn: Int? = null,
) {
    /** One-line rendering suitable for a diagnostics list. */
    fun render(): String {
        val loc = if (file != null) "$file:${line ?: 0}:${column ?: 0}: " else ""
        val codeStr = if (code != null) " [$code]" else ""
        return "$loc$level: $message$codeStr"
    }
}

/** Parses cargo's JSON message stream into [Diagnostic]s and build status. */
object DiagnosticParser {

    /**
     * Parse one line of cargo output. Returns a [Diagnostic] for `compiler-message`
     * lines that have a `message` object, otherwise null.
     */
    fun parseLine(line: String): Diagnostic? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("{")) return null
        return try {
            val obj = JSONObject(trimmed)
            if (obj.optString("reason") != "compiler-message") return null
            val msg = obj.optJSONObject("message") ?: return null
            val level = msg.optString("level", "error")
            val text = msg.optString("message", "")
            val code = msg.optJSONObject("code")?.optString("code")
            val primary = msg.optJSONArray("spans")?.let { spans ->
                (0 until spans.length())
                    .map { spans.getJSONObject(it) }
                    .firstOrNull { it.optBoolean("is_primary", false) }
            }
            Diagnostic(
                level = level,
                message = text,
                code = code?.takeIf { it.isNotEmpty() },
                file = primary?.optString("file_name")?.takeIf { it.isNotEmpty() },
                line = primary?.optInt("line_start")?.takeIf { it > 0 },
                column = primary?.optInt("column_start")?.takeIf { it > 0 },
                endLine = primary?.optInt("line_end")?.takeIf { it > 0 },
                endColumn = primary?.optInt("column_end")?.takeIf { it > 0 },
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Parse a whole cargo stdout transcript. */
    fun parseAll(output: String): List<Diagnostic> =
        output.lineSequence().mapNotNull { parseLine(it) }.toList()

    /** True when a line is `{"reason":"build-finished","success":false}`. */
    fun isBuildFailure(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.startsWith("{")) return false
        return try {
            val obj = JSONObject(trimmed)
            obj.optString("reason") == "build-finished" && !obj.optBoolean("success", true)
        } catch (_: Exception) {
            false
        }
    }
}