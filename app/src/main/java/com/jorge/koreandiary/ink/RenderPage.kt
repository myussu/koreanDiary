package com.jorge.koreandiary.ink

import android.graphics.Bitmap
import android.graphics.Paint

private const val MAX_RENDER_WIDTH = 2048
private const val MAX_RENDER_HEIGHT = 8192

/**
 * Dibuja la página entera (no solo lo visible) en un bitmap blanco con tinta oscura,
 * aunque uses modo oscuro: así la IA la lee mejor. Acota dimensiones para evitar OOM.
 */
fun renderPage(strokes: List<InkStroke>, width: Int, minHeight: Int, lineHeight: Float): Bitmap {
    val step = lineHeight.takeIf { it.isFinite() && it > 1f } ?: 64f
    val lastY = strokes.maxOfOrNull { it.maxY }?.takeIf { it.isFinite() } ?: 0f
    val maxX = strokes.maxOfOrNull { it.maxX }?.takeIf { it.isFinite() } ?: 0f
    val rawW = maxOf(width.coerceAtLeast(1).toFloat(), maxX)
    val rawH = maxOf(minHeight.coerceAtLeast(1).toFloat(), lastY + step)
    val scale = minOf(1f, MAX_RENDER_WIDTH / rawW, MAX_RENDER_HEIGHT / rawH)
    val bmpW = (rawW * scale).toInt().coerceIn(1, MAX_RENDER_WIDTH)
    val bmpH = (rawH * scale).toInt().coerceIn(1, MAX_RENDER_HEIGHT)

    val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    canvas.drawColor(android.graphics.Color.WHITE)
    canvas.scale(scale, scale)
    val linePaint = Paint().apply { color = 0xFFD5DCE6.toInt(); strokeWidth = 1.5f }
    var y = step
    while (y < rawH) {
        canvas.drawLine(0f, y, rawW, y, linePaint)
        y += step
    }
    val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1A1A2E.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1A1A2E.toInt()
        style = Paint.Style.FILL
    }
    for (s in strokes) {
        val head = s.points.firstOrNull() ?: continue
        if (s.points.size == 1) {
            canvas.drawCircle(head.x, head.y, 2.5f, dotPaint)
        } else {
            val path = android.graphics.Path()
            path.moveTo(head.x, head.y)
            s.points.drop(1).forEach { path.lineTo(it.x, it.y) }
            canvas.drawPath(path, inkPaint)
        }
    }
    return bmp
}
