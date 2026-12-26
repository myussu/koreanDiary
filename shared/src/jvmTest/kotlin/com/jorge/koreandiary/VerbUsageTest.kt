package com.jorge.koreandiary

import com.jorge.koreandiary.dictionary.DictionaryExplain
import com.jorge.koreandiary.dictionary.DictionaryLookup
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.dictionary.VerbRole
import com.jorge.koreandiary.dictionary.VerbUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Clasificación offline de voz verbal (causativo/pasivo/transitivo/intransitivo), verbo base y
 * patrón de partículas usando el 한국어기초사전 real del repositorio.
 */
class VerbUsageTest {

    private val dictDir by lazy {
        listOf("../app/src/main/assets/dictionary", "app/src/main/assets/dictionary").map(::File).first { it.isDirectory }
    }

    private val dictionary by lazy {
        KoreanDictionary { name -> File(dictDir, name).readLines() }
    }

    private val bilingualDictionary by lazy {
        val enLines = listOf(
            "# lemma\thomonym\tenglish",
            "줄다\t0\tto decrease; lessen",
            "닫다\t0\tto close; shut",
            "먹다\t2\tto eat",
            "보다\t1\tto see; watch",
            "준비하다\t0\tto prepare",
        )
        KoreanDictionary { name ->
            if (name == "verb_en.tsv") enLines else File(dictDir, name).readLines()
        }
    }

    @Test
    fun causativosYPasivosDetectanVerboBaseYPatron() {
        val julida = VerbUsage.analyze(dictionary, "줄이다")!!
        assertEquals(VerbRole.CAUSATIVE, julida.role)
        assertEquals("줄다", julida.baseForm)
        assertEquals("N을/를 줄이다", julida.pattern)
        assertEquals("verb::causative", julida.ankiTag)
        assertTrue(julida.cardText, julida.cardText.startsWith("Causativo de 줄다 ("))
        assertTrue(julida.cardText, julida.cardText.endsWith(" · N을/를 줄이다"))

        val dathida = VerbUsage.analyze(dictionary, "닫히다")!!
        assertEquals(VerbRole.PASSIVE, dathida.role)
        assertEquals("닫다", dathida.baseForm)
        assertEquals("N이/가 닫히다", dathida.pattern)
        assertEquals("verb::passive", dathida.ankiTag)
        assertTrue(dathida.cardText, dathida.cardText.startsWith("Pasivo de 닫다 ("))
        assertTrue(dathida.cardText, dathida.cardText.endsWith(" · N이/가 닫히다"))

        val meogida = VerbUsage.analyze(dictionary, "먹이다")!!
        assertEquals(VerbRole.CAUSATIVE, meogida.role)
        assertEquals("먹다", meogida.baseForm)
        assertEquals(2, meogida.baseHomonym)
        assertEquals("N에게 N을/를 먹이다", meogida.pattern)
        assertEquals("verb::causative", meogida.ankiTag)

        val nopida = VerbUsage.analyze(dictionary, "높이다")!!
        assertEquals(VerbRole.CAUSATIVE, nopida.role)
        assertEquals("높다", nopida.baseForm)
        assertEquals("N을/를 높이다", nopida.pattern)

        val kkeutnaeda = VerbUsage.analyze(dictionary, "끝내다")!!
        assertEquals(VerbRole.CAUSATIVE, kkeutnaeda.role)
        assertEquals("끝나다", kkeutnaeda.baseForm)
        assertEquals("N을/를 끝내다", kkeutnaeda.pattern)
    }

    @Test
    fun pasivosConObjetoRetenidoYAgenteNoSeConfundenConCausativos() {
        val ppaeatgida = VerbUsage.analyze(dictionary, "빼앗기다")!!
        assertEquals(VerbRole.PASSIVE, ppaeatgida.role)
        assertEquals("빼앗다", ppaeatgida.baseForm)
        assertEquals("N이/가 N에게 N을/를 빼앗기다", ppaeatgida.pattern)
        assertEquals("verb::passive", ppaeatgida.ankiTag)

        val jjotgida = VerbUsage.analyze(dictionary, "쫓기다")!!
        assertEquals(VerbRole.PASSIVE, jjotgida.role)
        assertEquals("쫓다", jjotgida.baseForm)
        assertEquals("N이/가 N에게 쫓기다", jjotgida.pattern)
    }

