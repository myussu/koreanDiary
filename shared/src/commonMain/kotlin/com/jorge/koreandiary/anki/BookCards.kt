package com.jorge.koreandiary.anki

import com.jorge.koreandiary.ai.WorkbookHints
import com.jorge.koreandiary.ai.WorkbookReview
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.BothMeanings
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.dictionary.SentenceAnalyzer
import com.jorge.koreandiary.dictionary.WordSense

/**
 * Una página guardada del Workbook, para buscar en ella una palabra de Estudio ([BookCards]). [manual]: las que agregaste
 * a mano, por su forma, con lo que dijo la IA que significan.
 */
data class SavedPage(
    val hints: WorkbookHints,
    val review: WorkbookReview? = null,
    val edits: Map<String, SentenceEdit> = emptyMap(),
    val wordEdits: Map<String, WordEdit> = emptyMap(),
    val manual: Map<String, CardMeaning> = emptyMap(),
)

/**
 * Las palabras de Estudio que vinieron de tu libro (D-25): su tarjeta lleva la oración de la página, con su traducción y
 * el inglés, como si la mandaras desde el Workbook. Antes iba con una oración de tu diario o sin ninguna, y sin inglés.
 * No se pide nada a la IA: todo está guardado en la página.
 */
object BookCards {

    /**
     * La tarjeta de [form] con la oración de la página más nueva donde significa lo que dice tu lista ([meaning]); [pages]
     * va de la más nueva a la más antigua. Null si en ninguna es así: va la de siempre ([WorkbookCards.studyWordCard]).
     * Una oración nunca va con el significado de otra: si el de tu lista lo puso la app sin saber cuál era
     * ([WordSense.filledByDefault]), va el de la página. Llamar fuera del hilo principal: lee el diccionario.
     */
    fun card(
        form: String,
        kind: String,
        meaning: String?,
        level: String,
        pages: Sequence<SavedPage>,
        bookLevel: String,
        dictionary: KoreanDictionary?,
        catalog: StandardCatalog?,
        analyzer: SentenceAnalyzer?,
        month: String,
    ): WordCard? {
        val word = form.trim()
        val listed = BothMeanings.spanish(meaning)?.trim().orEmpty()

        fun wordIn(page: SavedPage, wordEdits: Map<String, WordEdit> = page.wordEdits): WordProposal? {
            val source = WorkbookCards.source(bookLevel, page.hints.unit)
            page.hints.vocab.firstOrNull { it.form.trim() == word }?.let { printed ->
                val only = page.hints.copy(vocab = listOf(printed))
                return WorkbookCards.words(only, dictionary, catalog, analyzer, source, month, page.edits, wordEdits).singleOrNull()
            }
            // La agregaste tú, o la usaste al resolver.
            val said = page.manual[word]
                ?: page.review?.used?.firstOrNull { !it.isGrammar && it.form.trim() == word }?.let { CardMeaning(es = it.meaning.orEmpty()) }
                ?: return null
            return WorkbookCards.manualWord(
                word, said.en, page.hints, page.review, dictionary, catalog, analyzer, source, month, page.edits, wordEdits, said.es,
            )
        }

        fun WordProposal.saysListed() = CardMeaning(es = "${card.meaningEs}, ${hint.synonyms}").same(CardMeaning(es = listed))

        val guessed = listed.isEmpty() || dictionary != null && WordSense.filledByDefault(dictionary, word, kind, listed)
        var newest: WordCard? = null
        for (page in pages) {
            val here = wordIn(page)?.takeIf { it.card.sentence.isNotEmpty() } ?: continue
            if (here.saysListed()) return forStudy(here.card.copy(meaningEs = listed), level)
            // Corregiste el significado en la página, y tu lista se quedó con el que la IA dio ahí.
            val edit = page.wordEdits[WorkbookCards.key(here.card)]
            if (!edit?.spanish.isNullOrBlank() && wordIn(page, emptyMap())?.saysListed() == true) return forStudy(here.card, level)
            if (guessed && !here.meaningByAi && newest == null) newest = here.card
        }
        return newest?.let { forStudy(it, level) }
    }

    /** La misma tarjeta, con el nivel de tu lista y marcada como mandada desde Estudio. */
    private fun forStudy(card: WordCard, level: String): WordCard = card.copy(
        level = level.takeUnless { it.isBlank() || it == "desconocido" } ?: card.level,
        tags = card.tags.map { if (it == WorkbookCards.WORKBOOK_TAG) WorkbookCards.STUDY_TAG else it },
    )

    /** Para el mensaje de después de mandar [card]: que lleva tu libro, y qué significa ahí si tu lista ([meaning]) dice otra cosa. */
    fun note(card: WordCard, meaning: String?): String =
        if (CardMeaning(es = card.meaningEs).same(CardMeaning(es = meaning.orEmpty()))) "Lleva la oración de tu libro."
        else "Lleva la oración de tu libro, donde significa «${card.meaningEs}»."
}
