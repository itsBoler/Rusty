package org.rusty.app.projects

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Same-directory temp + fsync + rename; readers see old or new complete bytes. */
object AtomicFiles {
    private val counter = java.util.concurrent.atomic.AtomicLong(0)

    fun writeBytes(file: File, bytes: ByteArray) {
        val parent = file.absoluteFile.parentFile ?: throw IOException("No parent for ${file.path}")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Cannot create ${parent.path}")
        val temp = File(parent, ".rusty-tmp-${System.nanoTime()}-${counter.incrementAndGet()}")
        try {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            try {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                if (file.exists()) file.delete()
                if (!temp.renameTo(file)) throw IOException("Rename failed: ${file.path}")
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    fun writeText(file: File, text: String) = writeBytes(file, text.toByteArray(Charsets.UTF_8))
}