    @Test
    fun paresDoedaHadaSoloMarcanPasivoCuandoHadaEsTransitivo() {
        val junbidoeda = VerbUsage.analyze(dictionary, "준비되다")!!
        assertEquals(VerbRole.PASSIVE, junbidoeda.role)
        assertEquals("준비하다", junbidoeda.baseForm)
        assertEquals("N이/가 준비되다", junbidoeda.pattern)
        assertEquals("verb::passive", junbidoeda.ankiTag)

        val junbihada = VerbUsage.analyze(dictionary, "준비하다")!!
        assertEquals(VerbRole.TRANSITIVE, junbihada.role)
        assertEquals("N을/를 준비하다", junbihada.pattern)
        assertEquals(VerbRole.PASSIVE, junbihada.partnerRole)
        assertEquals("준비되다", junbihada.partnerForm)
        assertEquals("Transitivo · N을/를 준비하다 · pasivo: 준비되다", junbihada.cardText)

        // 사용하다 tiene `1이 2를 3에/에게 사용하다`: `3에/에게` va después de `2를`, no es ditransitivo.
        val sayonghada = VerbUsage.analyze(dictionary, "사용하다")!!
        assertEquals("Transitivo · N을/를 사용하다 · pasivo: 사용되다", sayonghada.cardText)
        val sayongdoeda = VerbUsage.analyze(dictionary, "사용되다")!!
        assertEquals(VerbRole.PASSIVE, sayongdoeda.role)
        assertEquals("N이/가 사용되다", sayongdoeda.pattern)

        // 긴장하다 es intransitivo: 긴장되다 NO debe etiquetarse como pasivo de un transitivo.
        val ginjangdoeda = VerbUsage.analyze(dictionary, "긴장되다")!!
        assertEquals(VerbRole.INTRANSITIVE, ginjangdoeda.role)
        assertNull(ginjangdoeda.baseForm)
        assertNull(ginjangdoeda.ankiTag)
        assertEquals("Intransitivo · N이/가 긴장되다", ginjangdoeda.cardText)
    }

    @Test
    fun verbosBaseMuestranParejaDerivadaYNormalesMuestranRegimen() {
        val julda = VerbUsage.analyze(dictionary, "줄다")!!
        assertEquals(VerbRole.INTRANSITIVE, julda.role)
        assertNull(julda.ankiTag)
        assertEquals("Intransitivo · N이/가 줄다 · causativo: 줄이다", julda.cardText)

        val datda = VerbUsage.analyze(dictionary, "닫다")!!
        assertEquals(VerbRole.TRANSITIVE, datda.role)
        assertEquals("Transitivo · N을/를 닫다 · pasivo: 닫히다", datda.cardText)

        val kkeuda = VerbUsage.analyze(dictionary, "끄다")!!
        assertEquals(VerbRole.TRANSITIVE, kkeuda.role)
        assertEquals("Transitivo · N을/를 끄다", kkeuda.cardText)

        val kkeojida = VerbUsage.analyze(dictionary, "꺼지다")!!
        assertEquals(VerbRole.INTRANSITIVE, kkeojida.role)
        assertEquals("Intransitivo · N이/가 꺼지다", kkeojida.cardText)
    }

    @Test
    fun verbosDoblesSeDesambiguanPorHomonimoSignificadoYOracion() {
        val boidaPassiveByMeaning = VerbUsage.analyze(dictionary, "보이다", meaningEn = "to be seen", meaningEs = "verse")!!
        assertEquals(VerbRole.PASSIVE, boidaPassiveByMeaning.role)
        assertEquals("보다", boidaPassiveByMeaning.baseForm)
        assertEquals("N이/가 보이다", boidaPassiveByMeaning.pattern)

        val boidaCausativeByMeaning = VerbUsage.analyze(dictionary, "보이다", meaningEn = "to show", meaningEs = "mostrar")!!
        assertEquals(VerbRole.CAUSATIVE, boidaCausativeByMeaning.role)
        assertEquals("보다", boidaCausativeByMeaning.baseForm)
        assertEquals("N에게 N을/를 보이다", boidaCausativeByMeaning.pattern)

        val boidaPassiveBySentence = VerbUsage.analyze(dictionary, "보이다", sentence = "창밖에 산이 보여요.")!!
        assertEquals(VerbRole.PASSIVE, boidaPassiveBySentence.role)

        val boidaCausativeBySentence = VerbUsage.analyze(dictionary, "보이다", sentence = "친구에게 사진을 보였어요.")!!
        assertEquals(VerbRole.CAUSATIVE, boidaCausativeBySentence.role)

        // 들리다(4) debe enlazar con 듣다(2, oír) vía 파생어 recíproco, no con 듣다(1, escurrirse).
        val deullidaCausative = VerbUsage.analyze(dictionary, "들리다", preferredHomonym = 4)!!
        assertEquals(VerbRole.CAUSATIVE, deullidaCausative.role)
        assertEquals("듣다", deullidaCausative.baseForm)
        assertEquals(2, deullidaCausative.baseHomonym)
        assertTrue(deullidaCausative.cardText, deullidaCausative.cardText.contains("oír"))
    }

