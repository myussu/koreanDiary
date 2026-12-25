package com.jorge.koreandiary

import com.jorge.koreandiary.dictionary.WordSense
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Qué palabra del diccionario es cuando varias se escriben igual (D-22), con el diccionario de verdad. */
class WordSenseTest {

    private val dictionary = KiwiFixtures.dictionary

    private fun gloss(form: String, type: String? = null, meaning: String? = null, sentence: String? = null, at: Int? = null) =
        WordSense.of(dictionary, form, type, meaning, sentence, at)?.gloss

    @Test
    fun elSignificadoQueSeSabeEligeEntreLasQueSeEscribenIgual() {
        assertEquals("nieve", gloss("눈", meaning = "nieve"))
        assertEquals("barco", gloss("배", meaning = "barco"))
        assertEquals("disculpa", gloss("사과", meaning = "disculpa"))
        assertEquals("té", gloss("차", meaning = "té"))
        assertEquals("ponerse", gloss("쓰다", meaning = "ponerse (un sombrero)"))
        // También entre los sentidos de la misma palabra y entre las traducciones de un sentido.
        assertEquals("oración", gloss("문장", meaning = "oración"))
        assertEquals("ventaja", gloss("장점", meaning = "ventaja"))
    }

    @Test
    fun elTextoEsDelDiccionarioYSinPistasEsLaMasComun() {
        // «cole» no es una traducción del diccionario: queda la suya.
        assertEquals("escuela", gloss("학교", meaning = "cole"))
        assertEquals(gloss("만나다"), gloss("만나다", meaning = "vernos"))
        assertEquals("ojo", gloss("눈"))
        assertEquals("mérito", gloss("장점"))
        assertNull(gloss("없는말", meaning = "nada"))
    }

    @Test
    fun elTipoDecideSiElSignificadoNoLoHace() {
        assertEquals("grande", gloss("크다", type = "adjetivo"))
        assertEquals("crecer", gloss("크다", type = "verbo"))
        assertEquals("verdaderamente", gloss("정말", type = "adverbio"))
        // «otro» no dice nada: la más común, como antes.
        assertEquals(gloss("크다"), gloss("크다", type = "otro"))
    }

    @Test
    fun enEstudioMandaElTipoGuardado() {
        // 싸다 «barato» quedó guardada con «envolver», que salió del verbo: la tarjeta es de un adjetivo.
        assertEquals("형용사", WordSense.of(dictionary, "싸다", "adjetivo", "envolver", typeFirst = true)!!.entry.pos)
        // En una página o un chat el significado es de esa oración y pesa más que la etiqueta de la IA.
        assertEquals("동사", WordSense.of(dictionary, "싸다", "adjetivo", "envolver")!!.entry.pos)
    }

    @Test
    fun unObjetoDescartaElVerboQueNuncaLoLleva() {
        val plane = "비행기를 타고 왔어요."
        assertEquals("montar", gloss("타다", "verbo", sentence = plane, at = plane.indexOf("타고")))
        val fire = "불이 타고 있어요."
        assertEquals("arder", gloss("타다", "verbo", sentence = fire, at = fire.indexOf("타고")))
        // 가을 termina en 을 y no es un objeto.
        assertEquals("arder", gloss("타다", "verbo", sentence = "가을 타고", at = 3))
    }

    /** Lo que va en una tarjeta con su oración (D-23) y si es de la IA. */
    private fun there(form: String, type: String, meaning: String?) =
        WordSense.of(dictionary, form, type, meaning, inSentence = true)!!.let { it.gloss to it.byAi }

    @Test
    fun enSuOracionVaElSentidoDelDiccionarioQueDiceLaIA() {
        // 교통 규칙을 지켜야 해요: sin la oración, la más común es «proteger».
        assertEquals("proteger", gloss("지키다", "verbo"))
        assertEquals("respetar" to false, there("지키다", "verbo", "cumplir, obedecer, respetar"))
        assertEquals("defender" to false, there("지키다", "verbo", "defender, proteger, salvaguardar"))
    }

    @Test
    fun mandaLoPrimeroQueDijoLaIA() {
        // Con una página entera añade otros significados de la palabra detrás del de la oración.
        assertEquals("té" to false, there("차", "sustantivo", "té, carro"))
        assertEquals("carro" to false, there("차", "sustantivo", "carro, té"))
        assertEquals("lavarse" to false, there("감다", "verbo", "lavar (el cabello), cerrar (los ojos)"))
        assertEquals("usar" to false, there("쓰다", "verbo", "usar (gorro/lentes), escribir, beber"))
        assertEquals("agotarse" to false, there("떨어지다", "verbo", "agotarse, caerse"))
        // Lo demás desempata entre los que dicen lo primero.
        assertEquals("respetar" to false, there("지키다", "verbo", "cumplir, seguir, respetar"))
        // De ese sentido («extinguir, apagar»), la traducción que dijo primero.
        assertEquals("apagar" to false, there("끄다", "verbo", "apagar, extinguir"))
    }

    @Test
    fun parecerseALaDefinicionNoBasta() {
        // «Perder el espíritu o el vigor» es la de «languidecer»; en 살이 빠졌어요 mejor lo de la IA, con aviso.
        assertEquals("perder, bajar" to true, there("빠지다", "verbo", "perder, bajar"))
        // La definición dice todo lo que dijo: es ese.
        assertEquals("telefonear" to false, there("걸다", "verbo", "llamar (por teléfono), marcar"))
        assertEquals("abuela materna" to false, there("외할머니", "sustantivo", "abuela por parte de madre"))
    }

    @Test
    fun siElDiccionarioNoLoTieneVaLoDeLaIAyLoDice() {
        // 스무 정이 들었다: el diccionario solo dice que se cuentan así las píldoras («jeong»).
        assertEquals("afecto", gloss("정", "sustantivo", "pastillas, comprimidos"))
        assertEquals("pastillas, comprimidos" to true, there("정", "sustantivo", "pastillas, comprimidos"))
        val counter = WordSense.of(dictionary, "정", "sustantivo", "píldoras", inSentence = true)!!
        assertEquals("의존 명사", counter.entry.pos)
        assertEquals("píldoras" to true, counter.gloss to counter.byAi)
        // Limpio: sin repetir, hasta tres.
        assertEquals("golpear, impactar" to true, there("맞추다", "verbo", "golpear / impactar; golpear."))
        // Sin nada de la IA, la más común del diccionario.
        assertEquals("afecto" to false, there("정", "sustantivo", null))
        assertEquals("afecto" to false, there("정", "sustantivo", " "))
    }

    @Test
    fun conUnSoloSignificadoVaElDelDiccionario() {
        assertEquals("escuela" to false, there("학교", "sustantivo", "cole"))
        assertEquals("subvención" to false, there("보조금", "sustantivo", "subsidio, ayuda económica"))
        // Salvo que sea la palabra escrita con nuestras letras: no dice nada.
        assertEquals("ensalada de verduras" to true, there("생채", "sustantivo", "ensalada de verduras"))
        // 피아노 se escribe casi igual y sí es su traducción.
        assertEquals("piano" to false, there("피아노", "sustantivo", "piano"))
    }

    @Test
    fun elHomonimoSoloSiAlgoLoDecidio() {
        assertNull(WordSense.of(dictionary, "타다", "verbo")!!.homonym)
        assertEquals(2, WordSense.of(dictionary, "타다", "verbo", "montar")!!.homonym)
    }

    @Test
    fun unaDefinicionSeCortaEnUnEspacio() {
        val text = gloss("싶다")!!
        assertEquals("Adjetivo auxiliar que indica tener intención o deseo de…", text)
    }
}
