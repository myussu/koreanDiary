package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.LexicalIntegrity
import com.jorge.koreandiary.pronunciation.SoundAlike
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas del escudo de integridad léxica (Paquete 1 y Paquete 2) contra el 한국어기초사전 real:
 * evita que errores de escritura o lectura entren a Estudio/Anki y contrasta correcciones de la IA.
 */
class LexicalIntegrityTest {

    private val dictionary = KiwiFixtures.dictionary
    private val soundAlike = SoundAlike(dictionary)
    private val catalog = StandardCatalog { path ->
        when (path) {
            "vocab.tsv" -> listOf(
                "1\t1\t학교\t\t명사\t학교에 가다",
                "2\t2\t강하다\t\t형용사\t마음이 강하다",
                "3\t4\t의도\t\t명사\t의도가 좋다",
            )
            "grammar.tsv" -> listOf(
                "1\t2\t연결어미\t-(으)면서\t\tmientras",
                "2\t3\t연결어미\t-자마자\t\ttan pronto como",
                "3\t2\t표현\t-(으)ㄹ 수 있다\t\tpoder",
            )
            else -> emptyList()
        }
    }

    @Test
    fun checkWordDistinguishesRealWordsTyposConjugationsAndFictionTerms() {
        for (real in listOf("학교", "괜찮다", "설거지", "강하다", "의도", "만나다")) {
            val check = LexicalIntegrity.checkWord(real, dictionary, catalog, soundAlike)
            assertTrue("Palabra real debe verificarse: $real", check.verified)
        }

        // Errores típicos de escritura por oído -> aviso + sugerencia real del diccionario.
        val typo1 = LexicalIntegrity.checkWord("괜찬다", dictionary, catalog, soundAlike)
        assertFalse(typo1.verified)
        assertTrue("Debe sugerir 괜찮다: ${typo1.soundSuggestions}", typo1.soundSuggestions.any { it.entry.form == "괜찮다" })

        val typo2 = LexicalIntegrity.checkWord("설겆이", dictionary, catalog, soundAlike)
        assertFalse(typo2.verified)
        assertTrue("Debe sugerir 설거지: ${typo2.soundSuggestions}", typo2.soundSuggestions.any { it.entry.form == "설거지" })

        val typo3 = LexicalIntegrity.checkWord("몇일", dictionary, catalog, soundAlike)
        assertFalse(typo3.verified)
        assertTrue("Debe sugerir 며칠: ${typo3.soundSuggestions}", typo3.soundSuggestions.any { it.entry.form == "며칠" })

        // Forma conjugada al agregar en Estudio -> sugiere forma base.
        val conjugated = LexicalIntegrity.checkWord("먹었어요", dictionary, catalog, soundAlike)
        assertFalse(conjugated.verified)
        assertTrue("Debe sugerir forma base 먹다: ${conjugated.baseFormSuggestions}", "먹다" in conjugated.baseFormSuggestions)

        // Jerga de ficción o palabra inexistente -> no verificada.
        val fiction = LexicalIntegrity.checkWord("헬레틱", dictionary, catalog, soundAlike)
        assertFalse(fiction.verified)
        val gibberish = LexicalIntegrity.checkWord("갥뷁", dictionary, catalog, soundAlike)
        assertFalse(gibberish.verified)
    }

    @Test
    fun checkGrammarAcceptsValidPatternsAndFlagsTypos() {
        for (valid in listOf("-(으)면서", "V-자마자", "-(으)ㄹ 수 있다", "N 때문에", "-느라고", "하도 A/V-아서/어서")) {
            assertTrue("Gramática real debe verificarse: $valid", LexicalIntegrity.checkGrammar(valid, dictionary, catalog).verified)
        }
        for (typo in listOf("-(으)면셔", "V-자마쟈", "-갥뷁")) {
            assertFalse("Gramática mal escrita debe marcarse: $typo", LexicalIntegrity.checkGrammar(typo, dictionary, catalog).verified)
        }
    }

