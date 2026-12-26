package com.eggplant.fgo

import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SnapshotStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var files: File
    private lateinit var cache: File
    private lateinit var store: SnapshotStore
    private var live = mutableListOf("one", "two", "three")
    private var failedWrites = 0
    private var captures = 0
    private val access = object : PrivilegedFileAccess {
        override fun capture(stage: File): Boolean {
            captures++
            live.forEachIndexed { i, text -> stage.slot(i).writeText(text) }
            return true
        }

        override fun restoreSnapshot(stage: File, digests: String): Boolean {
            assertEquals(digests, stage.digests())
            live.indices.forEach { i ->
                live[i] = stage.slot(i).readText()
                if (failedWrites > 0) {
                    failedWrites--
                    return false
                }
            }
            return true
        }

        override fun close() = Unit
    }

    @Before fun setup() {
        files = temp.newFolder()
        cache = temp.newFolder()
        store = SnapshotStore(files, cache)
        store.run(false, "1", access)
        live = mutableListOf("four", "five", "six")
    }

    @Test fun firstBackupIsPreservedAndStageIsCleared() {
        store.run(false, "1", access)
        assertEquals(1, captures)
        store.run(true, "1", access)
        assertEquals(listOf("one", "two", "three"), live)
        assertFalse(cache.resolve("stage").exists())
        assertFalse(files.resolve("restore.pending").exists())
    }

    @Test fun rejectMismatchedGameRevisionBeforeStoppingGame() {
        assertThrows(UserError::class.java) { store.run(true, "2", access) }
        assertEquals(1, captures)
    }

    @Test fun rejectDamagedBackup() {
        files.resolve("backups").slot(1).writeText("wrong")
        assertThrows(UserError::class.java) { store.run(true, "1", access) }
        assertEquals(1, captures)
        assertFalse(cache.resolve("stage").exists())
    }

    @Test fun failureAfterOneFileRollsBack() {
        failedWrites = 1
        assertThrows(UserError::class.java) { store.run(true, "1", access) }
        assertEquals(listOf("four", "five", "six"), live)
        assertFalse(files.resolve("restore.pending").exists())
    }

    @Test fun interruptedRollbackRecoversOnNextRun() {
        failedWrites = 2
        assertThrows(UserError::class.java) { store.run(true, "1", access) }
        assertTrue(files.resolve("restore.pending").isDirectory)
        live[0] = "incomplete"
        SnapshotStore(files, cache).run(true, "1", access)
        assertEquals(listOf("four", "five", "six"), live)
        assertFalse(files.resolve("restore.pending").exists())
    }
}
