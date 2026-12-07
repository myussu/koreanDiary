package com.jorge.koreandiary.ui.page

import android.Manifest
import android.content.Context
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Text
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.BuildConfig
import com.jorge.koreandiary.ai.ShareFlow
import com.jorge.koreandiary.ink.InkStroke
import com.jorge.koreandiary.ink.renderPage
import com.jorge.koreandiary.mascot.MascotMood
import com.jorge.koreandiary.scene.SceneImageJob
import com.jorge.koreandiary.scene.SceneImages
import com.jorge.koreandiary.ui.AppMascot
import com.jorge.koreandiary.ui.AppTextButton
import com.jorge.koreandiary.voice.KoreanSpeech
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

internal const val keyboardEntryAvailable = false
internal const val pageZoomEnabled = false
@Composable internal fun KeyboardEntry(vm: PageViewModel, text: String, enabled: Boolean) {}
internal val pageTestTextEnabled get() = BuildConfig.PRUEBA
internal fun AppContainer.pageSpeech() = KoreanSpeech(app)

/** Convierte la tinta de la hoja en un PNG blanco/tinta oscura para leer la letra con la IA. */
internal suspend fun renderSheetPng(
    strokes: List<InkStroke>,
    width: Int,
    height: Int,
    lineHeight: Float,
): ByteArray = withContext(Dispatchers.Default) {
    val bmp = renderPage(strokes, width, minHeight = 1, lineHeight = lineHeight)
    try {
        ByteArrayOutputStream().use { out ->
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    } finally {
        bmp.recycle()
    }
}

@Composable
internal fun KeepPageAwake(awake: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, awake) {
        view.keepScreenOn = awake
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
internal fun HandlePageShare(vm: PageViewModel): Boolean {
    val context = LocalContext.current
    LaunchedEffect(vm) {
        vm.shareIntents.collect { request ->
            try {
                val intent = if (request.strokes.isEmpty()) {
                    ShareFlow.textIntent(context, request.prompt)
                } else {
                    val file = withContext(Dispatchers.IO) {
                        val bmp = renderPage(request.strokes, request.width, request.height, request.lineHeight)
                        try {
                            ShareFlow.writePagePng(context, bmp)
                        } finally {
                            bmp.recycle()
                        }
                    }
                    ShareFlow.buildIntent(context, request.prompt, file)
                }
                context.startActivity(intent)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                vm.showMessage("No se pudo abrir el menú para compartir.")
            }
        }
    }
    return false
}

@Composable
internal fun rememberPasteText(): () -> String? {
    val context = LocalContext.current
    return {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        }.getOrNull()
    }
}

@Composable
internal fun rememberDictation(listening: Boolean, onDictate: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) onDictate() }
    return {
        if (listening || ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) onDictate()
        else mic.launch(Manifest.permission.RECORD_AUDIO)
    }
}

@Composable
internal fun PageMascot(container: AppContainer, mood: MascotMood, size: Dp, modifier: Modifier) =
    AppMascot(container.mascotPack, mood, size, modifier)

@Composable
internal fun SceneImageActions(container: AppContainer, pageId: Long, vm: PageViewModel) {
    if (SceneImages.PAUSED) return
    var open by remember { mutableStateOf(false) }
    val jobs by container.sceneImages.jobs.collectAsStateWithLifecycle()
    AppTextButton(onClick = { open = true }) { Text(if (jobs[pageId] == SceneImageJob.Painting) "Pintando…" else "Imagen") }
    if (open) SceneImageDialog(container.sceneImages, pageId, vm) { open = false }
}

/** Lado corto de la pantalla completa (con barras incluidas): el ancho del celular en vertical. */
@Composable
internal fun rememberPaperWidth(): Dp {
    val context = LocalContext.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    return remember(configuration, density) {
        val wm = context.getSystemService(WindowManager::class.java)
        val px = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            minOf(bounds.width(), bounds.height())
        } else {
            @Suppress("DEPRECATION")
            val metrics = DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
            minOf(metrics.widthPixels, metrics.heightPixels)
        }
        with(density) { px.toDp() }
    }
}
