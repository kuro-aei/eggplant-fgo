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
    val releases: PackManifest? = null,
    val saved: Map<Pack, String> = emptyMap(),
    val busy: Boolean = false,
    val active: Pack? = null,
    val stage: String = "",
    val progress: Float? = null,
    val prompt: Prompt? = null
) {
    fun buttonLabel(pack: Pack): String {
        val local = saved[pack] ?: return "Install"
        return if (releases?.get(pack)?.newerThan(local) == true) "Update" else "Reinstall"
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
        viewModelScope.launch(Dispatchers.IO) {
            val local = runCatching { storage.saved() }.getOrDefault(emptyMap())
            mutable.update { if (it.busy || it.saved.isNotEmpty()) it else it.copy(saved = local) }
            val latest = runCatching { repository.fetch() }.getOrNull()
            mutable.update { it.copy(releases = it.releases ?: latest) }
        }
    }

    override fun onCleared() {
        Shizuku.removeRequestPermissionResultListener(permissions)
        super.onCleared()
    }

    fun open(page: Page) = mutable.update { it.copy(page = page, prompt = null) }
    fun prompt(value: Prompt?) = mutable.update { it.copy(prompt = value) }
    private fun message(title: String, text: String) = prompt(Prompt.Message(title, text))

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
            app.packageManager.getPackageInfo(GAME_PACKAGE, 0)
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
            val latest = repository.fetch()
            mutable.update { it.copy(releases = latest) }
            val release = latest[pack]

            val zipFile = storage.downloadAndVerify(pack, release) { label, value ->
                mutable.update { it.copy(stage = label, progress = value) }
            }

            mutable.update { it.copy(stage = "Backing up originals…", progress = null) }
            SnapshotStore(app.filesDir, cache).ensureBackup(rev, bridge)

            val outcome = PatchInstaller(cache).installZip(pack, zipFile, bridge) { label, value ->
                mutable.update { it.copy(stage = label, progress = value) }
            }

            storage.markInstalled(pack, release.version, zipFile, outcome.installedStoryBins)
            mutable.update { it.copy(saved = it.saved + (pack to release.version)) }

            val name = if (pack == Pack.UI) "UI & Game Data" else "Story"
            val note = if (outcome.skippedCount > 0) {
                " (${outcome.skippedCount} bundle${if (outcome.skippedCount == 1) "" else "s"} skipped pending a patch update.)"
            } else {
                ""
            }
            Prompt.Message(
                "$name installed",
                "You can now open Fate/Grand Order.$note"
            )
        }
    }

    fun restoreOriginal() = work {
        val rev = revision()
        val cache = requireCacheDir()
        val store = SnapshotStore(app.filesDir, cache)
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
            mutable.update { it.copy(saved = emptyMap()) }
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
