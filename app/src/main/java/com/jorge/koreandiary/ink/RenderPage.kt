package com.jorge.koreandiary.ink

import android.graphics.Bitmap
import android.graphics.Paint

/**
 * Dibuja la página entera (no solo lo visible) en un bitmap blanco con tinta oscura,
 * aunque uses modo oscuro: así la IA la lee mejor.
 */
fun renderPage(strokes: List<InkStroke>, width: Int, minHeight: Int, lineHeight: Float): Bitmap {
    val lastY = strokes.maxOfOrNull { it.maxY } ?: 0f
    val height = maxOf(minHeight.toFloat(), lastY + lineHeight).toInt()
    val bmp = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    canvas.drawColor(android.graphics.Color.WHITE)
    val linePaint = Paint().apply { color = 0xFFD5DCE6.toInt(); strokeWidth = 1.5f }
    var y = lineHeight
    while (y < height) {
        canvas.drawLine(0f, y, width.toFloat(), y, linePaint)
        y += lineHeight
    }
    val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1A1A2E.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    for (s in strokes) {
        val path = android.graphics.Path()
        s.points.firstOrNull()?.let { path.moveTo(it.x, it.y) }
        s.points.drop(1).forEach { path.lineTo(it.x, it.y) }
        canvas.drawPath(path, inkPaint)
    }
    return bmp
}
