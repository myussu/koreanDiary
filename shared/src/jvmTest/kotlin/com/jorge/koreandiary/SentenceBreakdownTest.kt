package com.jorge.koreandiary

import com.jorge.koreandiary.dictionary.DictionaryLookup
import com.jorge.koreandiary.dictionary.Morph
import com.jorge.koreandiary.dictionary.SentenceAnalyzer
import com.jorge.koreandiary.dictionary.SentenceBreakdown
import com.jorge.koreandiary.dictionary.SentenceLemmas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Desglosar» una oración sin IA, con lo que Kiwi de verdad devolvió. */
class SentenceBreakdownTest {

    private val dictionary = KiwiFixtures.dictionary
    private val analyzer = KiwiFixtures.analyzer

    @Test
    fun cadaPalabraConSuFormaYSuGramatica() {
        val r = SentenceBreakdown.of(dictionary, "어제 친구를 만났어요.", analyzer)
        assertTrue(r.analyzed)
        assertEquals("어제 친구를 만나써요.", r.sound)
        assertEquals(listOf("어제", "친구", "만나다"), r.words.map { it.lemma })
        val met = r.words.last()
        assertEquals(listOf("-었-" to "pasado", "-어요" to "cortés"), met.grammar.map { it.form to it.label })
        assertEquals(listOf("를" to "objeto"), r.words[1].grammar.map { it.form to it.label })
        assertTrue(met.gloss.orEmpty().isNotBlank())
    }

    @Test
    fun losModismosDeLaOracion() {
        val r = SentenceBreakdown.of(dictionary, "이 옷이 정말 마음에 들어요.", analyzer)
        assertEquals(listOf("마음에 들다"), r.idioms.map { it.form })
        assertEquals(listOf("귀가 얇다"), SentenceBreakdown.of(dictionary, "제 친구는 귀가 얇아요.", analyzer).idioms.map { it.form })
        // Las palabras sueltas no bastan: tienen que estar todas y en orden.
        assertTrue(SentenceBreakdown.idioms(dictionary, listOf("들다", "마음")).isEmpty())
    }

    @Test
    fun sinElAnalizadorSoloLaFormaYComoSuena() {
        val r = SentenceBreakdown.of(dictionary, "친구를 만났어요.", null)
        assertFalse(r.analyzed)
        assertEquals("친구를 만나써요.", r.sound)
        assertEquals(listOf("친구", "만나다"), r.words.map { it.lemma })
        assertTrue(r.words.all { it.grammar.isEmpty() })
    }

    @Test
    fun cadaPalabraConElSignificadoQueTieneAhi() {
        // 수 de «se puede» no es «número», y 타다 con objeto es «subir a», no «arder».
        val can = SentenceBreakdown.of(dictionary, "할 수 있어요.", analyzer).words.first { it.lemma == "수" }
        assertTrue(can.gloss.orEmpty(), can.gloss.orEmpty().contains("posibilidad"))
        for (kiwi in listOf(analyzer, null)) {
            val ride = SentenceBreakdown.of(dictionary, "비행기를 타고 왔어요.", kiwi).words[1]
            assertEquals("타다" to "subir a (un vehículo)", ride.lemma to ride.gloss)
        }
        // Con lo que ya se sabe de la palabra (la página, el chat), ese sentido; sin cambiarle la categoría.
        val known = mapOf("눈" to "nieve", "이" to "diente")
        assertEquals("nieve", SentenceBreakdown.of(dictionary, "눈이 와요.", null, known).words[0].gloss)
        assertEquals("este", SentenceBreakdown.of(dictionary, "이 옷이 정말 마음에 들어요.", analyzer, known).words[0].gloss)
        // Si el diccionario no tiene ese significado, el mismo que en su tarjeta (D-23).
        assertEquals("pastillas, comprimidos", SentenceBreakdown.gloss(dictionary, "정", meaning = "pastillas, comprimidos"))
        assertEquals("afecto", SentenceBreakdown.gloss(dictionary, "정"))
        // Manda lo primero que dijo la IA, también como en su tarjeta.
        assertEquals("té", SentenceBreakdown.of(dictionary, "차가 식기 전에 드세요.", null, mapOf("차" to "té, carro")).words[0].gloss)
    }

