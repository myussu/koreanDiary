package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.ai.ReviewStatus
import com.jorge.koreandiary.ai.UsedItemDto
import com.jorge.koreandiary.ai.WorkbookReview
import com.jorge.koreandiary.ai.WorkbookReviewItem
import com.jorge.koreandiary.conversation.Drill
import com.jorge.koreandiary.conversation.DrillResult
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.settings.ExplainOption
import com.jorge.koreandiary.settings.ProviderId
import com.jorge.koreandiary.workbook.WorkbookPractice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lo del workbook acordado con Jorge el 2026-11-30: leer la foto con el modelo más fuerte (y «Probar con …»
 * si falla), practicar las correcciones en voz alta, Kiwi en la revisión y el diccionario antes que la IA.
 */
class WorkbookPracticeTest {

    private fun item(n: String, written: String, status: ReviewStatus, corrected: String? = null, natural: String? = null, x: String = "") =
        WorkbookReviewItem(number = n, written = written, status = status, corrected = corrected, natural = natural, explanation = x)

    @Test
    fun thePhotoIsReadWithTheStrongModelFirst() {
        val gemini = WorkbookPractice.models(ProviderId.GEMINI, geminiReady = true, azureReady = true, explainModel = "gemini-3.8-flash", geminiModel = "gemini-3.5-flash-lite", azureDeployment = "gpt")
        assertEquals(
            listOf(ExplainOption(ProviderId.GEMINI, "gemini-3.8-flash"), ExplainOption(ProviderId.GEMINI, "gemini-3.5-flash-lite"), ExplainOption(ProviderId.AZURE, "gpt")),
            gemini,
        )
        // Con Azure elegido, Azure primero y Gemini (el fuerte) para «Probar con …».
        val azure = WorkbookPractice.models(ProviderId.AZURE, geminiReady = true, azureReady = true, explainModel = "gemini-3.8-flash", geminiModel = "gemini-3.5-flash-lite", azureDeployment = "gpt")
        assertEquals(listOf("Azure", "gemini-3.8-flash", "gemini-3.5-flash-lite"), azure.map { it.label })
        // El mismo modelo para todo: una sola opción, sin «Probar con» el mismo.
        assertEquals(1, WorkbookPractice.models(ProviderId.GEMINI, true, false, "gemini-3.8-flash", "gemini-3.8-flash", "").size)
        assertTrue(WorkbookPractice.models(ProviderId.GEMINI, false, false, "a", "b", "").isEmpty())
    }

    @Test
    fun anErrorFromGeminiReadsAsItsMessageNotItsJson() {
        // Lo que devolvió Gemini con una clave inventada (2026-11-30): el error viene dentro de una lista.
        val body = """[{
          "error": {
            "code": 400,
            "message": "API key not valid. Please pass a valid API key.",
            "status": "INVALID_ARGUMENT",
            "details": [{"@type": "type.googleapis.com/google.rpc.ErrorInfo", "reason": "API_KEY_INVALID"}]
          }
        }]"""
        assertEquals("API key not valid. Please pass a valid API key.", com.jorge.koreandiary.ai.errorMessage(body))
        assertEquals("Quota exceeded", com.jorge.koreandiary.ai.errorMessage("""{"error": {"code": 429, "message": "Quota exceeded"}}"""))
        assertEquals(null, com.jorge.koreandiary.ai.errorMessage("<html>Bad gateway</html>"))
    }

    @Test
    fun kiwiOnlyLooksAtWhatYouWroteWithoutErrors() {
        val review = WorkbookReview(
            listOf(
                item("1", "어제 친구를 만났어요.", ReviewStatus.OK),
                item("2", "학교에 갔어요.", ReviewStatus.FIX, corrected = "학교에 가요."),
                item("3", "주말에 산에 갔어요.", ReviewStatus.NATURAL, natural = "주말에 등산했어요."),
                item("4", "", ReviewStatus.OK),
            ),
            emptyList(),
        )
        assertEquals(listOf("어제 친구를 만났어요.", "주말에 산에 갔어요."), WorkbookPractice.cleanSentences(review))
    }

