package org.rusty.app.export

import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** RSA key + self-signed certificate used to sign exported APKs on-device. */
class ExportKeys(
    val privateKey: PrivateKey,
    val publicKey: PublicKey,
    val certificateDer: ByteArray,
) {
    companion object {
        private const val KEY_FILE = "rusty-export.rsa.key"
        private const val PUB_FILE = "rusty-export.rsa.pub"
        private const val CERT_FILE = "rusty-export.cert.der"

        fun loadOrCreate(dir: File): ExportKeys {
            val keyFile = File(dir, KEY_FILE)
            val pubFile = File(dir, PUB_FILE)
            val certFile = File(dir, CERT_FILE)
            if (keyFile.isFile && pubFile.isFile && certFile.isFile) {
                return runCatching { load(keyFile, pubFile, certFile) }.getOrNull()
                    ?: createAndSave(dir, keyFile, pubFile, certFile)
            }
            return createAndSave(dir, keyFile, pubFile, certFile)
        }

        private fun load(keyFile: File, pubFile: File, certFile: File): ExportKeys {
            val factory = KeyFactory.getInstance("RSA")
            val privateKey = factory.generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            val publicKey = factory.generatePublic(X509EncodedKeySpec(pubFile.readBytes()))
            return ExportKeys(privateKey, publicKey, certFile.readBytes())
        }

        private fun createAndSave(
            dir: File,
            keyFile: File,
            pubFile: File,
            certFile: File,
        ): ExportKeys {
            dir.mkdirs()
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(2048, SecureRandom())
            val pair = generator.generateKeyPair()
            val cert = DerCertificate.selfSigned(
                publicKey = pair.public,
                privateKey = pair.private,
                commonName = "Rusty Export",
            )
            writeAtomic(keyFile, pair.private.encoded)
            writeAtomic(pubFile, pair.public.encoded)
            writeAtomic(certFile, cert)
            return ExportKeys(pair.private, pair.public, cert)
        }

        private fun writeAtomic(file: File, bytes: ByteArray) {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
        }
    }
}

/** Builds the minimal self-signed X.509 certificate Android needs for an APK signer. */
object DerCertificate {
    private val OID_CN = intArrayOf(2, 5, 4, 3)
    private val OID_RSA_ENCRYPTION = intArrayOf(1, 2, 840, 113549, 1, 1, 1)
    private val OID_SHA256_WITH_RSA = intArrayOf(1, 2, 840, 113549, 1, 1, 11)

    fun selfSigned(
        publicKey: PublicKey,
        privateKey: PrivateKey,
        commonName: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): ByteArray {
        val algorithm = Der.sequence(Der.oid(OID_SHA256_WITH_RSA), Der.nullValue())
        val name = Der.sequence(
            Der.set(
                Der.sequence(
                    Der.oid(OID_CN),
                    Der.utf8String(commonName),
                ),
            ),
        )
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US)
        cal.timeInMillis = nowMillis
        cal.add(Calendar.DAY_OF_YEAR, -1)
        val notBefore = Der.time(cal)
        cal.timeInMillis = nowMillis
        cal.add(Calendar.YEAR, 20)
        val notAfter = Der.time(cal)
        val serialBytes = ByteArray(16)
        SecureRandom().nextBytes(serialBytes)
        serialBytes[0] = (serialBytes[0].toInt() and 0x7f).toByte()
        if (serialBytes[0].toInt() == 0) serialBytes[0] = 1
        val serial = Der.integer(BigInteger(1, serialBytes))
        val spki = publicKey.encoded
        val tbs = Der.sequence(
            Der.explicit(0, Der.integer(BigInteger.valueOf(2))),
            serial,
            algorithm,
            name,
            Der.sequence(notBefore, notAfter),
            name,
            spki,
        )
        val signature = Signature.getInstance("SHA256withRSA")
        signature.initSign(privateKey)
        signature.update(tbs)
        val sig = signature.sign()
        return Der.sequence(tbs, algorithm, Der.bitString(sig))
    }

    private object Der {
        fun length(len: Int): ByteArray {
            if (len < 0x80) return byteArrayOf(len.toByte())
            val bytes = ByteArrayOutputStream()
            var v = len
            while (v > 0) {
                bytes.write(v and 0xff)
                v = v ushr 8
            }
            val raw = bytes.toByteArray().reversedArray()
            return byteArrayOf((0x80 or raw.size).toByte()) + raw
        }

        fun tlv(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            out.write(length(content.size))
            out.write(content)
            return out.toByteArray()
        }

        fun sequence(vararg parts: ByteArray): ByteArray = tlv(0x30, concat(parts))
        fun set(vararg parts: ByteArray): ByteArray = tlv(0x31, concat(parts))
        fun sequence(parts: List<ByteArray>): ByteArray = tlv(0x30, concat(parts.toTypedArray()))

        fun concat(parts: Array<out ByteArray>): ByteArray {
            val out = ByteArrayOutputStream()
            for (p in parts) out.write(p)
            return out.toByteArray()
        }

        fun integer(value: BigInteger): ByteArray = tlv(0x02, value.toByteArray())
        fun nullValue(): ByteArray = byteArrayOf(0x05, 0x00)
        fun utf8String(value: String): ByteArray = tlv(0x0c, value.toByteArray(Charsets.UTF_8))
        fun oid(components: IntArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(components[0] * 40 + components[1])
            for (i in 2 until components.size) {
                var v = components[i]
                if (v == 0) {
                    out.write(0)
                    continue
                }
                val tmp = ArrayList<Int>()
                while (v > 0) {
                    tmp.add(v and 0x7f)
                    v = v ushr 7
                }
                for (j in tmp.indices.reversed()) {
                    var b = tmp[j]
                    if (j != 0) b = b or 0x80
                    out.write(b)
                }
            }
            return tlv(0x06, out.toByteArray())
        }

        fun bitString(bytes: ByteArray): ByteArray {
            val content = ByteArray(bytes.size + 1)
            content[0] = 0
            System.arraycopy(bytes, 0, content, 1, bytes.size)
            return tlv(0x03, content)
        }

        fun explicit(tagNumber: Int, content: ByteArray): ByteArray =
            tlv(0xa0 or (tagNumber and 0x1f), content)

        fun time(cal: Calendar): ByteArray {
            val utc = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val generalized = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val year = cal.get(Calendar.YEAR)
            return if (year in 1950..2049) {
                tlv(0x17, utc.format(cal.time).toByteArray(Charsets.US_ASCII))
            } else {
                tlv(0x18, generalized.format(cal.time).toByteArray(Charsets.US_ASCII))
            }
        }
    }
}

