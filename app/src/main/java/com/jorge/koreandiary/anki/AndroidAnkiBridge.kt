package com.jorge.koreandiary.anki

import com.jorge.koreandiary.AppContainer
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

    override fun needsPermission(): Boolean = droid.installed() && !droid.permitted()

    override suspend fun refresh(existingForms: Set<String>): AnkiRefreshResult = withContext(Dispatchers.IO) {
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
            AnkiRefreshResult(available = true, snapshot = merged, newWords = newWords)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AnkiRefreshResult(
                available = false,
                snapshot = _status.value,
                note = "No se pudo leer AnkiDroid: ${e.message ?: e.javaClass.simpleName}",
            )
        }
    }

    override suspend fun sendWord(word: Word, deck: String, exampleSentence: String?): AnkiSendResult {
        if (!droid.installed()) return AnkiSendResult(sent = false, message = "Instala AnkiDroid en este celular para mandar tarjetas.")
        if (!droid.permitted()) return AnkiSendResult(sent = false, message = "Concede el permiso de AnkiDroid antes de mandar tarjetas.")
        return try {
            val card = withContext(Dispatchers.Default) {
                WorkbookCards.studyWordCard(
                    form = word.baseForm,
                    kind = word.type,
                    meaningEs = word.meaning,
                    level = word.level,
                    sentence = exampleSentence,
                    dictionary = c.dictionary,
                    catalog = c.catalog,
                    analyzer = c.kiwi.loadedOrNull(),
                    month = YearMonth.now().toString(),
                )
            }
            val outcome = miner.send(
                words = listOf(card),
                sentences = emptyList(),
                wordDeck = deck,
                sentenceDeck = c.settings.state.value.ankiDeck(words = false),
                createMissing = true,
                progress = {},
            )
            when (outcome) {
                is AnkiMiner.Outcome.MissingTypes ->
                    AnkiSendResult(sent = false, message = "Falta el tipo de nota «Maru Korean» en AnkiDroid.")
                is AnkiMiner.Outcome.Sent -> {
                    val shortDeck = AnkiDecks.shortSubdeck(deck)
                    val updated = LinkedHashMap(live.value)
                    updated[word.baseForm] = AnkiCardInfo(word.baseForm, shortDeck, AnkiStage.NEW)
                    live.value = updated
                    AnkiSendResult(
                        sent = outcome.words > 0,
                        alreadyExists = outcome.words == 0 && outcome.already > 0,
                        deck = shortDeck,
                        message = outcome.message,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AnkiSendResult(sent = false, message = e.message ?: "No se pudo mandar la tarjeta a AnkiDroid.")
        }
    }
}
