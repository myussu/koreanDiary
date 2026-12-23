package com.jorge.koreandiary

import com.jorge.koreandiary.ink.InkOrdering
import com.jorge.koreandiary.ink.InkPoint
import com.jorge.koreandiary.ink.InkStroke
import com.jorge.koreandiary.ink.TextMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InkOrderingTest {

    /** Trazo horizontal de [x0] a [x1], escrito en el instante [t]. */
    private fun stroke(x0: Float, x1: Float, t: Long) =
        InkStroke(listOf(InkPoint(x0, 10f, t), InkPoint((x0 + x1) / 2, 12f, t + 20), InkPoint(x1, 10f, t + 40)))

    private fun firstX(s: InkStroke) = s.points.first().x

    /**
     * «꾸많았어.» trazo por trazo (x0, y0, x1, y1), con las formas que se desarmaban: el 받침 o la vocal
     * empiezan más a la izquierda que la primera consonante y hay un hueco antes de la vocal.
     */
    private val syllables = listOf(
        listOf(box(4, 10, 24, 40), box(30, 10, 54, 44), box(0, 48, 52, 54), box(30, 56, 32, 80)), // ㄱ ㄱ ㅡ ㅣ
        listOf(
            box(73, 10, 75, 40), box(72, 10, 96, 40), box(73, 40, 94, 42), box(110, 8, 114, 42), box(114, 24, 124, 26), // ㅁ ㅏ
            box(66, 58, 88, 80), box(96, 56, 110, 58), box(92, 62, 114, 64), box(98, 66, 114, 84), // ㄴ ㅎ
        ),
        listOf(
            box(146, 10, 164, 32), box(178, 8, 181, 32), box(184, 26, 194, 28), // ㅇ ㅏ
            box(138, 56, 148, 74), box(144, 62, 160, 70), box(161, 54, 176, 74), box(170, 60, 184, 70), // ㅆ
        ),
        listOf(box(206, 30, 226, 56), box(227, 40, 238, 44), box(240, 14, 244, 60)), // ㅇ ㅓ
        listOf(box(256, 82, 259, 85)), // .
    )

    private fun box(x0: Int, y0: Int, x1: Int, y1: Int) = floatArrayOf(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat())

    /** Escribe [parts] en ese orden: [gap] ms entre trazos y [pause] ms entre tramos. */
    private fun write(parts: List<List<FloatArray>>, gap: Long = 150, pause: Long = 150): List<InkStroke> {
        var t = 1_000L
        return parts.flatMap { part ->
            part.map { (x0, y0, x1, y1) ->
                InkStroke(listOf(InkPoint(x0, y0, t), InkPoint(x1, y1, t + 100))).also { t += 100 + gap }
            }.also { t += pause - gap }
        }
    }

    /** La caja de cada trazo, para comparar el orden sin mirar los tiempos. */
    private fun shapes(strokes: List<InkStroke>) = strokes.map { listOf(it.minX, it.minY, it.maxX, it.maxY) }

    private val written = shapes(write(syllables))

    @Test
    fun writtenInOneGoStaysAsWritten() {
        assertEquals(written, shapes(InkOrdering.spatialOrder(write(syllables), LINE)))
    }

    @Test
    fun thinkingBeforeEachStrokeDoesNotBreakTheSyllable() {
        assertEquals(written, shapes(InkOrdering.spatialOrder(write(syllables, gap = 5_000, pause = 5_000), LINE)))
    }

    @Test
    fun anyRewrittenSyllableGoesBackToItsPlace() {
        for (k in syllables.indices) {
            val strokes = write(syllables.filterIndexed { i, _ -> i != k } + listOf(syllables[k]), pause = 1_500)
            assertEquals("sílaba $k", written, shapes(InkOrdering.spatialOrder(strokes, LINE)))
        }
    }

    @Test
    fun severalRewritesAndThenMoreText() {
        // 많 y luego 꾸 reescritas, y después se sigue escribiendo al final.
        val (first, second, third, fourth, dot) = syllables
        val strokes = write(listOf(third, second, first, fourth, dot), pause = 1_500)
        assertEquals(written, shapes(InkOrdering.spatialOrder(strokes, LINE)))
    }

    @Test
    fun rewrittenFinalConsonantStaysInItsSyllable() {
        // Se borra el ㄴㅎ de 많 y se reescribe cuando ya estaba escrito lo demás.
        val body = syllables[1].take(5)
        val final = syllables[1].drop(5)
        val strokes = write(listOf(syllables[0], body, syllables[2], syllables[3], syllables[4], final), pause = 1_500)
        assertEquals(written, shapes(InkOrdering.spatialOrder(strokes, LINE)))
    }

    @Test
    fun rewrittenWordGoesBackToItsPlace() {
        // "A ... B" escritos primero; luego se borró la palabra del medio y se reescribió (queda al final).
        val a = stroke(0f, 90f, 1_000)
        val b = stroke(200f, 290f, 2_000)
        val rewritten = stroke(110f, 180f, 9_000)
        val ordered = InkOrdering.spatialOrder(listOf(a, b, rewritten), LINE)
        assertEquals(listOf(0f, 110f, 200f), ordered.map(::firstX))
    }

    @Test
    fun timesBecomeIncreasingEvenIfSavedBeforeReboot() {
        // Tiempos de antes de reiniciar el celular (mayores) mezclados con nuevos (menores).
        val old = stroke(0f, 90f, 900_000_000)
        val new = stroke(120f, 200f, 5_000)
        val times = InkOrdering.spatialOrder(listOf(new, old), LINE).flatMap { s -> s.points.map { it.t } }
        assertTrue(times.zipWithNext().all { (a, b) -> b > a })
    }

    @Test
    fun overlappingStrokesKeepWritingOrder() {
        // Una sílaba: el segundo trazo se solapa con el primero y debe seguir después.
        val first = stroke(0f, 60f, 100)
        val second = stroke(20f, 40f, 200)
        val ordered = InkOrdering.spatialOrder(listOf(first, second), LINE)
        assertEquals(listOf(0f, 20f), ordered.map(::firstX))
    }

    @Test
    fun approximateMatchToleratesOneMisreadSyllable() {
        val written = "교실로돌아가서선생님에게인사했어요삼십분늦어서미안하다고햇어요"
        assertTrue(TextMatch.approxContains(written, "삼십분늦어서미안하다고했어요"))
        assertFalse(TextMatch.approxContains(written, "삼십분늦었어미안하다고했어요".replace("늦었어", "일찍와서")))
        assertFalse(TextMatch.approxContains("가나", "다라"))
    }

    private companion object {
        const val LINE = 100f
    }
}
