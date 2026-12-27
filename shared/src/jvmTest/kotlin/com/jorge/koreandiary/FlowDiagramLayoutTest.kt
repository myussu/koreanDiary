package com.jorge.koreandiary

import com.jorge.koreandiary.features.DiagramBox
import com.jorge.koreandiary.features.DiagramSpec
import com.jorge.koreandiary.features.FeatureFlow
import com.jorge.koreandiary.features.Features
import com.jorge.koreandiary.features.FlowDiagramLayout
import com.jorge.koreandiary.features.FlowJump
import com.jorge.koreandiary.features.FlowStep
import com.jorge.koreandiary.features.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** El diagrama de los recorridos entre dos apps («Workbook en un chat», en «Cómo se usa»): dónde va cada cosa. */
class FlowDiagramLayoutTest {

    private val spec = DiagramSpec(width = 328, edge = 15, laneGap = 26, rowGap = 26)

    private fun flow(outside: List<Boolean>, jumps: List<FlowJump> = emptyList()) = FeatureFlow(
        title = "Prueba", group = "Workbook", where = "Aquí", platforms = setOf(Platform.PHONE),
        steps = outside.map { FlowStep("Paso", "Texto", outside = it) }, otherApp = "Otra", jumps = jumps,
    )

    private fun overlap(a: DiagramBox, b: DiagramBox) = a.x < b.right && b.x < a.right && a.y < b.bottom && b.y < a.bottom

    /** Lo que se vería mal: algo encima de otra cosa, una línea que atraviesa un recuadro o algo fuera del dibujo. */
    private fun check(flow: FeatureFlow, spec: DiagramSpec, layout: FlowDiagramLayout, case: String) {
        val all = layout.boxes + layout.notes
        for (i in all.indices) {
            assertTrue("$case: $i se sale", all[i].x >= 0 && all[i].right <= spec.width && all[i].y >= 0 && all[i].bottom <= layout.height)
            for (j in 0 until i) assertTrue("$case: $i y $j encimados", !overlap(all[i], all[j]))
        }
        assertEquals(flow.steps.size - 1 + flow.jumps.size, layout.lines.size)
        for (line in layout.lines) for ((a, b) in line.points.zipWithNext()) {
            assertTrue("$case: tramo torcido", a.x == b.x || a.y == b.y)
            assertTrue("$case: tramo sin largo", a != b)
            assertTrue("$case: línea fuera", minOf(a.x, b.x) >= 0 && maxOf(a.x, b.x) <= spec.width)
            for (box in all) {
                val crosses = minOf(a.x, b.x) < box.right && maxOf(a.x, b.x) > box.x && minOf(a.y, b.y) < box.bottom && maxOf(a.y, b.y) > box.y
                assertTrue("$case: una línea atraviesa un recuadro", !crosses)
            }
        }
        flow.steps.forEachIndexed { i, step -> assertEquals("$case: columna del ${i + 1}", step.outside, layout.boxes[i].x > spec.width / 2) }
        // Se lee por filas, de izquierda a derecha: ningún paso queda más arriba que el anterior.
        for ((a, b) in layout.boxes.zipWithNext()) assertTrue("$case: orden", b.y > a.y || (b.y == a.y && b.x > a.x))
    }

    /** Con textos de cualquier alto (letra grande, pantalla angosta) y en la PC. */
    @Test
    fun nothingOverlapsWhateverTheHeights() {
        val random = Random(7)
        val flows = Features.flows.filter { it.otherApp != null }
        assertTrue(flows.isNotEmpty())
        for (flow in flows) repeat(500) { n ->
            val spec = DiagramSpec(width = random.nextInt(240, 1800), edge = random.nextInt(9, 60), laneGap = random.nextInt(10, 90), rowGap = random.nextInt(10, 90))
            val layout = FlowDiagramLayout.of(
                flow, spec,
                boxHeights = flow.steps.map { random.nextInt(40, 600) },
                noteHeights = flow.jumps.filter { it.text != null }.map { random.nextInt(20, 900) },
            )
            check(flow, spec, layout, "«${flow.title}» $n")
        }
    }

    @Test
    fun whatYouTakeToTheOtherAppGoesBesideAndComingBackGoesBelow() {
        val flow = flow(listOf(false, true, true, false, true))
        val layout = FlowDiagramLayout.of(flow, spec, listOf(100, 60, 50, 80, 90), emptyList())
        assertEquals(listOf(0, 0, 126, 202, 202), layout.boxes.map { it.y })
        assertEquals(292, layout.height)
        check(flow, spec, layout, "ida y vuelta")
        // La flecha de ida entra por el costado; la de vuelta cruza por el espacio entre filas y entra por arriba.
        assertEquals(listOf(30, 30), layout.lines[0].points.map { it.y })
        assertEquals(listOf(176, 189, 189, 202), layout.lines[2].points.map { it.y })
    }

    /** El atajo va en el hueco de su columna; si el texto no cabe, el paso baja en vez de quedar debajo. */
    @Test
    fun theShortcutTextFitsInItsColumn() {
        val flow = flow(listOf(false, true, true, false), listOf(FlowJump(1, 4, "Atajo"), FlowJump(3, 2)))
        val heights = listOf(60, 60, 60, 60)
        val loose = FlowDiagramLayout.of(flow, spec, heights, listOf(10))
        assertEquals(172, loose.boxes[3].y)
        assertEquals("Centrado en el hueco", 60 + 26 + (172 - 26 - 86 - 10) / 2, loose.notes[0].y)
        val tight = FlowDiagramLayout.of(flow, spec, heights, listOf(200))
        assertEquals(60 + 26 + 200 + 26, tight.boxes[3].y)
        check(flow, spec, loose, "holgado")
        check(flow, spec, tight, "apretado")
        // Los saltos van por el margen de su lado y llegan al costado de su paso.
        val (shortcut, back) = loose.lines.takeLast(2)
        assertTrue(shortcut.points[1].x < spec.edge && back.points[1].x > spec.width - spec.edge)
        assertEquals(loose.boxes[3].x, shortcut.points.last().x)
        assertEquals(loose.boxes[1].right, back.points.last().x)
    }
}
