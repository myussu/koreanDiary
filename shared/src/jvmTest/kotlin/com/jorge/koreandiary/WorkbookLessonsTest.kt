package com.jorge.koreandiary

import com.jorge.koreandiary.ai.FixedResponses
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.workbook.LessonContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pedidos de Jorge del 2026-11-30 para el workbook: elegir varias gramáticas de la lección (su página enseña
 * -다는 것이다 y -다는 점이다 a la vez) y agregar a mano una palabra que la página no trajo (강하다).
 */
class WorkbookLessonsTest {

    @Test
    fun severalLessonGrammarsGoToThePrompt() {
        val one = Prompts.workbookHints("4A", 4, listOf("-다는 것이다"), LessonContext.Studied())
        assertTrue(one.contains("GRAMÁTICA DE LA LECCIÓN (la eligió el estudiante): -다는 것이다"))
        val two = Prompts.workbookHints("4A", 4, listOf("N은/는 A-다는 것이다", "N은/는 A-다는 점이다"), LessonContext.Studied())
        assertTrue(two.contains("GRAMÁTICAS DE LA LECCIÓN (las eligió el estudiante): N은/는 A-다는 것이다 · N은/는 A-다는 점이다."))
        assertTrue(Prompts.workbookHints("4A", 4, emptyList(), LessonContext.Studied()).contains("no se indicó"))
        // El vocabulario ya no es solo sustantivos: entran los verbos y adjetivos de los recuadros.
        assertTrue(two.contains("verbos y adjetivos"))
        // Las respuestas fijas marcan las dos como de la lección.
        val fixed = WorkbookParser.parseHints(FixedResponses.answer(two))
        assertEquals(listOf("N은/는 A-다는 것이다", "N은/는 A-다는 점이다"), fixed.grammar.filter { it.focus }.map { it.form })
    }

    @Test
    fun theChosenGrammarsAreNotOfferedAsPrevious() {
        val pool = listOf(
            GrammarPoint(id = 1, unit = null, level = "4A", pattern = "-다는 것이다", variants = "", appliesTo = "AV", meaning = "x", source = "import"),
            GrammarPoint(id = 2, unit = null, level = "4A", pattern = "-다는 점이다", variants = "", appliesTo = "AV", meaning = "x", source = "import"),
            GrammarPoint(id = 3, unit = null, level = "4A", pattern = "-느라고", variants = "", appliesTo = "AV", meaning = "x", source = "import"),
        )
        assertEquals(listOf("-느라고"), LessonContext.previousGrammar(pool, emptyMap(), listOf("-다는 것이다", "-다는 점이다")).pending)
    }

    @Test
    fun theChoiceIsSavedOnePerLine() {
        val saved = LessonContext.joinChoice(listOf("-다는 것이다", " -다는 점이다 ", "-다는 것이다"))
        assertEquals("-다는 것이다\n-다는 점이다", saved)
        assertEquals(listOf("-다는 것이다", "-다는 점이다"), LessonContext.parseChoice(saved))
        // Lo guardado antes (una sola) se lee igual.
        assertEquals(listOf("-느라고"), LessonContext.parseChoice("-느라고"))
        assertTrue(LessonContext.parseChoice("").isEmpty())
    }

    private val page = WorkbookParser.parseHints(
        """{"ejercicios": [{"n": "1", "e": "x", "p": [],
             "r": "① 제 친구의 장점은 부지런하다는 점입니다. ② 제 친구의 장점은 책임감이 강하다는 점입니다.",
             "rt": "① One advantage of my friend is that they are diligent. ② One advantage of my friend is that they are very responsible."}],
            "vocab": [{"f": "장점", "t": "n", "s": "ventaja"}]}"""
    )

    @Test
    fun aWordAddedByHandTakesThePageSentenceThatUsesIt() {
        val w = WorkbookCards.manualWord("강하다", "strong", page, review = null, KiwiFixtures.dictionary, catalog = null, analyzer = null, source = "Workbook", month = "2026-11")!!
        val card = w.card
        assertEquals("강하다", card.word)
        assertEquals("strong", card.meaningEn)
        assertEquals("adjective", card.pos)
        assertTrue("Del diccionario: ${card.meaningEs}", card.meaningEs.isNotBlank())
        assertEquals("제 친구의 장점은 책임감이 강하다는 점입니다.", card.sentence)
        assertEquals("One advantage of my friend is that they are very responsible.", card.translation)
        assertEquals("강하다는", card.surface)
        assertTrue(w.preselected)
        assertEquals(listOf("diario", "diario::workbook", "pos::adjective", "added::2026-11"), card.tags)
    }

    @Test
    fun aConjugatedWordGoesInByItsDictionaryForm() {
        val w = WorkbookCards.manualWord("강한", "", page, review = null, KiwiFixtures.dictionary, catalog = null, analyzer = null, source = "Workbook", month = "2026-11")!!
        assertEquals("강하다", w.card.word)
        // Una palabra que no está en ninguna oración de la página va sin oración.
        val alone = WorkbookCards.manualWord("학교", "school", page, review = null, KiwiFixtures.dictionary, catalog = null, analyzer = null, source = "Workbook", month = "2026-11")!!
        assertEquals("", alone.card.sentence)
        assertEquals("", alone.card.translation)
        assertEquals(null, WorkbookCards.manualWord("  ", "", page, null, null, null, null, "Workbook", "2026-11"))
    }

    @Test
    fun thePageAsksWhatEachWordMeansInItsSentence() {
        for (prompt in listOf(Prompts.workbookHints("4A", 4, emptyList(), LessonContext.Studied()), Prompts.workbookDirectReview("4A", 4))) {
            assertTrue(prompt.contains(Prompts.MEANING_THERE))
            // La oración va antes que el significado: así lo piensa con ella.
            val example = prompt.substringAfter("\"vocab\": [{\"f\"")
            assertTrue(example.indexOf("\"o\":") in 0 until example.indexOf("\"s\":"))
        }
    }

    @Test
    fun theMeaningOfAWordAddedByHand() {
        val prompt = Prompts.wordMeaning("강하다", "제 친구의 장점은 책임감이 강하다는 점입니다.")
        assertTrue(prompt.contains("«강하다»"))
        assertTrue(prompt.contains("책임감이 강하다는"))
        assertEquals("test meaning" to "", WorkbookParser.wordMeaning(FixedResponses.answer(prompt)))
        assertEquals("strong" to "", WorkbookParser.wordMeaning("```json\n{\"en\": \" strong \"}\n```"))
        assertEquals("strong" to "fuerte, firme", WorkbookParser.wordMeaning("{\"es\": \"fuerte, firme\", \"en\": \"strong\"}"))
        assertEquals("" to "", WorkbookParser.wordMeaning("no sé"))
        // Sin oración no hay sentido que elegir: solo el inglés, como antes.
        assertTrue(prompt.contains(Prompts.MEANING_THERE))
        assertFalse(Prompts.wordMeaning("강하다", null).contains("\"es\""))
        assertFalse(prompt.contains(Prompts.SPANISH))
    }
}
