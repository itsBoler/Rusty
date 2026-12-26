package org.rusty.app.projects

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Read-only per-project log for AI (MCP) builds and runs. Kept separate from the user's
 * interactive terminal so AI activity never switches panels or steals focus.
 */
class AiLogStore {
    private val _logs = MutableStateFlow<Map<String, String>>(emptyMap())
    val logs: StateFlow<Map<String, String>> = _logs.asStateFlow()

    @Synchronized
    fun append(project: String?, stream: String, text: String) {
        val key = project ?: GLOBAL
        val prefix = when (stream) {
            "stdout" -> ""
            "stderr" -> ""
            "info" -> "· "
            else -> ""
        }
        val current = _logs.value[key].orEmpty()
        val next = buildString {
            append(current)
            if (current.isNotEmpty() && !current.endsWith("\n")) append('\n')
            append(prefix)
            append(text)
            append('\n')
        }.let { if (it.length > MAX_CHARS) it.takeLast(MAX_CHARS) else it }
        _logs.value = _logs.value + (key to next)
    }

    fun textFor(project: String): String = _logs.value[project].orEmpty()

    fun clear(project: String) {
        _logs.value = _logs.value - project
    }

    fun clearAll() {
        _logs.value = emptyMap()
    }

    companion object {
        const val GLOBAL = "(global)"
        private const val MAX_CHARS = 200_000
    }
}
