package org.rusty.app.export

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Calendar
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.json.JSONObject
import org.rusty.app.projects.ProjectManager

/** Metadata stored at `assets/rusty-export.json` inside an exported APK. */
data class ExportMeta(
    val kind: String,
    val name: String,
    val library: String = "libproject.so",
    val packageName: String = "",
) {
    fun toJson(): String = JSONObject()
        .put("kind", kind)
        .put("name", name)
        .put("library", library)
        .put("packageName", packageName)
        .toString()

    companion object {
        const val ASSET_NAME = "rusty-export.json"
        const val ASSET_PREFIX = "rusty-project/"

        fun fromJson(text: String): ExportMeta {
            val obj = JSONObject(text)
            return ExportMeta(
                kind = obj.optString("kind", "terminal"),
                name = obj.optString("name", "Rusty project"),
                library = obj.optString("library", "libproject.so"),
                packageName = obj.optString("packageName", ""),
            )
        }
    }
}

/**
 * Exports a compiled project as a standalone APK by repackaging the installed Rusty APK:
 * the manifest package is renamed, the compiled cdylib and project assets are added, and
 * the result is signed with a stable on-device RSA key using APK Signature Scheme v2.
 *
 * The exported app still carries Rusty's classes/resources; `MainActivity` detects
 * `assets/rusty-export.json` at startup and opens the standalone runner instead of the editor.
 */
object ProjectExporter {
    const val EXPORT_LIBRARY = "libproject.so"

    private const val ASSET_META = "assets/${ExportMeta.ASSET_NAME}"
    private const val ASSET_PROJECT_PREFIX = "assets/${ExportMeta.ASSET_PREFIX}"

    fun export(
        context: Context,
        project: ProjectManager.Project,
        sharedLibrary: File,
        abi: String,
        onProgress: (String) -> Unit = {},
    ): File {
        require(sharedLibrary.isFile) { "Compiled library not found: ${sharedLibrary.path}" }
        val baseApk = File(context.applicationInfo.sourceDir)
        require(baseApk.isFile) { "Installed APK not found: ${baseApk.path}" }
        val oldPackage = context.packageName
        val newPackage = exportPackageName(project.name)
        val meta = ExportMeta(
            kind = if (project.kind == ProjectManager.Kind.Graphics) "graphics" else "terminal",
            name = project.name,
            library = EXPORT_LIBRARY,
            packageName = newPackage,
        )

        onProgress("Adding project files…")
        val additions = ArrayList<Pair<String, ByteArray>>()
        additions.add("lib/$abi/$EXPORT_LIBRARY" to sharedLibrary.readBytes())
        additions.add(ASSET_META to meta.toJson().toByteArray(Charsets.UTF_8))
        val assetsRoot = File(project.dir, "assets")
        if (assetsRoot.isDirectory) {
            assetsRoot.walkTopDown()
                .filter { it.isFile }
                .sortedBy { it.relativeTo(assetsRoot).path }
                .forEach { file ->
                    val rel = file.relativeTo(assetsRoot).path.replace('\\', '/')
                    // Extracted into <filesDir>/rusty-export/assets/<rel> so the SDK's
                    // asset API (<project>/assets) works in the standalone app.
                    additions.add("$ASSET_PROJECT_PREFIX" + "assets/" + rel to file.readBytes())
                }
        }

        onProgress("Packing APK…")
        val unsigned = buildUnsignedApk(baseApk, oldPackage, newPackage, project.name, additions)
        onProgress("Signing APK…")
        val keys = ExportKeys.loadOrCreate(File(context.filesDir, "export-keys"))
        val signed = ApkSigning.signV2(unsigned, keys)

        onProgress("Writing APK…")
        val exportDir = File(project.dir, "export").apply { mkdirs() }
        val fileName = ProjectManager.sanitize(project.name) + ".apk"
        val output = File(exportDir, fileName)
        val tmp = File(exportDir, "$fileName.tmp")
        tmp.writeBytes(signed)
        if (output.exists()) output.delete()
        if (!tmp.renameTo(output)) {
            output.writeBytes(signed)
            tmp.delete()
        }
        onProgress("Exported $fileName")
        return output
    }

    fun exportPackageName(projectName: String): String {
        val cleaned = projectName.lowercase()
            .map { if (it in 'a'..'z' || it in '0'..'9') it else '_' }
            .joinToString("")
            .split('_')
            .filter { it.isNotEmpty() }
            .joinToString("")
            .ifEmpty { "project" }
            .let { if (it.first().isDigit()) "p$it" else it }
            .take(24)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(projectName.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(8)
        return "org.rusty.export.$cleaned.h$digest"
    }

    private fun buildUnsignedApk(
        baseApk: File,
        oldPackage: String,
        newPackage: String,
        newLabel: String,
        additions: List<Pair<String, ByteArray>>,
    ): ByteArray {
        val writer = UnsignedZipWriter()
        ZipFile(baseApk).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val name = entry.name
                if (isReplacedOrSignature(name)) continue
                if (entry.isDirectory) {
                    writer.add(name, ByteArray(0), stored = true, timeMs = entry.time, align = 0)
                    continue
                }
                val raw = zip.getInputStream(entry).use { it.readBytes() }
                val data = if (name == "AndroidManifest.xml") {
                    BinaryManifest.renamePackage(raw, oldPackage, newPackage, newLabel = newLabel)
                } else {
                    raw
                }
                val forceStored = name == "resources.arsc"
                val stored = forceStored || entry.method == ZipEntry.STORED
                val align = when {
                    !stored -> 0
                    name.endsWith(".so") || name.startsWith("lib/") -> 4096
                    else -> 4
                }
                writer.add(name, data, stored = stored, timeMs = entry.time, align = align)
            }
        }
        for ((name, data) in additions) {
            val align = if (name.startsWith("lib/") && name.endsWith(".so")) 4096 else 4
            writer.add(name, data, stored = false, timeMs = System.currentTimeMillis(), align = align)
        }
        return writer.finish()
    }

    private fun isReplacedOrSignature(name: String): Boolean {
        if (name == ASSET_META || name.startsWith(ASSET_PROJECT_PREFIX)) return true
        if (!name.startsWith("META-INF/")) return false
        val leaf = name.substringAfterLast('/').uppercase()
        return leaf == "MANIFEST.MF" || leaf.endsWith(".SF") || leaf.endsWith(".RSA") ||
            leaf.endsWith(".DSA") || leaf.endsWith(".EC")
    }
}

