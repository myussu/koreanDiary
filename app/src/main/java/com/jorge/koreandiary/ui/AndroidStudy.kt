package com.jorge.koreandiary.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.BuildConfig
import com.jorge.koreandiary.conversation.ConversationMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate

// Lo que Estudio (shared/src/diaryUi) necesita de Android. La PC tiene lo suyo en DesktopStudy.kt.

/** Versión de prueba: «Prueba: bien» y «Prueba: mal» en el repaso rápido (docs/PRUEBAS.md). */
internal val studyTestButtons get() = BuildConfig.PRUEBA

/** Los minutos hablados para Estudio › «Resumen»; null si todavía no hay conversaciones. */
@Composable
internal fun talkSummary(container: AppContainer): String? {
    val conversations by container.conversations.sessions.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { container.conversations.refresh() }
    if (conversations.isEmpty()) return null
    val today = LocalDate.now()
    val talk = remember(conversations, today) { ConversationMath.stats(conversations, today) }
    return "Hoy ${ConversationMath.format(talk.secondsToday)} · en total ${ConversationMath.format(talk.secondsTotal)} " +
        "en ${talk.sessions} ${if (talk.sessions == 1) "sesión" else "sesiones"} (${talk.days} ${if (talk.days == 1) "día" else "días"})"
}

/** Una lista de gramática pesa unos KB; más que esto no es una lista. */
private const val MAX_TXT_BYTES = 5 * 1024 * 1024

/** «Elegir archivo TXT»: el selector de Android; entrega el texto o por qué no se pudo leer. */
@Composable
internal fun rememberTextFilePicker(onRead: (Result<String>) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val read = try {
                Result.success(
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use(::readLimitedTextFile).orEmpty()
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Result.failure(e)
            } catch (_: Exception) {
                Result.failure(IOException("No se pudo leer el archivo. Si está en Drive, revisa que tengas conexión."))
            }
            onRead(read)
        }
    }
    return {
        runCatching { picker.launch(arrayOf("text/*")) }
            .onFailure { onRead(Result.failure(IOException("No se encontró un selector de archivos en este dispositivo."))) }
    }
}

/** Lee un archivo de texto acotado en tamaño, tolerando UTF-8 (con o sin BOM) y UTF-16 de Windows. */
internal fun readLimitedTextFile(input: java.io.InputStream): String {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        if (out.size() + n > MAX_TXT_BYTES) throw IOException("El archivo es demasiado grande para ser una lista.")
        out.write(buf, 0, n)
    }
    val bytes = out.toByteArray()
    fun marked(a: Int, b: Int) = bytes.size >= 2 && bytes[0] == a.toByte() && bytes[1] == b.toByte()
    return when {
        marked(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        marked(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        else -> bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
    }
}

/** Copia un texto al portapapeles; false si no se pudo. */
@Composable
internal fun rememberCopyText(): (String) -> Boolean {
    val context = LocalContext.current
    return { text ->
        runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("prompt", text))
        }.isSuccess
    }
}

/** Pide el permiso de lectura/escritura de AnkiDroid en Android. */
@Composable
internal fun rememberAnkiPermissionRequester(onResult: (Boolean) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), onResult)
    return { launcher.launch(com.jorge.koreandiary.anki.AnkiDroid.PERMISSION) }
}

/** Abre la sincronización de AnkiDroid; null en escritorio donde Anki ya corre en la PC. */
@Composable
internal fun rememberAnkiSyncLauncher(onError: (String) -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    return {
        runCatching { context.startActivity(com.jorge.koreandiary.anki.AnkiDroid.syncIntent()) }
            .onFailure { onError("No se pudo abrir la sincronización de AnkiDroid.") }
    }
}
