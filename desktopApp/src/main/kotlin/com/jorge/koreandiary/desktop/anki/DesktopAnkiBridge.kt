package com.jorge.koreandiary.desktop.anki

import com.jorge.koreandiary.anki.AnkiCardInfo
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiRefreshResult
import com.jorge.koreandiary.anki.AnkiSendResult
import com.jorge.koreandiary.anki.AnkiSnapshot
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.AnkiStudyBridge
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.kiwi.KiwiService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
 * Puente de Estudio con Anki en Windows mediante AnkiConnect.
 * Persiste la foto ligera en `anki-status.json` para que exista sin Anki abierto y para que
 * `StudySync` la sincronice con Android por Google Drive (`anki/status`).
 */
class DesktopAnkiBridge(
    private val statusFile: File,
    private val dictionary: KoreanDictionary,
    private val catalog: StandardCatalog,
    private val kiwi: KiwiService,
    private val onSnapshotChanged: () -> Unit,
    private val client: AnkiConnectClient = AnkiConnectClient(),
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
            val result = client.sendWord(card, deck)
            if (result.sent || result.alreadyExists) {
                val now = System.currentTimeMillis()
                val info = AnkiCardInfo(word.baseForm, result.deck.ifEmpty { AnkiDecks.shortSubdeck(deck) }, AnkiStage.NEW)
                val next = (_status.value ?: AnkiSnapshot(now, emptyMap())).merge(mapOf(word.baseForm to info), at = now)
                persist(next)
                _status.value = next
                onSnapshotChanged()
            }
            result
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