/** Minimal streaming ZIP writer with STORED alignment and deterministic headers. */
internal class UnsignedZipWriter {
    private val out = ByteArrayOutputStream()
    private data class Central(
        val name: ByteArray,
        val method: Int,
        val dosTime: Int,
        val dosDate: Int,
        val crc: Long,
        val compSize: Long,
        val uncompSize: Long,
        val localOffset: Long,
    )
    private val entries = ArrayList<Central>()

    fun add(name: String, data: ByteArray, stored: Boolean, timeMs: Long, align: Int) {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val crc = CRC32().apply { update(data) }.value
        val method: Int
        val payload: ByteArray
        if (stored || data.isEmpty()) {
            method = ZipEntry.STORED
            payload = data
        } else {
            method = ZipEntry.DEFLATED
            payload = deflate(data)
        }
        val localOffset = out.size().toLong()
        val extra = if (method == ZipEntry.STORED && align > 4) {
            alignmentExtra(localOffset, nameBytes.size, align)
        } else if (method == ZipEntry.STORED && align > 0) {
            alignmentExtra(localOffset, nameBytes.size, align)
        } else {
            ByteArray(0)
        }
        val (dosTime, dosDate) = dosDateTime(timeMs)
        val header = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(0x04034b50)
        header.putShort(20)
        header.putShort(0x0800)
        header.putShort(method.toShort())
        header.putShort(dosTime.toShort())
        header.putShort(dosDate.toShort())
        header.putInt(crc.toInt())
        header.putInt(payload.size)
        header.putInt(data.size)
        header.putShort(nameBytes.size.toShort())
        header.putShort(extra.size.toShort())
        out.write(header.array())
        out.write(nameBytes)
        out.write(extra)
        out.write(payload)
        entries.add(
            Central(
                name = nameBytes,
                method = method,
                dosTime = dosTime,
                dosDate = dosDate,
                crc = crc,
                compSize = payload.size.toLong(),
                uncompSize = data.size.toLong(),
                localOffset = localOffset,
            ),
        )
    }

    fun finish(): ByteArray {
        val cdOffset = out.size()
        for (e in entries) {
            val header = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
            header.putInt(0x02014b50)
            header.putShort(20)
            header.putShort(20)
            header.putShort(0x0800)
            header.putShort(e.method.toShort())
            header.putShort(e.dosTime.toShort())
            header.putShort(e.dosDate.toShort())
            header.putInt(e.crc.toInt())
            header.putInt(e.compSize.toInt())
            header.putInt(e.uncompSize.toInt())
            header.putShort(e.name.size.toShort())
            header.putShort(0)
            header.putShort(0)
            header.putShort(0)
            header.putShort(0)
            header.putInt(0)
            header.putInt(e.localOffset.toInt())
            out.write(header.array())
            out.write(e.name)
        }
        val cdSize = out.size() - cdOffset
        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
        eocd.putInt(0x06054b50)
        eocd.putShort(0)
        eocd.putShort(0)
        eocd.putShort(entries.size.toShort())
        eocd.putShort(entries.size.toShort())
        eocd.putInt(cdSize)
        eocd.putInt(cdOffset)
        eocd.putShort(0)
        out.write(eocd.array())
        return out.toByteArray()
    }

    private fun alignmentExtra(localOffset: Long, nameLen: Int, align: Int): ByteArray {
        val base = localOffset + 30 + nameLen
        var pad = ((align - (base % align)) % align).toInt()
        if (pad == 0) return ByteArray(0)
        if (pad < 4) pad += align
        val extra = ByteArray(pad)
        extra[0] = 0x35
        extra[1] = 0xd9.toByte()
        val size = pad - 4
        extra[2] = (size and 0xff).toByte()
        extra[3] = ((size shr 8) and 0xff).toByte()
        return extra
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        try {
            deflater.setInput(data)
            deflater.finish()
            val result = ByteArrayOutputStream(data.size.coerceAtLeast(64))
            val buffer = ByteArray(16 * 1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buffer)
                if (n <= 0) break
                result.write(buffer, 0, n)
            }
            return result.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun dosDateTime(timeMs: Long): Pair<Int, Int> {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = if (timeMs > 0) timeMs else 946684800000L
        val year = cal.get(Calendar.YEAR).coerceIn(1980, 2107)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val second = cal.get(Calendar.SECOND) / 2
        val dosTime = (hour shl 11) or (minute shl 5) or second
        val dosDate = ((year - 1980) shl 9) or (month shl 5) or day
        return dosTime to dosDate
    }
}
