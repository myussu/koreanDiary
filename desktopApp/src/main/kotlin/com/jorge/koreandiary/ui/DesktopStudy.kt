package com.jorge.koreandiary.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.desktop.ui.awaitSwingDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.IOException

// Lo que Estudio (shared/src/diaryUi) necesita de la PC. El celular tiene lo suyo en AndroidStudy.kt.

/** «Prueba: bien» y «Prueba: mal» son de la versión de prueba del celular; en la PC se responde con «Teclado». */
internal const val studyTestButtons = false

/** Los minutos hablados son de la conversación por voz, que está solo en el celular. */
@Composable
internal fun talkSummary(container: AppContainer): String? = null

/** Una lista de gramática pesa unos KB; más que esto no es una lista. */
private const val MAX_TXT_BYTES = 5L * 1024 * 1024

/** «Elegir archivo TXT»: el diálogo de Windows; entrega el texto o por qué no se pudo leer. */
@Composable
internal fun rememberTextFilePicker(onRead: (Result<String>) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val deliver by rememberUpdatedState(onRead)
    var picking by remember { mutableStateOf(false) }
    return {
        if (!picking) {
            picking = true
            scope.launch {
                try {
                    val file = awaitSwingDialog { parent ->
                        val dialog = FileDialog(parent, "Elegir la lista de gramática (TXT)", FileDialog.LOAD)
                        try {
                            // Windows filtra por este patrón; otros sistemas, por el FilenameFilter.
                            dialog.file = "*.txt"
                            dialog.setFilenameFilter { _, name -> name.endsWith(".txt", ignoreCase = true) }
                            dialog.isVisible = true
                            dialog.file?.let { File(dialog.directory, it) }
                        } finally {
                            dialog.dispose()
                        }
                    }
                    if (file != null) {
                        val read = try {
                            Result.success(withContext(Dispatchers.IO) { readTextFile(file) })
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(IOException("No se pudo leer «${file.name}»: ${e.message ?: e.javaClass.simpleName}"))
                        }
                        deliver(read)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    deliver(Result.failure(IOException("No se pudo abrir el selector de archivos: ${e.message ?: e.javaClass.simpleName}")))
                } finally {
                    picking = false
                }
            }
        }
    }
}

/** El Bloc de notas guarda en UTF-8 (con o sin marca) o en UTF-16: se lee cualquiera de los tres. */
internal fun readTextFile(file: File): String {
    if (file.length() > MAX_TXT_BYTES) throw IOException("el archivo es demasiado grande para ser una lista")
    val bytes = file.readBytes()
    fun marked(a: Int, b: Int) = bytes.size >= 2 && bytes[0] == a.toByte() && bytes[1] == b.toByte()
    return when {
        marked(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        marked(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        else -> bytes.toString(Charsets.UTF_8).removePrefix("﻿")
    }
}

/** Copia un texto al portapapeles de Windows; false si otra aplicación lo tiene ocupado. */
@Composable
internal fun rememberCopyText(): (String) -> Boolean = { text ->
    runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }.isSuccess
}

/** En Windows AnkiConnect no requiere permiso del sistema operativo. */
@Composable
internal fun rememberAnkiPermissionRequester(onResult: (Boolean) -> Unit): () -> Unit = { onResult(true) }

/** En Windows Anki corre en la propia PC; no hace falta abrir la sincronización de AnkiDroid. */
@Composable
internal fun rememberAnkiSyncLauncher(onError: (String) -> Unit): (() -> Unit)? = null
