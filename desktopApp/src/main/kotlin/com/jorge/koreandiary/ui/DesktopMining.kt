package com.jorge.koreandiary.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.AudioSource
import com.jorge.koreandiary.ai.ImageAttachment
import com.jorge.koreandiary.desktop.PhotoFile
import com.jorge.koreandiary.desktop.WindowsAudioDecoder
import com.jorge.koreandiary.desktop.ui.awaitSwingDialog
import com.jorge.koreandiary.listen.PcmAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip

// Lo que «+ Agregar oración» (shared/src/diaryUi) necesita de la PC. El celular tiene lo suyo en AndroidMining.kt.

/** [camera] es null donde no hay cámara. */
internal class PhotoPicker(val camera: (() -> Unit)?, val pick: () -> Unit)

/** Un solo diálogo de archivos a la vez, aunque pulses dos veces. */
private val picking = AtomicBoolean()

private fun pickFiles(scope: CoroutineScope, title: String, extensions: List<String>, multiple: Boolean, onError: (String) -> Unit, onFiles: suspend (List<File>) -> Unit) {
    if (!picking.compareAndSet(false, true)) return
    scope.launch {
        val files = try {
            awaitSwingDialog { parent ->
                val dialog = FileDialog(parent, title, FileDialog.LOAD)
                try {
                    // Windows filtra por este patrón; otros sistemas, por el FilenameFilter.
                    dialog.file = extensions.joinToString(";") { "*.$it" }
                    dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in extensions }
                    dialog.isMultipleMode = multiple
                    dialog.isVisible = true
                    dialog.files.toList()
                } finally {
                    dialog.dispose()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError("No se pudo abrir el selector de archivos: ${e.message ?: e.javaClass.simpleName}")
            emptyList()
        } finally {
            picking.set(false)
        }
        if (files.isNotEmpty()) onFiles(files)
    }
}

@Composable
internal fun rememberPhotoPicker(container: AppContainer, onPicked: (List<ImageAttachment>) -> Unit, onError: (String) -> Unit): PhotoPicker {
    val deliver by rememberUpdatedState(onPicked)
    val fail by rememberUpdatedState(onError)
    return PhotoPicker(camera = null, pick = {
        pickFiles(container.appScope, "Elegir la foto", listOf("jpg", "jpeg", "png"), multiple = true, onError = { fail(it) }) { files ->
            val photos = withContext(Dispatchers.IO) { files.mapNotNull { f -> runCatching { PhotoFile.read(f) }.getOrNull() } }
            if (photos.isNotEmpty()) deliver(photos)
            if (photos.size < files.size) fail("No se pudo leer ${if (files.size == 1) "la foto" else "alguna foto"}: usa JPG o PNG.")
        }
    })
}

@Composable
internal fun rememberAudioPicker(container: AppContainer, onPicked: (AudioSource) -> Unit, onError: (String) -> Unit): () -> Unit {
    val deliver by rememberUpdatedState(onPicked)
    val fail by rememberUpdatedState(onError)
    return {
        pickFiles(container.appScope, "Elegir el audio", listOf("mp3", "m4a", "wav", "wma", "aac", "flac", "mp4"), multiple = false, onError = { fail(it) }) { files ->
            val file = files.first()
            deliver(AudioSource(file.name) { out -> WindowsAudioDecoder.toWav(file, out) })
        }
    }
}

/** Reproduce un trozo corto. */
internal class PcmOutput {
    private var clip: Clip? = null

    fun play(audio: PcmAudio) {
        stop()
        if (audio.data.isEmpty()) return
        val new = try {
            AudioSystem.getClip()
        } catch (e: Exception) {
            throw IOException("Esta PC no tiene por dónde sonar.", e)
        }
        clip = new
        new.open(AudioFormat(audio.rate.toFloat(), 16, 1, true, false), audio.data, 0, audio.data.size)
        new.start()
    }

    fun stop() {
        clip?.close()
        clip = null
    }
}
