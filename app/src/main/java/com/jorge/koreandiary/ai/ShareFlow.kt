package com.jorge.koreandiary.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import java.io.File

/**
 * Flujo sin API: comparte el prompt y la imagen de la página con la app de Claude o ChatGPT.
 * El usuario copia la respuesta y la pega en la app. El prompt también queda en el portapapeles,
 * porque algunas apps ignoran el texto cuando se comparte junto con una imagen.
 */
object ShareFlow {
    /** Comprime y guarda la hoja como PNG en caché (llamar en un hilo de I/O). */
    fun writePagePng(context: Context, page: Bitmap): File {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, "pagina.png")
        val tmp = File(dir, "pagina.png.tmp")
        tmp.outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
        return file
    }

    fun buildIntent(context: Context, prompt: String, pageFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pageFile)

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("prompt", prompt)) }

        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, prompt)
            clipData = ClipData.newRawUri("pagina", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Enviar página a…")
    }

    fun buildIntent(context: Context, prompt: String, page: Bitmap): Intent =
        buildIntent(context, prompt, writePagePng(context, page))

    /** Comparte una foto ya guardada (p. ej. la página del workbook) junto con el prompt. */
    fun photoIntent(context: Context, prompt: String, photo: File): Intent =
        photosIntent(context, prompt, listOf(photo))

    /** Comparte una o varias fotos consecutivas del workbook junto con el prompt. */
    fun photosIntent(context: Context, prompt: String, photos: List<File>): Intent {
        if (photos.isEmpty()) return textIntent(context, prompt)
        val uris = photos.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("prompt", prompt)) }
        val clip = ClipData.newRawUri("pagina", uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                putExtra(Intent.EXTRA_TEXT, prompt)
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/jpeg"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                putExtra(Intent.EXTRA_TEXT, prompt)
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        return Intent.createChooser(send, "Enviar página a…")
    }

    /** Solo texto (para "¿Cómo digo esto?" sin API). También queda en el portapapeles. */
    fun textIntent(context: Context, prompt: String): Intent {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("prompt", prompt)) }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, prompt)
        }
        return Intent.createChooser(send, "Preguntar a…")
    }
}

fun Bitmap.toPngBytes(): ByteArray =
    java.io.ByteArrayOutputStream().use { out ->
        compress(Bitmap.CompressFormat.PNG, 100, out)
        out.toByteArray()
    }
