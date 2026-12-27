package com.jorge.koreandiary.features

/** Medidas del diagrama en píxeles: [edge] es el margen de cada lado, por donde pasan los saltos. */
class DiagramSpec(val width: Int, val edge: Int, val laneGap: Int, val rowGap: Int) {
    val laneWidth: Int = ((width - 2 * edge - laneGap) / 2).coerceAtLeast(0)
}

data class DiagramPoint(val x: Int, val y: Int)

data class DiagramBox(val x: Int, val y: Int, val width: Int, val height: Int) {
    val right: Int get() = x + width
    val bottom: Int get() = y + height
    val centerX: Int get() = x + width / 2
    val centerY: Int get() = y + height / 2
}

/** Una línea por sus puntos, con la flecha en el último. [jump]: el salto que dibuja, o null si une dos pasos seguidos. */
class DiagramLine(val points: List<DiagramPoint>, val jump: FlowJump? = null)

/**
 * Dónde va cada cosa en un recorrido entre dos apps ([FeatureFlow.otherApp]): a la izquierda los pasos de esta
 * app y a la derecha los de la otra. Cada fila se lee de izquierda a derecha: lo que pasas a la otra app queda al
 * lado, y al volver se baja a la fila siguiente. Aquí solo hay cuentas; lo dibuja `FlowDiagram` (`diaryUi`).
 */
class FlowDiagramLayout private constructor(
    val boxes: List<DiagramBox>,
    /** El texto de cada salto que lo tiene, en el orden de [FeatureFlow.jumps]. */
    val notes: List<DiagramBox>,
    val lines: List<DiagramLine>,
    val height: Int,
) {
    companion object {
        /** [boxHeights]: el alto de cada paso. [noteHeights]: el de cada salto con texto, en su orden. */
        fun of(flow: FeatureFlow, spec: DiagramSpec, boxHeights: List<Int>, noteHeights: List<Int>): FlowDiagramLayout {
            val steps = flow.steps
            require(boxHeights.size == steps.size) { "Hay ${steps.size} pasos y ${boxHeights.size} altos" }
            val withText = flow.jumps.filter { it.text != null }
            require(noteHeights.size == withText.size) { "Hay ${withText.size} textos y ${noteHeights.size} altos" }

            val boxes = mutableListOf<DiagramBox>()
            val notes = arrayOfNulls<DiagramBox>(withText.size)
            // Hasta dónde llega lo ya puesto en cada columna (falso: esta app; verdadero: la otra).
            val laneBottom = mutableMapOf(false to 0, true to 0)
            var rowTop = 0
            var rowBottom = 0
            steps.forEachIndexed { i, step ->
                val beside = i > 0 && step.outside && !steps[i - 1].outside
                if (i > 0 && !beside) rowTop = rowBottom + spec.rowGap
                val x = if (step.outside) spec.edge + spec.laneWidth + spec.laneGap else spec.edge
                // El texto de un salto va en el hueco de su columna, sobre el paso al que llega; si no cabe, el paso baja.
                withText.forEachIndexed { n, jump ->
                    if (jump.to != i + 1) return@forEachIndexed
                    val free = laneBottom.getValue(step.outside) + spec.rowGap
                    rowTop = maxOf(rowTop, free + noteHeights[n] + spec.rowGap)
                    val room = rowTop - spec.rowGap - free
                    notes[n] = DiagramBox(x, free + (room - noteHeights[n]) / 2, spec.laneWidth, noteHeights[n])
                }
                val box = DiagramBox(x, rowTop, spec.laneWidth, boxHeights[i])
                boxes += box
                rowBottom = if (beside) maxOf(rowBottom, box.bottom) else box.bottom
                laneBottom[step.outside] = box.bottom
            }

            val lines = boxes.zipWithNext { from, to -> DiagramLine(connect(from, to, spec)) } +
                flow.jumps.map { DiagramLine(aside(boxes[it.from - 1], boxes[it.to - 1], steps[it.from - 1].outside, spec), it) }
            return FlowDiagramLayout(boxes, notes.map { requireNotNull(it) }, lines, boxes.maxOfOrNull { it.bottom } ?: 0)
        }

        /** De un paso al siguiente: al lado, derecho hacia abajo o cruzando de columna por el espacio entre filas. */
        private fun connect(from: DiagramBox, to: DiagramBox, spec: DiagramSpec): List<DiagramPoint> = when {
            from.y == to.y -> {
                val y = from.y + minOf(from.height, to.height) / 2
                listOf(DiagramPoint(from.right, y), DiagramPoint(to.x, y))
            }
            from.x == to.x -> listOf(DiagramPoint(from.centerX, from.bottom), DiagramPoint(to.centerX, to.y))
            else -> {
                val y = to.y - spec.rowGap / 2
                listOf(
                    DiagramPoint(from.centerX, from.bottom),
                    DiagramPoint(from.centerX, y),
                    DiagramPoint(to.centerX, y),
                    DiagramPoint(to.centerX, to.y),
                )
            }
        }

        /** Un salto entre dos pasos de la misma columna, por el margen de su lado. */
        private fun aside(from: DiagramBox, to: DiagramBox, outside: Boolean, spec: DiagramSpec): List<DiagramPoint> {
            val margin = if (outside) spec.width - spec.edge / 3 else spec.edge / 3
            fun side(box: DiagramBox) = if (outside) box.right else box.x
            return listOf(
                DiagramPoint(side(from), from.centerY),
                DiagramPoint(margin, from.centerY),
                DiagramPoint(margin, to.centerY),
                DiagramPoint(side(to), to.centerY),
            )
        }
    }
}