/**
 * Pure-Kotlin APK Signature Scheme v2 signer.
 *
 * Produces the same structure as Android's apksig: a ZIP with an APK Signing Block inserted
 * immediately before the Central Directory, signed with RSA PKCS#1 v1.5 + SHA-256 over the
 * chunked content digest of entries, Central Directory and EOCD.
 */
object ApkSigning {
    const val V2_BLOCK_ID = 0x7109871a
    const val SIG_ALGORITHM_RSA_PKCS1_SHA256 = 0x0103
    private const val CHUNK_SIZE = 1 shl 20
    private const val MAX_COMMENT = 0xffff

    fun signV2(unsignedZip: ByteArray, keys: ExportKeys): ByteArray {
        val eocdOffset = findEocd(unsignedZip)
        val buf = ByteBuffer.wrap(unsignedZip).order(ByteOrder.LITTLE_ENDIAN)
        val cdSize = buf.getInt(eocdOffset + 12)
        val cdOffset = buf.getInt(eocdOffset + 16)
        val commentLength = buf.getShort(eocdOffset + 20).toInt() and 0xffff
        val eocdSize = 22 + commentLength
        if (cdOffset < 0 || cdSize < 0 || cdOffset + cdSize != eocdOffset) {
            throw IllegalArgumentException("Invalid ZIP central directory layout")
        }
        val beforeCentral = unsignedZip.copyOfRange(0, cdOffset)
        val centralDir = unsignedZip.copyOfRange(cdOffset, eocdOffset)
        val eocd = unsignedZip.copyOfRange(eocdOffset, eocdOffset + eocdSize)
        setEocdCdOffset(eocd, beforeCentral.size)

        val digest = chunkedContentDigest(beforeCentral, centralDir, eocd)
        val publicKeyBytes = keys.publicKey.encoded
        val signedData = buildSignedData(digest, keys)
        val signatureBytes = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.privateKey)
            update(signedData)
            sign()
        }
        val signaturesPayload = ByteBuffer.allocate(12 + signatureBytes.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(8 + signatureBytes.size)
            .putInt(SIG_ALGORITHM_RSA_PKCS1_SHA256)
            .putInt(signatureBytes.size)
            .put(signatureBytes)
            .array()
        val signerBlock = concat(
            lengthPrefixed(signedData),
            lengthPrefixed(signaturesPayload),
            lengthPrefixed(publicKeyBytes),
        )
        val signersSequence = lengthPrefixed(signerBlock)
        val v2BlockValue = lengthPrefixed(signersSequence)
        val signingBlock = buildSigningBlock(V2_BLOCK_ID, v2BlockValue)

        val finalEocd = eocd.copyOf()
        setEocdCdOffset(finalEocd, beforeCentral.size + signingBlock.size)
        val out = ByteArray(beforeCentral.size + signingBlock.size + centralDir.size + finalEocd.size)
        System.arraycopy(beforeCentral, 0, out, 0, beforeCentral.size)
        System.arraycopy(signingBlock, 0, out, beforeCentral.size, signingBlock.size)
        System.arraycopy(centralDir, 0, out, beforeCentral.size + signingBlock.size, centralDir.size)
        System.arraycopy(finalEocd, 0, out, beforeCentral.size + signingBlock.size + centralDir.size, finalEocd.size)
        return out
    }

    private fun buildSignedData(contentDigest: ByteArray, keys: ExportKeys): ByteArray {
        val digestRecord = ByteBuffer.allocate(12 + contentDigest.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(8 + contentDigest.size)
            .putInt(SIG_ALGORITHM_RSA_PKCS1_SHA256)
            .putInt(contentDigest.size)
            .put(contentDigest)
            .array()
        val digestSequence = lengthPrefixed(digestRecord)
        val certSequence = lengthPrefixed(
            ByteBuffer.allocate(4 + keys.certificateDer.size)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(keys.certificateDer.size)
                .put(keys.certificateDer)
                .array(),
        )
        // Matches apksig's signed-data layout: digests, certificates, additional attributes,
        // and a trailing empty field kept by current apksig versions.
        return concat(digestSequence, certSequence, lengthPrefixed(ByteArray(0)), lengthPrefixed(ByteArray(0)))
    }

    private fun buildSigningBlock(blockId: Int, value: ByteArray): ByteArray {
        val pairSize = 4L + value.size
        val resultSize = 8L + 8L + 4L + value.size + 8L + 16L
        val blockSizeField = resultSize - 8L
        val out = ByteBuffer.allocate(resultSize.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        out.putLong(blockSizeField)
        out.putLong(pairSize)
        out.putInt(blockId)
        out.put(value)
        out.putLong(blockSizeField)
        out.put("APK Sig Block 42".toByteArray(Charsets.US_ASCII))
        return out.array()
    }

    private fun chunkedContentDigest(vararg sections: ByteArray): ByteArray {
        val chunkDigests = ByteArrayOutputStream()
        var chunkCount = 0
        for (section in sections) {
            var offset = 0
            while (offset < section.size) {
                val len = minOf(CHUNK_SIZE, section.size - offset)
                val md = MessageDigest.getInstance("SHA-256")
                md.update(0xa5.toByte())
                md.update(le32(len))
                md.update(section, offset, len)
                chunkDigests.write(md.digest())
                chunkCount++
                offset += len
            }
        }
        val md = MessageDigest.getInstance("SHA-256")
        md.update(0x5a.toByte())
        md.update(le32(chunkCount))
        md.update(chunkDigests.toByteArray())
        return md.digest()
    }

    private fun findEocd(zip: ByteArray): Int {
        if (zip.size < 22) throw IllegalArgumentException("ZIP too small")
        val min = maxOf(0, zip.size - 22 - MAX_COMMENT)
        var i = zip.size - 22
        while (i >= min) {
            if (zip[i] == 0x50.toByte() && zip[i + 1] == 0x4b.toByte() &&
                zip[i + 2] == 0x05.toByte() && zip[i + 3] == 0x06.toByte()
            ) {
                val commentLen = (zip[i + 20].toInt() and 0xff) or ((zip[i + 21].toInt() and 0xff) shl 8)
                if (i + 22 + commentLen == zip.size) return i
            }
            i--
        }
        throw IllegalArgumentException("ZIP End of Central Directory not found")
    }

    private fun setEocdCdOffset(eocd: ByteArray, offset: Int) {
        ByteBuffer.wrap(eocd).order(ByteOrder.LITTLE_ENDIAN).putInt(16, offset)
    }

    private fun lengthPrefixed(bytes: ByteArray): ByteArray {
        val out = ByteBuffer.allocate(4 + bytes.size).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(bytes.size)
        out.put(bytes)
        return out.array()
    }

    private fun le32(value: Int): ByteArray =
        byteArrayOf(
            (value and 0xff).toByte(),
            ((value shr 8) and 0xff).toByte(),
            ((value shr 16) and 0xff).toByte(),
            ((value shr 24) and 0xff).toByte(),
        )

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(parts.sumOf { it.size })
        for (part in parts) out.write(part)
        return out.toByteArray()
    }
}
