package com.eggplant.fgo

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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
    private val release = Release("3.10", "https://raspy-flower-1f47.dcxwww.workers.dev/en/ui-en-3.10.zip")
    private val bundle = "d713/" + "1".repeat(40) + ".bin"
    private val index = "d713/cfb1d36393fd67385e046b084b7cf7ed"

    @Test fun exampleManifestMatchesSchema() {
        val repo = ManifestRepository()
        val sample = repo.parse(File("../manifest.json").readText())
        assertEquals(1, sample.schemaVersion)
        assertEquals("en", sample.defaultLanguage)
        val lang = sample.resolveLanguage(null)!!
        assertEquals("en", lang.code)
        assertEquals("English", lang.label)
        assertTrue(lang.toRelease(Pack.UI)!!.version.isNotBlank())
        assertTrue(lang.toRelease(Pack.UI)!!.url.startsWith("https://"))
        assertTrue(lang.hasStory)
        assertTrue(lang.toRelease(Pack.STORY)!!.version.isNotBlank())
    }

    @Test fun supportsRelativeAndAbsoluteUrlsAndOptionalStory() {
        val json = """
            {
              "schema_version": 1,
              "default_language": "en",
              "languages": [
                {
                  "code": "en",
                  "label": "English",
                  "ui_url": "en/ui-en-3.6.zip",
                  "ui_version": "3.6",
                  "story_url": "https://cdn.example.com/en/story-en-1.0.zip",
                  "story_version": "1.0"
                },
                {
                  "code": "fr",
                  "label": "Français",
                  "ui_url": "fr/ui-fr-1.0.zip",
                  "ui_version": "1.0",
                  "story_url": null,
                  "story_version": null
                }
              ]
            }
        """.trimIndent()
        val manifest = ManifestRepository("https://worker.example.com").parse(json)
        val en = manifest.resolveLanguage("en")!!
        assertEquals("https://worker.example.com/en/ui-en-3.6.zip", en.toRelease(Pack.UI, "https://worker.example.com")!!.url)
        assertEquals("https://cdn.example.com/en/story-en-1.0.zip", en.toRelease(Pack.STORY, "https://worker.example.com")!!.url)
        val fr = manifest.resolveLanguage("fr")!!
        assertFalse(fr.hasStory)
        assertNull(fr.toRelease(Pack.STORY, "https://worker.example.com"))
        // Falls back to default_language when saved code was removed
        assertEquals("en", manifest.resolveLanguage("removed-lang")!!.code)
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
            release.copy(url = "https://user:pass@example.com/en/ui.zip"),
            release.copy(url = "https://example.com/en/../ui.zip"),
            release.copy(url = "https://example.com/en/ui.txt"),
            release.copy(sha256 = "0".repeat(63)),
            release.copy(version = "v4")
        )) assertThrows(IllegalArgumentException::class.java) { bad.validate() }
    }

    private fun fixture(body: ByteArray, code: Int = 200): ManifestRepository {
        val client = OkHttpClient.Builder().addInterceptor {
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(body.toResponseBody()).build()
        }.build()
        return ManifestRepository(client = client)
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
