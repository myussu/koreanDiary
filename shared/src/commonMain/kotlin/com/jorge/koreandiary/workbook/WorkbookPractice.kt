package com.jorge.koreandiary.workbook

import com.jorge.koreandiary.ai.ReviewStatus
import com.jorge.koreandiary.ai.WorkbookExercise
import com.jorge.koreandiary.ai.WorkbookReview
import com.jorge.koreandiary.ai.WorkbookReviewItem
import com.jorge.koreandiary.conversation.Drill
import com.jorge.koreandiary.conversation.DrillItem
import com.jorge.koreandiary.settings.ExplainOption
import com.jorge.koreandiary.settings.ProviderId

/**
 * Lo que el workbook hace sin red con la foto y la revisión (acordado con Jorge el 2026-11-30): con qué
 * modelo leer la foto, qué oraciones mira Kiwi y la práctica de las correcciones en voz alta.
 */
object WorkbookPractice {

    /**
     * Con qué leer la foto, en orden. Primero el proveedor elegido con su modelo más fuerte: en Gemini, el
     * de las explicaciones, porque leer letra impresa y a mano desde una foto es lo más difícil que hace la
     * app (el de corregir es el liviano). Después, para «Probar con …» si falla, el liviano de Gemini y el
     * otro proveedor.
     */
    fun models(
        chosen: String,
        geminiReady: Boolean,
        azureReady: Boolean,
        explainModel: String,
        geminiModel: String,
        azureDeployment: String,
        claudeReady: Boolean = false,
        claudeModel: String = "",
    ): List<ExplainOption> {
        val gemini = if (geminiReady) listOf(explainModel, geminiModel).map { ExplainOption(ProviderId.GEMINI, it.trim()) } else emptyList()
        val azure = if (azureReady) listOf(ExplainOption(ProviderId.AZURE, azureDeployment.trim())) else emptyList()
        val claude = if (claudeReady) listOf(ExplainOption(ProviderId.CLAUDE, claudeModel.trim())) else emptyList()
        val ordered = when (chosen) {
            ProviderId.AZURE -> azure + gemini + claude
            ProviderId.CLAUDE -> claude + gemini + azure
            else -> gemini + azure + claude
        }
        return ordered.filter { it.model.isNotBlank() }.distinct()
    }

    /**
     * Lo que escribiste sin errores («bien» o solo «más natural»): ahí Kiwi puede contar como bien usadas
     * las palabras de tu lista que la IA no nombró. Una respuesta a corregir no cuenta, como en el diario.
     */
    fun cleanSentences(review: WorkbookReview): List<String> =
        review.items.filter { it.status != ReviewStatus.FIX }.flatMap { SentenceParts.sentences(it.written) }

    /**
     * Tus correcciones para decirlas en voz alta, como «Practicar correcciones» de la conversación (se
     * evalúan con [Drill.evaluate]). En una respuesta corregida, la parte que tiene que escucharse son las
     * palabras que cambiaron respecto de lo que escribiste; una versión más natural se dice entera.
     */
    fun drill(review: WorkbookReview): List<DrillItem> = review.items.flatMap { item ->
        val target = item.finalSentence
        if (item.status == ReviewStatus.OK || target.isEmpty()) return@flatMap emptyList()
        // Una práctica por oración: en una respuesta con ① … ④ solo se practican las que cambiaron.
        val mine = SentenceParts.split(item.written)
        val answers = SentenceParts.split(item.answerSentence)
        val parts = SentenceParts.split(target)
        parts.indices.mapNotNull { i ->
            val good = parts[i].text
            val written = SentenceParts.counterpart(mine, parts, i).orEmpty()
            val matchedAnswer = SentenceParts.counterpart(answers, parts, i)
            // Si la IA numeró en "c"/"nat" solo el inciso con error, los demás incisos no requieren práctica.
            val omittedCorrectMark = matchedAnswer == null && parts[i].mark != null && answers.any { it.mark != null }
            val answer = matchedAnswer ?: good
            when {
                omittedCorrectMark || Drill.normalize(written) == Drill.normalize(answer) -> null
                item.status == ReviewStatus.NATURAL ->
                    DrillItem(target = good, fix = good, original = written, explanation = item.explanation.trim(), natural = true)
                else -> DrillItem(
                    target = good,
                    fix = if (written.isEmpty()) good else changedPart(written, answer),
                    original = written,
                    explanation = item.explanation.trim(),
                )
            }
        }
    }.distinctBy { Drill.normalize(it.target) }

