package com.jorge.koreandiary.ui.page

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.DialogProperties
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.desktop.DesktopPaths
import com.jorge.koreandiary.desktop.ui.awaitSwingDialog
import com.jorge.koreandiary.data.db.PageStatus
import com.jorge.koreandiary.ink.InkStroke
import com.jorge.koreandiary.mascot.*
import com.jorge.koreandiary.ui.*
import com.jorge.koreandiary.voice.KoreanSpeech
import com.sun.jna.platform.win32.Kernel32
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import java.awt.*
import java.awt.datatransfer.*
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

internal const val pageTestTextEnabled = false
internal const val keyboardEntryAvailable = true
internal const val pageZoomEnabled = true
internal fun AppContainer.pageSpeech() = KoreanSpeech()

@Composable internal fun KeyboardEntry(vm: PageViewModel, text: String, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    AppTextButton(onClick = { open = true }, enabled = enabled) { Text("Teclado") }
    if (!open) return
    var draft by remember { mutableStateOf(text) }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    // Un clic fuera del cuadro no lo cierra: se perdía la página que estabas escribiendo.
    AlertDialog(onDismissRequest = { if (!saving) open = false }, properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Escribir con el teclado") }, text = {
        Column {
            OutlinedTextField(draft, { draft = it }, label = { Text("Texto en coreano") }, enabled = !saving,
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp))
            saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        AppButton(onClick = { vm.reviewTyped(draft); open = false }, enabled = !saving && draft.isNotBlank()) { Text("Revisar texto") }
    }, dismissButton = {
        Row {
            AppTextButton(onClick = { open = false }, enabled = !saving) { Text("Cancelar") }
            if (vm.state.value.page?.status == PageStatus.DRAFT) AppTextButton(onClick = {
                saving = true
                val save = vm.saveTypedDraft(draft)
                scope.launch {
                    try {
                        save.await()
                        open = false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        saveError = e.message
                        saving = false
                    }
                }
            }, enabled = !saving && draft.isNotBlank()) { Text(if (saving) "Guardando…" else "Guardar borrador") }
        }
    })
}

@Composable internal fun KeepPageAwake(awake: Boolean) {
    DisposableEffect(awake) {
        val continuous = Int.MIN_VALUE
        if (awake) Kernel32.INSTANCE.SetThreadExecutionState(continuous or 2)
        onDispose { if (awake) Kernel32.INSTANCE.SetThreadExecutionState(continuous) }
    }
}

@Composable internal fun rememberPaperWidth() = 820.dp
@Composable internal fun rememberPasteText(): () -> String? = {
    runCatching { Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String }.getOrNull()
}
@Composable internal fun rememberDictation(listening: Boolean, onDictate: () -> Unit) = onDictate

@Composable internal fun PageMascot(container: AppContainer, mood: MascotMood, size: Dp, modifier: Modifier) {
    val paper = LocalPaperStyle.current
    val custom by produceState<ImageBitmap?>(null, container, mood) {
        value = withContext(Dispatchers.IO) {
            val dir = File(DesktopPaths.files, "mascot")
            val f = File(dir, mood.storedName + ".png").takeIf(File::isFile) ?: File(dir, "idle.png")
            if (f.isFile) runCatching { Image.makeFromEncoded(f.readBytes()).use { it.toComposeImageBitmap() } }.getOrNull() else null
        }
    }
    Mascot(mood, size, paper.ink, paper.background, MaterialTheme.colorScheme.secondary, modifier, custom)
}

@Composable internal fun SceneImageActions(container: AppContainer, pageId: Long, vm: PageViewModel) {
    if (!remember(container, pageId) { container.sceneImages.file(pageId).isFile }) return
    var open by remember { mutableStateOf(false) }
    AppTextButton(onClick = { open = true }) { Text("Imagen") }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text("Imagen de la escena") },
        text = { SceneThumb(container.sceneImages, pageId, 320.dp, 360.dp) },
        confirmButton = { AppTextButton(onClick = { open = false }) { Text("Cerrar") } })
}

