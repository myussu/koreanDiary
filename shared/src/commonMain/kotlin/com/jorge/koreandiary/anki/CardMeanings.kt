package com.jorge.koreandiary.anki

import com.jorge.koreandiary.dictionary.DictEntry
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.dictionary.PeruSpanish

/** Qué dice una tarjeta que significa su palabra: en inglés, en español o en los dos. */
data class CardMeaning(val en: String = "", val es: String = "") {
    val isBlank: Boolean get() = en.isBlank() && es.isBlank()

    /**
     * El mismo significado, aunque esté dicho de otra forma («cumplir» y «respetar, cumplir»): comparten una palabra del
     * español o, si uno no lo tiene, del inglés. Manda el español porque el inglés suele ser uno para varios sentidos (컵
     * «cup»: vaso, taza).
     */
    fun same(other: CardMeaning): Boolean = share(es, other.es, english = false) ?: (share(en, other.en, english = true) == true)

    /** Comparten una palabra en algún idioma: alcanza para saber de cuál de las que se escriben igual es una tarjeta. */
    fun akin(other: CardMeaning): Boolean = share(es, other.es, english = false) == true || share(en, other.en, english = true) == true

    /** ¿Se pueden comparar? No cuando uno solo está en español y el otro solo en inglés. */
    fun comparable(other: CardMeaning): Boolean = share(es, other.es, english = false) != null || share(en, other.en, english = true) != null

    private companion object {
        /** ¿Dos textos tienen algo en común? Null si alguno no dice nada. */
        fun share(a: String, b: String, english: Boolean): Boolean? {
            val these = wordings(a, english)
            val those = wordings(b, english)
            return if (these.isEmpty() || those.isEmpty()) null else these.any { it in those }
        }

        /** Las formas de decirlo, una por una: «to keep; abide by (a rule)» → keep, abide by. */
        fun wordings(text: String, english: Boolean): Set<String> {
            val bare = StringBuilder()
            var depth = 0
            for (c in text) when (c) {
                '(', '[' -> depth++
                ')', ']' -> if (depth > 0) depth--
                else -> if (depth == 0) bare.append(c)
            }
            return bare.toString().lowercase().split(',', ';', '·', '/').map { it.trim().replace(SPACES, " ") }
                .map { if (english) it.replace(ENGLISH_START, "") else it }.filter { it.isNotEmpty() }.toSet()
        }

        val SPACES = Regex("\\s+")
        val ENGLISH_START = Regex("^(?:to|a|an|the) ")
    }
}

/** Una tarjeta «Maru Korean» que Anki ya tiene: el id de su nota, su palabra y qué dice que significa. */
data class AnkiNote(val id: Long, val word: String, val meanings: List<CardMeaning>) {
    /** «respetar, cumplir / proteger». */
    val label: String get() = meanings.joinToString(" / ") { it.es.ifBlank { it.en } }

    /** ¿Ya dice el significado de [card]? */
    fun says(card: WordCard): Boolean = CardMeaning(card.meaningEn, card.meaningEs).let { here -> meanings.any { it.same(here) } }
}

/**
 * Lo que se sabe del significado de una tarjeta además de su texto: de cuál de las palabras que se escriben igual es
 * ([DictEntry.homonym]; null si no se sabe) y otras formas de decirlo.
 */
data class MeaningHint(val homonym: Int? = null, val synonyms: String = "")

/** Lo que falta en Anki de una palabra que ya tiene tarjeta ([note]). */
data class AnkiCase(val kind: Kind, val note: AnkiNote) {
    enum class Kind {
        /** Otro significado de la misma palabra (지키다 «respetar» y «proteger»): va en su tarjeta. */
        MEANING,
        /** Otra palabra que solo se escribe igual (배 «barriga» y «barco»): va en la suya. */
        WORD,
    }
}

/**
 * Una tarjeta con más de un significado, y dos palabras que solo se escriben igual (D-24). 지키다 está en Anki como
 * «respetar» y sale en otra oración como «proteger»: ese significado se suma a la tarjeta que tienes, con su oración, al
 * final de `Examples`. 배 «barriga» y 배 «barco» son dos palabras: cada una con su tarjeta, y las dos muestran su oración
 * por delante, junto al sonido de la palabra (`WordAudio`), porque las letras no dicen cuál es.
 *
 * Usa los campos que ya tiene toda nota de Maru: agregar uno al tipo de nota obliga a Anki a elegir qué lado de la
 * sincronización se queda, y se pueden perder repasos del celular. El mismo HTML lo escribe y lo lee Maru
 * (`crates/maru-srs/src/anki_meanings.rs`): hay que cambiarlos juntos.
 */
