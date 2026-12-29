package com.eggplant.fgo

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.bouncycastle.crypto.engines.RijndaelEngine
import org.bouncycastle.crypto.modes.CBCBlockCipher
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV

@Serializable
data class MasterPatchDict(
    val schema: Int,
    val tableFields: Map<String, Set<String>>,
    val strings: Map<String, String>,
    val voiceTemplates: Map<String, String> = emptyMap()
)

data class MasterPatchStats(
    val totalTables: Int,
    val patchedTables: Int,
    val replacedStrings: Int
)

/**
 * Streaming on-device text patcher for FGO JP Master Data (bfaa/77e36b48...).
 *
 * Patches ONLY matching string values inside known text fields of the user's own
 * live bfaa file, copying every other table and every non-string byte verbatim.
 * Peak memory stays bounded to a single chunk (<= ~22 MB) + the compact dictionary.
 */
object MasterDataPatcher {
    const val MASTER_REL = "bfaa/77e36b481d2d287a785300f98879bfa9"
    const val INDEX_REL = "bfaa/cfd0ddbb7e54f43c9ad8611729b968cf"
    const val PATCH_ENTRY = "master_patch.json.gz"

    private const val BLOCK_SIZE = 32
    private val B1 = "kzdMtpmzqCHAfx00saU1gIhTjYCuOD1JstqtisXsGYqRVcqrHRydj3k6vJCySu3g"
        .toByteArray(Charsets.US_ASCII)
    private val SK = ByteArray(32) { i -> B1[i * 2] }
    private val SIV = ByteArray(32) { i -> B1[i * 2 + 1] }
    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val TRAIL_NUM_RE = Regex("^(.*?)(\\s+(?:\\d+|[IVX]+|[０-９]+))$", RegexOption.DOT_MATCHES_ALL)
    private val json = Json { ignoreUnknownKeys = true }

    private fun newCipher(encrypt: Boolean): org.bouncycastle.crypto.modes.CBCModeCipher {
        val cipher = CBCBlockCipher.newInstance(RijndaelEngine(256))
        cipher.init(encrypt, ParametersWithIV(KeyParameter(SK), SIV))
        return cipher
    }

    private fun decryptFull(encrypted: ByteArray): ByteArray {
        require(encrypted.isNotEmpty() && encrypted.size % BLOCK_SIZE == 0) {
            "Invalid encrypted length ${encrypted.size}"
        }
        val cipher = newCipher(false)
        val out = ByteArray(encrypted.size)
        var off = 0
        while (off < encrypted.size) {
            cipher.processBlock(encrypted, off, out, off)
            off += BLOCK_SIZE
        }
        val pad = out.last().toInt() and 0xFF
        require(pad in 1..BLOCK_SIZE) { "Invalid PKCS7 pad value: $pad" }
        for (i in out.size - pad until out.size) {
            require((out[i].toInt() and 0xFF) == pad) { "Corrupt PKCS7 padding byte" }
        }
        return out.copyOf(out.size - pad)
    }

    /** Streaming Rijndael-256-CBC decrypting InputStream with strict PKCS#7 unpadding. */
    private class RijndaelDecryptStream(input: InputStream) : FilterInputStream(input) {
        private val cipher = newCipher(false)
        private val encBuf = ByteArray(BLOCK_SIZE)
        private val nextEncBuf = ByteArray(BLOCK_SIZE)
        private val decBuf = ByteArray(BLOCK_SIZE)
        private var decPos = 0
        private var decLen = 0
        private var eof = false
        private var primed = false
        private var hasNext = false

        private fun readBlock(dst: ByteArray): Boolean {
            var got = 0
            while (got < BLOCK_SIZE) {
                val n = `in`.read(dst, got, BLOCK_SIZE - got)
                if (n < 0) {
                    if (got == 0) return false
                    throw EOFException("Truncated Rijndael-256 block ($got/$BLOCK_SIZE)")
                }
                got += n
            }
            return true
        }

