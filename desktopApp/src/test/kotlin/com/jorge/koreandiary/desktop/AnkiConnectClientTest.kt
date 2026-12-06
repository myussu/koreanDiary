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
                        // Evita tiene 학교, pero no debe bloquear envío a mazo propio.
                        q.contains("학교") -> JSONArray(listOf(901L))
                        // 의도 ya está en mazo propio 2 Media::Words.
                        q.contains("의도") -> JSONArray(listOf(101L))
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
                                901L -> put(JSONObject().put("cardId", 901L).put("note", 9001L).put("deckName", "Coreano::Korean Vocabulary by Evita").put("type", 0).put("interval", 0))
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

            assertEquals(3, snap.cards.size)
            assertEquals(AnkiStage.MATURE, snap.cards["의도"]?.stage)
            assertEquals("2 Media", snap.cards["의도"]?.deck)
            assertEquals(AnkiStage.LEARNING, snap.cards["맞다"]?.stage)
            assertEquals(AnkiStage.MATURE, snap.cards["장점"]?.stage)
            assertNull("Evita no debe entrar", snap.cards["학교"])
            assertEquals("intención", imports.first { it.baseForm == "의도" }.meaning)
            assertEquals("sustantivo", imports.first { it.baseForm == "의도" }.type)
            assertEquals("verbo", imports.first { it.baseForm == "맞다" }.type)

            // Enviar palabra a submazo personalizado que todavía no existe (aunque esté en Evita).
            val sent = client.sendWord(WordCard(word = "학교", meaningEs = "escuela", meaningEn = "school", pos = "noun"), "Coreano::MiMazo::Words")
            assertTrue(sent.sent)
            assertTrue("Coreano::MiMazo::Words" in createdDecks)
            assertEquals(1, addedNotes.size)
            assertEquals("Coreano::MiMazo::Words", addedNotes[0].getString("deckName"))

            // Intentar enviar palabra que ya está en un mazo propio de Coreano -> detecta duplicado.
            val dup = client.sendWord(WordCard(word = "의도"), "Coreano::4A::Words")
            assertFalse(dup.sent)
            assertTrue(dup.alreadyExists)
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
