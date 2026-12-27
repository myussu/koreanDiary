package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.anki.AnkiBatchOutcome
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.CardAudio
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.SentenceCard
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Lo que ya tienes se reconoce y un lote le pregunta a Anki lo justo (D-28), con un AnkiConnect de mentira. */
class AnkiBatchTest {

    private val dir: File = Files.createTempDirectory("anki_lote").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Una nota con su tarjeta. [now]: el mazo filtrado donde está ahora, si está en uno. */
    private class Note(val word: String, val home: String, val now: String? = null, val interval: Int = 30, val field: String = "Word", val model: String = MaruCards.WORD_MODEL)

    private val notes = CopyOnWriteArrayList<Note>()
    private val decks = CopyOnWriteArrayList(listOf("Coreano", "Coreano::4A::Words", "Coreano::4A::Sentences", EVITA, "Juegos", "Juegos::Otro", "Otro"))
    private val asked = CopyOnWriteArrayList<String>()
    private val queries = CopyOnWriteArrayList<String>()
    /** Lo que guardó Anki: el nombre de cada sonido y los campos de cada nota. */
    private val media = CopyOnWriteArrayList<String>()
    private val added = CopyOnWriteArrayList<JSONObject>()
    /** Lo que Anki contesta a una acción en vez de hacerla. */
    private val refuses = HashMap<String, String>()
    private var delayMs = 0L

    /** Las condiciones de mazo como las entiende Anki: `deck:"X"` trae también sus submazos, y vale el mazo de origen. */
    private fun inDecks(query: String, note: Note): Boolean {
        fun matches(pattern: String) = listOfNotNull(note.home, note.now).any { deck ->
            val regex = Regex(pattern.split("*").joinToString(".*") { Regex.escape(it) } + "(::.*)?", RegexOption.IGNORE_CASE)
            regex.matches(deck)
        }
        fun all(group: String) = DECK.findAll(group).all { m -> matches(m.groupValues[2]) == m.groupValues[1].isEmpty() }
        // «((… Coreano …) OR (… el de destino …))» o una sola.
        return query.split(") OR (deck:").withIndex().any { (i, group) -> all(if (i == 0) group else "deck:$group") }
    }

