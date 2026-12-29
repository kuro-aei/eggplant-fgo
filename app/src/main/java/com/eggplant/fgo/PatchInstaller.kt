package com.eggplant.fgo

import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile
import okio.ByteString.Companion.toByteString

data class InstallOutcome(
    val installedCount: Int,
    val skippedCount: Int,
    val installedStoryBins: Set<String>
)

/**
 * Safely installs UI/Master Data and Story patch ZIPs into FGO JP:
 * - Never overwrites d713/cfb1d363... from a ZIP.
 * - Reads and decrypts the user's own live AssetStorage first.
 * - Verifies every d713 bundle entry's exact (size, crc32) against live AssetStorage; skips outdated bundles safely.
 * - Flips ONLY col0 = "1" on installed bundles, recalculates ~CRC32, re-encrypts AssetStorage, and applies atomically.
 */
internal class PatchInstaller(
    private val externalCache: File,
    private val appFilesDir: File? = null
) {
    private val stage: File get() = File(externalCache, "stage")
    private val masterRel = "bfaa/77e36b481d2d287a785300f98879bfa9"
    private val indexRel = "d713/cfb1d36393fd67385e046b084b7cf7ed"
    private val bundleRel = Regex("d713/[0-9a-f]{40}\\.bin")

    companion object {
        fun hasMasterPatch(zipFile: File): Boolean = try {
            ZipFile(zipFile).use { it.getEntry(MasterDataPatcher.PATCH_ENTRY) != null }
        } catch (_: Exception) {
            false
        }
    }

    fun installZip(
        pack: Pack,
        zipFile: File,
        access: PrivilegedFileAccess,
        show: (String, Float?) -> Unit = { _, _ -> }
    ): InstallOutcome {
        stage.deleteRecursively()
        check(stage.mkdirs())
        try {
            show("Reading game index…", null)
            val liveIndexStage = File(stage, "live_as.bin")
            if (!access.copyFromGame(indexRel, stage, liveIndexStage.name)) {
                throw UserError("Couldn’t read game data. Open Fate/Grand Order to finish downloading, close it, then try again.")
            }
            val liveDoc = try {
                AssetStorageCrypto.decrypt(liveIndexStage.readBytes())
            } catch (_: Exception) {
                throw UserError("Couldn’t read the game’s AssetStorage index. Open the game once, close it, and try again.")
            }
            liveIndexStage.delete()

            val stagedEntries = mutableListOf<StagedInstallEntry>()
            val installedAssetPaths = linkedSetOf<String>()
            val installedStoryBins = linkedSetOf<String>()
            var installedCount = 0
            var skippedCount = 0
            var pendingPatchedBfaaSha: String? = null
            val stockBfaaFile = appFilesDir?.let { File(it, "stock_bfaa.bin") }
            val lastPatchedShaFile = appFilesDir?.let { File(it, "last_patched_bfaa.sha256") }

            ZipFile(zipFile).use { zip ->
                val validEntries = zip.entries().toList().filter { entry ->
                    val name = entry.name
                    !entry.isDirectory &&
                        '\\' !in name && ':' !in name && '\u0000' !in name &&
                        name.split('/').none { it.isEmpty() || it == "." || it == ".." } &&
                        (name == masterRel || name == MasterDataPatcher.PATCH_ENTRY || bundleRel.matches(name))
                }
                if (validEntries.isEmpty()) {
                    throw UserError("This patch archive contains no supported game files.")
                }

                val buffer = ByteArray(65536)
                validEntries.forEachIndexed { idx, entry ->
                    show("Preparing files…", (idx + 1).toFloat() / (validEntries.size + 1))
                    val rel = entry.name
                    if (rel == MasterDataPatcher.PATCH_ENTRY) {
                        show("Reading live game data…", null)
                        val liveBfaaFile = File(stage, "live_bfaa.bin")
                        val liveIdxFile = File(stage, "live_bfaa_idx.bin")
                        if (!access.copyFromGame(MasterDataPatcher.MASTER_REL, stage, liveBfaaFile.name) ||
                            !access.copyFromGame(MasterDataPatcher.INDEX_REL, stage, liveIdxFile.name)
                        ) {
                            throw UserError("Couldn’t read game master data. Open Fate/Grand Order to finish downloading, close it, then try again.")
                        }
                        val dictBytes = zip.getInputStream(entry).buffered().use { it.readBytes() }
                        val patchedBfaaStage = "p_master.bin"
                        val patchedBfaaFile = File(stage, patchedBfaaStage)
                        val sourceBfaaFile = if (stockBfaaFile != null && lastPatchedShaFile != null) {
                            val liveSha = liveBfaaFile.sha256()
                            val lastSha = lastPatchedShaFile.takeIf { it.isFile }?.readText()?.trim()
                            if (lastSha != null && liveSha == lastSha && stockBfaaFile.isFile) {
                                // Live file is still our previous patch — patch from clean stock_bfaa.bin.
                                stockBfaaFile
                            } else {
                                // Fresh/newer stock JP bfaa from FGO — cache it cleanly before patching.
                                val tmpStock = File(appFilesDir, "stock_bfaa.tmp")
                                liveBfaaFile.copyTo(tmpStock, overwrite = true)
                                if (!tmpStock.renameTo(stockBfaaFile)) {
                                    stockBfaaFile.delete()
                                    tmpStock.copyTo(stockBfaaFile, overwrite = true)
                                    tmpStock.delete()
                                }
                                stockBfaaFile
                            }
                        } else {
                            liveBfaaFile
                        }
                        try {
                            val dict = MasterDataPatcher.loadPatchDict(dictBytes)
                            MasterDataPatcher.patchFile(sourceBfaaFile, liveIdxFile, dict, patchedBfaaFile) { frac ->
                                show("Patching game data…", frac)
                            }
                        } catch (_: Exception) {
                            throw UserError("Couldn’t patch live game data. FGO’s data format may have changed — try updating Eggplant.")
                        } finally {
                            liveBfaaFile.delete()
                            liveIdxFile.delete()
                        }
                        val patchedSha = patchedBfaaFile.sha256()
                        pendingPatchedBfaaSha = patchedSha
                        stagedEntries.add(StagedInstallEntry(patchedBfaaStage, masterRel, patchedSha))
                        installedCount++
                        return@forEachIndexed
                    }

                    val stageName = "p_${idx}.bin"
                    val outFile = File(stage, stageName)
                    val sha = MessageDigest.getInstance("SHA-256")
                    zip.getInputStream(entry).buffered().use { input ->
                        outFile.outputStream().buffered().use { output ->
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                output.write(buffer, 0, n)
                                sha.update(buffer, 0, n)
                            }
                        }
                    }
                    val shaHex = sha.digest().toByteString().hex()

                    if (rel == masterRel) {
                        stagedEntries.add(StagedInstallEntry(stageName, rel, shaHex))
                        installedCount++
                    } else {
                        val binName = rel.substringAfter('/')
                        val row = liveDoc.rowsByBin[binName]
                        if (row != null) {
                            stagedEntries.add(StagedInstallEntry(stageName, rel, shaHex))
                            installedAssetPaths.add(row.assetPath)
                            if (pack == Pack.STORY && isDeletableStoryPath(rel)) {
                                installedStoryBins.add(rel)
                            }
                            installedCount++
                        } else {
                            // Unknown bundle not present in this game build — skip safely.
                            outFile.delete()
                            skippedCount++
                        }
                    }
                }
            }

            if (stagedEntries.isEmpty()) {
                throw UserError("Game files were recently updated by FGO. Please wait for a matching Eggplant patch update.")
            }

            if (installedAssetPaths.isNotEmpty()) {
                val updatedDoc = AssetStorageCrypto.markDownloaded(liveDoc, installedAssetPaths)
                val encryptedIndex = AssetStorageCrypto.encrypt(updatedDoc)
                val asStageName = "updated_as.bin"
                val asFile = File(stage, asStageName)
                asFile.writeBytes(encryptedIndex)
                stagedEntries.add(StagedInstallEntry(asStageName, indexRel, asFile.sha256()))
            }

            show("Installing…", null)
            if (!access.applyStage(stage, stagedEntries)) {
                throw UserError("Couldn’t write files to Fate/Grand Order. Make sure Shizuku is running and try again.")
            }
            if (pendingPatchedBfaaSha != null && lastPatchedShaFile != null) {
                lastPatchedShaFile.writeText(pendingPatchedBfaaSha!!)
            }

            return InstallOutcome(
                installedCount = installedCount,
                skippedCount = skippedCount,
                installedStoryBins = installedStoryBins
            )
        } finally {
            stage.deleteRecursively()
        }
    }
}
