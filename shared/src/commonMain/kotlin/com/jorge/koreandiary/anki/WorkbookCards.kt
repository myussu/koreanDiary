package com.jorge.koreandiary.anki

import com.jorge.koreandiary.ai.WorkbookHints
import com.jorge.koreandiary.ai.WorkbookReview
import com.jorge.koreandiary.ai.ReviewStatus
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.DictionaryExplain
import com.jorge.koreandiary.dictionary.GrammarMatch
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.dictionary.LexicalIntegrity
import com.jorge.koreandiary.dictionary.NounParticles
import com.jorge.koreandiary.dictionary.SentenceAnalyzer
import com.jorge.koreandiary.dictionary.SentenceBreakdown
import com.jorge.koreandiary.dictionary.VerbUsage
import com.jorge.koreandiary.dictionary.WordPrefix
import com.jorge.koreandiary.review.Cloze
import com.jorge.koreandiary.review.ClozeKind
import com.jorge.koreandiary.review.DictionaryCloze
import com.jorge.koreandiary.workbook.SentenceParts

/** De dónde sale una oración para Anki. */
enum class SentenceOrigin(val label: String) {
    /** Tu respuesta, ya corregida (o tal cual, si estaba bien). */
    ANSWER("Tu respuesta"),
    /** La respuesta modelo de un ejercicio. */
    MODEL("Respuesta modelo"),
    /** El ejemplo de una pista: combina la gramática de la lección con otra cosa. */
    HINT("Ejemplo de pista"),
}

/** Una palabra propuesta para Anki. [verified]: existe en el estándar o en el 한국어기초사전. */
data class WordProposal(
    val card: WordCard,
    val preselected: Boolean,
    val verified: Boolean = true,
    val edited: Boolean = false,
)

/** Una oración propuesta para Anki. [rawKey]: clave original antes de cualquier edición manual. */
data class SentenceProposal(
    val card: SentenceCard,
    val origin: SentenceOrigin,
    val preselected: Boolean,
    val rawKey: String = WorkbookCards.key(card),
    val edited: Boolean = false,
)

/** Edición manual de una oración antes de mandarla a Anki. */
data class SentenceEdit(val sentence: String, val translation: String)

