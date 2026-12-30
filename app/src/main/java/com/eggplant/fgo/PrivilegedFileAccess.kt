package com.eggplant.fgo

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal class ShizukuFileAccess private constructor(
    private val bridge: IFileBridge,
    private val disconnect: () -> Unit
) : PrivilegedFileAccess {
    override fun capture(stage: File) = bridge.capture(stage.absolutePath)
    override fun restoreSnapshot(stage: File, digests: String) =
        bridge.restoreSnapshot(stage.absolutePath, digests)
    override fun copyFromGame(relativePath: String, stage: File, stageName: String) =
        bridge.copyFromGame(relativePath, stage.absolutePath, stageName)
    override fun applyStage(stage: File, entries: List<StagedInstallEntry>): Boolean {
        val manifest = entries.joinToString("\n") { "${it.stageName}|${it.relativeGamePath}|${it.sha256}" }
        return bridge.applyStage(stage.absolutePath, manifest)
    }
    override fun deleteGameFiles(relativePaths: List<String>): Boolean {
        if (relativePaths.isEmpty()) return true
        return bridge.deleteGameFiles(relativePaths.joinToString("\n"))
    }
    override fun close() = disconnect()

    companion object {
        suspend fun connect(context: Context): ShizukuFileAccess? {
            val args = Shizuku.UserServiceArgs(ComponentName(context, FileBridgeService::class.java))
                .processNameSuffix("bridge").daemon(false).version(BuildConfig.VERSION_CODE)
            val ready = CompletableDeferred<IFileBridge?>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    ready.complete(IFileBridge.Stub.asInterface(binder))
                }
                override fun onServiceDisconnected(name: ComponentName) {
                    ready.complete(null)
                }
            }
            fun release() {
                runCatching { Shizuku.unbindUserService(args, connection, true) }
            }
            var bound = false
            try {
                Shizuku.bindUserService(args, connection)
                val bridge = withTimeoutOrNull(12000) { ready.await() } ?: return null
                if (!bridge.selectGame(activeGamePackage)) return null
                bound = true
                return ShizukuFileAccess(bridge, ::release)
            } finally {
                if (!bound) release()
            }
        }
    }
}

internal class RootFileAccess : PrivilegedFileAccess {
    // Every shell argument is a fixed/regex-validated path or lowercase SHA-256 digest.
    private fun run(stage: File, operation: (Int, String, String) -> String): Boolean {
        checkStage(stage.absolutePath)
        val script = buildString {
            appendLine("set -e")
            appendLine("am force-stop --user 0 $activeGamePackage")
            originals.forEachIndexed { i, name ->
                val game = "$GAME_FILES/$name"
                val staged = stage.slot(i).absolutePath
                appendLine("test -f $game && test ! -L $game && test ! -L $staged || exit 1")
                appendLine(operation(i, game, staged))
            }
        }
        return command("su", "-c", script)
    }

    override fun capture(stage: File) = run(stage) { _, game, staged -> "cp $game $staged" }

    override fun restoreSnapshot(stage: File, digests: String): Boolean {
        require(stage.digests() == digests)
        val hashes = digests.split(',')
        return run(stage) { i, game, staged ->
            val next = "$game.eggplant-restore"
            """
            test ! -L $next
            cp $staged $next
            echo '${hashes[i]}  $next' | sha256sum -c -
            mv -f $next $game
            """.trimIndent()
        }
    }

    override fun copyFromGame(relativePath: String, stage: File, stageName: String): Boolean {
        checkStage(stage.absolutePath)
        require(isAllowedGamePath(relativePath) && isSafeStageName(stageName))
        val game = "$GAME_FILES/$relativePath"
        val staged = File(stage, stageName).absolutePath
        val script = """
            set -e
            test -f $game && test ! -L $game && test ! -L $staged
            cp $game $staged
        """.trimIndent()
        return command("su", "-c", script)
    }

    override fun applyStage(stage: File, entries: List<StagedInstallEntry>): Boolean {
        checkStage(stage.absolutePath)
        require(entries.isNotEmpty())
        val script = buildString {
            appendLine("set -e")
            appendLine("am force-stop --user 0 $activeGamePackage")
            for (e in entries) {
                require(isSafeStageName(e.stageName) && isAllowedGamePath(e.relativeGamePath))
                val staged = File(stage, e.stageName).absolutePath
                val dst = "$GAME_FILES/${e.relativeGamePath}"
                val parent = dst.substringBeforeLast('/')
                val next = "$dst.eggplant-tmp"
                appendLine("mkdir -p $parent")
                appendLine("test -f $staged && test ! -L $staged && test ! -L $next")
                appendLine("cp $staged $next")
                appendLine("echo '${e.sha256}  $next' | sha256sum -c -")
                appendLine("mv -f $next $dst")
            }
        }
        return command("su", "-c", script)
    }

