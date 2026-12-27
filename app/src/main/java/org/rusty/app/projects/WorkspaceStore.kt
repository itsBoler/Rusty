package org.rusty.app.projects

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Per-project UI workspace state persisted across app restarts. */
data class TabState(
    val path: String,
    val cursorStart: Int = 0,
    val cursorEnd: Int = 0,
    val scrollY: Int = 0,
    val scrollX: Int = 0,
)

data class WorkspaceState(
    val tabs: List<TabState> = emptyList(),
    val activeTab: String? = null,
    val expandedFolders: Set<String> = setOf("src"),
    val terminalOpen: Boolean = false,
    val terminalCollapsed: Boolean = false,
    val terminalFraction: Float = 0.42f,
    val terminalMaximized: Boolean = false,
    val terminalTab: String = "terminal",
    val wordWrap: Boolean = false,
    val fontSize: Float = 13f,
    val aiLogSeenLen: Int = 0,
    val graphicsMode: String = "floating",
    val graphicsWinX: Float = 0.08f,
    val graphicsWinY: Float = 0.20f,
    val graphicsWinW: Float = 0.72f,
    val graphicsWinH: Float = 0.42f,
    val graphicsWinMaximized: Boolean = false,
    val graphicsButtonPortraitX: Float = 1f,
    val graphicsButtonPortraitY: Float = 0.28f,
    val graphicsButtonLandscapeX: Float = 1f,
    val graphicsButtonLandscapeY: Float = 0.18f,
    val graphicsFpsOverlay: Boolean = false,
    val graphicsOrientation: String = "landscape",
) {
    fun toJson(): String {
        val tabArr = JSONArray()
        tabs.forEach { t ->
            tabArr.put(
                JSONObject()
                    .put("path", t.path)
                    .put("cursorStart", t.cursorStart)
                    .put("cursorEnd", t.cursorEnd)
                    .put("scrollY", t.scrollY)
                    .put("scrollX", t.scrollX),
            )
        }
        val folders = JSONArray()
        expandedFolders.forEach { folders.put(it) }
        return JSONObject()
            .put("tabs", tabArr)
            .put("activeTab", activeTab ?: JSONObject.NULL)
            .put("expandedFolders", folders)
            .put("terminalOpen", terminalOpen)
            .put("terminalCollapsed", terminalCollapsed)
            .put("terminalFraction", terminalFraction.toDouble())
            .put("terminalMaximized", terminalMaximized)
            .put("terminalTab", terminalTab)
            .put("wordWrap", wordWrap)
            .put("fontSize", fontSize.toDouble())
            .put("aiLogSeenLen", aiLogSeenLen)
            .put("graphicsMode", graphicsMode)
            .put("graphicsWinX", graphicsWinX.toDouble())
            .put("graphicsWinY", graphicsWinY.toDouble())
            .put("graphicsWinW", graphicsWinW.toDouble())
            .put("graphicsWinH", graphicsWinH.toDouble())
            .put("graphicsWinMaximized", graphicsWinMaximized)
            .put("graphicsButtonPortraitX", graphicsButtonPortraitX.toDouble())
            .put("graphicsButtonPortraitY", graphicsButtonPortraitY.toDouble())
            .put("graphicsButtonLandscapeX", graphicsButtonLandscapeX.toDouble())
            .put("graphicsButtonLandscapeY", graphicsButtonLandscapeY.toDouble())
            .put("graphicsFpsOverlay", graphicsFpsOverlay)
            .put("graphicsOrientation", graphicsOrientation)
            .toString()
    }

    companion object {
        fun fromJson(text: String?): WorkspaceState {
            if (text.isNullOrBlank()) return WorkspaceState()
            return runCatching {
                val obj = JSONObject(text)
                val tabs = mutableListOf<TabState>()
                obj.optJSONArray("tabs")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val t = arr.optJSONObject(i) ?: continue
                        val path = t.optString("path")
                        if (path.isNotEmpty()) {
                            tabs += TabState(
                                path = path,
                                cursorStart = t.optInt("cursorStart", 0),
                                cursorEnd = t.optInt("cursorEnd", 0),
                                scrollY = t.optInt("scrollY", 0),
                                scrollX = t.optInt("scrollX", 0),
                            )
                        }
                    }
                }
                val folders = mutableSetOf<String>()
                obj.optJSONArray("expandedFolders")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val f = arr.optString(i)
                        if (f.isNotEmpty()) folders += f
                    }
                }
                WorkspaceState(
                    tabs = tabs,
                    activeTab = obj.optString("activeTab").takeIf { it.isNotEmpty() && !obj.isNull("activeTab") },
                    expandedFolders = if (folders.isEmpty()) setOf("src") else folders,
                    terminalOpen = obj.optBoolean("terminalOpen", false),
                    terminalCollapsed = obj.optBoolean("terminalCollapsed", false),
                    terminalFraction = obj.optDouble("terminalFraction", 0.42).toFloat().coerceIn(0.2f, 0.85f),
                    terminalMaximized = obj.optBoolean("terminalMaximized", false),
                    terminalTab = obj.optString("terminalTab", "terminal").let {
                        if (it == "ai") "ai" else "terminal"
                    },
                    wordWrap = obj.optBoolean("wordWrap", false),
                    fontSize = obj.optDouble("fontSize", 13.0).toFloat().coerceIn(9f, 24f),
                    aiLogSeenLen = obj.optInt("aiLogSeenLen", 0),
                    graphicsMode = obj.optString("graphicsMode", "floating").let {
                        if (it == "fullscreen") "fullscreen" else "floating"
                    },
                    graphicsWinX = obj.optDouble("graphicsWinX", 0.08).toFloat().coerceIn(0f, 1f),
                    graphicsWinY = obj.optDouble("graphicsWinY", 0.20).toFloat().coerceIn(0f, 1f),
                    graphicsWinW = obj.optDouble("graphicsWinW", 0.72).toFloat().coerceIn(0.2f, 1f),
                    graphicsWinH = obj.optDouble("graphicsWinH", 0.42).toFloat().coerceIn(0.18f, 1f),
                    graphicsWinMaximized = obj.optBoolean("graphicsWinMaximized", false),
                    graphicsButtonPortraitX = obj.optDouble("graphicsButtonPortraitX", obj.optDouble("graphicsButtonX", 1.0)).toFloat().coerceIn(0f, 1f),
                    graphicsButtonPortraitY = obj.optDouble("graphicsButtonPortraitY", obj.optDouble("graphicsButtonY", 0.28)).toFloat().coerceIn(0f, 1f),
                    graphicsButtonLandscapeX = obj.optDouble("graphicsButtonLandscapeX", 1.0).toFloat().coerceIn(0f, 1f),
                    graphicsButtonLandscapeY = obj.optDouble("graphicsButtonLandscapeY", 0.18).toFloat().coerceIn(0f, 1f),
                    graphicsFpsOverlay = obj.optBoolean("graphicsFpsOverlay", false),
                    graphicsOrientation = obj.optString("graphicsOrientation", "landscape").let {
                        if (it == "portrait") "portrait" else "landscape"
                    },
                )
            }.getOrDefault(WorkspaceState())
        }
    }
}

/** SharedPreferences-backed per-project workspace state. */
class WorkspaceStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("rusty_workspace", Context.MODE_PRIVATE)

    @Synchronized
    fun load(project: String): WorkspaceState =
        WorkspaceState.fromJson(prefs.getString(key(project), null))

    @Synchronized
    fun save(project: String, state: WorkspaceState) {
        prefs.edit().putString(key(project), state.toJson()).apply()
    }

    @Synchronized
    fun clear(project: String) {
        prefs.edit().remove(key(project)).apply()
    }

    private fun key(project: String) = "project_$project"
}
