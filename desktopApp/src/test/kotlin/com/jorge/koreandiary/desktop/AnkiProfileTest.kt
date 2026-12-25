package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.anki.AnkiBatchOutcome
import com.jorge.koreandiary.anki.AnkiImportWord
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.desktop.anki.AnkiConnectClient
import com.jorge.koreandiary.desktop.anki.DesktopAnkiBridge
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.kiwi.KiwiService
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

/** Anki abierto en otro perfil no cambia tu lista ni recibe tus tarjetas (D-22), con un AnkiConnect de mentira. */
class AnkiProfileTest {

    private val dir: File = Files.createTempDirectory("anki_perfil").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val statusFile = File(dir, "anki-status.json")
    private var drive = 0

    /** El perfil abierto (null: un AnkiConnect de antes, que no sabe decirlo) y las palabras que tiene. */
    private var profile: String? = "User 1"
    private var words = yours
    private val added = CopyOnWriteArrayList<String>()

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val req = JSONObject(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val params = req.optJSONObject("params") ?: JSONObject()
            var error: Any = JSONObject.NULL
            val result: Any = when (req.getString("action")) {
                "getActiveProfile" -> profile ?: JSONObject.NULL.also { error = "unsupported action" }
                "deckNames" -> JSONArray(listOf(DECK))
                "modelNames" -> JSONArray(listOf(MaruCards.WORD_MODEL))
                "modelFieldNames" -> JSONArray(MaruCards.WORD_FIELDS)
                "modelStyling" -> JSONObject().put("css", "/* maru-model-v3 */")
                "findCards" -> if (params.getString("query").contains("Word:")) JSONArray() else JSONArray(words.indices.toList())
                "cardsInfo" -> params.getJSONArray("cards").map { JSONObject().put("cardId", it).put("note", it + 100).put("deckName", DECK).put("type", 2).put("interval", 30) }
                "notesInfo" -> params.getJSONArray("notes").map { id ->
                    JSONObject().put("noteId", id).put("modelName", MaruCards.WORD_MODEL)
                        .put("fields", JSONObject().put("Word", JSONObject().put("value", words[id - 100]).put("order", 0)))
                }
                "addNote" -> {
                    added += params.getJSONObject("note").getJSONObject("fields").getString("Word")
                    1L
                }
                else -> JSONObject.NULL
            }
            val body = JSONObject().put("result", result).put("error", error).toString().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    private fun JSONArray.map(item: (Int) -> JSONObject): JSONArray = JSONArray((0 until length()).map { item(getInt(it)) })

    private fun bridge() = DesktopAnkiBridge(
        statusFile = statusFile,
        dictionary = KoreanDictionary { emptyList() },
        catalog = StandardCatalog { emptyList() },
        kiwi = KiwiService(dir, scope),
        onSnapshotChanged = { drive++ },
        client = AnkiConnectClient("http://127.0.0.1:${server.address.port}"),
    )

    @After
    fun close() {
        server.stop(0)
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun otroPerfilNoCambiaTuListaSalvoQueLoDigas() = runBlocking {
        val anki = bridge()
        assertTrue(anki.refresh(emptySet()).available)
        val saved = statusFile.readText()

        profile = "Pruebas"
        words = listOf("나무", yours[0], "바다")
        val other = anki.refresh(emptySet())
        assertFalse(other.available)
        assertTrue(other.otherCollection)
        assertEquals(
            "Anki tiene abierto el perfil «Pruebas» y ahí solo está 1 de tus 20 palabras: no cambié nada. Abre «User 1» en Anki y pulsa «Actualizar Anki».",
            other.note,
        )
        assertEquals("Tu lista sigue igual", yours.toSet(), anki.status.value?.cards?.keys)
        assertEquals(saved, statusFile.readText())
        assertEquals("Al celular no se le manda", 1, drive)
        // «Traer» tampoco usa lo leído antes con tu perfil.
        assertTrue(other.toImport(before = listOf(imported("바람"))).isEmpty())
        // Al reabrir la app se acuerda de cuál es el tuyo.
        assertTrue(bridge().refresh(emptySet()).otherCollection)

        assertTrue(anki.refresh(emptySet(), acceptOther = true).available)
        assertEquals(words.toSet(), anki.status.value?.cards?.keys)
        assertTrue("Desde ahí es el tuyo", bridge().refresh(emptySet()).available)
    }

    @Test
    fun tuPerfilConOtroNombreSigueSiendoElTuyo() = runBlocking {
        val anki = bridge()
        anki.refresh(emptySet())
        profile = "Coreano"
        words = yours.drop(1) + "새말"
        assertTrue(anki.refresh(emptySet()).available)
        assertTrue(anki.sendWord(word("바람"), DECK).sent)
    }

    @Test
    fun borrarUnMazoNoPreguntaYBorrarCasiTodoSi() = runBlocking {
        val anki = bridge()
        anki.refresh(emptySet())
        words = yours.take(12)
        assertTrue(anki.refresh(emptySet()).available)
        words = yours.take(3)
        val almostNothing = anki.refresh(emptySet())
        assertTrue(almostNothing.otherCollection)
        assertEquals(
            "Ahora en Anki solo están 3 de tus 12 palabras: no cambié nada. Si borraste o moviste esos mazos, pulsa «Usar lo que hay en Anki».",
            almostNothing.note,
        )
    }

    @Test
    fun noSeMandaNadaAOtroPerfil() = runBlocking {
        val anki = bridge()
        anki.refresh(emptySet())
        profile = "Pruebas"
        words = emptyList()
        val one = anki.sendWord(word("바람"), DECK)
        assertFalse(one.sent)
        assertTrue(one.message, one.message.contains("«Pruebas», no «User 1»"))
        val batch = anki.sendBatch(listOf(WordCard("바람")), emptyList(), DECK, DECK) as AnkiBatchOutcome.Sent
        assertEquals(0 to emptySet<String>(), batch.words to batch.keys)
        assertEquals(one.message, batch.message)
        assertTrue(added.isEmpty())
        // Cuáles ya tienes se dice con tu última lectura, no con la del otro perfil.
        val mine = WordCard(yours[0])
        assertEquals(setOf(WorkbookCards.key(mine)), anki.existingKeys(listOf(mine, WordCard("바람")), emptyList()))

        profile = "User 1"
        words = yours
        assertTrue(anki.sendWord(word("바람"), DECK).sent)
        assertEquals(listOf("바람"), added.toList())
    }

    @Test
    fun sinSaberCualEsElTuyoLoDiceUnaLecturaAntesDeMandar() = runBlocking {
        // La lista viene de una versión que no guardaba el perfil.
        bridge().refresh(emptySet())
        File(dir, "anki-perfil.json").delete()
        profile = "Pruebas"
        words = listOf("나무", "바다")
        val refused = bridge().sendBatch(listOf(WordCard("바람")), emptyList(), DECK, DECK) as AnkiBatchOutcome.Sent
        assertEquals(0, refused.words)
        assertTrue(refused.message, refused.message.contains("Abre tu perfil de siempre"))
        assertTrue(added.isEmpty())

        profile = "User 1"
        words = yours
        val sent = bridge().sendBatch(listOf(WordCard("바람")), emptyList(), DECK, DECK) as AnkiBatchOutcome.Sent
        assertEquals(1, sent.words)
    }

    @Test
    fun conUnAnkiConnectQueNoSabeElPerfilTodoSigueComoAntes() = runBlocking {
        profile = null
        val anki = bridge()
        assertTrue(anki.refresh(emptySet()).available)
        assertTrue(anki.sendWord(word("바람"), DECK).sent)
        words = yours.take(15)
        assertTrue(anki.refresh(emptySet()).available)
    }

    @Test
    fun traerUsaLoQueHayAhoraYSoloConAnkiCerradoLoDeAntes() = runBlocking {
        val before = listOf(imported("바람"))
        val anki = bridge()
        // Lo nuevo de antes ya no está en Anki: no se trae.
        assertTrue(anki.refresh(yours.toSet()).toImport(before).isEmpty())
        assertEquals(listOf(yours[0]), anki.refresh(yours.drop(1).toSet()).toImport(before).map { it.baseForm })
        server.stop(0)
        val closed = anki.refresh(yours.toSet())
        assertFalse(closed.available)
        assertEquals(before, closed.toImport(before))
    }

    private fun word(form: String) = Word(baseForm = form, type = "sustantivo", meaning = "viento", level = "1급", source = "manual")

    private fun imported(form: String) = AnkiImportWord(baseForm = form, type = "sustantivo", meaning = null, level = "desconocido", deck = "x", stage = com.jorge.koreandiary.anki.AnkiStage.NEW)

    private companion object {
        const val DECK = "Coreano::2 Media::Words"
        val yours = ("가게 가격 가방 가수 가족 감기 강 개 거리 건물 겨울 계단 고기 공원 공항 과일 교실 구두 구름 국").split(" ")
    }
}
