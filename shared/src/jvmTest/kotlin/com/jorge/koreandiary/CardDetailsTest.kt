package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiImportWord
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.WordEdit
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.MissingSpanish
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.DictSense
import com.jorge.koreandiary.dictionary.PeruSpanish
import com.jorge.koreandiary.dictionary.WordSense
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Los últimos detalles de la revisión de Anki (D-29). */
class CardDetailsTest {

    private val dictionary = KiwiFixtures.dictionary
    private val catalog = StandardCatalog { name ->
        listOf("../app/src/main/assets/standard", "app/src/main/assets/standard").map(::File).first { it.isDirectory }.resolve(name).readLines()
    }

    private fun card(form: String, kind: String, meaning: String? = null, sentence: String? = null, level: String = "desconocido", std: StandardCatalog? = catalog) =
        WorkbookCards.studyWordCard(form, kind, meaning, level, sentence, dictionary, std, null, "2026-12")

    @Test
    fun unVerboSinNivelLlevaElDeSuSustantivoSoloEnLaTarjeta() {
        assertNull("La lista estándar no tiene 이용하다", catalog.word("이용하다"))
        assertEquals("2급", card("이용하다", "verbo", "usar").level)
        assertEquals("1급", card("설명하다", "verbo", "explicar").level)
        assertEquals("Sin la lista estándar, el del diccionario", "초급", card("이용하다", "verbo", "usar", std = null).level)
        assertEquals("El que ya tiene manda", "4급", card("이용하다", "verbo", "usar", level = "4급").level)
        assertEquals("Y el de la lista, sin mirar el sustantivo", "${catalog.word("공부")!!.level}급", card("공부", "sustantivo", "estudio").level)
    }

    /** Dos sustantivos se escriben igual: vale el que el diccionario enlaza, no el más común. */
    @Test
    fun elNivelEsElDelSustantivoDelQueSaleElVerbo() {
        // 감사하다 «agradecer» viene de 感謝 (1급), no de 監査 «auditoría» (5급).
        assertEquals(setOf(1, 5), catalog.levels("감사"))
        assertEquals("1급", card("감사하다", "verbo", "agradecer").level)
        // 수도하다 «dedicarse a la vida religiosa» viene de 修道 (6급), no de la capital ni del agua corriente (3급).
        assertEquals(setOf(3, 6), catalog.levels("수도"))
        assertEquals("6급", card("수도하다", "verbo").level)
        // 가설하다 «instalar» viene de 架設, que no tiene nivel: el de 가설 «hipótesis» no es el suyo.
        assertTrue(catalog.levels("가설").isNotEmpty())
        assertEquals("", card("가설하다", "verbo").level)
        // Un adjetivo sin sustantivo no lleva ninguno.
        assertEquals("", card("가느스름하다", "adjetivo").level)
    }

    @Test
    fun unaExpresionDeVariasPalabrasSeResaltaEntera() {
        fun front(form: String, sentence: String, kind: String = "sustantivo") = MaruCards.wordFields(card(form, kind, "x", sentence))["Sentence"]
        assertEquals("<b>환경 오염을</b> 줄일 수 있다.", front("환경 오염", "환경 오염을 줄일 수 있다."))
        assertEquals("<b>약속 시간을</b> 잘 지킬 수 있다.", front("약속 시간", "약속 시간을 잘 지킬 수 있다."))
        assertEquals("이 노래가 <b>마음에 들어요</b>.", front("마음에 들다", "이 노래가 마음에 들어요.", "verbo"))
        assertEquals("Una palabra, como siempre", "오늘 <b>학교에</b> 가요.", front("학교", "오늘 학교에 가요."))
        assertEquals("환경 오염이", WorkbookCards.surfaceIn("요즘 환경 오염이 심해요.", "환경 오염", false, dictionary, null))
    }

