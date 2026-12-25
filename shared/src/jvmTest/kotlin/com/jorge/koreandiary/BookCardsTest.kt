package com.jorge.koreandiary

import com.jorge.koreandiary.ai.ReviewStatus
import com.jorge.koreandiary.ai.UsedItemDto
import com.jorge.koreandiary.ai.WorkbookHints
import com.jorge.koreandiary.ai.WorkbookReview
import com.jorge.koreandiary.ai.WorkbookReviewItem
import com.jorge.koreandiary.ai.WorkbookVocabExtra
import com.jorge.koreandiary.anki.BookCards
import com.jorge.koreandiary.anki.CardMeaning
import com.jorge.koreandiary.anki.SavedPage
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WordEdit
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.dictionary.WordSense
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Una palabra de Estudio que vino de tu libro va a Anki con la oración de la página (D-25). */
class BookCardsTest {
    private val dictionary = KiwiFixtures.dictionary

    private fun page(
        form: String, kind: String, said: String, english: String?, sentence: String, translation: String = "", unit: Int? = 5,
        edit: WordEdit? = null,
    ) = SavedPage(
        WorkbookHints(
            emptyList(), listOf(UsedItemDto(null, form, kind, true, said)), unit = unit,
            vocabExtras = mapOf(form to WorkbookVocabExtra(english, sentence, translation)),
        ),
        wordEdits = edit?.let { mapOf("w:$form" to it) }.orEmpty(),
    )

    private fun card(form: String, kind: String, listed: String?, vararg pages: SavedPage, level: String = "2급"): WordCard? =
        BookCards.card(form, kind, listed, level, pages.asSequence(), "4A", dictionary, null, null, "2026-12")

    private val rules = page("지키다", "verbo", "cumplir, respetar", "to follow", "교통 규칙을 지켜야 해요.", "You must follow the traffic rules.")
    private val country = page("지키다", "verbo", "proteger", "to protect", "군인은 나라를 지켜요.", "Soldiers protect the country.", unit = 6)

    @Test
    fun llevaLaOracionLaTraduccionYElInglesDeLaPaginaConElSignificadoDeTuLista() {
        val sent = card("지키다", "verbo", "respetar, cumplir, observar", rules)!!
        assertEquals("respetar, cumplir, observar", sent.meaningEs)
        assertEquals("to follow", sent.meaningEn)
        assertEquals("교통 규칙을 지켜야 해요.", sent.sentence)
        assertEquals("지켜야", sent.surface)
        assertEquals("You must follow the traffic rules.", sent.translation)
        assertEquals("Workbook 4A · unidad 5", sent.source)
        assertEquals("2급", sent.level)
        assertTrue(WorkbookCards.STUDY_TAG in sent.tags)
        assertFalse(WorkbookCards.WORKBOOK_TAG in sent.tags)
        assertEquals("Lleva la oración de tu libro.", BookCards.note(sent, "respetar, cumplir, observar"))
    }

    @Test
    fun deVariasPaginasVaLaQueDiceLoDeTuLista() {
        // La más nueva es de otro significado: esa oración no va con «cumplir».
        assertEquals("교통 규칙을 지켜야 해요.", card("지키다", "verbo", "cumplir", country, rules)!!.sentence)
        assertEquals("군인은 나라를 지켜요.", card("지키다", "verbo", "proteger, defender", country, rules)!!.sentence)
        // Lo escribiste tú y ninguna página dice eso: la tarjeta de siempre.
        assertNull(card("지키다", "verbo", "mantener la palabra", country, rules))
        assertNull(card("지키다", "verbo", "cumplir"))
    }

    @Test
    fun siLaAppPusoElMasComunMandaLoQueSignificaEnLaPagina() {
        val usual = WordSense.studyMeaning(WordSense.of(dictionary, "눈", "sustantivo")!!.sense)!!
        assertTrue(WordSense.filledByDefault(dictionary, "눈", "sustantivo", usual))
        val snow = page("눈", "sustantivo", "nieve", "snow", "눈이 많이 왔어요.")
        val sent = card("눈", "sustantivo", usual, snow)!!
        assertEquals("nieve", sent.meaningEs)
        assertEquals("눈이 많이 왔어요.", sent.sentence)
        assertEquals("Lleva la oración de tu libro, donde significa «nieve».", BookCards.note(sent, usual))
        assertEquals("nieve", card("눈", "sustantivo", null, snow)!!.meaningEs)
        // El que da la IA sin que esté en el diccionario se revisa antes de mandarlo: desde Estudio no se puede.
        assertNull(card("눈", "sustantivo", usual, page("눈", "sustantivo", "pestaña", "eyelash", "눈이 길어요.")))
    }

    @Test
    fun loQueCorregisteEnLaPaginaVaEnLaTarjeta() {
        val fixed = page(
            "지키다", "verbo", "cumplir, respetar", "to follow", "약속을 지켜요.", "I keep promises.",
            edit = WordEdit("to keep", "약속을 꼭 지켜요.", "I always keep promises.", "mantener"),
        )
        val sent = card("지키다", "verbo", "respetar, cumplir", fixed)!!
        assertEquals("mantener", sent.meaningEs)
        assertEquals("to keep", sent.meaningEn)
        assertEquals("약속을 꼭 지켜요.", sent.sentence)
        assertEquals("Lo que ves en tu lista, si dice lo mismo", "mantener, conservar", card("지키다", "verbo", "mantener, conservar", fixed)!!.meaningEs)
    }

    @Test
    fun tambienLaQueAgregasteOUsasteAlResolver() {
        val answer = WorkbookReviewItem(
            number = "1", written = "저는 책임감이 강해요", status = ReviewStatus.OK, corrected = null, natural = null, explanation = "",
            translation = "I have a strong sense of responsibility.",
        )
        val used = SavedPage(
            WorkbookHints(emptyList(), emptyList()),
            WorkbookReview(listOf(answer), listOf(UsedItemDto("w9", "강하다", "adjetivo", true, "fuerte"))),
        )
        val sent = card("강하다", "adjetivo", "fuerte", used)!!
        assertEquals("저는 책임감이 강해요", sent.sentence)
        assertEquals("I have a strong sense of responsibility.", sent.translation)
        assertEquals("Workbook 4A", sent.source)
        val byHand = used.copy(review = WorkbookReview(listOf(answer), emptyList()), manual = mapOf("강하다" to CardMeaning("strong", "fuerte")))
        assertEquals("strong", card("강하다", "adjetivo", "fuerte", byHand)!!.meaningEn)
        assertNull("no está en la página", card("강하다", "adjetivo", "fuerte", rules))
        // Sin una oración que la use, la de siempre (D-14).
        assertNull(card("강하다", "adjetivo", "fuerte", page("강하다", "adjetivo", "fuerte", "strong", "오늘 학교에 가요.")))
    }
}
