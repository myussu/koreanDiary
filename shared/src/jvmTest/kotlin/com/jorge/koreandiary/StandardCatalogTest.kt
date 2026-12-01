package com.jorge.koreandiary

import com.jorge.koreandiary.data.standard.GrammarKeys
import com.jorge.koreandiary.data.standard.StandardCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StandardCatalogTest {

    // Los tests de JVM corren con shared/ como directorio de trabajo; el catálogo vive en los assets de la app.
    private val catalog = StandardCatalog { name -> File("../app/src/main/assets/standard/$name").readLines() }

    @Test
    fun loadsFullCatalog() {
        assertEquals(336, catalog.grammar.size)
        assertEquals(10635, catalog.words.size)
    }

    @Test
    fun bookNotationMatchesStandardForm() {
        assertEquals("-으니까", catalog.grammar(listOf("A/V-(으)니까, N(이)니까"))?.form)
        assertEquals("-어서", catalog.grammar(listOf("A/V-아서/어서"))?.form)
        assertEquals("-자마자", catalog.grammar(listOf("V-자마자"))?.form)
    }

    @Test
    fun senseNumbersAreNotPartOfTheForm() {
        // El estándar trae «-다가1(1)» y «-다가1(2)»: el número no se muestra y tu «-다가» coincide.
        assertTrue(catalog.grammar.none { g -> Regex("[가-힣]\\d").containsMatchIn(g.form) })
        assertEquals(listOf(61, 114), catalog.grammar.filter { it.form == "-다가" }.map { it.id })
        assertEquals(61, catalog.grammar(listOf("V-다가"))?.id)
        assertEquals("-다가", StandardCatalog.withoutSenseIndex("-다가1(2)"))
        assertEquals("제3과", StandardCatalog.withoutSenseIndex("제3과"))
    }

    @Test
    fun aiNotationMatches() {
        assertEquals("-어서", catalog.grammar(listOf("-아서"))?.form)
        assertEquals("-는 바람에", catalog.grammar(listOf("-는 바람에"))?.form)
        assertNotNull(catalog.grammar(listOf("-고")))
    }

    @Test
    fun endingsAndParticlesDoNotMix() {
        // "N(이)라도" es la partícula 이라도, no la terminación -어도/-라도.
        assertEquals("이라도", catalog.grammar(listOf("N(이)라도"))?.form)
        // La terminación -다가 no es la partícula 에다가.
        assertTrue(catalog.grammar(listOf("V-다가"))!!.form.startsWith("-다가"))
    }

    @Test
    fun wordLookupPrefersLowestLevel() {
        val w = catalog.word("열다")
        assertNotNull(w)
        assertEquals("verbo", w!!.type)
        assertNull(catalog.word("없는말입니다"))
    }

    @Test
    fun keysIgnoreMarkersBracketsAndNotes() {
        assertTrue(GrammarKeys.matches(listOf("V-(으)ㄹ 생각[계획, 예정]이다"), listOf("-을 생각이다")))
        assertTrue(GrammarKeys.matches(listOf("V-고 있다 (착용 동사 / Wearing verbs)"), listOf("-고 있다")))
        assertFalse(GrammarKeys.matches(listOf("N(이)라도"), listOf("-라도")))
    }

    /** A13: patrones compuestos de libros con «/» o «N은/는» no deben colisionar con terminaciones básicas. */
    @Test
    fun compoundBookPatternsDoNotCollideWithBasicEndings() {
        assertEquals(setOf("E:하도아서", "E:하도어서"), GrammarKeys.keys("하도 A/V-아서/어서"))
        assertFalse(GrammarKeys.matches(listOf("하도 A/V-아서/어서"), listOf("-어서")))
        assertTrue(GrammarKeys.matches(listOf("하도 A/V-아서/어서"), listOf("하도 -아서/어서")))

        assertEquals(setOf("E:아무리아도", "E:아무리어도"), GrammarKeys.keys("아무리 A/V-아도/어도"))
        assertFalse(GrammarKeys.matches(listOf("아무리 A/V-아도/어도"), listOf("-어도")))

        assertEquals(setOf("E:다는것이다"), GrammarKeys.keys("N은/는 A/V-다는 것이다"))
        assertTrue(GrammarKeys.matches(listOf("N은/는 A/V-다는 것이다"), listOf("-다는 것이다")))

        // Paréntesis coreanos con barra y alternancias de distinta longitud / 3 variantes.
        assertEquals(setOf("E:아서", "E:어서"), GrammarKeys.keys("A/V-(아/어)서"))
        assertEquals(setOf("E:으니까", "E:니까"), GrammarKeys.keys("A/V-으니까/니까"))
        assertEquals(setOf("E:ㄴ것같다", "E:은것같다", "E:는것같다"), GrammarKeys.keys("A/V-ㄴ/은/는 것 같다"))
    }
}
