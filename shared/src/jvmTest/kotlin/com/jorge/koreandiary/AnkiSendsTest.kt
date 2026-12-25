package com.jorge.koreandiary

import com.jorge.koreandiary.anki.AnkiBatchOutcome
import com.jorge.koreandiary.anki.AnkiCase
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiNote
import com.jorge.koreandiary.anki.AnkiProblems
import com.jorge.koreandiary.anki.AnkiSendResult
import com.jorge.koreandiary.anki.AnkiSends
import com.jorge.koreandiary.anki.AnkiStudyBridge
import com.jorge.koreandiary.anki.NoopAnkiStudyBridge
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.settings.AppSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lo que la app le manda a Anki: envíos que siguen sin ti, nombres de mazo y qué se dice cuando falla (D-28). */
class AnkiSendsTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Un Anki que espera a [gate] antes de contestar. */
    private class SlowAnki : AnkiStudyBridge by NoopAnkiStudyBridge {
        val gate = CompletableDeferred<Unit>()
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        var missing = false

        override suspend fun sendBatch(
            words: List<WordCard>, sentences: List<SentenceCard>, wordDeck: String, sentenceDeck: String,
            createMissing: Boolean, progress: (String) -> Unit,
        ): AnkiBatchOutcome {
            asked += words.joinToString { it.word }
            progress("Agregando…")
            gate.await()
            if (missing && !createMissing) return AnkiBatchOutcome.MissingTypes(listOf("Maru Korean"))
            return AnkiBatchOutcome.Sent(words.size, 0, 0, words.map(WorkbookCards::key).toSet(), message = "Listo: ${words.size}.")
        }

        override suspend fun addMeaning(card: WordCard, note: AnkiNote, progress: (String) -> Unit) =
            AnkiSendResult(sent = true, message = "Agregado.")

        override suspend fun sendWord(word: Word, deck: String, exampleSentence: String?, createMissing: Boolean): AnkiSendResult =
            if (createMissing) AnkiSendResult(sent = true, message = "$exampleSentence") else AnkiSendResult(sent = false, message = "", missingTypes = listOf("Maru Korean"))
    }

    private val anki = SlowAnki()
    private val sends = AnkiSends(scope, anki)
    private val saved = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Set<String>>>()

    private fun send(id: String, form: String, createMissing: Boolean = false) =
        sends.batch(id, listOf(WordCard(form)), emptyList(), "Coreano", "Coreano", createMissing) { saved += id to it }

    private suspend fun ended(id: String) = withTimeout(5_000) { sends.all.first { it[id]?.outcome != null }.getValue(id) }

    private suspend fun step(id: String, text: String) = withTimeout(5_000) { sends.all.first { it[id]?.step == text } }

    @After
    fun close() = scope.cancel()

    /** La pantalla que lo pidió se cierra a la mitad: antes el envío se cortaba ahí. */
    @Test
    fun elEnvioTerminaAunqueCierresLaPantallaYAlVolverDiceComo() = runBlocking {
        val screen = CoroutineScope(Job())
        send("xc:1", "약속")
        step("xc:1", "Agregando…")
        screen.cancel()
        anki.gate.complete(Unit)

        val done = ended("xc:1")
        assertNull(done.step)
        assertEquals("Listo: 1.", done.outcome!!.message)
        assertTrue(done.outcome.added)
        assertEquals("Queda anotado en la conversación", listOf("xc:1" to setOf("w:약속")), saved.toList())
        // La pantalla lo muestra una vez.
        sends.seen("xc:1")
        assertTrue(sends.all.value.isEmpty())
    }

    @Test
    fun vanDeAUnoYElMismoNoSeEnviaDosVeces() = runBlocking {
        send("wb:1", "약속")
        step("wb:1", "Agregando…")
        send("wb:1", "약속")
        send("xc:1", "바람")
        step("xc:1", AnkiSends.WAITING)
        sends.seen("wb:1")
        assertEquals("Uno en curso no se olvida", "Agregando…", sends.all.value.getValue("wb:1").step)
        assertEquals(listOf("약속"), anki.asked.toList())

        anki.gate.complete(Unit)
        ended("wb:1")
        ended("xc:1")
        assertEquals(listOf("약속", "바람"), anki.asked.toList())
    }

    @Test
    fun siFaltaElFormatoDeMaruSePreguntaYSeVuelveAMandar() = runBlocking {
        anki.gate.complete(Unit)
        anki.missing = true
        send("wb:1", "약속")
        assertEquals(listOf("Maru Korean"), ended("wb:1").outcome!!.missingTypes)
        assertTrue(saved.isEmpty())
        sends.seen("wb:1")
        send("wb:1", "약속", createMissing = true)
        assertTrue(ended("wb:1").outcome!!.added)

        // En Estudio también se pregunta: antes los creaba sin decir nada.
        val word = Word(id = 7, baseForm = "약속", type = "sustantivo", source = "manual")
        sends.word("word:7", word, "Coreano", createMissing = false) { "약속이 있어요." }
        val asked = ended("word:7").outcome!!
        assertEquals(listOf("Maru Korean"), asked.missingTypes)
        assertFalse(asked.added)
        sends.seen("word:7")
        sends.word("word:7", word, "Coreano", createMissing = true) { "약속이 있어요." }
        assertEquals("약속이 있어요.", ended("word:7").outcome!!.message)
    }

    @Test
    fun loDeUnaPalabraSeDiceEnSuBoton() = runBlocking {
        val card = WordCard("지키다")
        sends.meaning("wb:1", card, AnkiCase(AnkiCase.Kind.MEANING, AnkiNote(1L, "지키다", emptyList())), "Coreano", apart = false) { saved += "wb:1" to it }
        val done = ended("wb:1")
        assertEquals("w:지키다", done.card)
        assertEquals(setOf("w:지키다"), done.outcome!!.keys)
        assertEquals(listOf("wb:1" to setOf("w:지키다")), saved.toList())
    }

    /** Un fallo no puede dejar la cola trabada. */
    @Test
    fun unFalloSeDiceYElSiguienteEntra() = runBlocking {
        anki.gate.complete(Unit)
        sends.batch("xc:1", listOf(WordCard("약속")), emptyList(), "Coreano", "Coreano", false) { error("disco lleno") }
        assertEquals("No se pudo terminar el envío: disco lleno", ended("xc:1").outcome!!.message)
        send("xc:2", "바람")
        assertTrue(ended("xc:2").outcome!!.added)
    }

    @Test
    fun elNombreDelMazoSeLimpiaComoLoGuardaAnki() {
        mapOf(
            "Coreano::4A::Words" to "Coreano::4A::Words",
            " Coreano :: 4A :: Words:: " to "Coreano::4A::Words",
            "coreano::4A::Words::" to "Coreano::4A::Words",
            "::Coreano::::4A" to "Coreano::4A",
            "Coreano::4A:" to "Coreano::4A",
            "Mi mazo" to "Mi mazo",
            " :: " to "", "" to "",
        ).forEach { (raw, clean) -> assertEquals("«$raw»", clean, AnkiDecks.cleanDeck(raw)) }

        val default = "Coreano::4A::Words"
        assertEquals("El de siempre no se guarda: sigue a tu nivel", "", AnkiDecks.chosenDeck("coreano::4a::words ", default))
        assertEquals("", AnkiDecks.chosenDeck("  ", default))
        assertEquals("Coreano::Otro", AnkiDecks.chosenDeck("coreano::Otro::", default))

        // Los que ya estaban guardados con un espacio o «::» de más también sirven.
        val settings = AppSettings(level = "4A", ankiWordDeck = "Coreano::Mío:: ", ankiConvSentenceDeck = " : ")
        assertEquals("Coreano::Mío", settings.ankiDeck(words = true))
        assertEquals("Coreano::Mío", settings.ankiConversationDeck(words = true))
        assertEquals("Coreano::4A::Sentences", settings.ankiConversationDeck(words = false))
    }

    /** Anki no distingue mayúsculas en los mazos, pero al agregar una nota sí pide el nombre exacto. */
    @Test
    fun elMazoQueYaExisteSeUsaComoEstaEscrito() {
        val there = listOf("Predeterminado", "Coreano", "Coreano::4A", "Coreano::4A::Words", "Juegos")
        assertEquals("Coreano::4A::Words", AnkiDecks.deckIn(there, "coreano::4a::WORDS"))
        assertEquals("Coreano::4A::Nuevas", AnkiDecks.deckIn(there, "Coreano::4a::Nuevas"))
        assertEquals("Juegos::Xeno", AnkiDecks.deckIn(there, "juegos::Xeno"))
        assertEquals("Otro::Mazo", AnkiDecks.deckIn(there, "Otro::Mazo"))
        assertEquals("", AnkiDecks.deckIn(there, " "))
    }

    @Test
    fun loQueDiceAnkiSaleEnEspanolYConQueHacer() {
        mapOf(
            "cannot create note because it is a duplicate" to "ya hay una igual en ese mazo",
            "model was not found: Maru Korean" to "Anki no tiene el tipo de nota «Maru Korean»",
            "deck was not found: Coreano::4A" to "Anki no tiene el mazo «Coreano::4A»",
            "algo nuevo." to "Anki dijo: «algo nuevo»",
            null to "Anki no dijo por qué",
        ).forEach { (said, spanish) -> assertEquals(spanish, AnkiProblems.say(said)) }
        assertTrue(AnkiProblems.say("cannot create note because it is empty").contains("vacía"))
        assertTrue(AnkiProblems.say("valid api key must be provided").contains("apiKey"))
        assertTrue(AnkiProblems.say("unsupported action").contains("actualízalo"))
        assertTrue(AnkiProblems.withoutCollection("collection is not available"))
        assertFalse(AnkiProblems.withoutCollection("unsupported action"))
    }
}
