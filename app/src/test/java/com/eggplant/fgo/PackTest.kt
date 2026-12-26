package com.eggplant.fgo

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackTest {
    @get:Rule val temp = TemporaryFolder()
    private val release = Release("3.10", "https://github.com/example/eggplant/releases/download/v3.10/ui.zip")
    private val bundle = "d713/" + "1".repeat(40) + ".bin"
    private val index = "d713/cfb1d36393fd67385e046b084b7cf7ed"

    @Test fun exampleManifestMatchesSchema() {
        val sample = Json.decodeFromString<PackManifest>(File("../manifest.json").readText())
        sample.uiPack.validate()
        sample.storyPack.validate()
        assertEquals("3.6", sample[Pack.UI].version)
        assertEquals("1.0", sample[Pack.STORY].version)
    }

    @Test fun numericVersionOrder() {
        assertTrue(release.newerThan("3.9"))
        assertFalse(release.newerThan("3.10.0"))
        assertFalse(release.newerThan("4"))
        assertFalse(release.newerThan("3.10.1"))
    }

    @Test fun rejectsUnsafeLocationsAndMalformedValues() {
        for (bad in listOf(
            release.copy(url = release.url.replace("https", "http")),
            release.copy(url = release.url.replace("github.com", "github.com.example.org")),
            release.copy(url = release.url.replace("releases", "uploads")),
            release.copy(sha256 = "0".repeat(63)),
            release.copy(version = "v4")
        )) assertThrows(IllegalArgumentException::class.java) { bad.validate() }
    }

    private fun fixture(body: ByteArray, code: Int = 200): ManifestRepository {
        val client = OkHttpClient.Builder().addInterceptor {
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(body.toResponseBody()).build()
        }.build()
        return ManifestRepository(client)
    }

    @Test fun streamProgressAndSha256() {
        val source = temp.newFile().apply { writeBytes(ByteArray(1_500_000) { it.toByte() }) }
        val target = temp.newFile()
        val progress = mutableListOf<Float?>()
        val hash = fixture(source.readBytes()).download(
            release.copy(sha256 = source.sha256().uppercase()), target
        ) { progress.add(it) }
        assertEquals(source.sha256(), hash)
        assertEquals(hash, target.sha256())
        assertTrue(progress.size > 2)
        assertEquals(1f, progress.last())
    }

    @Test fun rejectsChecksumMismatchAndErrorResponses() {
        val target = temp.newFile()
        val bytes = "broken".toByteArray()
        assertThrows(UserError::class.java) {
            fixture(bytes).download(release.copy(sha256 = "0".repeat(64)), target) {}
        }
        assertThrows(UserError::class.java) { fixture(bytes, 404).download(release, target) {} }
    }

    private fun zip(vararg names: String) = temp.newFile().apply {
        ZipOutputStream(outputStream()).use { archive ->
            for (name in names) {
                archive.putNextEntry(ZipEntry(name))
                archive.write("sample data".toByteArray())
                archive.closeEntry()
            }
        }
    }

    @Test fun ignoresIndexAndMetadata() {
        assertEquals(1, PackCheck.verify(zip("d713/", bundle, index, "notes.txt")))
        assertThrows(UserError::class.java) { PackCheck.verify(zip(index)) }
    }

    @Test fun rejectsTraversalAndAbsoluteNames() {
        for (bad in listOf("/etc/test", "a/../target", "a\\..\\test", "dir//file", "C:/x")) {
            assertThrows(IllegalArgumentException::class.java) { PackCheck.verify(zip(bundle, bad)) }
        }
    }

    @Test fun rejectsCorruptEntryCrc() {
        val archive = zip(bundle)
        val bytes = archive.readBytes()
        val header = bytes.indices.first {
            bytes[it] == 80.toByte() && bytes[it + 1] == 75.toByte() && bytes[it + 2] == 1.toByte()
        }
        bytes[header + 16] = (bytes[header + 16].toInt() xor 1).toByte()
        archive.writeBytes(bytes)
        assertThrows(IllegalArgumentException::class.java) { PackCheck.verify(archive) }
    }
}
