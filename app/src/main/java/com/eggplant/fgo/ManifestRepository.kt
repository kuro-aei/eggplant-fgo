package com.eggplant.fgo

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okio.ByteString.Companion.toByteString

enum class Pack(val label: String) { UI("UI"), STORY("Story") }

@Serializable
data class Release(val version: String, val url: String, val sha256: String = "") {
    fun validate() {
        require(version.matches(Regex("""\d{1,9}(\.\d{1,9}){0,3}""")))
        require(sha256.isEmpty() || sha256.matches(Regex("[a-fA-F0-9]{64}")))
        val location = url.toHttpUrl()
        require(location.isHttps && location.host == "github.com" && location.port == 443)
        require(location.username.isEmpty() && location.password.isEmpty())
        require(location.encodedPath.matches(Regex("/[^/]+/[^/]+/releases/download/[^/]+/[^/]+\\.zip")))
    }

    fun newerThan(previous: String): Boolean {
        val a = version.split('.').map(String::toInt)
        val b = previous.split('.').map(String::toInt)
        for (i in 0..3) {
            val difference = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
            if (difference != 0) return difference > 0
        }
        return false
    }
}

@Serializable
data class PackManifest(val uiPack: Release, val storyPack: Release) {
    operator fun get(kind: Pack) = if (kind == Pack.UI) uiPack else storyPack
}

class UserError(message: String) : IOException(message)

private const val MAX_ZIP = 1024L * 1024 * 1024
private const val MAX_MANIFEST = 65536L

class ManifestRepository(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.MINUTES)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun <T> get(url: String, consume: (ResponseBody) -> T): T {
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
        return client.newCall(request).execute().use { response ->
            if (response.code != 200) throw UserError("The release is unavailable. Please try again later.")
            consume(response.body ?: throw IOException("Empty response"))
        }
    }

    fun fetch(): PackManifest {
        if ("/OWNER/" in MANIFEST_URL) throw UserError("Downloads are not configured in this build.")
        return get(MANIFEST_URL) { body ->
            val source = body.source()
            require(!source.request(MAX_MANIFEST + 1))
            json.decodeFromString<PackManifest>(source.readUtf8()).also {
                it.uiPack.validate()
                it.storyPack.validate()
            }
        }
    }

    fun download(release: Release, file: File, progress: (Float?) -> Unit): String {
        release.validate()
        return get(release.url) { body ->
            val length = body.contentLength()
            require(length <= MAX_ZIP)
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var lastPercent = -1L
            body.byteStream().buffered().use { input ->
                file.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= MAX_ZIP)
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        val percent = if (length > 0) total * 100 / length else 0L
                        if (percent != lastPercent) {
                            lastPercent = percent
                            progress(if (length > 0) total.toFloat() / length else null)
                        }
                    }
                }
            }
            require(total > 0 && (length < 0 || length == total))
            val actual = digest.digest().toByteString().hex()
            if (release.sha256.isNotEmpty() && !actual.equals(release.sha256, ignoreCase = true)) {
                throw UserError("The download failed its integrity check. Please try again.")
            }
            actual
        }
    }
}
