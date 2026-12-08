package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.ai.CorrectionDto
import com.jorge.koreandiary.ai.CorrectionResponse
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.SentenceDto
import com.jorge.koreandiary.ai.UsedItemDto
import com.jorge.koreandiary.data.DiaryRepository
import com.jorge.koreandiary.data.ItemSource
import com.jorge.koreandiary.data.db.EventKind
import com.jorge.koreandiary.data.db.StudyChange
import com.jorge.koreandiary.data.db.PendingWord
import com.jorge.koreandiary.data.ItemRef
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.DiaryEntry
import com.jorge.koreandiary.data.db.DiaryPage
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.PageKind
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.srs.Fsrs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Revisar otra vez una página (sigues escribiendo después de revisar): solo cuenta lo nuevo. Así una
 * gramática nueva de la escena que usas en las líneas de después también entra a tu lista.
 */
class ReviewAgainTest {

    @Test
    fun lagunasSinIdConservanSuOrigenYReconocimiento() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val catalog = StandardCatalog { name ->
                if (name == "vocab.tsv") listOf("1\t2\t학교\t\t명사\t") else listOf(
                    "102\t2\t표현\t-거든\t\t", "118\t3\t표현\t-거든\t\t",
                )
            }
            val repo = StudyRepository(db, catalog)
            val diary = DiaryRepository(db)
            val used = listOf(UsedItemDto(null, "학교", "sustantivo", true), UsedItemDto(null, "-거든", "gramatica", true))
            repeat(2) { intento ->
                val id = diary.newPage(100L, "${ItemType.STD_WORD}:1,${ItemType.STD_GRAMMAR}:118")
                val result = repo.applyCorrection(diary.page(id)!!, CorrectionResponse(emptyList(), emptyList(), used), 200L)
                assertEquals(if (intento == 0) 1 else 0, result.newWords)
                assertEquals(if (intento == 0) 1 else 0, result.newGrammar)
                assertEquals(listOf(2, 2), db.memoryDao().eventsForPage(id).map { it.rating })
            }
            assertEquals(ItemSource.GAP, db.studyDao().allWords().single().source)
            assertEquals(ItemSource.GAP, db.studyDao().allGrammar().single().source)
        } finally {
            db.close()
        }
    }

    @Test
    fun referenciasIntercambiadasSeResuelvenPorElCoreano() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val dao = db.studyDao()
            val gato = dao.insertWord(Word(baseForm = "고양이", type = "sustantivo", source = ItemSource.IMPORT))
            val escuela = dao.insertWord(Word(baseForm = "학교", type = "sustantivo", source = ItemSource.IMPORT))
            val universidad = dao.insertWord(Word(baseForm = "대학교", type = "sustantivo", source = ItemSource.IMPORT))
            val estudiar = dao.insertWord(Word(baseForm = "공부하다", type = "verbo", source = ItemSource.IMPORT))
            val estudio = dao.insertWord(Word(baseForm = "공부", type = "sustantivo", source = ItemSource.IMPORT))
            val repo = StudyRepository(db, StandardCatalog { emptyList() })
            val diary = DiaryRepository(db)
            val id = diary.newPage(100, "")
            val usado = UsedItemDto("w$gato", "학교", "sustantivo", false)
            val subcadena = UsedItemDto("w$escuela", "대학교", "sustantivo", true)
            val sustantivoVsVerbo = UsedItemDto("w$estudiar", "공부", "sustantivo", true)
            val correccion = CorrectionDto(1, "학고", "학교", "ortografia", "Corrige la consonante.", "w$gato")
            repo.applyCorrection(
                diary.page(id)!!,
                CorrectionResponse(emptyList(), listOf(correccion), listOf(usado, subcadena, sustantivoVsVerbo)),
                200,
            )
            assertEquals(escuela, db.diaryDao().corrections(id).single().itemId)
            assertEquals(setOf(escuela, universidad, estudio), db.memoryDao().eventsForPage(id).map { it.itemId }.toSet())
            assertEquals(0, db.memoryDao().eventCountForItem(ItemType.WORD, estudiar))
            repo.applyListenQuestions(listOf(usado), 300)
            assertEquals(2, db.memoryDao().eventCountForItem(ItemType.WORD, escuela))
            assertEquals(0, db.memoryDao().eventCountForItem(ItemType.WORD, gato))
        } finally {
            db.close()
        }
    }

    @Test
    fun referenciasDeCatalogoYGramaticaIntercambiadasNoAcreditanLaSugerencia() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val repo = StudyRepository(db, StandardCatalog { name ->
                if (name == "vocab.tsv") listOf("1\t1\t고양이\t\t명사\t", "2\t1\t학교\t\t명사\t")
                else listOf("1\t2\t표현\t-거든\t\t", "2\t3\t표현\t-는데\t\t")
            })
            val dao = db.studyDao()
            val previa = dao.insertGrammar(GrammarPoint(unit = null, level = "?", pattern = "-고", variants = "", appliesTo = "", source = ItemSource.MANUAL))
            val diario = DiaryRepository(db)
            val id = diario.newPage(100, "${ItemType.STD_WORD}:1,${ItemType.STD_GRAMMAR}:1")
            val usados = listOf(UsedItemDto("sv1", "학교", "sustantivo", true), UsedItemDto("sg1", "-는데", "gramatica", true),
                UsedItemDto("g$previa", "-거든", "gramatica", true))
            repo.applyCorrection(diario.page(id)!!, CorrectionResponse(emptyList(), emptyList(), usados), 200)
            val notas = repo.observePageReviews(id).first().associate { it.label to it.rating }
            assertEquals(mapOf("학교" to 3, "-는데" to 3, "-거든" to 2), notas)
            assertNull(dao.findWord("고양이"))
        } finally {
            db.close()
        }
    }

    @Test
    fun aprobarPendientesHeredaNivelYSoloCalificaLaProduccionDelDiario() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val repo = StudyRepository(db, StandardCatalog { listOf("1\t3\t학교\t\t명사\t", "2\t2\t식당\t\t명사\t") })
            val pagina = DiaryRepository(db).newPage(100, "")
            val dao = db.studyDao()
            for ((forma, origen) in listOf("학교" to null, "식당" to pagina)) {
                val pendiente = PendingWord(baseForm = forma, type = "sustantivo", meaning = null, pageId = origen, createdAt = 100)
                repo.approvePendingWord(pendiente.copy(id = dao.insertPendingWord(pendiente)), 200)
                assertNull(dao.findPendingWord(forma))
            }
            val importada = dao.findWord("학교")!!
            assertEquals(ItemSource.IMPORT, importada.source)
            assertEquals("3급", importada.level)
            assertNull(db.memoryDao().get(ItemType.WORD, importada.id))
            assertEquals(0, db.memoryDao().eventCountForItem(ItemType.WORD, importada.id))
            val escrita = dao.findWord("식당")!!
            assertEquals(ItemSource.DIARY, escrita.source)
            assertEquals("2급", escrita.level)
            val evento = db.memoryDao().eventsForPage(pagina).single()
            assertEquals(escrita.id, evento.itemId)
            assertEquals(Fsrs.Rating.GOOD.value, evento.rating)
        } finally {
            db.close()
        }
    }

    @Test
    fun reemplazarLimpiaGramaticaYPendientesYRespetaAltasPrevias() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val dao = db.studyDao()
            val repo = StudyRepository(db, StandardCatalog { name ->
                if (name == "grammar.tsv") listOf("1\t3\t표현\t-거든\t\t") else emptyList()
            })
            val diary = DiaryRepository(db)
            val pagina = diary.page(diary.newPage(100, "${ItemType.STD_GRAMMAR}:1"))!!
            val libro = dao.insertWord(Word(baseForm = "책", type = "sustantivo", source = ItemSource.IMPORT))
            val manual = dao.insertGrammar(GrammarPoint(unit = null, level = "?", pattern = "-고", variants = "", appliesTo = "", source = ItemSource.MANUAL))
            val conSemilla = dao.insertWord(Word(baseForm = "바다", type = "sustantivo", source = ItemSource.GAP))
            db.syncDao().save(listOf(StudyChange("seed/${ItemType.WORD}/바다", "[2,5,1,1,0,1000]", 1, "pc", null, false)))
            val conEvento = dao.insertWord(Word(baseForm = "하늘", type = "sustantivo", source = ItemSource.DIARY))
            val otraPagina = diary.page(diary.newPage(100, "${ItemType.WORD}:$conEvento"))!!
            repo.applyCorrection(otraPagina, CorrectionResponse(emptyList(), emptyList(), emptyList()), 150)
            val usados = listOf(
                UsedItemDto(null, "-거든", "gramatica", true), UsedItemDto(null, "이난", "otro", false),
                UsedItemDto(null, "바다", "sustantivo", true), UsedItemDto(null, "하늘", "sustantivo", true),
                UsedItemDto("w$libro", "책", "sustantivo", true), UsedItemDto("g$manual", "-고", "gramatica", true),
            )
            repo.applyCorrection(pagina, CorrectionResponse(emptyList(), emptyList(), usados), 200)
            assertNotNull(dao.findPendingWord("이난"))
            assertEquals(ItemSource.GAP, dao.findGrammar("-거든")!!.source)
            repo.applyCorrection(pagina, CorrectionResponse(emptyList(), emptyList(), emptyList()), 300, replaceReview = true)
            assertNull(dao.findPendingWord("이난"))
            assertNull(dao.findGrammar("-거든"))
            assertEquals(manual, dao.findGrammar("-고")!!.id)
            assertEquals(libro, dao.findWord("책")!!.id)
            assertEquals(conSemilla, dao.findWord("바다")!!.id)
            assertEquals(1, db.memoryDao().get(ItemType.WORD, conSemilla)!!.reps)
            assertEquals(conEvento, dao.findWord("하늘")!!.id)
            assertEquals(EventKind.SUGGESTED_UNUSED, db.memoryDao().eventsForPage(otraPagina.id).single().kind)
        } finally {
            db.close()
        }
    }

    @Test
    fun aSecondReviewCountsOnlyWhatIsNew() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val catalog = StandardCatalog { name ->
                if (name == "grammar.tsv") listOf("1\t3\t표현\t-아서/어서\t\tporque", "2\t4\t표현\t-느라고\t\tpor estar") else emptyList()
            }
            val study = StudyRepository(db, catalog)
            val dao = db.diaryDao()
            val day = dao.insertEntry(DiaryEntry(date = "2026-11-14", createdAt = 0))
            // Las dos gramáticas nuevas de la escena van en las sugeridas.
            val suggested = "${ItemType.STD_GRAMMAR}:1,${ItemType.STD_GRAMMAR}:2"
            val id = dao.insertPage(DiaryPage(entryId = day, createdAt = 0, updatedAt = 0, kind = PageKind.SCENE, suggestedItems = suggested))
            fun response(vararg refs: String) = CorrectionResponse(
                sentences = emptyList(),
                corrections = emptyList(),
                used = refs.map { UsedItemDto(itemRef = it, form = "", kind = "gramatica", correct = true) },
            )

            val first = study.applyCorrection(dao.page(id)!!, response("sg1"), now = 1_000)
            assertEquals(1, first.newGrammar)
            assertEquals(1, first.reviewed)

            // La primera ya contó; la segunda gramática nueva, escrita después, sí cuenta.
            val second = study.applyCorrection(dao.page(id)!!, response("sg1", "sg2"), now = 2_000)
            assertEquals(1, second.newGrammar)
            assertEquals(1, second.reviewed)

            // Otra revisión sin nada nuevo no califica nada.
            val third = study.applyCorrection(dao.page(id)!!, response("sg1", "sg2"), now = 3_000)
            assertEquals(0, third.reviewed)
            assertEquals(2, db.studyDao().allGrammar().size)
        } finally {
            db.close()
        }
    }

    /**
     * La revisión sigue aunque salgas de la página; si mientras tanto la borras, la respuesta de la IA
     * no deja nada de una página que ya no existe (ni correcciones, ni repaso, ni tinta).
     */
    @Test
    fun aReviewOfADeletedPageLeavesNothing() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val catalog = StandardCatalog { name ->
                if (name == "grammar.tsv") listOf("1\t3\t표현\t-아서/어서\t\tporque") else emptyList()
            }
            val study = StudyRepository(db, catalog)
            val diary = DiaryRepository(db)
            val dao = db.diaryDao()
            val day = dao.insertEntry(DiaryEntry(date = "2026-11-14", createdAt = 0))
            val id = dao.insertPage(DiaryPage(entryId = day, createdAt = 0, updatedAt = 0, suggestedItems = "${ItemType.STD_GRAMMAR}:1"))
            val page = dao.page(id)!!
            diary.deletePage(id)

            val response = CorrectionResponse(
                sentences = emptyList(),
                corrections = emptyList(),
                used = listOf(UsedItemDto(itemRef = "sg1", form = "", kind = "gramatica", correct = true)),
            )
            val summary = study.applyCorrection(page, response, now = 1_000)
            assertEquals(0, summary.reviewed)
            assertEquals(0, summary.newGrammar)
            assertEquals(0, db.studyDao().allGrammar().size)
            assertEquals(0, db.memoryDao().eventCountForPage(id))

            // Un guardado atrasado tampoco deja la tinta suelta.
            diary.save(page, "[[0.1,0.1,0,0.5,0.2,0.2,1,0.5]]")
            diary.saveInk(id, "[[0.1,0.1,0,0.5,0.2,0.2,1,0.5]]", 1000, 2_000)
            assertNull(diary.ink(id))
        } finally {
            db.close()
        }
    }

    /** C2 + C11: saveFromEditor no revierte REVIEWED a PENDING; saveInk guarda reviewedLineCount; applyReviewScene no toca la tinta ni confirmedText. */
    @Test
    fun editorSavePreservesReviewedAndBackgroundReviewPreservesInk() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val diary = DiaryRepository(db)
            val dao = db.diaryDao()
            val day = dao.insertEntry(DiaryEntry(date = "2026-12-01", createdAt = 0))
            val id = dao.insertPage(DiaryPage(entryId = day, createdAt = 0, updatedAt = 0, kind = PageKind.SCENE, confirmedText = "바다"))
            val before = dao.page(id)!!
            // La página pasó a REVIEWED en segundo plano.
            dao.setPageStatus(id, com.jorge.koreandiary.data.db.PageStatus.REVIEWED)
            val staleEdit = before.copy(status = com.jorge.koreandiary.data.db.PageStatus.PENDING, updatedAt = 100)
            val merged = diary.saveFromEditor(before, staleEdit, inkChanged = true, ink = "[[0.1,0.1,0,0.5]]")!!
            assertEquals(com.jorge.koreandiary.data.db.PageStatus.REVIEWED, merged.status)
            assertEquals(com.jorge.koreandiary.data.db.PageStatus.REVIEWED, dao.page(id)!!.status)

            // Al salir rápido tras «+ Línea», saveInk persiste también reviewedLineCount.
            diary.saveInk(id, "[[0.2,0.2,0,0.5]]", 800, 200, reviewedLineCount = 4)
            assertEquals(4, dao.page(id)!!.reviewedLineCount)
            assertEquals("[[0.2,0.2,0,0.5]]", diary.ink(id))

            // Una revisión en segundo plano que termina tras cerrar el ViewModel actualiza escena/estado sin pisar tinta ni reviewedLineCount.
            val updated = diary.applyReviewScene(id, listOf("sea"), null, null)!!
            assertEquals(4, updated.reviewedLineCount)
            assertEquals("바다", updated.confirmedText)
            assertEquals("[[0.2,0.2,0,0.5]]", diary.ink(id))
            assertTrue(com.jorge.koreandiary.scene.SceneData.parse(updated.sceneJson).elements.contains("sea"))
        } finally {
            db.close()
        }
    }

    @Test
    fun failedSinceIncluyeFallosEnPalabrasNuevasPeroNoRepasoRapido() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val catalog = StandardCatalog { name ->
                if (name == "vocab.tsv") listOf("1\t2\t주문하다\t\t동사\t", "2\t1\t식당\t\t명사\t") else emptyList()
            }
            val study = StudyRepository(db, catalog)
            val dao = db.diaryDao()
            val day = dao.insertEntry(DiaryEntry(date = "2026-12-06", createdAt = 0))
            val pageId = dao.insertPage(DiaryPage(entryId = day, createdAt = 0, updatedAt = 0))
            // Palabra nueva (descubierta) usada mal al escribir: queda con kind="descubierta" y rating=1.
            study.applyCorrection(
                dao.page(pageId)!!,
                CorrectionResponse(
                    sentences = listOf(SentenceDto(1, "주물해야 돼요", "presente")),
                    corrections = emptyList(),
                    used = listOf(UsedItemDto(null, "주문하다", "verbo", correct = false)),
                ),
                now = 10_000L,
            )
            // Un fallo de repaso rápido no es error de escritura: sigue fuera de failedSince (ver ClozeTest).
            val sikdangId = db.studyDao().insertWord(Word(baseForm = "식당", type = "sustantivo", source = "import"))
            study.applyQuickReview("w$sikdangId", Fsrs.Rating.AGAIN, now = 20_000L)

            val failed = db.memoryDao().failedSince(since = 0L, limit = 10)
            val failedWordIds = failed.filter { it.itemType == ItemType.WORD }.map { it.itemId }.toSet()
            val jumunId = db.studyDao().findWord("주문하다")!!.id
            assertTrue("Fallo en palabra nueva debe entrar en failedSince", jumunId in failedWordIds)
            assertFalse("Repaso rápido no entra en failedSince", sikdangId in failedWordIds)

            val priorities = study.priorityItems(now = 30_000L, lessonForms = emptyList())
            assertTrue(ItemRef(ItemType.WORD, jumunId) in priorities)
        } finally {
            db.close()
        }
    }

    @Test
    fun correccionesSinItemIdSeEnlazanConLosItemsFalladosDeUsados() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val catalog = StandardCatalog { name ->
                when (name) {
                    "vocab.tsv" -> listOf(
                        "1\t1\t식당\t\t명사\t",
                        "2\t1\t하지만\t\t부사\t",
                        "3\t1\t일요일\t\t명사\t",
                        "4\t1\t보내다\t\t동사\t",
                    )
                    "grammar.tsv" -> listOf("1\t2\t표현\t-는데\t-은데\tcontexto")
                    else -> emptyList()
                }
            }
            val study = StudyRepository(db, catalog)
            val grammarId = db.studyDao().insertGrammar(
                GrammarPoint(unit = 1, level = "2A", pattern = "A-(으)ㄴ데, V-는데", variants = "-는데 | -은데", appliesTo = "AV", source = "import")
            )
            val dao = db.diaryDao()
            val day = dao.insertEntry(DiaryEntry(date = "2026-12-06", createdAt = 0))
            val pageId = dao.insertPage(DiaryPage(entryId = day, createdAt = 0, updatedAt = 0))

            study.applyCorrection(
                dao.page(pageId)!!,
                CorrectionResponse(
                    sentences = listOf(
                        SentenceDto(1, "일요일 보내고 있었어요.", "pasado"),
                        SentenceDto(2, "식딩에 갔어요.", "pasado"),
                        SentenceDto(3, "하지마 일요일이었는데 못 갔어요.", "pasado"),
                    ),
                    corrections = listOf(
                        CorrectionDto(1, "일요일 보내고 있었어요", "일요일을 보내고 있었어요", "particula", "Falta 을.", itemRef = null),
                        CorrectionDto(2, "식딩에", "식당에", "ortografia", "Es 식당.", itemRef = null),
                        CorrectionDto(3, "하지마", "하지만", "ortografia", "Es 하지만.", itemRef = null),
                        CorrectionDto(3, "일요일이었는데", "일요일이라서", "gramatica", "Usa causa.", itemRef = null),
                    ),
                    used = listOf(
                        UsedItemDto(null, "일요일", "sustantivo", correct = true),
                        UsedItemDto(null, "보내다", "verbo", correct = true),
                        UsedItemDto(null, "식당", "sustantivo", correct = false),
                        UsedItemDto(null, "하지만", "adverbio", correct = true),
                        UsedItemDto(null, "-는데", "gramatica", correct = false),
                    ),
                ),
                now = 50_000L,
            )

            val saved = dao.corrections(pageId)
            val sikdangId = db.studyDao().findWord("식당")!!.id
            val hajimanId = db.studyDao().findWord("하지만")!!.id

            val cParticle = saved.first { it.original == "일요일 보내고 있었어요" }
            assertNull("No debe culpar palabras sanas en una omisión de partícula", cParticle.itemId)

            val cSikdang = saved.first { it.original == "식딩에" }
            assertEquals(ItemType.WORD, cSikdang.itemType)
            assertEquals(sikdangId, cSikdang.itemId)

            val cHajiman = saved.first { it.original == "하지마" }
            assertEquals(ItemType.WORD, cHajiman.itemType)
            assertEquals(hajimanId, cHajiman.itemId)

            val cGrammar = saved.first { it.original == "일요일이었는데" }
            assertEquals(ItemType.GRAMMAR, cGrammar.itemType)
            assertEquals(grammarId, cGrammar.itemId)

            val usage = study.itemUsage(ItemRef(ItemType.WORD, sikdangId), "식당")
            assertEquals(listOf("식딩에 → 식당에"), usage.corrections)
        } finally {
            db.close()
        }
    }

    @Test
    fun replaceReviewRecalculaFsrsYEliminaFalsosFallosDeLecturaMala() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val catalog = StandardCatalog { name ->
                if (name == "vocab.tsv") listOf(
                    "1\t1\t여동생\t\t명사\t",
                    "2\t1\t월요일\t\t명사\t",
                    "3\t1\t일요일\t\t명사\t",
                    "4\t1\t식당\t\t명사\t",
                ) else emptyList()
            }
            val study = StudyRepository(db, catalog)
            val dao = db.diaryDao()
            val day1 = dao.insertEntry(DiaryEntry(date = "2026-12-01", createdAt = 1_000))
            val page1 = dao.insertPage(DiaryPage(entryId = day1, createdAt = 1_000, updatedAt = 1_000))
            // Página 1 previa: 여동생 usada bien.
            study.applyCorrection(
                dao.page(page1)!!,
                CorrectionResponse(emptyList(), emptyList(), listOf(UsedItemDto(null, "여동생", "sustantivo", correct = true))),
                now = 1_000L,
            )

            // Página 2, 1.ª revisión (mala lectura): falsos fallos en 여동생 y 월요일; 식당 marcada bien.
            val day2 = dao.insertEntry(DiaryEntry(date = "2026-12-06", createdAt = 100_000))
            val page2 = dao.insertPage(DiaryPage(entryId = day2, createdAt = 100_000, updatedAt = 100_000))
            study.applyCorrection(
                dao.page(page2)!!,
                CorrectionResponse(
                    emptyList(),
                    emptyList(),
                    listOf(
                        UsedItemDto(null, "여동생", "sustantivo", correct = false),
                        UsedItemDto(null, "월요일", "sustantivo", correct = false),
                        UsedItemDto(null, "식당", "sustantivo", correct = true),
                    ),
                ),
                now = 100_000L,
            )
            val sisterId = db.studyDao().findWord("여동생")!!.id
            val mondayId = db.studyDao().findWord("월요일")!!.id
            assertEquals(1, db.memoryDao().get(ItemType.WORD, sisterId)!!.lapses)
            assertEquals(1, db.memoryDao().get(ItemType.WORD, mondayId)!!.lapses)

            // Re-revisión con replaceReview = true y lectura limpia: 여동생 bien, 일요일 bien, 식당 fallo; sin 월요일.
            study.applyCorrection(
                dao.page(page2)!!,
                CorrectionResponse(
                    emptyList(),
                    emptyList(),
                    listOf(
                        UsedItemDto(null, "여동생", "sustantivo", correct = true),
                        UsedItemDto(null, "일요일", "sustantivo", correct = true),
                        UsedItemDto(null, "식당", "sustantivo", correct = false),
                    ),
                ),
                now = 200_000L,
                replaceReview = true,
            )

            assertNull(db.studyDao().findWord("월요일"))
            val sundayId = db.studyDao().findWord("일요일")!!.id
            assertNull("월요일 no estuvo en la página limpia: su memoria debe desaparecer", db.memoryDao().get(ItemType.WORD, mondayId))
            val sisterMem = db.memoryDao().get(ItemType.WORD, sisterId)!!
            assertEquals(2, sisterMem.reps)
            assertEquals(0, sisterMem.lapses)
            val restaurantMem = db.memoryDao().get(ItemType.WORD, db.studyDao().findWord("식당")!!.id)!!
            assertEquals(1, restaurantMem.reps)
            assertEquals(1, restaurantMem.lapses)
            assertNotNull(db.memoryDao().get(ItemType.WORD, sundayId))

            val pageReviews = study.observePageReviews(page2).first()
            assertEquals(setOf("여동생", "일요일", "식당"), pageReviews.map { it.label }.toSet())
            assertTrue(pageReviews.first { it.label == "식당" }.isNew)
            assertTrue(pageReviews.first { it.label == "식당" }.isFailed)
            assertFalse(pageReviews.first { it.label == "여동생" }.isFailed)

            val recent = study.observeRecentReviews(limit = 10).first()
            assertEquals(setOf("여동생", "일요일", "식당"), recent.map { it.label }.toSet())
        } finally {
            db.close()
        }
    }

    @Test
    fun promptDeCorreccionAclaraOkFalseEItemId() {
        val prompt = Prompts.correction("", "3A", 3, emptyList(), "오늘은 좋은 날이었어요.", hasImage = false)
        assertTrue("Debe restringir ok:false al ítem fallado", "SOLO si esa palabra o gramática específica falló" in prompt)
        assertTrue("Debe explicar item_id en correcciones", "\"item_id\": si el error es de un ítem" in prompt)
    }
}
