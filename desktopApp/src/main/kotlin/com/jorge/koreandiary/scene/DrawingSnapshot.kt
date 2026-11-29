package com.jorge.koreandiary.scene

import androidx.compose.ui.graphics.toArgb
import com.jorge.koreandiary.scene.art.CustomDrawing
import com.jorge.koreandiary.ui.ScenePalette
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

object DrawingSnapshot {
    const val SIZE = 512
    fun png(drawing: CustomDrawing): ByteArray {
        val image = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color(0xfaf7ee)
            g.fillRect(0, 0, SIZE, SIZE)
            val side = SIZE * 0.84f
            val top = SIZE * 0.06f
            g.color = Color(0xd6cfbf)
            g.fillRect(0, (top + side).toInt(), SIZE, 2)
            for (mark in drawing.boxMarks(side, (SIZE - side) / 2, top)) {
                val points = mark.outline
                if (points.size < 6) continue
                val path = Path2D.Float()
                path.moveTo(points[0], points[1])
                for (i in 2 until points.size - 1 step 2) path.lineTo(points[i], points[i + 1])
                path.closePath()
                g.color = Color(ScenePalette.watercolor(mark.color, false).copy(alpha = (mark.alpha * .85f).coerceIn(0f, 1f)).toArgb(), true)
                g.fill(path)
            }
        } finally { g.dispose() }
        return ByteArrayOutputStream().use { ImageIO.write(image, "png", it); it.toByteArray() }
    }
}