    /**
     * Las palabras de [corrected] que no están en [written] (lo que no cambió al principio y al final se
     * descarta). Si solo se borró algo, las dos palabras que quedaron juntas donde estaba.
     */
    fun changedPart(written: String, corrected: String): String {
        val a = words(written)
        val b = words(corrected)
        var start = 0
        while (start < a.size && start < b.size && same(a[start], b[start])) start++
        var endA = a.size
        var endB = b.size
        while (endA > start && endB > start && same(a[endA - 1], b[endB - 1])) {
            endA--
            endB--
        }
        val changed = b.subList(start, endB)
        if (changed.isNotEmpty()) return changed.joinToString(" ")
        val around = listOfNotNull(b.getOrNull(start - 1), b.getOrNull(endB)).joinToString(" ")
        return around.ifEmpty { corrected.trim() }
    }

    /**
     * Resultado de emparejar cada ejercicio de las pistas con su respuesta revisada, respetando duplicados de
     * número entre bloques o páginas consecutivas (dos secciones que ambas numeran «1, 2, 3»).
     */
    data class MatchedReviews(
        val byExerciseIndex: Map<Int, WorkbookReviewItem>,
        val unmatched: List<WorkbookReviewItem>,
    )

    /**
     * Empareja los ítems de [items] con [exercises] en orden de aparición sin pisar números repetidos:
     * primero por número exacto y luego tolerando puntuación menor (`(1)` ↔ `1`, `1.` ↔ `1`).
     * Todo ítem que sobre (o cuyo número no exista en [exercises]) queda en [MatchedReviews.unmatched].
     */
    fun matchReviews(exercises: List<WorkbookExercise>, items: List<WorkbookReviewItem>): MatchedReviews {
        if (items.isEmpty()) return MatchedReviews(emptyMap(), emptyList())
        val byIndex = LinkedHashMap<Int, WorkbookReviewItem>()
        val usedItems = BooleanArray(items.size)
        val exactQueues = LinkedHashMap<String, ArrayDeque<Int>>()
        val normQueues = LinkedHashMap<String, ArrayDeque<Int>>()
        items.forEachIndexed { idx, item ->
            val raw = item.number.trim()
            exactQueues.getOrPut(raw) { ArrayDeque() }.addLast(idx)
            val norm = normalizeExerciseNumber(raw)
            if (norm.isNotEmpty()) normQueues.getOrPut(norm) { ArrayDeque() }.addLast(idx)
        }
        // Primera pasada: coincidencia exacta en orden.
        exercises.forEachIndexed { exIdx, ex ->
            val q = exactQueues[ex.number.trim()] ?: return@forEachIndexed
            while (q.isNotEmpty()) {
                val itemIdx = q.removeFirst()
                if (!usedItems[itemIdx]) {
                    usedItems[itemIdx] = true
                    byIndex[exIdx] = items[itemIdx]
                    break
                }
            }
        }
        // Segunda pasada: tolerar variantes como "(1)" vs "1" o "1." vs "1" en los aún sin emparejar.
        exercises.forEachIndexed { exIdx, ex ->
            if (exIdx in byIndex) return@forEachIndexed
            val norm = normalizeExerciseNumber(ex.number)
            val q = normQueues[norm] ?: return@forEachIndexed
            while (q.isNotEmpty()) {
                val itemIdx = q.removeFirst()
                if (!usedItems[itemIdx]) {
                    usedItems[itemIdx] = true
                    byIndex[exIdx] = items[itemIdx]
                    break
                }
            }
        }
        val unmatched = items.filterIndexed { idx, _ -> !usedItems[idx] }
        return MatchedReviews(byIndex, unmatched)
    }

    private fun normalizeExerciseNumber(raw: String): String =
        raw.trim().trim('(', ')', '.', ')', ']', '[').replace(SPACE, "").lowercase()

    private val SPACE = Regex("\\s+")
    private fun words(s: String) = s.trim().split(SPACE).filter { it.isNotEmpty() }
    private fun same(x: String, y: String) = Drill.normalize(x) == Drill.normalize(y)
}
