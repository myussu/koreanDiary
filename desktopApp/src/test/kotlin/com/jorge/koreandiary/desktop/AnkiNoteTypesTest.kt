package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.desktop.anki.AnkiConnectClient
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** Qué tipos de nota lee la PC y cuándo les cambia el diseño (D-29), con un AnkiConnect de mentira. */
class AnkiNoteTypesTest {

    private val actions = CopyOnWriteArrayList<String>()

    private fun withAnki(css: String = "", notes: List<Pair<String, Map<String, String>>> = emptyList(), test: suspend (AnkiConnectClient) -> Unit) = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val request = JSONObject(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val action = request.getString("action").also(actions::add)
            val params = request.optJSONObject("params") ?: JSONObject()
            val ids = notes.indices.map { it + 1L }
            val result: Any = when (action) {
                "deckNames" -> JSONArray(listOf("Coreano::4A::Words", "Coreano::4A::Sentences"))
                "modelNames" -> JSONArray(listOf(MaruCards.WORD_MODEL, MaruCards.SENTENCE_MODEL))
                "modelFieldNames" -> JSONArray(if (params.getString("modelName") == MaruCards.WORD_MODEL) MaruCards.WORD_FIELDS else MaruCards.SENTENCE_NOTE_TYPE.fields)
                "modelStyling" -> JSONObject().put("css", css)
                "findCards" -> if ("4A::Words" in params.getString("query")) JSONArray(ids) else JSONArray()
                "cardsInfo" -> JSONArray(ids.map { JSONObject().put("cardId", it).put("note", it).put("deckName", "Coreano::4A::Words").put("type", 2).put("interval", 30) })
                "notesInfo" -> JSONArray(
                    notes.mapIndexed { i, (model, fields) ->
                        val content = JSONObject()
                        fields.entries.forEachIndexed { order, (name, value) -> content.put(name, JSONObject().put("value", value).put("order", order)) }
                        JSONObject().put("noteId", i + 1L).put("modelName", model).put("fields", content)
                    },
                )
                "addNote" -> 9L
                else -> JSONObject.NULL
            }
            val bytes = JSONObject().put("result", result).put("error", JSONObject.NULL).toString().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            test(AnkiConnectClient("http://127.0.0.1:${server.address.port}"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun unaTarjetaDeOtroTipoNoEntraComoPalabra() = withAnki(
        notes = listOf(
            MaruCards.WORD_MODEL to mapOf("Word" to "학교", "MeaningEs" to "escuela"),
            "Korean Vocab" to mapOf("Korean" to "동생", "English" to "younger sibling"),
            "Maru Korean-1a2b3" to mapOf("Word" to "모자", "Meaning" to "hat"),
            "Basic" to mapOf("Front" to "오늘 날씨가 정말 좋아요.", "Back" to "Hoy hace muy buen tiempo."),
            "Mis verbos" to mapOf("Word" to "가다", "Back" to "ir"),
            MaruCards.SENTENCE_MODEL to mapOf("Sentence" to "학교에 가요."),
        ),
    ) { client ->
        val (snapshot, words) = client.readOwnVocab(now = 1L)
        assertEquals(setOf("학교", "동생", "모자"), snapshot.cards.keys)
        assertEquals(listOf("학교", "동생", "모자"), words.map { it.baseForm })
    }

    private fun changesWith(css: String): List<String> {
        actions.clear()
        withAnki(css) { client ->
            assertTrue(client.sendWord(WordCard("학교"), "Coreano::4A::Words").sent)
            assertTrue(client.sendSentence(SentenceCard("학교에 가요."), "Coreano::4A::Sentences").sent)
        }
        return actions.filter { it.startsWith("updateModel") }
    }

    /** Si Maru pasa a una versión nueva, esta app no la devuelve a la anterior; una más vieja sí se pone al día. */
    @Test
    fun elDisenoSoloSeActualizaSiElDeAnkiEsMasViejo() {
        fun css(word: Int, sentence: Int) = "/* maru-model-v$word */\n/* maru-sentence-v$sentence */"
        val (word, sentence) = MaruCards.WORD_MODEL_VERSION to MaruCards.SENTENCE_MODEL_VERSION
        assertEquals("El mismo", emptyList<String>(), changesWith(css(word, sentence)))
        assertEquals("Uno más nuevo", emptyList<String>(), changesWith(css(word + 1, sentence + 1)))
        assertEquals("Con más cifras", emptyList<String>(), changesWith(css(word * 10, sentence * 10)))
        val both = listOf("updateModelTemplates", "updateModelStyling")
        assertEquals("Más viejos", both + both, changesWith(css(word - 1, sentence - 1)))
        assertEquals("Sin versión, igual que antes: solo el de palabras", both, changesWith(".card {}"))
    }
}
