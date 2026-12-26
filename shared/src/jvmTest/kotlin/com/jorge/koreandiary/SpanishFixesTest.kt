package com.jorge.koreandiary

import com.jorge.koreandiary.anki.AnkiNote
import com.jorge.koreandiary.anki.CardMeaning
import com.jorge.koreandiary.anki.CardMeanings
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.dictionary.DictSense
import com.jorge.koreandiary.dictionary.DictionaryExplain
import com.jorge.koreandiary.dictionary.DictionaryExtrasOf
import com.jorge.koreandiary.dictionary.DictionaryLookup
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.dictionary.PeruSpanish
import com.jorge.koreandiary.dictionary.SpanishFixes
import com.jorge.koreandiary.dictionary.VerbUsage
import com.jorge.koreandiary.dictionary.WordSense
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** El español del diccionario que corrigió Jorge (D-31), con el diccionario de verdad. */
class SpanishFixesTest {

    private val dictionary = KiwiFixtures.dictionary

    private class Row(val id: Int, val form: String, val sense: Int, val first: String, val old: String, val new: String)

    private val rows = file(SpanishFixes.FILE).filter { !it.startsWith("#") }.map { line ->
        val p = line.split('\t')
        assertEquals(line, 8, p.size)
        Row(p[0].toInt(), p[1], p[4].toInt(), p[5], p[6], p[7])
    }

    private fun file(name: String): List<String> =
        listOf("../app/src/main/assets/dictionary", "app/src/main/assets/dictionary").map { File(it, name) }.first { it.isFile }.readLines()

    private fun sense(row: Row): DictSense = dictionary.detail(row.id)!!.senses[row.sense - 1]

    private fun usual(form: String, type: String? = null) = WordSense.of(dictionary, form, type)?.gloss

    @Test
    fun cadaCorreccionEsDeUnSignificadoQueElDiccionarioTiene() {
        assertEquals(394, rows.size)
        assertEquals("Una fila por significado", rows.size, rows.distinctBy { it.id to it.sense }.size)
        for (r in rows) {
            assertEquals(r.form, dictionary.entry(r.id)!!.form)
            val s = sense(r)
            if (r.new.isEmpty()) assertNull(r.form, s.before)
            else {
                assertEquals(r.form, r.new, s.lemma)
                assertEquals(r.form, r.old, s.before!!.lemma.orEmpty().replace(Regex("[\\s\\u00A0]+"), " ").trim())
            }
            if (r.first.isNotEmpty()) assertSame(r.form, s, dictionary.detail(r.id)!!.usual)
        }
        assertEquals(334, rows.count { it.new.isNotEmpty() })
        assertEquals(48, rows.count { it.first.isNotEmpty() })
    }

    /** La app lo adapta al español de Perú y a veces lo corta en la primera coma: tiene que quedar entero y con sentido. */
    @Test
    fun elTextoNuevoSaleComoSeEscribio() {
        for (r in rows.filter { it.new.isNotEmpty() }) {
            assertEquals(r.form, r.new, PeruSpanish.adaptLemma(r.new))
            assertEquals(r.form, r.new, WordSense.studyMeaning(sense(r)))
            val short = DictionaryExtrasOf.shortGloss(r.new)
            assertEquals("${r.form}: $short", short.count { it == '(' }, short.count { it == ')' })
        }
        assertEquals("mes (en la fecha: 팔월 = agosto)", WordSense.gloss(sense(rows.single { it.form == "월" && it.new.isNotEmpty() })))
    }

    @Test
    fun saleElSignificadoMasUsado() {
        assertEquals("encontrarse con alguien", usual("만나다"))
        assertEquals("tener hambre", usual("배고프다"))
        assertEquals("sillao", usual("간장"))
        assertEquals("tardar (tiempo)", usual("걸리다"))
        assertEquals("subir a (un vehículo)", usual("타다", "verbo"))
        assertEquals("señor", usual("아저씨"))
        assertEquals("encontrarse con alguien, verse", DictionaryLookup.lookup(dictionary, "만났어요")!!.entries.first().senses.first().lemma)
        assertEquals("encontrarse con alguien, verse", DictionaryExplain.explain(dictionary, "만나다", false)!!.meaning)
        assertEquals("subir a (un vehículo), tomar, montar", DictionaryLookup.lookup(dictionary, "타요")!!.entries.first().senses.first().lemma)
        // 새 y 이 son sobre todo «pájaro» y «diente» cuando son sustantivos: solo cambian si se sabe que no lo son.
        assertEquals("pájaro" to "nuevo", usual("새", "sustantivo") to usual("새", "otro"))
        assertEquals("diente" to "este", usual("이") to usual("이", "otro"))
    }

    /** El inglés va por el orden del diccionario: los significados se marcan, no se mueven. */
    @Test
    fun elInglesSigueSiendoElDeSuSignificado() {
        assertEquals("felicidad, placer, satisfacción", WordSense.inSpanish(dictionary, "행복", "happiness"))
        assertEquals("ladrón", WordSense.inSpanish(dictionary, "도둑", "thief"))
        assertEquals("go back", dictionary.englishGloss("돌아가다"))
        assertEquals("smoke", dictionary.englishGloss("피우다"))
        assertEquals("freeze", dictionary.englishGloss("얼다"))
        assertTrue(VerbUsage.analyze(dictionary, "끓이다")!!.cardText.contains("(hervir · boil)"))
    }

