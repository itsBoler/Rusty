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

    private data class Stamp(
        val exists: Boolean,
        val seconds: Long,
        val nanos: Int,
        val size: Long,
        val fileKey: Any?,
    ) {
        companion object {
            val MISSING = Stamp(false, 0L, 0, -1L, null)
        }
    }

    private var dirFingerprint: String? = null
    private var filesCache: List<String>? = null
    private var fileStamp: Stamp? = null

    /** Test/telemetry counters (zero after the first steady-state poll). */
    internal var listCalls: Int = 0
        private set
    internal var readCalls: Int = 0
        private set

    fun poll(relPath: String): Update? {
        var changedFiles: List<String>? = null
        val fpNow = directoryFingerprint()
        if (filesCache == null || fpNow != dirFingerprint) {
            listCalls++
            val listed = runCatching { listFiles() }.getOrElse { emptyList() }
            dirFingerprint = fpNow
            filesCache = listed
            // Signal a directory-shape change even if the editable file list is unchanged
            // (e.g. a folder or asset appeared), so the explorer tree refreshes too.
            changedFiles = listed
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
                fileKey = attrs.fileKey(),
            )
        }.getOrDefault(Stamp.MISSING)
    }

    /**
     * Cheap filename fingerprint of the editable files. Some Android filesystems expose
     * only coarse directory mtimes, so a rename/create inside src/ can keep the same
     * timestamp+size; this catches it without walking/reading file contents.
     */
    private fun directoryFingerprint(): String = runCatching {
        val parts = ArrayList<String>()
        if (File(projectDir, "Cargo.toml").isFile) parts.add("Cargo.toml")
        val src = File(projectDir, "src")
        src.list()?.asSequence()
            ?.filter { name ->
                val f = File(src, name)
                f.isDirectory || (name.endsWith(".rs") && f.isFile)
            }
            ?.sorted()
            ?.forEach { parts.add("src/$it") }
        val assets = File(projectDir, "assets")
        if (assets.isDirectory) {
            assets.list()?.sorted()?.forEach { parts.add("assets/$it") }
        }
        parts.joinToString("|")
    }.getOrDefault("")
}
