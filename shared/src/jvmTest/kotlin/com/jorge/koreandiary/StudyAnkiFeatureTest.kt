package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.anki.AnkiCardInfo
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiImportWord
import com.jorge.koreandiary.anki.AnkiSnapshot
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.DiaryRepository
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.data.db.PageKind
import com.jorge.koreandiary.sync.SharedSelection
import java.time.LocalDate
import java.time.ZoneId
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
    fun vencimientosLocalesYEnfriamientoRealConRellenoDeNuevas() = runBlocking {
        val db = memoryDb()
        try {
            val dao = db.studyDao()
            val memoria = db.memoryDao()
            val motor = SuggestionEngine(dao, memoria, testCatalog())
            val zona = ZoneId.of("America/Lima")
            val hoy = LocalDate.of(2026, 12, 8)
            val ahora = hoy.atTime(9, 0).atZone(zona).toInstant().toEpochMilli()
            val fin = hoy.plusDays(1).atStartOfDay(zona).toInstant().toEpochMilli() - 1
            suspend fun palabra(forma: String) = dao.insertWord(Word(baseForm = forma, type = "sustantivo", source = ItemSource.IMPORT))
            suspend fun repasada(forma: String, horas: Long, vence: Long): Long {
                val id = palabra(forma)
                memoria.upsert(MemoryState(ItemType.WORD, id, 2.0, 5.0, ahora - horas * 3_600_000L, vence, 2, 1))
                return id
            }
            val ayer = repasada("식당", 13, fin)
            repasada("학교", 10, ahora)
            repasada("의도", 30, fin + 1)
            val nueva = palabra("바다")
            val otra = palabra("하늘")
            suspend fun sugeridas(cantidad: Int) = motor.suggest(
                ahora, emptyList(), 3, wordCount = cantidad, newWordsPerPage = 1, dueCutoff = fin,
            ).words.map { it.id }.toSet()
            assertTrue(ayer in sugeridas(2))
            assertEquals(setOf(ayer, nueva, otra), sugeridas(3))
        } finally {
            db.close()
        }
    }

    @Test
    fun sugiereGramaticaManualYReconoceSoloNivelesEstandarCompletos() = runBlocking {
        val db = memoryDb()
        try {
            val dao = db.studyDao()
            val motor = SuggestionEngine(dao, db.memoryDao(), testCatalog())
            val ids = listOf("?" to "-는데", "3급" to "-거든").map { (nivel, forma) ->
                dao.insertGrammar(GrammarPoint(unit = null, level = nivel, pattern = forma, variants = "", appliesTo = "", source = ItemSource.MANUAL))
            }.toSet()
            assertEquals(ids, dao.grammarIdsForLevels(listOf("4A")).toSet())
            assertEquals(ids, motor.suggest(100, listOf("4A"), 3).grammar.map { it.id }.toSet())
            val palabras = listOf("4A", "TOPIK 1", " 3급 ").mapIndexed { i, nivel ->
                Word(id = i + 1L, baseForm = listOf("바다", "하늘", "나비")[i], type = "sustantivo", level = nivel, source = ItemSource.IMPORT)
            }
            val etapas = palabras.take(2).associate { it.baseForm to AnkiStage.MATURE }
            assertEquals(3L, motor.rankUnseenWords(palabras, 3, etapas, Random(1)).first())
        } finally {
            db.close()
        }
    }

    @Test
    fun soloLaPrimeraPaginaLocalDeCadaTipoUsaDrive() = runBlocking {
        val db = memoryDb()
        try {
            val diario = DiaryRepository(db)
            val hoy = LocalDate.of(2026, 12, 8)
            val primera = diario.newPageWithSelection(1, hoy, PageKind.DIARY, true,
                sharedSelection = { SharedSelection("word:1", emptyList()) },
                generate = { error("Ya hay una selección compartida") })
            assertEquals("word:1", diario.page(primera)!!.suggestedItems)
            val segunda = diario.newPageWithSelection(2, hoy, PageKind.DIARY, true,
                sharedSelection = { error("La segunda página debe generar sus sugerencias") }) { azar ->
                assertTrue(azar === Random.Default)
                SharedSelection("word:2", emptyList())
            }
            assertEquals("word:2", diario.page(segunda)!!.suggestedItems)
            assertFalse(diario.hasPageToday(PageKind.SCENE, hoy.toString()))
            diario.newPageWithSelection(3, hoy, PageKind.SCENE, true, sharedSelection = { null }) { azar ->
                assertEquals(Random(hoy.toEpochDay() * 31 + PageKind.SCENE.hashCode()).nextInt(), azar.nextInt())
                SharedSelection("", emptyList())
            }
            assertFalse(diario.hasPageToday(PageKind.DIARY, hoy.plusDays(1).toString()))
        } finally {
            db.close()
        }
    }

    @Test
    fun sugerenciasCombinanAnkiLocalYCompartido() {
        val local = AnkiSnapshot(2, mapOf("학교" to AnkiCardInfo("학교", "4A", AnkiStage.NEW),
            "바다" to AnkiCardInfo("바다", "4A", AnkiStage.LEARNING)))
        val compartido = AnkiSnapshot(1, mapOf("학교" to AnkiCardInfo("학교", "4A", AnkiStage.MATURE)))
        assertEquals(local.stageByWord(), AnkiSnapshot.stagesForSuggestions(local, null))
        assertEquals(mapOf("학교" to AnkiStage.MATURE, "바다" to AnkiStage.LEARNING),
            AnkiSnapshot.stagesForSuggestions(local, compartido))
    }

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

    /** Sin elegir tipo decide el estándar o el diccionario: antes un verbo quedaba como sustantivo. */
    @Test
    fun aWordAddedByHandTakesItsTypeFromTheDictionary() = runBlocking {
        val db = memoryDb()
        try {
            val study = StudyRepository(db, testCatalog(), KiwiFixtures.dictionary)
            suspend fun add(form: String, type: String?) = (study.addManualWord(form, type, null, null) as WordSaveResult.Saved).word.type
            assertEquals("adjetivo", add("부지런하다", null))
            assertEquals("verbo", add("먹다", null))
            assertEquals("adverbio", add("빨리", null))
            assertEquals("sustantivo", add("친구", null))
            // Un nombre propio que nadie conoce: lo que el diálogo muestra marcado.
            assertEquals("sustantivo", add("헬레틱", null))
            // Lo que eliges a mano manda, y es lo mismo que ofrece la ficha del diálogo.
            assertEquals("otro", add("마시다", "otro"))
            listOf("부지런하다" to "adjetivo", "먹다" to "verbo", "빨리" to "adverbio").forEach { (form, type) ->
                assertEquals(type, study.lookupWordDraft(form)!!.type)
            }
        } finally {
            db.close()
        }
    }

    /** «adverb» lleva «verb» dentro: los adverbios de Anki entraban a Estudio como verbos. */
    @Test
    fun ankiAdverbsAreNotVerbs() = runBlocking {
        val expected = mapOf(
            "adverb" to "adverbio", "Adverb" to "adverbio", "adverbio" to "adverbio", "부사" to "adverbio",
            "verb" to "verbo", "verbo" to "verbo", "동사" to "verbo",
            "adjective" to "adjetivo", "adjetivo" to "adjetivo", "형용사" to "adjetivo",
            "noun" to "sustantivo", "bound noun" to "sustantivo", "pronoun" to "sustantivo", "numeral" to "sustantivo", "명사" to "sustantivo",
            "determiner" to "otro", "interjection" to "otro", "" to "otro",
        )
        expected.forEach { (pos, type) -> assertEquals("«$pos»", type, AnkiDecks.mapPos(pos)) }
        assertEquals("otro", AnkiDecks.mapPos(null))

        val db = memoryDb()
        try {
            val study = StudyRepository(db, testCatalog())
            study.importFromAnki(listOf(AnkiImportWord("빨리", AnkiDecks.mapPos("adverb"), "rápido", "1급", "Coreano::4A::Words", AnkiStage.NEW)))
            assertEquals("adverbio", db.studyDao().findWord("빨리")!!.type)
        } finally {
            db.close()
        }
    }

    /** Maru escribe el nivel en inglés: «TOPIK 1» o, si solo lo dice el diccionario, «Beginner». */
    @Test
    fun theLevelOfAMaruCardIsReadAsOurs() = runBlocking {
        val expected = mapOf(
            "TOPIK 1" to "1급", "TOPIK 6" to "6급", "topik 3" to "3급", "<span class=\"level\">TOPIK 2</span>" to "2급",
            "Beginner" to "초급", "Intermediate" to "중급", "Advanced" to "고급",
            // Lo que ya entendía, y lo que no es un nivel conocido, queda como está.
            "1급" to "1급", "초급" to "초급", "4A" to "4A", "TOPIK 7" to "TOPIK 7", "TOPIK II" to "TOPIK II",
            "" to "desconocido", "  " to "desconocido", "desconocido" to "desconocido",
        )
        expected.forEach { (raw, level) -> assertEquals("«$raw»", level, AnkiDecks.mapLevel(raw)) }
        assertEquals("desconocido", AnkiDecks.mapLevel(null))

        val db = memoryDb()
        try {
            val study = StudyRepository(db, testCatalog())
            fun word(form: String, level: String) = AnkiImportWord(form, "sustantivo", "x", AnkiDecks.mapLevel(level), "2 Media", AnkiStage.NEW)
            study.importFromAnki(listOf(word("의도", "Beginner"), word("장점", "TOPIK 5"), word("헬레틱", "Advanced")))
            suspend fun level(form: String) = db.studyDao().findWord(form)!!.level
            assertEquals("El estándar es más preciso que el diccionario", "4급", level("의도"))
            assertEquals("Un nivel del 1 al 6 de la tarjeta manda, como antes", "5급", level("장점"))
            assertEquals("Fuera del estándar, el del diccionario", "고급", level("헬레틱"))
        } finally {
            db.close()
        }
    }

    /** En el celular, lo que solo está en la PC también cuenta como «ya en Anki»: el chat externo mandaba repetidas 가수 y 저녁. */
    @Test
    fun theSnapshotSaysWhichCardsYouAlreadyHave() {
        val pc = AnkiSnapshot(1L, listOf("가수", "저녁").associateWith { AnkiCardInfo(it, "2 Media", AnkiStage.LEARNING) })
        val cards = listOf(WordCard("가수"), WordCard(" 저녁 "), WordCard("저녁밥"))
        assertEquals(cards.take(2).map(WorkbookCards::key).toSet(), pc.keysOf(cards))
        assertTrue(pc.keysOf(emptyList()).isEmpty())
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
