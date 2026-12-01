package com.jorge.koreandiary.backup

import android.content.Context
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.create
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Importar una copia reemplaza la base y los archivos de la app. Eso no se puede hacer con la base
 * abierta, así que la pantalla de Ajustes solo deja la copia preparada y reinicia la app; aquí,
 * al arrancar y antes de abrir nada, se pone en su lugar.
 *
 * Dos redes de seguridad, porque una base que no abre dejaría la app sin poder arrancar:
 * - se marca `unverified` (con la ruta del snapshot de rollback) ANTES de tocar archivos vivos: si
 *   `applyStaged` falla a la mitad o la app muere en el proceso, se revierte al snapshot anterior;
 * - después de reemplazar se abre la base de verdad con Room; si falla, vuelven los datos de antes
 *   (en «Deshacer», el snapshot previo al deshacer, no el propio `antes-de-importar.zip`).
 */
object StartupRestore {

    internal interface Ops {
        fun isUnverified(): Boolean
        fun rollbackPath(): String?
        fun setUnverified(value: Boolean, rollbackPath: String? = null)
        fun setNotice(text: String)
        fun pendingRestore(): PendingRestore?
        fun discardStaged()
        fun applyStaged()
        fun extractFrom(archive: File)
        fun opens(): Boolean
        val defaultUndo: File
    }

    /** Se llama en `Application.onCreate`, antes de crear el `AppContainer`. */
    fun run(context: Context) {
        val files = BackupFiles(context)
        runWith(
            object : Ops {
                override fun isUnverified() = BackupStateStore.isUnverified(context)
                override fun rollbackPath() = BackupStateStore.rollbackPath(context)
                override fun setUnverified(value: Boolean, rollbackPath: String?) = BackupStateStore.setUnverified(context, value, rollbackPath)
                override fun setNotice(text: String) = BackupStateStore.setNotice(context, text)
                override fun pendingRestore() = files.pendingRestore()
                override fun discardStaged() = files.discardStaged()
                override fun applyStaged() = files.applyStaged()
                override fun extractFrom(archive: File) { archive.inputStream().use { files.extract(it) } }
                override fun opens() = opens(context)
                override val defaultUndo get() = files.undo
            },
        )
    }

    internal fun runWith(ops: Ops) {
        try {
            if (ops.isUnverified()) {
                rollback(ops)
                return
            }

            val pending = ops.pendingRestore()
            if (pending == null) {
                // Una preparación sin terminar (se cerró la app antes de confirmar) se descarta.
                ops.discardStaged()
                return
            }
            val rollbackFile = pending.rollbackPath?.takeIf { it.isNotBlank() }?.let(::File) ?: ops.defaultUndo
            // Se activa ANTES de applyStaged(): si falla a mitad del reemplazo o el proceso muere,
            // rollback() revierte al snapshot anterior y evita dejar base nueva con carpetas viejas.
            ops.setUnverified(true, rollbackFile.absolutePath)
            ops.applyStaged()
            if (!ops.opens()) {
                rollback(ops)
                return
            }
            ops.setUnverified(false)
            if (pending.kind == BackupFiles.KIND_UNDO) {
                ops.defaultUndo.delete()
                ops.setNotice("Listo: volvieron los datos que tenías antes de importar.")
            } else {
                val date = if (pending.exportedAt > 0) " del ${BackupFormat.dateLabel(pending.exportedAt)}" else ""
                ops.setNotice(
                    "Listo: ahora ves la copia$date (${BackupFormat.pagesLabel(pending.pages)}). " +
                        "Si era de otro celular, vuelve a escribir las claves de API en Ajustes.",
                )
            }
        } catch (e: Exception) {
            // Si applyStaged() ya empezó a tocar datos vivos, intentamos volver al snapshot anterior.
            if (ops.isUnverified()) {
                val rolledBack = runCatching { rollback(ops) }.isSuccess
                if (rolledBack) return
            }
            // Pase lo que pase, la app tiene que arrancar: no se reintenta en bucle.
            runCatching { ops.discardStaged() }
            ops.setUnverified(false)
            ops.setNotice(
                "No se pudo terminar de restaurar la copia (${e.message ?: e.javaClass.simpleName}). Vuelve a importarla desde Ajustes.",
            )
        }
    }

    /** Vuelve a los datos guardados justo antes de aplicar la restauración actual. */
    private fun rollback(ops: Ops) {
        val archive = ops.rollbackPath()?.let(::File) ?: ops.defaultUndo
        // Primero se baja la bandera: si esto también falla, no se intenta en cada arranque.
        ops.setUnverified(false)
        if (!archive.exists()) {
            ops.discardStaged()
            ops.setNotice("La copia importada no se pudo abrir y no quedó una copia anterior para volver atrás.")
            return
        }
        ops.extractFrom(archive)
        ops.applyStaged()
        if (ops.opens() && archive.absolutePath == ops.defaultUndo.absolutePath) {
            ops.defaultUndo.delete()
        }
        ops.setNotice(
            "La copia importada no se pudo abrir con esta versión de la app. Volvieron los datos que tenías antes.",
        )
    }

    /**
     * Abre la base con Room (identidad del esquema y migraciones incluidas) y hace una consulta.
     * Bloquea el hilo principal unos milisegundos, y solo en el arranque que sigue a una importación.
     */
    private fun opens(context: Context): Boolean {
        val database = AppDatabase.create(context)
        return try {
            runBlocking { database.diaryDao().pageCount() }
            true
        } catch (e: Exception) {
            false
        } finally {
            runCatching { database.close() }
        }
    }
}