        private fun refill(): Boolean {
            if (eof) return false
            if (!primed) {
                primed = true
                if (!readBlock(encBuf)) {
                    throw EOFException("Empty MasterData stream")
                }
                hasNext = readBlock(nextEncBuf)
            } else if (!hasNext) {
                eof = true
                return false
            } else {
                System.arraycopy(nextEncBuf, 0, encBuf, 0, BLOCK_SIZE)
                hasNext = readBlock(nextEncBuf)
            }
            cipher.processBlock(encBuf, 0, decBuf, 0)
            if (!hasNext) {
                // Final block — strip & verify strict PKCS#7 padding
                val pad = decBuf[BLOCK_SIZE - 1].toInt() and 0xFF
                if (pad !in 1..BLOCK_SIZE) {
                    throw IllegalArgumentException("Invalid PKCS7 pad value: $pad")
                }
                for (i in BLOCK_SIZE - pad until BLOCK_SIZE) {
                    if ((decBuf[i].toInt() and 0xFF) != pad) {
                        throw IllegalArgumentException("Corrupt PKCS7 padding byte")
                    }
                }
                decLen = BLOCK_SIZE - pad
            } else {
                decLen = BLOCK_SIZE
            }
            decPos = 0
            return decLen > 0
        }

        override fun read(): Int {
            while (decPos >= decLen) {
                if (!refill()) return -1
            }
            return decBuf[decPos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (decPos >= decLen) {
                if (!refill()) return -1
            }
            val n = minOf(len, decLen - decPos)
            System.arraycopy(decBuf, decPos, b, off, n)
            decPos += n
            return n
        }
    }

    /** Streaming Rijndael-256-CBC encrypting OutputStream with PKCS#7 padding on close(). */
    private class RijndaelEncryptStream(output: OutputStream) : FilterOutputStream(output) {
        private val cipher = newCipher(true)
        private val inBuf = ByteArray(BLOCK_SIZE)
        private val outBuf = ByteArray(BLOCK_SIZE)
        private var pos = 0
        private var finished = false

        private fun flushBlock() {
            cipher.processBlock(inBuf, 0, outBuf, 0)
            out.write(outBuf, 0, BLOCK_SIZE)
            pos = 0
        }

        override fun write(b: Int) {
            inBuf[pos++] = b.toByte()
            if (pos == BLOCK_SIZE) flushBlock()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var i = off
            var rem = len
            while (rem > 0) {
                val space = BLOCK_SIZE - pos
                val take = minOf(space, rem)
                System.arraycopy(b, i, inBuf, pos, take)
                pos += take
                i += take
                rem -= take
                if (pos == BLOCK_SIZE) flushBlock()
            }
        }

        override fun close() {
            if (!finished) {
                finished = true
                val pad = BLOCK_SIZE - pos
                for (i in pos until BLOCK_SIZE) inBuf[i] = pad.toByte()
                flushBlock()
                out.flush()
            }
            super.close()
        }
    }

    /** Decrypts and parses bfaa/cfd0ddbb7e54f43c9ad8611729b968cf into the ordered table name list. */
    fun parseTableNames(rawIndexBytes: ByteArray): List<String> {
        val start = if (rawIndexBytes.size >= 3 &&
            rawIndexBytes[0] == UTF8_BOM[0] &&
            rawIndexBytes[1] == UTF8_BOM[1] &&
            rawIndexBytes[2] == UTF8_BOM[2]
        ) 3 else 0
        val b64 = String(rawIndexBytes, start, rawIndexBytes.size - start, Charsets.UTF_8).trim()
        val compressed = decryptFull(Base64.getDecoder().decode(b64))
        require(compressed.size >= 2) { "Truncated master index stream" }
        val inverted = if (compressed[0] == 'B'.code.toByte() && compressed[1] == 'Z'.code.toByte()) {
            BZip2CompressorInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
        } else {
            GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
        }
        val plain = ByteArray(inverted.size) { i -> (inverted[i].toInt() xor 0xFF).toByte() }
        val text = String(plain, Charsets.UTF_8).replace("\r\n", "\n")
        val nl = text.indexOf('\n')
        require(nl > 1 && text[0] == '~') { "Missing ~CRC32 header in master index" }
        val expectedCrc = text.substring(1, nl).trim().toLong()
        val body = text.substring(nl + 1)
        val actualCrc = CRC32().apply { update(body.toByteArray(Charsets.UTF_8)) }.value
        require(actualCrc == expectedCrc) {
            "Master index CRC32 mismatch: expected $expectedCrc, got $actualCrc"
        }
        val lines = body.trimEnd('\n').split('\n')
        require(lines.size > 2) { "Master index has no table entries" }
        return lines.drop(1).filter { it.isNotEmpty() }
    }