    @Test
    fun theCorrectionsArePracticedOutLoud() {
        val review = WorkbookReview(
            listOf(
                item("1", "숙제를 하느라고 못 가요.", ReviewStatus.FIX, corrected = "숙제를 하느라고 못 갔어요.", x = "Pasado."),
                item("2", "숙제를 해서 못 갔어요.", ReviewStatus.NATURAL, natural = "숙제하느라 못 갔어요."),
                item("3", "학교에 갔어요.", ReviewStatus.OK),
                // La misma corrección dos veces se practica una vez.
                item("4", "숙제를 하느라고 못 가요", ReviewStatus.FIX, corrected = "숙제를 하느라고 못 갔어요."),
            ),
            emptyList(),
        )
        val items = WorkbookPractice.drill(review)
        assertEquals(2, items.size)
        val fix = items[0]
        assertEquals("숙제를 하느라고 못 갔어요.", fix.target)
        // Lo que tiene que escucharse: la palabra que cambió.
        assertEquals("갔어요.", fix.fix)
        assertEquals("숙제를 하느라고 못 가요.", fix.original)
        assertEquals("Pasado.", fix.explanation)
        assertTrue(items[1].natural)
        assertEquals("숙제하느라 못 갔어요.", items[1].target)
        // Se evalúa como en la conversación: repetir el error no pasa.
        assertEquals(DrillResult.OK, Drill.evaluate(fix, "숙제를 하느라고 못 갔어요"))
        assertNotEquals(DrillResult.OK, Drill.evaluate(fix, "숙제를 하느라고 못 가요"))
    }

    @Test
    fun theChangedPartIsTheWordsThatChanged() {
        assertEquals("를", WorkbookPractice.changedPart("친구 을 만났어요.", "친구 를 만났어요."))
        assertEquals("친구를", WorkbookPractice.changedPart("친구을 만났어요.", "친구를 만났어요."))
        // Si solo se borró algo, las dos palabras que quedaron juntas.
        assertEquals("학교에 가요.", WorkbookPractice.changedPart("저는 학교에 에 가요.", "저는 학교에 가요."))
    }

