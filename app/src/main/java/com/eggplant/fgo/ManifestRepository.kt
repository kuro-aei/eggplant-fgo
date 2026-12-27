package com.eggplant.fgo

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okio.ByteString.Companion.toByteString

enum class Pack(val label: String) { UI("UI"), STORY("Story") }

fun isVersionNewer(candidate: String, previous: String): Boolean {
    val a = candidate.split('.').mapNotNull(String::toIntOrNull)
    val b = previous.split('.').mapNotNull(String::toIntOrNull)
    if (a.isEmpty() || b.isEmpty()) return candidate != previous
    val maxLen = maxOf(a.size, b.size)
    for (i in 0 until maxLen) {
        val diff = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
        if (diff != 0) return diff > 0
    }
    return false
}

@Serializable
data class Release(val version: String, val url: String, val sha256: String = "") {
    fun validate() {
        require(version.matches(Regex("""\d{1,9}(\.\d{1,9}){0,3}"""))) { "Invalid version: $version" }
        require(sha256.isEmpty() || sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "Invalid sha256" }
        require(!url.contains("/../") && !url.contains("/./") && !url.endsWith("/..")) { "Invalid URL path" }
        val location = url.toHttpUrl()
        require(location.isHttps && location.port == 443) { "URL must use HTTPS: $url" }
        require(location.username.isEmpty() && location.password.isEmpty()) { "URL must not contain credentials" }
        require(location.pathSegments.none { it == ".." || it == "." }) { "Invalid URL path" }
        require(location.encodedPath.endsWith(".zip", ignoreCase = true)) { "Patch URL must point to a .zip file" }
    }

    fun newerThan(previous: String): Boolean = isVersionNewer(version, previous)
}

@Serializable
data class LanguageEntry(
    val code: String,
    val label: String,
    @SerialName("ui_url") val uiUrl: String,
    @SerialName("ui_version") val uiVersion: String,
    @SerialName("story_url") val storyUrl: String? = null,
    @SerialName("story_version") val storyVersion: String? = null
) {
    val hasStory: Boolean
        get() = !storyUrl.isNullOrBlank() && !storyVersion.isNullOrBlank()

    fun resolveUrl(raw: String, baseUrl: String = WORKER_BASE_URL): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) {
            trimmed
        } else {
            "${baseUrl.trimEnd('/')}/${trimmed.trimStart('/')}"
        }
    }

    fun toRelease(kind: Pack, baseUrl: String = WORKER_BASE_URL): Release? = when (kind) {
        Pack.UI -> Release(version = uiVersion, url = resolveUrl(uiUrl, baseUrl))
        Pack.STORY -> if (hasStory) Release(version = storyVersion!!, url = resolveUrl(storyUrl!!, baseUrl)) else null
    }

    fun validate(baseUrl: String = WORKER_BASE_URL) {
        require(code.isNotBlank() && code.matches(Regex("[a-zA-Z0-9_-]+"))) { "Invalid language code: $code" }
        require(label.isNotBlank()) { "Language label is blank" }
        toRelease(Pack.UI, baseUrl)?.validate() ?: error("Missing ui_url/ui_version for $code")
        if (!storyUrl.isNullOrBlank() || !storyVersion.isNullOrBlank()) {
            require(hasStory) { "Incomplete story_url/story_version for $code" }
            toRelease(Pack.STORY, baseUrl)?.validate()
        }
    }
}

@Serializable
data class PackManifest(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("default_language") val defaultLanguage: String = "",
    val languages: List<LanguageEntry> = emptyList()
) {
    fun resolveLanguage(preferredCode: String?): LanguageEntry? {
        if (languages.isEmpty()) return null
        if (!preferredCode.isNullOrBlank()) {
            languages.firstOrNull { it.code == preferredCode }?.let { return it }
        }
        return languages.firstOrNull { it.code == defaultLanguage } ?: languages.first()
    }

    fun validate(baseUrl: String = WORKER_BASE_URL) {
        require(languages.isNotEmpty()) { "Manifest contains no languages" }
        languages.forEach { it.validate(baseUrl) }
    }
}

class UserError(message: String) : IOException(message)

private const val MAX_ZIP = 1024L * 1024 * 1024
private const val MAX_MANIFEST = 65536L

class ManifestRepository(
    private val baseUrl: String = WORKER_BASE_URL,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.MINUTES)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun <T> get(url: String, noCache: Boolean = false, consume: (ResponseBody) -> T): T {
        val builder = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (noCache) {
            builder.cacheControl(CacheControl.FORCE_NETWORK)
                .header("Cache-Control", "no-cache")
        }
        return client.newCall(builder.build()).execute().use { response ->
            if (response.code != 200) throw UserError("The release is unavailable. Please try again later.")
            consume(response.body ?: throw IOException("Empty response"))
        }
    }

    fun parse(rawJson: String): PackManifest =
        json.decodeFromString<PackManifest>(rawJson).also { it.validate(baseUrl) }

    fun fetchWithRaw(): Pair<PackManifest, String> {
        val url = "${baseUrl.trimEnd('/')}/manifest.json?t=${System.currentTimeMillis()}"
        return get(url, noCache = true) { body ->
            val source = body.source()
            require(!source.request(MAX_MANIFEST + 1)) { "Manifest too large" }
            val raw = source.readUtf8()
            parse(raw) to raw
        }
    }

    fun fetch(): PackManifest = fetchWithRaw().first

    fun download(release: Release, file: File, progress: (Float?) -> Unit): String {
        release.validate()
        return get(release.url, noCache = false) { body ->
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
