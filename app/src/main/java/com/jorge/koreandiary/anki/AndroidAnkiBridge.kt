package com.jorge.koreandiary.anki

import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.data.ItemSource
import com.jorge.koreandiary.data.db.Word
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.YearMonth

/**
 * Puente de Estudio con Anki en Android:
 * - Recibe la foto completa de etapas (`Nueva` / `En repaso` / `Madura`) y submazos sincronizada
 *   desde Windows vía Google Drive (`anki/status`).
 * - La combina en vivo con lo que hay en AnkiDroid (mazos propios de `Coreano` sin `Evita`), permite
 *   traer palabras nuevas de `Maru Korean` y mandar palabras con audio mediante [AnkiMiner].
 */
class AndroidAnkiBridge(private val c: AppContainer) : AnkiStudyBridge {
    private val droid = AnkiDroid(c.app)
    private val miner by lazy { AnkiMiner(c) }
    private val live = MutableStateFlow<Map<String, AnkiCardInfo>>(emptyMap())
    private val _status = MutableStateFlow<AnkiSnapshot?>(null)
    override val status: StateFlow<AnkiSnapshot?> = _status.asStateFlow()
    override val sourceLabel: String = "AnkiDroid"

    init {
        c.appScope.launch {
            combine(c.driveSync.ankiStatus, live) { synced, local ->
                when {
                    synced != null -> synced.merge(local)
                    local.isNotEmpty() -> AnkiSnapshot(System.currentTimeMillis(), local)
                    else -> null
                }
            }.collect { _status.value = it }
        }
    }

    override fun isInstalled(): Boolean = droid.installed()

    override fun needsPermission(): Boolean = droid.installed() && !droid.permitted()

    /** Lo que ya tiene AnkiDroid y las palabras que ya tienes en la PC, aunque todavía no hayan llegado a este celular (D-06). */
    override suspend fun existingKeys(words: List<WordCard>, sentences: List<SentenceCard>, wordDeck: String): Set<String> =
        miner.alreadyInAnki(words, sentences) + _status.value?.keysOf(words).orEmpty()

    override suspend fun refresh(existingForms: Set<String>, acceptOther: Boolean): AnkiRefreshResult = withContext(Dispatchers.IO) {
        if (!droid.installed()) {
            return@withContext AnkiRefreshResult(
                available = false,
                snapshot = _status.value,
                note = "AnkiDroid no está instalado en este celular. El estado se actualizará cuando sincronices desde la PC.",
            )
        }
        if (!droid.permitted()) {
            return@withContext AnkiRefreshResult(
                available = false,
                snapshot = _status.value,
                note = "Falta permiso de AnkiDroid para leer tus mazos de Coreano.",
            )
        }
        try {
            val ownDecks = droid.ownKoreanVocabDecks()
            val (liveCards, allWords) = droid.readOwnMaruWords(ownDecks)
            live.value = liveCards
            val synced = c.driveSync.sharedAnkiStatus()
            val merged = when {
                synced != null -> synced.merge(liveCards)
                liveCards.isNotEmpty() -> AnkiSnapshot(System.currentTimeMillis(), liveCards)
                else -> AnkiSnapshot(System.currentTimeMillis(), emptyMap())
            }
            _status.value = merged
            val newWords = allWords.filter { it.baseForm !in existingForms }
            AnkiRefreshResult(available = true, snapshot = merged, newWords = newWords, words = allWords)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AnkiRefreshResult(
                available = false,
                snapshot = _status.value,
                note = problem(e),
            )
        }
    }

    /** Qué pasó y qué hacer. */
    private fun problem(e: Exception): String = when (e) {
        is AnkiStop -> e.message.orEmpty()
        is SecurityException -> "AnkiDroid no dejó entrar a esta app. Dale el permiso en los ajustes de Android: Apps › esta app › Permisos."
        else -> "AnkiDroid no respondió bien (${e.message ?: e.javaClass.simpleName}). Ábrelo, espera a que cargue tus mazos y vuelve a intentarlo."
    }

