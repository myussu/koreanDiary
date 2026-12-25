package com.jorge.koreandiary

import com.jorge.koreandiary.ai.UsedItemDto
import com.jorge.koreandiary.ai.WorkbookHints
import com.jorge.koreandiary.ai.WorkbookVocabExtra
import com.jorge.koreandiary.anki.AnkiCase
import com.jorge.koreandiary.anki.AnkiNote
import com.jorge.koreandiary.anki.CardMeaning
import com.jorge.koreandiary.anki.CardMeanings
import com.jorge.koreandiary.anki.MeaningHint
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WorkbookCards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Una tarjeta con más de un significado y dos palabras que se escriben igual (D-24), con el diccionario de verdad. */
class CardMeaningsTest {

    private val dictionary = KiwiFixtures.dictionary

    private fun m(en: String, es: String) = CardMeaning(en, es)

    /** Los mismos pares que prueba Maru en `anki_meanings.rs`: los dos programas tienen que decidir igual. */
    @Test
    fun elMismoSignificadoConOtrasPalabrasSeReconocePorElEspanolYSiFaltaPorElIngles() {
        for ((a, b) in listOf(
            m("to keep", "") to m("keep; observe", "respetar"),
            m("", "Proteger") to m("protect; defend", "proteger, defender"),
            m("abide by (a rule)", "") to m("abide by", ""),
            m("shut", "cerrar") to m("close the door", "cerrar"),
        )) {
            assertTrue("$a $b", a.same(b) && b.same(a) && a.akin(b))
        }
        for ((a, b) in listOf(
            m("keep; observe", "respetar") to m("protect; defend", "proteger"),
            m("cup", "vaso") to m("cup", "taza"),
            m("", "a veces") to m("", "veces"),
            m("", "") to m("", ""),
            m("keep", "") to m("", "respetar"),
        )) {
            assertFalse("$a $b", a.same(b) || b.same(a))
        }
        assertTrue(m("belly", "barriga").akin(m("abdomen; belly", "abdomen, vientre")))
        assertFalse(m("belly", "barriga").akin(m("boat; ship", "barco")))
        assertFalse("uno solo en inglés y otro solo en español", m("keep", "").comparable(m("", "respetar")))
    }

    private val protect = WordCard(
        word = "지키다", surface = "지켜요", meaningEn = "protect; defend", meaningEs = "proteger", usage = "N을/를 지키다",
        sentence = "나라를 지켜요.", translation = "I protect <the> country.\nProtejo el país.",
    )

    /** El mismo texto está en las pruebas de Maru (`SHARED` en `anki_meanings.rs`). */
    private val shared = "<div class=\"sense\"><div class=\"meaning\">protect; defend</div><div class=\"meaning es\">proteger</div>" +
        "<div class=\"usage ko\">N을/를 지키다</div>나라를 <b>지켜요</b>.<br><span class=\"tr\">I protect &lt;the&gt; country.<br>Protejo el país.</span></div>"

    @Test
    fun unSignificadoSeSumaALaTarjetaComoLoEscribeMaruYSeVuelveALeer() {
        val fields = mapOf("Word" to "지키다", "Meaning" to "keep &amp; observe", "MeaningEs" to "respetar", "Examples" to "<div>어제도 <b>지켰어요</b>.</div>")
        val examples = CardMeanings.withMeaning(fields, protect, "[sound:a.wav]")
        assertEquals("<div>어제도 <b>지켰어요</b>.</div>$shared[sound:a.wav]", examples)
        val after = fields + ("Examples" to examples!!)
        assertEquals(listOf(m("keep & observe", "respetar"), m("protect; defend", "proteger")), CardMeanings.meaningsOf(after))
        assertNull("ya lo dice", CardMeanings.withMeaning(after, protect.copy(sentence = "문을 지켜요."), ""))
        assertFalse("la tarjeta ya muestra ese uso", CardMeanings.withMeaning(fields + ("Usage" to "N을/를 지키다"), protect, "")!!.contains("usage"))
        assertEquals("sin oración no hay sonido suyo", "<div class=\"sense\"><div class=\"meaning es\">proteger</div></div>",
            CardMeanings.withMeaning(mapOf("MeaningEs" to "respetar"), WordCard("지키다", meaningEs = "proteger"), "[sound:a.wav]"))
        assertEquals(emptyList<CardMeaning>(), CardMeanings.meaningsOf(mapOf("Meaning" to "")))
    }

    @Test
    fun laOracionVaPorDelanteSinLaLetraPequenaQueDelataElSignificado() {
        fun front(sentence: String, sound: String = "[sound:w.wav]") = CardMeanings.withFront(mapOf("Sentence" to sentence, "WordAudio" to sound))
        assertEquals("<div class=\"ctx ko front\"><b>배</b>를 타요.</div>[sound:w.wav]", front("<b>배</b>를 타요."))
        assertEquals("<div class=\"ctx ko front\">외부<b>장치</b>를 켜.</div>", front("외부<b>장치</b>를 켜.<br><small>외부장치 = 외부 (outside) + 장치 (device)</small>", ""))
        assertNull(front(" <br>"))
        assertNull("ya la muestra", front("<b>배</b>를 타요.", "<div class=\"ctx ko front\">배를 타요.</div>[sound:w.wav]"))
    }