object CardMeanings {
    private const val BLOCK = "<div class=\"sense\">"
    private const val FRONT = "<div class=\"ctx ko front\">"
    private const val MEANING = "<div class=\"meaning\">"
    private const val MEANING_ES = "<div class=\"meaning es\">"

    // ───────────────────────────── qué falta en Anki ─────────────────────────────

    /**
     * Qué falta en Anki de [card], una palabra de la que ya tiene [notes]; null si alguna tarjeta ya dice lo mismo o si no
     * se puede saber. Que es otra palabra solo lo puede decir el diccionario; ante la duda, es otro significado de la misma.
     * Llamar fuera del hilo principal: lee el diccionario.
     */
    fun caseOf(dictionary: KoreanDictionary?, card: WordCard, hint: MeaningHint, notes: List<AnkiNote>): AnkiCase? {
        val word = card.word.trim()
        val own = notes.filter { it.word == word }
        val here = CardMeaning(card.meaningEn, card.meaningEs)
        val anyWording = here.copy(es = listOf(here.es, hint.synonyms).filter { it.isNotBlank() }.joinToString(", "))
        val said = own.flatMap { it.meanings }
        if (said.none { it.comparable(anyWording) } || said.any { it.same(anyWording) }) return null
        val entries = entriesOf(dictionary, word)
        val mine = hint.homonym?.let(::listOf) ?: entries.filter { (_, means) -> means.any { it.akin(here) } }.map { it.first.homonym }
        val its = own.map { it to homonymsOf(entries, it.meanings) }
        // Si de una de las dos no se sabe cuál es, puede ser la otra solo si esa tiene más de un significado: 배 «barco» no.
        val mate = its.firstOrNull { (_, numbers) -> numbers.any { it in mine } }
            ?: its.firstOrNull { (_, numbers) -> (mine.isEmpty() || numbers.isEmpty()) && hasMore(entries, numbers + mine) }
        return if (mate != null) AnkiCase(AnkiCase.Kind.MEANING, mate.first) else AnkiCase(AnkiCase.Kind.WORD, own.first())
    }

    /** Las palabras del diccionario que se escriben así, con lo que significa cada una. */
    private fun entriesOf(dictionary: KoreanDictionary?, form: String): List<Pair<DictEntry, List<CardMeaning>>> =
        dictionary?.entries(form).orEmpty().filter { !it.grammar }.map { e ->
            e to dictionary?.detail(e)?.senses.orEmpty().map { s -> CardMeaning(es = s.lemma?.let { "$it, ${PeruSpanish.adaptLemma(it)}" }.orEmpty()) }
        }

    /**
     * De cuáles de [entries] es una tarjeta con estos [meanings]; vacío si no se puede saber. Un sustantivo que también es
     * adverbio (진짜) son dos entradas del diccionario y una sola palabra para quien estudia: van los dos números.
     */
    private fun homonymsOf(entries: List<Pair<DictEntry, List<CardMeaning>>>, meanings: List<CardMeaning>): Set<Int> {
        val own = entries.filter { (_, means) -> means.any { m -> meanings.any { it.akin(m) } } }.map { it.first }
        return sameWords(entries, own).map { it.first.homonym }.toSet()
    }

    /** ¿Puede tener otro significado alguna de las palabras [numbers]? Sí si no se sabe cuál es, o si no hay otra que se escriba igual. */
    private fun hasMore(entries: List<Pair<DictEntry, List<CardMeaning>>>, numbers: Set<Int>): Boolean =
        numbers.isEmpty() || entries.size < 2 || entries.map { it.first }.filter { it.homonym in numbers }.any { e -> sameWords(entries, listOf(e)).sumOf { it.second.size } > 1 }

    /** Las de [entries] que para quien estudia son una de [own]. */
    private fun sameWords(entries: List<Pair<DictEntry, List<CardMeaning>>>, own: List<DictEntry>): List<Pair<DictEntry, List<CardMeaning>>> =
        entries.filter { (e, _) -> own.any { it.homonym == e.homonym || oneWord(it.pos, e.pos) } }

    /** Dos categorías que puede tener una misma palabra. Dos sustantivos, o un verbo y un adjetivo, suelen ser dos palabras. */
    private fun oneWord(a: String, b: String): Boolean {
        fun modifier(pos: String) = pos in MODIFIERS
        fun noun(pos: String) = pos in NOUNS
        return a != b && ((modifier(a) && (modifier(b) || noun(b))) || (modifier(b) && noun(a)))
    }

    // ───────────────────────────── lo que se escribe en la nota ─────────────────────────────

