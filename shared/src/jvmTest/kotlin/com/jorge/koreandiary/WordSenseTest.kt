package com.jorge.koreandiary

import com.jorge.koreandiary.dictionary.WordSense
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals("subir a (un vehículo)", gloss("타다", "verbo", sentence = plane, at = plane.indexOf("타고")))
        // 가을 termina en 을 y no es un objeto.
        assertFalse(WordSense.objectBefore("가을 타고", 3))
    }

    /** 타다 «subir a» y 들다 «llevar en la mano» van primero (D-31), salvo donde la oración dice que no son. */
    @Test
    fun loQueVaAntesDelVerboDiceSiNoEsElMasUsado() {
        fun at(form: String, sentence: String, verb: String) = gloss(form, "verbo", sentence = sentence, at = sentence.indexOf(verb))
        assertEquals("arder", at("타다", "불이 타고 있어요.", "타고"))
        assertEquals("subir a (un vehículo)", at("타다", "버스에 타요.", "타요"))
        assertEquals("sin partícula", "subir a (un vehículo)", at("타다", "택시 타고 왔어요.", "타고"))
        assertEquals("entrar", at("들다", "이 옷이 마음에 들어요.", "들어요"))
        assertEquals("entrar", at("들다", "저는 나이가 많이 들었어요.", "들었어요"))
        assertEquals("같이 es un adverbio, no 같 + 이", "subir a (un vehículo)", at("타다", "친구하고 같이 탔어요.", "탔어요"))
        assertEquals("llevar en la mano", at("들다", "가방을 들어요.", "들어요"))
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
        assertEquals("lavarse (el pelo)" to false, there("감다", "verbo", "lavar (el cabello), cerrar (los ojos)"))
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
    fun conUnSoloSignificadoVaElDelDiccionarioSiLaIADiceLoMismo() {
        assertEquals("escuela" to false, there("학교", "sustantivo", "colegio, escuela"))
        assertEquals("subvención" to false, there("보조금", "sustantivo", "subsidio, subvención"))
        // Si dijo otra cosa, va lo suyo con aviso (D-30, antes no se decía): 카드가 안 긁혀요 no es «rascarse».
        assertEquals("pasar, deslizarse" to true, there("긁히다", "verbo", "pasar, deslizarse"))
        assertEquals("ser criticado, ser regañado" to true, there("까이다", "verbo", "ser criticado, ser regañado"))
        // Salvo que sea la palabra escrita con nuestras letras: no dice nada.
        assertEquals("ensalada de verduras" to true, there("생채", "sustantivo", "ensalada de verduras"))
        // 피아노 se escribe casi igual y sí es su traducción.
        assertEquals("piano" to false, there("피아노", "sustantivo", "piano"))
    }

    @Test
    fun leerseEsSerLeidoYNoHacerLeer() {
        // 이 책은 많이 읽혀요: 읽히다 es pasivo («ser leído») y causativo («hacer leer»).
        assertEquals("ser leído" to false, there("읽히다", "verbo", "leerse"))
        assertEquals("ser leído" to false, there("읽히다", "verbo", "leerse, ser leído"))
        assertEquals("hacer leer" to false, there("읽히다", "verbo", "hacer leer"))
        // 회의에서 말이 잘렸어요: «ser cortado» es el «cortarse» del diccionario.
        assertEquals("cortarse" to false, there("잘리다", "verbo", "ser cortado, ser interrumpido"))
        // Solo vale para lo primero que dijo: 수비가 뚫렸다 no es «superarse».
        assertEquals("ser vulnerado, ser superado" to true, there("뚫리다", "verbo", "ser vulnerado, ser superado"))
    }

    @Test
    fun unPasivoPuedeLlevarUnSentidoDeSuVerboBase() {
        // 책이 덮여 있어요 es «cerrarse», de 덮다 «cerrar»; el diccionario solo le pone «cubrirse» a 덮이다.
        assertEquals("cerrarse, cubrirse" to true, there("덮이다", "verbo", "cerrarse, cubrirse"))
        assertEquals("estar cerrado, estar cubierto" to true, there("덮이다", "verbo", "estar cerrado, estar cubierto"))
        // 산이 눈으로 덮였어요: ahí sí es el suyo.
        assertEquals("cubrirse" to false, there("덮이다", "verbo", "cubrirse, taparse"))
        assertEquals("cubrirse" to false, there("덮이다", "verbo", "estar cubierto"))
    }

    @Test
    fun unaFraseAdverbialNoEsElSustantivoQueCompartePalabra() {
        assertEquals("de hecho" to false, there("사실", "adverbio", "en realidad, de hecho"))
        assertEquals("en realidad" to true, there("사실", "adverbio", "en realidad"))
        assertEquals("realidad" to false, there("사실", "sustantivo", "realidad, hecho"))
        // Si ya se sabe que es sustantivo (가급적으로), se queda.
        assertEquals("si es posible" to false, there("가급적", "sustantivo", "en lo posible, si es posible"))
    }

    @Test
    fun trasUnNumeroEsLaPalabraConLaQueSeCuenta() {
        fun counted(form: String, meaning: String, sentence: String) =
            WordSense.of(dictionary, form, "sustantivo", meaning, sentence, sentence.indexOf(form), inSentence = true)!!
        val birthday = counted("돌", "cumpleaños, año", "동생은 다음 달에 세 돌이 돼요.")
        assertEquals("의존 명사", birthday.entry.pos)
        assertEquals("cumpleaños, año" to true, birthday.gloss to birthday.byAi)
        // Sin número delante, o si la IA dice justo otra, no cambia nada.
        assertEquals("piedra", counted("돌", "piedra", "길에 큰 돌이 있어요.").gloss)
        assertEquals("piedra", counted("돌", "piedra", "이 돌은 아주 무거워요.").gloss)
        assertEquals("명사", counted("발", "pies, patas", "강아지가 두 발로 섰어요.").entry.pos)
        // 한 no siempre es «uno»: 친구가 한 말 es «lo que dijo mi amigo».
        assertEquals("명사", counted("말", "lo que dijo, palabras", "친구가 한 말이 자꾸 생각나요.").entry.pos)
    }

    @Test
    fun loQueElDiccionarioSoloDefineLlevaLaPalabraDeLaIA() {
        assertEquals("agallas" to true, there("밸", "sustantivo", "agallas"))
        assertEquals("alzar, levantar" to true, there("치켜들다", "verbo", "alzar, levantar"))
        // Sin la IA, la definición sin la nota del diccionario.
        assertEquals("Orgullo o audacia", gloss("밸"))
        assertEquals("costumbre, hábito", gloss("버르장머리"))
    }

    @Test
    fun elHomonimoSoloSiAlgoLoDecidio() {
        assertNull(WordSense.of(dictionary, "타다", "verbo")!!.homonym)
        assertEquals(2, WordSense.of(dictionary, "타다", "verbo", "montar")!!.homonym)
    }

    @Test
    fun unaDefinicionSeCortaEnUnEspacio() {
        val text = gloss("겨레")!!
        assertEquals("Conjunto de personas que adoran un mismo antepasado y…", text)
    }
}
