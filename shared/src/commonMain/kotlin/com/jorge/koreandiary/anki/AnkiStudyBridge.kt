package com.jorge.koreandiary.anki

import com.jorge.koreandiary.data.db.Word
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Resultado de consultar Anki en vivo (AnkiConnect en PC o AnkiDroid en Android). */
data class AnkiRefreshResult(
    val available: Boolean,
    val snapshot: AnkiSnapshot?,
    /** Palabras de tus mazos propios de `Coreano` (sin Evita) que todavía no están en Estudio. */
    val newWords: List<AnkiImportWord> = emptyList(),
    val note: String? = null,
)

/** Resultado de mandar una palabra de Estudio a Anki en formato `Maru Korean`. */
data class AnkiSendResult(
    val sent: Boolean,
    val alreadyExists: Boolean = false,
    val deck: String = "",
    val message: String,
)

/** Resultado de enviar un lote de palabras y oraciones a Anki (p. ej. conversación externa). */
sealed interface AnkiBatchOutcome {
    /** Faltan tipos de nota de Maru en AnkiDroid y todavía no se confirmó crearlos. */
    data class MissingTypes(val names: List<String>) : AnkiBatchOutcome

    data class Sent(
        val words: Int,
        val sentences: Int,
        val already: Int,
        val keys: Set<String>,
        val audioNote: String? = null,
        val message: String,
    ) : AnkiBatchOutcome
}

/**
 * Puente común entre Estudio / Conversación externa (`shared/src/diaryUi`) y Anki.
 * En Windows usa AnkiConnect (`127.0.0.1:8765`) y publica el estado por Drive;
 * en Android combina el estado sincronizado por Drive con lectura/envío en vivo en AnkiDroid.
 */
interface AnkiStudyBridge {
    /** Estado actual conocido (snapshot sincronizado + lecturas/envíos en vivo). */
    val status: StateFlow<AnkiSnapshot?>

    /** Nombre de la fuente local («AnkiConnect» o «AnkiDroid»). */
    val sourceLabel: String

    /** True si el cliente local de Anki está disponible en el dispositivo. */
    fun isInstalled(): Boolean = true

    /** True si falta conceder el permiso de lectura/escritura a AnkiDroid (solo Android). */
    fun needsPermission(): Boolean = false

    /** Consulta Anki en vivo, actualiza etapas/submazos y lista palabras nuevas de `Coreano` (sin Evita). */
    suspend fun refresh(existingForms: Set<String>): AnkiRefreshResult

    /** Manda [word] al mazo [deck] en formato `Maru Korean`. */
    suspend fun sendWord(word: Word, deck: String, exampleSentence: String? = null): AnkiSendResult

    /** Claves ([WorkbookCards.key]) de [words] y [sentences] que ya existen en Anki. */
    suspend fun existingKeys(words: List<WordCard>, sentences: List<SentenceCard>): Set<String> = emptySet()

    /** Manda [words] y [sentences] en lote a [wordDeck] y [sentenceDeck] con audio. */
    suspend fun sendBatch(
        words: List<WordCard>,
        sentences: List<SentenceCard>,
        wordDeck: String,
        sentenceDeck: String,
        createMissing: Boolean = true,
        progress: (String) -> Unit = {},
    ): AnkiBatchOutcome = AnkiBatchOutcome.Sent(
        words = 0,
        sentences = 0,
        already = 0,
        keys = emptySet(),
        message = "Anki no está disponible en este entorno.",
    )
}

/** Implementación nula para tests donde no hay Anki instalado ni abierto. */
object NoopAnkiStudyBridge : AnkiStudyBridge {
    override val status: StateFlow<AnkiSnapshot?> = MutableStateFlow(null)
    override val sourceLabel: String = "Anki"
    override fun isInstalled(): Boolean = false
    override suspend fun refresh(existingForms: Set<String>) = AnkiRefreshResult(available = false, snapshot = null)
    override suspend fun sendWord(word: Word, deck: String, exampleSentence: String?) =
        AnkiSendResult(sent = false, message = "Anki no está disponible en este entorno.")
}
