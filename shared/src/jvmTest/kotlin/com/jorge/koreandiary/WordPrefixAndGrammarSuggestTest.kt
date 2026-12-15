package com.jorge.koreandiary

import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.DictionaryExplain
import com.jorge.koreandiary.dictionary.DictionaryLookup
import com.jorge.koreandiary.dictionary.GrammarSuggest
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.dictionary.Morph
import com.jorge.koreandiary.dictionary.SentenceAnalyzer
import com.jorge.koreandiary.dictionary.SentenceLemmas
import com.jorge.koreandiary.dictionary.VerbUsage
import com.jorge.koreandiary.dictionary.WordPrefix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pruebas integrales de:
 * 1) Detección offline de prefijos productivos (`WordPrefix`) en Diccionario, Estudio y Anki `Usage`.
 * 2) Conservación de prefijos `XPN` en `SentenceLemmas` (`불안전하다` nunca se recorta a `안전하다`).
 * 3) Autocompletado de 문법 (`GrammarSuggest`) combinando catálogo estándar + 한국어기초사전.
 */
class WordPrefixAndGrammarSuggestTest {

    private val dictDir by lazy {
        listOf("../app/src/main/assets/dictionary", "app/src/main/assets/dictionary").map(::File).first { it.isDirectory }
    }
    private val stdDir by lazy {
        listOf("../app/src/main/assets/standard", "app/src/main/assets/standard").map(::File).first { it.isDirectory }
    }
    private val dictionary by lazy {
        KoreanDictionary { name -> File(dictDir, name).readLines() }
    }
    private val catalog by lazy {
        StandardCatalog { name -> File(stdDir, name).readLines() }
    }

    // ───────────────────────────── Prefijos productivos ─────────────────────────────

    @Test
    fun detectaPrefijosHanjaListadosYNoListadosSinFalsosPositivos() {
        val imp = WordPrefix.analyze(dictionary, "불가능하다")!!
        assertEquals("불", imp.prefix)
        assertEquals('不', imp.hanja)
        assertEquals("가능하다", imp.baseForm)
        assertTrue(imp.text, imp.text.startsWith("불- (不, no) + 가능하다 ("))

        val unstab = WordPrefix.analyze(dictionary, "불안정하다")!!
        assertEquals("안정하다", unstab.baseForm)
        assertTrue(unstab.text, unstab.text.startsWith("불- (不, no) + 안정하다 ("))

        // Adjetivo frecuente de 1 hanja (便) con 불-: 불편하다 ← 편하다.
        val uncomf = WordPrefix.analyze(dictionary, "불편하다")!!
        assertEquals("편하다", uncomf.baseForm)

        // Palabra con prefijo ausente del diccionario: 불안전하다 → 불- (不, no) + 안전하다.
        val unsafe = WordPrefix.analyze(dictionary, "불안전하다")!!
        assertEquals("불", unsafe.prefix)
        assertEquals('不', unsafe.hanja)
        assertEquals("안전하다", unsafe.baseForm)
        assertTrue(unsafe.text, unsafe.text.startsWith("불- (不, no) + 안전하다 ("))

        assertEquals("관심", WordPrefix.analyze(dictionary, "무관심")?.baseForm)
        assertEquals("정상", WordPrefix.analyze(dictionary, "비정상")?.baseForm)
        assertEquals("완성", WordPrefix.analyze(dictionary, "미완성")?.baseForm)
        assertEquals("사용", WordPrefix.analyze(dictionary, "재사용")?.baseForm)
        assertEquals("고속", WordPrefix.analyze(dictionary, "초고속")?.baseForm)
        assertEquals("자연스럽다", WordPrefix.analyze(dictionary, "부자연스럽다")?.baseForm)

        // Cero falsos positivos: fuego (불고기), 1-hanja opacos (반대하다, 불과하다, 부정하다, 반응하다).
        assertNull("불고기 es carne al fuego, no prefijo 不", WordPrefix.analyze(dictionary, "불고기"))
        assertNull(WordPrefix.analyze(dictionary, "반대하다"))
        assertNull(WordPrefix.analyze(dictionary, "반응하다"))
        assertNull(WordPrefix.analyze(dictionary, "불과하다"))
        assertNull(WordPrefix.analyze(dictionary, "부정하다"))
    }

