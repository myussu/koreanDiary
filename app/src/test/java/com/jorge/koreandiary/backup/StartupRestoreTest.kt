package com.jorge.koreandiary.backup

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class StartupRestoreTest {

    private class FakeOps(
        private val dir: File,
        var pending: PendingRestore? = null,
        var unverified: Boolean = false,
        var storedRollbackPath: String? = null,
        var applyHook: (Int) -> Unit = {},
        var opensHook: (Int) -> Boolean = { true },
    ) : StartupRestore.Ops {
        override val defaultUndo = File(dir, "antes-de-importar.zip").apply { writeText("undo-default") }
        val events = mutableListOf<String>()
        val extractedArchives = mutableListOf<File>()
        var lastNotice: String? = null
        private var applyCalls = 0
        private var opensCalls = 0

        override fun isUnverified() = unverified
        override fun rollbackPath() = storedRollbackPath
        override fun setUnverified(value: Boolean, rollbackPath: String?) {
            events += "setUnverified($value,${rollbackPath?.let { File(it).name }})"
            unverified = value
            storedRollbackPath = if (value) rollbackPath else null
        }

        override fun setNotice(text: String) { lastNotice = text }
        override fun pendingRestore() = pending
        override fun discardStaged() {
            events += "discardStaged"
            pending = null
        }

        override fun applyStaged() {
            applyCalls++
            events += "applyStaged#$applyCalls"
            applyHook(applyCalls)
        }

        override fun extractFrom(archive: File) {
            events += "extract(${archive.name})"
            extractedArchives += archive
        }

        override fun opens(): Boolean {
            opensCalls++
            events += "opens#$opensCalls"
            return opensHook(opensCalls)
        }
    }

    @Test fun applyStagedFailureTriggersRollbackInsteadOfLeavingPartialState() {
        val dir = Files.createTempDirectory("kd-restore-test").toFile()
        try {
            val ops = FakeOps(
                dir = dir,
                pending = PendingRestore(BackupFiles.KIND_IMPORT, 1_000L, 5),
                applyHook = { call -> if (call == 1) throw IOException("carpeta bloqueada") },
            )
            StartupRestore.runWith(ops)

            assertFalse("unverified debe quedar abajo tras revertir", ops.unverified)
            assertEquals(listOf(ops.defaultUndo), ops.extractedArchives)
            assertTrue(ops.events.indexOf("setUnverified(true,antes-de-importar.zip)") < ops.events.indexOf("applyStaged#1"))
            assertTrue("debió re-aplicar la copia de rollback", "applyStaged#2" in ops.events)
            assertTrue(ops.lastNotice.orEmpty().contains("Volvieron los datos"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun failedUndoRollsBackToPreUndoSnapshotNotToBrokenUndoZip() {
        val dir = Files.createTempDirectory("kd-undo-test").toFile()
        try {
            val preUndoSnapshot = File(dir, "koreandiary-antes-de-deshacer-2026-12-01.zip").apply { writeText("snapshot-bueno") }
            val ops = FakeOps(
                dir = dir,
                pending = PendingRestore(BackupFiles.KIND_UNDO, 1_000L, 5, rollbackPath = preUndoSnapshot.absolutePath),
                opensHook = { call -> call != 1 }, // falla al abrir la copia que se deshizo; abre bien al revertir
            )
            StartupRestore.runWith(ops)

            assertEquals(listOf(preUndoSnapshot), ops.extractedArchives)
            assertTrue("la copia en backups/auto no debe borrarse al revertir", preUndoSnapshot.exists())
            assertFalse(ops.unverified)
            assertTrue(ops.lastNotice.orEmpty().contains("Volvieron los datos"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun previousCrashWhileUnverifiedRollsBackAndDoesNotReapplyPendingRestore() {
        val dir = Files.createTempDirectory("kd-crash-restore").toFile()
        try {
            val preUndoSnapshot = File(dir, "koreandiary-antes-de-deshacer-2026-12-01.zip").apply { writeText("snapshot") }
            val ops = FakeOps(
                dir = dir,
                pending = PendingRestore(BackupFiles.KIND_UNDO, 1_000L, 5, rollbackPath = preUndoSnapshot.absolutePath),
                unverified = true,
                storedRollbackPath = preUndoSnapshot.absolutePath,
            )
            StartupRestore.runWith(ops)

            assertEquals(listOf(preUndoSnapshot), ops.extractedArchives)
            assertEquals("solo debe aplicar una vez (el rollback), sin re-aplicar el pending", 1, ops.events.count { it.startsWith("applyStaged") })
            assertFalse(ops.unverified)
        } finally {
            dir.deleteRecursively()
        }
    }
}
