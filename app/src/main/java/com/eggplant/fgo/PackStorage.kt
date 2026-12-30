package com.eggplant.fgo

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.zip.CRC32
import java.util.zip.ZipFile

data class InstalledState(
    val langCode: String? = null,
    val uiVersion: String? = null,
    val storyVersion: String? = null
) {
    fun versionFor(pack: Pack): String? = if (pack == Pack.UI) uiVersion else storyVersion
    val hasAny: Boolean get() = !langCode.isNullOrBlank() && (!uiVersion.isNullOrBlank() || !storyVersion.isNullOrBlank())
}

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
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Vanilla keeps the original prefs file, so existing installs carry over.
    private val gamePrefs
        get() = if (activeGamePackage == VANILLA_PACKAGE) prefs
        else context.getSharedPreferences("${PREFS_NAME}_$activeGamePackage", Context.MODE_PRIVATE)

    // Backups and the cached stock master file must never cross between games.
    fun gameFilesDir(): File =
        if (activeGamePackage == VANILLA_PACKAGE) context.filesDir
        else File(context.filesDir, "games/$activeGamePackage").also { check(it.isDirectory || it.mkdirs()) }

    fun selectedGame(): String? = prefs.getString("selected_game", null)

    fun saveSelectedGame(packageName: String) {
        prefs.edit().putString("selected_game", packageName).apply()
    }

    private fun path(langCode: String, pack: Pack, hash: String) =
        File(folder, "${langCode}-${pack.name}-$hash.zip")

    fun selectedLangCode(): String? = prefs.getString(KEY_SELECTED_LANG, null)

    fun saveSelectedLangCode(code: String) {
        prefs.edit().putString(KEY_SELECTED_LANG, code).apply()
    }

    fun cachedManifestJson(): String? = prefs.getString(KEY_CACHED_MANIFEST, null)

    fun saveCachedManifestJson(rawJson: String) {
        prefs.edit().putString(KEY_CACHED_MANIFEST, rawJson).apply()
    }

    fun installedState(): InstalledState = InstalledState(
        langCode = gamePrefs.getString(KEY_INSTALLED_LANG, null),
        uiVersion = gamePrefs.getString(KEY_INSTALLED_UI_VERSION, null),
        storyVersion = gamePrefs.getString(KEY_INSTALLED_STORY_VERSION, null)
    )

    fun downloadAndVerify(langCode: String, pack: Pack, release: Release, show: (String, Float?) -> Unit): File {
        check(folder.isDirectory || folder.mkdirs())
        val temp = File(context.cacheDir, "pack.part")
        try {
            show("Downloading…", null)
            val hash = repository.download(release, temp) { show("Downloading…", it) }
            show("Verifying…", null)
            PackCheck.verify(temp)
            val target = path(langCode, pack, hash)
            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE)
            folder.listFiles()?.filter { it.name.startsWith("${langCode}-${pack.name}-") && it != target }
                ?.forEach { it.delete() }
            return target
        } finally {
            temp.delete()
        }
    }

    fun markInstalled(
        langCode: String,
        pack: Pack,
        version: String,
        zipFile: File,
        switchedLanguage: Boolean = false,
        storyBins: Set<String> = emptySet()
    ) {
        val hash = zipFile.sha256()
        val editor = gamePrefs.edit()
        editor.putString(KEY_INSTALLED_LANG, langCode)
        if (switchedLanguage) {
            if (pack == Pack.UI) {
                editor.putString(KEY_INSTALLED_UI_VERSION, version)
                editor.putString(KEY_INSTALLED_UI_HASH, hash)
                editor.remove(KEY_INSTALLED_STORY_VERSION)
                editor.remove(KEY_INSTALLED_STORY_HASH)
                editor.remove(KEY_INSTALLED_STORY_BINS)
            } else {
                editor.remove(KEY_INSTALLED_UI_VERSION)
                editor.remove(KEY_INSTALLED_UI_HASH)
                editor.putString(KEY_INSTALLED_STORY_VERSION, version)
                editor.putString(KEY_INSTALLED_STORY_HASH, hash)
                if (storyBins.isNotEmpty()) {
                    editor.putStringSet(KEY_INSTALLED_STORY_BINS, storyBins.toSet())
                } else {
                    editor.remove(KEY_INSTALLED_STORY_BINS)
                }
            }
        } else {
            if (pack == Pack.UI) {
                editor.putString(KEY_INSTALLED_UI_VERSION, version)
                editor.putString(KEY_INSTALLED_UI_HASH, hash)
            } else {
                editor.putString(KEY_INSTALLED_STORY_VERSION, version)
                editor.putString(KEY_INSTALLED_STORY_HASH, hash)
                if (storyBins.isNotEmpty()) {
                    val existing = gamePrefs.getStringSet(KEY_INSTALLED_STORY_BINS, emptySet()).orEmpty()
                    editor.putStringSet(KEY_INSTALLED_STORY_BINS, existing + storyBins)
                }
            }
        }
        editor.apply()
    }

    fun installedStoryBins(): Set<String> =
        gamePrefs.getStringSet(KEY_INSTALLED_STORY_BINS, emptySet()).orEmpty().toSet()

    fun clearInstalled() {
        gamePrefs.edit()
            .remove(KEY_INSTALLED_LANG)
            .remove(KEY_INSTALLED_UI_VERSION)
            .remove(KEY_INSTALLED_UI_HASH)
            .remove(KEY_INSTALLED_STORY_VERSION)
            .remove(KEY_INSTALLED_STORY_HASH)
            .remove(KEY_INSTALLED_STORY_BINS)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "eggplant_prefs"
        private const val KEY_SELECTED_LANG = "selected_lang_code"
        private const val KEY_CACHED_MANIFEST = "cached_manifest_json"
        private const val KEY_INSTALLED_LANG = "installed_lang_code"
        private const val KEY_INSTALLED_UI_VERSION = "installed_ui_version"
        private const val KEY_INSTALLED_STORY_VERSION = "installed_story_version"
        private const val KEY_INSTALLED_UI_HASH = "installed_ui_hash"
        private const val KEY_INSTALLED_STORY_HASH = "installed_story_hash"
        private const val KEY_INSTALLED_STORY_BINS = "installed_story_bins"
    }
}