    // ───────────────────────────── qué falta en Anki ─────────────────────────────

    private fun case(word: String, en: String, es: String, vararg cards: List<CardMeaning>, hint: MeaningHint = MeaningHint()): Pair<AnkiCase.Kind, Long>? {
        val notes = cards.mapIndexed { i, means -> AnkiNote(i + 1L, word, means) }
        return CardMeanings.caseOf(dictionary, WordCard(word, meaningEn = en, meaningEs = es), hint, notes)?.let { it.kind to it.note.id }
    }

    @Test
    fun otroSignificadoDeLaMismaPalabraVaEnSuTarjeta() {
        assertEquals(AnkiCase.Kind.MEANING to 1L, case("지키다", "protect", "proteger", listOf(m("keep", "respetar, cumplir"))))
        assertNull("ya lo dice", case("지키다", "observe", "respetar", listOf(m("keep", "respetar, cumplir"))))
        assertNull("lo dice uno de los que se sumaron", case("지키다", "", "proteger", listOf(m("keep", "respetar"), m("", "proteger"))))
        assertNull("sin tarjetas", case("지키다", "", "proteger"))
        assertNull("sin nada que comparar", case("지키다", "", "proteger", listOf(m("keep", ""))))
        assertNull("la tarjeta no dice nada", case("지키다", "", "proteger", emptyList()))
        // 진짜 es sustantivo y adverbio: dos entradas del diccionario, una sola palabra.
        assertEquals(AnkiCase.Kind.MEANING, case("진짜", "", "realmente", listOf(m("", "lo verdadero, real")), hint = MeaningHint(2))?.first)
    }

    @Test
    fun otraPalabraQueSeEscribeIgualVaEnLaSuya() {
        val belly = listOf(m("belly", "barriga, vientre"))
        assertEquals(AnkiCase.Kind.WORD to 1L, case("배", "ship", "barco", belly))
        assertEquals("va en la de esa palabra", AnkiCase.Kind.MEANING to 2L, case("배", "", "centro", listOf(m("ship", "barco")), belly))
        // Lo que dijo la IA y no está en el diccionario no dice de cuál es: ante la duda, la que ya tienes.
        assertEquals(AnkiCase.Kind.MEANING to 1L, case("배", "", "el doble", belly))
        assertEquals("ninguna de las dos se sabe", AnkiCase.Kind.MEANING to 1L, case("배", "", "el doble", listOf(m("", "barriga"))))
        assertEquals(AnkiCase.Kind.MEANING to 1L, case("배", "", "vientre", listOf(m("", "barriga"))))
        // 배 «barco» tiene un solo significado: una tarjeta que dice otra cosa no es de esa palabra.
        assertEquals(AnkiCase.Kind.WORD to 1L, case("배", "", "barco", listOf(m("", "barriga"))))
        assertEquals(AnkiCase.Kind.WORD to 1L, case("배", "", "barriga", listOf(m("", "barco"))))
        assertEquals("no hay otra que se escriba así", AnkiCase.Kind.MEANING, case("미용실", "", "salón", listOf(m("", "peluquería")))?.first)
    }

    private fun page(form: String, kind: String, said: String, sentence: String) = WorkbookCards.words(
        WorkbookHints(emptyList(), listOf(UsedItemDto(null, form, kind, true, said)), vocabExtras = mapOf(form to WorkbookVocabExtra("", sentence, ""))),
        dictionary, null, null, "Workbook 4A", "2026-12",
    ).single()

    @Test
    fun unaPalabraDeLaPaginaSeComparaConTodoElSentidoQueSeEligio() {
        val rules = page("지키다", "verbo", "cumplir, obedecer, respetar", "교통 규칙을 지켜야 해요.")
        fun case(es: String) = CardMeanings.caseOf(dictionary, rules.card, rules.hint, listOf(AnkiNote(7, "지키다", listOf(m("", es)))))
        assertEquals("respetar", rules.card.meaningEs)
        assertNull("lo mismo, como lo dijo la IA", case("cumplir"))
        assertEquals(AnkiCase.Kind.MEANING, case("proteger, defender")?.kind)
        val defend = page("지키다", "verbo", "defender", "나라를 지켜요.")
        assertEquals("defender", defend.card.meaningEs)
        assertNull("la otra traducción de ese sentido", CardMeanings.caseOf(dictionary, defend.card, defend.hint, listOf(AnkiNote(7, "지키다", listOf(m("", "proteger"))))))
    }
}