    fun loadPatchDict(gzBytes: ByteArray): MasterPatchDict {
        val text = GZIPInputStream(ByteArrayInputStream(gzBytes)).use {
            it.readBytes().toString(Charsets.UTF_8)
        }
        val dict = json.decodeFromString<MasterPatchDict>(text)
        require(dict.schema == 1) { "Unsupported master patch schema: ${dict.schema}" }
        return dict
    }

    private fun readUInt32LE(input: InputStream): Long {
        val b0 = input.read()
        if (b0 < 0) return -1L
        val b1 = input.read()
        val b2 = input.read()
        val b3 = input.read()
        if (b1 < 0 || b2 < 0 || b3 < 0) throw EOFException("Truncated chunk length prefix")
        return (b0.toLong() and 0xFF) or
            ((b1.toLong() and 0xFF) shl 8) or
            ((b2.toLong() and 0xFF) shl 16) or
            ((b3.toLong() and 0xFF) shl 24)
    }

    private fun writeUInt32LE(output: OutputStream, value: Int) {
        output.write(value and 0xFF)
        output.write((value ushr 8) and 0xFF)
        output.write((value ushr 16) and 0xFF)
        output.write((value ushr 24) and 0xFF)
    }

    private fun readFully(input: InputStream, dst: ByteArray) {
        var off = 0
        while (off < dst.size) {
            val n = input.read(dst, off, dst.size - off)
            if (n < 0) throw EOFException("Truncated chunk payload ($off/${dst.size})")
            off += n
        }
    }

    /**
     * Patches [liveBfaaFile] using [liveIndexFile] and [dict], writing the result to [outFile].
     * Throws on any format/integrity mismatch before touching any game file.
     */
    fun patchFile(
        liveBfaaFile: File,
        liveIndexFile: File,
        dict: MasterPatchDict,
        outFile: File,
        progress: (Float) -> Unit = {}
    ): MasterPatchStats {
        val tableNames = parseTableNames(liveIndexFile.readBytes())
        var tableIdx = 0
        var patchedTables = 0
        var replacedStrings = 0

        GZIPInputStream(BufferedInputStream(RijndaelDecryptStream(BufferedInputStream(liveBfaaFile.inputStream(), 65536)), 65536), 65536).use { gzin ->
            RijndaelEncryptStream(BufferedOutputStream(outFile.outputStream(), 65536)).use { encOut ->
                GZIPOutputStream(encOut, 65536).use { gzOut ->
                    while (true) {
                        val lenLong = readUInt32LE(gzin)
                        if (lenLong < 0L) break
                        require(lenLong in 0L..64L * 1024 * 1024) { "Unexpected chunk length: $lenLong" }
                        require(tableIdx < tableNames.size) { "Chunk count exceeds index table count (${tableNames.size})" }
                        val chunkBytes = ByteArray(lenLong.toInt())
                        readFully(gzin, chunkBytes)

                        val tableName = tableNames[tableIdx++]
                        val fields = dict.tableFields[tableName]
                        val finalBytes = if (fields != null && fields.isNotEmpty() && chunkBytes.isNotEmpty()) {
                            val rewriter = MsgPackRewriter(
                                chunk = chunkBytes,
                                isSvtVoice = (tableName == "mstSvtVoice"),
                                allowedFields = fields,
                                strings = dict.strings,
                                voiceTemplates = dict.voiceTemplates
                            )
                            val rewritten = rewriter.rewrite()
                            if (rewriter.replacements > 0) {
                                patchedTables++
                                replacedStrings += rewriter.replacements
                            }
                            rewritten
                        } else {
                            chunkBytes
                        }

                        writeUInt32LE(gzOut, finalBytes.size)
                        gzOut.write(finalBytes)
                        if (tableIdx % 25 == 0 || tableIdx == tableNames.size) {
                            progress(tableIdx.toFloat() / tableNames.size.toFloat())
                        }
                    }
                }
            }
        }

        require(tableIdx == tableNames.size) {
            "MasterData chunk count mismatch: read $tableIdx, index listed ${tableNames.size}"
        }
        return MasterPatchStats(
            totalTables = tableNames.size,
            patchedTables = patchedTables,
            replacedStrings = replacedStrings
        )
    }