    override fun deleteGameFiles(relativePaths: List<String>): Boolean {
        if (relativePaths.isEmpty()) return true
        val script = buildString {
            appendLine("set -e")
            appendLine("am force-stop --user 0 $activeGamePackage")
            for (rel in relativePaths) {
                require(isDeletableStoryPath(rel))
                appendLine("rm -f $GAME_FILES/$rel")
            }
        }
        return command("su", "-c", script)
    }

    override fun close() = Unit
}

// Direct external storage access for Android 8-10 (no Shizuku or root needed).
internal class DirectFileAccess : PrivilegedFileAccess {
    private fun copyChecked(src: File, dst: File) {
        require(src.isFile && src.length() in 1..128L * 1024 * 1024)
        dst.parentFile?.let { check(it.isDirectory || it.mkdirs()) }
        check(!Files.isSymbolicLink(src.toPath()) && !Files.isSymbolicLink(dst.toPath()))
        src.inputStream().buffered().use { input ->
            dst.outputStream().buffered().use { output -> input.copyTo(output, 65536) }
        }
        check(dst.length() == src.length())
    }

    override fun capture(stage: File): Boolean = runCatching {
        originals.forEachIndexed { i, rel -> copyChecked(File(GAME_FILES, rel), stage.slot(i)) }
        true
    }.getOrDefault(false)

    override fun restoreSnapshot(stage: File, digests: String): Boolean = runCatching {
        check(stage.digests() == digests)
        val hashes = digests.split(',')
        originals.forEachIndexed { i, rel ->
            val dst = File(GAME_FILES, rel)
            val tmp = File(dst.parentFile, ".eggplant-restore")
            try {
                copyChecked(stage.slot(i), tmp)
                check(tmp.sha256() == hashes[i])
                Files.move(tmp.toPath(), dst.toPath(), ATOMIC_MOVE)
            } finally {
                tmp.delete()
            }
        }
        true
    }.getOrDefault(false)

    override fun copyFromGame(relativePath: String, stage: File, stageName: String): Boolean = runCatching {
        require(isAllowedGamePath(relativePath) && isSafeStageName(stageName))
        copyChecked(File(GAME_FILES, relativePath), File(stage, stageName))
        true
    }.getOrDefault(false)

    override fun applyStage(stage: File, entries: List<StagedInstallEntry>): Boolean = runCatching {
        require(entries.isNotEmpty())
        for (e in entries) {
            require(isSafeStageName(e.stageName) && isAllowedGamePath(e.relativeGamePath))
            val dst = File(GAME_FILES, e.relativeGamePath)
            dst.parentFile?.let { check(it.isDirectory || it.mkdirs()) }
            val tmp = File(dst.parentFile, ".eggplant-apply-${e.stageName}")
            try {
                copyChecked(File(stage, e.stageName), tmp)
                check(tmp.sha256() == e.sha256)
                Files.move(tmp.toPath(), dst.toPath(), ATOMIC_MOVE)
            } finally {
                tmp.delete()
            }
        }
        true
    }.getOrDefault(false)

    override fun deleteGameFiles(relativePaths: List<String>): Boolean = runCatching {
        for (rel in relativePaths) {
            require(isDeletableStoryPath(rel))
            val target = File(GAME_FILES, rel)
            if (target.exists() && !Files.isSymbolicLink(target.toPath())) target.delete()
        }
        true
    }.getOrDefault(false)

    override fun close() = Unit
}

internal fun isLegacyStorageDevice(): Boolean = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q

internal fun hasLegacyStoragePermission(context: Context): Boolean =
    isLegacyStorageDevice() &&
        context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
        PackageManager.PERMISSION_GRANTED

internal fun needsLegacyStoragePermission(context: Context): Boolean =
    isLegacyStorageDevice() && !hasLegacyStoragePermission(context)

internal fun needsPermission() = runCatching {
    Shizuku.pingBinder() && !Shizuku.isPreV11() &&
        Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
}.getOrDefault(false)

internal suspend fun accessForBackup(context: Context): PrivilegedFileAccess? {
    if (hasLegacyStoragePermission(context)) {
        return DirectFileAccess()
    }
    try {
        if (Shizuku.pingBinder() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            ShizukuFileAccess.connect(context)?.let { return it }
        }
    } catch (_: IllegalStateException) {
        // The Shizuku service can exit while binding.
    } catch (_: SecurityException) {
        // Authorization may have changed.
    }
    return if (runCatching { command("su", "-c", "test \"$(id -u)\" = 0") }.getOrDefault(false))
        RootFileAccess() else null
}
