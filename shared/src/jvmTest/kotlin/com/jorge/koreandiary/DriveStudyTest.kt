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
