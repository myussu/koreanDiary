package com.jorge.koreandiary.anki

import com.jorge.koreandiary.ai.WorkbookHints
import com.jorge.koreandiary.ai.WorkbookReview
import com.jorge.koreandiary.ai.ReviewStatus
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.GrammarMatch
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.dictionary.SentenceAnalyzer
import com.jorge.koreandiary.dictionary.SentenceBreakdown
import com.jorge.koreandiary.review.ClozeKind
import com.jorge.koreandiary.review.DictionaryCloze

/** De dónde sale una oración para Anki. */
enum class SentenceOrigin(val label: String) {
    /** Tu respuesta, ya corregida (o tal cual, si estaba bien). */
    ANSWER("Tu respuesta"),
    /** La respuesta modelo de un ejercicio. */
    MODEL("Respuesta modelo"),
    /** El ejemplo de una pista: combina la gramática de la lección con otra cosa. */
    HINT("Ejemplo de pista"),
}

/** Una palabra propuesta para Anki. */
data class WordProposal(val card: WordCard, val preselected: Boolean)

/** Una oración propuesta para Anki. */
data class SentenceProposal(val card: SentenceCard, val origin: SentenceOrigin, val preselected: Boolean)

/**
 * Las tarjetas que propone una página del workbook, en el formato de Maru ([MaruCards]): las palabras
 * impresas (con la oración de la página donde aparecen) y las oraciones (tus respuestas ya corregidas, las
 * respuestas modelo y los ejemplos de las pistas). Lo que el diccionario sabe sale de él, sin IA: el
 * significado en español, la categoría, el nivel, cómo se pronuncia y, en las oraciones, cada palabra con sus
 * piezas. La IA da el inglés (significado y traducciones), como en las tarjetas que Maru hace en la PC.
 */
object WorkbookCards {
    const val TAG = "diario"
    const val WORKBOOK_TAG = "diario::workbook"

    /** «Workbook 4A · unidad 5». */
    fun source(level: String, unit: Int?): String =
        "Workbook" + level.trim().let { if (it.isEmpty()) "" else " $it" } + (unit?.let { " · unidad $it" } ?: "")

    /** Las palabras de la página, en el orden de la página y sin repetir. */
    fun words(
        hints: WorkbookHints,
        dictionary: KoreanDictionary?,
        catalog: StandardCatalog?,
        analyzer: SentenceAnalyzer?,
        source: String,
        month: String,
    ): List<WordProposal> = hints.vocab.distinctBy { it.form.trim() }.mapNotNull { v ->
        val form = v.form.trim()
        if (form.isEmpty()) return@mapNotNull null
        val entry = dictionary?.entries(form)?.firstOrNull { !it.grammar }
        val extra = hints.vocabExtras[v.form] ?: hints.vocabExtras[form]
        val pos = englishPos(entry?.pos) ?: englishKind(v.kind)
        val sentence = extra?.sentence?.trim().orEmpty()
        val verb = entry?.isVerb == true || v.kind == "verbo" || v.kind == "adjetivo"
        val card = WordCard(
            word = form,
            surface = if (sentence.isEmpty()) form else surfaceIn(sentence, form, verb, dictionary, analyzer),
            meaningEn = extra?.english?.trim().orEmpty(),
            // Del diccionario primero (datos fijos, no de la IA); si no la tiene, lo que dijo la IA.
            meaningEs = dictionary?.let { runCatching { SentenceBreakdown.gloss(it, form) }.getOrNull() } ?: v.meaning?.trim().orEmpty(),
            pronunciation = entry?.let { e -> runCatching { dictionary.detail(e)?.pronunciation }.getOrNull() }.orEmpty(),
            pos = pos.orEmpty(),
            level = catalog?.let { runCatching { it.word(form) }.getOrNull() }?.let { "${it.level}급" }
                ?: entry?.level?.let(::dictionaryLevel).orEmpty(),
            sentence = sentence,
            translation = extra?.sentenceEnglish?.trim().orEmpty(),
            source = source,
            tags = MaruCards.tags(listOfNotNull(TAG, WORKBOOK_TAG, pos?.let(MaruCards::posTag), "added::$month")),
        )
        WordProposal(card, preselected = true)
    }

