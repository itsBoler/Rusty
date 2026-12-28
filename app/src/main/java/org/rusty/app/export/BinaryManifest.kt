package org.rusty.app.export

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal Android binary XML (AXML) helper used by APK export.
 *
 * Android's compiled AndroidManifest.xml is a binary XML document whose strings live in a
 * single ResStringPool chunk. Exporting an APK under a new package name only requires
 * rewriting that string pool with the new package string; node chunks reference strings by
 * index, so the rest of the document can be copied verbatim.
 */
object BinaryManifest {
    private const val RES_XML_TYPE = 0x0003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val UTF8_FLAG = 0x100

    fun renamePackage(
        manifest: ByteArray,
        oldPackage: String,
        newPackage: String,
        newLabel: String? = null,
    ): ByteArray {
        require(newPackage.isNotEmpty() && newPackage.none { it.isWhitespace() }) { "Invalid package name" }
        require(manifest.size >= 8) { "Manifest too small" }
        val header = ByteBuffer.wrap(manifest).order(ByteOrder.LITTLE_ENDIAN)
        val xmlType = header.getShort(0).toInt() and 0xffff
        val xmlSize = header.getInt(4)
        if (xmlType != RES_XML_TYPE || xmlSize != manifest.size) {
            throw IllegalArgumentException("Not an Android binary XML manifest")
        }
        val poolStart = 8
        if (poolStart + 28 > manifest.size) throw IllegalArgumentException("Manifest has no string pool")
        val poolType = header.getShort(poolStart).toInt() and 0xffff
        if (poolType != RES_STRING_POOL_TYPE) throw IllegalArgumentException("Manifest string pool missing")
        val poolHeaderSize = header.getShort(poolStart + 2).toInt() and 0xffff
        val poolSize = header.getInt(poolStart + 4)
        if (poolHeaderSize < 28 || poolSize < poolHeaderSize || poolStart + poolSize > manifest.size) {
            throw IllegalArgumentException("Invalid manifest string pool")
        }
        val stringCount = header.getInt(poolStart + 8)
        val styleCount = header.getInt(poolStart + 12)
        val flags = header.getInt(poolStart + 16)
        val stringsStart = header.getInt(poolStart + 20)
        val stylesStart = header.getInt(poolStart + 24)
        val offsetsStart = poolStart + poolHeaderSize
        val dataStart = poolStart + stringsStart
        if (stringCount < 0 || styleCount < 0 || dataStart > poolStart + poolSize) {
            throw IllegalArgumentException("Invalid manifest string pool offsets")
        }
        val utf8 = flags and UTF8_FLAG != 0
        val strings = ArrayList<String>(stringCount)
        for (i in 0 until stringCount) {
            val rel = header.getInt(offsetsStart + i * 4)
            val pos = dataStart + rel
            if (pos < dataStart || pos >= poolStart + poolSize) {
                throw IllegalArgumentException("Manifest string offset out of range")
            }
            val decoded = if (utf8) decodeUtf8(manifest, pos) else decodeUtf16(manifest, pos)
            strings.add(decoded.first)
        }
        var replaced = false
        for (i in strings.indices) {
            if (strings[i] == oldPackage) {
                strings[i] = newPackage
                replaced = true
            }
        }
        if (!replaced) {
            throw IllegalArgumentException("Manifest package $oldPackage not found")
        }
        val working = manifest.copyOf()
        rewritePackageScopedAttributes(working, strings, poolStart + poolSize, oldPackage, newPackage)
        if (newLabel != null) {
            rewriteApplicationLabel(working, strings, poolStart + poolSize, newLabel)
        }

        val encoded = ByteArrayOutputStream()
        val newOffsets = IntArray(strings.size)
        for (i in strings.indices) {
            newOffsets[i] = encoded.size()
            if (utf8) encodeUtf8(strings[i], encoded) else encodeUtf16(strings[i], encoded)
        }
        // Keep the string data region 4-byte aligned like aapt2 does.
        while (encoded.size() % 4 != 0) encoded.write(0)

        val stylesData = if (styleCount > 0 && stylesStart >= stringsStart && stylesStart <= poolSize) {
            manifest.copyOfRange(poolStart + stylesStart, poolStart + poolSize)
        } else {
            ByteArray(0)
        }
        val newStringsStart = poolHeaderSize + (strings.size + styleCount) * 4
        val newStylesStart = if (stylesData.isNotEmpty()) newStringsStart + encoded.size() else 0
        var newPoolSize = newStringsStart + encoded.size() + stylesData.size
        while (newPoolSize % 4 != 0) newPoolSize++ // defensive, encoded is already aligned
        val outPool = ByteArrayOutputStream(poolSize + 64)
        val poolHeader = ByteArray(newPoolSize)
        val ph = ByteBuffer.wrap(poolHeader).order(ByteOrder.LITTLE_ENDIAN)
        ph.putShort(0, RES_STRING_POOL_TYPE.toShort())
        ph.putShort(2, poolHeaderSize.toShort())
        ph.putInt(4, newPoolSize)
        ph.putInt(8, strings.size)
        ph.putInt(12, styleCount)
        ph.putInt(16, flags)
        ph.putInt(20, newStringsStart)
        ph.putInt(24, newStylesStart)
        poolHeader[poolHeaderSize] = 0 // no-op, keeps array non-empty semantics clear
        var cursor = poolHeaderSize
        for (off in newOffsets) {
            ph.putInt(cursor, off)
            cursor += 4
        }
        if (styleCount > 0) {
            // Style offsets are relative to stylesStart and remain unchanged because the
            // style data bytes are copied verbatim.
            for (i in 0 until styleCount) {
                ph.putInt(cursor, header.getInt(offsetsStart + (stringCount + i) * 4))
                cursor += 4
            }
        }
        System.arraycopy(encoded.toByteArray(), 0, poolHeader, newStringsStart, encoded.size())
        if (stylesData.isNotEmpty()) {
            System.arraycopy(stylesData, 0, poolHeader, newStylesStart, stylesData.size)
        }
        outPool.write(poolHeader, 0, newPoolSize)

        val restOffset = poolStart + poolSize
        val outSize = xmlSize - poolSize + newPoolSize
        val result = ByteArray(outSize)
        val outHeader = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN)
        outHeader.putShort(0, RES_XML_TYPE.toShort())
        outHeader.putShort(2, header.getShort(2))
        outHeader.putInt(4, outSize)
        System.arraycopy(outPool.toByteArray(), 0, result, poolStart, newPoolSize)
        System.arraycopy(working, restOffset, result, poolStart + newPoolSize, xmlSize - restOffset)
        return result
    }

    /**
     * Rewrite manifest entries that AndroidX's manifest merger derives from the package
     * name (provider authorities and package-scoped permissions), without touching class
     * names such as `org.rusty.app.MainActivity`.
     */
    private fun rewritePackageScopedAttributes(
        manifest: ByteArray,
        strings: MutableList<String>,
        startOffset: Int,
        oldPackage: String,
        newPackage: String,
    ) {
        val buf = ByteBuffer.wrap(manifest).order(ByteOrder.LITTLE_ENDIAN)
        val oldPrefix = "$oldPackage."
        val newPrefix = "$newPackage."
        val permissionElements = setOf(
            "permission",
            "permission-group",
            "permission-tree",
            "uses-permission",
            "uses-permission-sdk-23",
        )
        val permissionAttrs = setOf("permission", "readPermission", "writePermission")
        var pos = startOffset
        while (pos + 8 <= manifest.size) {
            val type = buf.getShort(pos).toInt() and 0xffff
            val headerSize = buf.getShort(pos + 2).toInt() and 0xffff
            val chunkSize = buf.getInt(pos + 4)
            if (chunkSize < 8 || pos + chunkSize > manifest.size) break
            if (type == 0x0102 && headerSize >= 16 && pos + headerSize + 20 <= manifest.size) {
                val ext = pos + headerSize
                val elementName = strings.getOrNull(buf.getInt(ext + 4))
                val attrStart = buf.getShort(ext + 8).toInt() and 0xffff
                val attrSize = buf.getShort(ext + 10).toInt() and 0xffff
                val attrCount = buf.getShort(ext + 12).toInt() and 0xffff
                if (attrSize >= 20) {
                    for (i in 0 until attrCount) {
                        val attr = ext + attrStart + i * attrSize
                        if (attr + 20 > manifest.size) break
                        val attrName = strings.getOrNull(buf.getInt(attr + 4))
                        val rawIdx = buf.getInt(attr + 8)
                        val dataType = buf.get(attr + 15).toInt() and 0xff
                        val data = buf.getInt(attr + 16)
                        val indices = LinkedHashSet<Int>()
                        if (rawIdx >= 0 && rawIdx < strings.size) indices.add(rawIdx)
                        if (dataType == 0x03 && data >= 0 && data < strings.size) indices.add(data)
                        for (idx in indices) {
                            val current = strings[idx]
                            val rewritten = when {
                                elementName == "provider" && attrName == "authorities" ->
                                    rewriteAuthorities(current, oldPackage, newPackage, oldPrefix, newPrefix)
                                attrName == "name" && elementName in permissionElements ->
                                    rewritePackageScoped(current, oldPackage, newPackage, oldPrefix, newPrefix)
                                attrName in permissionAttrs ->
                                    rewritePackageScoped(current, oldPackage, newPackage, oldPrefix, newPrefix)
                                else -> null
                            }
                            if (rewritten != null && rewritten != current) {
                                strings[idx] = rewritten
                            }
                        }
                    }
                }
            }
            pos += chunkSize
        }
    }

    /**
     * Point the `<application android:label>` attribute at [newLabel] (adding a string pool
     * entry when needed) instead of replacing every occurrence of "Rusty" in the pool.
     */
    private fun rewriteApplicationLabel(
        manifest: ByteArray,
        strings: MutableList<String>,
        startOffset: Int,
        newLabel: String,
    ) {
        val buf = ByteBuffer.wrap(manifest).order(ByteOrder.LITTLE_ENDIAN)
        var labelIndex = strings.indexOf(newLabel)
        if (labelIndex < 0) {
            labelIndex = strings.size
            strings.add(newLabel)
        }
        var found = false
        var pos = startOffset
        while (pos + 8 <= manifest.size) {
            val type = buf.getShort(pos).toInt() and 0xffff
            val headerSize = buf.getShort(pos + 2).toInt() and 0xffff
            val chunkSize = buf.getInt(pos + 4)
            if (chunkSize < 8 || pos + chunkSize > manifest.size) break
            if (type == 0x0102 && headerSize >= 16 && pos + headerSize + 20 <= manifest.size) {
                val ext = pos + headerSize
                val elementName = strings.getOrNull(buf.getInt(ext + 4))
                if (elementName == "application") {
                    val attrStart = buf.getShort(ext + 8).toInt() and 0xffff
                    val attrSize = buf.getShort(ext + 10).toInt() and 0xffff
                    val attrCount = buf.getShort(ext + 12).toInt() and 0xffff
                    if (attrSize >= 20) {
                        for (i in 0 until attrCount) {
                            val attr = ext + attrStart + i * attrSize
                            if (attr + 20 > manifest.size) break
                            val attrName = strings.getOrNull(buf.getInt(attr + 4))
                            if (attrName != "label") continue
                            buf.putInt(attr + 8, labelIndex)
                            buf.putShort(attr + 12, 8)
                            buf.put(attr + 14, 0)
                            buf.put(attr + 15, 0x03)
                            buf.putInt(attr + 16, labelIndex)
                            found = true
                        }
                    }
                }
            }
            pos += chunkSize
        }
        if (!found) {
            throw IllegalArgumentException("Manifest application label attribute not found")
        }
    }

    private fun rewritePackageScoped(
        value: String,
        oldPackage: String,
        newPackage: String,
        oldPrefix: String,
        newPrefix: String,
    ): String? = when {
        value == oldPackage -> newPackage
        value.startsWith(oldPrefix) -> newPrefix + value.removePrefix(oldPrefix)
        else -> null
    }

    private fun rewriteAuthorities(
        value: String,
        oldPackage: String,
        newPackage: String,
        oldPrefix: String,
        newPrefix: String,
    ): String? {
        val parts = value.split(';')
        var changed = false
        val rewritten = parts.map { part ->
            val next = rewritePackageScoped(part, oldPackage, newPackage, oldPrefix, newPrefix)
            if (next != null && next != part) {
                changed = true
                next
            } else {
                part
            }
        }.joinToString(";")
        return if (changed) rewritten else null
    }

    private fun decodeUtf8(data: ByteArray, start: Int): Pair<String, Int> {
        var pos = start
        var len1 = data[pos++].toInt() and 0xff
        if (len1 and 0x80 != 0) {
            len1 = ((len1 and 0x7f) shl 8) or (data[pos++].toInt() and 0xff)
        }
        var len2 = data[pos++].toInt() and 0xff
        if (len2 and 0x80 != 0) {
            len2 = ((len2 and 0x7f) shl 8) or (data[pos++].toInt() and 0xff)
        }
        val bytes = data.copyOfRange(pos, pos + len2)
        return String(bytes, Charsets.UTF_8) to (pos + len2 + 1)
    }

    private fun decodeUtf16(data: ByteArray, start: Int): Pair<String, Int> {
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        var pos = start
        var len = buf.getShort(pos).toInt() and 0xffff
        pos += 2
        if (len and 0x8000 != 0) {
            len = ((len and 0x7fff) shl 16) or (buf.getShort(pos).toInt() and 0xffff)
            pos += 2
        }
        val bytes = data.copyOfRange(pos, pos + len * 2)
        return String(bytes, Charsets.UTF_16LE) to (pos + len * 2 + 2)
    }

    private fun encodeUtf8(value: String, out: ByteArrayOutputStream) {
        val utf16Len = value.length
        val utf8 = value.toByteArray(Charsets.UTF_8)
        writeLen8(utf16Len, out)
        writeLen8(utf8.size, out)
        out.write(utf8)
        out.write(0)
    }

    private fun writeLen8(len: Int, out: ByteArrayOutputStream) {
        if (len < 0x80) {
            out.write(len)
        } else {
            out.write((len shr 8) or 0x80)
            out.write(len and 0xff)
        }
    }

    private fun encodeUtf16(value: String, out: ByteArrayOutputStream) {
        val units = value.toCharArray()
        if (units.size < 0x8000) {
            out.write(units.size and 0xff)
            out.write((units.size shr 8) and 0xff)
        } else {
            // Rare: use the long-length form.
            out.write(((units.size shr 16) or 0x8000) and 0xff)
            out.write((units.size shr 24) and 0xff)
            out.write(units.size and 0xff)
            out.write((units.size shr 8) and 0xff)
        }
        for (ch in units) {
            out.write(ch.code and 0xff)
            out.write((ch.code shr 8) and 0xff)
        }
        out.write(0)
        out.write(0)
    }
}
