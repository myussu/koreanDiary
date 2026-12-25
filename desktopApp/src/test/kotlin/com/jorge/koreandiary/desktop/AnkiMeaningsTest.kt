package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.anki.AnkiNote
import com.jorge.koreandiary.anki.CardAudio
import com.jorge.koreandiary.anki.CardMeaning
import com.jorge.koreandiary.anki.CardMeanings
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.WordCard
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** Sumar un significado a una tarjeta y separar dos palabras que se escriben igual (D-24), con un AnkiConnect de mentira. */
class AnkiMeaningsTest {

    private val dir: File = Files.createTempDirectory("anki_significados").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Las notas de este Anki de mentira, sus mazos y los textos que se mandaron a grabar. */
    private val notes = LinkedHashMap<Long, MutableMap<String, String>>()
    private val decks = LinkedHashMap<Long, String>()
    private val spoken = CopyOnWriteArrayList<String>()
    private var profile = "User 1"

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val req = JSONObject(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val params = req.optJSONObject("params") ?: JSONObject()
            var error: Any = JSONObject.NULL
            val result: Any = when (req.getString("action")) {
                "getActiveProfile" -> profile
                "deckNames" -> JSONArray(decks.values.distinct())
                "modelNames" -> JSONArray(listOf(MaruCards.WORD_MODEL))
                "modelFieldNames" -> JSONArray(MaruCards.WORD_FIELDS)
                "modelStyling" -> JSONObject().put("css", "/* maru-model-v3 */")
                // Una nota tiene una tarjeta con su mismo número.
                "findNotes", "findCards" -> JSONArray(
                    Regex("Word:\"re:([^\"]+)\"").find(params.getString("query"))?.groupValues?.get(1)?.toRegex()
                        ?.let { word -> notes.filter { (_, f) -> word.containsMatchIn(f["Word"].orEmpty()) }.keys.toList() }.orEmpty(),
                )
                "cardsInfo" -> JSONArray(params.getJSONArray("cards").longs().map { JSONObject().put("note", it).put("deckName", decks[it]).put("type", 2).put("interval", 30) })
                "notesInfo" -> JSONArray(params.getJSONArray("notes").longs().map { id ->
                    val fields = JSONObject()
                    notes[id]?.forEach { (k, v) -> fields.put(k, JSONObject().put("value", v)) }
                    if (id in notes) JSONObject().put("noteId", id).put("modelName", MaruCards.WORD_MODEL).put("fields", fields) else JSONObject()
                })
                "storeMediaFile" -> params.getString("filename")
                "addNote" -> {
                    val note = params.getJSONObject("note")
                    val fields = note.getJSONObject("fields").let { f -> f.keySet().associateWith { f.getString(it) }.toMutableMap() }
                    if (notes.values.any { it["Word"] == fields["Word"] } && !note.getJSONObject("options").getBoolean("allowDuplicate")) {
                        JSONObject.NULL.also { error = "cannot create note because it is a duplicate" }
                    } else {
                        put(notes.keys.max() + 1, fields, note.getString("deckName"))
                    }
                }
                "updateNoteFields" -> {
                    val note = params.getJSONObject("note")
                    val fields = note.getJSONObject("fields")
                    fields.keySet().forEach { notes.getValue(note.getLong("id"))[it] = fields.getString(it) }
                    JSONObject.NULL
                }
                else -> JSONObject.NULL
            }
            val body = JSONObject().put("result", result).put("error", error).toString().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    private fun JSONArray.longs(): List<Long> = (0 until length()).map { getLong(it) }

    private fun put(id: Long, fields: MutableMap<String, String>, deck: String = "Coreano::2 Media::Words"): Long {
        notes[id] = fields
        decks[id] = deck
        return id
    }

    private fun card(id: Long, card: WordCard, sound: String = "[sound:maru.wav]") = put(id, MaruCards.wordFields(card, sound).toMutableMap())

    private val bridge = DesktopAnkiBridge(
        statusFile = File(dir, "anki-status.json"),
        dictionary = KoreanDictionary { emptyList() },
        catalog = StandardCatalog { emptyList() },
        kiwi = KiwiService(dir, scope),
        onSnapshotChanged = {},
        client = AnkiConnectClient("http://127.0.0.1:${server.address.port}"),
        audio = DesktopAnkiAudio(
            cacheDir = dir,
            settings = { AppSettings(fixedAi = false, voiceName = "Kore") },
            geminiKey = { "clave" },
            allowFixedResponses = false,
            synthesizeGemini = { texts, _, _, _ ->
                spoken += texts
                // Cada texto, 600 ms de sonido y una pausa larga, como los devuelve Gemini.
                val one = ByteArray(28_800) { i -> if (i % 2 == 0) 0 else 40 } + ByteArray(96_000)
                PcmAudio(texts.map { one }.reduce(ByteArray::plus), rate = 24000)
            },
            isWindows = false,
        ),
    )

    private fun sound(text: String) = "[sound:${CardAudio.fileName(text, "Kore")}]"

    @After
    fun close() {
        server.stop(0)
        scope.cancel()
        dir.deleteRecursively()
    }

    private val keep = WordCard("지키다", "지켜요", "keep; observe", "respetar", usage = "N을/를 지키다", sentence = "약속을 지켜요.")
    private val protect = WordCard("지키다", "지켜요", "protect", "proteger", usage = "N을/를 지키다", sentence = "나라를 지켜요.", translation = "I protect the country.")

    @Test
    fun otroSignificadoVaAlFinalDeTuTarjetaConSuOracionYSuSonido() = runBlocking {
        card(7, keep)
        val before = notes.getValue(7).toMap()
        val yours = bridge.wordNotes(listOf("지키다", "가다")).single()
        assertEquals(AnkiNote(7, "지키다", listOf(CardMeaning("keep; observe", "respetar"))), yours)

        val done = bridge.addMeaning(protect, yours)
        assertTrue(done.message, done.sent)
        assertEquals("Listo: «proteger» en tu tarjeta de 지키다.", done.message)
        assertEquals("solo se graba la oración: la palabra ya suena", listOf("나라를 지켜요."), spoken.toList())
        val now = notes.getValue(7)
        assertEquals(CardMeanings.withMeaning(before, protect, sound("나라를 지켜요.")), now["Examples"])
        assertEquals("lo demás de tu tarjeta queda igual", before - "Examples", now - "Examples")

        // Otra vez (dos pantallas abiertas): ya lo dice, no se graba ni se escribe nada.
        val again = bridge.addMeaning(protect, yours)
        assertFalse(again.sent)
        assertTrue(again.alreadyExists)
        assertEquals(1, spoken.size)
        assertEquals(now, notes.getValue(7))
    }

    @Test
    fun unaTarjetaQueYaNoEstaNoSeCambiaYSeDice() = runBlocking {
        card(7, keep)
        val yours = bridge.wordNotes(listOf("지키다")).single()
        notes.remove(7)
        val gone = bridge.addMeaning(protect, yours)
        assertFalse(gone.sent || gone.alreadyExists)
        assertEquals("Anki ya no tiene esa tarjeta de 지키다: no cambié nada. Vuelve a abrir esta pantalla para ver lo que hay.", gone.message)
        assertTrue(spoken.isEmpty())
    }

    private val belly = WordCard("배", "배가", "belly", "barriga", sentence = "배가 아파요.")
    private val ship = WordCard("배", "배를", "ship", "barco", sentence = "배를 타요.", tags = listOf("diario"))

    @Test
    fun dosPalabrasQueSeEscribenIgualQuedanConSuOracionPorDelante() = runBlocking {
        card(3, belly)
        card(4, WordCard("배", meaningEn = "double", meaningEs = "doble"))
        val done = bridge.sendApart(ship, "Coreano::3 Conversation::Words")
        assertTrue(done.message, done.sent)
        assertEquals("Listo: 배 «barco» tiene su propia tarjeta. Las dos muestran su oración por delante.", done.message)
        assertEquals("<div class=\"ctx ko front\"><b>배가</b> 아파요.</div>[sound:maru.wav]", notes.getValue(3)["WordAudio"])
        assertEquals("sin oración no hay qué mostrar", "[sound:maru.wav]", notes.getValue(4)["WordAudio"])
        val added = notes.entries.last()
        assertEquals("<div class=\"ctx ko front\"><b>배를</b> 타요.</div>", added.value["WordAudio"]?.substringBefore("[sound:"))
        assertEquals("barco", added.value["MeaningEs"])
        assertEquals("Coreano::3 Conversation::Words", decks[added.key])
        assertEquals("la respuesta de la otra no cambia", "<b>배가</b> 아파요.", notes.getValue(3)["Sentence"])

        // Pulsado otra vez no hace una tercera.
        val again = bridge.sendApart(ship, "Coreano::3 Conversation::Words")
        assertTrue(again.alreadyExists)
        assertEquals(3, notes.size)
    }

    @Test
    fun conOtroPerfilAbiertoNoSeLeeNiSeEscribe() = runBlocking {
        card(7, keep)
        assertTrue(bridge.refresh(emptySet()).available)
        val yours = bridge.wordNotes(listOf("지키다")).single()
        val before = notes.getValue(7).toMap()
        profile = "Pruebas"
        assertTrue(bridge.wordNotes(listOf("지키다")).isEmpty())
        for (refused in listOf(bridge.addMeaning(protect, yours), bridge.sendApart(protect, "Coreano::4A::Words"))) {
            assertFalse(refused.sent || refused.alreadyExists)
            assertTrue(refused.message, "no «User 1»: no mandé nada" in refused.message)
        }
        assertEquals(before, notes.getValue(7))
        assertEquals(1, notes.size)
    }
}
