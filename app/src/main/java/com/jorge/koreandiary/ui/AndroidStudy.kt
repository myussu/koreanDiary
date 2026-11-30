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
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(IOException("No se pudo leer el archivo. Si está en Drive, revisa que tengas conexión."))
            }
            onRead(read)
        }
    }
    return { picker.launch(arrayOf("text/*")) }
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
