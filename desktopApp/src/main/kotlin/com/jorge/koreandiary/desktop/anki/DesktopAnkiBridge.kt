package com.jorge.koreandiary.desktop.anki

import com.jorge.koreandiary.anki.AnkiBatchOutcome
import com.jorge.koreandiary.anki.AnkiCardInfo
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiRefreshResult
import com.jorge.koreandiary.anki.AnkiSendResult
import com.jorge.koreandiary.anki.AnkiSnapshot
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.AnkiStudyBridge
import com.jorge.koreandiary.anki.CardAudio
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.kiwi.KiwiService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.YearMonth

/**
 * Puente de Estudio y Conversación externa con Anki en Windows mediante AnkiConnect.
 * Persiste la foto ligera en `anki-status.json` para que exista sin Anki abierto y para que
 * `StudySync` la sincronice con Android por Google Drive (`anki/status`), y sube audio WAV con
 * `storeMediaFile` (Gemini TTS + respaldo SAPI de Windows).
 */
class DesktopAnkiBridge(
    private val statusFile: File,
    private val dictionary: KoreanDictionary,
    private val catalog: StandardCatalog,
    private val kiwi: KiwiService,
    private val onSnapshotChanged: () -> Unit,
    private val client: AnkiConnectClient = AnkiConnectClient(),
    private val audio: DesktopAnkiAudio? = null,
) : AnkiStudyBridge {

    private val _status = MutableStateFlow(loadDisk())
    override val status: StateFlow<AnkiSnapshot?> = _status.asStateFlow()
    override val sourceLabel: String = "AnkiConnect"

    /** Cuerpo JSONArray listo para emitir a Google Drive (`anki/status`). */
    fun encodedForSync(): String? = _status.value?.encode()

    /** Adopta un snapshot más reciente llegado por Drive si todavía no hay uno local más nuevo. */
    fun absorbSynced(synced: AnkiSnapshot?) {
        if (synced == null) return
        val current = _status.value
        if (current == null || synced.updatedAt > current.updatedAt) {
            _status.value = synced
        }
    }

    override suspend fun refresh(existingForms: Set<String>): AnkiRefreshResult {
        return try {
            val (snapshot, allWords) = client.readOwnVocab()
            persist(snapshot)
            _status.value = snapshot
            onSnapshotChanged()
            val newWords = allWords.filter { it.baseForm !in existingForms }
            AnkiRefreshResult(available = true, snapshot = snapshot, newWords = newWords)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val note = when (e) {
                is ConnectException, is SocketTimeoutException ->
                    "Abre Anki en esta PC (con el complemento AnkiConnect activo) para actualizar el estado."
                else -> "No se pudo leer AnkiConnect: ${e.message ?: e.javaClass.simpleName}"
            }
            AnkiRefreshResult(available = false, snapshot = _status.value, note = note)
        }
    }

    override suspend fun existingKeys(words: List<WordCard>, sentences: List<SentenceCard>): Set<String> {
        return try {
            client.existingKeys(words, sentences)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            val known = _status.value?.cards ?: return emptySet()
            words.filter { it.word.trim() in known }.map(WorkbookCards::key).toSet()
        }
    }

    override suspend fun sendWord(word: Word, deck: String, exampleSentence: String?): AnkiSendResult {
        return try {
            val card = withContext(Dispatchers.Default) {
                WorkbookCards.studyWordCard(
                    form = word.baseForm,
                    kind = word.type,
                    meaningEs = word.meaning,
                    level = word.level,
                    sentence = exampleSentence,
                    dictionary = dictionary,
                    catalog = catalog,
                    analyzer = kiwi.loadedOrNull(),
                    month = YearMonth.now().toString(),
                )
            }
            // Comprobar antes de sintetizar audio para no gastar cuota en una palabra que ya existe.
            val existing = client.existingKeys(listOf(card), emptyList())
            val sounds = if (WorkbookCards.key(card) in existing || audio == null) {
                UploadedAudio(emptyMap(), null)
            } else {
                uploadSounds(CardAudio.texts(listOf(card), emptyList()), progress = {})
            }
            val result = client.sendWord(
                card = card,
                deck = deck,
                wordAudio = sounds.tags[card.word.trim()].orEmpty(),
                sentenceAudio = sounds.tags[card.sentence.trim()].orEmpty(),
            )
            if (result.sent || result.alreadyExists) {
                val now = System.currentTimeMillis()
                val info = AnkiCardInfo(word.baseForm, result.deck.ifEmpty { AnkiDecks.shortSubdeck(deck) }, AnkiStage.NEW)
                val next = (_status.value ?: AnkiSnapshot(now, emptyMap())).merge(mapOf(word.baseForm to info), at = now)
                persist(next)
                _status.value = next
                onSnapshotChanged()
            }
            val msg = listOfNotNull(result.message.takeIf { it.isNotBlank() }, if (result.sent) sounds.note else null).joinToString(" ")
            result.copy(message = msg)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = when (e) {
                is ConnectException, is SocketTimeoutException ->
                    "Abre Anki en esta PC (con AnkiConnect activo) para mandar tarjetas."
                else -> e.message ?: "No se pudo mandar la tarjeta a Anki."
            }
            AnkiSendResult(sent = false, message = msg)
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
        var addedWords = 0
        var addedSentences = 0
        var extraAlready = 0
        val alreadyKeys = LinkedHashSet<String>()
        val sentKeys = LinkedHashSet<String>()
        val newSnapshotCards = LinkedHashMap<String, AnkiCardInfo>()
        var audioNote: String? = null
        suspend fun flushSnapshot() {
            if (newSnapshotCards.isEmpty()) return
            withContext(NonCancellable) {
                val now = System.currentTimeMillis()
                val next = (_status.value ?: AnkiSnapshot(now, emptyMap())).merge(newSnapshotCards, at = now)
                persist(next)
                _status.value = next
                onSnapshotChanged()
            }
        }
        return try {
            progress("Comprobando duplicados en Anki…")
            val already = client.existingKeys(words, sentences)
            val newWords = words.filter { WorkbookCards.key(it) !in already }
            val newSentences = sentences.filter { WorkbookCards.key(it) !in already }
            (words.map(WorkbookCards::key) + sentences.map(WorkbookCards::key)).filter { it in already }.forEach {
                alreadyKeys += it
                sentKeys += it
            }
            if (newWords.isEmpty() && newSentences.isEmpty()) {
                return AnkiBatchOutcome.Sent(
                    words = 0,
                    sentences = 0,
                    already = alreadyKeys.size,
                    keys = alreadyKeys,
                    message = batchMessage(0, 0, alreadyKeys.size, null),
                )
            }

            val sounds = if (audio == null) {
                UploadedAudio(emptyMap(), null)
            } else {
                uploadSounds(CardAudio.texts(newWords, newSentences), progress)
            }
            audioNote = sounds.note

            progress("Agregando las tarjetas en Anki…")
            val wordShortDeck = AnkiDecks.shortSubdeck(wordDeck)

            for (w in newWords) {
                val res = client.sendWord(
                    card = w,
                    deck = wordDeck,
                    wordAudio = sounds.tags[w.word.trim()].orEmpty(),
                    sentenceAudio = sounds.tags[w.sentence.trim()].orEmpty(),
                )
                if (res.sent) {
                    addedWords++
                    sentKeys += WorkbookCards.key(w)
                    val form = w.word.trim()
                    newSnapshotCards[form] = AnkiCardInfo(form, res.deck.ifEmpty { wordShortDeck }, AnkiStage.NEW)
                } else if (res.alreadyExists) {
                    extraAlready++
                    sentKeys += WorkbookCards.key(w)
                    val form = w.word.trim()
                    newSnapshotCards[form] = AnkiCardInfo(form, res.deck.ifEmpty { wordShortDeck }, AnkiStage.NEW)
                }
            }
            for (s in newSentences) {
                val res = client.sendSentence(
                    card = s,
                    deck = sentenceDeck,
                    sentenceAudio = sounds.tags[s.sentence.trim()].orEmpty(),
                )
                if (res.sent) {
                    addedSentences++
                    sentKeys += WorkbookCards.key(s)
                } else if (res.alreadyExists) {
                    extraAlready++
                    sentKeys += WorkbookCards.key(s)
                }
            }

            flushSnapshot()

            val totalAlready = alreadyKeys.size + extraAlready
            AnkiBatchOutcome.Sent(
                words = addedWords,
                sentences = addedSentences,
                already = totalAlready,
                keys = sentKeys,
                audioNote = audioNote,
                message = batchMessage(addedWords, addedSentences, totalAlready, audioNote),
            )
        } catch (e: CancellationException) {
            flushSnapshot()
            throw e
        } catch (e: Exception) {
            flushSnapshot()
            val err = when (e) {
                is ConnectException, is SocketTimeoutException ->
                    "Abre Anki en esta PC (con AnkiConnect activo) para mandar tarjetas."
                else -> e.message ?: "No se pudieron mandar las tarjetas a Anki."
            }
            val totalAlready = alreadyKeys.size + extraAlready
            val msg = if (addedWords > 0 || addedSentences > 0) {
                "${batchMessage(addedWords, addedSentences, totalAlready, audioNote)} Se interrumpió el resto: $err"
            } else {
                err
            }
            AnkiBatchOutcome.Sent(
                words = addedWords,
                sentences = addedSentences,
                already = totalAlready,
                keys = sentKeys,
                audioNote = audioNote,
                message = msg,
            )
        }
    }

    private data class UploadedAudio(val tags: Map<String, String>, val note: String?)

    private suspend fun uploadSounds(texts: List<String>, progress: (String) -> Unit): UploadedAudio {
        val synth = audio ?: return UploadedAudio(emptyMap(), null)
        val generated = synth.sounds(texts, progress)
        if (generated.files.isEmpty()) return UploadedAudio(emptyMap(), generated.note)
        progress("Subiendo el audio a Anki…")
        val tags = LinkedHashMap<String, String>()
        var lost = 0
        for ((text, file) in generated.files) {
            val uploaded = runCatching {
                val bytes = withContext(Dispatchers.IO) { file.readBytes() }
                client.storeMediaFile(file.name, bytes)
            }.getOrNull()
            if (uploaded != null) tags[text] = uploaded else lost++
        }
        val note = listOfNotNull(
            generated.note,
            if (lost > 0) "AnkiConnect no pudo guardar $lost ${if (lost == 1) "audio" else "audios"}: esas tarjetas van sin sonido." else null,
        ).joinToString(" ").ifEmpty { null }
        return UploadedAudio(tags, note)
    }

    private fun batchMessage(words: Int, sentences: Int, already: Int, audioNote: String?): String {
        fun count(n: Int, one: String, many: String) = when (n) {
            0 -> null
            1 -> "1 $one"
            else -> "$n $many"
        }
        val added = listOfNotNull(
            count(words, "palabra", "palabras"),
            count(sentences, "oración", "oraciones"),
        ).joinToString(" y ")
        val before = when (already) {
            0 -> ""
            1 -> " 1 ya estaba en Anki."
            else -> " $already ya estaban en Anki."
        }
        val head = if (added.isEmpty()) "No había nada nuevo para Anki." else "Listo: $added en Anki."
        return head + before + (audioNote?.let { " $it" } ?: "")
    }

    private fun loadDisk(): AnkiSnapshot? =
        if (!statusFile.isFile) null else runCatching { AnkiSnapshot.decode(statusFile.readText()) }.getOrNull()

    private suspend fun persist(snapshot: AnkiSnapshot) = withContext(Dispatchers.IO) {
        statusFile.parentFile?.mkdirs()
        val tmp = Files.createTempFile(statusFile.parentFile.toPath(), statusFile.name, ".tmp")
        try {
            Files.writeString(tmp, snapshot.encode())
            try {
                Files.move(tmp, statusFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                Files.move(tmp, statusFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(tmp)
        }
    }
}