/** Edición manual de una tarjeta de palabra (significado en inglés, oración y traducción) antes de mandarla a Anki. */
data class WordEdit(val english: String, val sentence: String, val translation: String)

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
    const val STUDY_TAG = "diario::estudio"

    /** Tarjeta `Maru Korean` a partir de una palabra de Estudio (sin IA: usa diccionario, estándar y tus oraciones). */
    fun studyWordCard(
        form: String,
        kind: String,
        meaningEs: String?,
        level: String,
        sentence: String?,
        dictionary: KoreanDictionary?,
        catalog: StandardCatalog?,
        analyzer: SentenceAnalyzer?,
        month: String,
    ): WordCard {
        val base = form.trim()
        val entry = dictionary?.entries(base)?.firstOrNull { !it.grammar }
        val pos = englishPos(entry?.pos) ?: englishKind(kind)
        val verb = entry?.isVerb == true || kind == "verbo" || kind == "adjetivo"
        val candidateSentence = sentence?.trim().orEmpty()
        // Nunca adjuntar a la tarjeta de Anki una oración que realmente no contenga la palabra.
        val cleanSentence = if (candidateSentence.isNotEmpty() && mentions(candidateSentence, base, verb, dictionary, analyzer)) {
            candidateSentence
        } else ""
        val gloss = meaningEs?.trim()?.takeIf { it.isNotEmpty() }
            ?: dictionary?.let { runCatching { SentenceBreakdown.gloss(it, base) }.getOrNull() }.orEmpty()
        val cardLevel = level.takeUnless { it.isBlank() || it == "desconocido" }
            ?: catalog?.let { runCatching { it.word(base) }.getOrNull() }?.let { "${it.level}급" }
            ?: entry?.level?.let(::dictionaryLevel).orEmpty()
        val verbUsage = if (pos == "verb" || entry?.pos == "동사") {
            dictionary?.let { runCatching { VerbUsage.analyze(it, base, sentence = cleanSentence, meaningEs = gloss) }.getOrNull() }
        } else null
        val cardUsage = dictionary?.let { runCatching { WordPrefix.combinedUsage(it, base, verbUsage) }.getOrNull() }
            ?: verbUsage?.cardText.orEmpty()
        return WordCard(
            word = base,
            surface = if (cleanSentence.isEmpty()) base else surfaceIn(cleanSentence, base, verb, dictionary, analyzer),
            meaningEn = "",
            meaningEs = gloss,
            pronunciation = entry?.let { e -> runCatching { dictionary.detail(e)?.pronunciation }.getOrNull() }.orEmpty(),
            pos = pos.orEmpty(),
            usage = cardUsage,
            level = cardLevel,
            sentence = cleanSentence,
            translation = "",
            source = "KoreanDiary · Estudio",
            tags = MaruCards.tags(listOfNotNull(TAG, STUDY_TAG, pos?.let(MaruCards::posTag), verbUsage?.ankiTag, "added::$month")),
        )
    }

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
        edits: Map<String, SentenceEdit> = emptyMap(),
        wordEdits: Map<String, WordEdit> = emptyMap(),
    ): List<WordProposal> = hints.vocab.distinctBy { it.form.trim() }.mapNotNull { v ->
        val form = v.form.trim()
        if (form.isEmpty()) return@mapNotNull null
        val extra = hints.vocabExtras[v.form] ?: hints.vocabExtras[form]
        val verb = isVerb(form, v.kind, dictionary)
        val wordKey = "w:$form"
        val customWord = wordEdits[wordKey]
        val candidates = sentencesOf(extra?.sentence.orEmpty(), extra?.sentenceEnglish.orEmpty()).map { (s, tr) ->
            val se = edits["s:" + normalized(s)]
            val editedS = se?.sentence?.trim().orEmpty()
            if (editedS.isNotEmpty()) editedS to se!!.translation.trim() else s to tr
        }
        // Nunca adjuntar una oración que no mencione realmente la palabra (D-14), salvo que el usuario la edite a mano.
        val (autoSentence, autoTranslation) = firstMentioning(
            candidates, form, verb, dictionary, analyzer, allowSingleFallback = false,
        ) ?: ("" to "")
        val finalEnglish = customWord?.english?.trim()
            ?: extra?.english?.trim()?.takeIf { it.isNotEmpty() }
            ?: dictionary?.let { runCatching { it.englishGloss(form) }.getOrNull() }.orEmpty()
        val finalSentence = customWord?.sentence?.trim() ?: autoSentence
        val finalTranslation = if (customWord != null) customWord.translation.trim() else autoTranslation
        val verified = LexicalIntegrity.isKnownWord(form, dictionary, catalog)
        WordProposal(
            wordCard(form, v.kind, v.meaning, finalEnglish, finalSentence, finalTranslation, dictionary, catalog, analyzer, source, month),
            // Si la lectura de la página no aparece en el diccionario ni en el estándar, no entra premarcada para Anki.
            preselected = verified,
            verified = verified,
            edited = customWord != null,
        )
    }

    /**
     * Una palabra que agregas tú porque la página no la trajo (los verbos y adjetivos de un recuadro, como
     * 강하다), con [english] (su significado en inglés, si ya se sabe). Se busca en el diccionario (si
     * escribes 강한, entra 강하다) y va con la primera oración de la página que la usa, con su traducción. Null
     * si no escribiste nada.
     */
    fun manualWord(
        written: String,
        english: String,
        hints: WorkbookHints,
        review: WorkbookReview?,
        dictionary: KoreanDictionary?,
        catalog: StandardCatalog?,
        analyzer: SentenceAnalyzer?,
        source: String,
        month: String,
        edits: Map<String, SentenceEdit> = emptyMap(),
        wordEdits: Map<String, WordEdit> = emptyMap(),
    ): WordProposal? {
        val typed = written.trim().trim('.', ',', '!', '?')
        if (typed.isEmpty()) return null
        val form = when {
            dictionary == null -> typed
            dictionary.entries(typed).any { !it.grammar } -> typed
            else -> runCatching { dictionary.baseForms(typed).firstOrNull { !it.grammar }?.form }.getOrNull() ?: typed
        }
        val verb = isVerb(form, null, dictionary)
        val customWord = wordEdits["w:$form"]
        // En palabras agregadas a mano nunca adjuntar una oración ajena aunque la página solo tenga una.
        val (autoSentence, autoTranslation) = firstMentioning(
            pageSentences(hints, review, edits), form, verb, dictionary, analyzer, allowSingleFallback = false,
        ) ?: ("" to "")
        val finalEnglish = customWord?.english?.trim()
            ?: english.trim().ifEmpty { dictionary?.let { runCatching { it.englishGloss(form) }.getOrNull() }.orEmpty() }
        val finalSentence = customWord?.sentence?.trim() ?: autoSentence
        val finalTranslation = if (customWord != null) customWord.translation.trim() else autoTranslation
        val verified = LexicalIntegrity.isKnownWord(form, dictionary, catalog)
        return WordProposal(
            wordCard(form, null, null, finalEnglish, finalSentence, finalTranslation, dictionary, catalog, analyzer, source, month),
            preselected = true,
            verified = verified,
            edited = customWord != null,
        )
    }

    /** Las oraciones de la página, cada una con su traducción: tus respuestas, las modelo, los ejemplos y las de las palabras. */
    private fun pageSentences(
        hints: WorkbookHints,
        review: WorkbookReview?,
        edits: Map<String, SentenceEdit> = emptyMap(),
    ): List<Pair<String, String>> =
        (review?.items.orEmpty().flatMap { sentencesOf(it.finalSentence, it.translation) } +
            hints.exercises.flatMap { sentencesOf(it.answer, it.answerEnglish) } +
            hints.exercises.flatMap { e -> e.hints.flatMap { sentencesOf(it.example, it.english) } } +
            hints.vocabExtras.values.flatMap { sentencesOf(it.sentence.orEmpty(), it.sentenceEnglish.orEmpty()) })
            .map { (sentence, translation) ->
                val edit = edits["s:" + normalized(sentence)]
                val editedSentence = edit?.sentence?.trim().orEmpty()
                if (editedSentence.isNotEmpty()) editedSentence to edit!!.translation.trim()
                else sentence to translation
            }

    /** Cada oración de [text] con su traducción ([SentenceParts]). */
    private fun sentencesOf(text: String, translation: String): List<Pair<String, String>> {
        val parts = SentenceParts.split(text)
        val translations = SentenceParts.translations(parts, translation)
        return parts.mapIndexed { i, p -> p.text to translations.getOrElse(i) { "" } }
    }

    private fun firstMentioning(
        sentences: List<Pair<String, String>>,
        form: String,
        verb: Boolean,
        dictionary: KoreanDictionary?,
        analyzer: SentenceAnalyzer?,
        allowSingleFallback: Boolean,
    ): Pair<String, String>? = sentences.firstOrNull { mentions(it.first, form, verb, dictionary, analyzer) }
        ?: if (allowSingleFallback && sentences.size == 1) sentences.first() else null

    private fun isVerb(form: String, kind: String?, dictionary: KoreanDictionary?): Boolean =
        dictionary?.entries(form)?.firstOrNull { !it.grammar }?.isVerb == true || kind == "verbo" || kind == "adjetivo"

    /** La tarjeta de una palabra: lo que sabe el diccionario y el estándar, y lo que dio la IA. */
    private fun wordCard(
        form: String,
        kind: String?,
        aiMeaning: String?,
        english: String,
        sentence: String,
        translation: String,
        dictionary: KoreanDictionary?,
        catalog: StandardCatalog?,
        analyzer: SentenceAnalyzer?,
        source: String,
        month: String,
    ): WordCard {
        val entry = dictionary?.entries(form)?.firstOrNull { !it.grammar }
        val pos = englishPos(entry?.pos) ?: kind?.let(::englishKind)
        val verb = entry?.isVerb == true || kind == "verbo" || kind == "adjetivo"
        // Del diccionario primero (datos fijos, no de la IA); si no la tiene, lo que dijo la IA.
        val glossEs = dictionary?.let { runCatching { SentenceBreakdown.gloss(it, form) }.getOrNull() } ?: aiMeaning?.trim().orEmpty()
        val verbUsage = if (pos == "verb" || entry?.pos == "동사") {
            dictionary?.let {
                runCatching {
                    VerbUsage.analyze(it, form, sentence = sentence, meaningEn = english, meaningEs = glossEs)
                }.getOrNull()
            }
        } else null
        val cardUsage = dictionary?.let { runCatching { WordPrefix.combinedUsage(it, form, verbUsage) }.getOrNull() }
            ?: verbUsage?.cardText.orEmpty()
        return WordCard(
            word = form,
            surface = if (sentence.isEmpty()) form else surfaceIn(sentence, form, verb, dictionary, analyzer),
            meaningEn = english.trim(),
            meaningEs = glossEs,
            pronunciation = entry?.let { e -> runCatching { dictionary.detail(e)?.pronunciation }.getOrNull() }.orEmpty(),
            pos = pos.orEmpty(),
            usage = cardUsage,
            level = catalog?.let { runCatching { it.word(form) }.getOrNull() }?.let { "${it.level}급" }
                ?: entry?.level?.let(::dictionaryLevel).orEmpty(),
            sentence = sentence,
            translation = if (sentence.isEmpty()) "" else translation.trim(),
            source = source,
            tags = MaruCards.tags(listOfNotNull(TAG, WORKBOOK_TAG, pos?.let(MaruCards::posTag), verbUsage?.ankiTag, "added::$month")),
        )
    }

    /**
     * Las oraciones de la página, sin repetir: primero tus respuestas (ya corregidas: vienen marcadas), después
     * las respuestas modelo y los ejemplos de las pistas (sin marcar: son muchas y no todas sirven).
     */
    fun sentences(
        hints: WorkbookHints,
        review: WorkbookReview?,
        lessons: List<String>,
        dictionary: KoreanDictionary?,
        analyzer: SentenceAnalyzer?,
        source: String,
        month: String,
        edits: Map<String, SentenceEdit> = emptyMap(),
    ): List<SentenceProposal> {
        val tags = MaruCards.tags(listOf(TAG, "sentence", WORKBOOK_TAG, "added::$month"))
        // La gramática de la lección (una o varias formas): la elegida o la que la IA marcó con ★.
        val lessonForms = lessons.map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { hints.grammar.filter { it.focus }.map { it.form } }
        val focusMeaning = hints.grammar.firstOrNull { it.focus }?.meaning
        // Las gramáticas que pueden aparecer en las oraciones de esta página, con lo que expresan.
        val known = buildList {
            lessonForms.forEach { f -> add(f to (hints.grammar.firstOrNull { it.form == f }?.meaning ?: focusMeaning).orEmpty()) }
            hints.grammar.forEach { add(it.form to it.meaning.orEmpty()) }
            hints.exercises.forEach { e -> e.hints.filter { it.isGrammar }.forEach { add(it.form to it.use) } }
        }.distinctBy { it.first }

        fun grammarOf(sentence: String): List<GrammarNote> = known.filter { (form, _) ->
            matchesGrammar(sentence, form, dictionary)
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

        /**
         * Una tarjeta por oración: un texto con varias (las partes ① … ④ de un ejercicio, un diálogo) se separa,
         * sin el número ni la flecha del libro, y cada una lleva su traducción. [notes]: lo de esa oración.
         */
        fun addParts(text: String, translation: String, origin: SentenceOrigin, preselected: Boolean, notes: (Int, List<SentenceParts.Part>) -> List<GrammarNote>) {
            val parts = SentenceParts.split(text)
            val translations = SentenceParts.translations(parts, translation)
            parts.forEachIndexed { i, p ->
                val rawKey = "s:" + normalized(p.text)
                val edit = edits[rawKey]
                val finalText = edit?.sentence?.trim()?.takeIf { it.isNotEmpty() } ?: p.text
                val finalTranslation = edit?.translation?.trim() ?: translations.getOrElse(i) { "" }
                out += SentenceProposal(
                    card = card(finalText, finalTranslation, notes(i, parts)),
                    origin = origin,
                    preselected = preselected,
                    rawKey = rawKey,
                    edited = edit != null,
                )
            }
        }

        review?.items?.forEach { item ->
            val final = item.finalSentence
            if (final.isEmpty()) return@forEach
            val written = SentenceParts.split(item.written)
            val answers = SentenceParts.split(item.answerSentence)
            addParts(final, item.translation, SentenceOrigin.ANSWER, preselected = true) { i, parts ->
                // Lo que se corrigió en esta oración, como en la revisión: qué escribiste y por qué cambió.
                val mine = SentenceParts.counterpart(written, parts, i)
                val matchedAnswer = SentenceParts.counterpart(answers, parts, i)
                // Si la IA numeró en "c"/"nat" solo el inciso corregido (p. ej. solo ①), los demás incisos estaban bien.
                val omittedCorrectMark = matchedAnswer == null && parts[i].mark != null && answers.any { it.mark != null }
                val goodAnswer = matchedAnswer ?: parts[i].text
                if (!omittedCorrectMark && item.status != ReviewStatus.OK && item.explanation.isNotBlank() && mine != null && normalized(mine) != normalized(goodAnswer)) {
                    listOf(GrammarNote("", "Escribiste «$mine». ${item.explanation.trim()}"))
                } else emptyList()
            }
        }
        hints.exercises.forEach { e ->
            if (e.answer.isNotBlank()) addParts(e.answer, e.answerEnglish, SentenceOrigin.MODEL, preselected = false) { _, _ -> emptyList() }
        }
        hints.exercises.forEach { e ->
            e.hints.filter { it.example.isNotBlank() }.forEach { h ->
                addParts(h.example, h.english, SentenceOrigin.HINT, preselected = false) { _, _ -> listOf(GrammarNote(h.form, h.use)) }
            }
        }
        return out.distinctBy { normalized(it.card.sentence) }
    }

    /** Busca [form] en [sentence] aceptando notación de libro (`A/V-(으)니까`, `N만 하다`, etc.). */
    internal fun matchesGrammar(sentence: String, form: String, dictionary: KoreanDictionary?): Boolean {
        val trimmed = form.trim()
        if (trimmed.isEmpty()) return false
        if (dictionary != null) {
            val family = runCatching { DictionaryExplain.grammarFamily(dictionary, trimmed) }.getOrDefault(emptyList())
            if (family.isNotEmpty()) {
                return family.any { e ->
                    when {
                        !e.grammar -> sentence.contains(e.form)
                        !GrammarMatch.locatable(e.form) -> false
                        else -> runCatching { GrammarMatch.find(sentence, e.form, expression = e.pos == "품사 없음") != null }.getOrDefault(false)
                    }
                }
            }
        }
        val direct = runCatching { GrammarMatch.find(sentence, trimmed) != null }.getOrDefault(false)
        if (direct) return true
        val hasDash = '-' in trimmed || '~' in trimmed
        val candidates = runCatching { DictionaryExplain.grammarCandidates(trimmed) }.getOrDefault(emptyList())
            .filter { c -> if (hasDash) c.startsWith("-") || ' ' in c else true }
        return candidates.any { c ->
            runCatching { GrammarMatch.find(sentence, c) != null }.getOrDefault(false)
        }
    }

    /**
     * ¿[sentence] usa [form]? Con sus partículas, conjugada (긴장되다 → 긴장됐는데) o en el verbo que sale de ella
     * (공부 → 공부했어요). Nunca dentro de otra palabra: antes bastaba con que las letras estuvieran ahí, y la
     * tarjeta de 일 podía llevar una oración con 내일 y la de 물, una con 선물 (D-14).
     */
    internal fun mentions(sentence: String, form: String, verb: Boolean, dictionary: KoreanDictionary?, analyzer: SentenceAnalyzer?): Boolean =
        startOf(sentence, form, verb, dictionary, analyzer) != null

    /** Dónde usa [sentence] la palabra [form]; null si no la usa. */
    private fun startOf(sentence: String, form: String, verb: Boolean, dictionary: KoreanDictionary?, analyzer: SentenceAnalyzer?): Int? {
        if (form.isEmpty()) return null
        val kind = if (verb) ClozeKind.VERB else ClozeKind.WORD
        if (dictionary != null && dictionary.isWord(form)) {
            return runCatching { DictionaryCloze.mention(dictionary, sentence, form, kind, analyzer) }.getOrNull()?.start
        }
        // Lo que el diccionario no tiene (un nombre propio, una expresión como «마음에 들다») se busca tal cual o
        // por su raíz; una sílaba suelta, solo entera.
        if (form.length == 1) return NounParticles.wholeWord(sentence, form).takeIf { it >= 0 }
        return sentence.indexOf(form).takeIf { it >= 0 }
            ?: sentence.indexOf(form.removeSuffix("다")).takeIf { it >= 0 && verb && form.length > 2 }
            ?: if (dictionary == null) Cloze.blankIn(sentence, form, kind)?.start
            else runCatching { DictionaryCloze.wordBlank(dictionary, sentence, form, kind, analyzer) }.getOrNull()?.start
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

    /** Variantes del campo `Sentence` para comprobar duplicados en AnkiDroid aunque cambie el punto final. */
    fun sentenceDuplicateCandidates(sentence: String): List<String> {
        val clean = sentence.trim()
        val norm = normalized(clean)
        val variants = if (norm.isEmpty()) listOf(clean) else listOf(clean, norm, "$norm.", "$norm?", "$norm!", "$norm。")
        return variants
            .map { MaruCards.esc(it) }
            .filter { it.isNotEmpty() }
            .distinct()
    }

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
        val start = startOf(sentence, form, verb, dictionary, analyzer) ?: return form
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
    internal fun englishKind(kind: String): String? = when (kind) {
        "sustantivo" -> "noun"
        "verbo" -> "verb"
        "adjetivo" -> "adjective"
        "adverbio" -> "adverb"
        else -> null
    }

    internal fun dictionaryLevel(level: Int): String? = when (level) {
        1 -> "초급"
        2 -> "중급"
        3 -> "고급"
        else -> null
    }
}