    override suspend fun sendWord(word: Word, deck: String, exampleSentence: String?, createMissing: Boolean): AnkiSendResult {
        if (!droid.installed()) return AnkiSendResult(sent = false, message = "Instala AnkiDroid en este celular para mandar tarjetas.")
        if (!droid.permitted()) return AnkiSendResult(sent = false, message = "Concede el permiso de AnkiDroid antes de mandar tarjetas.")
        return try {
            val month = YearMonth.now().toString()
            val book = if (word.source == ItemSource.WORKBOOK) bookCard(word, month) else null
            val card = book ?: withContext(Dispatchers.Default) {
                WorkbookCards.studyWordCard(
                    form = word.baseForm,
                    kind = word.type,
                    meaningEs = word.meaning,
                    level = word.level,
                    sentence = exampleSentence,
                    dictionary = c.dictionary,
                    catalog = c.catalog,
                    analyzer = c.kiwi.loadedOrNull(),
                    month = month,
                )
            }
            val outcome = miner.send(
                words = listOf(card),
                sentences = emptyList(),
                wordDeck = deck,
                sentenceDeck = c.settings.state.value.ankiDeck(words = false),
                createMissing = createMissing,
                progress = {},
            )
            when (outcome) {
                is AnkiMiner.Outcome.MissingTypes ->
                    AnkiSendResult(sent = false, message = "", missingTypes = outcome.names)
                is AnkiMiner.Outcome.Sent -> {
                    val shortDeck = AnkiDecks.shortSubdeck(deck)
                    val updated = LinkedHashMap(live.value)
                    updated[word.baseForm] = AnkiCardInfo(word.baseForm, shortDeck, AnkiStage.NEW)
                    live.value = updated
                    AnkiSendResult(
                        sent = outcome.words > 0,
                        alreadyExists = outcome.words == 0 && outcome.already > 0,
                        deck = shortDeck,
                        message = if (book != null && outcome.words > 0) "${outcome.message} ${BookCards.note(book, word.meaning)}" else outcome.message,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AnkiSendResult(sent = false, message = problem(e))
        }
    }

    /** La tarjeta de una palabra que vino de tu libro, con la oración de la página (D-25); null si ninguna página la tiene así. */
    private suspend fun bookCard(word: Word, month: String): WordCard? {
        if (c.workbook.sessions.value.isEmpty()) c.workbook.refresh()
        val form = word.baseForm.trim()
        return withContext(Dispatchers.Default) {
            runCatching {
                BookCards.card(
                    form = form,
                    kind = word.type,
                    meaning = word.meaning,
                    level = word.level,
                    pages = c.workbook.sessions.value.asSequence().filter { it.mayHave(form) }.mapNotNull { it.savedPage() },
                    bookLevel = c.settings.state.value.level,
                    dictionary = c.dictionary,
                    catalog = c.catalog,
                    analyzer = c.kiwi.loadedOrNull(),
                    month = month,
                )
            }.getOrNull()
        }
    }

    override suspend fun sendBatch(
        words: List<WordCard>,
        sentences: List<SentenceCard>,
        wordDeck: String,
        sentenceDeck: String,
        createMissing: Boolean,
        progress: (String) -> Unit,
    ): AnkiBatchOutcome {
        if (!droid.installed()) {
            return AnkiBatchOutcome.Sent(0, 0, 0, emptySet(), message = "Instala AnkiDroid en este celular para mandar tarjetas.")
        }
        if (!droid.permitted()) {
            return AnkiBatchOutcome.Sent(0, 0, 0, emptySet(), message = "Concede el permiso de AnkiDroid antes de mandar tarjetas.")
        }
        return try {
            when (val outcome = miner.send(words, sentences, wordDeck, sentenceDeck, createMissing, progress)) {
                is AnkiMiner.Outcome.MissingTypes -> AnkiBatchOutcome.MissingTypes(outcome.names)
                is AnkiMiner.Outcome.Sent -> {
                    if (outcome.words > 0) {
                        val shortDeck = AnkiDecks.shortSubdeck(wordDeck)
                        val updated = LinkedHashMap(live.value)
                        words.forEach { w ->
                            if (WorkbookCards.key(w) in outcome.keys) {
                                val form = w.word.trim()
                                updated.putIfAbsent(form, AnkiCardInfo(form, shortDeck, AnkiStage.NEW))
                            }
                        }
                        live.value = updated
                    }
                    AnkiBatchOutcome.Sent(
                        words = outcome.words,
                        sentences = outcome.sentences,
                        already = outcome.already,
                        keys = outcome.keys,
                        audioNote = outcome.audioNote,
                        message = outcome.message,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AnkiBatchOutcome.Sent(
                words = 0,
                sentences = 0,
                already = 0,
                keys = emptySet(),
                message = problem(e),
            )
        }
    }

    override suspend fun wordNotes(forms: Collection<String>): List<AnkiNote> = miner.wordNotes(forms)

    override suspend fun addMeaning(card: WordCard, note: AnkiNote, progress: (String) -> Unit): AnkiSendResult =
        attempt { miner.addMeaning(card, note.id, progress) }

    override suspend fun sendApart(card: WordCard, deck: String, progress: (String) -> Unit): AnkiSendResult =
        attempt { miner.sendApart(card, deck, progress) }

    private suspend fun attempt(write: suspend () -> AnkiSendResult): AnkiSendResult = try {
        write()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AnkiSendResult(sent = false, message = problem(e))
    }
}
