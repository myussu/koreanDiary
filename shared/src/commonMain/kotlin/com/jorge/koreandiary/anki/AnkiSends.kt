package com.jorge.koreandiary.anki

import com.jorge.koreandiary.data.db.Word
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * Los envíos a Anki, en el alcance de la app: siguen aunque salgas de la pantalla (D-28), como lo que se le pide a la IA
 * (D-20). Antes se cortaban a la mitad, con el audio ya pedido. Al volver, la pantalla muestra en qué van o cómo
 * terminaron. Van de a uno: dos a la vez podían agregar la misma palabra dos veces.
 */
class AnkiSends(private val scope: CoroutineScope, private val anki: AnkiStudyBridge) {
    /** [step]: en qué va; null si terminó, y entonces [outcome] dice cómo. [card]: la palabra cuyo botón lo pidió (D-24). */
    data class Send(val step: String?, val card: String? = null, val outcome: Outcome? = null)

    /** [keys]: lo que ya está en Anki ([WorkbookCards.key]). [added]: agregó algo. [missingTypes]: hay que preguntar antes de crearlos. */
    data class Outcome(
        val message: String? = null,
        val keys: Set<String> = emptySet(),
        val added: Boolean = false,
        val missingTypes: List<String> = emptyList(),
    )

    private val turn = Mutex()
    private val _all = MutableStateFlow<Map<String, Send>>(emptyMap())

    /** Los que están en curso y los que terminaron sin que los vieras ([seen]), por quien los pidió. */
    val all: StateFlow<Map<String, Send>> = _all.asStateFlow()

    /**
     * Manda [words] y [sentences] ([AnkiStudyBridge.sendBatch]). [save] guarda en su página o conversación las que ya están en
     * Anki, aunque hayas salido.
     */
    fun batch(
        id: String,
        words: List<WordCard>,
        sentences: List<SentenceCard>,
        wordDeck: String,
        sentenceDeck: String,
        createMissing: Boolean,
        save: suspend (Set<String>) -> Unit,
    ) = launch(id) { step ->
        when (val result = anki.sendBatch(words, sentences, wordDeck, sentenceDeck, createMissing, step)) {
            is AnkiBatchOutcome.MissingTypes -> Outcome(missingTypes = result.names)
            is AnkiBatchOutcome.Sent -> {
                if (result.keys.isNotEmpty()) save(result.keys)
                Outcome(result.message, result.keys, added = result.words + result.sentences > 0)
            }
        }
    }

    /** Suma el significado de [card] a la tarjeta que ya tienes ([case]) o, con [apart], le hace la suya en [deck] (D-24). */
    fun meaning(id: String, card: WordCard, case: AnkiCase, deck: String, apart: Boolean, save: suspend (Set<String>) -> Unit) {
        val key = WorkbookCards.key(card)
        launch(id, key) { step ->
            val result = if (apart) anki.sendApart(card, deck, step) else anki.addMeaning(card, case.note, step)
            val keys = if (result.sent || result.alreadyExists) setOf(key) else emptySet()
            if (keys.isNotEmpty()) save(keys)
            Outcome(result.message, keys, added = result.sent)
        }
    }

    /** Manda una palabra de Estudio; [example] busca la oración tuya que la usa. */
    fun word(id: String, word: Word, deck: String, createMissing: Boolean, example: suspend () -> String?) = launch(id) {
        val result = anki.sendWord(word, deck, example(), createMissing)
        Outcome(result.message, added = result.sent, missingTypes = result.missingTypes)
    }

    /** Empieza el envío de [id]; no hace nada si ya tiene uno en curso. [work] recibe con qué decir en qué va. */
    private fun launch(id: String, card: String? = null, work: suspend (step: (String) -> Unit) -> Outcome) {
        val before = _all.getAndUpdate { if (it[id]?.step != null) it else it + (id to Send(STARTING, card)) }
        if (before[id]?.step != null) return
        val step: (String) -> Unit = { text -> _all.update { it + (id to Send(text, card)) } }
        scope.launch {
            val outcome = try {
                if (!turn.tryLock()) {
                    step(WAITING)
                    turn.lock()
                }
                try {
                    work(step)
                } finally {
                    turn.unlock()
                }
            } catch (e: CancellationException) {
                _all.update { it - id }
                throw e
            } catch (e: Exception) {
                Outcome("No se pudo terminar el envío: ${e.message ?: e.javaClass.simpleName}")
            }
            _all.update { it + (id to Send(null, card, outcome)) }
        }
    }

    /** La pantalla ya mostró cómo terminó: no se vuelve a decir. */
    fun seen(id: String) = _all.update { if (it[id]?.step == null) it - id else it }

    companion object {
        const val STARTING = "Preparando las tarjetas…"
        const val WAITING = "Esperando a que termine otro envío a Anki…"
    }
}
