package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.PromptItem
import com.jorge.koreandiary.anki.ConversationCards
import com.jorge.koreandiary.anki.ConversationWordOrigin
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.SentenceEdit
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.conversation.ExternalAskedItem
import com.jorge.koreandiary.conversation.ExternalChatParser
import com.jorge.koreandiary.conversation.ExternalChatPrompts
import com.jorge.koreandiary.conversation.ExternalChatSession
import com.jorge.koreandiary.conversation.ExternalChatStore
import com.jorge.koreandiary.conversation.ExternalSentenceGrammar
import com.jorge.koreandiary.conversation.ExternalSentenceItem
import com.jorge.koreandiary.conversation.ExternalSentenceReason
import com.jorge.koreandiary.conversation.ExternalSentenceWord
import com.jorge.koreandiary.conversation.ExternalUsedItem
import com.jorge.koreandiary.data.ExternalStudyAction
import com.jorge.koreandiary.data.ItemSource
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.EventKind
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.settings.AppSettings
import com.jorge.koreandiary.srs.Fsrs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ExternalChatTest {

    private fun testCatalog() = StandardCatalog { path ->
        when (path) {
            "vocab.tsv" -> listOf(
                "1\t1\t약속\t\t명사\t약속을 지키다",
                "2\t2\t미루다\t\t동사\t약속을 미루다",
                "3\t3\t줄이다\t\t동사\t비용을 줄이다",
                "4\t3\t밀리다\t\t동사\t일이 밀리다",
                "5\t2\t회의\t\t명사\t회의에 참석하다",
            )
            "grammar.tsv" -> listOf(
                "1\t2\t연결어미\t-느라고\t\tpor estar haciendo",
                "2\t3\t연결어미\t-(으)ㄹ 텐데\t\tdebe de",
            )
            else -> emptyList()
        }
    }

    private fun memoryDb(): AppDatabase = Room.inMemoryDatabaseBuilder<AppDatabase>()
        .setDriver(BundledSQLiteDriver())
        .build()

    @Test
    fun startAndSummaryPromptsIncludeProfileDiaryTargetsAndSchema() {
        val targets = listOf(
            PromptItem("w1", "약속", "sustantivo"),
            PromptItem("g2", "-느라고", "gramática"),
        )
        val start = ExternalChatPrompts.startPrompt(
            profile = "Ingeniero en Lima",
            level = "3A",
            standardLevel = 3,
            topic = "mi diario de hoy",
            diaryText = "오늘 일이 많아서 피곤했어요.",
            targets = targets,
        )
        assertTrue(start.contains("Ingeniero en Lima"))
        assertTrue(start.contains("3A"))
        assertTrue(start.contains("오늘 일이 많아서 피곤했어요."))
        assertTrue(start.contains("w1: 약속"))
        assertTrue(start.contains("g2: -느라고"))
        assertTrue(start.contains("¿cómo se dice"))

        val summary = ExternalChatPrompts.summaryPrompt("3A", 3, targets)
        assertTrue(summary.contains("\"usados\""))
        assertTrue(summary.contains("\"ayuda\""))
        assertTrue(summary.contains("\"consultadas\""))
        assertTrue(summary.contains("\"oraciones\""))
        assertTrue(summary.contains("no_entendi"))
        assertTrue(summary.contains("corregida"))
        assertTrue(summary.contains("natural"))
        assertTrue(summary.contains("w1 | 약속"))
    }

    @Test
    fun parserDecodesFencedJsonDeduplicatesAskedAgainstUsedAndRoundTrips() {
        val raw = """
            Aquí tienes el resumen:
            ```json
            {
              "tema": "Planes de fin de semana",
              "duracion_min": 12,
              "comentario": "Muy buena fluidez hoy.",
              "usados": [
                {"f": "약속", "t": "n", "ok": true, "ayuda": false, "en": "appointment", "es": "cita", "id": "w1"},
                {"f": "줄이다", "t": "v", "ok": true, "ayuda": true, "en": "to reduce", "es": "reducir"},
                {"f": "-느라고", "t": "g", "ok": false, "ayuda": false, "es": "por estar haciendo"}
              ],
              "consultadas": [
                {"f": "약속", "t": "n", "en": "appointment", "es": "cita"},
                {"f": "미루다", "t": "v", "en": "to postpone", "es": "postergar"},
                "밀리다"
              ],
              "oraciones": [
                {
                  "k": "일이 밀려서 약속을 다음 주로 미뤘어요.",
                  "en": "Work piled up, so I postponed my plans to next week.",
                  "motivo": "no_entendi",
                  "nota": "Preguntaste por 밀리다 y 미루다.",
                  "gramatica": [{"f": "-아서/어서", "nota": "causa"}],
                  "palabras": [
                    {"f": "밀리다", "t": "v", "en": "to pile up", "es": "acumularse"},
                    {"f": "미루다", "t": "v", "en": "to postpone", "es": "postergar"}
                  ]
                },
                {
                  "k": "비용을 줄이려고 해요.",
                  "en": "I'm trying to cut costs.",
                  "motivo": "natural",
                  "nota": "Más natural que lo que dijiste."
                }
              ]
            }
            ```
        """.trimIndent()

        val parsed = ExternalChatParser.parse(raw)
        assertEquals("Planes de fin de semana", parsed.topic)
        assertEquals(12, parsed.durationMin)
        assertEquals("Muy buena fluidez hoy.", parsed.comment)
        assertEquals(3, parsed.used.size)
        assertTrue(parsed.used[1].helped)
        assertFalse(parsed.used[2].correct)
        assertTrue(parsed.used[2].isGrammar)

        // «약속» ya estaba en usados: debe quedar deduplicado de consultadas.
        assertEquals(listOf("미루다", "밀리다"), parsed.asked.map { it.form })
        assertEquals(2, parsed.sentences.size)
        assertEquals(ExternalSentenceReason.MISUNDERSTOOD, parsed.sentences[0].reason)
        assertEquals(ExternalSentenceReason.NATURAL, parsed.sentences[1].reason)

        // Round-trip JSON
        val roundTripped = ExternalChatParser.decode(ExternalChatParser.encode(parsed))
        assertEquals(parsed, roundTripped)

        // Si la IA repite un ítem en "usados", fusiona priorizando fallo > ayuda > bien y completando glosas.
        val dupUsed = ExternalChatParser.parse(
            """
            {
              "tema": "Repetidos",
              "usados": [
                {"f": "약속", "t": "n", "ok": true, "ayuda": false, "es": "cita"},
                {"f": "약속", "t": "n", "ok": false, "ayuda": true, "en": "appointment", "id": "w1"}
              ]
            }
            """.trimIndent()
        )
        assertEquals(1, dupUsed.used.size)
        assertFalse(dupUsed.used.single().correct)
        assertTrue(dupUsed.used.single().helped)
        assertEquals("appointment", dupUsed.used.single().english)
        assertEquals("cita", dupUsed.used.single().meaningEs)
        assertEquals("w1", dupUsed.used.single().itemRef)
    }

    @Test(expected = ParseException::class)
    fun parserRejectsEmptySummary() {
        ExternalChatParser.parse("""{"tema": "Vacío", "usados": [], "consultadas": [], "oraciones": []}""")
    }

    @Test
    fun studyApplyExternalChatAppliesFsrsRulesAndPendingWordsCorrectly() = runBlocking {
        val db = memoryDb()
        try {
            val studyDao = db.studyDao()
            val memoryDao = db.memoryDao()
            val repo = StudyRepository(db, testCatalog(), KiwiFixtures.dictionary)
            val now = 1_765_000_000_000L

            val wSpontaneous = studyDao.insertWord(Word(baseForm = "약속", type = "sustantivo", meaning = "cita", source = ItemSource.IMPORT))
            val wHelped = studyDao.insertWord(Word(baseForm = "회의", type = "sustantivo", meaning = "reunión", source = ItemSource.IMPORT))
            val wExistingAsked = studyDao.insertWord(Word(baseForm = "밀리다", type = "verbo", meaning = "acumularse", source = ItemSource.IMPORT))

            val used = listOf(
                ExternalUsedItem("약속", "sustantivo", correct = true, helped = false, meaningEs = "cita"),
                ExternalUsedItem("회의", "sustantivo", correct = true, helped = true, meaningEs = "reunión"),
                ExternalUsedItem("줄이다", "verbo", correct = true, helped = true, meaningEs = "reducir"),
                ExternalUsedItem("-느라고", "gramatica", correct = false, helped = false, meaningEs = "por estar haciendo"),
                ExternalUsedItem("쀍뛣", "sustantivo", correct = true, helped = false, meaningEs = "inventada"),
                // Gramática inválida -> en vista previa es SKIP (no PENDING_REVIEW) y se omite al aplicar.
                ExternalUsedItem("no_es_gramatica", "gramatica", correct = true, helped = false),
            )
            val asked = listOf(
                // Ya usada arriba -> debe deduplicarse (usados gana).
                ExternalAskedItem("약속", "sustantivo", meaningEs = "cita"),
                // Ya estaba en Estudio -> AGAIN (EventKind.ASKED).
                ExternalAskedItem("밀리다", "verbo", meaningEs = "acumularse"),
                // Nueva y real en diccionario/estándar -> entra a Estudio SIN estado FSRS ("sin usar").
                ExternalAskedItem("미루다", "verbo", meaningEs = "postergar"),
                // Inventada -> «Por revisar».
                ExternalAskedItem("꽐뢀", "sustantivo", meaningEs = "inexistente"),
                ExternalAskedItem("gramatica_invalida", "gramatica"),
            )

            // 1. Vista previa antes de aplicar (incluye validación de itemRef equivocado, D-15).
            val preview = repo.previewExternalChat(
                used + ExternalUsedItem("약속", "sustantivo", correct = true, itemRef = "g999"),
                asked,
            )
            assertEquals(ExternalStudyAction.UPDATE_EXISTING, preview.usedActions["약속" to false])
            assertEquals(ExternalStudyAction.ADD_NEW, preview.usedActions["줄이다" to false])
            assertEquals(ExternalStudyAction.PENDING_REVIEW, preview.usedActions["쀍뛣" to false])
            assertEquals(ExternalStudyAction.SKIP, preview.usedActions["no_es_gramatica" to true])
            assertEquals(ExternalStudyAction.UPDATE_EXISTING, preview.askedActions["밀리다" to false])
            assertEquals(ExternalStudyAction.ADD_NEW, preview.askedActions["미루다" to false])
            assertEquals(ExternalStudyAction.PENDING_REVIEW, preview.askedActions["꽐뢀" to false])
            assertEquals(ExternalStudyAction.SKIP, preview.askedActions["gramatica_invalida" to true])

            // 2. Aplicar a Estudio
            val summary = repo.applyExternalChat(sessionId = 1L, used = used, asked = asked, now = now)
            assertEquals(4, summary.reviewedUsed) // 약속, 회의, 줄이다, -느라고
            assertEquals(1, summary.newUsedWords) // 줄이다
            assertEquals(1, summary.newUsedGrammar) // -느라고
            assertEquals(1, summary.askedAgain) // 밀리다
            assertEquals(1, summary.askedNewWords) // 미루다
            assertEquals(2, summary.pending) // 쀍뛣, 꽐뢀

            // Verificar eventos y calificaciones exactas
            val evSpont = memoryDao.ratedEventsForItem(ItemType.WORD, wSpontaneous)
            assertEquals("약속 solo debe calificarse una vez (usados gana sobre consultadas)", 1, evSpont.size)
            assertEquals(Fsrs.Rating.GOOD.value, evSpont.single().rating)
            assertEquals(EventKind.CORRECT_SPONTANEOUS, evSpont.single().kind)

            val evHelped = memoryDao.ratedEventsForItem(ItemType.WORD, wHelped)
            assertEquals(Fsrs.Rating.HARD.value, evHelped.single().rating)
            assertEquals(EventKind.CORRECT_SUGGESTED, evHelped.single().kind)

            val newUsedWord = studyDao.findWord("줄이다")
            assertNotNull(newUsedWord)
            assertEquals(ItemSource.CONVERSATION, newUsedWord!!.source)
            val evNewHelped = memoryDao.ratedEventsForItem(ItemType.WORD, newUsedWord.id)
            assertEquals(Fsrs.Rating.HARD.value, evNewHelped.single().rating)
            assertEquals(EventKind.DISCOVERED, evNewHelped.single().kind)

            val newGrammar = studyDao.findGrammar("-느라고")
            assertNotNull(newGrammar)
            assertEquals(ItemSource.CONVERSATION, newGrammar!!.source)
            assertTrue(
                "La gramática de conversación debe participar en sugerencias",
                newGrammar.id in studyDao.grammarIdsForLevels(listOf("3A")),
            )
            val evGrammar = memoryDao.ratedEventsForItem(ItemType.GRAMMAR, newGrammar.id)
            assertEquals(Fsrs.Rating.AGAIN.value, evGrammar.single().rating)
            assertEquals(EventKind.DISCOVERED, evGrammar.single().kind)

            val evAskedExisting = memoryDao.ratedEventsForItem(ItemType.WORD, wExistingAsked)
            assertEquals(Fsrs.Rating.AGAIN.value, evAskedExisting.single().rating)
            assertEquals(EventKind.ASKED, evAskedExisting.single().kind)

            val newAskedWord = studyDao.findWord("미루다")
            assertNotNull("미루다 debe entrar a Estudio como nueva", newAskedWord)
            assertEquals(ItemSource.CONVERSATION, newAskedWord!!.source)
            assertNull("Nueva consultada entra sin estado FSRS («sin usar»)", memoryDao.get(ItemType.WORD, newAskedWord.id))

            assertNull(studyDao.findWord("쀍뛣"))
            assertNull(studyDao.findWord("꽐뢀"))
            val pending = studyDao.observePendingWords().first().map { it.baseForm }.toSet()
            assertEquals(setOf("쀍뛣", "꽐뢀"), pending)

            // Al editar una gramática existente, excludeId evita marcarla a sí misma como «ya en tu lista».
            val hintsWithSelf = repo.suggestGrammarDrafts("느라고")
            assertTrue(hintsWithSelf.first { it.pattern == "-느라고" }.alreadyMine)
            val hintsExcludingSelf = repo.suggestGrammarDrafts("느라고", excludeId = newGrammar.id)
            assertFalse(hintsExcludingSelf.first { it.pattern == "-느라고" }.alreadyMine)
        } finally {
            db.close()
        }
    }

    /**
     * La marca «ya registrada» se guarda aparte de la base: si la app se cerraba justo entre las dos cosas (o
     * salías de la pantalla), el botón volvía a aparecer y la conversación contaba dos veces en el repaso.
     */
    @Test
    fun theSameConversationNeverCountsTwice() = runBlocking {
        val db = memoryDb()
        try {
            val repo = StudyRepository(db, testCatalog(), KiwiFixtures.dictionary)
            val dao = db.studyDao()
            val known = dao.insertWord(Word(baseForm = "약속", type = "sustantivo", source = ItemSource.IMPORT))
            dao.insertWord(Word(baseForm = "밀리다", type = "verbo", source = ItemSource.IMPORT))
            val used = listOf(ExternalUsedItem("약속", "sustantivo", correct = true, helped = false))
            val asked = listOf(ExternalAskedItem("밀리다", "verbo"), ExternalAskedItem("미루다", "verbo"))

            assertFalse(repo.applyExternalChat(sessionId = 7L, used = used, asked = asked, now = 1_000L).alreadyApplied)
            val events = db.syncDao().events()
            val memory = db.memoryDao().get(ItemType.WORD, known)
            assertEquals(setOf(StudyRepository.externalChatOrigin(7L)), events.map { it.originPage }.toSet())

            val again = repo.applyExternalChat(sessionId = 7L, used = used, asked = asked, now = 9_000L)
            assertTrue(again.alreadyApplied)
            assertEquals(0, again.totalApplied)
            assertEquals(events, db.syncDao().events())
            assertEquals(memory, db.memoryDao().get(ItemType.WORD, known))

            // Otra conversación con la misma palabra sí cuenta.
            assertEquals(1, repo.applyExternalChat(sessionId = 8L, used = used, asked = emptyList(), now = 9_000L).reviewedUsed)
            assertEquals(2, db.memoryDao().ratedEventsForItem(ItemType.WORD, known).size)
        } finally {
            db.close()
        }
    }

    /** Solo palabras nuevas consultadas: no se califican, y la segunda vez tampoco pasan por olvidadas. */
    @Test
    fun aConversationWithOnlyNewQuestionsAlsoCountsOnce() = runBlocking {
        val db = memoryDb()
        try {
            val repo = StudyRepository(db, testCatalog(), KiwiFixtures.dictionary)
            val asked = listOf(ExternalAskedItem("미루다", "verbo"))
            assertEquals(1, repo.applyExternalChat(sessionId = 7L, used = emptyList(), asked = asked, now = 1_000L).askedNewWords)
            val word = db.studyDao().findWord("미루다")!!
            assertTrue(repo.applyExternalChat(sessionId = 7L, used = emptyList(), asked = asked, now = 9_000L).alreadyApplied)
            assertNull("Sigue «sin usar»", db.memoryDao().get(ItemType.WORD, word.id))
            assertTrue(db.memoryDao().ratedEventsForItem(ItemType.WORD, word.id).isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun conversationCardsBuildsMaruSentencesAndWordsWithIntegrityAndNoUnrelatedContext() {
        val summary = ExternalChatParser.decode(
            ExternalChatParser.encode(
                com.jorge.koreandiary.conversation.ExternalChatSummary(
                    topic = "Trabajo y planes",
                    used = listOf(
                        ExternalUsedItem("줄이다", "verbo", correct = false, english = "to reduce", meaningEs = "reducir"),
                        ExternalUsedItem("약속", "sustantivo", correct = true, helped = false, english = "appointment", meaningEs = "cita"),
                        ExternalUsedItem("회의", "sustantivo", correct = true, helped = true, english = "meeting", meaningEs = "reunión"),
                    ),
                    asked = listOf(
                        ExternalAskedItem("미루다", "verbo", english = "to postpone", meaningEs = "postergar"),
                        ExternalAskedItem("불가능하다", "adjetivo", english = "impossible", meaningEs = "imposible"),
                        ExternalAskedItem("쀍뛣", "sustantivo", english = "fake", meaningEs = "inventada"),
                    ),
                    sentences = listOf(
                        ExternalSentenceItem(
                            korean = "일이 밀려서 약속을 다음 주로 미뤘어요.",
                            english = "Work piled up, so I postponed my plans to next week.",
                            reason = ExternalSentenceReason.MISUNDERSTOOD,
                            note = "Preguntaste por 미루다.",
                            grammar = listOf(ExternalSentenceGrammar("-아서/어서", "causa")),
                            words = listOf(ExternalSentenceWord("미루다", "verbo", "to postpone", "postergar")),
                        ),
                        ExternalSentenceItem(
                            korean = "지출을 줄이려고 해요.",
                            english = "I'm trying to cut spending.",
                            reason = ExternalSentenceReason.NATURAL,
                            note = "Suena más natural.",
                            words = listOf(
                                // 줄이다 ya es FAILED: no debe promoverse a ASKED ni premarcarse por aparecer en la oración.
                                ExternalSentenceWord("줄이다", "verbo", "to reduce", "reducir"),
                                // 지출 solo aparece en una oración «Más natural»: tampoco debe premarcarse como ASKED.
                                ExternalSentenceWord("지출", "sustantivo", "spending", "gasto"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val rawKey = "s:" + WorkbookCards.normalized("일이 밀려서 약속을 다음 주로 미뤘어요.")
        val edits = mapOf(
            rawKey to SentenceEdit(
                sentence = "일이 너무 밀려서 약속을 다음 주로 미뤘어요.",
                translation = "Work piled up too much, so I postponed my plans.",
            ),
        )

        val sentences = ConversationCards.sentences(
            summary = summary,
            dictionary = KiwiFixtures.dictionary,
            analyzer = null,
            source = ConversationCards.source(summary.topic),
            month = "2026-12",
            edits = edits,
        )
        assertEquals(2, sentences.size)
        assertTrue(sentences[0].preselected)
        assertTrue(sentences[0].edited)
        assertEquals("일이 너무 밀려서 약속을 다음 주로 미뤘어요.", sentences[0].card.sentence)
        assertTrue(sentences[0].card.words.isNotEmpty())
        assertTrue(MaruCards.sentenceFields(sentences[0].card)["Grammar"]!!.contains("-아서/어서"))
        assertTrue(ConversationCards.CONVERSATION_TAG in sentences[0].card.tags)
        assertFalse("Las oraciones «Más natural» vienen desmarcadas", sentences[1].preselected)

        val words = ConversationCards.words(
            summary = summary,
            dictionary = KiwiFixtures.dictionary,
            catalog = testCatalog(),
            analyzer = null,
            source = ConversationCards.source(summary.topic),
            month = "2026-12",
            edits = edits,
        )
        val byWord = words.associateBy { it.card.word }

        // 미루다: ASKED verificada -> premarcada, con la oración editada donde aparece conjugada (미뤘어요).
        val miruda = byWord.getValue("미루다")
        assertEquals(ConversationWordOrigin.ASKED, miruda.origin)
        assertTrue(miruda.verified)
        assertTrue(miruda.preselected)
        assertEquals("일이 너무 밀려서 약속을 다음 주로 미뤘어요.", miruda.card.sentence)
        assertEquals("미뤘어요", miruda.card.surface)

        // 쀍뛣: ASKED no verificada -> NUNCA premarcada (D-06).
        val fake = byWord.getValue("쀍뛣")
        assertFalse(fake.verified)
        assertFalse(fake.preselected)
        assertEquals("No debe adjuntar una oración ajena (D-14)", "", fake.card.sentence)

        // 줄이다: FAILED -> primaria, sin premarcar aunque aparezca en palabras de una oración, con Usage de VerbUsage.
        val jurida = byWord.getValue("줄이다")
        assertEquals(ConversationWordOrigin.FAILED, jurida.origin)
        assertFalse(jurida.origin.secondary)
        assertFalse(jurida.preselected)
        assertEquals("지출을 줄이려고 해요.", jurida.card.sentence)
        assertTrue("Debe llenar el campo Usage de v3", jurida.card.usage.contains("줄다"))

        // 불가능하다: prefijo productivo (D-17) debe llenar Usage en ConversationCards también.
        val bulganeung = byWord.getValue("불가능하다")
        assertTrue("Debe incluir descomposición de prefijo en Usage", bulganeung.card.usage.contains("불- (不, no) + 가능하다"))

        // 지출: solo salió en oración «Más natural» -> no se premarca como ASKED.
        val jichul = byWord.getValue("지출")
        assertEquals(ConversationWordOrigin.PRACTICED, jichul.origin)
        assertFalse(jichul.preselected)

        // 회의: HELPED -> primaria sin oración ajena (ninguna oración de la sesión menciona 회의).
        val hoeui = byWord.getValue("회의")
        assertEquals(ConversationWordOrigin.HELPED, hoeui.origin)
        assertEquals("No debe adjuntar oración que no menciona 회의 (D-14)", "", hoeui.card.sentence)

        // 약속: PRACTICED -> secundaria (bloque desplegable), disponible para elegir.
        val yaksok = byWord.getValue("약속")
        assertEquals(ConversationWordOrigin.PRACTICED, yaksok.origin)
        assertTrue(yaksok.origin.secondary)
        assertFalse(yaksok.preselected)
    }

    @Test
    fun aWordOfTheChatTakesWhatItMeansInTheSentenceOfItsCard() {
        val rules = "교통 규칙을 지켜야 해요."
        val summary = com.jorge.koreandiary.conversation.ExternalChatSummary(
            topic = "Reglas",
            asked = listOf(
                ExternalAskedItem("지키다", "verbo", english = "to protect", meaningEs = "proteger, defender"),
                ExternalAskedItem("정", "sustantivo", english = "tablet", meaningEs = "pastillas, comprimidos"),
            ),
            sentences = listOf(
                ExternalSentenceItem(
                    korean = rules, english = "You must follow the traffic rules.", reason = ExternalSentenceReason.MISUNDERSTOOD,
                    words = listOf(ExternalSentenceWord("지키다", "verbo", "to follow", "cumplir, obedecer, respetar")),
                ),
            ),
        )
        val (rule, tablet) = ConversationCards.words(summary, KiwiFixtures.dictionary, testCatalog(), null, "Conversación", "2026-12")
        assertEquals(listOf(rules, "to follow", "respetar"), listOf(rule.card.sentence, rule.card.meaningEn, rule.card.meaningEs))
        assertFalse(rule.meaningByAi)
        // El diccionario no tiene ese significado: va el del chat y se avisa (D-23).
        assertEquals("pastillas, comprimidos" to true, tablet.card.meaningEs to tablet.meaningByAi)
    }

    @Test
    fun externalChatStorePersistsSessionsAndEditsAndConversationDecksAreIndependent() = runBlocking {
        val dir = Files.createTempDirectory("ext_chat_store").toFile()
        try {
            val store = ExternalChatStore(dir)
            val summary = ExternalChatParser.parse(
                """{"tema": "Café", "usados": [{"f": "커피", "t": "n", "ok": true}], "oraciones": [{"k": "커피를 마셨어요.", "en": "I drank coffee.", "motivo": "corregida"}]}""",
            )
            val rawKey = "s:" + WorkbookCards.normalized("커피를 마셨어요.")
            val session = ExternalChatSession(
                id = 1001L,
                createdAt = 1001L,
                rawJson = "{}",
                summary = summary,
                fsrsApplied = true,
                studySummaryText = "Registrado en Estudio: 1 practicado.",
                ankiSent = setOf("w:커피"),
                ankiSentenceEdits = mapOf(rawKey to SentenceEdit("따뜻한 커피를 마셨어요.", "I drank warm coffee.")),
            )
            store.save(session)
            val loaded = store.load(1001L)
            assertEquals(session, loaded)
            assertEquals(1, store.sessions.value.size)

            // Actualización atómica: preserva cambios previos sin pisar fsrsApplied ni ankiSent.
            store.update(1001L) { cur -> cur.copy(ankiSent = cur.ankiSent + "s:커피를 마셨어요") }
            val afterUpdate = store.load(1001L)!!
            assertTrue(afterUpdate.fsrsApplied)
            assertEquals(setOf("w:커피", "s:커피를 마셨어요"), afterUpdate.ankiSent)

            store.delete(1001L)
            assertTrue(store.sessions.value.isEmpty())
            assertNull(store.load(1001L))
        } finally {
            dir.deleteRecursively()
        }

        // Los mazos de conversación son independientes de los de workbook/Estudio.
        val base = AppSettings(level = "3A", ankiWordDeck = "Coreano::3A::Words", ankiSentenceDeck = "Coreano::3A::Sentences")
        assertEquals("Coreano::3A::Words", base.ankiConversationDeck(words = true))
        assertEquals("Coreano::3A::Sentences", base.ankiConversationDeck(words = false))

        val custom = base.copy(
            ankiConvWordDeck = "Coreano::3 Conversation::Words",
            ankiConvSentenceDeck = "Coreano::3 Conversation::Sentences",
        )
        assertEquals("Coreano::3 Conversation::Words", custom.ankiConversationDeck(words = true))
        assertEquals("Coreano::3 Conversation::Sentences", custom.ankiConversationDeck(words = false))
        assertEquals("Coreano::3A::Words", custom.ankiDeck(words = true))
        assertEquals("Coreano::3A::Sentences", custom.ankiDeck(words = false))
    }
}