@Composable internal fun HandlePageShare(vm: PageViewModel): Boolean {
    var request by remember(vm) { mutableStateOf<PageShare?>(null) }
    var info by remember(vm) { mutableStateOf("") }
    var savingImage by remember(vm) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun copy(prompt: String) = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(prompt), null)
    }.fold({ "Texto copiado. Pégalo en tu chat." }, { "El portapapeles está ocupado. Vuelve a copiar el texto." })
    LaunchedEffect(vm) { vm.shareIntents.collect { info = "Copia las instrucciones para enviarlas a tu chat."; request = it } }
    val share = request ?: return false
    AlertDialog(onDismissRequest = { if (!savingImage) request = null }, title = { Text("Compartir con un chat") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(info)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ChatGPT" to "https://chatgpt.com/", "Claude" to "https://claude.ai/").forEach { (name, url) ->
                        AppOutlinedButton(onClick = {
                            info = copy(share.prompt)
                            runCatching { Desktop.getDesktop().browse(java.net.URI(url)) }
                                .onFailure { info = "Abre $name en tu navegador. " + info }
                        }) { Text("Abrir $name") }
                    }
                }
                if (share.strokes.isNotEmpty()) {
                    Text("Guarda la hoja si quieres adjuntarla al mismo mensaje.")
                    AppOutlinedButton(enabled = !savingImage, onClick = {
                        savingImage = true
                        scope.launch {
                            try {
                                val target = awaitSwingDialog { parent ->
                                    val dialog = FileDialog(parent, "Guardar la hoja manuscrita", FileDialog.SAVE)
                                    try {
                                        dialog.file = "pagina.png"
                                        dialog.isVisible = true
                                        dialog.file?.let { name ->
                                            File(dialog.directory, if (name.endsWith(".png", true)) name else "$name.png")
                                        }
                                    } finally { dialog.dispose() }
                                }
                                if (target != null) {
                                    info = "Guardando imagen…"
                                    withContext(Dispatchers.IO) { ImageIO.write(renderSheet(share), "png", target) }
                                    info = "Imagen guardada en " + target.name
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                info = "No se pudo guardar la imagen: " + e.message
                            } finally {
                                savingImage = false
                            }
                        }
                    }) { Text(if (savingImage) "Guardando…" else "Guardar imagen…") }
                }
                Text("Cuando tengas la respuesta, vuelve a la página y pégala.")
            }
        }, confirmButton = { AppButton(onClick = { request = null }, enabled = !savingImage) { Text("Continuar") } },
        dismissButton = { AppTextButton(onClick = { info = copy(share.prompt) }) { Text("Copiar texto") } })
    return true
}

/**
 * Convierte los trazos de la hoja en una imagen PNG de alto contraste (tinta oscura sobre papel blanco,
 * recortada al contenido escrito y con un pequeño margen) para enviarla a la IA cuando se lee la letra.
 */
internal suspend fun renderSheetPng(
    strokes: List<InkStroke>,
    width: Int,
    height: Int,
    lineHeight: Float,
): ByteArray = withContext(Dispatchers.Default) {
    val image = renderSheet(PageShare("", strokes, width, height, lineHeight), cropToInk = true)
    ByteArrayOutputStream().use { out ->
        ImageIO.write(image, "png", out)
        out.toByteArray()
    }
}

private const val MAX_SHEET_WIDTH = 2048
private const val MAX_SHEET_HEIGHT = 8192

private fun renderSheet(share: PageShare, cropToInk: Boolean = false): BufferedImage {
    val step = share.lineHeight.takeIf { it.isFinite() && it > 1f } ?: 64f
    val lastY = share.strokes.maxOfOrNull { it.maxY }?.takeIf { it.isFinite() } ?: 0f
    val maxX = share.strokes.maxOfOrNull { it.maxX }?.takeIf { it.isFinite() } ?: 0f
    val margin = if (cropToInk) 24f else 0f
    val contentW = maxOf(share.width.coerceAtLeast(1).toFloat(), maxX)
    val contentH = if (cropToInk) maxOf(step * 1.5f, lastY + step * 0.8f)
    else maxOf(share.height.coerceAtLeast(1).toFloat(), lastY + step)
    val rawW = contentW + margin * 2f
    val rawH = contentH + margin * 2f
    val scale = minOf(1f, MAX_SHEET_WIDTH / rawW, MAX_SHEET_HEIGHT / rawH)
    val width = (rawW * scale).toInt().coerceIn(1, MAX_SHEET_WIDTH)
    val height = (rawH * scale).toInt().coerceIn(1, MAX_SHEET_HEIGHT)
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    try {
        g.color = java.awt.Color.WHITE
        g.fillRect(0, 0, width, height)
        g.scale(scale.toDouble(), scale.toDouble())
        if (margin > 0f) g.translate(margin.toDouble(), margin.toDouble())
        g.color = java.awt.Color(0xd5dce6)
        var y = step
        while (y < contentH) { g.drawLine(0, y.toInt(), contentW.toInt(), y.toInt()); y += step }
        g.color = java.awt.Color(0x1a1a2e)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.stroke = BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for (stroke in share.strokes) {
            val head = stroke.points.firstOrNull() ?: continue
            if (stroke.points.size == 1) g.fillOval(head.x.toInt() - 2, head.y.toInt() - 2, 5, 5)
            else {
                val path = Path2D.Float()
                path.moveTo(head.x, head.y)
                stroke.points.drop(1).forEach { path.lineTo(it.x, it.y) }
                g.draw(path)
            }
        }
    } finally { g.dispose() }
    return image
}