    @Test
    fun unaSolaPalabraNoSirveDeOracion() {
        assertEquals("", card("부지런하다", "adjetivo", "diligente", "부지런하다.").sentence)
        assertEquals("동생이 부지런해요.", card("부지런하다", "adjetivo", "diligente", "동생이 부지런해요.").sentence)
        assertTrue(WorkbookCards.hasContext("TV 봐요."))
        for (alone in listOf("", " ", "글쎄요.", "부지런하다 !", "— 네.")) assertFalse(alone, WorkbookCards.hasContext(alone))

        // En la página del libro, la siguiente oración que la usa; la que escribes tú se respeta.
        val hints = WorkbookParser.parseHints(
            """{"ejercicios": [], "vocab": [
                {"f": "부지런하다", "t": "a", "s": "diligente", "en": "diligent", "o": "① 부지런하다. ② 형이 부지런해요.", "ot": "① Diligent. ② My brother is diligent."}
            ]}"""
        )
        fun words(edits: Map<String, WordEdit> = emptyMap()) =
            WorkbookCards.words(hints, dictionary, catalog = null, analyzer = null, source = "Workbook", month = "2026-12", wordEdits = edits).single().card
        assertEquals("형이 부지런해요." to "My brother is diligent.", words().sentence to words().translation)
        val mine = WordEdit(english = "diligent", sentence = "부지런하다.", translation = "", spanish = "diligente")
        assertEquals("부지런하다.", words(mapOf("w:부지런하다" to mine)).sentence)
    }

    @Test
    fun unSignificadoLargoNoSeCortaAMediaPalabra() {
        val long = "Interjección que se usa para expresar sentimientos como asombro, perplejidad, inquietud o alegría."
        val definition = WordSense.studyMeaning(DictSense(null, long, emptyList(), emptyList(), emptyList()))!!
        assertTrue(definition, definition.endsWith("…") && definition.length <= 81 && long.startsWith(definition.dropLast(1)))
        assertTrue("Palabras enteras", long[definition.length - 1] in " ,")
        val words = (1..12).joinToString(", ") { "traducción$it" }
        val lemma = WordSense.studyMeaning(DictSense(words, null, emptyList(), emptyList(), emptyList()))!!
        assertTrue(lemma, words.startsWith("$lemma,") && lemma.length <= 80)
        assertEquals("corto", WordSense.studyMeaning(DictSense("corto", long, emptyList(), emptyList(), emptyList())))
    }

    /** Lo que se guardó cortado sigue siendo «lo que puso la app», y la tarjeta lo lleva entero. */
    @Test
    fun loGuardadoAMediaPalabraSeReconoceYSaleBienEnLaTarjeta() {
        val (entry, sense) = dictionary.entries("어").filter { !it.grammar }.flatMap { e -> dictionary.detail(e)!!.senses.map { e to it } }
            .first { (_, s) -> s.lemma == null && s.definition.orEmpty().length > 90 }
        val before = PeruSpanish.adaptLemma(sense.definition!!).take(80)
        val whole = WordSense.whole(dictionary, "어", before)
        assertTrue(whole, whole.endsWith("…") && whole != before)
        assertEquals(whole, card("어", entry.wordType, before).meaningEs)
        assertEquals("Lo tuyo no se toca", "¡eh!", WordSense.whole(dictionary, "어", "¡eh!"))
        val mine = "un significado larguísimo que escribí yo a mano, con muchas letras, y que la app no puede cambiar"
        assertEquals(mine, WordSense.whole(dictionary, "어", mine))
    }

    @Test
    fun soloSeLeenLosTiposDeNotaConocidos() {
        assertEquals("Word", AnkiDecks.wordField("Maru Korean"))
        assertEquals("Con el nombre que le pone Anki a un repetido", "Word", AnkiDecks.wordField("Maru Korean-1a2b3"))
        assertEquals("Korean", AnkiDecks.wordField("Korean Vocab"))
        for (other in listOf("Maru Korean Sentence", "Korean Sentence", "Basic", "Básico", "")) assertNull(other, AnkiDecks.wordField(other))
    }

