package com.jorge.koreandiary.workbook

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.IOException

/** Lee una foto (cámara o galería): la endereza según EXIF y la reduce. Más chica gasta menos tokens y la IA la lee igual. */
object PhotoReader {
    private const val MAX_SIDE = 1600

    fun read(resolver: ContentResolver, source: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) throw IOException("No se pudo leer la imagen.")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = resolver.openInputStream(source)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IOException("No se pudo leer la imagen.")
        // Capturas PNG/WebP/HEIC sin cabecera EXIF válida no deben romper la importación: rotación 0°.
        val rotation = runCatching {
            resolver.openInputStream(source)?.use { stream ->
                when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        }.getOrNull() ?: 0f
        val k = minOf(1f, MAX_SIDE.toFloat() / maxOf(decoded.width, decoded.height))
        val targetW = (decoded.width * k).toInt().coerceAtLeast(1)
        val targetH = (decoded.height * k).toInt().coerceAtLeast(1)
        val scaled = if (targetW != decoded.width || targetH != decoded.height) {
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
        } else decoded
        val finalBitmap = if (rotation != 0f) {
            val matrix = Matrix().apply { postRotate(rotation) }
            Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height, matrix, true)
        } else scaled
        if (finalBitmap !== scaled) scaled.recycle()
        if (scaled !== decoded) decoded.recycle()
        return finalBitmap
    }
}