    @Test
    fun formatoBilinguePriorizaEspanolYAgregaInglesCuandoExiste() {
        val julida = VerbUsage.analyze(bilingualDictionary, "줄이다")!!
        assertTrue(julida.cardText, julida.cardText.contains(" · to decrease)"))
        assertEquals("disminuir · to decrease", VerbUsage.formatBaseGloss("disminuir, achicar", "to decrease; lessen"))
        assertEquals("disminuir", VerbUsage.formatBaseGloss("disminuir, achicar", null))
        assertEquals("to decrease", VerbUsage.formatBaseGloss(null, "to decrease; lessen"))
    }

    @Test
    fun noAplicaASustantivosNiAdjetivosYApareceEnDiccionarioYExplicacion() {
        assertNull(VerbUsage.analyze(dictionary, "학교"))
        assertNull(VerbUsage.analyze(dictionary, "높다"))

        val lookup = DictionaryLookup.lookup(dictionary, "줄이다")
        assertNotNull(lookup)
        assertTrue(lookup!!.entries.first().extras?.verbUsage.orEmpty().startsWith("Causativo de 줄다"))

        val explain = DictionaryExplain.explain(dictionary, "닫히다", isGrammar = false)
        assertTrue(explain?.extras?.verbUsage.orEmpty().startsWith("Pasivo de 닫다"))
    }

    /** 타다 decía «Intransitivo · N이/가 타다», como si «버스를 타요» estuviera mal (D-32). */
    @Test
    fun losVerbosQueVanConObjetoYSinElDicenLosDosPatrones() {
        fun line(form: String, homonym: Int = 0): String {
            val e = dictionary.entries(form).first { it.pos == "동사" && it.homonym == homonym }
            return VerbUsage.analyzeEntry(dictionary, e, dictionary.detail(e)!!)!!.cardText
        }
        assertEquals("Transitivo e intransitivo · N에 o N을/를 타다 · causativo: 태우다", line("타다", 2))
        assertEquals("Transitivo e intransitivo · N와/과 o N을/를 만나다", line("만나다"))
        assertEquals("Transitivo e intransitivo · N에 o N을/를 가다", line("가다", 1))
        assertEquals("Transitivo e intransitivo · N이/가 o N을/를 걷다 · causativo: 걸리다", line("걷다", 2))
        assertEquals("Transitivo e intransitivo · N(으)로 o N을/를 달리다", line("달리다", 3))
        // Los que nunca llevan objeto, o siempre, no cambian; tampoco los que solo lo llevan en otro significado (비를 내리다).
        assertEquals("Intransitivo · N이/가 타다 · causativo: 태우다", line("타다", 1))
        assertEquals("Transitivo · N을/를 타다", line("타다", 3))
        assertTrue(line("내리다"), line("내리다").startsWith("Intransitivo · N이/가 내리다"))
        // 믿다 también va con -고 («1이 2-고 믿다»): eso no lo hace intransitivo.
        assertTrue(line("믿다"), line("믿다").startsWith("Transitivo · N을/를 믿다"))
        // Sin saber qué significa, el objeto de la oración ya no lo aleja hacia otra 타다 («mezclar»).
        assertEquals(2, VerbUsage.analyze(dictionary, "타다", sentence = "버스를 탔어요.")!!.entry.homonym)
        // Los demás siguen igual: con objeto, 깨다 es «romper» y no «despertar».
        assertEquals(3, VerbUsage.analyze(dictionary, "깨다", sentence = "달걀을 깼어요.")!!.entry.homonym)
    }
}
