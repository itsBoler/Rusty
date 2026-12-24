package org.rusty.app.benchmark

import android.content.Context
import java.io.File
import org.json.JSONObject

/** Persists the latest sanitized benchmark result per id (bounded to the 7 known ids). */
object BenchmarkStore {
    private const val MAX_BYTES = 512 * 1024

    private fun dir(context: Context) = File(context.applicationContext.filesDir, "mcp/benchmarks")
    private fun resultsFile(context: Context) = File(dir(context), "results.json")

    @Synchronized
    fun saveLatest(context: Context, id: String, result: JSONObject) {
        val file = resultsFile(context)
        file.parentFile?.mkdirs()
        val root = readMap(file)
        root.put(id, result)
        var text = root.toString()
        if (text.length > MAX_BYTES) {
            // Keep only the 7 catalog ids; results are already compact. As a last bound,
            // drop the largest non-current entries until the file fits.
            val keys = ArrayList<String>()
            val it = root.keys()
            while (it.hasNext()) keys.add(it.next())
            keys.remove(id)
            keys.sortBy { root.optJSONObject(it)?.toString()?.length ?: 0 }
            for (k in keys) {
                if (text.length <= MAX_BYTES) break
                root.remove(k)
                text = root.toString()
            }
        }
        val tmp = File(file.parentFile, "results.json.tmp")
        runCatching {
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun get(context: Context, id: String): JSONObject? = readMap(resultsFile(context)).optJSONObject(id)

    private fun readMap(file: File): JSONObject {
        if (!file.isFile) return JSONObject()
        return runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
    }
}
