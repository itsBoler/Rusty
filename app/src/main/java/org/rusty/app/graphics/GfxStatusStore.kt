package org.rusty.app.graphics

import android.content.Context
import java.io.File
import org.json.JSONObject

/** Shared visible (:gfx) / headless (:gfxshot) status store, written by both processes. */
object GfxStatusStore {
    private fun file(context: Context) = File(context.filesDir, "mcp/gfx/status.json").apply {
        parentFile?.mkdirs()
    }

    private fun defaults(): JSONObject = JSONObject()
        .put(
            "visible",
            JSONObject()
                .put("state", "idle")
                .put("project", JSONObject.NULL)
                .put("lastOutcome", JSONObject.NULL)
                .put("lastCrashReason", JSONObject.NULL)
                .put("lastFrameStats", JSONObject.NULL)
                .put("updatedAtMs", 0L),
        )
        .put(
            "headless",
            JSONObject()
                .put("state", "idle")
                .put("project", JSONObject.NULL)
                .put("mode", JSONObject.NULL)
                .put("requestId", JSONObject.NULL)
                .put("lastOutcome", JSONObject.NULL)
                .put("lastCrashReason", JSONObject.NULL)
                .put("lastScreenshot", JSONObject.NULL)
                .put("lastFrameStats", JSONObject.NULL)
                .put("lastError", JSONObject.NULL)
                .put("updatedAtMs", 0L),
        )

    @Synchronized
    fun read(context: Context): JSONObject {
        val defaults = defaults()
        val f = file(context)
        if (!f.isFile) return defaults
        val parsed = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return defaults
        for (section in listOf("visible", "headless")) {
            val src = parsed.optJSONObject(section) ?: continue
            val dst = defaults.getJSONObject(section)
            val keys = src.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                dst.put(k, src.opt(k))
            }
        }
        return defaults
    }

    @Synchronized
    fun update(context: Context, section: String, mutate: (JSONObject) -> Unit) {
        val root = read(context)
        val obj = root.optJSONObject(section) ?: JSONObject()
        mutate(obj)
        obj.put("updatedAtMs", System.currentTimeMillis())
        root.put(section, obj)
        val tmp = File(file(context).parentFile, "status.json.tmp")
        runCatching {
            tmp.writeText(root.toString())
            tmp.renameTo(file(context))
        }
    }

    fun updateVisible(
        context: Context,
        state: String,
        project: String? = null,
        outcome: String? = null,
        crashReason: String? = null,
        frameStats: JSONObject? = null,
    ) = update(context, "visible") { o ->
        o.put("state", state)
        if (project != null) o.put("project", project) else if (state == "idle") o.put("project", JSONObject.NULL)
        if (outcome != null) o.put("lastOutcome", outcome)
        if (crashReason != null) o.put("lastCrashReason", crashReason)
        if (frameStats != null) o.put("lastFrameStats", frameStats)
    }

    fun updateHeadless(
        context: Context,
        state: String,
        project: String? = null,
        mode: String? = null,
        requestId: String? = null,
        outcome: String? = null,
        crashReason: String? = null,
        screenshot: JSONObject? = null,
        frameStats: JSONObject? = null,
        error: JSONObject? = null,
    ) = update(context, "headless") { o ->
        o.put("state", state)
        if (project != null) o.put("project", project)
        if (mode != null) o.put("mode", mode)
        if (requestId != null) o.put("requestId", requestId)
        if (outcome != null) o.put("lastOutcome", outcome)
        if (crashReason != null) o.put("lastCrashReason", crashReason)
        if (screenshot != null) o.put("lastScreenshot", screenshot)
        if (frameStats != null) o.put("lastFrameStats", frameStats)
        if (error != null) o.put("lastError", error)
    }

    fun readStatsFile(file: File): JSONObject? {
        if (!file.isFile) return null
        return runCatching { JSONObject(file.readText()) }.getOrNull()
    }
}
