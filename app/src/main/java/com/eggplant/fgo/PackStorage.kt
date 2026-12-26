package com.eggplant.fgo

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.zip.CRC32
import java.util.zip.ZipFile
import kotlinx.coroutines.flow.first

private val Context.preferences by preferencesDataStore("packs")

// Validate streams without turning archive names into filesystem destinations.
object PackCheck {
    private val bundle = Regex("d713/[0-9a-f]{40}\\.bin")
    private const val MASTER = "bfaa/77e36b481d2d287a785300f98879bfa9"
    private const val MAX_ENTRY = 128L * 1024 * 1024
    private const val MAX_TOTAL = 2L * 1024 * 1024 * 1024

    fun verify(file: File): Int = ZipFile(file).use { zip ->
        require(zip.size() in 1..25_000)
        val seen = mutableSetOf<String>()
        var total = 0L
        var count = 0
        val buffer = ByteArray(65536)
        for (entry in zip.entries()) {
            val name = entry.name
            require('\\' !in name && ':' !in name && '\u0000' !in name)
            require(name.removeSuffix("/").split('/').none { it.isEmpty() || it == "." || it == ".." })
            require(seen.add(name))
            if (entry.isDirectory || (name != MASTER && !bundle.matches(name))) continue
            require(entry.size in 1..MAX_ENTRY)
            val checksum = CRC32()
            var length = 0L
            zip.getInputStream(entry).buffered().use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    length += n
                    total += n
                    require(length <= entry.size && total <= MAX_TOTAL)
                    checksum.update(buffer, 0, n)
                }
            }
            require(length == entry.size && checksum.value == entry.crc)
            count++
        }
        if (count == 0) throw UserError("This ZIP contains no supported pack files.")
        count
    }
}

class PackStorage(private val context: Context, private val repository: ManifestRepository) {
    private val folder = File(context.filesDir, "packs")
    private fun versionKey(pack: Pack) = stringPreferencesKey(pack.name + "_version")
    private fun hashKey(pack: Pack) = stringPreferencesKey(pack.name + "_hash")
    private val installedStoryBinsKey = stringSetPreferencesKey("installed_story_bins")
    private fun path(pack: Pack, hash: String) = File(folder, "${pack.name}-$hash.zip")

    suspend fun saved(): Map<Pack, String> {
        val values = context.preferences.data.first()
        return buildMap {
            for (pack in Pack.entries) {
                val version = values[versionKey(pack)] ?: continue
                put(pack, version)
            }
        }
    }

    suspend fun downloadAndVerify(pack: Pack, release: Release, show: (String, Float?) -> Unit): File {
        check(folder.isDirectory || folder.mkdirs())
        val temp = File(context.cacheDir, "pack.part")
        try {
            show("Downloading…", null)
            val hash = repository.download(release, temp) { show("Downloading…", it) }
            show("Verifying…", null)
            PackCheck.verify(temp)
            val target = path(pack, hash)
            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE)
            folder.listFiles()?.filter { it.name.startsWith(pack.name + "-") && it != target }
                ?.forEach { it.delete() }
            return target
        } finally {
            temp.delete()
        }
    }

    suspend fun markInstalled(pack: Pack, version: String, zipFile: File, storyBins: Set<String> = emptySet()) {
        val hash = zipFile.sha256()
        context.preferences.edit { prefs ->
            prefs[versionKey(pack)] = version
            prefs[hashKey(pack)] = hash
            if (pack == Pack.STORY && storyBins.isNotEmpty()) {
                val existing = prefs[installedStoryBinsKey].orEmpty()
                prefs[installedStoryBinsKey] = existing + storyBins
            }
        }
    }

    suspend fun installedStoryBins(): Set<String> =
        context.preferences.data.first()[installedStoryBinsKey].orEmpty()

    suspend fun clearInstalled() {
        context.preferences.edit { prefs ->
            for (pack in Pack.entries) {
                prefs.remove(versionKey(pack))
                prefs.remove(hashKey(pack))
            }
            prefs.remove(installedStoryBinsKey)
        }
    }
}
