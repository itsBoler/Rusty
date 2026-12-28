package org.rusty.app.export

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ExportPackingTest {
    @Test
    fun renamePackageRewritesOnlyTheMatchingStringPoolEntry() {
        val manifest = buildManifest(
            listOf("org.rusty.app", "org.rusty.app.MainActivity", "Rusty"),
            utf8 = true,
        )
        val renamed = BinaryManifest.renamePackage(manifest, "org.rusty.app", "org.rusty.export.demo.h12345678")
        val strings = readStrings(renamed)
        assertEquals(
            listOf("org.rusty.export.demo.h12345678", "org.rusty.app.MainActivity", "Rusty"),
            strings,
        )
        // The XML header size must reflect the new pool length and the trailing chunk survives.
        val buf = ByteBuffer.wrap(renamed).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(renamed.size, buf.getInt(4))
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03, 0x04), renamed.copyOfRange(renamed.size - 4, renamed.size))
        val roundTrip = BinaryManifest.renamePackage(
            renamed,
            "org.rusty.export.demo.h12345678",
            "org.rusty.app",
        )
        assertEquals(listOf("org.rusty.app", "org.rusty.app.MainActivity", "Rusty"), readStrings(roundTrip))

        val missing = runCatching { BinaryManifest.renamePackage(manifest, "no.such.pkg", "x.y") }
        assertTrue(missing.isFailure)
    }

    @Test
    fun renamePackageRewritesRealMergedManifestAuthoritiesAndPermissions() {
        val manifest = javaClass.getResourceAsStream("/export/merged-AndroidManifest.xml")
            ?.use { it.readBytes() }
            ?: error("missing real merged manifest fixture")
        val newPackage = "org.rusty.export.real.h01234567"
        val renamed = BinaryManifest.renamePackage(manifest, "org.rusty.app", newPackage)
        val strings = readStrings(renamed)
        assertTrue(newPackage in strings)
        assertTrue("$newPackage.androidx-startup" in strings)
        assertTrue("$newPackage.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" in strings)
        assertFalse(strings.any { it == "org.rusty.app" })
        assertFalse(strings.any { it == "org.rusty.app.androidx-startup" })
        assertFalse(strings.any { it == "org.rusty.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" })
        // App class names must keep resolving under the original package.
        for (suffix in listOf(
            "MainActivity",
            "RustyApp",
            "BuildService",
            "GraphicsActivity",
            "HeadlessGraphicsService",
            "graphics.GraphicsSessionService",
            "mcp.McpService",
        )) {
            assertTrue("missing class org.rusty.app.$suffix", "org.rusty.app.$suffix" in strings)
        }
        val buf = ByteBuffer.wrap(renamed).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(renamed.size, buf.getInt(4))
    }

    @Test
    fun renamePackageRewritesApplicationLabelAttributeOnly() {
        val manifest = javaClass.getResourceAsStream("/export/merged-AndroidManifest.xml")
            ?.use { it.readBytes() }
            ?: error("missing real merged manifest fixture")
        val newPackage = "org.rusty.export.label.h12345678"
        val renamed = BinaryManifest.renamePackage(
            manifest,
            "org.rusty.app",
            newPackage,
            newLabel = "My Game",
        )
        assertEquals("My Game", readApplicationLabel(renamed))
        val strings = readStrings(renamed)
        assertTrue("new label missing from string pool", "My Game" in strings)
        assertTrue("old Rusty string must not be globally replaced", "Rusty" in strings)
        assertEquals(newPackage, readPackageAttribute(renamed))
    }

    @Test
    fun renamePackageSupportsUtf16StringPools() {
        val manifest = buildManifest(listOf("org.rusty.app", "Main"), utf8 = false)
        val renamed = BinaryManifest.renamePackage(manifest, "org.rusty.app", "org.rusty.export.x.habcdef01")
        assertEquals(listOf("org.rusty.export.x.habcdef01", "Main"), readStrings(renamed))
    }

    @Test
    fun packageNameIsValidAndDeterministic() {
        val name = ProjectExporter.exportPackageName("My Game 2026!")
        assertTrue(name.startsWith("org.rusty.export."))
        assertTrue(name.split('.').all { it.isNotEmpty() && it.first().isLetter() && it.all { c -> c.isLetterOrDigit() || c == '_' } })
        assertEquals(name, ProjectExporter.exportPackageName("My Game 2026!"))
        assertTrue(ProjectExporter.exportPackageName("123").split('.').all { it.first().isLetter() })
    }

    @Test
    fun selfSignedCertificateParsesAndKeysPersist() {
        val dir = Files.createTempDirectory("rusty-export-keys").toFile()
        try {
            val keys = ExportKeys.loadOrCreate(dir)
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(keys.certificateDer.inputStream())
            assertNotNull(cert)
            assertArrayEquals(keys.publicKey.encoded, cert.publicKey.encoded)
            val again = ExportKeys.loadOrCreate(dir)
            assertArrayEquals(keys.certificateDer, again.certificateDer)
            assertArrayEquals(keys.publicKey.encoded, again.publicKey.encoded)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun signsZipWithValidV2BlockAndVerifiesWithApksignerWhenAvailable() {
        val manifest = BinaryManifest.renamePackage(
            minimalAndroidManifest(),
            "org.rusty.app",
            "org.rusty.export.signed.h12345678",
        )
        val unsigned = UnsignedZipWriter().apply {
            add("AndroidManifest.xml", manifest, stored = false, timeMs = 1_700_000_000_000L, align = 4)
            add("hello.txt", "hello signed apk".toByteArray(), stored = false, timeMs = 1_700_000_000_000L, align = 4)
            add("lib/arm64-v8a/libproject.so", ByteArray(4096) { it.toByte() }, stored = true, timeMs = 1_700_000_000_000L, align = 4096)
        }.finish()
        val dir = Files.createTempDirectory("rusty-export-sign").toFile()
        try {
            val keys = ExportKeys.loadOrCreate(File(dir, "keys"))
            val signed = ApkSigning.signV2(unsigned, keys)
            assertTrue(signed.size > unsigned.size)
            verifyV2(signed, keys.publicKey.encoded)

            // ZipFile must still read the entries through the signing block.
            val apk = File(dir, "test.apk").apply { writeBytes(signed) }
            ZipFile(apk).use { zip ->
                assertNotNull(zip.getEntry("hello.txt"))
                assertEquals(
                    "hello signed apk",
                    zip.getInputStream(zip.getEntry("hello.txt")).readBytes().toString(Charsets.UTF_8),
                )
            }

            val apksigner = findApksigner()
            if (apksigner != null) {
                val proc = ProcessBuilder(
                    apksigner.absolutePath,
                    "verify",
                    "--verbose",
                    "--print-certs",
                    "--min-sdk-version",
                    "28",
                    "--max-sdk-version",
                    "35",
                    apk.absolutePath,
                ).redirectErrorStream(true).start()
                val output = proc.inputStream.readBytes().toString(Charsets.UTF_8)
                val code = proc.waitFor()
                assertEquals("apksigner failed:\n$output", 0, code)
            } else {
                println("apksigner not found; skipping external verification")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun exportMetaRoundTripsJson() {
        val meta = ExportMeta("graphics", "Scene", "libproject.so", "org.rusty.export.scene.h1")
        assertEquals(meta, ExportMeta.fromJson(meta.toJson()))
        assertEquals("terminal", ExportMeta.fromJson("{}").kind)
    }

    /** Minimal independent verifier for the structures produced by [ApkSigning]. */
    private fun verifyV2(apk: ByteArray, expectedPublicKey: ByteArray) {
        val buf = ByteBuffer.wrap(apk).order(ByteOrder.LITTLE_ENDIAN)
        var eocd = apk.size - 22
        while (eocd >= 0 && buf.getInt(eocd) != 0x06054b50) eocd--
        assertTrue(eocd >= 0)
        val cdOffset = buf.getInt(eocd + 16)
        val blockSize = buf.getLong(cdOffset - 24).toInt()
        assertEquals("APK Sig Block 42", String(apk, cdOffset - 16, 16, Charsets.US_ASCII))
        val blockStart = cdOffset - blockSize - 8
        assertEquals(blockSize, buf.getLong(blockStart).toInt())
        val pairSize = buf.getLong(blockStart + 8).toInt()
        val pairId = buf.getInt(blockStart + 16)
        assertEquals(ApkSigning.V2_BLOCK_ID, pairId)
        assertEquals(4 + (pairSize - 4), 4 + pairSize - 4)
        val value = apk.copyOfRange(blockStart + 20, blockStart + 8 + blockSize - 24)
        val valueBuf = ByteBuffer.wrap(value).order(ByteOrder.LITTLE_ENDIAN)
        val signers = slice(valueBuf)
        val signer = slice(signers)
        val signedData = sliceBytes(signer)
        val signatures = slice(signer)
        val publicKey = sliceBytes(signer)
        assertArrayEquals(expectedPublicKey, publicKey)
        val sig = slice(signatures)
        assertEquals(ApkSigning.SIG_ALGORITHM_RSA_PKCS1_SHA256, sig.int)
        val sigBytes = sliceBytes(sig)
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(java.security.KeyFactory.getInstance("RSA")
            .generatePublic(java.security.spec.X509EncodedKeySpec(publicKey)))
        verifier.update(signedData)
        assertTrue(verifier.verify(sigBytes))

        // Parse signed data and verify the content digest independently.
        val signedBuf = ByteBuffer.wrap(signedData).order(ByteOrder.LITTLE_ENDIAN)
        val digests = slice(signedBuf)
        val certificates = slice(signedBuf)
        val digestRecord = slice(digests)
        assertEquals(ApkSigning.SIG_ALGORITHM_RSA_PKCS1_SHA256, digestRecord.int)
        val expectedDigest = sliceBytes(digestRecord)
        val certBytes = sliceBytes(certificates)
        val parsedCert = CertificateFactory.getInstance("X.509").generateCertificate(certBytes.inputStream())
        assertArrayEquals(expectedPublicKey, parsedCert.publicKey.encoded)

        val before = apk.copyOfRange(0, blockStart)
        val central = apk.copyOfRange(cdOffset, eocd)
        val eocdBytes = apk.copyOfRange(eocd, apk.size)
        ByteBuffer.wrap(eocdBytes).order(ByteOrder.LITTLE_ENDIAN).putInt(16, blockStart)
        val actualDigest = chunkDigest(before, central, eocdBytes)
        assertArrayEquals(expectedDigest, actualDigest)
    }

    private fun slice(buf: ByteBuffer): ByteBuffer {
        val len = buf.int
        val bytes = ByteArray(len)
        buf.get(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun sliceBytes(buf: ByteBuffer): ByteArray {
        val len = buf.int
        val bytes = ByteArray(len)
        buf.get(bytes)
        return bytes
    }

    private fun chunkDigest(vararg sections: ByteArray): ByteArray {
        val chunks = ByteArrayOutputStream()
        var count = 0
        for (section in sections) {
            var offset = 0
            while (offset < section.size) {
                val len = minOf(1 shl 20, section.size - offset)
                val md = MessageDigest.getInstance("SHA-256")
                md.update(0xa5.toByte())
                md.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(len).array())
                md.update(section, offset, len)
                chunks.write(md.digest())
                count++
                offset += len
            }
        }
        val md = MessageDigest.getInstance("SHA-256")
        md.update(0x5a.toByte())
        md.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(count).array())
        md.update(chunks.toByteArray())
        return md.digest()
    }

    private fun findApksigner(): File? {
        val roots = listOfNotNull(
            System.getenv("ANDROID_HOME"),
            System.getenv("ANDROID_SDK_ROOT"),
            System.getProperty("android.home"),
        ).map { File(it) }
        for (root in roots) {
            val tools = File(root, "build-tools")
            if (!tools.isDirectory) continue
            val candidates = tools.listFiles()?.sortedByDescending { it.name }.orEmpty()
            for (dir in candidates) {
                for (name in listOf("apksigner", "apksigner.bat")) {
                    val f = File(dir, name)
                    if (f.isFile) return f
                }
            }
        }
        return null
    }

    /** Minimal valid binary AndroidManifest.xml: <manifest package="org.rusty.app"/> */
    private fun minimalAndroidManifest(): ByteArray {
        val strings = listOf("manifest", "package", "org.rusty.app")
        val data = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for (i in strings.indices) {
            offsets[i] = data.size()
            val s = strings[i]
            writeLen8(s.length, data)
            val bytes = s.toByteArray(Charsets.UTF_8)
            writeLen8(bytes.size, data)
            data.write(bytes)
            data.write(0)
        }
        while (data.size() % 4 != 0) data.write(0)
        val dataBytes = data.toByteArray()
        val headerSize = 28
        val stringsStart = headerSize + strings.size * 4
        val poolSize = stringsStart + dataBytes.size
        val pool = ByteArray(poolSize)
        val pb = ByteBuffer.wrap(pool).order(ByteOrder.LITTLE_ENDIAN)
        pb.putShort(0, 0x0001)
        pb.putShort(2, headerSize.toShort())
        pb.putInt(4, poolSize)
        pb.putInt(8, strings.size)
        pb.putInt(12, 0)
        pb.putInt(16, 0x100)
        pb.putInt(20, stringsStart)
        pb.putInt(24, 0)
        for (i in offsets.indices) pb.putInt(headerSize + i * 4, offsets[i])
        System.arraycopy(dataBytes, 0, pool, stringsStart, dataBytes.size)
        val resMap = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0180).putShort(8).putInt(8).array()
        // StartElement <manifest package="org.rusty.app">
        val attr = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(-1) // no namespace
            .putInt(1) // "package"
            .putInt(2) // raw value index
            .putShort(8).put(0).put(0x03) // typed value: string
            .putInt(2) // string index
            .array()
        val startExt = ByteBuffer.allocate(20 + attr.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(-1).putInt(0) // ns, "manifest"
            .putShort(20).putShort(20).putShort(1) // attrStart, attrSize, attrCount
            .putShort(0).putShort(0).putShort(0)
            .put(attr)
            .array()
        val start = ByteBuffer.allocate(16 + startExt.size).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0102).putShort(16).putInt(16 + startExt.size)
            .putInt(1).putInt(0)
            .put(startExt)
            .array()
        val end = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0103).putShort(16).putInt(24)
            .putInt(1).putInt(0).putInt(-1).putInt(0)
            .array()
        val body = pool + resMap + start + end
        val total = 8 + body.size
        val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0003).putShort(8).putInt(total)
            .array()
        return header + body
    }

    private fun readPackageAttribute(manifest: ByteArray): String? =
        readAttribute(manifest, "manifest", "package")

    private fun readApplicationLabel(manifest: ByteArray): String? =
        readAttribute(manifest, "application", "label")

    private fun readAttribute(manifest: ByteArray, element: String, attribute: String): String? {
        val strings = readStrings(manifest)
        val buf = ByteBuffer.wrap(manifest).order(ByteOrder.LITTLE_ENDIAN)
        val poolSize = buf.getInt(12)
        var pos = 8 + poolSize
        while (pos + 8 <= manifest.size) {
            val type = buf.getShort(pos).toInt() and 0xffff
            val headerSize = buf.getShort(pos + 2).toInt() and 0xffff
            val chunkSize = buf.getInt(pos + 4)
            if (chunkSize < 8 || pos + chunkSize > manifest.size) break
            if (type == 0x0102 && headerSize >= 16) {
                val ext = pos + headerSize
                val elementName = strings.getOrNull(buf.getInt(ext + 4))
                if (elementName == element) {
                    val attrStart = buf.getShort(ext + 8).toInt() and 0xffff
                    val attrSize = buf.getShort(ext + 10).toInt() and 0xffff
                    val attrCount = buf.getShort(ext + 12).toInt() and 0xffff
                    for (i in 0 until attrCount) {
                        val attr = ext + attrStart + i * attrSize
                        if (attr + 20 > manifest.size) break
                        val attrName = strings.getOrNull(buf.getInt(attr + 4))
                        if (attrName != attribute) continue
                        val raw = buf.getInt(attr + 8)
                        if (raw >= 0 && raw < strings.size) return strings[raw]
                        val dataType = buf.get(attr + 15).toInt() and 0xff
                        val data = buf.getInt(attr + 16)
                        if (dataType == 0x03 && data >= 0 && data < strings.size) return strings[data]
                    }
                }
            }
            pos += chunkSize
        }
        return null
    }

    private fun buildManifest(strings: List<String>, utf8: Boolean): ByteArray {
        val headerSize = 28
        val offsetsStart = headerSize
        val dataStart = headerSize + strings.size * 4
        val data = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for (i in strings.indices) {
            offsets[i] = data.size()
            val s = strings[i]
            if (utf8) {
                writeLen8(s.length, data)
                val bytes = s.toByteArray(Charsets.UTF_8)
                writeLen8(bytes.size, data)
                data.write(bytes)
                data.write(0)
            } else {
                data.write(s.length and 0xff)
                data.write((s.length shr 8) and 0xff)
                for (ch in s) {
                    data.write(ch.code and 0xff)
                    data.write((ch.code shr 8) and 0xff)
                }
                data.write(0)
                data.write(0)
            }
        }
        while (data.size() % 4 != 0) data.write(0)
        val dataBytes = data.toByteArray()
        val poolSize = dataStart + dataBytes.size
        val pool = ByteArray(poolSize)
        val pb = ByteBuffer.wrap(pool).order(ByteOrder.LITTLE_ENDIAN)
        pb.putShort(0, 0x0001)
        pb.putShort(2, headerSize.toShort())
        pb.putInt(4, poolSize)
        pb.putInt(8, strings.size)
        pb.putInt(12, 0)
        pb.putInt(16, if (utf8) 0x100 else 0)
        pb.putInt(20, dataStart)
        pb.putInt(24, 0)
        for (i in offsets.indices) pb.putInt(offsetsStart + i * 4, offsets[i])
        System.arraycopy(dataBytes, 0, pool, dataStart, dataBytes.size)
        val rest = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val total = 8 + poolSize + rest.size
        val out = ByteArray(total)
        val ob = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        ob.putShort(0, 0x0003)
        ob.putShort(2, 8)
        ob.putInt(4, total)
        System.arraycopy(pool, 0, out, 8, pool.size)
        System.arraycopy(rest, 0, out, 8 + pool.size, rest.size)
        return out
    }

    private fun writeLen8(len: Int, out: ByteArrayOutputStream) {
        if (len < 0x80) out.write(len) else {
            out.write((len shr 8) or 0x80)
            out.write(len and 0xff)
        }
    }

    private fun readStrings(manifest: ByteArray): List<String> {
        val buf = ByteBuffer.wrap(manifest).order(ByteOrder.LITTLE_ENDIAN)
        val pool = 8
        val headerSize = buf.getShort(pool + 2).toInt() and 0xffff
        val count = buf.getInt(pool + 8)
        val flags = buf.getInt(pool + 16)
        val stringsStart = buf.getInt(pool + 20)
        val utf8 = flags and 0x100 != 0
        val out = ArrayList<String>()
        for (i in 0 until count) {
            val off = buf.getInt(pool + headerSize + i * 4)
            var pos = pool + stringsStart + off
            if (utf8) {
                var len1 = manifest[pos++].toInt() and 0xff
                if (len1 and 0x80 != 0) len1 = ((len1 and 0x7f) shl 8) or (manifest[pos++].toInt() and 0xff)
                var len2 = manifest[pos++].toInt() and 0xff
                if (len2 and 0x80 != 0) len2 = ((len2 and 0x7f) shl 8) or (manifest[pos++].toInt() and 0xff)
                out.add(String(manifest.copyOfRange(pos, pos + len2), Charsets.UTF_8))
            } else {
                var len = buf.getShort(pos).toInt() and 0xffff
                pos += 2
                if (len and 0x8000 != 0) {
                    len = ((len and 0x7fff) shl 16) or (buf.getShort(pos).toInt() and 0xffff)
                    pos += 2
                }
                out.add(String(manifest.copyOfRange(pos, pos + len * 2), Charsets.UTF_16LE))
            }
        }
        return out
    }
}