    @Test
    fun detectaPrefijosNativosSinConfundirCausativosNiCompuestosOpacos() {
        val back = WordPrefix.analyze(dictionary, "되돌아가다")!!
        assertEquals("되", back.prefix)
        assertNull(back.hanja)
        assertEquals("돌아가다", back.baseForm)
        assertTrue(back.text, back.text.startsWith("되- (de vuelta) + 돌아가다 ("))

        assertEquals("수고", WordPrefix.analyze(dictionary, "헛수고")?.baseForm)
        assertEquals("손", WordPrefix.analyze(dictionary, "맨손")?.baseForm)
        assertEquals("발", WordPrefix.analyze(dictionary, "맨발")?.baseForm)
        assertEquals("나가다", WordPrefix.analyze(dictionary, "빗나가다")?.baseForm)
        assertEquals("사과", WordPrefix.analyze(dictionary, "풋사과")?.baseForm)

        // 빗기다 es causativo de 빗다 (peinar), nunca 빗- + 기다 (gatear); 갓김치 es kimchi de mostaza.
        assertNull(WordPrefix.analyze(dictionary, "빗기다"))
        assertNull(WordPrefix.analyze(dictionary, "갓김치"))
    }

    @Test
    fun prefijosSeCombinanConVerbUsageEnAnkiYDiccionario() {
        // Verbo normal con prefijo: combina prefijo + régimen.
        val verb = VerbUsage.analyze(dictionary, "되돌아가다")!!
        val combined = WordPrefix.combinedUsage(dictionary, "되돌아가다", verb)
        assertTrue(combined, combined.startsWith("되- (de vuelta) + 돌아가다 ("))
        assertTrue(combined, combined.endsWith(" · Intransitivo · N이/가 되돌아가다"))

        // Verbo causativo derivado con prefijo (덧붙이다 ← 덧붙다): prioriza la línea de causativo sin duplicar bases.
        val caus = VerbUsage.analyze(dictionary, "덧붙이다")!!
        val causCombined = WordPrefix.combinedUsage(dictionary, "덧붙이다", caus)
        assertTrue(causCombined, causCombined.startsWith("Causativo de 덧붙다 ("))
        assertFalse(causCombined, causCombined.contains("덧- ("))

        // Adjetivo con prefijo en Workbook → Anki `Usage` (POS limpio y sin tag verb::*).
        val hints = WorkbookParser.parseHints(
            """{"ejercicios": [], "vocab": [
                {"f": "불가능하다", "t": "a", "s": "imposible", "en": "impossible", "o": "그것은 불가능해요.", "ot": "That is impossible."}
            ]}"""
        )
        val card = WorkbookCards.words(hints, dictionary, catalog, analyzer = null, source = "Workbook 4A", month = "2026-12").single().card
        assertEquals("adjective", card.pos)
        assertTrue(card.usage, card.usage.startsWith("불- (不, no) + 가능하다 ("))
        assertEquals(card.usage, MaruCards.wordFields(card)["Usage"])
        assertFalse(card.tags.any { it.startsWith("verb::") })

        // Palabra no listada en KRDICT (불안전하다) en Estudio → Anki `Usage` también lleva la descomposición.
        val unsafeCard = WorkbookCards.studyWordCard(
            form = "불안전하다",
            kind = "adjetivo",
            meaningEs = "inseguro",
            level = "desconocido",
            sentence = null,
            dictionary = dictionary,
            catalog = catalog,
            analyzer = null,
            month = "2026-12",
        )
        assertTrue(unsafeCard.usage, unsafeCard.usage.startsWith("불- (不, no) + 안전하다 ("))

        // También aparece en DictionaryLookup y DictionaryExplain.
        assertTrue(DictionaryLookup.lookup(dictionary, "불가능하다")!!.entries.first().extras?.prefixBreakdown.orEmpty().startsWith("불- (不, no)"))
        assertTrue(DictionaryExplain.explain(dictionary, "헛수고", isGrammar = false)!!.extras?.prefixBreakdown.orEmpty().startsWith("헛- (en vano)"))
    }

    // ───────────────────────────── Bugfix XPN en SentenceLemmas ─────────────────────────────

