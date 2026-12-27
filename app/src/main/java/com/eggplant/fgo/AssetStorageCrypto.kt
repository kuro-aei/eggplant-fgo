package com.eggplant.fgo

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.bouncycastle.crypto.engines.RijndaelEngine
import org.bouncycastle.crypto.modes.CBCBlockCipher
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV

data class AssetRow(
    val lineIndex: Int,
    val downloaded: String,
    val group: String,
    val size: Long,
    val crc32: Long,
    val assetPath: String,
    val keyType: String?
)

data class AssetStorageDoc(
    val expectedCrc32: Long,
    val bodyLines: List<String>,
    val rowsByBin: Map<String, AssetRow>
)

/**
 * Exact on-device implementation of FGO JP's AssetStorage (d713/cfb1d36393fd67385e046b084b7cf7ed)
 * cryptography, checksum verification, and SHA-1 XOR 0xAA bundle filename hashing.
 */
object AssetStorageCrypto {
    private const val BLOCK_SIZE = 32
    private val B1 = "kzdMtpmzqCHAfx00saU1gIhTjYCuOD1JstqtisXsGYqRVcqrHRydj3k6vJCySu3g"
        .toByteArray(Charsets.US_ASCII)
    private val SK = ByteArray(32) { i -> B1[i * 2] }
    private val SIV = ByteArray(32) { i -> B1[i * 2 + 1] }
    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    fun shaBin(assetPath: String): String {
        val raw = "${assetPath.replace('/', '@')}.unity3d".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-1").digest(raw)
        val sb = StringBuilder(44)
        for (b in digest) {
            sb.append("%02x".format((b.toInt() xor 0xAA) and 0xFF))
        }
        sb.append(".bin")
        return sb.toString()
    }