    @Test
    fun sinElAnalizadorLasPalabrasMasComunesTampocoSeConfunden() {
        fun words(sentence: String) = SentenceBreakdown.of(dictionary, sentence, null).words.map { it.lemma to it.gloss }
        assertEquals(listOf("나" to "yo", "이" to "este", "옷" to "ropa", "안" to "no", "사다" to "comprar"), words("나는 이 옷을 안 샀어."))
        assertTrue(words("할 수 있어요.")[1].second.orEmpty().contains("posibilidad"))
        assertEquals("número", words("박동 수가 늘었어요.")[1].second)
        assertEquals(listOf("네" to "sí"), words("네."))
        assertEquals("네" to "tú", words("네 가방이야.")[0])
    }

    @Test
    fun kiwiNoConvierteAyerEnUnaInterjeccion() {
        // Kiwi lee «어제 친구를…» como 어 + 저 + 의; la palabra entera está en el diccionario.
        assertEquals("어제", SentenceLemmas.lemmaOfWord(analyzer, dictionary, "어제 친구를 만났어요.", "어제"))
    }

    @Test
    fun desgloseLlamaAnalyzeUnaSolaVezYDegradaSiKiwiSeSuelta() {
        var calls = 0
        val counting = object : SentenceAnalyzer {
            override fun analyze(sentence: String): List<Morph> {
                calls++
                return analyzer.analyze(sentence)
            }
            override fun join(pieces: List<Morph>): String? = analyzer.join(pieces)
        }
        val ok = SentenceBreakdown.of(dictionary, "어제 친구를 만났어요.", counting)
        assertTrue(ok.analyzed)
        assertEquals(1, calls)

        val closedMidway = object : SentenceAnalyzer {
            override fun analyze(sentence: String): List<Morph> = analyzer.analyze(sentence)
            override fun join(pieces: List<Morph>): String? = throw IllegalStateException("Kiwi ya se soltó")
        }
        val fallback = SentenceBreakdown.of(dictionary, "어제 친구를 만났어요.", closedMidway)
        assertFalse(fallback.analyzed)
        assertEquals(listOf("어제", "친구", "만나다"), fallback.words.map { it.lemma })
    }

    /** Sin el analizador, 들어요 era siempre 듣다; ahora manda la palabra de antes, si el diccionario tiene la frase (D-32). */
    @Test
    fun sinElAnalizadorLaPalabraDeAntesEligeElVerbo() {
        fun lemma(sentence: String, word: String) = SentenceBreakdown.of(dictionary, sentence, null).words.first { it.text == word }.lemma
        assertEquals("들다", lemma("이 옷이 마음에 들어요.", "들어요"))
        assertEquals("들다", lemma("아기가 곧 잠이 들었어요.", "들었어요"))
        assertEquals("듣다", lemma("매일 음악을 들어요.", "들어요"))
        assertEquals("알다", lemma("다 끝난 줄 안다.", "안다"))
        assertEquals("«muy», no «llenar»", "참", lemma("물이 참 시원해요.", "참"))

        val liked = DictionaryLookup.lookup(dictionary, "들어요", previous = "마음에")!!
        assertEquals("들다" to "2", liked.entries.first().entry.let { it.form to it.homonym.toString() })
        assertTrue("Lo dice la pantalla: «Elegida por la oración»", liked.byContext)
        assertTrue("La otra sigue a mano", "듣다" in liked.forms)
        assertEquals("Con el analizador, manda él", "듣다", DictionaryLookup.lookup(dictionary, "들어요", previous = "마음에", preferred = "듣다")!!.forms.first())
    }

    /** 리 en «그럴 리가 없다» salía «ri», la distancia (D-32). */
    @Test
    fun riEsLaPosibilidadSalvoTrasUnNumero() {
        fun gloss(sentence: String) = SentenceBreakdown.gloss(dictionary, "리", "NNB", sentence, sentence.indexOf("리"))
        assertEquals("posibilidad", gloss("그럴 리가 없어요."))
        assertEquals("ri", gloss("천 리 길도 한 걸음부터."))
        assertEquals("ri", gloss("여기서 10리쯤 가요."))
        assertEquals("posibilidad", SentenceBreakdown.of(dictionary, "그럴 리가 없어요.", null).words[1].gloss)
        assertEquals("posibilidad, razón", DictionaryLookup.lookup(dictionary, "리가", previous = "그럴")!!.entries.first().senses.first().lemma)
        assertEquals("ri", DictionaryLookup.lookup(dictionary, "리", previous = "천")!!.entries.first().senses.first().lemma)
    }
}
