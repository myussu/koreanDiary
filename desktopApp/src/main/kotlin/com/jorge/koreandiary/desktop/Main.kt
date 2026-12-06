package com.jorge.koreandiary.desktop

import androidx.compose.runtime.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.jorge.koreandiary.desktop.ui.DiaryApp
import com.jorge.koreandiary.desktop.ui.KoreanDiaryTheme
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

fun main() = application {
    val state = rememberWindowState(width = 1200.dp, height = 820.dp)
    var closing by remember { mutableStateOf(false) }
    // La versión nueva ya bajada y comprobada: se instala cuando la app termina de cerrarse.
    var install by remember { mutableStateOf<File?>(null) }
    Window(onCloseRequest = { closing = true }, title = "Korean Diary", state = state) {
        LaunchedEffect(window) {
            withFrameNanos { }
            com.jorge.koreandiary.ink.WindowsPen.attach(window)
        }
        KoreanDiaryTheme(dark = isSystemInDarkTheme()) {
            DiaryApp(
                closing = closing,
                onClosed = {
                    install?.let { runCatching { DesktopUpdater.launchInstaller(it) } }
                    exitApplication()
                },
                onInstall = { zip ->
                    install = zip
                    closing = true
                },
                chooseZip = { chooseZip(window) },
            )
        }
    }
}

/** Diálogo nativo para elegir la copia .zip exportada desde el celular. */
private fun chooseZip(parent: Frame): File? {
    val dialog = FileDialog(parent, "Importar copia del celular", FileDialog.LOAD)
    return try {
        // Windows filtra por este patrón; macOS y Linux por el FilenameFilter.
        dialog.file = "*.zip"
        dialog.setFilenameFilter { _, name -> name.endsWith(".zip", ignoreCase = true) }
        dialog.isVisible = true
        dialog.file?.let { File(dialog.directory, it) }
    } finally {
        dialog.dispose()
    }
}
