package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.anki.AnkiImportWord
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.BothMeanings
import com.jorge.koreandiary.dictionary.DictionaryExplain
import com.jorge.koreandiary.dictionary.WordSense
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Las palabras que traes de Anki entran con el español y el inglés (D-28). */
class BothMeaningsTest {

    private val dictionary = KiwiFixtures.dictionary

    private fun spanish(form: String, english: String) = WordSense.inSpanish(dictionary, form, english)

    @Test
    fun losDosIdiomasVanEnUnSoloTextoYSeSeparanIgual() {
        assertEquals("ropa, prenda [clothes]", BothMeanings.join("ropa, prenda", "clothes"))
        assertEquals("sí", BothMeanings.join(" sí ", " "))
        assertEquals("my", BothMeanings.join(null, "my"))
        assertNull(BothMeanings.join("", null))
        assertEquals("Iguales no se repiten", "radio", BothMeanings.join("radio", "Radio"))
        assertEquals("cita [appointment; promise]", BothMeanings.join("cita", "appointment;promise"))
        assertEquals("por qué [why of all the (things)]", BothMeanings.join("por qué", "why of all the [things]"))

        val both = BothMeanings.join("tamaño (de ropa)", "size (of clothes)")
        assertEquals("tamaño (de ropa)", BothMeanings.spanish(both))
        assertEquals("size (of clothes)", BothMeanings.english(both))
        // Lo que ya tenías guardado, en un solo idioma, queda como está.
        for (one in listOf("escuela", "younger sibling", "ver (algo)", "")) {
            assertEquals(one, BothMeanings.spanish(one))
            assertEquals("", BothMeanings.english(one))
        }
        assertNull(BothMeanings.spanish(null))
    }

    /** Con la primera entrada del diccionario, 네 «yes» entraba como «tú». */
    @Test
    fun elEspanolEsElDelSignificadoQueDiceLaTarjeta() {
        fun starts(form: String, english: String, expected: String) {
            val es = spanish(form, english)
            assertTrue("$form «$english» → $es", es.orEmpty().startsWith(expected))
        }
        starts("네", "yes", "sí")
        starts("배", "pear", "pera")
        starts("배", "ship, boat", "barco")
        starts("머리", "head; hair", "cabeza")
        assertTrue("Dos significados, los dos", spanish("머리", "head; hair")!!.contains("; "))
        starts("전화", "telephone, phone call", "teléfono")
    }

    @Test
    fun siNoSeSabeCualEsQuedaSoloElIngles() {
        assertNull("제: «mi» no está entre sus significados en inglés", spanish("제", "my"))
        assertNull(spanish("헬레틱", "heretic"))
        // Con un solo significado no hace falta que el inglés coincida.
        assertEquals("fecha de entrega", spanish("납기일", "pay day, date for payment"))
    }

    @Test
    fun noRepiteElMismoEspanolNiLoEscribeConNuestrasLetras() {
        val siblings = spanish("동생", "younger sibling")
        assertNotNull(siblings)
        assertTrue(siblings!!, !siblings.contains("dongsaeng"))
        for ((form, english) in listOf("시간" to "time; hours", "동생" to "younger sibling", "일" to "work; day")) {
            val parts = spanish(form, english).orEmpty().split("; ")
            assertEquals("$form: $parts", parts.distinct(), parts)
        }
    }

    @Test
    fun loQueTraesDeAnkiEntraConLosDosIdiomasYLoGuardadoNoCambia() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val study = StudyRepository(db, StandardCatalog { emptyList() }, dictionary)
            fun word(form: String, es: String?, en: String?) = AnkiImportWord(form, "otro", es, "desconocido", "Evita", AnkiStage.MATURE, en)
            study.addManualWord("집", "sustantivo", "mi casa", null)
            study.importFromAnki(
                listOf(
                    word("네", null, "yes"),
                    word("의도", "intención", "intention"),
                    word("제", null, "my"),
                    word("장점", "ventaja", null),
                    word("집", "casa", "house"),
                ),
            )
            suspend fun meaning(form: String) = db.studyDao().findWord(form)!!.meaning
            assertTrue(meaning("네"), meaning("네")!!.startsWith("sí") && meaning("네")!!.endsWith(" [yes]"))
            assertEquals("El de tu tarjeta manda", "intención [intention]", meaning("의도"))
            assertEquals("my", meaning("제"))
            assertEquals("ventaja", meaning("장점"))
            assertEquals("mi casa", meaning("집"))
        } finally {
            db.close()
        }
    }

    /** El inglés no puede confundir a quien compara con el diccionario, y va en su campo de la tarjeta. */
    @Test
    fun laTarjetaYLaExplicacionUsanCadaIdiomaDondeVa() {
        fun card(meaning: String?) = WorkbookCards.studyWordCard(
            "학교", "sustantivo", meaning, "1급", "학교에 가요.", dictionary, StandardCatalog { emptyList() }, null, "2026-12",
        )
        val both = card("escuela [school]")
        assertEquals("escuela", both.meaningEs)
        assertEquals("school", both.meaningEn)
        assertEquals("Con uno solo, igual que antes", both.copy(meaningEn = ""), card("escuela"))

        for ((form, es, en) in listOf(Triple("배", "barco, buque", "ship"), Triple("머리", "cabello", "hair"))) {
            val alone = DictionaryExplain.wordChoice(dictionary, form, es)!!
            val withEnglish = DictionaryExplain.wordChoice(dictionary, form, "$es [$en]")!!
            assertEquals(form, alone.senses[alone.main], withEnglish.senses[withEnglish.main])
        }
    }
}
