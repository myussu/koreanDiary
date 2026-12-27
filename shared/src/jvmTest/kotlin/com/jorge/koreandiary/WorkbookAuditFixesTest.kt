package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.ReviewStatus
import com.jorge.koreandiary.ai.UsedItemDto
import com.jorge.koreandiary.ai.WorkbookExercise
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.ai.WorkbookReviewItem
import com.jorge.koreandiary.anki.SentenceEdit
import com.jorge.koreandiary.anki.WordEdit
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.ItemRef
import com.jorge.koreandiary.data.ItemSource
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.EventKind
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.sync.DrivePage
import com.jorge.koreandiary.sync.DriveUser
import com.jorge.koreandiary.sync.StudyDrive
import com.jorge.koreandiary.sync.StudyEdit
import com.jorge.koreandiary.sync.StudyExchange
import com.jorge.koreandiary.sync.StudyLevels
import com.jorge.koreandiary.sync.synchronizeStudy
import com.jorge.koreandiary.workbook.WorkbookPractice
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import com.jorge.koreandiary.workbook.LessonContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas de regresión de la auditoría de Workbook:
 * - FSRS limpio sin lluvia de SUGGESTED_UNUSED, fuente WORKBOOK, significado del diccionario y «Por revisar».
 * - Re-revisión incremental (página 2) y reemplazo de repaso (`replaceReview`) con sincronización por Drive.
 * - Emparejamiento de ejercicios con números repetidos entre secciones/páginas.
 * - Integridad y ediciones de tarjetas de palabra y oración en WorkbookCards.
 */
class WorkbookAuditFixesTest {

    private fun newDb(): AppDatabase =
        Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()

    @Test
    fun workbookUsageSkipsUnusedSpamUsesWorkbookSourceAndDictionaryMeaning() = runBlocking {
        val db = newDb()
        try {
            val study = StudyRepository(db, StandardCatalog { emptyList() }, KiwiFixtures.dictionary)
            // Paso 1: 4 palabras impresas en la página.
            study.registerSeenWords(
                listOf(
                    UsedItemDto(null, "미용실", "sustantivo", true, "salón"),
                    UsedItemDto(null, "도서관", "sustantivo", true, "biblio"),
                    UsedItemDto(null, "약속", "sustantivo", true, "cita"),
                    UsedItemDto(null, "숙제", "sustantivo", true, "tarea"),
                )
            )
            val suggested = study.annotate(
                grammar = emptyList(),
                words = listOf("미용실" to "", "도서관" to "", "약속" to "", "숙제" to ""),
            ).mapNotNull { it.ref }.toSet()

            // Paso 2: solo usó 미용실 (impresa), descubrió 우산 (nueva) y tuvo una lectura inventada 갥뷁.
            val summary = study.applyWorkbookUsage(
                sessionId = 100L,
                used = listOf(
                    UsedItemDto(null, "미용실", "sustantivo", true, "salón"),
                    UsedItemDto(null, "우산", "sustantivo", true, "significado de la IA"),
                    UsedItemDto(null, "갥뷁", "sustantivo", true, "inventada"),
                ),
                suggested = suggested,
                now = 1_000_000L,
            )
            assertEquals(2, summary.reviewed)
            assertEquals(1, summary.newWords)
            assertEquals(1, summary.pending)

            // Cero eventos SUGGESTED_UNUSED para las 3 palabras impresas que no usó.
            val allEvents = db.syncDao().events()
            assertTrue("No debe crear SUGGESTED_UNUSED en workbook", allEvents.none { it.kind == EventKind.SUGGESTED_UNUSED })
            assertEquals(2, allEvents.size)
            assertTrue(allEvents.all { it.originPage == StudyRepository.workbookOrigin(100L) && it.pageId == null })

            // La palabra nueva entra con fuente WORKBOOK y significado del diccionario (no de la IA).
            val umbrella = db.studyDao().findWord("우산")!!
            assertEquals(ItemSource.WORKBOOK, umbrella.source)
            assertNotEquals("significado de la IA", umbrella.meaning)
            assertTrue(umbrella.meaning.orEmpty().isNotBlank())

            // Panel «Repasado · N» recibe exactamente los ítems de esta sesión.
            val observed = study.observeWorkbookReviews(100L).first()
            assertEquals(setOf("미용실", "우산"), observed.map { it.label }.toSet())
            assertTrue(study.hasWorkbookEvents(100L))
        } finally {
            db.close()
        }
    }

