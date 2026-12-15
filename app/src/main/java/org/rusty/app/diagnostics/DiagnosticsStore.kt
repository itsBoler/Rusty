package org.rusty.app.diagnostics

import android.content.Context
import java.io.File
import org.rusty.app.BuildConfig

/** A cache-key decision, recorded so an update's behaviour can be inspected later. */
data class CacheDecision(
    val timestampMs: Long,
    val appVersion: String,
    val cleared: Boolean,
    val oldKey: String?,
    val newKey: String,
    val reason: String,
)

/** The most recent warm-up outcome. */
data class WarmUpRecord(
    val timestampMs: Long,
    val appVersion: String,
    val ok: Boolean,
    val durationMs: Long,
    val compiled: Int,
    val fresh: Int,
    val detail: String,
)

/**
 * Tiny persistent log of cache decisions and the last warm-up, so a user on a release
 * build can see what happened across restarts and updates. Plain TSV files under
 * `filesDir/rusty/diagnostics/` (no schema churn, easy to copy/share).
 */
object DiagnosticsStore {

    private fun dir(context: Context) = File(context.filesDir, "rusty/diagnostics")
    private fun cacheFile(context: Context) = File(dir(context), "cache-history.tsv")
    private fun warmUpFile(context: Context) = File(dir(context), "last-warmup.tsv")

    private const val MAX_CACHE_ENTRIES = 20

    fun appendCacheDecision(
        context: Context,
        cleared: Boolean,
        oldKey: String?,
        newKey: String,
        reason: String,
    ) {
        val line = listOf(
            "C",
            System.currentTimeMillis().toString(),
            BuildConfig.VERSION_NAME,
            if (cleared) "1" else "0",
            oldKey ?: "",
            newKey,
            reason,
        ).joinToString("\t")
        val file = cacheFile(context)
        file.parentFile?.mkdirs()
        val existing = if (file.isFile) file.readLines() else emptyList()
        if (!cleared) {
            // Don't flood history with repeated "kept" for the same key/version; a clear
            // event, a rebuild, and the first check per version are the interesting ones.
            val last = existing.lastOrNull()?.let { parseCacheLine(it) }
            if (last != null && !last.cleared && last.newKey == newKey &&
                last.appVersion == BuildConfig.VERSION_NAME &&
                (last.reason == reason || reason == "key unchanged")
            ) {
                return
            }
        }
        val kept = (existing + line).takeLast(MAX_CACHE_ENTRIES)
        file.writeText(kept.joinToString("\n") + "\n")
    }

    fun readCacheDecisions(context: Context): List<CacheDecision> {
        val file = cacheFile(context)
        if (!file.isFile) return emptyList()
        return file.readLines().mapNotNull { parseCacheLine(it) }
    }

    private fun parseCacheLine(line: String): CacheDecision? {
        val p = line.split("\t")
        if (p.size < 7 || p[0] != "C") return null
        return CacheDecision(
            timestampMs = p[1].toLongOrNull() ?: 0L,
            appVersion = p[2],
            cleared = p[3] == "1",
            oldKey = p[4].ifEmpty { null },
            newKey = p[5],
            reason = p[6],
        )
    }

    fun appendWarmUp(context: Context, record: WarmUpRecord) {
        val line = listOf(
            "W",
            record.timestampMs.toString(),
            record.appVersion,
            if (record.ok) "1" else "0",
            record.durationMs.toString(),
            record.compiled.toString(),
            record.fresh.toString(),
            record.detail,
        ).joinToString("\t")
        val file = warmUpFile(context)
        file.parentFile?.mkdirs()
        file.writeText(line + "\n")
    }

    fun readWarmUp(context: Context): WarmUpRecord? {
        val file = warmUpFile(context)
        if (!file.isFile) return null
        val p = file.readText().trim().split("\t")
        if (p.size < 8 || p[0] != "W") return null
        return WarmUpRecord(
            timestampMs = p[1].toLongOrNull() ?: 0L,
            appVersion = p[2],
            ok = p[3] == "1",
            durationMs = p[4].toLongOrNull() ?: 0L,
            compiled = p[5].toIntOrNull() ?: 0,
            fresh = p[6].toIntOrNull() ?: 0,
            detail = p[7],
        )
    }

    /** Full human-readable diagnostics text (for Copy/Share). */
    fun summaryText(context: Context): String = buildString {
        appendLine("Rusty diagnostics")
        appendLine("app version: ${BuildConfig.VERSION_NAME}")
        appendLine("cache decisions (most recent last):")
        val decisions = readCacheDecisions(context)
        if (decisions.isEmpty()) {
            appendLine("  (none)")
        } else {
            decisions.forEach { d ->
                val verdict = if (d.cleared) "CLEARED" else "kept"
                val old = d.oldKey ?: "none"
                appendLine(
                    "  ${formatTime(d.timestampMs)} [app ${d.appVersion}] $verdict " +
                        "old=$old new=${d.newKey} (${d.reason})",
                )
            }
        }
        appendLine("last warm-up:")
        val w = readWarmUp(context)
        if (w == null) {
            appendLine("  (none)")
        } else {
            appendLine(
                "  ${formatTime(w.timestampMs)} [app ${w.appVersion}] " +
                    if (w.ok) {
                        "ok in ${w.durationMs} ms (compiled=${w.compiled}, fresh=${w.fresh})"
                    } else {
                        "FAILED in ${w.durationMs} ms — ${w.detail}"
                    },
            )
        }
    }

    fun formatTime(ms: Long): String {
        if (ms <= 0) return "?"
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        return fmt.format(java.util.Date(ms))
    }
}