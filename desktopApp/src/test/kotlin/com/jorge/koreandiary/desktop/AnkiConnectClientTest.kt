package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.desktop.anki.AnkiConnectClient
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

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
            assertEquals("younger sibling", imports.first { it.baseForm == "동생" }.meaning)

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

    private fun note(id: Long, model: String, fields: Map<String, String>): JSONObject {
        val f = JSONObject()
        fields.entries.forEachIndexed { idx, (k, v) ->
            f.put(k, JSONObject().put("value", v).put("order", idx))
        }
        return JSONObject().put("noteId", id).put("modelName", model).put("fields", f)
    }
}
