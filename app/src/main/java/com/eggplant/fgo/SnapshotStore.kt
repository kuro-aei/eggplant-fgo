package com.eggplant.fgo

import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import okio.ByteString.Companion.toByteString

internal val originals = listOf(
    "bfaa/77e36b481d2d287a785300f98879bfa9",
    "d713/25808169d9f0bb29571c64e7c22e850a4dcb0981.bin",
    "d713/cfb1d36393fd67385e046b084b7cf7ed"
)

internal data class StagedInstallEntry(
    val stageName: String,
    val relativeGamePath: String,
    val sha256: String
)

internal interface PrivilegedFileAccess : Closeable {
    fun capture(stage: File): Boolean
    fun restoreSnapshot(stage: File, digests: String): Boolean
    fun copyFromGame(relativePath: String, stage: File, stageName: String): Boolean = false
    fun applyStage(stage: File, entries: List<StagedInstallEntry>): Boolean = false
    fun deleteGameFiles(relativePaths: List<String>): Boolean = true
}

internal fun File.sha256(): String {
    require(isFile && length() in 1..128L * 1024 * 1024)
    val md = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            md.update(buffer, 0, n)
        }
    }
    return md.digest().toByteString().hex()
}

internal fun File.slot(index: Int) = resolve(originals[index].substringAfter('/'))
internal fun File.digests() = originals.indices.joinToString(",") { slot(it).sha256() }

// The sole restore source is a private, first-run snapshot, never a downloaded pack.
internal class SnapshotStore(private val files: File, private val externalCache: File) {
    private val backup = files.resolve("backups")
    private val pending = files.resolve("restore.pending")
    private val stage = externalCache.resolve("stage")

    fun hasBackup(): Boolean = backup.isDirectory && backup.resolve("metadata").isFile

    private fun storeCopy(source: File, target: File, revision: String) {
        val temp = files.resolve("snapshot.tmp")
        temp.deleteRecursively()
        check(temp.mkdir())
        try {
            for (i in originals.indices) source.slot(i).copyTo(temp.slot(i))
            val hashes = temp.digests()
            check(hashes == source.digests())
            temp.resolve("metadata").writeText("$revision\n$hashes")
            check(!target.exists())
            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE)
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun verified(source: File, revision: String): String {
        val hashes = source.digests()
        if (source.resolve("metadata").readText() != "$revision\n$hashes") {
            throw UserError("The backup is damaged or belongs to another game version. Use Clear Cache in the game.")
        }
        return hashes
    }

    private fun apply(source: File, revision: String, access: PrivilegedFileAccess) {
        val expected = verified(source, revision)
        for (i in originals.indices) source.slot(i).copyTo(stage.slot(i), overwrite = true)
        check(stage.digests() == expected)
        check(access.restoreSnapshot(stage, expected))
        check(access.capture(stage) && stage.digests() == expected)
    }

    fun preflight(restore: Boolean, revision: String): String? {
        if (pending.exists()) {
            verified(pending, revision)
            return null
        }
        if (backup.exists()) {
            verified(backup, revision)
            if (!restore) return "Your original backup is already saved."
        } else if (restore) {
            throw UserError("No backup found. Use Clear Cache in the game to restore its files.")
        }
        return null
    }

    fun ensureBackup(revision: String, access: PrivilegedFileAccess) {
        if (hasBackup()) return
        run(restore = false, revision = revision, access = access)
    }

    fun run(restore: Boolean, revision: String, access: PrivilegedFileAccess): String {
        stage.deleteRecursively()
        check(stage.mkdirs())
        try {
            if (pending.exists()) {
                apply(pending, revision, access)
                retirePending()
                return "Recovered the files from your interrupted restore. You can try restoring again."
            }
            preflight(restore, revision)?.let { return it }
            if (!access.capture(stage)) throw UserError(
                "Couldn’t read the game files. Finish downloading in the game, close it and try again."
            )
            if (!restore) {
                storeCopy(stage, backup, revision)
                return "Backup saved on this device."
            }
            storeCopy(stage, pending, revision)
            try {
                apply(backup, revision, access)
            } catch (failure: Exception) {
                try {
                    apply(pending, revision, access)
                } catch (_: Exception) {
                    throw UserError("Restore interrupted. Keep the game closed and choose Restore Original JP again to recover.")
                }
                retirePending()
                throw UserError("Restore failed. Your previous files were put back.")
            }
            retirePending()
            return "Your original files have been restored."
        } finally {
            stage.deleteRecursively()
        }
    }

    private fun retirePending() {
        val done = files.resolve("snapshot.tmp")
        done.deleteRecursively()
        Files.move(pending.toPath(), done.toPath(), ATOMIC_MOVE)
        done.deleteRecursively()
    }
}
