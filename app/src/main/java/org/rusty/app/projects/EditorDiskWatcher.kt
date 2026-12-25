package org.rusty.app.projects

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * Low-overhead disk watcher for the open editor file.
 *
 * The old watcher did two IO dispatches and read the full file text every poll. This
 * watcher checks a nanosecond mtime+size stamp and only lists/reads when a stamp actually
 * changes, so idle polling does no content IO and never triggers recomposition.
 */
class EditorDiskWatcher(
    private val projectDir: File,
    private val listFiles: () -> List<String>,
    private val resolve: (String) -> File?,
    private val readText: (File) -> String? = { f -> runCatching { f.readText() }.getOrNull() },
) {
    data class FileChange(val text: String?, val exists: Boolean)
    data class Update(val files: List<String>?, val file: FileChange?)

    private data class Stamp(val exists: Boolean, val seconds: Long, val nanos: Int, val size: Long) {
        companion object {
            val MISSING = Stamp(false, 0L, 0, -1L)
        }
    }

    private var rootStamp: Stamp? = null
    private var srcStamp: Stamp? = null
    private var filesCache: List<String>? = null
    private var fileStamp: Stamp? = null

    /** Test/telemetry counters (zero after the first steady-state poll). */
    internal var listCalls: Int = 0
        private set
    internal var readCalls: Int = 0
        private set

    fun poll(relPath: String): Update? {
        var changedFiles: List<String>? = null
        val rootNow = stamp(projectDir)
        val srcNow = stamp(File(projectDir, "src"))
        if (filesCache == null || rootNow != rootStamp || srcNow != srcStamp) {
            listCalls++
            val listed = runCatching { listFiles() }.getOrElse { emptyList() }
            rootStamp = rootNow
            srcStamp = srcNow
            val old = filesCache
            filesCache = listed
            if (old == null || old != listed) changedFiles = listed
        }

        var fileChange: FileChange? = null
        val file = runCatching { resolve(relPath) }.getOrNull()
        val now = stamp(file)
        if (fileStamp == null || now != fileStamp) {
            fileStamp = now
            fileChange = if (!now.exists) {
                FileChange(text = null, exists = false)
            } else {
                readCalls++
                val text = readText(file!!)
                if (text == null) FileChange(text = null, exists = false)
                else FileChange(text = text, exists = true)
            }
        }
        if (changedFiles == null && fileChange == null) return null
        return Update(changedFiles, fileChange)
    }

    private fun stamp(file: File?): Stamp {
        if (file == null) return Stamp.MISSING
        return runCatching {
            val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
            val mt = attrs.lastModifiedTime().toInstant()
            Stamp(
                exists = true,
                seconds = mt.epochSecond,
                nanos = mt.nano,
                size = attrs.size(),
            )
        }.getOrDefault(Stamp.MISSING)
    }
}
