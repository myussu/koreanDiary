package com.jorge.koreandiary

import com.jorge.koreandiary.data.standard.GrammarKeys
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.DictionaryExplain
import com.jorge.koreandiary.dictionary.GrammarSuggest
import com.jorge.koreandiary.dictionary.LexicalIntegrity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** D-34: «V-다 보면» no salía al agregarla porque el diccionario la tiene como -다가 보다 (visto por Jorge el 2026-12-27). */
class GrammarVariationsTest {

    private val dictionary = KiwiFixtures.dictionary
    private val catalog = StandardCatalog { name ->
        listOf("../app/src/main/assets/standard", "app/src/main/assets/standard").map(::File).first { it.isDirectory }.resolve(name).readLines()
    }

    private fun base(pattern: String) = dictionary.grammarVariations.find(pattern)?.entries?.firstOrNull()?.form

    @Test
    fun whatTheBookWritesLeadsToTheDictionaryExpression() {
        val expected = mapOf(
            "V-다 보면" to "-다가 보다", "V-다보면" to "-다가 보다", "V-다가 보면" to "-다가 보다", "V-다 보니(까)" to "-다가 보다", "-다보니까" to "-다가 보다",
            "V-고 보니" to "-고 보다", "V-고나서" to "-고 나다", "V-게 되면" to "-게 되다", "V-게 됐어요" to "-게 되다", "V-고 싶어서" to "-고 싶다",
            "V-아/어 보니" to "-어 보다", "A-아/어 보여요" to "-어 보이다", "A/V-(으)ㄹ까 봐(서)" to "-을까 보다", "A/V-(으)ㄹ수 있어서" to "-을 수 있다",
            "V-(으)려고 해요" to "-으려고 하다", "V-(으)ㄴ 적이 없어요" to "-은 적이 없다", "A/V-아/어야 했어요" to "-어야 하다",
        )
        assertEquals(expected, expected.mapValues { (pattern, _) -> base(pattern) })
    }

    @Test
    fun nothingIsInvented() {
        // Un verbo parecido, una expresión que no existe, una mal escrita y dos a medio escribir.
        for (pattern in listOf(
            "V-고 보내다", "-어 보내면", "-고 나가면", "V-다 가다", "-다 보내면", "-지 안다", "-느라구", "-(으)ㄹ 번하다", "V-기는 하지만", "V-(으)ㄴ/는 셈이다", "V-고 나", "V-다 보",
        )) assertNull(pattern, base(pattern))
    }

    @Test
    fun theFormSaysWhereItComesFromAndTheAiStillExplainsIt() {
        val e = DictionaryExplain.explain(dictionary, "V-다 보면", isGrammar = true)!!
        assertEquals("-다가 보다", e.variantOf)
        assertTrue(e.fromDictionary && e.awaitsAi)
        // Solo ejemplos con -다 보면: los de -다 보니 dicen otra cosa.
        assertTrue(e.examples.isNotEmpty())
        assertTrue(e.examples.toString(), e.examples.all { "다 보면" in it.korean })
        assertTrue(DictionaryExplain.references(dictionary, "V-다보면")!!.startsWith("es una forma de -다가 보다"))
        // La que el diccionario ya tiene no cambia.
        val known = DictionaryExplain.explain(dictionary, "V-는 바람에", isGrammar = true)!!
        assertNull(known.variantOf)
        assertFalse(known.awaitsAi)
    }

    /** El repaso y las tarjetas buscan oraciones con la gramática exacta: por -다 보면 no deben salir las de -다 보니. */
    @Test
    fun theReviewDoesNotMixTheForms() {
        assertTrue(DictionaryExplain.grammarFamily(dictionary, "V-다 보면").isEmpty())
        assertFalse(DictionaryExplain.covers(dictionary, "V-다 보면", isGrammar = true))
        assertFalse(GrammarKeys.matches(listOf("V-다 보면"), listOf("V-다 보니")))
    }

    @Test
    fun addingItKeepsWhatYouWroteAndFillsTheRest() {
        val hint = GrammarSuggest.search("V-다 보면", dictionary, catalog).first()
        assertEquals("V-다 보면", hint.pattern)
        assertEquals("-다가 보다", hint.variantOf)
        assertEquals("Forma de -다가 보다 · Diccionario", hint.sourceLabel)
        assertTrue(hint.meaning!!.isNotBlank())
        assertTrue("다 보면" in hint.example!!)
        assertEquals("Con la base de variante, -다 보면 y -다 보니 serían la misma", "", hint.variants)
        assertFalse(hint.alreadyMine)
        assertTrue(GrammarSuggest.search("V-다 보면", dictionary, catalog, listOf("-다 보면")).first().alreadyMine)

        // Las que ya explicaba el diccionario, pero no se sugerían; y el nivel, del estándar cuando lo tiene.
        val after = GrammarSuggest.search("V-고 나서", dictionary, catalog).first()
        assertEquals(listOf("V-고 나서", "3급", "Forma de -고 나다 · Estándar 3급"), listOf(after.pattern, after.level, after.sourceLabel))
        val become = GrammarSuggest.search("V-게 되면", dictionary, catalog).first()
        assertEquals("2급" to "Forma de -게 되다 · Estándar 2급", become.level to become.sourceLabel)

        // Lo que ya salía entero sigue igual, y a medio escribir no se ofrece guardar una mitad.
        assertEquals("-자마자", GrammarSuggest.search("V-자마자", dictionary, catalog).first().pattern)
        assertTrue(GrammarSuggest.search("V-고 나", dictionary, catalog).none { it.variantOf != null })
        assertTrue(GrammarSuggest.search("V-기는 하지만", dictionary, catalog).isEmpty())
    }

    @Test
    fun wellWrittenOnesAreNotMarkedAsWrong() {
        for (pattern in listOf("V-다보면", "V-다 보면", "A/V-(으)면 (으)ㄹ수록", "V-(으)면 V-(으)ㄹ수록", "V-고나서", "V-기는 하지만")) {
            assertTrue(pattern, LexicalIntegrity.checkGrammar(pattern, dictionary, catalog).verified)
        }
        for (pattern in listOf("A/V-(으)면 (으)ㄹ수룩", "V-다보묜")) {
            assertFalse(pattern, LexicalIntegrity.checkGrammar(pattern, dictionary, catalog).verified)
        }
    }
}
