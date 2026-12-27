package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.ai.ImageAttachment
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO

/** Lee una foto (JPG o PNG) de la PC como en el celular: enderezada según EXIF, de 1600 px como máximo y en JPEG. */
object PhotoFile {
    private const val MAX_SIDE = 1600

    fun read(file: File): ImageAttachment {
        val bytes = file.readBytes()
        val image = ImageIO.read(bytes.inputStream()) ?: throw IOException("No es una imagen.")
        val turns = quarterTurns(bytes)
        val k = minOf(1.0, MAX_SIDE.toDouble() / maxOf(image.width, image.height))
        val w = (image.width * k).toInt().coerceAtLeast(1)
        val h = (image.height * k).toInt().coerceAtLeast(1)
        val out = if (turns % 2 == 0) BufferedImage(w, h, BufferedImage.TYPE_INT_RGB) else BufferedImage(h, w, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        try {
            // Un PNG transparente saldría con el fondo negro.
            g.color = Color.WHITE
            g.fillRect(0, 0, out.width, out.height)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            val t = AffineTransform.getTranslateInstance(out.width / 2.0, out.height / 2.0)
            t.quadrantRotate(turns)
            t.translate(-w / 2.0, -h / 2.0)
            t.scale(w.toDouble() / image.width, h.toDouble() / image.height)
            g.drawImage(image, t, null)
        } finally {
            g.dispose()
        }
        val jpeg = ByteArrayOutputStream().also { if (!ImageIO.write(out, "jpg", it)) throw IOException("No se pudo leer la foto.") }
        return ImageAttachment(jpeg.toByteArray(), "image/jpeg")
    }

    /** Cuántos cuartos de vuelta a la derecha pide el EXIF de un JPEG: la foto de un celular suele venir acostada. */
    internal fun quarterTurns(b: ByteArray): Int {
        fun u8(i: Int) = b.getOrElse(i) { 0 }.toInt() and 0xFF
        if (u8(0) != 0xFF || u8(1) != 0xD8) return 0
        var at = 2
        while (at + 4 < b.size && u8(at) == 0xFF) {
            val marker = u8(at + 1)
            val length = (u8(at + 2) shl 8) or u8(at + 3)
            if (marker == 0xDA || length < 2) return 0
            val exif = at + 4
            if (marker == 0xE1 && exif + 14 < b.size && String(b, exif, 4, Charsets.US_ASCII) == "Exif") {
                val tiff = exif + 6
                val little = u8(tiff) == 'I'.code
                fun u16(i: Int) = if (little) u8(i) or (u8(i + 1) shl 8) else (u8(i) shl 8) or u8(i + 1)
                val ifd = tiff + if (little) u16(tiff + 4) else u16(tiff + 6)
                repeat(u16(ifd).coerceAtMost(64)) { n ->
                    val entry = ifd + 2 + n * 12
                    if (u16(entry) == 0x0112) return when (u16(entry + 8)) { 3 -> 2; 6 -> 1; 8 -> 3; else -> 0 }
                }
                return 0
            }
            at += 2 + length
        }
        return 0
    }
}