    fun unsignedCrc32(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

    private fun rijndael256Cbc(encrypt: Boolean, input: ByteArray): ByteArray {
        require(input.isNotEmpty() && input.size % BLOCK_SIZE == 0) {
            "Input length ${input.size} is not a multiple of $BLOCK_SIZE"
        }
        val cipher = CBCBlockCipher.newInstance(RijndaelEngine(256))
        cipher.init(encrypt, ParametersWithIV(KeyParameter(SK), SIV))
        val out = ByteArray(input.size)
        var off = 0
        while (off < input.size) {
            cipher.processBlock(input, off, out, off)
            off += BLOCK_SIZE
        }
        return out
    }

    private fun pkcs7Pad(data: ByteArray): ByteArray {
        val pad = BLOCK_SIZE - (data.size % BLOCK_SIZE)
        val out = ByteArray(data.size + pad)
        System.arraycopy(data, 0, out, 0, data.size)
        for (i in data.size until out.size) out[i] = pad.toByte()
        return out
    }

    private fun pkcs7UnpadStrict(data: ByteArray): ByteArray {
        require(data.isNotEmpty() && data.size % BLOCK_SIZE == 0) { "Invalid padded length" }
        val pad = data.last().toInt() and 0xFF
        require(pad in 1..BLOCK_SIZE) { "Invalid PKCS7 pad value: $pad" }
        for (i in data.size - pad until data.size) {
            require((data[i].toInt() and 0xFF) == pad) { "Corrupt PKCS7 padding byte" }
        }
        return data.copyOf(data.size - pad)
    }

    private fun invertBytes(data: ByteArray): ByteArray =
        ByteArray(data.size) { i -> (data[i].toInt() xor 0xFF).toByte() }

    fun decrypt(rawBytes: ByteArray): AssetStorageDoc {
        val start = if (rawBytes.size >= 3 &&
            rawBytes[0] == UTF8_BOM[0] && rawBytes[1] == UTF8_BOM[1] && rawBytes[2] == UTF8_BOM[2]
        ) 3 else 0
        val b64Text = String(rawBytes, start, rawBytes.size - start, Charsets.UTF_8).trim()
        val encrypted = Base64.getDecoder().decode(b64Text)
        val compressed = pkcs7UnpadStrict(rijndael256Cbc(encrypt = false, input = encrypted))
        require(compressed.size >= 2) { "Truncated AssetStorage stream" }
        val inverted = if (compressed[0] == 'B'.code.toByte() && compressed[1] == 'Z'.code.toByte()) {
            BZip2CompressorInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
        } else {
            GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
        }
        val text = String(invertBytes(inverted), Charsets.UTF_8).replace("\r\n", "\n")
        val nl = text.indexOf('\n')
        require(nl > 1 && text[0] == '~') { "Missing ~CRC32 header in AssetStorage" }
        val expectedCrc = text.substring(1, nl).trim().toLong()
        val body = text.substring(nl + 1)
        val actualCrc = unsignedCrc32(body.toByteArray(Charsets.UTF_8))
        require(actualCrc == expectedCrc) {
            "AssetStorage CRC32 mismatch: expected $expectedCrc, got $actualCrc"
        }
        val bodyLines = body.trimEnd('\n').split('\n')
        return parseDoc(expectedCrc, bodyLines)
    }

    private fun parseDoc(crc32: Long, bodyLines: List<String>): AssetStorageDoc {
        val byBin = HashMap<String, AssetRow>(bodyLines.size)
        bodyLines.forEachIndexed { idx, line ->
            if (line.isEmpty() || line.startsWith("@")) return@forEachIndexed
            val parts = line.split(',')
            if (parts.size >= 5) {
                val size = parts[2].toLongOrNull() ?: return@forEachIndexed
                val crc = parts[3].toLongOrNull() ?: return@forEachIndexed
                val assetPath = parts[4]
                val keyType = parts.getOrNull(5)?.trim()?.takeIf { it.isNotEmpty() }
                byBin[shaBin(assetPath)] = AssetRow(
                    lineIndex = idx,
                    downloaded = parts[0],
                    group = parts[1],
                    size = size,
                    crc32 = crc,
                    assetPath = assetPath,
                    keyType = keyType
                )
            }
        }
        return AssetStorageDoc(crc32, bodyLines, byBin)
    }

    data class BundlePatch(val size: Long, val crc32: Long)

    fun applyPatches(doc: AssetStorageDoc, patches: Map<String, BundlePatch>): AssetStorageDoc {
        if (patches.isEmpty()) return doc
        val updated = doc.bodyLines.map { line ->
            if (line.isEmpty() || line.startsWith("@")) return@map line
            val parts = line.split(',').toMutableList()
            if (parts.size >= 5) {
                val patch = patches[parts[4]]
                if (patch != null) {
                    parts[0] = "1"
                    parts[2] = patch.size.toString()
                    parts[3] = patch.crc32.toString()
                    return@map parts.joinToString(",")
                }
            }
            line
        }
        val body = updated.joinToString("\n") + "\n"
        val newCrc = unsignedCrc32(body.toByteArray(Charsets.UTF_8))
        return parseDoc(newCrc, updated)
    }

    fun markDownloaded(doc: AssetStorageDoc, assetPaths: Set<String>): AssetStorageDoc {
        if (assetPaths.isEmpty()) return doc
        val updated = doc.bodyLines.map { line ->
            if (line.isEmpty() || line.startsWith("@")) return@map line
            val parts = line.split(',')
            if (parts.size >= 5 && parts[4] in assetPaths && parts[0] != "1") {
                "1," + line.substringAfter(',')
            } else {
                line
            }
        }
        val body = updated.joinToString("\n") + "\n"
        val newCrc = unsignedCrc32(body.toByteArray(Charsets.UTF_8))
        return parseDoc(newCrc, updated)
    }

    fun encrypt(doc: AssetStorageDoc): ByteArray {
        val body = doc.bodyLines.joinToString("\n") + "\n"
        val crc = unsignedCrc32(body.toByteArray(Charsets.UTF_8))
        val fullText = "~$crc\n$body"
        val inverted = invertBytes(fullText.toByteArray(Charsets.UTF_8))
        val compressed = ByteArrayOutputStream().apply {
            BZip2CompressorOutputStream(this, 9).use { it.write(inverted) }
        }.toByteArray()
        val encrypted = rijndael256Cbc(encrypt = true, input = pkcs7Pad(compressed))
        val b64 = Base64.getEncoder().encode(encrypted)
        return UTF8_BOM + b64
    }
}
