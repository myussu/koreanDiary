package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.anki.AnkiBatchOutcome
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.CardAudio
import com.jorge.koreandiary.anki.GrammarNote
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.anki.SentenceWord
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.desktop.anki.AnkiConnectClient
import com.jorge.koreandiary.desktop.anki.DesktopAnkiAudio
import com.jorge.koreandiary.desktop.anki.DesktopAnkiBridge
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.kiwi.KiwiService
import com.jorge.koreandiary.listen.PcmAudio
import com.jorge.koreandiary.settings.AppSettings
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class AnkiConnectClientTest {

    @Test
    fun readsOnlyOwnCoreanoVocabDecksAndSendsNewWordToCustomDeck() = runBlocking {
        val createdDecks = CopyOnWriteArrayList<String>()
        val addedNotes = CopyOnWriteArrayList<JSONObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val req = JSONObject(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val action = req.getString("action")
            val params = req.optJSONObject("params") ?: JSONObject()
            val result: Any = when (action) {
                "deckNames" -> JSONArray(
                    listOf(
                        "Coreano::2 Media::Words",
                        "Coreano::2 Media::Sentences",
                        "Coreano::4A::Words",
                        "Coreano::4A::Sentences",
                        "Coreano::Korean Vocabulary by Evita",
                        "3A::1과",
                    ) + createdDecks,
                )
                "modelNames" -> JSONArray(listOf(MaruCards.WORD_MODEL, "Korean Vocab"))
                "createDeck" -> {
                    createdDecks += params.getString("deck")
                    1L
                }
                "findCards" -> {
                    val q = params.getString("query")
                    when {
                        q.contains("Coreano::2 Media::Words") -> JSONArray(listOf(101L, 102L))
                        q.contains("Coreano::4A::Words") -> JSONArray(listOf(201L, 202L))
                        // En Evita la consulta pide prop:ivl>=21 -is:suspended: devuelve maduras (y simulamos una suspendida/nueva extra para probar el filtro local).
                        q.contains("Coreano::Korean Vocabulary by Evita") && q.contains("prop:ivl>=21") -> JSONArray(listOf(901L, 902L, 903L, 904L))
                        // Evita tiene 학교 como NUEVA: no debe bloquear envío a mazo propio.
                        q.contains("학교") -> JSONArray(listOf(901L))
                        // 동생 está MADURA en Evita: sí debe contarse y evitar duplicado.
                        q.contains("동생") -> JSONArray(listOf(902L))
                        // 의도 ya está en mazo propio 2 Media::Words (y también madura en Evita: gana 2 Media).
                        q.contains("의도") -> JSONArray(listOf(101L, 904L))
                        else -> JSONArray()
                    }
                }
                "cardsInfo" -> {
                    val ids = params.getJSONArray("cards")
                    JSONArray().apply {
                        for (i in 0 until ids.length()) {
                            when (ids.getLong(i)) {
                                101L -> put(JSONObject().put("cardId", 101L).put("note", 1001L).put("deckName", "Coreano::2 Media::Words").put("type", 2).put("interval", 30))
                                102L -> put(JSONObject().put("cardId", 102L).put("note", 1002L).put("deckName", "Coreano::2 Media::Words").put("type", 2).put("interval", 6))
                                201L -> put(JSONObject().put("cardId", 201L).put("note", 2001L).put("deckName", "Coreano::4A::Words").put("type", 0).put("interval", 0))
                                202L -> put(JSONObject().put("cardId", 202L).put("note", 2002L).put("deckName", "Coreano::4A::Words").put("type", 2).put("interval", 25))
                                901L -> put(JSONObject().put("cardId", 901L).put("note", 9001L).put("deckName", "Coreano::Korean Vocabulary by Evita").put("type", 0).put("interval", 0).put("queue", 0))
                                902L -> put(JSONObject().put("cardId", 902L).put("note", 9002L).put("deckName", "Coreano::Korean Vocabulary by Evita").put("type", 2).put("interval", 45).put("queue", 2))
                                903L -> put(JSONObject().put("cardId", 903L).put("note", 9003L).put("deckName", "Coreano::Korean Vocabulary by Evita").put("type", 2).put("interval", 45).put("queue", -1))
                                904L -> put(JSONObject().put("cardId", 904L).put("note", 9004L).put("deckName", "Coreano::Korean Vocabulary by Evita").put("type", 2).put("interval", 30).put("queue", 2))
                            }
                        }
                    }
                }
                "notesInfo" -> {
                    val ids = params.getJSONArray("notes")
                    JSONArray().apply {
                        for (i in 0 until ids.length()) {
                            when (ids.getLong(i)) {
                                1001L -> put(note(1001L, MaruCards.WORD_MODEL, mapOf("Word" to "의도", "POS" to "noun", "MeaningEs" to "intención", "Level" to "4급")))
                                1002L -> put(note(1002L, MaruCards.WORD_MODEL, mapOf("Word" to "맞다", "POS" to "verb", "Meaning" to "be right")))
                                // 장점 repetida: una en Korean Vocab (NEW) y otra en Maru Korean (MATURE) -> gana MATURE.
                                2001L -> put(note(2001L, "Korean Vocab", mapOf("Korean" to "장점", "English" to "strength")))
                                2002L -> put(note(2002L, MaruCards.WORD_MODEL, mapOf("Word" to "장점", "POS" to "noun", "MeaningEs" to "mérito", "Level" to "3급")))
                                9001L -> put(note(9001L, "Korean Vocab", mapOf("Korean" to "학교", "English" to "school")))
                                9002L -> put(note(9002L, "Korean Vocab", mapOf("Korean" to "동생", "English" to "younger sibling")))
                                9003L -> put(note(9003L, "Korean Vocab", mapOf("Korean" to "우유", "English" to "milk")))
                                9004L -> put(note(9004L, "Korean Vocab", mapOf("Korean" to "의도", "English" to "intention")))
                            }
                        }
                    }
                }
                "addNote" -> {
                    addedNotes += params.getJSONObject("note")
                    9999L
                }
                else -> JSONObject.NULL
            }
            val respBytes = JSONObject().put("result", result).put("error", JSONObject.NULL).toString().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, respBytes.size.toLong())
            ex.responseBody.use { it.write(respBytes) }
        }
        server.start()

        try {
            val client = AnkiConnectClient("http://127.0.0.1:${server.address.port}")
            val (snap, imports) = client.readOwnVocab(now = 42L)

            assertEquals(4, snap.cards.size)
            assertEquals(AnkiStage.MATURE, snap.cards["의도"]?.stage)
            assertEquals("En empate de madurez, mazo propio debe ganar sobre Evita", "2 Media", snap.cards["의도"]?.deck)
            assertEquals(AnkiStage.LEARNING, snap.cards["맞다"]?.stage)
            assertEquals(AnkiStage.MATURE, snap.cards["장점"]?.stage)
            assertEquals(AnkiStage.MATURE, snap.cards["동생"]?.stage)
            assertEquals("Evita", snap.cards["동생"]?.deck)
            assertNull("Evita NUEVA no debe entrar", snap.cards["학교"])
            assertNull("Evita suspendida no debe entrar", snap.cards["우유"])
            assertEquals("intención", imports.first { it.baseForm == "의도" }.meaning)
            assertEquals("sustantivo", imports.first { it.baseForm == "의도" }.type)
            assertEquals("verbo", imports.first { it.baseForm == "맞다" }.type)
            assertEquals("De Evita solo se sabe el inglés", null to "younger sibling", imports.first { it.baseForm == "동생" }.let { it.meaning to it.meaningEn })
            assertEquals("intención" to null, imports.first { it.baseForm == "의도" }.let { it.meaning to it.meaningEn })

            // Enviar palabra a submazo personalizado que todavía no existe (aunque esté NUEVA en Evita).
            val sent = client.sendWord(WordCard(word = "학교", meaningEs = "escuela", meaningEn = "school", pos = "noun"), "Coreano::MiMazo::Words")
            assertTrue(sent.sent)
            assertTrue("Coreano::MiMazo::Words" in createdDecks)
            assertEquals(1, addedNotes.size)
            assertEquals("Coreano::MiMazo::Words", addedNotes[0].getString("deckName"))

            // Intentar enviar palabra que ya está en un mazo propio de Coreano -> detecta duplicado.
            val dup = client.sendWord(WordCard(word = "의도"), "Coreano::4A::Words")
            assertFalse(dup.sent)
            assertTrue(dup.alreadyExists)

            // Intentar enviar palabra que ya está MADURA en Evita -> también evita duplicado.
            val dupEvita = client.sendWord(WordCard(word = "동생"), "Coreano::4A::Words")
            assertFalse(dupEvita.sent)
            assertTrue(dupEvita.alreadyExists)
            assertEquals("Evita", dupEvita.deck)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun upgradesExistingMaruModelV2ToV3AndSendsUsageField() = runBlocking {
        val modelFields = CopyOnWriteArrayList(MaruCards.WORD_FIELDS.filter { it != "Usage" })
        var modelCss = "/* maru-model-v2 */\n.card {}"
        var templatesUpdated = false
        val addedNotes = CopyOnWriteArrayList<JSONObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val req = JSONObject(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val action = req.getString("action")
            val params = req.optJSONObject("params") ?: JSONObject()
            val result: Any = when (action) {
                "deckNames" -> JSONArray(listOf("Coreano::4A::Words"))
                "modelNames" -> JSONArray(listOf(MaruCards.WORD_MODEL))
                "modelFieldNames" -> JSONArray(modelFields.toList())
                "modelFieldAdd" -> {
                    modelFields += params.getString("fieldName")
                    JSONObject.NULL
                }
                "modelStyling" -> JSONObject().put("css", modelCss)
                "updateModelTemplates" -> {
                    templatesUpdated = true
                    JSONObject.NULL
                }
                "updateModelStyling" -> {
                    modelCss = params.getJSONObject("model").getString("css")
                    JSONObject.NULL
                }
                "findCards" -> JSONArray()
                "addNote" -> {
                    addedNotes += params.getJSONObject("note")
                    1234L
                }
                else -> JSONObject.NULL
            }
            val respBytes = JSONObject().put("result", result).put("error", JSONObject.NULL).toString().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, respBytes.size.toLong())
            ex.responseBody.use { it.write(respBytes) }
        }
        server.start()
        try {
            val client = AnkiConnectClient("http://127.0.0.1:${server.address.port}")
            val sent = client.sendWord(
                WordCard(
                    word = "줄이다",
                    meaningEn = "to reduce",
                    meaningEs = "reducir",
                    pos = "verb",
                    usage = "Causativo de 줄다 (disminuir · to decrease) · N을/를 줄이다",
                    tags = listOf("diario", "pos::verb", "verb::causative"),
                ),
                "Coreano::4A::Words",
            )
            assertTrue(sent.sent)
            assertTrue("Debe agregar el campo Usage al modelo v2", "Usage" in modelFields)
            assertTrue("Debe actualizar plantillas a v3", templatesUpdated)
            assertTrue("Debe actualizar CSS a maru-model-v3", modelCss.contains("maru-model-v3 "))
            assertEquals(1, addedNotes.size)
            val fields = addedNotes[0].getJSONObject("fields")
            assertEquals("verb", fields.getString("POS"))
            assertEquals("Causativo de 줄다 (disminuir · to decrease) · N을/를 줄이다", fields.getString("Usage"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun storesMediaCreatesMaruSentenceModelSendsAudioAndDetectsSentenceDuplicates() = runBlocking {
        val createdDecks = CopyOnWriteArrayList<String>()
        val createdModels = CopyOnWriteArrayList<String>()
        val storedMedia = CopyOnWriteArrayList<String>()
        val addedNotes = CopyOnWriteArrayList<JSONObject>()
        val storedSentenceNotes = CopyOnWriteArrayList<Pair<Long, String>>()
        val nextNoteId = AtomicInteger(700)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val req = JSONObject(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val action = req.getString("action")
            val params = req.optJSONObject("params") ?: JSONObject()
            val result: Any = when (action) {
                "deckNames" -> JSONArray(listOf("Coreano::3A::Words") + createdDecks)
                "createDeck" -> {
                    createdDecks += params.getString("deck")
                    1L
                }
                "modelNames" -> JSONArray(listOf(MaruCards.WORD_MODEL) + createdModels)
                "modelFieldNames" -> {
                    if (params.getString("modelName") == MaruCards.SENTENCE_MODEL) JSONArray(MaruCards.SENTENCE_FIELDS)
                    else JSONArray(MaruCards.WORD_FIELDS)
                }
                "modelStyling" -> JSONObject().put("css", "/* maru-model-v3 */\n/* maru-sentence-v2 */")
                "createModel" -> {
                    createdModels += params.getString("modelName")
                    JSONObject()
                }
                "storeMediaFile" -> {
                    val name = params.getString("filename")
                    storedMedia += name
                    name
                }
                "findCards" -> JSONArray()
                "findNotes" -> {
                    // Simula la búsqueda por subcadena real de Anki (`Sentence:"..."`).
                    val q = params.getString("query")
                    val terms = Regex("""Sentence:"([^"]+)"""").findAll(q).map { it.groupValues[1] }.toList()
                    val matchedIds = storedSentenceNotes
                        .filter { (_, stored) -> terms.any { term -> stored.contains(term) } }
                        .map { it.first }
                    JSONArray(matchedIds)
                }
                "notesInfo" -> {
                    val ids = params.getJSONArray("notes")
                    val wanted = (0 until ids.length()).map { ids.getLong(it) }.toSet()
                    JSONArray().apply {
                        storedSentenceNotes.filter { it.first in wanted }.forEach { (id, text) ->
                            put(note(id, MaruCards.SENTENCE_MODEL, mapOf("Sentence" to text)))
                        }
                    }
                }
                "addNote" -> {
                    val n = params.getJSONObject("note")
                    addedNotes += n
                    val id = nextNoteId.incrementAndGet().toLong()
                    if (n.getString("modelName") == MaruCards.SENTENCE_MODEL) {
                        storedSentenceNotes += id to n.getJSONObject("fields").getString("Sentence")
                    }
                    id
                }
                else -> JSONObject.NULL
            }
            val respBytes = JSONObject().put("result", result).put("error", JSONObject.NULL).toString().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, respBytes.size.toLong())
            ex.responseBody.use { it.write(respBytes) }
        }
        server.start()
        try {
            val client = AnkiConnectClient("http://127.0.0.1:${server.address.port}")
            val tag = client.storeMediaFile("diario_abc.wav", ByteArray(64) { 1 })
            assertEquals("[sound:diario_abc.wav]", tag)
            assertEquals(listOf("diario_abc.wav"), storedMedia.toList())

            val sentenceCard = SentenceCard(
                sentence = "일이 밀려서 약속을 미뤘어요.",
                translation = "Work piled up, so I postponed my plans.",
                words = listOf(SentenceWord("미루다", "미뤘어요", "미루다 + -었- + -어요", meaningEs = "postergar")),
                grammar = listOf(GrammarNote("-아서/어서", "causa")),
                source = "Conversación · Planes",
                tags = listOf("diario", "sentence", "diario::conversacion"),
            )
            val sent = client.sendSentence(sentenceCard, "Coreano::3 Conversation::Sentences", sentenceAudio = tag)
            assertTrue(sent.sent)
            assertTrue("Debe crear el tipo de nota Maru Korean Sentence", MaruCards.SENTENCE_MODEL in createdModels)
            assertTrue("Coreano::3 Conversation::Sentences" in createdDecks)
            val fields = addedNotes[0].getJSONObject("fields")
            assertEquals(tag, fields.getString("SentenceAudio"))
            assertTrue(fields.getString("Words").contains("미뤘어요"))
            assertTrue(fields.getString("Grammar").contains("-아서/어서"))

            // Misma oración sin punto final -> debe detectarla como duplicada.
            val noDot = sentenceCard.copy(sentence = "일이 밀려서 약속을 미뤘어요")
            val dup = client.sendSentence(noDot, "Coreano::3 Conversation::Sentences")
            assertFalse(dup.sent)
            assertTrue(dup.alreadyExists)
            assertTrue(WorkbookCards.key(noDot) in client.existingKeys(emptyList(), listOf(noDot)))

            // Subcadena de la oración ya guardada -> NO debe dar falso positivo de duplicado.
            val shorter = sentenceCard.copy(sentence = "약속을 미뤘어요.")
            assertFalse(
                "Una oración más corta contenida en otra existente no es duplicado",
                WorkbookCards.key(shorter) in client.existingKeys(emptyList(), listOf(shorter)),
            )
            val sentShorter = client.sendSentence(shorter, "Coreano::3 Conversation::Sentences")
            assertTrue("Debe permitir enviar una oración distinta aunque sea subcadena", sentShorter.sent)

            // Palabra con audio de palabra y de oración.
            val wordSent = client.sendWord(
                WordCard(word = "미루다", sentence = "일이 밀려서 약속을 미뤘어요.", surface = "미뤘어요", meaningEn = "to postpone"),
                "Coreano::3 Conversation::Words",
                wordAudio = "[sound:w.wav]",
                sentenceAudio = tag,
            )
            assertTrue(wordSent.sent)
            val wordFields = addedNotes[2].getJSONObject("fields")
            assertEquals("[sound:w.wav]", wordFields.getString("WordAudio"))
            assertEquals(tag, wordFields.getString("SentenceAudio"))
        } finally {
            server.stop(0)
        }
    }

    /** Un AnkiConnect de mentira para mandar lotes: [add] responde cada `addNote` con su error, o null si la tarjeta entró. */
    private fun batchTest(add: (HttpServer, String) -> String?, test: suspend (DesktopAnkiBridge) -> Unit) = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val req = JSONObject(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val action = req.getString("action")
            val params = req.optJSONObject("params") ?: JSONObject()
            val pair: Pair<Any, Any> = when (action) {
                "deckNames" -> JSONArray(listOf("Coreano::3 Conversation::Words")) to JSONObject.NULL
                "modelNames" -> JSONArray(listOf(MaruCards.WORD_MODEL, MaruCards.SENTENCE_MODEL)) to JSONObject.NULL
                "modelFieldNames" -> JSONArray(MaruCards.WORD_FIELDS) to JSONObject.NULL
                "modelStyling" -> JSONObject().put("css", "/* maru-model-v3 */") to JSONObject.NULL
                "findCards" -> JSONArray() to JSONObject.NULL
                "addNote" -> {
                    val fields = params.getJSONObject("note").getJSONObject("fields")
                    val error = add(server, fields.optString("Word").ifEmpty { fields.optString("Sentence") })
                    if (error == null) 101L to JSONObject.NULL else JSONObject.NULL to error
                }
                else -> JSONObject.NULL to JSONObject.NULL
            }
            val (result, error) = pair
            val respBytes = JSONObject().put("result", result).put("error", error).toString().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, respBytes.size.toLong())
            ex.responseBody.use { it.write(respBytes) }
        }
        server.start()
        val tmpDir = Files.createTempDirectory("desktop_anki_bridge_partial").toFile()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            test(
                DesktopAnkiBridge(
                    statusFile = File(tmpDir, "anki-status.json"),
                    dictionary = KoreanDictionary { emptyList() },
                    catalog = StandardCatalog { emptyList() },
                    kiwi = KiwiService(tmpDir, testScope),
                    onSnapshotChanged = {},
                    client = AnkiConnectClient("http://127.0.0.1:${server.address.port}", readTimeoutMs = 1_000),
                    audio = null,
                ),
            )
        } finally {
            testScope.cancel()
            server.stop(0)
            tmpDir.deleteRecursively()
        }
    }

    private suspend fun DesktopAnkiBridge.send(words: List<String>, sentences: List<String> = emptyList()) = sendBatch(
        words = words.map { WordCard(word = it, meaningEn = "x") },
        sentences = sentences.map { SentenceCard(it) },
        wordDeck = "Coreano::3 Conversation::Words",
        sentenceDeck = "Coreano::3 Conversation::Sentences",
    ) as AnkiBatchOutcome.Sent

    @Test
    fun desktopAnkiBridgePreservesPartialBatchProgressWhenAnkiCloses() {
        val asked = CopyOnWriteArrayList<String>()
        // Anki se cierra con la segunda a medias: no contesta esa ni ninguna de las que siguen.
        batchTest(add = { server, text ->
            asked += text
            if (asked.size == 2) server.stop(0)
            null
        }) { bridge ->
            val outcome = bridge.send(listOf("약속", "미루다", "바람", "나무"))
            assertEquals("Debe conservar el conteo de la palabra que sí entró", 1, outcome.words)
            assertEquals("Debe conservar solo la clave enviada antes del cierre", setOf(WorkbookCards.key(WordCard("약속"))), outcome.keys)
            assertEquals(
                "Listo: 1 palabra en Anki. Se interrumpió el resto: Abre Anki en esta PC (con AnkiConnect activo) para mandar tarjetas.",
                outcome.message,
            )
            assertEquals("Con Anki cerrado no insiste con las demás", listOf("약속", "미루다"), asked.toList())
            assertEquals(setOf("약속"), bridge.status.value?.cards?.keys)
        }
    }

    /** Mientras se cierra, Anki todavía contesta, pero ya sin tu colección: no es culpa de la tarjeta. */
    @Test
    fun ankiClosingIsNotACardThatItRefuses() {
        val asked = CopyOnWriteArrayList<String>()
        batchTest(add = { _, text ->
            asked += text
            if (asked.size == 1) null else "collection is not available"
        }) { bridge ->
            val outcome = bridge.send(listOf("약속", "미루다", "바람"))
            assertEquals(
                "Listo: 1 palabra en Anki. Se interrumpió el resto: Anki no tiene abierta tu colección: abre tu perfil en Anki y vuelve a intentarlo.",
                outcome.message,
            )
            assertEquals(listOf("약속", "미루다"), asked.toList())
        }
    }

    /** De 5, fallaba la segunda y las 3 siguientes no entraban. */
    @Test
    fun aCardThatAnkiRefusesDoesNotStopTheOthers() = batchTest(
        add = { _, text ->
            when (text) {
                "미루다" -> "cannot create note because it is a duplicate"
                "비가 와요." -> "model was not found: Maru Korean Sentence."
                else -> null
            }
        },
    ) { bridge ->
        val words = listOf("약속", "미루다", "바람", "나무", "바다")
        val outcome = bridge.send(words, listOf("비가 와요.", "눈이 와요."))
        assertEquals(4 to 1, outcome.words to outcome.sentences)
        assertEquals(
            "Las que no entraron no se dan por enviadas",
            (words - "미루다").map { WorkbookCards.key(WordCard(it)) }.toSet() + WorkbookCards.key(SentenceCard("눈이 와요.")),
            outcome.keys,
        )
        assertEquals(
            "Listo: 4 palabras y 1 oración en Anki. No entraron 2: «미루다» (ya hay una igual en ese mazo); " +
                "«비가 와요.» (Anki no tiene el tipo de nota «Maru Korean Sentence»). Siguen marcadas, por si quieres volver a enviarlas.",
            outcome.message,
        )
        assertEquals((words - "미루다").toSet(), bridge.status.value?.cards?.keys)
    }

    @Test
    fun aBatchThatAnkiRefusesEntirelySaysItOnceAndSendsNothing() = batchTest(add = { _, _ -> "deck was not found: x" }) { bridge ->
        val outcome = bridge.send(listOf("약속", "미루다", "바람", "나무", "바다", "구름", "하늘"))
        assertEquals(0 to emptySet<String>(), outcome.words to outcome.keys)
        assertEquals(
            "No entró ninguna tarjeta nueva en Anki. No entraron 7: «약속», «미루다», «바람», «나무», «바다» y 2 más " +
                "(Anki no tiene el mazo «x»). Siguen marcadas, por si quieres volver a enviarlas.",
            outcome.message,
        )
        assertNull(bridge.status.value)

        val one = bridge.send(listOf("약속"))
        assertEquals(
            "No entró ninguna tarjeta nueva en Anki. No entró 1: «약속» (Anki no tiene el mazo «x»). " +
                "Sigue marcada, por si quieres volver a enviarla.",
            one.message,
        )
    }

    @Test
    fun existingKeysChunksLargeCardsInfoResponsesAndVerifiesExactWordMatch() = runBlocking {
        val cardsInfoBatchSizes = CopyOnWriteArrayList<Int>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val req = JSONObject(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val action = req.getString("action")
            val params = req.optJSONObject("params") ?: JSONObject()
            val result: Any = when (action) {
                "findCards" -> JSONArray((1L..620L).toList())
                "cardsInfo" -> {
                    val ids = params.getJSONArray("cards")
                    cardsInfoBatchSizes += ids.length()
                    JSONArray().apply {
                        for (i in 0 until ids.length()) {
                            val cid = ids.getLong(i)
                            // Solo la tarjeta 615 está en mazo propio (y contiene "나가다", no "가다"); la 620 es "가다" exacta.
                            when (cid) {
                                615L -> put(JSONObject().put("cardId", cid).put("note", 5615L).put("deckName", "Coreano::3A::Words").put("type", 2).put("interval", 10))
                                620L -> put(JSONObject().put("cardId", cid).put("note", 5620L).put("deckName", "Coreano::3A::Words").put("type", 2).put("interval", 10))
                                else -> put(JSONObject().put("cardId", cid).put("note", 5000L + cid).put("deckName", "Coreano::Korean Vocabulary by Evita").put("type", 0).put("interval", 0))
                            }
                        }
                    }
                }
                "notesInfo" -> {
                    val ids = params.getJSONArray("notes")
                    JSONArray().apply {
                        for (i in 0 until ids.length()) {
                            when (ids.getLong(i)) {
                                5615L -> put(note(5615L, MaruCards.WORD_MODEL, mapOf("Word" to "나가다")))
                                5620L -> put(note(5620L, MaruCards.WORD_MODEL, mapOf("Word" to "하다")))
                            }
                        }
                    }
                }
                else -> JSONObject.NULL
            }
            val respBytes = JSONObject().put("result", result).put("error", JSONObject.NULL).toString().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, respBytes.size.toLong())
            ex.responseBody.use { it.write(respBytes) }
        }
        server.start()
        try {
            val client = AnkiConnectClient("http://127.0.0.1:${server.address.port}")
            val hada = WordCard(word = "하다")
            val gada = WordCard(word = "가다")
            val keys = client.existingKeys(listOf(hada, gada), emptyList())

            assertEquals("Debe dividir 620 tarjetas en lotes de <= 500", listOf(500, 120), cardsInfoBatchSizes.toList())
            assertTrue("하다 exacta debe detectarse", WorkbookCards.key(hada) in keys)
            assertFalse("나가다 no debe dar falso positivo para 가다", WorkbookCards.key(gada) in keys)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun desktopAnkiAudioCachesGeminiWavAndFallsBackSilentlyWhenUnavailable() = runBlocking {
        val dir = Files.createTempDirectory("desktop_anki_audio").toFile()
        try {
            val calls = AtomicInteger(0)
            // PCM no silencioso de ~600 ms a 24 kHz (28800 bytes): lo que dura una palabra dicha.
            val samplePcm = PcmAudio(ByteArray(28_800) { i -> if (i % 2 == 0) 0 else 40 }, rate = 24000)
            val audio = DesktopAnkiAudio(
                cacheDir = dir,
                settings = { AppSettings(fixedAi = false, voiceName = "Kore") },
                geminiKey = { "fake-key" },
                allowFixedResponses = false,
                synthesizeGemini = { _, _, _, _ ->
                    calls.incrementAndGet()
                    samplePcm
                },
                isWindows = false,
            )

            val first = audio.sounds(listOf("미루다"))
            assertEquals(1, calls.get())
            assertTrue(first.files["미루다"]?.isFile == true)
            assertTrue((first.files["미루다"]?.length() ?: 0L) > 44L)
            assertNull(first.note)

            // Segunda llamada al mismo texto -> sale de caché sin llamar a Gemini otra vez.
            val second = audio.sounds(listOf("미루다"))
            assertEquals(1, calls.get())
            assertEquals(first.files["미루다"], second.files["미루다"])

            // Sin clave de Gemini ni Windows -> degrada limpio a sin sonido con aviso claro.
            val silent = DesktopAnkiAudio(
                cacheDir = dir,
                settings = { AppSettings(fixedAi = false) },
                geminiKey = { null },
                allowFixedResponses = false,
                isWindows = false,
            )
            val res = silent.sounds(listOf("새단어"))
            assertTrue(res.files.isEmpty())
            assertTrue(res.note?.contains("sin audio") == true)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun desktopAnkiAudioDoesNotKeepASilentOrWrongSound() = runBlocking {
        val dir = Files.createTempDirectory("desktop_anki_silent").toFile()
        try {
            fun pcm(ms: Int, high: Byte) = PcmAudio(ByteArray(24 * ms * 2) { i -> if (i % 2 == 0) 0 else high }, rate = 24000)
            var answer = pcm(600, 0)
            val audio = DesktopAnkiAudio(
                cacheDir = dir,
                settings = { AppSettings(fixedAi = false, voiceName = "Kore") },
                geminiKey = { "fake-key" },
                allowFixedResponses = false,
                synthesizeGemini = { _, _, _, _ -> answer },
                isWindows = false,
            )
            val silent = audio.sounds(listOf("미루다"))
            assertTrue("Una tarjeta sin sonido antes que con silencio", silent.files.isEmpty())
            assertEquals("La voz de Gemini no grabó bien «미루다».", silent.note)
            answer = pcm(20_000, 40)
            assertTrue("Veinte segundos no son una palabra", audio.sounds(listOf("미루다")).files.isEmpty())

            // Uno en silencio que quedó guardado de antes se vuelve a grabar.
            val cached = dir.resolve(CardAudio.fileName("미루다", "Kore")).apply { writeBytes(CardAudio.wav(pcm(600, 0))) }
            answer = pcm(600, 40)
            val again = audio.sounds(listOf("미루다"))
            assertEquals(cached, again.files["미루다"])
            assertTrue(CardAudio.usable(cached.readBytes(), "미루다", systemVoice = false))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun note(id: Long, model: String, fields: Map<String, String>): JSONObject {
        val f = JSONObject()
        fields.entries.forEachIndexed { idx, (k, v) ->
            f.put(k, JSONObject().put("value", v).put("order", idx))
        }
        return JSONObject().put("noteId", id).put("modelName", model).put("fields", f)
    }
}