    private fun find(query: String): List<Int> = notes.indices.filter { i ->
        val note = notes[i]
        val fields = FIELD.findAll(query).toList()
        val ids = Regex("cid:([\\d,]+)").find(query)?.groupValues?.get(1)?.split(',')?.map(String::toInt)
        (ids == null || i in ids) && inDecks(query, note) &&
            (fields.isEmpty() || fields.any { it.groupValues[1] == note.field && Regex(it.groupValues[2]).containsMatchIn(note.word) }) &&
            ("prop:ivl>=21" !in query || note.interval >= 21)
    }

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { ex ->
            val req = JSONObject(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val action = req.getString("action")
            val params = req.optJSONObject("params") ?: JSONObject()
            asked += action
            if (delayMs > 0) Thread.sleep(delayMs)
            fun ids(name: String) = params.getJSONArray(name).let { a -> (0 until a.length()).map(a::getInt) }
            val refusal = refuses[action]
            val result: Any? = if (refusal != null) null else when (action) {
                "getActiveProfile" -> "User 1"
                "deckNames" -> JSONArray(decks.toList())
                "createDeck" -> 1L.also { decks += params.getString("deck") }
                "modelNames" -> JSONArray(listOf(MaruCards.WORD_MODEL, MaruCards.SENTENCE_MODEL))
                "modelFieldNames" -> JSONArray(if (params.getString("modelName") == MaruCards.WORD_MODEL) MaruCards.WORD_FIELDS else MaruCards.SENTENCE_FIELDS)
                "modelStyling" -> JSONObject().put("css", "/* maru-model-v3 */ /* maru-sentence-v2 */")
                "findCards", "findNotes" -> params.getString("query").let { q ->
                    queries += q
                    JSONArray(if (q.contains("Sentence:")) emptyList() else find(q))
                }
                "cardsInfo" -> JSONArray(ids("cards").map { i ->
                    JSONObject().put("cardId", i).put("note", i + 1000).put("deckName", notes[i].now ?: notes[i].home)
                        .put("type", if (notes[i].interval == 0) 0 else 2).put("interval", notes[i].interval)
                })
                "notesInfo" -> JSONArray(ids("notes").map { id ->
                    val n = notes[id - 1000]
                    JSONObject().put("noteId", id).put("modelName", n.model).put("fields", JSONObject().put(n.field, JSONObject().put("value", n.word).put("order", 0)))
                })
                "storeMediaFile" -> params.getString("filename").also { media += it }
                "addNote" -> params.getJSONObject("note").let { n ->
                    val fields = n.getJSONObject("fields")
                    added += fields
                    notes += Note(fields.optString("Word").ifEmpty { fields.optString("Sentence") }, n.getString("deckName"), interval = 0, field = if (fields.has("Word")) "Word" else "Sentence")
                    1L
                }
                else -> null
            }
            val body = JSONObject().put("result", result ?: JSONObject.NULL).put("error", refusal ?: JSONObject.NULL).toString().toByteArray(Charsets.UTF_8)
            runCatching {
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        start()
    }

    private val client = AnkiConnectClient("http://127.0.0.1:${server.address.port}", readTimeoutMs = 700)

    private fun bridge(client: AnkiConnectClient = this.client, audio: DesktopAnkiAudio? = null) = DesktopAnkiBridge(
        statusFile = File(dir, "anki-status.json"),
        dictionary = KoreanDictionary { emptyList() },
        catalog = StandardCatalog { emptyList() },
        kiwi = KiwiService(dir, scope),
        onSnapshotChanged = {},
        client = client,
        audio = audio,
    )

    private suspend fun DesktopAnkiBridge.send(vararg words: String, sentences: List<String> = emptyList(), deck: String = "Coreano::4A::Words") =
        sendBatch(words.map { WordCard(it) }, sentences.map { SentenceCard(it) }, deck, "Coreano::4A::Sentences") as AnkiBatchOutcome.Sent

    private suspend fun known(vararg words: String, deck: String = "") =
        client.existingKeys(words.map { WordCard(it) }, emptyList(), deck).map { it.removePrefix("w:") }.toSet()

    @After
    fun close() {
        server.stop(0)
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun unaPalabraConNegritaOUnEspacioDeMasEsLaMisma() = runBlocking {
        notes += listOf(
            Note("<b>학교</b>", "Coreano::4A::Words"),
            Note("집&nbsp;", "Coreano::4A::Words"),
            Note("<div> 물</div>", "Coreano::4A::Words", field = "Korean", model = "Korean Vocab"),
            Note("나가다", "Coreano::4A::Words"),
        )
        assertEquals(setOf("학교", "집", "물"), known("학교", "집", "물", "가다", "학"))
        // Los signos de una palabra no son una fórmula de búsqueda.
        assertEquals(emptySet<String>(), known("학.", "(나)가다", "나|집"))
    }

    @Test
    fun tambienMiraElMazoDeDestinoAunqueNoSeaDeCoreano() = runBlocking {
        notes += listOf(Note("바람", "Juegos"), Note("나무", "Juegos::Otro"), Note("바다", "Otro"))
        assertEquals(emptySet<String>(), known("바람", "나무", "바다"))
        assertEquals(setOf("바람"), known("바람", "나무", "바다", deck = "juegos"))

        val sent = bridge().send("바람", "나무", deck = "juegos")
        assertEquals(1 to 1, sent.words to sent.already)
        assertEquals("Juegos", notes.last().home)
    }

    /** En un mazo filtrado la tarjeta dice el nombre de ese mazo, no el suyo. */
    @Test
    fun unaTarjetaEnUnMazoFiltradoCuentaComoLaSuya() = runBlocking {
        notes += listOf(
            Note("약속", "Coreano::4A::Words", now = "Repaso extra"),
            Note("사과", EVITA, now = "Repaso extra", interval = 45),
            Note("우유", EVITA, now = "Repaso extra", interval = 3),
            Note("동생", EVITA, interval = 0),
        )
        // De Evita, solo las que ya sabes: las demás se pueden mandar (D-02).
        assertEquals(setOf("약속", "사과"), known("약속", "사과", "우유", "동생"))

        val (snapshot, _) = client.readOwnVocab()
        assertEquals(setOf("약속", "사과"), snapshot.cards.keys)
        assertEquals("4A" to AnkiStage.MATURE, snapshot.cards.getValue("약속").run { deck to stage })
        assertEquals("Evita", snapshot.cards.getValue("사과").deck)
    }

    /** `deck:"Coreano"` traía también las 9000 tarjetas de Evita, y casi todas se descartaban. */
    @Test
    fun leerTusMazosNoTraeLosDeEvita() = runBlocking {
        notes += Note("약속", "Coreano::4A::Words")
        notes += List(20) { Note("단어$it", EVITA, interval = 0) }
        assertEquals(setOf("약속"), client.readOwnVocab().first.cards.keys)
        assertTrue(queries.toString(), queries.filter { "Evita" !in it }.all { "-deck:\"" in it && "::*\"" in it })
    }

    @Test
    fun unLotePreguntaUnaVezYCreaElMazoAlFinal() = runBlocking {
        val words = (1..30).map { "단어$it" }.toTypedArray()
        val bridge = bridge()
        // La primera vez averigua cuál es tu perfil, y eso es una lectura.
        bridge.refresh(emptySet())
        asked.clear()
        val sent = bridge.send(*words, sentences = listOf("비가 와요.", "눈이 와요."), deck = "Coreano::Nuevo::Words")
        assertEquals("Listo: 30 palabras y 2 oraciones en Anki.", sent.message)
        assertEquals(32, asked.count { it == "addNote" })
        for (action in listOf("modelNames", "deckNames", "createDeck", "findCards")) {
            assertTrue("$action: ${asked.count { it == action }} veces", asked.count { it == action } <= 4)
        }
        assertEquals(1, asked.count { it == "createDeck" })

        // Si ya están todas, no hace nada más: antes quedaba un mazo vacío.
        asked.clear()
        val again = bridge.send(*words, deck = "Coreano::Vacío::Words")
        assertEquals("No había nada nuevo para Anki. 30 ya estaban en Anki.", again.message)
        assertFalse("createDeck" in asked)
        assertFalse("addNote" in asked)
        assertTrue(client.sendWord(WordCard("단어1"), "Coreano::Vacío::Words").alreadyExists)
        assertFalse("createDeck" in asked)
    }

    @Test
    fun laMismaDosVecesEnUnLoteEntraUna() = runBlocking {
        val sent = bridge().send("약속", "약속", "바람")
        assertEquals("Listo: 2 palabras en Anki.", sent.message)
        assertEquals(listOf("약속", "바람"), notes.map { it.word })
    }

    /** Grabar tarda: mientras tanto la palabra pudo entrar desde Maru. */
    @Test
    fun laQueEntroMientrasSeGrababaElAudioNoSeRepite() = runBlocking {
        val audio = DesktopAnkiAudio(
            cacheDir = dir,
            settings = { AppSettings(fixedAi = false, voiceName = "Kore") },
            geminiKey = { "clave" },
            allowFixedResponses = false,
            synthesizeGemini = { texts, _, _, _ ->
                notes += Note("약속", "Coreano::2 Media::Words", interval = 0)
                val one = ByteArray(28_800) { i -> if (i % 2 == 0) 0 else 40 } + ByteArray(96_000)
                PcmAudio(texts.map { one }.reduce(ByteArray::plus), rate = 24000)
            },
            isWindows = false,
        )
        val bridge = bridge(audio = audio)
        val sent = bridge.send("약속", "바람")
        assertEquals(1 to 1, sent.words to sent.already)
        assertEquals(listOf("약속", "바람").map { WorkbookCards.key(WordCard(it)) }.toSet(), sent.keys)
        assertEquals(listOf("약속", "바람"), notes.map { it.word })
        assertEquals(setOf("약속", "바람"), bridge.status.value!!.cards.keys)
    }

    /** D-35: la que lleva el audio del libro sube ese trozo y no se graba; la otra va con la voz de Gemini. */
    @Test
    fun laOracionConElAudioDelLibroNoSeGraba() = runBlocking {
        val recorded = CopyOnWriteArrayList<String>()
        val one = ByteArray(28_800) { i -> if (i % 2 == 0) 0 else 40 }
        val audio = DesktopAnkiAudio(
            cacheDir = dir,
            settings = { AppSettings(fixedAi = false, voiceName = "Kore") },
            geminiKey = { "clave" },
            allowFixedResponses = false,
            synthesizeGemini = { texts, _, _, _ ->
                recorded += texts
                PcmAudio(texts.map { one + ByteArray(96_000) }.reduce(ByteArray::plus), rate = 24000)
            },
            isWindows = false,
        )
        val book = PcmAudio(one, rate = 24000)
        val clip = File(dir, CardAudio.clipName(book)).apply { writeBytes(CardAudio.wav(book)) }
        val sent = bridge(audio = audio).sendBatch(
            emptyList(), listOf(SentenceCard("비가 와요.", clip = clip), SentenceCard("눈이 와요.")), "Coreano::4A::Words", "Coreano::4A::Sentences",
        ) as AnkiBatchOutcome.Sent
        assertEquals("Listo: 2 oraciones en Anki.", sent.message)
        assertEquals(listOf("눈이 와요."), recorded.toList())
        assertEquals(2, media.size)
        val sounds = added.associate { it.getString("Sentence") to it.getString("SentenceAudio") }
        assertEquals("[sound:${clip.name}]", sounds["비가 와요."])
        assertTrue(sounds["눈이 와요."], sounds["눈이 와요."]!!.startsWith("[sound:") && clip.name !in sounds["눈이 와요."]!!)
    }

    @Test
    fun elMazoSeUsaComoEstaEscritoEnAnki() = runBlocking {
        assertTrue(client.sendWord(WordCard("약속"), "coreano :: 4a::WORDS::").sent)
        assertEquals("Coreano::4A::Words", notes.single().home)
        assertFalse("createDeck" in asked)
        bridge().send("바람", deck = "coreano::4a::Nuevas::")
        assertEquals("Coreano::4A::Words", decks.first { it.endsWith("Words") })
        assertEquals("Coreano::4A::Words" to "Coreano::4a::Nuevas", notes[0].home to notes[1].home)
    }

    /** Si no se puede preparar el envío, se dice una vez y no se intenta tarjeta por tarjeta. */
    @Test
    fun siNoSePuedeCrearElMazoSeDiceUnaVez() = runBlocking {
        refuses["createDeck"] = "algo raro"
        val sent = bridge().send("약속", "바람", sentences = listOf("비가 와요."), deck = "Coreano::Nuevo")
        assertEquals(
            "Listo: 1 oración en Anki. No entraron 2: «약속», «바람» (Anki dijo: «algo raro»). Siguen marcadas, por si quieres volver a enviarlas.",
            sent.message,
        )
        assertEquals(1, asked.count { it == "createDeck" })
    }

    @Test
    fun cadaFalloDiceQueHacer() = runBlocking {
        suspend fun said(client: AnkiConnectClient = this@AnkiBatchTest.client) = bridge(client).run { listOf(send("약속").message, refresh(emptySet()).note) }

        val closed = AnkiConnectClient("http://127.0.0.1:${ServerSocket(0).use { it.localPort }}")
        assertEquals(
            listOf("Abre Anki en esta PC (con AnkiConnect activo) para mandar tarjetas.", "Abre Anki en esta PC (con AnkiConnect activo) para actualizar el estado."),
            said(closed),
        )

        delayMs = 1_200
        said().forEach { assertTrue(it, it!!.startsWith("Anki está abierto, pero ocupado")) }
        delayMs = 0

        for (action in listOf("deckNames", "findCards")) refuses[action] = "collection is not available"
        said().forEach { assertTrue(it, it!!.contains("abre tu perfil")) }
        refuses.clear()

        refuses["getActiveProfile"] = "valid api key must be provided"
        said().forEach { assertTrue(it, it!!.startsWith("AnkiConnect pide una clave")) }
    }

    private companion object {
        const val EVITA = "Coreano::Korean Vocabulary by Evita"
        val DECK = Regex("(-?)deck:\"([^\"]+)\"")
        val FIELD = Regex("(Word|Korean):\"re:([^\"]+)\"")
    }
}
