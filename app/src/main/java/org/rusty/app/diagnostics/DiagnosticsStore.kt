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
    /** Time actually spent inside cargo (excludes waiting on another build's lock). */
    val cargoMs: Long = 0,
)

/** A build slow enough to explain (`compiled > 5`), with the crates that were rebuilt. */
data class SlowBuild(
    val timestampMs: Long,
    val appVersion: String,
    val project: String,
    val compiled: Int,
    val fresh: Int,
    val durationMs: Long,
    val cargoMs: Long,
    val reason: String,
    val crates: List<String>,
    val dirty: List<String> = emptyList(),
    /** Approximate per-crate compile times for the SDK crates (e.g. "rusty=810ms"). */
    val sdkTimes: String = "",
    /** "graphics" or "terminal" (shown next to the project name). */
    val projectKind: String = "",
    /** Lock relation to graphics.lock, e.g. "project lock diverges from graphics.lock: 2 packages". */
    val lockNote: String = "",
)

/**
 * Tiny persistent log of cache decisions, the last warm-up and slow builds, so a user on
 * a release build can see what happened across restarts and updates. Plain TSV files under
 * `filesDir/rusty/diagnostics/` (no schema churn, easy to copy/share).
 */
object DiagnosticsStore {

    private fun dir(context: Context) = File(context.filesDir, "rusty/diagnostics")
    private fun cacheFile(context: Context) = File(dir(context), "cache-history.tsv")
    private fun warmUpFile(context: Context) = File(dir(context), "last-warmup.tsv")
    private fun slowFile(context: Context) = File(dir(context), "slow-builds.tsv")

    private const val MAX_CACHE_ENTRIES = 20
    private const val MAX_SLOW_ENTRIES = 30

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
        // Dedupe identical decisions (same key + reason + app version) so repeated startup
        // checks and a still-pending change do not spam the history.
        val last = existing.lastOrNull()?.let { parseCacheLine(it) }
        if (last != null && last.newKey == newKey && last.reason == reason &&
            last.appVersion == BuildConfig.VERSION_NAME && last.cleared == cleared
        ) {
            return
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
            sanitize(record.detail),
            record.cargoMs.toString(),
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
            cargoMs = p.getOrNull(8)?.toLongOrNull() ?: 0L,
        )
    }

    fun appendSlowBuild(context: Context, record: SlowBuild) {
        val line = listOf(
            "S",
            record.timestampMs.toString(),
            record.appVersion,
            sanitize(record.project),
            record.compiled.toString(),
            record.fresh.toString(),
            record.durationMs.toString(),
            record.cargoMs.toString(),
            sanitize(record.reason),
            record.crates.joinToString(",") { sanitize(it) },
            record.dirty.joinToString(" || ") { sanitize(it) },
            sanitize(record.sdkTimes),
            sanitize(record.projectKind),
            sanitize(record.lockNote),
        ).joinToString("\t")
        val file = slowFile(context)
        file.parentFile?.mkdirs()
        val existing = if (file.isFile) file.readLines() else emptyList()
        val kept = (existing + line).takeLast(MAX_SLOW_ENTRIES)
        file.writeText(kept.joinToString("\n") + "\n")
    }

    fun readSlowBuilds(context: Context): List<SlowBuild> {
        val file = slowFile(context)
        if (!file.isFile) return emptyList()
        return file.readLines().mapNotNull { parseSlowLine(it) }
    }

    private fun parseSlowLine(line: String): SlowBuild? {
        val p = line.split("\t")
        if (p.size < 10 || p[0] != "S") return null
        return SlowBuild(
            timestampMs = p[1].toLongOrNull() ?: 0L,
            appVersion = p[2],
            project = p[3],
            compiled = p[4].toIntOrNull() ?: 0,
            fresh = p[5].toIntOrNull() ?: 0,
            durationMs = p[6].toLongOrNull() ?: 0L,
            cargoMs = p[7].toLongOrNull() ?: 0L,
            reason = p[8],
            crates = p[9].split(",").map { it.trim() }.filter { it.isNotEmpty() },
            dirty = p.getOrNull(10)?.split(" || ")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList(),
            sdkTimes = p.getOrNull(11).orEmpty(),
            projectKind = p.getOrNull(12).orEmpty(),
            lockNote = p.getOrNull(13).orEmpty(),
        )
    }

    private fun sanitize(text: String): String =
        text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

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
                val verdict = cacheVerdict(d)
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
                        "ok: wall ${w.durationMs} ms, cargo ${w.cargoMs} ms " +
                            "(compiled=${w.compiled}, fresh=${w.fresh})"
                    } else {
                        "FAILED: wall ${w.durationMs} ms, cargo ${w.cargoMs} ms — ${w.detail}"
                    },
            )
        }
        appendLine("slow builds (compiled > 5, most recent last):")
        val slow = readSlowBuilds(context)
        if (slow.isEmpty()) {
            appendLine("  (none)")
        } else {
            slow.forEach { s ->
                appendLine(
                    "  ${formatTime(s.timestampMs)} [app ${s.appVersion}] " +
                        "${s.project}${if (s.projectKind.isNotEmpty()) " (${s.projectKind})" else ""}: " +
                        "compiled=${s.compiled} fresh=${s.fresh} " +
                        "wall=${s.durationMs}ms cargo=${s.cargoMs}ms (${s.reason})",
                )
                if (s.lockNote.isNotEmpty()) appendLine("    $s.lockNote")
                if (s.crates.isNotEmpty()) appendLine("    crates: ${s.crates.joinToString(", ")}")
                if (s.sdkTimes.isNotEmpty()) appendLine("    sdk times: ${s.sdkTimes}")
                s.dirty.take(8).forEach { appendLine("    dirty: $it") }
            }
        }
    }

    /** Human label for a cache decision (kept / changed / CLEARED). */
    fun cacheVerdict(d: CacheDecision): String = when {
        d.cleared -> "CLEARED"
        d.reason == "key unchanged" -> "kept"
        else -> "changed"
    }

    fun formatTime(ms: Long): String {
        if (ms <= 0) return "?"
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        return fmt.format(java.util.Date(ms))
    }
}