    /** Lo que dice una nota ([fields]) que significa su palabra: su significado y los que se le sumaron. */
    fun meaningsOf(fields: Map<String, String>): List<CardMeaning> {
        val own = CardMeaning(text(fields["Meaning"]), text(fields["MeaningEs"]))
        val added = fields["Examples"].orEmpty().split(BLOCK).drop(1).map { CardMeaning(part(it, MEANING), part(it, MEANING_ES)) }
        return (listOf(own) + added).filter { !it.isBlank }
    }

    /**
     * El campo `Examples` de la nota [fields] con el significado de [card] al final, su oración y el sonido de esa oración
     * ([sound], `[sound:…]` o vacío). Null si la nota ya dice ese significado.
     */
    fun withMeaning(fields: Map<String, String>, card: WordCard, sound: String): String? {
        val meaning = CardMeaning(card.meaningEn, card.meaningEs)
        if (meaning.isBlank || meaningsOf(fields).any { it.same(meaning) }) return null
        return fields["Examples"].orEmpty() + block(card, text(fields["Usage"])) + if (card.sentence.isBlank()) "" else sound
    }

    /** Otro significado de la palabra, con su oración. [usage]: el que la tarjeta ya muestra; no se repite. */
    internal fun block(card: WordCard, usage: String): String = buildString {
        append(BLOCK)
        for ((open, meaning) in listOf(MEANING to card.meaningEn, MEANING_ES to card.meaningEs)) {
            if (meaning.isNotBlank()) append(open).append(MaruCards.esc(meaning.trim())).append("</div>")
        }
        val use = card.usage.trim()
        if (use.isNotEmpty() && use != usage) append("<div class=\"usage ko\">").append(MaruCards.esc(use)).append("</div>")
        if (card.sentence.isNotBlank()) {
            append(MaruCards.highlight(card.sentence.trim(), card.surface.trim()))
            val lines = card.translation.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isNotEmpty()) append("<br><span class=\"tr\">").append(lines.joinToString("<br>", transform = MaruCards::esc)).append("</span>")
        }
        append("</div>")
    }

    /**
     * El campo `WordAudio` de la nota [fields] con su oración por delante, para distinguirla de otra palabra que se escribe
     * igual. Sin la letra pequeña que Maru pone debajo (de qué está hecho un compuesto): delataría el significado. Null si
     * no tiene oración o ya la muestra.
     */
    fun withFront(fields: Map<String, String>): String? {
        val sound = fields["WordAudio"].orEmpty()
        val line = fields["Sentence"].orEmpty().substringBefore("<br><small>").trim()
        return if (FRONT in sound || text(line).isEmpty()) null else "$FRONT$line</div>$sound"
    }

    /** Los campos [fields] de una tarjeta nueva que muestra su oración por delante. */
    fun apart(fields: Map<String, String>): Map<String, String> = withFront(fields)?.let { fields + ("WordAudio" to it) } ?: fields

    // ───────────────────────────── qué se dice al terminar ─────────────────────────────

    /** [added] en false: la tarjeta ya decía ese significado. [note]: lo que pasó con el sonido. */
    fun meaningResult(card: WordCard, added: Boolean, note: String?): AnkiSendResult = AnkiSendResult(
        sent = added,
        alreadyExists = !added,
        message = if (added) listOfNotNull("Listo: «${meant(card)}» en tu tarjeta de ${card.word.trim()}.", note).joinToString(" ")
        else "Tu tarjeta de ${card.word.trim()} ya dice «${meant(card)}».",
    )

    /** [note]: lo que pasó con el sonido o con la otra tarjeta. */
    fun apartResult(card: WordCard, deck: String, note: String?): AnkiSendResult = AnkiSendResult(
        sent = true,
        deck = AnkiDecks.shortSubdeck(deck),
        message = listOfNotNull("Listo: ${card.word.trim()} «${meant(card)}» tiene su propia tarjeta. Las dos muestran su oración por delante.", note)
            .joinToString(" "),
    )

    fun goneMessage(card: WordCard): String =
        "Anki ya no tiene esa tarjeta de ${card.word.trim()}: no cambié nada. Vuelve a abrir esta pantalla para ver lo que hay."

    private fun meant(card: WordCard): String = card.meaningEs.ifBlank { card.meaningEn }.trim()

    private fun part(block: String, open: String): String =
        if (open in block) text(block.substringAfter(open).substringBefore("</div>", missingDelimiterValue = "")) else ""

    private fun text(field: String?): String = MaruCards.plain(field.orEmpty()).trim()

    private val MODIFIERS = setOf("부사", "관형사", "감탄사")
    private val NOUNS = setOf("명사", "대명사", "수사")
}
