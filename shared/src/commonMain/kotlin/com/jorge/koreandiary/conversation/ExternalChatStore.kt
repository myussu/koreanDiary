package com.jorge.koreandiary.conversation

import com.jorge.koreandiary.anki.SentenceEdit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Una sesión de conversación externa (Gemini / ChatGPT / Claude) importada en KoreanDiary.
 * Vive en `files/conversation/external/<id>.json` (carpeta `conversation/`, ya incluida en copias de
 * seguridad y sin migrar el esquema de Room).
 */
data class ExternalChatSession(
    val id: Long,
    val createdAt: Long,
    val rawJson: String,
    val summary: ExternalChatSummary,
    /** Ya contó para Estudio / FSRS: reabrir la sesión no vuelve a calificarla. */
    val fsrsApplied: Boolean = false,
    /** Resumen legible de lo que se registró en Estudio (para mostrar al reabrir). */
    val studySummaryText: String = "",
    /** Claves de tarjetas ya enviadas a Anki (`w:<palabra>` / `s:<oración normalizada>`). */
    val ankiSent: Set<String> = emptySet(),
    /** Ediciones manuales de oraciones antes de enviarlas a Anki (clave original → texto y traducción). */
    val ankiSentenceEdits: Map<String, SentenceEdit> = emptyMap(),
)

/** Almacén de sesiones de chat externo, compartido entre Android y Windows. */
class ExternalChatStore(private val root: File) {
    private val writeMutex = Mutex()
    private val _sessions = MutableStateFlow<List<ExternalChatSession>>(emptyList())
    val sessions: StateFlow<List<ExternalChatSession>> = _sessions.asStateFlow()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        refreshUnlocked()
    }

    suspend fun load(id: Long): ExternalChatSession? = withContext(Dispatchers.IO) {
        loadUnlocked(id)
    }

    suspend fun save(session: ExternalChatSession) = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            writeUnlocked(session)
            refreshUnlocked()
        }
    }

    /**
     * Actualiza atómicamente una sesión leyendo primero la última versión guardada para no pisar
     * cambios concurrentes (p. ej. registrar Estudio mientras se envían tarjetas a Anki).
     */
    suspend fun update(
        id: Long,
        transform: (ExternalChatSession) -> ExternalChatSession,
    ): ExternalChatSession? = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            val current = loadUnlocked(id) ?: _sessions.value.firstOrNull { it.id == id } ?: return@withContext null
            val updated = transform(current)
            writeUnlocked(updated)
            refreshUnlocked()
            updated
        }
    }

    suspend fun delete(id: Long) = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            file(id).delete()
            refreshUnlocked()
        }
    }

    private fun loadUnlocked(id: Long): ExternalChatSession? =
        file(id).takeIf { it.isFile }?.let { runCatching { decode(JSONObject(it.readText())) }.getOrNull() }

    private fun refreshUnlocked() {
        _sessions.value = root.listFiles { f -> f.isFile && f.extension == "json" }
            ?.mapNotNull { runCatching { decode(JSONObject(it.readText())) }.getOrNull() }
            ?.sortedByDescending { it.createdAt }
            ?: emptyList()
    }

    private fun writeUnlocked(session: ExternalChatSession) {
        root.mkdirs()
        val target = file(session.id)
        val tmp = File(root, "${session.id}.json.tmp")
        try {
            tmp.writeText(encode(session).toString())
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                try {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } catch (e: Exception) {
                    throw IOException("No se pudo guardar la conversación externa.", e)
                }
            }
        } finally {
            tmp.delete()
        }
    }

    private fun file(id: Long) = File(root, "$id.json")

    companion object {
        fun encode(s: ExternalChatSession): JSONObject = JSONObject()
            .put("id", s.id)
            .put("createdAt", s.createdAt)
            .put("rawJson", s.rawJson)
            .put("summary", ExternalChatParser.encode(s.summary))
            .put("fsrsApplied", s.fsrsApplied)
            .put("studySummaryText", s.studySummaryText)
            .put("ankiSent", JSONArray(s.ankiSent.sorted()))
            .put(
                "ankiSentenceEdits",
                JSONArray().apply {
                    s.ankiSentenceEdits.forEach { (k, edit) ->
                        put(JSONObject().put("k", k).put("s", edit.sentence).put("tr", edit.translation))
                    }
                },
            )

        fun decode(o: JSONObject): ExternalChatSession {
            val id = o.getLong("id")
            val summaryObj = o.optJSONObject("summary")
            val rawJson = o.optString("rawJson")
            val summary = if (summaryObj != null) {
                ExternalChatParser.decode(summaryObj)
            } else {
                ExternalChatParser.parse(rawJson)
            }
            val sent = o.optJSONArray("ankiSent")?.let { a ->
                (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.toSet()
            }.orEmpty()
            val edits = LinkedHashMap<String, SentenceEdit>()
            o.optJSONArray("ankiSentenceEdits")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val key = if (item.isNull("k")) "" else item.optString("k").trim()
                    val sentence = if (item.isNull("s")) "" else item.optString("s").trim()
                    val translation = if (item.isNull("tr")) "" else item.optString("tr").trim()
                    if (key.isNotEmpty() && sentence.isNotEmpty()) edits[key] = SentenceEdit(sentence, translation)
                }
            }
            return ExternalChatSession(
                id = id,
                createdAt = o.optLong("createdAt", id),
                rawJson = rawJson,
                summary = summary,
                fsrsApplied = o.optBoolean("fsrsApplied", false),
                studySummaryText = o.optString("studySummaryText"),
                ankiSent = sent,
                ankiSentenceEdits = edits,
            )
        }
    }
}
