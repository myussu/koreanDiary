package com.jorge.koreandiary.desktop.ui

import kotlinx.coroutines.suspendCancellableCoroutine
import java.awt.FileDialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.io.File
import javax.swing.SwingUtilities
import kotlin.coroutines.resumeWithException

/**
 * Abre un diálogo modal de AWT/Swing en el siguiente turno del EDT, fuera de
 * `FlushCoroutineDispatcher.flush()` y del manejo de clics de Compose.
 *
 * Abrir un diálogo modal dentro de `flush()` arranca un bucle de eventos anidado en el mismo hilo
 * del EDT; al redibujar o perder el foco, Compose reentra en `flush()` antes de limpiar
 * `immediateTasksSwap`, vuelve a ejecutar una continuación ya terminada (como la del clic) y
 * `kotlinx.coroutines` falla con `CoroutinesInternalError`.
 */
internal suspend fun <T> awaitSwingDialog(show: (parent: Frame?) -> T): T = suspendCancellableCoroutine { cont ->
    SwingUtilities.invokeLater {
        if (!cont.isActive) return@invokeLater
        val result = runCatching {
            val parent = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow as? Frame
            show(parent)
        }
        if (cont.isActive) {
            result.fold(
                onSuccess = { cont.resumeWith(Result.success(it)) },
                onFailure = { cont.resumeWithException(it) },
            )
        }
    }
}

/** Selector nativo de Windows para el archivo JSON del cliente OAuth de escritorio de Google. */
internal suspend fun chooseDriveClientFile(): File? = awaitSwingDialog { parent ->
    val dialog = FileDialog(parent, "Elige el cliente OAuth de escritorio de Google", FileDialog.LOAD)
    try {
        // Windows filtra por este patrón; macOS y Linux, por el FilenameFilter.
        dialog.file = "*.json"
        dialog.setFilenameFilter { _, name -> name.endsWith(".json", ignoreCase = true) }
        dialog.isVisible = true
        dialog.file?.let { File(dialog.directory, it) }
    } finally {
        dialog.dispose()
    }
}
