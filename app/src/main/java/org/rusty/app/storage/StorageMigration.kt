package org.rusty.app.storage

import java.io.File
import java.security.MessageDigest

/**
 * One-way copy migration from the old app-private `filesDir/projects` root to shared
 * `/storage/emulated/0/Rusty/project`. Copies are verified byte-for-byte and the
 * originals are deliberately left untouched until the user confirms removal.
 */
object StorageMigration {
    data class Result(
        val migrated: List<String> = emptyList(),
        val skipped: List<String> = emptyList(),
        val errors: List<String> = emptyList(),
    )

    private val SKIP_DIRS = setOf("target")

    fun migrateAll(internalRoot: File, externalRoot: File): Result {
        val migrated = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        if (!internalRoot.isDirectory) return Result()
        if (!externalRoot.exists() && !externalRoot.mkdirs()) {
            return Result(errors = listOf("cannot create ${externalRoot.absolutePath}"))
        }
        if (!StorageAccess.canWrite(externalRoot)) {
            return Result(errors = listOf("shared storage is not writable"))
        }
        // Recent list is metadata, copy once without overwriting.
        val recentSrc = File(internalRoot, ".rusty-recent.tsv")
        val recentDst = File(externalRoot, ".rusty-recent.tsv")
        if (recentSrc.isFile && !recentDst.exists()) {
            runCatching { recentSrc.copyTo(recentDst, overwrite = false) }
        }
        val projects = internalRoot.listFiles()
            ?.filter { it.isDirectory && File(it, "Cargo.toml").isFile }
            ?.sortedBy { it.name }
            ?: emptyList()
        for (src in projects) {
            val dst = File(externalRoot, src.name)
            if (dst.exists()) {
                skipped += src.name
                continue
            }
            val partial = File(externalRoot, ".${src.name}.migrating")
            partial.deleteRecursively()
            try {
                copyTree(src, partial)
                if (!verifyTree(src, partial)) {
                    partial.deleteRecursively()
                    errors += "${src.name}: verification failed"
                    continue
                }
                if (!partial.renameTo(dst)) {
                    partial.deleteRecursively()
                    errors += "${src.name}: could not finalize copy"
                    continue
                }
                migrated += src.name
            } catch (t: Throwable) {
                partial.deleteRecursively()
                errors += "${src.name}: ${t.message ?: t.javaClass.simpleName}"
            }
        }
        return Result(migrated, skipped, errors)
    }

    fun copyTree(src: File, dst: File) {
        if (src.isDirectory) {
            if (SKIP_DIRS.contains(src.name)) return
            dst.mkdirs()
            src.listFiles()?.sortedBy { it.name }?.forEach { child ->
                copyTree(child, File(dst, child.name))
            }
        } else if (src.isFile) {
            dst.parentFile?.mkdirs()
            src.inputStream().use { input ->
                dst.outputStream().use { output -> input.copyTo(output) }
            }
        }
    }

    /** Verify that every non-skipped file exists in [dst] with identical bytes. */
    fun verifyTree(src: File, dst: File): Boolean {
        if (src.isDirectory) {
            if (SKIP_DIRS.contains(src.name)) return true
            if (!dst.isDirectory) return false
            val children = src.listFiles()?.sortedBy { it.name } ?: emptyList()
            for (child in children) {
                if (!verifyTree(child, File(dst, child.name))) return false
            }
            return true
        }
        if (src.isFile) {
            if (!dst.isFile || src.length() != dst.length()) return false
            return sha256(src) == sha256(dst)
        }
        return true
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