    @Test
    fun kiwiAddsTheWordsOfYourListThatTheAiDidNotName() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val study = StudyRepository(db, StandardCatalog { emptyList() }, KiwiFixtures.dictionary)
            val dao = db.studyDao()
            val friend = dao.insertWord(Word(baseForm = "친구", type = "sustantivo", meaning = "amigo", source = "import"))
            val meet = dao.insertWord(Word(baseForm = "만나다", type = "verbo", meaning = "encontrarse", source = "import"))
            dao.insertWord(Word(baseForm = "학교", type = "sustantivo", meaning = "escuela", source = "import"))
            val review = WorkbookReview(
                listOf(
                    item("1", "어제 친구를 만났어요.", ReviewStatus.OK),
                    // A corregir: 학교 no cuenta como bien usado aunque esté en tu lista.
                    item("2", "학교에 갔어요.", ReviewStatus.FIX, corrected = "학교에 가요."),
                ),
                emptyList(),
            )
            // La IA nombró 친구 y se olvidó de 만나다.
            val named = listOf(UsedItemDto(itemRef = "w$friend", form = "친구", kind = "sustantivo", correct = true))
            val extra = study.usedByAnalyzer(WorkbookPractice.cleanSentences(review), named, KiwiFixtures.analyzer, KiwiFixtures.dictionary)
            assertEquals(listOf("w$meet"), extra.map { it.itemRef })
            assertTrue(extra.single().correct)
        } finally {
            db.close()
        }
    }

    @Test
    fun printedWordsTakeTheDictionaryMeaningFirst() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val study = StudyRepository(db, StandardCatalog { emptyList() }, KiwiFixtures.dictionary)
            val added = study.registerSeenWords(listOf(UsedItemDto(itemRef = null, form = "미용실", kind = "sustantivo", correct = true, meaning = "lo que dijo la IA")))
            assertEquals(1, added)
            val word = db.studyDao().findWord("미용실")!!
            assertNotEquals("lo que dijo la IA", word.meaning)
            assertTrue(word.meaning.orEmpty().isNotBlank())
        } finally {
            db.close()
        }
    }

    @Test
    fun theListTakesTheSenseTheAiSaidFirst() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val study = StudyRepository(db, StandardCatalog { emptyList() }, KiwiFixtures.dictionary)
            suspend fun saved(form: String, kind: String, said: String): String {
                study.registerSeenWords(listOf(UsedItemDto(itemRef = null, form = form, kind = kind, correct = true, meaning = said)))
                return db.studyDao().findWord(form)!!.meaning.orEmpty()
            }
            // Con una página entera la IA suele poner detrás otros significados de la palabra (D-23).
            assertEquals("té", saved("차", "sustantivo", "té, carro"))
            assertEquals("usar", saved("쓰다", "verbo", "usar, ponerse, escribir").substringBefore(','))
            // Si nada de lo que dijo está en el diccionario, el más común: en tu lista nunca va lo de la IA.
            assertEquals("ojo", saved("눈", "sustantivo", "pestaña"))
        } finally {
            db.close()
        }
    }

    @Test
    fun blankFillingUsesFullSentenceForDrillWithoutCreditingPrintedWordsToFsrs() {
        val review = WorkbookReview(
            listOf(
                WorkbookReviewItem(
                    number = "1",
                    written = "친구을 만나느라고",
                    status = ReviewStatus.FIX,
                    corrected = "친구를 만나느라고",
                    natural = null,
                    explanation = "Después de vocal va 를.",
                    fullSentence = "어제 친구를 만나느라고 숙제를 못 했어요.",
                ),
                WorkbookReviewItem(
                    number = "2",
                    written = "① 가느라고 ② 먹느라고",
                    status = ReviewStatus.FIX,
                    corrected = "① 가느라고 ② 먹으니까",
                    natural = null,
                    explanation = "Usa -으니까.",
                    fullSentence = "① 학교에 가느라고 바빴어요. ② 밥을 먹으니까 기분이 좋아요.",
                ),
            ),
            emptyList(),
        )
        // Kiwi/FSRS sigue mirando solo lo manuscrito, nunca las palabras impresas del libro.
        assertTrue(WorkbookPractice.cleanSentences(review).isEmpty())

        val okBlank = WorkbookReview(
            listOf(
                WorkbookReviewItem(
                    number = "1",
                    written = "만나느라고",
                    status = ReviewStatus.OK,
                    corrected = null,
                    natural = null,
                    explanation = "Bien.",
                    fullSentence = "어제 친구를 만나느라고 숙제를 못 했어요.",
                )
            ),
            emptyList(),
        )
        assertEquals(listOf("만나느라고"), WorkbookPractice.cleanSentences(okBlank))

        val drills = WorkbookPractice.drill(review)
        assertEquals(2, drills.size)
        assertEquals("어제 친구를 만나느라고 숙제를 못 했어요.", drills[0].target)
        assertEquals("친구를", drills[0].fix)
        // De la respuesta multi-parte, la ① no cambió (aunque fullSentence traiga contexto impreso) y no se repite en el drill.
        assertEquals("밥을 먹으니까 기분이 좋아요.", drills[1].target)
        assertEquals("먹으니까", drills[1].fix)
    }

    @Test
    fun partialMarkedCorrectionOnlyDrillsChangedPart() {
        val review = WorkbookReview(
            listOf(
                WorkbookReviewItem(
                    number = "1",
                    written = "① 가느라고 ② 먹느라고",
                    status = ReviewStatus.FIX,
                    corrected = "② 먹으니까",
                    natural = null,
                    explanation = "Usa -으니까 en ②.",
                    fullSentence = "① 학교에 가느라고 바빴어요. ② 밥을 먹으니까 기분이 좋아요.",
                ),
            ),
            emptyList(),
        )
        val drills = WorkbookPractice.drill(review)
        assertEquals(1, drills.size)
        assertEquals("밥을 먹으니까 기분이 좋아요.", drills[0].target)
        assertEquals("먹으니까", drills[0].fix)
    }
}
