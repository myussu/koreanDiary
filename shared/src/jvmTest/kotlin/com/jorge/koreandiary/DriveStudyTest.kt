package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.data.db.*
import com.jorge.koreandiary.scene.SceneData
import com.jorge.koreandiary.scene.SceneIdea
import com.jorge.koreandiary.srs.Fsrs
import com.jorge.koreandiary.sync.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class DriveStudyTest {
    private class Device(id: String) : AutoCloseable {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        var levels = StudyLevels("3A", "base,3A")
        val exchange = StudyExchange(db, id, { levels }, { levels = it })
        suspend fun word(form: String, id: Long = 0) = db.studyDao().insertWord(Word(id, form, "verbo", source = "diario"))
        suspend fun rate(id: Long, at: Long, grade: Int, guid: String, page: Long? = null) = db.memoryDao().insertEvent(
            ReviewEvent(itemType = ItemType.WORD, itemId = id, at = at, kind = EventKind.QUICK_REVIEW, rating = grade, pageId = page, syncId = guid))
        override fun close() = db.close()
    }

    private class Cloud : StudyDrive {
        val batches = mutableListOf<List<StudyEdit>>()
        var failAfterUpload = false
        var owner = "user1"
        var expireCursor = false
        override fun user() = DriveUser(owner, "test@example.org")
        override fun startCursor() = batches.size.toString()
        override fun files(page: String?) = DrivePage(batches.indices.map(Int::toString).reversed(), null)
        override fun changes(cursor: String): DrivePage {
            if (expireCursor) { expireCursor = false; throw DriveFailure(410, "vencido") }
            return DrivePage((cursor.toInt() until batches.size).map(Int::toString), null, batches.size.toString())
        }
        override fun read(id: String) = batches[id.toInt()].map { StudyEdit.decode(it.encode()) }
        override fun upload(edits: List<StudyEdit>) {
            batches += edits
            if (failAfterUpload) { failAfterUpload = false; throw IOException("respuesta perdida") }
        }
    }

    @Test fun copiesAndIndependentOfflineReviewsConvergeAfterALostResponse() = runBlocking {
        Device("phone-a").use { phone -> Device("desktop-b").use { pc ->
            val cloud = Cloud()
            val phoneWord = phone.word("먹다", 7)
            val pcWord = pc.word("먹다", 14)
            pc.word("가다", 7)
            val shared = 900L
            val next = shared + Fsrs.DAY_MS
            phone.rate(phoneWord, shared, 3, "legacy-common")
            pc.rate(pcWord, shared, 3, "legacy-common")
            pc.levels = StudyLevels("4A", "4A")
            cloud.failAfterUpload = true
            val failure = runCatching { synchronizeStudy(phone.exchange, cloud) }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertTrue(phone.exchange.outgoing().isNotEmpty())
            // Dos intentos auténticos a la misma hora. Un reenvío del primero sí debe deduplicarse.
            phone.rate(phoneWord, next, 1, "attempt-a")
            pc.rate(pcWord, next, 4, "attempt-b")
            synchronizeStudy(pc.exchange, cloud)
            synchronizeStudy(phone.exchange, cloud)
            cloud.expireCursor = true
            synchronizeStudy(pc.exchange, cloud)
            synchronizeStudy(phone.exchange, cloud)
            assertEquals(3, phone.db.syncDao().events().size)
            assertEquals(3, pc.db.syncDao().events().size)
            val a = phone.db.memoryDao().get(ItemType.WORD, phoneWord)!!
            val b = pc.db.memoryDao().get(ItemType.WORD, pcWord)!!
            assertEquals(a.copy(itemId = pcWord), b)
            val first = Fsrs.review(null, Fsrs.Rating.GOOD, shared)
            val second = Fsrs.review(first.memory, Fsrs.Rating.AGAIN, next)
            assertEquals(Fsrs.review(second.memory, Fsrs.Rating.EASY, next).dueAt, a.dueAt)
            assertEquals(phone.levels, pc.levels)
            assertEquals("3A", pc.levels.level)
            assertTrue(pc.exchange.outgoing().isEmpty())
            val count = cloud.batches.size
            synchronizeStudy(pc.exchange, cloud)
            assertEquals(count, cloud.batches.size)
            cloud.owner = "otra"
            assertTrue(runCatching { synchronizeStudy(pc.exchange, cloud) }.isFailure)
            assertEquals(count, cloud.batches.size)
        } }
    }

    @Test fun savedSceneAndDailySuggestionsArePortableWithoutSendingTheDiary() = runBlocking {
        Device("phone-a").use { phone -> Device("desktop-b").use { pc ->
            val cloud = Cloud()
            val date = "2026-11-29"
            val a = phone.word("가다", 10)
            val b = pc.word("가다", 22)
            suspend fun scene(d: Device, text: String): Long {
                val entry = d.db.diaryDao().insertEntry(DiaryEntry(date = date, createdAt = 100))
                return d.db.diaryDao().insertPage(DiaryPage(entryId = entry, createdAt = 101, updatedAt = 101, kind = PageKind.SCENE,
                    syncId = "page-old", confirmedText = text, suggestedItems = if (d === phone) "word:$a,stdgrammar:17" else "",
                    sceneJson = SceneData(newGrammar = if (d === phone) listOf(17) else emptyList(), ideas = listOf(SceneIdea(text, 1))).toJson()))
            }
            val aPage = scene(phone, "privado-android")
            val bPage = scene(pc, "privado-windows")
            phone.rate(a, 55, 3, "r", aPage)
            synchronizeStudy(phone.exchange, cloud)
            synchronizeStudy(pc.exchange, cloud)
            assertEquals("word:$b,stdgrammar:17", pc.db.diaryDao().page(bPage)!!.suggestedItems)
            assertEquals(listOf(17), pc.exchange.dailySelection(PageKind.SCENE, date)!!.newGrammar)
            assertEquals("privado-windows", pc.db.diaryDao().page(bPage)!!.confirmedText)
            assertEquals("privado-windows", SceneData.parse(pc.db.diaryDao().page(bPage)!!.sceneJson).ideas.single().text)
            assertEquals(bPage, pc.db.syncDao().events().single().pageId)
            assertFalse(cloud.batches.flatten().joinToString().contains("privado-"))
        } }
    }

    @Test fun deletedWordsStayDeletedAndOutOfOrderBatchesRestoreTheRating() = runBlocking {
        Device("phone-a").use { phone -> Device("desktop-b").use { pc ->
            val cloud = Cloud()
            val id = phone.word("있다")
            phone.rate(id, 100, 4, "r")
            synchronizeStudy(phone.exchange, cloud)
            val batch = cloud.batches.single()
            pc.exchange.reconcile(batch.filter { it.key.startsWith("event/") })
            pc.exchange.reconcile(batch.filterNot { it.key.startsWith("event/") })
            assertEquals(1, pc.db.syncDao().events().size)
            phone.db.memoryDao().deleteEvents(ItemType.WORD, id)
            phone.db.memoryDao().deleteState(ItemType.WORD, id)
            phone.db.studyDao().deleteWord(id)
            synchronizeStudy(phone.exchange, cloud)
            synchronizeStudy(pc.exchange, cloud)
            pc.exchange.reconcile(batch)
            assertNull(pc.db.studyDao().findWord("있다"))
            assertTrue(pc.db.syncDao().events().isEmpty())
        } }
    }

    /**
     * Estudio entero entre el celular y la PC: la lista (palabras, gramática y «Por revisar»), el nivel,
     * la prueba de vocabulario y lo que se repasa en cualquiera de los dos, con la app real de cada lado
     * (`StudyRepository`): el repaso rápido, «Ya lo sé», «Corregir» y «Quitar de mi lista».
     */
    @Test fun theWholeStudyScreenTravelsBothWays() = runBlocking {
        Device("phone-a").use { phone -> Device("desktop-b").use { pc ->
            val cloud = Cloud()
            val catalog = com.jorge.koreandiary.data.standard.StandardCatalog { emptyList() }
            val onPhone = com.jorge.koreandiary.data.StudyRepository(phone.db, catalog)
            val onPc = com.jorge.koreandiary.data.StudyRepository(pc.db, catalog)
            suspend fun sync() {
                synchronizeStudy(phone.exchange, cloud)
                synchronizeStudy(pc.exchange, cloud)
                synchronizeStudy(phone.exchange, cloud)
            }
            // El celular trae todo; la PC empieza vacía, con el nivel de fábrica y sin prueba.
            phone.word("먹다")
            phone.word("이난")
            phone.db.studyDao().insertGrammar(GrammarPoint(unit = 4, level = "3A", pattern = "-(으)면서",
                variants = "-으면서 | -면서", appliesTo = "V", meaning = "a la vez que", source = "import"))
            phone.db.studyDao().insertPendingWord(PendingWord(baseForm = "설겆이", type = "sustantivo", meaning = null, pageId = null, createdAt = 50))
            val firstTest = com.jorge.koreandiary.progress.VocabTest(1_000, mapOf(1 to 1f, 2 to 0.8f, 3 to 0.4f), listOf("가구", "경치")).encode()
            phone.levels = StudyLevels("4A", "base,4A", firstTest)
            sync()
            assertEquals(listOf("먹다", "이난"), pc.db.studyDao().allWords().map { it.baseForm }.sorted())
            val grammar = pc.db.studyDao().allGrammar().single()
            assertEquals("-(으)면서", grammar.pattern)
            assertEquals("a la vez que", grammar.meaning)
            assertEquals(4, grammar.unit)
            assertEquals("설겆이", pc.db.syncDao().pendingWords().single().baseForm)
            assertEquals(StudyLevels("4A", "base,4A", firstTest), pc.levels)

            // En la PC: el repaso rápido, «Ya lo sé» de la gramática, «Corregir» una palabra y descartar la pendiente.
            val eat = pc.db.studyDao().findWord("먹다")!!.id
            onPc.applyQuickReview(com.jorge.koreandiary.data.ItemRef(ItemType.WORD, eat).code, Fsrs.Rating.GOOD, 5_000)
            onPc.addStandard(com.jorge.koreandiary.data.ItemRef(ItemType.GRAMMAR, grammar.id), known = true, now = 6_000)
            assertEquals(com.jorge.koreandiary.data.WordFix.RENAMED, onPc.correctWord(pc.db.studyDao().findWord("이난")!!.id, "올해"))
            onPc.rejectPendingWord(pc.db.studyDao().findPendingWord("설겆이")!!)
            sync()
            val phoneEat = phone.db.studyDao().findWord("먹다")!!.id
            assertEquals(pc.db.memoryDao().get(ItemType.WORD, eat)!!.copy(itemId = phoneEat), phone.db.memoryDao().get(ItemType.WORD, phoneEat))
            val phoneGrammar = phone.db.studyDao().allGrammar().single().id
            assertEquals(pc.db.memoryDao().get(ItemType.GRAMMAR, grammar.id)!!.copy(itemId = phoneGrammar), phone.db.memoryDao().get(ItemType.GRAMMAR, phoneGrammar))
            assertEquals(listOf("먹다", "올해"), phone.db.studyDao().allWords().map { it.baseForm }.sorted())
            assertTrue(phone.db.syncDao().pendingWords().isEmpty())

            // De vuelta en el celular: otro repaso de la misma palabra y «Quitar de mi lista».
            onPhone.applyQuickReview(com.jorge.koreandiary.data.ItemRef(ItemType.WORD, phoneEat).code, Fsrs.Rating.AGAIN, 5_000 + Fsrs.DAY_MS)
            onPhone.removeWord(phone.db.studyDao().findWord("올해")!!.id)
            sync()
            val memory = pc.db.memoryDao().get(ItemType.WORD, eat)!!
            assertEquals(2, memory.reps)
            assertEquals(1, memory.lapses)
            assertEquals(phone.db.memoryDao().get(ItemType.WORD, phoneEat)!!.dueAt, memory.dueAt)
            assertEquals(listOf("먹다"), pc.db.studyDao().allWords().map { it.baseForm })

            // La PC repite la prueba de vocabulario y sube de nivel: vale lo último, en los dos.
            val secondTest = com.jorge.koreandiary.progress.VocabTest(9_000, mapOf(1 to 1f, 2 to 1f, 3 to 0.7f), listOf("경치")).encode()
            pc.levels = pc.levels.copy(level = "4B", vocabTest = secondTest)
            sync()
            assertEquals(StudyLevels("4B", "base,4A", secondTest), phone.levels)
            assertEquals(phone.levels, pc.levels)
            assertTrue(pc.exchange.outgoing().isEmpty() && phone.exchange.outgoing().isEmpty())
        } }
    }

    /** Un equipo que todavía no hizo la prueba de vocabulario no borra la del otro, ni al conectarse después. */
    @Test fun aDeviceWithoutTheVocabTestNeverErasesIt() = runBlocking {
        Device("phone-a").use { phone -> Device("desktop-b").use { pc ->
            val cloud = Cloud()
            phone.word("가다")
            pc.word("가다")
            // Los dos ya estaban vinculados antes de que la prueba viajara.
            synchronizeStudy(phone.exchange, cloud)
            synchronizeStudy(pc.exchange, cloud)
            val test = com.jorge.koreandiary.progress.VocabTest(2_000, mapOf(1 to 0.9f), listOf("가구")).encode()
            phone.levels = phone.levels.copy(vocabTest = test)
            // La PC sincroniza primero, sin prueba: no manda nada que la borre.
            synchronizeStudy(pc.exchange, cloud)
            synchronizeStudy(phone.exchange, cloud)
            synchronizeStudy(pc.exchange, cloud)
            assertEquals(test, pc.levels.vocabTest)
            assertEquals(test, phone.levels.vocabTest)
            // La PC pierde el ajuste (una copia vieja restaurada): lo recupera del registro, no lo borra.
            pc.levels = pc.levels.copy(vocabTest = "")
            synchronizeStudy(pc.exchange, cloud)
            synchronizeStudy(phone.exchange, cloud)
            assertEquals(test, pc.levels.vocabTest)
            assertEquals(test, phone.levels.vocabTest)
            // Un texto que no es una prueba no pisa la que hay.
            pc.exchange.reconcile(listOf(StudyEdit("levels/vocab", "[\"no es una prueba\"]", Long.MAX_VALUE, "zzz")))
            assertEquals(test, pc.levels.vocabTest)
        } }
    }

    @Test fun dailyPicksAreIndependentOfLocalRowNumbers() = runBlocking {
        Device("phone").use { phone -> Device("desktop").use { pc ->
            val forms = listOf("가다","먹다","오다","보다","놀다","살다","타다","찾다","읽다","듣다")
            for (w in forms) phone.word(w)
            for (w in forms.reversed()) pc.word(w)
            suspend fun pick(d: Device): List<String> {
                val engine = com.jorge.koreandiary.srs.SuggestionEngine(d.db.studyDao(), d.db.memoryDao(),
                    com.jorge.koreandiary.data.standard.StandardCatalog { emptyList() })
                return engine.suggest(10000, listOf("3A"), 3, random = kotlin.random.Random(123)).words.map { it.baseForm }
            }
            assertEquals(6, pick(phone).size)
            assertEquals(pick(phone), pick(pc))
        } }
    }
}