    /**
     * Las oraciones de la página, sin repetir: primero tus respuestas (ya corregidas: vienen marcadas), después
     * las respuestas modelo y los ejemplos de las pistas (sin marcar: son muchas y no todas sirven).
     */
    fun sentences(
        hints: WorkbookHints,
        review: WorkbookReview?,
        lesson: String?,
        dictionary: KoreanDictionary?,
        analyzer: SentenceAnalyzer?,
        source: String,
        month: String,
    ): List<SentenceProposal> {
        val tags = MaruCards.tags(listOf(TAG, "sentence", WORKBOOK_TAG, "added::$month"))
        val lessonForm = lesson?.trim()?.takeIf { it.isNotEmpty() }
            ?: hints.grammar.firstOrNull { it.focus }?.form
        val lessonMeaning = hints.grammar.firstOrNull { it.form == lessonForm }?.meaning
            ?: hints.grammar.firstOrNull { it.focus }?.meaning
        // Las gramáticas que pueden aparecer en las oraciones de esta página, con lo que expresan.
        val known = buildList {
            lessonForm?.let { add(it to lessonMeaning.orEmpty()) }
            hints.grammar.forEach { add(it.form to it.meaning.orEmpty()) }
            hints.exercises.forEach { e -> e.hints.filter { it.isGrammar }.forEach { add(it.form to it.use) } }
        }.distinctBy { it.first }

        fun grammarOf(sentence: String): List<GrammarNote> = known.filter { (form, _) ->
            runCatching { GrammarMatch.find(sentence, form) != null }.getOrDefault(false)
        }.map { (form, meaning) -> GrammarNote(form, meaning) }

        fun card(sentence: String, translation: String, extra: List<GrammarNote>) = SentenceCard(
            sentence = sentence,
            translation = translation.trim(),
            words = dictionary?.let { wordsOf(it, sentence, analyzer) }.orEmpty(),
            grammar = (grammarOf(sentence) + extra).distinctBy { it.head.ifEmpty { it.body } },
            source = source,
            tags = tags,
        )

        val out = mutableListOf<SentenceProposal>()
        review?.items?.forEach { item ->
            val sentence = item.finalSentence
            if (sentence.isEmpty()) return@forEach
            // Lo que se corrigió, como en la revisión: qué escribiste y por qué cambió (una línea sin negrita).
            val fix = if (item.status != ReviewStatus.OK && item.explanation.isNotBlank() && item.written.isNotBlank() && item.written.trim() != sentence) {
                listOf(GrammarNote("", "Escribiste «${item.written.trim()}». ${item.explanation.trim()}"))
            } else emptyList()
            out += SentenceProposal(card(sentence, item.translation, fix), SentenceOrigin.ANSWER, preselected = true)
        }
        hints.exercises.forEach { e ->
            if (e.answer.isNotBlank()) out += SentenceProposal(card(e.answer.trim(), e.answerEnglish, emptyList()), SentenceOrigin.MODEL, preselected = false)
        }
        hints.exercises.forEach { e ->
            e.hints.filter { it.example.isNotBlank() }.forEach { h ->
                val note = listOf(GrammarNote(h.form, h.use))
                out += SentenceProposal(card(h.example.trim(), h.english, note), SentenceOrigin.HINT, preselected = false)
            }
        }
        return out.distinctBy { normalized(it.card.sentence) }
    }

    /**
     * Pistas pedidas antes de las tarjetas (2026-11-30): sin el inglés de las palabras ni sus oraciones, ni la
     * traducción de las respuestas modelo. Pedirlas otra vez las completa.
     */
    fun hintsLackCardData(hints: WorkbookHints): Boolean =
        (hints.vocab.isNotEmpty() && hints.vocabExtras.isEmpty()) ||
            (hints.exercises.any { it.answer.isNotBlank() } && hints.exercises.all { it.answerEnglish.isBlank() })