    @Test
    fun workbookIncrementalRereviewAddsNewPageWithoutDoubleCounting() = runBlocking {
        val db = newDb()
        try {
            val study = StudyRepository(db, StandardCatalog { emptyList() }, KiwiFixtures.dictionary)
            val s1 = study.applyWorkbookUsage(
                sessionId = 101L,
                used = listOf(
                    UsedItemDto(null, "친구", "sustantivo", true),
                    UsedItemDto(null, "만나다", "verbo", true),
                ),
                suggested = emptySet(),
                now = 1_000_000L,
                replaceReview = false,
            )
            assertEquals(2, s1.reviewed)

            // El estudiante agrega página 2 y pulsa «Revisar otra vez» sin marcar reemplazo.
            val s2 = study.applyWorkbookUsage(
                sessionId = 101L,
                used = listOf(
                    UsedItemDto(null, "친구", "sustantivo", true),
                    UsedItemDto(null, "만나다", "verbo", true),
                    UsedItemDto(null, "도서관", "sustantivo", true),
                ),
                suggested = emptySet(),
                now = 2_000_000L,
                replaceReview = false,
            )
            assertEquals("Solo cuenta la palabra nueva de la página 2", 1, s2.reviewed)

            val friendId = db.studyDao().findWord("친구")!!.id
            val libId = db.studyDao().findWord("도서관")!!.id
            assertEquals(1, db.memoryDao().get(ItemType.WORD, friendId)!!.reps)
            assertEquals(1, db.memoryDao().get(ItemType.WORD, libId)!!.reps)
            assertEquals(3, study.observeWorkbookReviews(101L).first().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun workbookReplaceReviewUndoesBadReadingRecalculatesFsrsAndPreservesPrintedVocab() = runBlocking {
        val db = newDb()
        try {
            val study = StudyRepository(db, StandardCatalog { emptyList() }, KiwiFixtures.dictionary)
            val schoolId = db.studyDao().insertWord(Word(baseForm = "학교", type = "sustantivo", meaning = "escuela", source = ItemSource.IMPORT))
            // Un repaso previo fuera de esta sesión del workbook (p. ej. otro día).
            study.applyUsage(
                used = listOf(UsedItemDto("w$schoolId", "학교", "sustantivo", true)),
                suggested = emptySet(),
                now = 1_000_000L,
                pageId = null,
            )
            // Vocabulario impreso del paso 1.
            study.registerSeenWords(listOf(UsedItemDto(null, "미용실", "sustantivo", true)))

            // Primera foto borrosa: falso fallo en 학교, palabra espuria 우산 y acierto en 미용실.
            study.applyWorkbookUsage(
                sessionId = 200L,
                used = listOf(
                    UsedItemDto(null, "학교", "sustantivo", false),
                    UsedItemDto(null, "우산", "sustantivo", true),
                    UsedItemDto(null, "미용실", "sustantivo", true),
                ),
                suggested = emptySet(),
                now = 2_000_000L,
                replaceReview = false,
            )
            assertEquals(1, db.memoryDao().get(ItemType.WORD, schoolId)!!.lapses)
            assertNotNull(db.studyDao().findWord("우산"))

            // Segunda foto nítida con replaceReview = true: solo 학교 bien.
            study.applyWorkbookUsage(
                sessionId = 200L,
                used = listOf(UsedItemDto(null, "학교", "sustantivo", true)),
                suggested = emptySet(),
                now = 3_000_000L,
                replaceReview = true,
                protectedWords = setOf("미용실"),
            )
            val schoolState = db.memoryDao().get(ItemType.WORD, schoolId)!!
            assertEquals("El falso fallo de la foto borrosa se revirtió", 0, schoolState.lapses)
            assertEquals(2, schoolState.reps)
            assertNull("La palabra espuria creada solo por la mala lectura se limpia", db.studyDao().findWord("우산"))
            val salon = db.studyDao().findWord("미용실")
            assertNotNull("El vocabulario impreso del paso 1 se conserva", salon)
            assertNull("La memoria de 미용실 queda limpia al no haberse usado en la revisión real", db.memoryDao().get(ItemType.WORD, salon!!.id))
        } finally {
            db.close()
        }
    }

    @Test
    fun workbookOriginEventsSyncThroughDriveAndPropagateReplacement() = runBlocking {
        val phoneDb = newDb()
        val pcDb = newDb()
        try {
            val drive = FakeMemoryDrive()
            val phoneStudy = StudyRepository(phoneDb, StandardCatalog { emptyList() }, KiwiFixtures.dictionary)
            val pcStudy = StudyRepository(pcDb, StandardCatalog { emptyList() }, KiwiFixtures.dictionary)
            val phoneEx = StudyExchange(phoneDb, "phone-1", { StudyLevels("4A", "4A") }, {})
            val pcEx = StudyExchange(pcDb, "pc-1", { StudyLevels("4A", "4A") }, {})

            phoneStudy.applyWorkbookUsage(
                sessionId = 300L,
                used = listOf(UsedItemDto(null, "약속", "sustantivo", false)),
                suggested = emptySet(),
                now = 1_000_000L,
            )
            synchronizeStudy(phoneEx, drive)
            synchronizeStudy(pcEx, drive)

            val pcWord = pcDb.studyDao().findWord("약속")!!
            assertEquals(1, pcDb.memoryDao().get(ItemType.WORD, pcWord.id)!!.lapses)
            assertTrue(pcStudy.hasWorkbookEvents(300L))

            // El celular reemplaza el repaso con acierto y vuelve a sincronizar.
            phoneStudy.applyWorkbookUsage(
                sessionId = 300L,
                used = listOf(UsedItemDto(null, "약속", "sustantivo", true)),
                suggested = emptySet(),
                now = 2_000_000L,
                replaceReview = true,
            )
            synchronizeStudy(phoneEx, drive)
            synchronizeStudy(pcEx, drive)

            val pcWordAfter = pcDb.studyDao().findWord("약속")!!
            val pcStateAfter = pcDb.memoryDao().get(ItemType.WORD, pcWordAfter.id)!!
            assertEquals("PC debe recalcular sin el falso fallo borrado", 0, pcStateAfter.lapses)
            assertEquals(1, pcStateAfter.reps)
        } finally {
            phoneDb.close()
            pcDb.close()
        }
    }

    @Test
    fun matchReviewsHandlesDuplicateNumbersAcrossPagesAndNormalizesPunctuation() {
        fun ex(n: String) = WorkbookExercise(number = n, ask = "ej $n", hints = emptyList(), answer = "")
        fun rev(n: String, w: String) = WorkbookReviewItem(n, w, ReviewStatus.OK, null, null, "")

        val exercises = listOf(ex("1"), ex("2"), ex("1"), ex("2"), ex("(3)"))
        val items = listOf(
            rev("1", "bloque A - 1"),
            rev("2", "bloque A - 2"),
            rev("1", "bloque B - 1"),
            rev("3", "bloque B - 3"),
            rev("99", "extra"),
        )
        val matched = WorkbookPractice.matchReviews(exercises, items)
        assertEquals("bloque A - 1", matched.byExerciseIndex[0]?.written)
        assertEquals("bloque A - 2", matched.byExerciseIndex[1]?.written)
        assertEquals("bloque B - 1", matched.byExerciseIndex[2]?.written)
        assertNull(matched.byExerciseIndex[3])
        assertEquals("bloque B - 3", matched.byExerciseIndex[4]?.written)
        assertEquals(listOf("extra"), matched.unmatched.map { it.written })
    }

    @Test
    fun workbookCardsWordsAppliesSentenceEditsRejectsUnrelatedSentenceAndSupportsWordEdits() {
        val hints = WorkbookParser.parseHints(
            """{"ejercicios": [{"n": "1", "e": "x", "p": [], "r": "학교에 가요.", "rt": "I go to school."}],
                "vocab": [
                    {"f": "학교", "t": "n", "s": "escuela", "en": "school", "o": "학교에 가요.", "ot": "I go to school."},
                    {"f": "강하다", "t": "a", "s": "fuerte", "en": "strong", "o": "오늘 날씨가 좋아요.", "ot": "Weather is nice."},
                    {"f": "줄이다", "t": "v", "s": "reducir", "en": "", "o": "비용을 줄였어요.", "ot": "I reduced costs."}
                ]}"""
        )
        val sentenceEdits = mapOf(
            "s:" + WorkbookCards.normalized("학교에 가요.") to SentenceEdit("오늘 학교에 일찍 가요.", "I go to school early today.")
        )
        val wordEdits = mapOf(
            "w:강하다" to WordEdit("to be strong", "책임감이 강해요.", "They have a strong sense of responsibility.")
        )
        val words = WorkbookCards.words(
            hints = hints,
            dictionary = KiwiFixtures.dictionary,
            catalog = null,
            analyzer = null,
            source = "Workbook 4A",
            month = "2026-12",
            edits = sentenceEdits,
            wordEdits = wordEdits,
        )
        val byForm = words.associateBy { it.card.word }

        // 1. La tarjeta de palabra recoge la edición de la oración.
        assertEquals("오늘 학교에 일찍 가요.", byForm.getValue("학교").card.sentence)
        assertEquals("I go to school early today.", byForm.getValue("학교").card.translation)
        assertFalse(byForm.getValue("학교").edited)

        // 2. Sin WordEdit, una oración única ajena NO se adjunta (D-14).
        val noCustom = WorkbookCards.words(hints, KiwiFixtures.dictionary, null, null, "Workbook 4A", "2026-12")
            .associateBy { it.card.word }
        assertEquals("No debe adjuntar oración ajena que no contiene 강하다", "", noCustom.getValue("강하다").card.sentence)
        assertEquals("", noCustom.getValue("강하다").card.translation)

        // 3. Con WordEdit sí aplica el inglés y oración editados manualmente y marca edited = true.
        val editedStrong = byForm.getValue("강하다")
        assertTrue(editedStrong.edited)
        assertEquals("to be strong", editedStrong.card.meaningEn)
        assertEquals("책임감이 강해요.", editedStrong.card.sentence)
        assertEquals("강해요", editedStrong.card.surface)

        // 4. Si el inglés de la IA vino vacío, se aprovecha `verb_en.tsv` offline si está cargado.
        val expectedOffline = KiwiFixtures.dictionary.englishGloss("줄이다").orEmpty()
        assertEquals(expectedOffline, byForm.getValue("줄이다").card.meaningEn)
    }

    /**
     * La IA a veces nombra lo mismo dos veces, bien en un ejercicio y mal en otro. Antes valía la primera
     * y el fallo se perdía: la palabra quedaba como acertada en el repaso.
     */
    @Test
    fun anItemListedTwiceCountsOnceAndTheFailureWins() = runBlocking {
        val db = newDb()
        try {
            val study = StudyRepository(db, StandardCatalog { emptyList() }, KiwiFixtures.dictionary)
            val review = WorkbookParser.parseReview(
                """{"rev": [{"n": "1", "w": "친구를 만났어요", "s": "ok", "c": null, "nat": null, "o": "친구를 만났어요.", "x": "x", "tr": "I met a friend."},
                            {"n": "2", "w": "친구을 만났어요", "s": "fix", "c": "친구를 만났어요", "nat": null, "o": "친구를 만났어요.", "x": "x", "tr": "I met a friend."}],
                    "usados": [{"f": "친구", "t": "n", "ok": true}, {"f": "만나다", "t": "v", "ok": true}, {"f": "친구", "t": "n", "ok": false}]}"""
            )
            val summary = study.applyWorkbookUsage(sessionId = 200L, used = review.used, suggested = emptySet(), now = 1_000_000L)
            assertEquals("Cada palabra cuenta una vez", 2, summary.reviewed)
            assertEquals(2, summary.newWords)
            val ratings = db.syncDao().events().associate { e -> db.studyDao().wordsByIds(listOf(e.itemId)).single().baseForm to e.rating }
            assertEquals(mapOf("친구" to 1, "만나다" to 3), ratings)

            // En el orden contrario y con la palabra ya en tu lista: igual, y como fallo (no como nueva).
            val again = listOf(UsedItemDto(null, "만나다", "verbo", false), UsedItemDto(null, "만나다", "verbo", true))
            study.applyWorkbookUsage(sessionId = 201L, used = again, suggested = emptySet(), now = 2_000_000L)
            val last = db.syncDao().events().single { it.originPage == StudyRepository.workbookOrigin(201L) }
            assertEquals(1, last.rating)
            assertEquals(EventKind.INCORRECT, last.kind)
        } finally {
            db.close()
        }
    }

    @Test
    fun workbookPromptsAskForEachItemOnce() {
        val exercise = WorkbookExercise("1", "Completa", emptyList(), "")
        listOf(Prompts.workbookReview("4A", 4, listOf(exercise)), Prompts.workbookDirectReview("4A", 4, emptyList())).forEach { prompt ->
            assertTrue(prompt.contains("una vez cada cosa"))
            assertTrue(prompt.contains("false si lo usó mal en alguna respuesta"))
        }
    }

    @Test
    fun promptsInstructUniqueMultiPageExerciseNumbers() {
        val hintsPrompt = Prompts.workbookHints("4A", 4, emptyList(), LessonContext.Studied(), pageCount = 2)
        assertTrue(hintsPrompt.contains("prefijo corto"))
        val reviewPrompt = Prompts.workbookReview("4A", 4, listOf(WorkbookExercise("1-1", "Completa", emptyList(), "")), pageCount = 2)
        assertTrue(reviewPrompt.contains("exactamente el mismo código \"n\""))
    }

    @Test
    fun directReviewPromptFixedResponseParserAndCardsWorkInOneCall() {
        val prompt = Prompts.workbookDirectReview("4A", 4, listOf("-다는 것이다", "-다는 점이다"), pageCount = 2)
        assertTrue(prompt.contains(Prompts.SPANISH))
        assertTrue(prompt.contains("ya resueltas de un libro de coreano"))
        assertTrue(prompt.contains("ignora lo que escribió a mano"))

        val raw = com.jorge.koreandiary.ai.FixedResponses.answer(prompt)
        val parsed = WorkbookParser.parseDirectReview(raw)
        assertEquals(2, parsed.review.items.size)
        assertEquals(2, parsed.hints.exercises.size)
        assertTrue("Modo directo no inventa pistas ni respuestas modelo", parsed.hints.exercises.all { it.hints.isEmpty() && it.answer.isEmpty() })
        assertEquals(listOf("-다는 것이다", "-다는 점이다"), parsed.hints.grammar.filter { it.focus }.map { it.form })
        assertEquals(listOf("미용실"), parsed.hints.vocab.map { it.form })
        assertEquals(3, parsed.hints.unit)

        // Las tarjetas de Anki y el drill funcionan sin paso previo de pistas y sin marcar «staleHints».
        assertFalse(WorkbookCards.hintsLackCardData(parsed.hints))
        assertFalse(WorkbookCards.reviewLacksCardData(parsed.review))
        val words = WorkbookCards.words(parsed.hints, KiwiFixtures.dictionary, null, null, "Workbook 4A · unidad 3", "2026-12")
        val sentences = WorkbookCards.sentences(parsed.hints, parsed.review, listOf("-다는 것이다"), KiwiFixtures.dictionary, null, "Workbook 4A · unidad 3", "2026-12")
        assertEquals(listOf("미용실"), words.map { it.card.word })
        assertEquals(2, sentences.size)
        assertEquals(1, WorkbookPractice.drill(parsed.review).size)
    }

    private class FakeMemoryDrive : StudyDrive {
        private val batches = mutableListOf<List<StudyEdit>>()
        override fun user() = DriveUser("u1", "jorge@example.com")
        override fun startCursor() = batches.size.toString()
        override fun files(page: String?) = DrivePage(batches.indices.map { it.toString() }, null, batches.size.toString())
        override fun changes(cursor: String): DrivePage {
            val from = cursor.toInt()
            return DrivePage((from until batches.size).map { it.toString() }, null, batches.size.toString())
        }
        override fun read(id: String) = batches[id.toInt()]
        override fun upload(edits: List<StudyEdit>) {
            batches += edits
        }
    }
}
