package com.jorge.koreandiary.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.FileProvider
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.AudioSource
import com.jorge.koreandiary.ai.ImageAttachment
import com.jorge.koreandiary.listen.AudioDecoder
import com.jorge.koreandiary.listen.PcmAudio
import com.jorge.koreandiary.workbook.PhotoReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

// Lo que «+ Agregar oración» (shared/src/diaryUi) necesita de Android. La PC tiene lo suyo en DesktopMining.kt.

/** [camera] es null donde no hay cámara. */
internal class PhotoPicker(val camera: (() -> Unit)?, val pick: () -> Unit)

/** Cámara o galería. Las fotos se leen en el alcance de la app: girar el celular al volver de la cámara no las pierde. */
@Composable
internal fun rememberPhotoPicker(container: AppContainer, onPicked: (List<ImageAttachment>) -> Unit, onError: (String) -> Unit): PhotoPicker {
    val app = container.app
    val deliver by rememberUpdatedState(onPicked)
    val fail by rememberUpdatedState(onError)
    val capture = remember { File(app.cacheDir, "shared/oracion.jpg") }
    val captureUri = remember { FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", capture) }

    fun read(uris: List<Uri>) {
        container.appScope.launch {
            val photos = withContext(Dispatchers.IO) { uris.mapNotNull { uri -> runCatching { jpeg(app, uri) }.getOrNull() } }
            if (photos.isNotEmpty()) deliver(photos)
            if (photos.size < uris.size) fail("No se pudo leer ${if (uris.size == 1) "la foto" else "alguna foto"}.")
        }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) read(listOf(captureUri)) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris -> if (uris.isNotEmpty()) read(uris) }
    return PhotoPicker(
        camera = {
            runCatching {
                capture.parentFile?.mkdirs()
                camera.launch(captureUri)
            }.onFailure { fail("No se pudo abrir la cámara en este dispositivo.") }
        },
        pick = {
            runCatching { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                .onFailure { fail("No se pudo abrir la galería en este dispositivo.") }
        },
    )
}

private fun jpeg(context: Context, uri: Uri): ImageAttachment {
    val bitmap = PhotoReader.read(context.contentResolver, uri)
    try {
        return ImageAttachment(ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray(), "image/jpeg")
    } finally {
        bitmap.recycle()
    }
}

/** El selector de archivos de Android, solo con audios. */
@Composable
internal fun rememberAudioPicker(container: AppContainer, onPicked: (AudioSource) -> Unit, onError: (String) -> Unit): () -> Unit {
    val app = container.app
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPicked(AudioSource(nameOf(app, uri)) { out -> withContext(Dispatchers.IO) { AudioDecoder.toWav(app, uri, out) } })
    }
    return {
        // Algunos MP3 y grabaciones llegan marcados como «application/ogg» o sin tipo claro.
        runCatching { picker.launch(arrayOf("audio/*", "application/ogg", "video/mp4")) }
            .onFailure { onError("No se encontró un selector de archivos en este dispositivo.") }
    }
}

private fun nameOf(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
}.getOrNull() ?: "Audio"

/** Reproduce un trozo corto. */
internal class PcmOutput {
    private var track: AudioTrack? = null

    fun play(audio: PcmAudio) {
        stop()
        if (audio.data.isEmpty()) return
        val new = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(audio.rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(audio.data.size)
            .build()
        track = new
        new.write(audio.data, 0, audio.data.size)
        new.play()
    }

    fun stop() {
        track?.release()
        track = null
    }
}