    /** Una revisión de antes de las tarjetas: sus respuestas no traen la traducción al inglés. */
    fun reviewLacksCardData(review: WorkbookReview?): Boolean =
        review != null && review.items.isNotEmpty() && review.items.all { it.translation.isBlank() }

    /** La misma oración aunque cambien los espacios o el punto final. */
    fun normalized(sentence: String): String = sentence.trim().trimEnd('.', '!', '?', '。').replace(Regex("\\s+"), " ")

    /** Con qué se recuerda en la sesión que una palabra ya se mandó a Anki. */
    fun key(card: WordCard): String = "w:" + card.word.trim()

    /** Con qué se recuerda que una oración ya se mandó a Anki. */
    fun key(card: SentenceCard): String = "s:" + normalized(card.sentence)

    /** Cada palabra de la oración con su forma de diccionario, su significado y sus piezas, como el campo `Words` de Maru. */
    fun wordsOf(dictionary: KoreanDictionary, sentence: String, analyzer: SentenceAnalyzer?): List<SentenceWord> {
        val result = runCatching { SentenceBreakdown.of(dictionary, sentence, analyzer) }.getOrNull() ?: return emptyList()
        return result.words.mapNotNull { w ->
            val lemma = w.lemma?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val pieces = w.grammar.joinToString(" + ") { p -> if (p.label.isNullOrBlank()) p.form else "${p.form} (${p.label})" }
            SentenceWord(
                word = lemma,
                surface = w.text,
                formula = if (pieces.isEmpty()) "" else "$lemma + $pieces",
                meaningEs = w.gloss.orEmpty(),
            )
        }
    }

    /**
     * Cómo aparece [form] en [sentence], para resaltarla: la palabra entera, con su partícula o su terminación
     * (`의도는`, `만났어요`), como las tarjetas de Maru. Si no la encuentra, la forma de diccionario.
     */
    fun surfaceIn(sentence: String, form: String, verb: Boolean, dictionary: KoreanDictionary?, analyzer: SentenceAnalyzer?): String {
        val kind = if (verb) ClozeKind.VERB else ClozeKind.WORD
        val start = dictionary?.let { d -> runCatching { DictionaryCloze.wordBlank(d, sentence, form, kind, analyzer) }.getOrNull() }?.start
            ?: sentence.indexOf(if (verb) form.removeSuffix("다") else form).takeIf { it >= 0 && (!verb || form.length > 2) }
            ?: return form
        return tokenAt(sentence, start) ?: form
    }

    private fun tokenAt(sentence: String, at: Int): String? {
        if (at !in sentence.indices) return null
        var from = at
        while (from > 0 && !sentence[from - 1].isWhitespace()) from--
        var to = at
        while (to < sentence.length && !sentence[to].isWhitespace()) to++
        return sentence.substring(from, to).trim('.', '!', '?', ',', '…', '"', '\'', '“', '”', '(', ')').takeIf { it.isNotEmpty() }
    }

    /** La categoría del diccionario en inglés, con los nombres de Maru. */
    fun englishPos(pos: String?): String? = when (pos?.trim()) {
        "명사" -> "noun"
        "의존 명사" -> "bound noun"
        "대명사" -> "pronoun"
        "수사" -> "numeral"
        "동사", "보조 동사" -> "verb"
        "형용사", "보조 형용사" -> "adjective"
        "부사" -> "adverb"
        "관형사" -> "determiner"
        "감탄사" -> "interjection"
        else -> null
    }

    /** El tipo de la app (el que dijo la IA) en inglés. */
    private fun englishKind(kind: String): String? = when (kind) {
        "sustantivo" -> "noun"
        "verbo" -> "verb"
        "adjetivo" -> "adjective"
        "adverbio" -> "adverb"
        else -> null
    }

    private fun dictionaryLevel(level: Int): String? = when (level) {
        1 -> "초급"
        2 -> "중급"
        3 -> "고급"
        else -> null
    }
}
