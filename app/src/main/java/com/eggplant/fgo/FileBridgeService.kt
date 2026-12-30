package com.eggplant.fgo

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

internal val GAME_FILES get() = "/sdcard/Android/data/$activeGamePackage/files/data"
private const val STAGE_EMULATED = "/storage/emulated/0/Android/data/com.eggplant.fgo/cache/stage"
private const val STAGE_SDCARD = "/sdcard/Android/data/com.eggplant.fgo/cache/stage"

private val SAFE_STAGE_NAME = Regex("[A-Za-z0-9._-]{1,80}")
private val GAME_BUNDLE_REL = Regex("d713/[0-9a-f]{40}\\.bin")
private val SHA256_HEX = Regex("[0-9a-f]{64}")

internal fun isAllowedGamePath(relativePath: String): Boolean =
    relativePath == "bfaa/77e36b481d2d287a785300f98879bfa9" ||
        relativePath == "bfaa/cfd0ddbb7e54f43c9ad8611729b968cf" ||
        relativePath == "d713/cfb1d36393fd67385e046b084b7cf7ed" ||
        GAME_BUNDLE_REL.matches(relativePath)

internal fun isDeletableStoryPath(relativePath: String): Boolean =
    GAME_BUNDLE_REL.matches(relativePath) &&
        relativePath != "d713/25808169d9f0bb29571c64e7c22e850a4dcb0981.bin"

internal fun isSafeStageName(name: String): Boolean =
    SAFE_STAGE_NAME.matches(name) && name != "." && name != ".."

internal fun checkStage(path: String) {
    require(path == STAGE_EMULATED || path == STAGE_SDCARD) { "Invalid stage path: $path" }
    val canonical = File(path).canonicalPath
    require(canonical == STAGE_EMULATED || canonical == STAGE_SDCARD) { "Unexpected canonical stage path" }
}

internal fun command(vararg args: String): Boolean {
    val process = ProcessBuilder(*args).redirectErrorStream(true)
        .redirectOutput(File("/dev/null")).start()
    process.outputStream.close()
    return try {
        process.waitFor(45, TimeUnit.SECONDS) && process.exitValue() == 0
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}

// Shizuku constructs this class in its own privileged process.
class FileBridgeService : IFileBridge.Stub() {
    private fun stopped(stageDirectory: String, block: (File) -> Unit): Boolean = try {
        checkStage(stageDirectory)
        check(command("/system/bin/am", "force-stop", "--user", "0", activeGamePackage))
        block(File(stageDirectory))
        true
    } catch (_: Exception) {
        false
    }

    private fun copy(source: File, target: File) {
        require(source.isFile && source.length() in 1..128L * 1024 * 1024)
        target.parentFile?.let { parent ->
            check(parent.isDirectory || parent.mkdirs())
        }
        check(!Files.isSymbolicLink(source.toPath()) && !Files.isSymbolicLink(target.toPath()))
        source.inputStream().buffered().use { input ->
            target.outputStream().buffered().use { output -> input.copyTo(output, 65536) }
        }
        check(target.length() == source.length())
    }

    override fun selectGame(packageName: String): Boolean {
        if (packageName !in GAME_TARGETS) return false
        activeGamePackage = packageName
        return true
    }

    override fun capture(stageDirectory: String) = stopped(stageDirectory) { stage ->
        originals.forEachIndexed { i, relative ->
            copy(File(GAME_FILES, relative), stage.slot(i))
        }
    }

    override fun restoreSnapshot(stageDirectory: String, digests: String) = stopped(stageDirectory) { stage ->
        check(stage.digests() == digests)
        val hashes = digests.split(',')
        originals.forEachIndexed { i, relative ->
            val original = File(GAME_FILES, relative)
            val temp = File(original.parentFile, ".eggplant-restore")
            try {
                copy(stage.slot(i), temp)
                check(temp.sha256() == hashes[i])
                Files.move(temp.toPath(), original.toPath(), ATOMIC_MOVE)
            } finally {
                temp.delete()
            }
        }
    }

    override fun copyFromGame(relativePath: String, stageDirectory: String, stageName: String): Boolean =
        try {
            checkStage(stageDirectory)
            require(isAllowedGamePath(relativePath) && isSafeStageName(stageName))
            val src = File(GAME_FILES, relativePath)
            val dst = File(stageDirectory, stageName)
            copy(src, dst)
            true
        } catch (_: Exception) {
            false
        }

    override fun applyStage(stageDirectory: String, manifestText: String): Boolean =
        stopped(stageDirectory) { stage ->
            val lines = manifestText.lineSequence().filter { it.isNotBlank() }.toList()
            require(lines.isNotEmpty())
            for (line in lines) {
                val parts = line.split('|')
                require(parts.size == 3)
                val (stageName, relativePath, expectedSha) = parts
                require(isSafeStageName(stageName) && isAllowedGamePath(relativePath) && SHA256_HEX.matches(expectedSha))
                val src = File(stage, stageName)
                val dst = File(GAME_FILES, relativePath)
                dst.parentFile?.let { check(it.isDirectory || it.mkdirs()) }
                val temp = File(dst.parentFile, ".eggplant-apply-$stageName")
                try {
                    copy(src, temp)
                    check(temp.sha256() == expectedSha)
                    Files.move(temp.toPath(), dst.toPath(), ATOMIC_MOVE)
                } finally {
                    temp.delete()
                }
            }
        }

    override fun deleteGameFiles(relativePaths: String): Boolean = try {
        check(command("/system/bin/am", "force-stop", "--user", "0", activeGamePackage))
        for (rel in relativePaths.lineSequence().map(String::trim).filter(String::isNotEmpty)) {
            require(isDeletableStoryPath(rel))
            val target = File(GAME_FILES, rel)
            if (target.exists() && !Files.isSymbolicLink(target.toPath())) {
                target.delete()
            }
        }
        true
    } catch (_: Exception) {
        false
    }

    override fun destroy() = exitProcess(0)
}
