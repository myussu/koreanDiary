package com.jorge.koreandiary.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/**
 * Fondo del papel. La textura se genera una vez como mosaico repetible de tamaño acotado (512 px,
 * ~1 MB en lugar de un bitmap de toda la hoja de hasta decenas de MB) y se repite desde el origen:
 * así abrir paneles, girar la pantalla o hacer crecer la hoja no rehace el bitmap ni hace "saltar"
 * las fibras.
 */
fun Modifier.paperBackground(style: PaperStyle): Modifier =
    if (style.texture == PaperTexture.NONE) {
        background(style.background)
    } else {
        drawWithCache {
            val brush = TextureCache.brush(style.background)
            onDrawBehind { drawRect(brush) }
        }
    }

/** Caché de un único mosaico repetible por color base (~1 MB en RAM). */
private object TextureCache {
    private const val TILE_SIDE = 512
    private var cached: ShaderBrush? = null
    private var base = Color.Unspecified

    @Synchronized
    fun brush(base: Color): ShaderBrush {
        val current = cached
        if (current != null && base == this.base) return current
        val tile = calligraphyTexture(TILE_SIDE, base)
        val made = ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
        cached = made
        this.base = base
        return made
    }
}

/**
 * Textura de papel de caligrafía (estilo 화선지 teñido de negro): motas finas y fibras cortas
 * apenas más claras que la base. Se dibuja envolviendo los bordes del mosaico para que repita sin
 * costuras y con semilla fija.
 */
private fun calligraphyTexture(size: Int, base: Color): ImageBitmap {
    val s = size.coerceAtLeast(1)
    val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(base.toArgb())
    val rnd = Random(7L)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    val speckles = (s.toLong() * s / 700).toInt()
    repeat(speckles) {
        val light = rnd.nextFloat() < 0.7f
        paint.color = if (light) android.graphics.Color.argb(8 + rnd.nextInt(14), 235, 222, 196)
        else android.graphics.Color.argb(20 + rnd.nextInt(20), 0, 0, 0)
        val cx = rnd.nextFloat() * s
        val cy = rnd.nextFloat() * s
        val r = 0.5f + rnd.nextFloat() * 1.3f
        canvas.drawCircle(cx, cy, r, paint)
    }

    paint.style = Paint.Style.STROKE
    paint.strokeCap = Paint.Cap.ROUND
    val fibers = (s.toLong() * s / 5000).toInt()
    val path = Path()
    repeat(fibers) {
        val x = rnd.nextFloat() * s
        val y = rnd.nextFloat() * s
        val angle = rnd.nextFloat() * Math.PI.toFloat() * 2f
        val length = 12f + rnd.nextFloat() * 50f
        val bend = (rnd.nextFloat() - 0.5f) * length * 0.6f
        val ex = x + cos(angle) * length
        val ey = y + sin(angle) * length
        val mx = (x + ex) / 2f - sin(angle) * bend
        val my = (y + ey) / 2f + cos(angle) * bend
        paint.strokeWidth = 0.5f + rnd.nextFloat() * 0.8f
        paint.color = android.graphics.Color.argb(18 + rnd.nextInt(26), 120, 100, 72)
        // Si la fibra cruza un borde, se repite en el lado opuesto para que el mosaico no marque costuras.
        val minX = minOf(x, mx, ex)
        val maxX = maxOf(x, mx, ex)
        val minY = minOf(y, my, ey)
        val maxY = maxOf(y, my, ey)
        val dxs = buildList {
            add(0f)
            if (minX < 0f) add(s.toFloat())
            if (maxX > s) add(-s.toFloat())
        }
        val dys = buildList {
            add(0f)
            if (minY < 0f) add(s.toFloat())
            if (maxY > s) add(-s.toFloat())
        }
        for (dx in dxs) {
            for (dy in dys) {
                path.reset()
                path.moveTo(x + dx, y + dy)
                path.quadTo(mx + dx, my + dy, ex + dx, ey + dy)
                canvas.drawPath(path, paint)
            }
        }
    }
    return bmp.asImageBitmap()
}
