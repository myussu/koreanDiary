package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.anki.AnkiCardInfo
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiImportWord
import com.jorge.koreandiary.anki.AnkiSnapshot
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.data.GrammarSaveResult
import com.jorge.koreandiary.data.ItemSource
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.WordSaveResult
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.MemoryState
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.srs.Fsrs
import com.jorge.koreandiary.srs.SuggestionEngine
import com.jorge.koreandiary.sync.DrivePage
import com.jorge.koreandiary.sync.DriveUser
import com.jorge.koreandiary.sync.StudyDrive
import com.jorge.koreandiary.sync.StudyEdit
import com.jorge.koreandiary.sync.StudyExchange
import com.jorge.koreandiary.sync.StudyLevels
import com.jorge.koreandiary.sync.synchronizeStudy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class StudyAnkiFeatureTest {

    private fun testCatalog() = StandardCatalog { path ->
        when (path) {
            "vocab.tsv" -> listOf(
                "1\t1\t학교\t\t명사\t학교에 가다",
                "2\t2\t부지런하다\t\t형용사\t부지런한 사람",
                "3\t3\t장점\t\t명사\t장점이 많다",
                "4\t4\t의도\t\t명사\t의도가 좋다",
                "5\t6\t추상적\t\t명사\t추상적인 개념",
            )
            "grammar.tsv" -> listOf(
                "1\t1\t연결어미\t-고\t\ty",
                "2\t3\t연결어미\t-(으)면서\t\tmientras",
            )
            else -> emptyList()
        }
    }

    private fun memoryDb(): AppDatabase = Room.inMemoryDatabaseBuilder<AppDatabase>()
        .setDriver(BundledSQLiteDriver())
        .build()

    @Test
    fun ankiDecksFiltersOnlyOwnCoreanoVocabDecksExcludingEvitaAndOldDecks() {
        assertTrue(AnkiDecks.isOwnVocabDeck("Coreano::2 Media::Words"))
        assertTrue(AnkiDecks.isOwnVocabDeck("Coreano::4A::Words"))
        assertTrue(AnkiDecks.isOwnVocabDeck("Coreano::MiMazoPersonal"))
        assertFalse(AnkiDecks.isOwnVocabDeck("Coreano::Korean Vocabulary by Evita"))
        assertFalse(AnkiDecks.isOwnVocabDeck("Coreano::Korean Grammar Sentences by Evita"))
        assertFalse(AnkiDecks.isOwnVocabDeck("Coreano::4A::Sentences"))
        assertFalse(AnkiDecks.isOwnVocabDeck("Coreano::2 Media::Sentences"))
        assertFalse(AnkiDecks.isOwnVocabDeck("3A::1과"))
        assertFalse(AnkiDecks.isOwnVocabDeck("korean::2과"))

        assertEquals("2 Media", AnkiDecks.shortSubdeck("Coreano::2 Media::Words"))
        assertEquals("4A", AnkiDecks.shortSubdeck("Coreano::4A::Words"))
        assertEquals("MiMazo", AnkiDecks.shortSubdeck("Coreano::MiMazo"))
        assertEquals("Evita", AnkiDecks.shortSubdeck("Coreano::Korean Vocabulary by Evita"))

        // Evita: solo el mazo de vocabulario (no oraciones/gramática), y únicamente tarjetas maduras activas.
        assertTrue(AnkiDecks.isEvitaVocabDeck("Coreano::Korean Vocabulary by Evita"))
        assertFalse(AnkiDecks.isEvitaVocabDeck("Coreano::Korean Grammar Sentences by Evita"))
        assertFalse(AnkiDecks.acceptsCard("Coreano::Korean Vocabulary by Evita", AnkiStage.NEW))
        assertFalse(AnkiDecks.acceptsCard("Coreano::Korean Vocabulary by Evita", AnkiStage.LEARNING))
        assertFalse(AnkiDecks.acceptsCard("Coreano::Korean Vocabulary by Evita", AnkiStage.MATURE, suspended = true))
        assertTrue(AnkiDecks.acceptsCard("Coreano::Korean Vocabulary by Evita", AnkiStage.MATURE, suspended = false))
        assertTrue(AnkiDecks.acceptsCard("Coreano::4A::Words", AnkiStage.NEW))

        assertEquals(AnkiStage.NEW, AnkiDecks.stageFor(cardType = 0, intervalDays = 0))
        assertEquals(AnkiStage.LEARNING, AnkiDecks.stageFor(cardType = 2, intervalDays = 10))
        assertEquals(AnkiStage.MATURE, AnkiDecks.stageFor(cardType = 2, intervalDays = 21))
    }

    @Test
    fun ankiSnapshotEncodesAsJsonArrayAndMergesKeepingHighestStage() {
        val snap = AnkiSnapshot(
            updatedAt = 123456L,
            cards = mapOf(
                "의도" to AnkiCardInfo("의도", "2 Media", AnkiStage.MATURE),
                "장점" to AnkiCardInfo("장점", "4A", AnkiStage.NEW),
            ),
        )
        val encoded = snap.encode()
        assertTrue("El cuerpo de Drive debe ser un JSONArray", encoded.startsWith("["))
        val decoded = AnkiSnapshot.decode(encoded)
        assertNotNull(decoded)
        assertEquals(snap, decoded)

        val merged = decoded!!.merge(
            mapOf(
                // Android en vivo detecta NEW, no debe degradar una tarjeta ya MATURE desde PC.
                "의도" to AnkiCardInfo("의도", "2 Media", AnkiStage.NEW),
                // Una palabra recién enviada desde celular entra como NEW.
                "부지런하다" to AnkiCardInfo("부지런하다", "4A", AnkiStage.NEW),
            ),
            at = 200000L,
        )
        assertEquals(AnkiStage.MATURE, merged.cards["의도"]?.stage)
        assertEquals(AnkiStage.NEW, merged.cards["부지런하다"]?.stage)
        assertEquals(listOf("2 Media" to 1, "4A" to 2), merged.subdeckCounts())

        // En empate de etapa Madura, un mazo propio gana sobre Evita.
        val evitaSnap = AnkiSnapshot(1000L, mapOf("동생" to AnkiCardInfo("동생", "Evita", AnkiStage.MATURE)))
        val withOwn = evitaSnap.merge(mapOf("동생" to AnkiCardInfo("동생", "4A", AnkiStage.MATURE)), at = 2000L)
        assertEquals("4A", withOwn.cards["동생"]?.deck)
    }

    @Test
    fun suggestionEnginePhilosophyAPreservesFsrsAndPrioritizesEverydayOverFictionJargon() = runBlocking {
        val db = memoryDb()
        try {
            val catalog = testCatalog()
            val dao = db.studyDao()
            val memory = db.memoryDao()
            val now = 100L * Fsrs.DAY_MS

            // Palabra vencida en FSRS: siempre debe ganar prioridad 1.
            val dueId = dao.insertWord(Word(baseForm = "학교", type = "sustantivo", meaning = "escuela", level = "1급", source = "import"))
            memory.upsert(MemoryState(ItemType.WORD, dueId, stability = 2.0, difficulty = 5.0, lastReviewAt = now - 10 * Fsrs.DAY_MS, dueAt = now - Fsrs.DAY_MS, reps = 2, lapses = 1))

            // Palabras nunca usadas en el diario (unseen):
            // 1) Cotidiana (estándar 3급) y Madura en Anki -> máxima prioridad entre unseen.
            val everydayMatureId = dao.insertWord(Word(baseForm = "장점", type = "sustantivo", meaning = "ventaja", level = "3급", source = ItemSource.ANKI))
            // 2) Cotidiana (estándar 2급) sin Anki -> prioridad 2 (no desplazada por ficción).
            val everydayNoAnkiId = dao.insertWord(Word(baseForm = "부지런하다", type = "adjetivo", meaning = "diligente", level = "2급", source = "import"))
            // 3) Cotidiana (estándar 4급) pero Nueva en Anki -> prioridad 3.
            val everydayNewAnkiId = dao.insertWord(Word(baseForm = "의도", type = "sustantivo", meaning = "intención", level = "4급", source = ItemSource.ANKI))
            // 4) Jerga de ficción fuera del estándar (desconocido), aunque esté Madura en Anki -> prioridad 4.
            val fictionMatureId = dao.insertWord(Word(baseForm = "헬레틱", type = "sustantivo", meaning = "helletic", level = "desconocido", source = ItemSource.ANKI))

            val stages = mapOf(
                "장점" to AnkiStage.MATURE,
                "의도" to AnkiStage.NEW,
                "헬레틱" to AnkiStage.MATURE,
            )

            val engine = SuggestionEngine(dao, memory, catalog)
            val orderedUnseen = engine.rankUnseenWords(
                dao.wordsByIds(listOf(everydayMatureId, everydayNoAnkiId, everydayNewAnkiId, fictionMatureId)),
                standardLevel = 3,
                ankiStages = stages,
                random = Random(42),
            )
            assertEquals(
                listOf(everydayMatureId, everydayNoAnkiId, everydayNewAnkiId, fictionMatureId),
                orderedUnseen,
            )

            val sug = engine.suggest(
                now = now,
                grammarLevels = listOf("3A"),
                standardLevel = 3,
                wordCount = 3,
                newWordsPerPage = 2,
                ankiStages = stages,
                random = Random(42),
            )
            val pickedForms = sug.words.map { it.baseForm }.toSet()
            assertTrue("FSRS vencida debe entrar siempre", "학교" in pickedForms)
            assertTrue("Cotidiana madura en Anki debe entrar", "장점" in pickedForms)
            assertTrue("Cotidiana sin Anki debe ganar frente a jerga de ficción", "부지런하다" in pickedForms)
            assertFalse("Jerga fuera del estándar no debe desplazar palabras cotidianas", "헬레틱" in pickedForms)
        } finally {
            db.close()
        }
    }

    @Test
    fun studyRepositorySupportsFullWordAndGrammarCrudAndAnkiImport() = runBlocking {
        val db = memoryDb()
        try {
            val repo = StudyRepository(db, testCatalog(), dictionary = null)

            // Agregar y editar palabra
            val addedWord = repo.addManualWord("장점", "sustantivo", "punto fuerte", "")
            assertTrue(addedWord is WordSaveResult.Saved)
            val w = (addedWord as WordSaveResult.Saved).word
            assertEquals("3급", w.level)
            assertEquals(ItemSource.MANUAL, w.source)
            assertEquals(WordSaveResult.Exists, repo.addManualWord("장점", "sustantivo", "dup", null))

            val updatedWord = repo.updateWord(w.id, "장점", "sustantivo", "fortaleza", "4A")
            assertTrue(updatedWord is WordSaveResult.Saved)
            assertEquals("fortaleza", db.studyDao().findWord("장점")?.meaning)
            assertEquals("4A", db.studyDao().findWord("장점")?.level)

            // Importar desde Anki (omite duplicado 장점 e inserta 의도 y 헬레틱)
            val imported = repo.importFromAnki(
                listOf(
                    AnkiImportWord("장점", "sustantivo", "duplicado", "3급", "4A", AnkiStage.NEW),
                    AnkiImportWord("의도", "sustantivo", "intención", "desconocido", "2 Media", AnkiStage.MATURE),
                    AnkiImportWord("헬레틱", "sustantivo", "helético", "desconocido", "2 Media", AnkiStage.MATURE),
                ),
            )
            assertEquals(2, imported)
            assertEquals("4급", db.studyDao().findWord("의도")?.level)
            assertEquals(ItemSource.ANKI, db.studyDao().findWord("의도")?.source)
            assertEquals("desconocido", db.studyDao().findWord("헬레틱")?.level)

            // Agregar, editar y quitar gramática
            val addedG = repo.addManualGrammar("V-자마자", "4A", 2, "tan pronto como", "V-자마자 | -자마자", "집에 가자마자 잤어요.")
            assertTrue(addedG is GrammarSaveResult.Saved)
            val g = (addedG as GrammarSaveResult.Saved).point
            assertEquals(2, g.unit)
            assertEquals(GrammarSaveResult.Exists, repo.addManualGrammar("V-자마자", "4A", 2, null, "", null))

            val editedG = repo.updateGrammar(g.id, "V-자마자", "4A", 3, "apenas", "V-자마자", "도착하자마자 연락할게요.")
            assertTrue(editedG is GrammarSaveResult.Saved)
            assertEquals(3, db.studyDao().findGrammar("V-자마자")?.unit)
            assertEquals("apenas", db.studyDao().findGrammar("V-자마자")?.meaning)

            repo.removeGrammar(g.id)
            assertNull(db.studyDao().findGrammar("V-자마자"))
        } finally {
            db.close()
        }
    }

    @Test
    fun driveSyncPropagatesAnkiStatusFromDesktopToPhoneWithoutPhoneErasingIt() = runBlocking {
        val pcDb = memoryDb()
        val phoneDb = memoryDb()
        try {
            val drive = FakeStudyDrive()
            val snap = AnkiSnapshot(
                updatedAt = 5000L,
                cards = mapOf("의도" to AnkiCardInfo("의도", "2 Media", AnkiStage.MATURE)),
            )
            var pcLevels = StudyLevels("4A", "base,4A")
            var phoneLevels = StudyLevels("4A", "base,4A")

            val pc = StudyExchange(pcDb, "desktop-1", { pcLevels }, { pcLevels = it }, ankiStatus = { snap.encode() })
            val phone = StudyExchange(phoneDb, "phone-1", { phoneLevels }, { phoneLevels = it }, ankiStatus = { null })

            synchronizeStudy(pc, drive)
            synchronizeStudy(phone, drive)

            val received = phone.sharedAnkiStatus()
            assertNotNull("El celular debe recibir anki/status desde Drive", received)
            assertEquals(AnkiStage.MATURE, received!!.cards["의도"]?.stage)
            assertEquals("2 Media", received.cards["의도"]?.deck)

            // Una segunda sincronización desde el celular (sin AnkiConnect) no debe borrar anki/status.
            synchronizeStudy(phone, drive)
            synchronizeStudy(pc, drive)
            assertEquals(AnkiStage.MATURE, phone.sharedAnkiStatus()?.cards?.get("의도")?.stage)
            assertEquals(AnkiStage.MATURE, pc.sharedAnkiStatus()?.cards?.get("의도")?.stage)
        } finally {
            pcDb.close()
            phoneDb.close()
        }
    }

    private class FakeStudyDrive : StudyDrive {
        private val batches = mutableListOf<List<StudyEdit>>()
        override fun user() = DriveUser("u1", "test@example.com")
        override fun startCursor() = batches.size.toString()
        override fun files(page: String?) = DrivePage(batches.indices.map { it.toString() }, next = null)
        override fun changes(cursor: String): DrivePage {
            val from = cursor.toIntOrNull() ?: 0
            return DrivePage((from until batches.size).map { it.toString() }, next = null, cursor = batches.size.toString())
        }
        override fun read(id: String) = batches[id.toInt()]
        override fun upload(edits: List<StudyEdit>) { batches += edits }
    }
}