    @Test
    fun laOracionYLaIaEligenOtroSignificadoComoAntes() {
        fun there(form: String, said: String, sentence: String) = WordSense.of(dictionary, form, "verbo", said, sentence, null, inSentence = true)!!
        assertEquals("arder", there("타다", "arder, quemarse", "나무가 타요.").gloss)
        // Dicho como lo decía el diccionario: el mismo significado, con el texto nuevo.
        val tomar = there("들다", "tomar", "가방을 들어요.")
        assertEquals("llevar en la mano", tomar.gloss)
        assertFalse(tomar.byAi)
    }

    /** Lo que ya tienes en Anki o en Estudio lleva el español de antes: no se ofrece otra vez ni cambia solo (D-20, D-24). */
    @Test
    fun loQueYaTienesConElEspanolDeAntesSeReconoce() {
        for (r in rows.filter { it.new.isNotEmpty() }) {
            val entry = dictionary.entry(r.id)!!
            val s = sense(r)
            val choice = WordSense.Choice(entry, s, WordSense.gloss(s), decided = true)
            val card = WordCard(word = r.form, meaningEs = choice.gloss!!)
            for (said in listOf(r.old, r.new).filter { it.isNotEmpty() }) {
                val note = AnkiNote(1, r.form, listOf(CardMeaning(es = DictionaryExtrasOf.shortGloss(said))))
                assertNull("${r.form} «$said»", CardMeanings.caseOf(dictionary, card, WorkbookCards.hintOf(choice, null), listOf(note)))
            }
        }
        assertTrue(WordSense.filledByDefault(dictionary, "만나다", "verbo", "confluirse"))
        assertTrue(WordSense.filledByDefault(dictionary, "만나다", "verbo", "encontrarse con alguien, verse"))
        assertTrue(WordSense.filledByDefault(dictionary, "타다", "verbo", "arder, incendiar"))
        assertTrue(WordSense.filledByDefault(dictionary, "배고프다", "adjetivo", "hambriento, famélico"))
        assertFalse(WordSense.filledByDefault(dictionary, "만나다", "verbo", "conocer a mi suegra"))
        val saved = WorkbookCards.studyWordCard("배고프다", "adjetivo", "hambriento, famélico", "1급", null, dictionary, null, null, "2026-12")
        assertEquals("hambriento, famélico", saved.meaningEs)
    }

    /** Las palabras relacionadas llevan copiada la traducción corta de cada una. */
    @Test
    fun laTraduccionCopiadaEnOtraPalabraTambienCambia() {
        fun gloss(d: KoreanDictionary, form: String, of: String) =
            d.entries(of).flatMap { d.detail(it)!!.senses }.flatMap { it.relations }.first { it.form == form }.gloss
        assertEquals("sutgarak, cuchara" to "cuchara", gloss(dictionaryAsIs, "숟가락", of = "숟갈") to gloss(dictionary, "숟가락", of = "숟갈"))
        assertEquals("la que no está en la lista queda igual", gloss(dictionaryAsIs, "퇴근", of = "출근"), gloss(dictionary, "퇴근", of = "출근"))
        fun samchon(d: KoreanDictionary) = d.hanja("寸")!!.words.first { it.form == "삼촌" }.gloss
        assertEquals("samchon, tío, tío paterno, tío materno" to "tío", samchon(dictionaryAsIs) to samchon(dictionary))
    }

    private val dictionaryAsIs by lazy { KoreanDictionary { name -> if (name == SpanishFixes.FILE) error("no está") else file(name) } }

    @Test
    fun sinElArchivoElDiccionarioSaleComoViene() {
        val choice = WordSense.of(dictionaryAsIs, "만나다")!!
        assertEquals("confluirse", choice.gloss)
        assertNull(choice.sense!!.before)
        assertEquals(1, dictionaryAsIs.entries("타다").first().homonym)
        assertEquals("spin", dictionaryAsIs.englishGloss("돌아가다"))
    }

    /** Si el diccionario se arma de nuevo y un significado ya dice otra cosa, la corrección no era para ese. */
    @Test
    fun unaCorreccionDeOtroTextoNoSeAplica() {
        val fixes = SpanishFixes(listOf("7\t말\t0\t명사\t2\t1\tviejo\tnuevo", "# nota", "", "mal"))
        fun s(text: String?) = DictSense(text, null, emptyList(), emptyList(), emptyList())
        val same = listOf(s("uno"), s("viejo "))
        assertEquals(listOf("uno", "nuevo"), fixes.apply(7, same).map { it.lemma })
        assertEquals("viejo ", fixes.apply(7, same)[1].before!!.lemma)
        assertEquals(1, fixes.first(7, same))
        for (other in listOf(listOf(s("viejo"), s("uno")), listOf(s("viejo")), listOf(s("uno"), s(null)))) {
            assertSame(other, fixes.apply(7, other))
            assertEquals(0, fixes.first(7, other))
        }
        assertSame(same, fixes.apply(8, same))
    }
}