    /**
     * Exact single-pass MsgPack token rewriter. Preserves every non-string value
     * byte-for-byte and only replaces map string values under [allowedFields].
     */
    private class MsgPackRewriter(
        private val chunk: ByteArray,
        private val isSvtVoice: Boolean,
        private val allowedFields: Set<String>,
        private val strings: Map<String, String>,
        private val voiceTemplates: Map<String, String>
    ) {
        private var pos = 0
        private val out = ByteArrayOutputStream(chunk.size + (chunk.size / 16))
        var replacements = 0

        fun rewrite(): ByteArray {
            copyValue(currentKey = null, inMapKey = false, nestedVoice = false)
            require(pos == chunk.size) { "Trailing bytes after MsgPack root: ${chunk.size - pos}" }
            return if (replacements == 0) chunk else out.toByteArray()
        }

        private fun u8(): Int = chunk[pos++].toInt() and 0xFF
        private fun u16(): Int = ((u8()) shl 8) or u8()
        private fun u32(): Int = (u8() shl 24) or (u8() shl 16) or (u8() shl 8) or u8()

        private fun copyRaw(start: Int, end: Int) {
            out.write(chunk, start, end - start)
        }

        private fun writeStr(s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            val len = bytes.size
            when {
                len <= 31 -> out.write(0xA0 or len)
                len <= 0xFF -> {
                    out.write(0xD9)
                    out.write(len)
                }
                len <= 0xFFFF -> {
                    out.write(0xDA)
                    out.write((len ushr 8) and 0xFF)
                    out.write(len and 0xFF)
                }
                else -> {
                    out.write(0xDB)
                    out.write((len ushr 24) and 0xFF)
                    out.write((len ushr 16) and 0xFF)
                    out.write((len ushr 8) and 0xFF)
                    out.write(len and 0xFF)
                }
            }
            out.write(bytes)
        }

        private fun lookupTranslation(orig: String, useVoiceTemplates: Boolean): String? {
            strings[orig]?.let { return it }
            if (useVoiceTemplates && voiceTemplates.isNotEmpty()) {
                val m = TRAIL_NUM_RE.matchEntire(orig)
                if (m != null) {
                    val base = m.groupValues[1]
                    val suffix = m.groupValues[2]
                    voiceTemplates[base]?.let { return it + suffix }
                }
                voiceTemplates[orig]?.let { return it }
            }
            return null
        }

        private fun copyValue(currentKey: String?, inMapKey: Boolean, nestedVoice: Boolean): String? {
            val start = pos
            val b = u8()
            when {
                b <= 0x7F || b >= 0xE0 -> { // positive/negative fixint
                    out.write(b)
                    return null
                }
                b in 0x80..0x8F -> { // fixmap
                    out.write(b)
                    copyMapEntries(b and 0x0F, nestedVoice || (isSvtVoice && currentKey == "scriptJson"))
                    return null
                }
                b in 0x90..0x9F -> { // fixarray
                    out.write(b)
                    val isScript = nestedVoice || (isSvtVoice && currentKey == "scriptJson")
                    repeat(b and 0x0F) { copyValue(currentKey, false, isScript) }
                    return null
                }
                b in 0xA0..0xBF -> { // fixstr
                    return handleString(start, b and 0x1F, currentKey, inMapKey, nestedVoice)
                }
                b == 0xC0 || b == 0xC2 || b == 0xC3 -> { // nil, false, true
                    out.write(b)
                    return null
                }
                b == 0xC4 -> { val len = u8(); pos += len; copyRaw(start, pos); return null } // bin8
                b == 0xC5 -> { val len = u16(); pos += len; copyRaw(start, pos); return null } // bin16
                b == 0xC6 -> { val len = u32(); pos += len; copyRaw(start, pos); return null } // bin32
                b == 0xC7 -> { val len = u8(); pos += 1 + len; copyRaw(start, pos); return null } // ext8
                b == 0xC8 -> { val len = u16(); pos += 1 + len; copyRaw(start, pos); return null } // ext16
                b == 0xC9 -> { val len = u32(); pos += 1 + len; copyRaw(start, pos); return null } // ext32
                b == 0xCA || b == 0xCE || b == 0xD2 -> { pos += 4; copyRaw(start, pos); return null } // f32, u32, i32
                b == 0xCB || b == 0xCF || b == 0xD3 -> { pos += 8; copyRaw(start, pos); return null } // f64, u64, i64
                b == 0xCC || b == 0xD0 -> { pos += 1; copyRaw(start, pos); return null } // u8, i8
                b == 0xCD || b == 0xD1 -> { pos += 2; copyRaw(start, pos); return null } // u16, i16
                b == 0xD4 -> { pos += 2; copyRaw(start, pos); return null } // fixext1
                b == 0xD5 -> { pos += 3; copyRaw(start, pos); return null } // fixext2
                b == 0xD6 -> { pos += 5; copyRaw(start, pos); return null } // fixext4
                b == 0xD7 -> { pos += 9; copyRaw(start, pos); return null } // fixext8
                b == 0xD8 -> { pos += 17; copyRaw(start, pos); return null } // fixext16
                b == 0xD9 -> return handleString(start, u8(), currentKey, inMapKey, nestedVoice) // str8
                b == 0xDA -> return handleString(start, u16(), currentKey, inMapKey, nestedVoice) // str16
                b == 0xDB -> return handleString(start, u32(), currentKey, inMapKey, nestedVoice) // str32
                b == 0xDC -> { // array16
                    val count = u16()
                    copyRaw(start, pos)
                    val isScript = nestedVoice || (isSvtVoice && currentKey == "scriptJson")
                    repeat(count) { copyValue(currentKey, false, isScript) }
                    return null
                }
                b == 0xDD -> { // array32
                    val count = u32()
                    copyRaw(start, pos)
                    val isScript = nestedVoice || (isSvtVoice && currentKey == "scriptJson")
                    repeat(count) { copyValue(currentKey, false, isScript) }
                    return null
                }
                b == 0xDE -> { // map16
                    val count = u16()
                    copyRaw(start, pos)
                    copyMapEntries(count, nestedVoice || (isSvtVoice && currentKey == "scriptJson"))
                    return null
                }
                b == 0xDF -> { // map32
                    val count = u32()
                    copyRaw(start, pos)
                    copyMapEntries(count, nestedVoice || (isSvtVoice && currentKey == "scriptJson"))
                    return null
                }
                else -> throw IllegalArgumentException("Unknown MsgPack tag: 0x${b.toString(16)}")
            }
        }

        private fun copyMapEntries(count: Int, nestedVoice: Boolean) {
            repeat(count) {
                val keyName = copyValue(currentKey = null, inMapKey = true, nestedVoice = nestedVoice)
                copyValue(currentKey = keyName, inMapKey = false, nestedVoice = nestedVoice)
            }
        }

        private fun handleString(
            start: Int,
            len: Int,
            currentKey: String?,
            inMapKey: Boolean,
            nestedVoice: Boolean
        ): String? {
            val strStart = pos
            pos += len
            if (inMapKey) {
                copyRaw(start, pos)
                return String(chunk, strStart, len, Charsets.UTF_8)
            }
            val shouldPatch = currentKey != null && currentKey in allowedFields &&
                (!isSvtVoice || nestedVoice)
            if (shouldPatch && len > 0) {
                val orig = String(chunk, strStart, len, Charsets.UTF_8)
                val repl = lookupTranslation(orig, useVoiceTemplates = isSvtVoice && nestedVoice)
                if (repl != null && repl != orig) {
                    writeStr(repl)
                    replacements++
                    return null
                }
            }
            copyRaw(start, pos)
            return null
        }
    }
}
