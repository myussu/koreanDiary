package com.jorge.koreandiary.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.features.DiagramLine
import com.jorge.koreandiary.features.DiagramSpec
import com.jorge.koreandiary.features.FeatureFlow
import com.jorge.koreandiary.features.FlowDiagramLayout
import com.jorge.koreandiary.features.FlowStep
import kotlin.math.sign

/** Margen de cada lado (por ahí pasan los saltos), espacio entre las dos columnas y entre filas. */
private val EDGE = 15.dp
private val LANE_GAP = 26.dp
private val ROW_GAP = 26.dp

/** Más ancho no ayuda: las flechas entre las dos apps quedarían larguísimas en la PC. */
private val MAX_WIDTH = 640.dp

/**
 * Un recorrido de «Cómo se usa» que va y viene entre esta app y otra ([FeatureFlow.otherApp]), como diagrama de dos
 * columnas unidas por flechas. El color del número dice en cuál de las dos estás, aunque el encabezado ya no se vea.
 * Lo usan el celular y la PC; dónde va cada cosa lo calcula [FlowDiagramLayout].
 */
@Composable
fun FlowDiagram(flow: FeatureFlow, dim: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val here = if (dim) scheme.outline else scheme.primary
    val there = if (dim) scheme.onSurfaceVariant else scheme.secondary
    val line = scheme.onSurfaceVariant
    var plan by remember(flow) { mutableStateOf<FlowDiagramLayout?>(null) }
    Column(modifier.widthIn(max = MAX_WIDTH).fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = EDGE, end = EDGE, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(LANE_GAP),
            verticalAlignment = Alignment.Bottom,
        ) {
            LaneTitle("KoreanDiary", here, Modifier.weight(1f))
            LaneTitle(flow.otherApp.orEmpty(), there, Modifier.weight(1f))
        }
        Layout(
            content = {
                flow.steps.forEachIndexed { i, step -> StepBox(i + 1, step, if (step.outside) there else here, dim) }
                flow.jumps.mapNotNull { it.text }.forEach { text ->
                    Text(text, style = MaterialTheme.typography.bodySmall.hyphenated(), color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            },
            modifier = Modifier.fillMaxWidth().drawBehind {
                // El salto hacia atrás repite pasos y va del color de la otra app; el atajo, punteado.
                plan?.lines?.forEach { l ->
                    val jump = l.jump
                    drawArrow(l, if (jump != null && jump.to < jump.from) there else line, dashed = jump != null && jump.to > jump.from)
                }
            },
        ) { measurables, constraints ->
            val spec = DiagramSpec(constraints.maxWidth, EDGE.roundToPx(), LANE_GAP.roundToPx(), ROW_GAP.roundToPx())
            val placeables = measurables.map { it.measure(Constraints.fixedWidth(spec.laneWidth)) }
            val (steps, notes) = placeables.take(flow.steps.size) to placeables.drop(flow.steps.size)
            val layout = FlowDiagramLayout.of(flow, spec, steps.map { it.height }, notes.map { it.height })
            plan = layout
            layout(constraints.maxWidth, layout.height) {
                steps.zip(layout.boxes) { p, box -> p.place(box.x, box.y) }
                notes.zip(layout.notes) { p, box -> p.place(box.x, box.y) }
            }
        }
    }
}

@Composable
private fun LaneTitle(text: String, color: Color, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = color, textAlign = TextAlign.Center)
        Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(2.dp).background(color))
    }
}

@Composable
private fun StepBox(number: Int, step: FlowStep, accent: Color, dim: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.border(1.dp, scheme.outlineVariant)
            .background(if (step.outside) scheme.surfaceContainer else scheme.surfaceContainerLowest),
    ) {
        // El número va en la esquina: la columna es angosta y así el título tiene más ancho.
        Row {
            Box(Modifier.defaultMinSize(24.dp, 24.dp).background(accent).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Text("$number", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = scheme.surface, maxLines = 1, softWrap = false)
            }
            Text(
                step.title,
                style = MaterialTheme.typography.titleSmall.hyphenated(),
                fontWeight = FontWeight.SemiBold,
                color = if (dim) scheme.onSurfaceVariant else scheme.onSurface,
                modifier = Modifier.padding(start = 7.dp, top = 4.dp, end = 6.dp),
            )
        }
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 5.dp, bottom = 9.dp)) {
            Text(step.text, style = MaterialTheme.typography.bodySmall.hyphenated(), color = scheme.onSurfaceVariant)
            if (step.buttons.isNotEmpty()) FlowButtons(step.buttons, Modifier.padding(top = 8.dp), compact = true)
        }
    }
}

/** Con la letra grande de Android, una palabra que no entra en la columna se parte por sílabas y con guion. */
private fun TextStyle.hyphenated() = copy(hyphens = Hyphens.Auto, localeList = LocaleList("es"))

/** Los botones dibujados (no se tocan): cuadrados y con borde, como los de la app, para reconocerlos. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlowButtons(labels: List<String>, modifier: Modifier = Modifier, compact: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEach { label ->
            Text(
                label,
                style = if (compact) MaterialTheme.typography.labelMedium.hyphenated() else MaterialTheme.typography.labelLarge,
                color = scheme.onSurface,
                modifier = Modifier.border(1.dp, scheme.outline).padding(horizontal = if (compact) 6.dp else 10.dp, vertical = 5.dp),
            )
        }
    }
}

private fun DrawScope.drawArrow(line: DiagramLine, color: Color, dashed: Boolean) {
    val (before, tip) = line.points.takeLast(2)
    // Los tramos son horizontales o verticales: la dirección es un signo en cada eje.
    val dx = (tip.x - before.x).sign
    val dy = (tip.y - before.y).sign
    val long = 7.dp.toPx()
    val half = 4.dp.toPx()
    val baseX = tip.x - dx * long
    val baseY = tip.y - dy * long
    val path = Path().apply {
        moveTo(line.points[0].x.toFloat(), line.points[0].y.toFloat())
        for (p in line.points.subList(1, line.points.size - 1)) lineTo(p.x.toFloat(), p.y.toFloat())
        lineTo(baseX, baseY)
    }
    val dashes = if (dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())) else null
    drawPath(path, color, style = Stroke(width = 1.5.dp.toPx(), pathEffect = dashes))
    drawPath(
        Path().apply {
            moveTo(tip.x.toFloat(), tip.y.toFloat())
            lineTo(baseX + dy * half, baseY + dx * half)
            lineTo(baseX - dy * half, baseY - dx * half)
            close()
        },
        color,
    )
}
