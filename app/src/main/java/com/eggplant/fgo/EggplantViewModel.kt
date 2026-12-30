package com.eggplant.fgo

import android.app.Application
import android.content.pm.PackageManager
import android.os.Process
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku

private val fileOperation = Mutex()

enum class Page(val title: String) {
    HOME("Eggplant"),
    GUIDE("How to Use"),
    RESTORE("Reset to Original"),
    ABOUT("About & Credits")
}

sealed interface PendingAction {
    data class Install(val pack: Pack) : PendingAction
    data object Restore : PendingAction
}

sealed interface Prompt {
    data class Message(val title: String, val text: String) : Prompt
    data object ConfirmRestore : Prompt
    data class StoragePermission(val action: PendingAction) : Prompt
    data class Setup(val action: PendingAction, val authorize: Boolean) : Prompt
}

data class ScreenState(
    val page: Page = Page.HOME,
    val games: List<String> = emptyList(),
    val game: String = VANILLA_PACKAGE,
    val manifest: PackManifest? = null,
    val selectedLangCode: String? = null,
    val installed: InstalledState = InstalledState(),
    val offline: Boolean = false,
    val refreshing: Boolean = false,
    val busy: Boolean = false,
    val active: Pack? = null,
    val stage: String = "",
    val progress: Float? = null,
    val prompt: Prompt? = null
) {
    val languages: List<LanguageEntry>
        get() = manifest?.languages.orEmpty()

    val selectedLang: LanguageEntry?
        get() = manifest?.resolveLanguage(selectedLangCode)

    val isSwitchingLanguage: Boolean
        get() {
            val sel = selectedLang?.code ?: return false
            return installed.hasAny && installed.langCode != sel
        }

    fun buttonLabel(pack: Pack): String {
        val lang = selectedLang ?: return "Install"
        if (pack == Pack.STORY && !lang.hasStory) return "Unavailable"
        val release = lang.toRelease(pack) ?: return "Unavailable"
        if (installed.hasAny && installed.langCode != lang.code) return "Switch"
        val localVersion = installed.versionFor(pack) ?: return "Install"
        return if (release.newerThan(localVersion)) "Update" else "Reinstall"
    }

    fun buttonEnabled(pack: Pack): Boolean {
        if (busy) return false
        val lang = selectedLang ?: return false
        return pack == Pack.UI || lang.hasStory
    }
}

class EggplantViewModel(private val app: Application) : AndroidViewModel(app) {
    private val repository = ManifestRepository()
    private val storage = PackStorage(app, repository)
    private val mutable = MutableStateFlow(ScreenState())
    val state = mutable.asStateFlow()
    private var awaitingPermission: PendingAction? = null

    private val permissions = Shizuku.OnRequestPermissionResultListener { code, grant ->
        if (code == 77) {
            awaitingPermission?.let { action ->
                awaitingPermission = null
                if (grant == PackageManager.PERMISSION_GRANTED) {
                    resumeAction(action)
                } else {
                    message("Permission needed", "Allow Eggplant in Shizuku, then try again.")
                }
            }
        }
    }

    init {
        Shizuku.addRequestPermissionResultListener(permissions)
        refreshGames()
        val installed = storage.installedState()
        val savedCode = storage.selectedLangCode()
        val cachedManifest = storage.cachedManifestJson()?.let { raw ->
            runCatching { repository.parse(raw) }.getOrNull()
        }
        val initialSelected = cachedManifest?.resolveLanguage(savedCode)?.code ?: savedCode
        mutable.update {
            it.copy(
                manifest = cachedManifest,
                selectedLangCode = initialSelected,
                installed = installed
            )
        }
        refreshManifest(showError = false)
    }

    override fun onCleared() {
        Shizuku.removeRequestPermissionResultListener(permissions)
        super.onCleared()
    }

    fun open(page: Page) = mutable.update { it.copy(page = page, prompt = null) }
    fun prompt(value: Prompt?) = mutable.update { it.copy(prompt = value) }
    private fun message(title: String, text: String) = prompt(Prompt.Message(title, text))

    fun refreshGames() {
        if (state.value.busy) return
        val found = GAME_TARGETS.keys.filter {
            runCatching { app.packageManager.getPackageInfo(it, 0) }.isSuccess
        }
        val saved = storage.selectedGame()
        activate(if (saved in found) saved!! else found.firstOrNull() ?: VANILLA_PACKAGE, found)
    }

