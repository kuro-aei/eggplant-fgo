package com.eggplant.fgo

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AssetStorageCryptoTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun shaBinMatchesVerifiedLiveVectors() {
        assertEquals(
            "9e50ee18bd383b64a1b30e62487781c4e18da2e0.bin",
            AssetStorageCrypto.shaBin("ScriptActionEncrypt/04")
        )
        assertEquals(
            "dca92fa59826ec3eda2427d14594fd6f4e5bdb5a.bin",
            AssetStorageCrypto.shaBin("ScriptActionEncrypt/05")
        )
    }

    @Test fun roundTripEncryptDecryptAndMarkDownloaded() {
        val sampleLines = listOf(
            "@FgoDataVersion0066,20160420_1,20261223_01:07",
            "0,DATA0,2568480,1092655120,ScriptActionEncrypt/04,411e79",
            "0,DATA0,222208,3613641386,ScriptActionEncrypt/05,c01c5f"
        )
        val body = sampleLines.joinToString("\n") + "\n"
        val initialCrc = AssetStorageCrypto.unsignedCrc32(body.toByteArray(Charsets.UTF_8))
        val initialDoc = AssetStorageDoc(initialCrc, sampleLines, emptyMap())

        val encrypted = AssetStorageCrypto.encrypt(initialDoc)
        // Must start with UTF-8 BOM
        assertEquals(0xEF.toByte(), encrypted[0])
        assertEquals(0xBB.toByte(), encrypted[1])
        assertEquals(0xBF.toByte(), encrypted[2])

        val decoded = AssetStorageCrypto.decrypt(encrypted)
        assertEquals(initialCrc, decoded.expectedCrc32)
        assertEquals(sampleLines, decoded.bodyLines)
        assertEquals(2, decoded.rowsByBin.size)
        val row04 = decoded.rowsByBin["9e50ee18bd383b64a1b30e62487781c4e18da2e0.bin"]!!
        assertEquals("0", row04.downloaded)
        assertEquals(2568480L, row04.size)
        assertEquals(1092655120L, row04.crc32)
        assertEquals("411e79", row04.keyType)

        // Flip ONLY col0 for 04, leaving 05 untouched and updating ~CRC32
        val updated = AssetStorageCrypto.markDownloaded(decoded, setOf("ScriptActionEncrypt/04"))
        val reDecoded = AssetStorageCrypto.decrypt(AssetStorageCrypto.encrypt(updated))
        assertNotEquals(initialCrc, reDecoded.expectedCrc32)
        assertEquals("1,DATA0,2568480,1092655120,ScriptActionEncrypt/04,411e79", reDecoded.bodyLines[1])
        assertEquals("0,DATA0,222208,3613641386,ScriptActionEncrypt/05,c01c5f", reDecoded.bodyLines[2])
    }

    @Test fun patchInstallerMarksDownloadedPreservingSizeAndCrcAndSkipsUnknownBundles() {
        val bin04Data = "patched-story-04-exact-match".toByteArray()
        val bin05LargerData = "patched-story-05-larger-than-original-bundle-bytes".toByteArray()
        val unknownBinData = "unknown-bundle-not-in-index".toByteArray()
        val crc04 = CRC32().apply { update(bin04Data) }.value
        val bin04Name = AssetStorageCrypto.shaBin("ScriptActionEncrypt/04")
        val bin05Name = AssetStorageCrypto.shaBin("ScriptActionEncrypt/05")
        val unknownBinName = "0".repeat(40) + ".bin"

        val liveLines = listOf(
            "@FgoDataVersion0066,20160420_1,20261223_01:07",
            "0,DATA0,${bin04Data.size},$crc04,ScriptActionEncrypt/04,411e79",
            "0,DATA0,10,123456,ScriptActionEncrypt/05,c01c5f"
        )
        val liveBody = liveLines.joinToString("\n") + "\n"
        val liveEncrypted = AssetStorageCrypto.encrypt(
            AssetStorageDoc(AssetStorageCrypto.unsignedCrc32(liveBody.toByteArray()), liveLines, emptyMap())
        )

        // Build test ZIP containing exact 04, larger 05, unknown bundle, AND a stale cfb1d363 that MUST be ignored!
        val zipFile = temp.newFile("story_test.zip")
        ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("d713/$bin04Name")); zos.write(bin04Data); zos.closeEntry()
            zos.putNextEntry(ZipEntry("d713/$bin05Name")); zos.write(bin05LargerData); zos.closeEntry()
            zos.putNextEntry(ZipEntry("d713/$unknownBinName")); zos.write(unknownBinData); zos.closeEntry()
            zos.putNextEntry(ZipEntry("d713/cfb1d36393fd67385e046b084b7cf7ed"))
            zos.write("stale-index-must-be-ignored".toByteArray()); zos.closeEntry()
        }

        val gameFiles = mutableMapOf("d713/cfb1d36393fd67385e046b084b7cf7ed" to liveEncrypted)
        val fakeAccess = object : PrivilegedFileAccess {
            override fun capture(stage: File) = true
            override fun restoreSnapshot(stage: File, digests: String) = true
            override fun copyFromGame(relativePath: String, stage: File, stageName: String): Boolean {
                val bytes = gameFiles[relativePath] ?: return false
                File(stage, stageName).writeBytes(bytes)
                return true
            }
            override fun applyStage(stage: File, entries: List<StagedInstallEntry>): Boolean {
                for (e in entries) {
                    val f = File(stage, e.stageName)
                    assertEquals(e.sha256, f.sha256())
                    gameFiles[e.relativeGamePath] = f.readBytes()
                }
                return true
            }
            override fun close() = Unit
        }

        val outcome = PatchInstaller(temp.newFolder("ext_cache")).installZip(Pack.STORY, zipFile, fakeAccess)
        assertEquals(2, outcome.installedCount)
        assertEquals(1, outcome.skippedCount)
        assertEquals(setOf("d713/$bin04Name", "d713/$bin05Name"), outcome.installedStoryBins)
        assertArrayEquals(bin04Data, gameFiles["d713/$bin04Name"])
        assertArrayEquals(bin05LargerData, gameFiles["d713/$bin05Name"])
        assertNull(gameFiles["d713/$unknownBinName"])

        val updatedDoc = AssetStorageCrypto.decrypt(gameFiles["d713/cfb1d36393fd67385e046b084b7cf7ed"]!!)
        assertEquals("1,DATA0,${bin04Data.size},$crc04,ScriptActionEncrypt/04,411e79", updatedDoc.bodyLines[1])
        assertEquals("1,DATA0,10,123456,ScriptActionEncrypt/05,c01c5f", updatedDoc.bodyLines[2])
    }
}