    @Test
    fun laVersionDelTipoDeNotaSeLeeEntera() {
        assertEquals(MaruCards.WORD_MODEL_VERSION, MaruCards.layoutVersion(MaruCards.WORD_NOTE_TYPE.css, "maru-model-v"))
        assertEquals(MaruCards.SENTENCE_MODEL_VERSION, MaruCards.layoutVersion(MaruCards.SENTENCE_NOTE_TYPE.css, "maru-sentence-v"))
        assertEquals(30, MaruCards.layoutVersion("/* maru-model-v30 */", "maru-model-v"))
        assertNull(MaruCards.layoutVersion(".card {}", "maru-model-v"))
    }

    @Test
    fun elEspanolSeAgregaSoloALasQueEligesYSoloSiSiguenEnIngles() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val study = StudyRepository(db, StandardCatalog { emptyList() }, dictionary)
            fun card(form: String, es: String?, en: String?) = AnkiImportWord(form, "otro", es, "desconocido", "Evita", AnkiStage.MATURE, en)
            // Como quedaron antes de D-28: el inglés solo.
            for ((form, now) in listOf("동생" to "younger sibling", "모자" to "hat", "제" to "my", "학교" to "escuela", "라디오" to "radio", "의도" to "intention")) {
                study.addManualWord(form, "sustantivo", now, null)
            }
            val cards = listOf(
                card("동생", null, "younger sibling"), card("모자", null, "hat"), card("제", null, "my"), card("학교", null, "school"),
                card("라디오", null, "radio"), card("의도", "intención", "intention"), card("일본", null, "Japan"),
            )
            suspend fun missing() = study.missingSpanish(cards, db.studyDao().allWords())
            val found = missing()
            // 제: no se sabe cuál es. 학교 ya está en español. radio se dice igual. 일본 no está en Estudio.
            assertEquals(setOf("동생", "모자", "의도"), found.map(MissingSpanish::form).toSet())
            assertTrue(found.all { it.both.endsWith(" [${it.now}]") })
            assertEquals("El de tu tarjeta manda", "intención [intention]", found.first { it.form == "의도" }.both)

            suspend fun meaning(form: String) = db.studyDao().findWord(form)!!.meaning
            assertEquals("Mirar no cambia nada", "hat", meaning("모자"))
            val hat = db.studyDao().findWord("모자")!!
            study.updateWord(hat.id, hat.baseForm, hat.type, "gorra", hat.level)
            assertEquals(1, study.addSpanish(found.filter { it.form != "의도" }))
            assertTrue(meaning("동생"), meaning("동생")!!.startsWith("hermano menor") && meaning("동생")!!.endsWith(" [younger sibling]"))
            assertEquals("La cambiaste tú mientras tanto", "gorra", meaning("모자"))
            assertEquals("No la elegiste", "intention", meaning("의도"))
            assertEquals(listOf("의도"), missing().map { it.form })
        } finally {
            db.close()
        }
    }

    /** 외할머니 se guardaba en Estudio como «oehalmeoni, abuela materna» (D-32). */
    @Test
    fun enEstudioNoVaLaPalabraEscritaConNuestrasLetras() {
        fun study(form: String) = WordSense.studyMeaning(dictionary, WordSense.of(dictionary, form, "sustantivo"))
        assertEquals("abuela materna", study("외할머니"))
        assertEquals("cesta, canasta", study("바구니"))
        assertEquals("El de un préstamo es su traducción", "robot, androide, autómata", study("로봇"))
        assertTrue("El de un nombre propio también", study("고구려")!!.startsWith("Goguryeo, "))
        assertEquals("Si no hay otra cosa, se queda", "kimchi", study("김치"))
        // Lo guardado antes sigue siendo «lo que puso la app», y no cambia solo.
        for (saved in listOf("oehalmeoni, abuela materna", "abuela materna")) assertTrue(saved, WordSense.filledByDefault(dictionary, "외할머니", "sustantivo", saved))
        assertEquals("oehalmeoni, abuela materna", WordSense.whole(dictionary, "외할머니", "oehalmeoni, abuela materna"))
    }
}
