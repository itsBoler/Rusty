package org.rusty.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Read-only snapshot of the current Rusty UI for the M2b.1 state-driven manual test.
 * Exposed only through the token-protected `/test/ui` route while MCP test mode is ON.
 * Contains no token and never exposes absolute app-private paths.
 */
object UiProbe {
    data class Snapshot(
        val screen: String = "unknown",
        val homeProjects: List<String> = emptyList(),
        val editorProject: String? = null,
        val editorFile: String? = null,
        val editorFiles: List<String> = emptyList(),
        val editorContent: String = "",
        val dirty: Boolean = false,
        val saveEnabled: Boolean = true,
        val fileMissing: Boolean = false,
        val notice: String = "",
        val restoreButton: Boolean = false,
        val restoreButtonShown: Boolean = false,
        val unsavedMarkerShown: Boolean = false,
        val chip: Boolean = false,
        val chipLabel: String? = null,
        val chipShown: Boolean = false,
        val runStatus: String = "",
        val runOutput: String = "",
        val appResumed: Boolean = true,
        val banner: String = "",
        val aiNotice: String? = null,
        val graphicsVisible: Boolean = false,
        val graphicsPhase: String = "idle",
        val graphicsMode: String = "floating",
        val graphicsStarts: Int = 0,
        val graphicsMinimized: Boolean = false,
        val graphicsMaximized: Boolean = false,
        val graphicsWaiting: Boolean = false,
    )

    @Volatile
    private var snapshot = Snapshot()

    private val _banner = MutableStateFlow("")
    val banner: StateFlow<String> = _banner.asStateFlow()

    @Synchronized
    private fun update(transform: (Snapshot) -> Snapshot) {
        snapshot = transform(snapshot)
    }

    fun current(): Snapshot = snapshot

    fun setScreen(screen: String) = update { it.copy(screen = screen) }

    fun setHome(projects: List<String>) = update {
        it.copy(screen = "home", homeProjects = projects)
    }

    fun updateEditor(
        project: String,
        file: String,
        files: List<String>,
        content: String,
        dirty: Boolean,
        saveEnabled: Boolean,
        fileMissing: Boolean,
        notice: String,
        restoreButton: Boolean,
        restoreButtonShown: Boolean,
        unsavedMarkerShown: Boolean,
        runStatus: String,
        runOutput: String,
    ) = update {
        it.copy(
            screen = "editor",
            editorProject = project,
            editorFile = file,
            editorFiles = files,
            editorContent = content.take(MAX_CONTENT_CHARS),
            dirty = dirty,
            saveEnabled = saveEnabled,
            fileMissing = fileMissing,
            notice = notice,
            restoreButton = restoreButton,
            restoreButtonShown = restoreButtonShown,
            unsavedMarkerShown = unsavedMarkerShown,
            runStatus = runStatus,
            runOutput = runOutput.take(MAX_OUTPUT_CHARS),
        )
    }

    fun clearEditor() = update {
        it.copy(
            editorProject = null,
            editorFile = null,
            editorFiles = emptyList(),
            editorContent = "",
            dirty = false,
            saveEnabled = true,
            fileMissing = false,
            notice = "",
            restoreButton = false,
            restoreButtonShown = false,
            unsavedMarkerShown = false,
            runStatus = "",
            runOutput = "",
            graphicsVisible = false,
            graphicsPhase = "idle",
            graphicsMode = "floating",
            graphicsStarts = 0,
            graphicsMinimized = false,
            graphicsMaximized = false,
            graphicsWaiting = false,
        )
    }

    fun setChip(active: Boolean, label: String?) = update {
        it.copy(chip = active, chipLabel = if (active) label else null, chipShown = active)
    }

    fun setAppResumed(resumed: Boolean) = update { it.copy(appResumed = resumed) }

    fun setAiNotice(text: String?) = update { it.copy(aiNotice = text) }

    fun setGraphics(
        visible: Boolean,
        phase: String,
        mode: String,
        starts: Int,
        minimized: Boolean,
        maximized: Boolean,
        waiting: Boolean,
    ) = update {
        it.copy(
            graphicsVisible = visible,
            graphicsPhase = phase,
            graphicsMode = mode,
            graphicsStarts = starts,
            graphicsMinimized = minimized,
            graphicsMaximized = maximized,
            graphicsWaiting = waiting,
        )
    }

    fun setBanner(text: String) {
        val bounded = text.replace('\n', ' ').take(200)
        update { it.copy(banner = bounded) }
        _banner.value = bounded
    }

    fun clearBanner() = setBanner("")

    fun snapshotJson(): JSONObject {
        val s = snapshot
        val home = JSONArray()
        s.homeProjects.forEach { home.put(it) }
        val files = JSONArray()
        s.editorFiles.forEach { files.put(it) }
        return JSONObject()
            .put("screen", s.screen)
            .put("homeProjects", home)
            .put("editorProject", s.editorProject ?: JSONObject.NULL)
            .put("editorFile", s.editorFile ?: JSONObject.NULL)
            .put("editorFiles", files)
            .put("editorContent", s.editorContent)
            .put("dirty", s.dirty)
            .put("saveEnabled", s.saveEnabled)
            .put("fileMissing", s.fileMissing)
            .put("notice", s.notice)
            .put("restoreButton", s.restoreButton)
            .put("restoreButtonShown", s.restoreButtonShown)
            .put("unsavedMarkerShown", s.unsavedMarkerShown)
            .put("chip", s.chip)
            .put("chipLabel", s.chipLabel ?: JSONObject.NULL)
            .put("chipShown", s.chipShown)
            .put("runStatus", s.runStatus)
            .put("runOutput", s.runOutput)
            .put("appResumed", s.appResumed)
            .put("banner", s.banner)
            .put("aiNotice", s.aiNotice ?: JSONObject.NULL)
            .put("graphicsVisible", s.graphicsVisible)
            .put("graphicsPhase", s.graphicsPhase)
            .put("graphicsMode", s.graphicsMode)
            .put("graphicsStarts", s.graphicsStarts)
            .put("graphicsMinimized", s.graphicsMinimized)
            .put("graphicsMaximized", s.graphicsMaximized)
            .put("graphicsWaiting", s.graphicsWaiting)
    }

    private const val MAX_CONTENT_CHARS = 64 * 1024
    private const val MAX_OUTPUT_CHARS = 64 * 1024
}