    @Test
    fun workbookAnkiProposalsNeverPreselectUnverifiedWordsAndKeepStudyCardClean() {
        val hints = WorkbookParser.parseHints(
            """{"ejercicios": [],
                "vocab": [
                    {"f": "학교", "t": "n", "s": "escuela", "en": "school"},
                    {"f": "설겆이", "t": "n", "s": "lavar platos", "en": "washing dishes"},
                    {"f": "갥뷁", "t": "n", "s": "raro", "en": "weird"}
                ],
                "gram": []}""",
        )
        val words = WorkbookCards.words(hints, dictionary, catalog, analyzer = null, source = "Workbook 4A", month = "2026-12")
        assertEquals(3, words.size)

        assertTrue(words[0].verified)
        assertTrue(words[0].preselected)

        assertFalse("OCR con falta (설겆이) no debe verificarse", words[1].verified)
        assertFalse("OCR con falta no debe venir preseleccionado para Anki", words[1].preselected)

        assertFalse(words[2].verified)
        assertFalse(words[2].preselected)

        val manualTypo = WorkbookCards.manualWord("괜찬다", "", hints, null, dictionary, catalog, null, "Workbook", "2026-12")!!
        assertFalse("Alta manual con falta debe quedar como no verificada", manualTypo.verified)

        val manualConjugated = WorkbookCards.manualWord("강한", "strong", hints, null, dictionary, catalog, null, "Workbook", "2026-12")!!
        assertEquals("강하다", manualConjugated.card.word)
        assertTrue(manualConjugated.verified)

        // Tarjeta desde Estudio: significado español solo en MeaningEs para no duplicarlo en el reverso de Maru.
        val studyCard = WorkbookCards.studyWordCard("학교", "sustantivo", "escuela", "1급", "학교에 가요.", dictionary, catalog, null, "2026-12")
        assertEquals("", studyCard.meaningEn)
        assertEquals("escuela", studyCard.meaningEs)
    }

    @Test
    fun auditSentenceHasNoFalsePositivesOnNaturalKoreanAndFlagsUnknownTokens() {
        val cleanSentences = listOf(
            "어제 친구를 만나서 밥을 먹었어요.",
            "숙제를 하느라고 못 갔어요.",
            "3시에 카페에서 커피를 마실 거예요.",
            "집에 가자마자 잤어요.",
            "한국어공부를 열심히 해봤어요.",
            "날씨가 더울텐데 물을 많이 마시세요.",
            "V-자마자 — 집에 가자마자 잤어요.",
            "에서",
            "친구를",
            "갔어요",
        )
        for (s in cleanSentences) {
            val audit = LexicalIntegrity.auditSentence(s, dictionary, catalog, analyzer = null, soundAlike = soundAlike)
            assertFalse("No debe dar falso positivo en «$s»: ${audit.unknownTokens}", audit.hasWarnings)
        }

        val typoSentence = LexicalIntegrity.auditSentence("어제 설겆이를 했어요.", dictionary, catalog, analyzer = null, soundAlike = soundAlike)
        assertTrue("Debe avisar por 설겆이를", typoSentence.hasWarnings)
        assertEquals(listOf("설겆이를"), typoSentence.unknownTokens.map { it.surface })
        assertTrue(
            "Debe sugerir 설거지 aunque lleve partícula 를",
            typoSentence.unknownTokens.first().suggestions.any { it.entry.form == "설거지" },
        )

        val bogusSentence = LexicalIntegrity.auditSentence("오늘 갥뷁을 먹었어요.", dictionary, catalog, analyzer = null, soundAlike = soundAlike)
        assertTrue(bogusSentence.hasWarnings)
        assertEquals(listOf("갥뷁을"), bogusSentence.unknownTokens.map { it.surface })
    }

    @Test
    fun studyRepositoryFindsUnverifiedWordsInExistingList() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>()
            .setDriver(BundledSQLiteDriver())
            .build()
        try {
            val repo = StudyRepository(db, catalog, dictionary)
            val ok1 = db.studyDao().insertWord(Word(baseForm = "학교", type = "sustantivo", meaning = "escuela", level = "1급", source = "import"))
            val ok2 = db.studyDao().insertWord(Word(baseForm = "의도", type = "sustantivo", meaning = "intención", level = "4급", source = "anki"))
            val bad1 = db.studyDao().insertWord(Word(baseForm = "이난", type = "sustantivo", meaning = "error", level = "desconocido", source = "diario"))
            val bad2 = db.studyDao().insertWord(Word(baseForm = "헬레틱", type = "sustantivo", meaning = "ficción", level = "desconocido", source = "anki"))

            val unverified = repo.unverifiedWordIds(db.studyDao().allWords())
            assertFalse(ok1 in unverified)
            assertFalse(ok2 in unverified)
            assertTrue(bad1 in unverified)
            assertTrue(bad2 in unverified)
        } finally {
            db.close()
        }
    }
}