    fun selectGame(packageName: String) {
        if (state.value.busy || packageName !in state.value.games) return
        storage.saveSelectedGame(packageName)
        activate(packageName, state.value.games)
    }

    private fun activate(packageName: String, found: List<String>) {
        activeGamePackage = packageName
        mutable.update { it.copy(games = found, game = packageName, installed = storage.installedState()) }
    }

    fun selectLanguage(code: String) {
        val manifest = state.value.manifest ?: return
        val resolved = manifest.resolveLanguage(code) ?: return
        storage.saveSelectedLangCode(resolved.code)
        mutable.update { it.copy(selectedLangCode = resolved.code) }
    }

    fun refreshManifest(showError: Boolean = true) {
        if (state.value.refreshing) return
        mutable.update { it.copy(refreshing = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (fresh, raw) = repository.fetchWithRaw()
                storage.saveCachedManifestJson(raw)
                val preferred = storage.selectedLangCode()
                val resolved = fresh.resolveLanguage(preferred)
                if (resolved != null && resolved.code != preferred) {
                    storage.saveSelectedLangCode(resolved.code)
                }
                mutable.update {
                    it.copy(
                        manifest = fresh,
                        selectedLangCode = resolved?.code,
                        offline = false,
                        refreshing = false
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                mutable.update { it.copy(offline = true, refreshing = false) }
                if (showError) {
                    message(
                        "Couldn’t refresh",
                        if (state.value.manifest != null) "Showing the last saved language list. Check your internet connection."
                        else "Check your internet connection and try again."
                    )
                }
            }
        }
    }

    fun resumeAction(action: PendingAction) {
        when (action) {
            is PendingAction.Install -> install(action.pack)
            PendingAction.Restore -> restoreOriginal()
        }
    }

    fun onStoragePermissionResult(action: PendingAction, granted: Boolean) {
        if (granted) resumeAction(action)
        else message("Permission needed", "Allow storage access so Eggplant can copy files into Fate/Grand Order.")
    }

    private fun revision(): String {
        val info = try {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageInfo(activeGamePackage, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            throw UserError("Fate/Grand Order JP was not found on this device.")
        }
        return "${info.firstInstallTime}-${info.lastUpdateTime}"
    }

    private fun requireCacheDir(): File {
        val cache = app.externalCacheDir ?: throw UserError("Device storage is unavailable.")
        if (Process.myUid() >= 100000) throw UserError("Installing requires the main Android user profile.")
        checkStage(File(cache, "stage").absolutePath)
        return cache
    }

    private fun work(pack: Pack? = null, block: suspend () -> Prompt) {
        if (state.value.busy) return
        mutable.update { it.copy(busy = true, active = pack, prompt = null, stage = "Checking…", progress = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                fileOperation.withLock { block() }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: UserError) {
                Prompt.Message("Eggplant", e.message.orEmpty())
            } catch (_: Exception) {
                Prompt.Message(
                    "Couldn’t finish",
                    "Check your connection, Shizuku status, and storage space before trying again."
                )
            }
            mutable.update { it.copy(busy = false, active = null, stage = "", progress = null, prompt = result) }
        }
    }

    fun install(pack: Pack) = work(pack) {
        val rev = revision()
        val cache = requireCacheDir()
        if (needsLegacyStoragePermission(app)) {
            return@work Prompt.StoragePermission(PendingAction.Install(pack))
        }
        val access = accessForBackup(app)
            ?: return@work Prompt.Setup(PendingAction.Install(pack), needsPermission())

        access.use { bridge ->
            val (latest, raw) = repository.fetchWithRaw()
            storage.saveCachedManifestJson(raw)
            val targetLang = latest.resolveLanguage(state.value.selectedLangCode ?: storage.selectedLangCode())
                ?: throw UserError("No languages are available in the manifest.")
            storage.saveSelectedLangCode(targetLang.code)
            mutable.update {
                it.copy(manifest = latest, selectedLangCode = targetLang.code, offline = false)
            }

            val release = targetLang.toRelease(pack)
                ?: throw UserError("${pack.label} is not available for ${targetLang.label} yet.")

            val currentInstalled = storage.installedState()
            val switching = currentInstalled.hasAny && currentInstalled.langCode != targetLang.code
            val localVersion = if (!switching) currentInstalled.versionFor(pack) else null
            val isUpdate = localVersion != null && release.newerThan(localVersion)

            // Download & verify before touching any game files or installed state.
            val downloadLabel = when {
                switching -> "Downloading ${targetLang.label}…"
                isUpdate -> "Updating ${targetLang.label} ${pack.label}…"
                else -> "Downloading…"
            }
            val zipFile = storage.downloadAndVerify(targetLang.code, pack, release) { label, value ->
                val shown = if (label.startsWith("Downloading")) downloadLabel else label
                mutable.update { it.copy(stage = shown, progress = value) }
            }

            val store = SnapshotStore(storage.gameFilesDir(), cache)
            val usesLiveMasterPatch = pack == Pack.UI && PatchInstaller.hasMasterPatch(zipFile)
            if (switching) {
                // Cleanly reset previously patched UI & Story files so no mixed-language leftovers remain.
                mutable.update { it.copy(stage = "Clearing previous language…", progress = null) }
                if (!usesLiveMasterPatch) {
                    store.preflight(restore = true, revision = rev)?.let {
                        throw UserError("Couldn’t clear the previous language before switching: $it")
                    }
                    store.run(restore = true, revision = rev, access = bridge)
                }
                val oldStoryBins = storage.installedStoryBins().toList()
                if (oldStoryBins.isNotEmpty()) {
                    bridge.deleteGameFiles(oldStoryBins)
                }
            } else {
                mutable.update { it.copy(stage = "Backing up originals…", progress = null) }
                store.ensureBackup(rev, bridge)
            }

            val outcome = PatchInstaller(cache, storage.gameFilesDir()).installZip(pack, zipFile, bridge) { label, value ->
                mutable.update { it.copy(stage = label, progress = value) }
            }

            storage.markInstalled(
                langCode = targetLang.code,
                pack = pack,
                version = release.version,
                zipFile = zipFile,
                switchedLanguage = switching,
                storyBins = outcome.installedStoryBins
            )
            mutable.update { it.copy(installed = storage.installedState()) }

            val name = if (pack == Pack.UI) "UI & Game Data" else "Story"
            val note = if (outcome.skippedCount > 0) {
                " (${outcome.skippedCount} bundle${if (outcome.skippedCount == 1) "" else "s"} skipped pending a patch update.)"
            } else {
                ""
            }
            val switchNote = if (switching && pack == Pack.UI && targetLang.hasStory) {
                " Previous language files were cleared — tap Install on Story to add ${targetLang.label} story."
            } else if (switching && pack == Pack.STORY) {
                " Previous language files were cleared — tap Install on UI & Game Data to add ${targetLang.label} UI."
            } else {
                ""
            }
            Prompt.Message(
                "$name (${targetLang.label}) installed",
                "You can now open Fate/Grand Order.$switchNote$note"
            )
        }
    }

    fun restoreOriginal() = work {
        val rev = revision()
        val cache = requireCacheDir()
        val store = SnapshotStore(storage.gameFilesDir(), cache)
        store.preflight(restore = true, revision = rev)?.let { return@work Prompt.Message("Eggplant", it) }

        if (needsLegacyStoragePermission(app)) {
            return@work Prompt.StoragePermission(PendingAction.Restore)
        }
        val access = accessForBackup(app)
            ?: return@work Prompt.Setup(PendingAction.Restore, needsPermission())

        access.use { bridge ->
            mutable.update { it.copy(stage = "Resetting files…", progress = null) }
            val result = store.run(restore = true, revision = rev, access = bridge)
            val storyBins = storage.installedStoryBins().toList()
            if (storyBins.isNotEmpty()) {
                bridge.deleteGameFiles(storyBins)
            }
            storage.clearInstalled()
            mutable.update { it.copy(installed = InstalledState()) }
            Prompt.Message("Eggplant", result)
        }
    }

    fun authorize(action: PendingAction) {
        prompt(null)
        awaitingPermission = action
        try {
            Shizuku.requestPermission(77)
        } catch (_: Exception) {
            awaitingPermission = null
            prompt(Prompt.Setup(action, false))
        }
    }
}
