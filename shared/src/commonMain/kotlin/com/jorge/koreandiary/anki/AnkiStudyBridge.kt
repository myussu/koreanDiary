package com.jorge.koreandiary.anki

import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.dictionary.KoreanDictionary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** Resultado de consultar Anki en vivo (AnkiConnect en PC o AnkiDroid en Android). */
data class AnkiRefreshResult(
    val available: Boolean,
    val snapshot: AnkiSnapshot?,
    /** Palabras de tus mazos propios de `Coreano` (sin Evita) que todavía no están en Estudio. */
    val newWords: List<AnkiImportWord> = emptyList(),
    val note: String? = null,
    /** Todas las palabras leídas, también las que ya están en Estudio, con lo que dice su tarjeta. */
    val words: List<AnkiImportWord> = emptyList(),
    /**
     * Lo que hay en Anki no parece tu colección (otro perfil abierto, o casi todo borrado): no se guardó nada y decides
     * tú (D-22). Solo en la PC.
     */
    val otherCollection: Boolean = false,
) {
    /**
     * Qué traer a Estudio después de volver a leer Anki: lo que hay ahora, aunque ya no haya nada nuevo. [before], lo que
     * se leyó al abrir la pantalla, vale solo si Anki se cerró; de otra colección no se trae nada.
     */
    fun toImport(before: List<AnkiImportWord>): List<AnkiImportWord> = when {
        available -> newWords
        otherCollection -> emptyList()
        else -> before
    }
}

/** Resultado de mandar una palabra de Estudio a Anki en formato `Maru Korean`. */
data class AnkiSendResult(
    val sent: Boolean,
    val alreadyExists: Boolean = false,
    val deck: String = "",
    val message: String,
    /** Tipos de nota de Maru que AnkiDroid no tiene: no mandó nada y hay que preguntar antes de crearlos (D-28). */
    val missingTypes: List<String> = emptyList(),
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

    /**
     * Consulta Anki en vivo, actualiza etapas/submazos y lista palabras nuevas de `Coreano` (sin Evita). Si no parece tu
     * colección no guarda nada ([AnkiRefreshResult.otherCollection]), salvo con [acceptOther]: dijiste que sí es.
     */
    suspend fun refresh(existingForms: Set<String>, acceptOther: Boolean = false): AnkiRefreshResult

    /**
     * Manda [word] al mazo [deck] en formato `Maru Korean`. Si a AnkiDroid le falta ese formato y no se pidió [createMissing],
     * no manda nada ([AnkiSendResult.missingTypes]).
     */
    suspend fun sendWord(word: Word, deck: String, exampleSentence: String? = null, createMissing: Boolean = false): AnkiSendResult

    /** Claves ([WorkbookCards.key]) de [words] y [sentences] que ya existen en Anki. [wordDeck]: a dónde irían, que puede no estar en `Coreano`. */
    suspend fun existingKeys(words: List<WordCard>, sentences: List<SentenceCard>, wordDeck: String = ""): Set<String> = emptySet()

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

    /** Las tarjetas «Maru Korean» que Anki tiene ahora de estas palabras ([forms]); vacío si no se puede leer. */
    suspend fun wordNotes(forms: Collection<String>): List<AnkiNote> = emptyList()

    /** Suma a la tarjeta [note], que ya tienes, el significado de [card], con su oración y su sonido (D-24). */
    suspend fun addMeaning(card: WordCard, note: AnkiNote, progress: (String) -> Unit = {}): AnkiSendResult =
        AnkiSendResult(sent = false, message = "Anki no está disponible en este entorno.")

    /**
     * Manda [card] a [deck] aunque ya haya una tarjeta de esa palabra: es otra que solo se escribe igual. Las dos quedan
     * con su oración por delante, para distinguirlas (D-24).
     */
    suspend fun sendApart(card: WordCard, deck: String, progress: (String) -> Unit = {}): AnkiSendResult =
        AnkiSendResult(sent = false, message = "Anki no está disponible en este entorno.")
}

/**
 * Qué falta en Anki de las palabras de [words] que ya tienen tarjeta, por su clave ([WorkbookCards.key]): otro significado, u
 * otra palabra que solo se escribe igual (D-24).
 */
suspend fun AnkiStudyBridge.casesOf(dictionary: KoreanDictionary?, words: List<Pair<WordCard, MeaningHint>>): Map<String, AnkiCase> {
    val notes = wordNotes(words.map { it.first.word })
    if (notes.isEmpty()) return emptyMap()
    return withContext(Dispatchers.Default) {
        buildMap {
            for ((card, hint) in words) {
                runCatching { CardMeanings.caseOf(dictionary, card, hint, notes) }.getOrNull()?.let { put(WorkbookCards.key(card), it) }
            }
        }
    }
}

/** Implementación nula para tests donde no hay Anki instalado ni abierto. */
object NoopAnkiStudyBridge : AnkiStudyBridge {
    override val status: StateFlow<AnkiSnapshot?> = MutableStateFlow(null)
    override val sourceLabel: String = "Anki"
    override fun isInstalled(): Boolean = false
    override suspend fun refresh(existingForms: Set<String>, acceptOther: Boolean) =
        AnkiRefreshResult(available = false, snapshot = null)
    override suspend fun sendWord(word: Word, deck: String, exampleSentence: String?, createMissing: Boolean) =
        AnkiSendResult(sent = false, message = "Anki no está disponible en este entorno.")
}