    @Test
    fun sentenceLemmasNoSeComeElPrefijoXpnDePalabrasNoListadas() {
        val fakeKiwi = object : SentenceAnalyzer {
            override fun analyze(sentence: String): List<Morph> = when (sentence) {
                "불안전해요" -> listOf(
                    Morph("불", "XPN", 0, 1),
                    Morph("안전", "NNG", 1, 2),
                    Morph("하", "XSA", 3, 1),
                    Morph("어요", "EF", 3, 2),
                )
                "불가능한" -> listOf(
                    Morph("불", "XPN", 0, 1),
                    Morph("가능", "NNG", 1, 2),
                    Morph("하", "XSA", 3, 1),
                    Morph("ㄴ", "ETM", 3, 1),
                )
                else -> emptyList()
            }

            override fun join(pieces: List<Morph>): String = pieces.joinToString("") { it.form }
        }

        // 불안전하다 no está en KRDICT: jamás debe devolverse su antónimo «안전하다».
        assertNull(SentenceLemmas.lemmaIn(fakeKiwi, dictionary, "불안전해요", 0, 5))
        // 불가능하다 sí está en KRDICT: se resuelve completa con el prefijo.
        assertEquals("불가능하다", SentenceLemmas.lemmaIn(fakeKiwi, dictionary, "불가능한", 0, 4))
    }

    // ───────────────────────────── Autocompletado de gramática ─────────────────────────────

    @Test
    fun autocompletadoDeGramaticaCombinaEstandarYDiccionarioSinDuplicar() {
        // Expresión del estándar de nivel alto (5급): -게 마련이다 (no aparece en «Para agregar» si estás en 4A, pero sí aquí).
        val maryeon = GrammarSuggest.search("마련", dictionary, catalog)
        val foundMaryeon = maryeon.firstOrNull { it.pattern == "-게 마련이다" }
        assertNotNull("Debe sugerir -게 마련이다: $maryeon", foundMaryeon)
        assertEquals("5급", foundMaryeon!!.level)
        assertTrue(foundMaryeon.sourceLabel.startsWith("Estándar"))
        assertFalse(foundMaryeon.meaning.isNullOrBlank())
        assertFalse(foundMaryeon.example.isNullOrBlank())

        // Expresión solo del 한국어기초사전 (ausente del catálogo estándar): -기에 망정이지.
        val mangjeong = GrammarSuggest.search("망정이지", dictionary, catalog)
        val foundDictOnly = mangjeong.firstOrNull { it.pattern == "-기에 망정이지" }
        assertNotNull("Debe sugerir -기에 망정이지 desde el diccionario: $mangjeong", foundDictOnly)
        assertEquals("", foundDictOnly!!.level)
        assertTrue(foundDictOnly.sourceLabel.startsWith("Diccionario"))
        assertFalse(foundDictOnly.meaning.isNullOrBlank())

        // Gramática del estándar: busca con o sin prefijo de libro (V-자마자 / 자마자) sin duplicar con el diccionario.
        val jamaja = GrammarSuggest.search("V-자마자", dictionary, catalog, existingPatterns = listOf("V-자마자"))
        val top = jamaja.first()
        assertEquals("-자마자", top.pattern)
        assertTrue("Debe venir con nivel del estándar: ${top.level}", top.level.endsWith("급"))
        assertTrue(top.sourceLabel.startsWith("Estándar"))
        assertTrue("Debe marcar que ya está en tu lista aunque se haya guardado como V-자마자", top.alreadyMine)
        assertFalse(top.meaning.isNullOrBlank())
        assertEquals("No debe duplicar -자마자 entre estándar y diccionario", 1, jamaja.count { it.pattern == "-자마자" })

        // Par con variantes del estándar: (으)니까 → -으니까 con variante -니까.
        val nikka = GrammarSuggest.search("(으)니까", dictionary, catalog)
        assertTrue("Debe sugerir -으니까: $nikka", nikka.any { it.pattern == "-으니까" && it.variants.contains("-니까") })

        // Consulta sin hangul devuelve vacío.
        assertTrue(GrammarSuggest.search("abc", dictionary, catalog).isEmpty())
        assertTrue(GrammarSuggest.search("   ", dictionary, catalog).isEmpty())
    }
}
