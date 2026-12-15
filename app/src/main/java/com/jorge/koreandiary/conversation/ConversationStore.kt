package com.jorge.koreandiary.conversation

import android.content.Context
import com.jorge.koreandiary.ai.PromptItem
import com.jorge.koreandiary.listen.ComprehensionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Una sesión de conversación o de escucha guardada: lo que usaste, lo que tocaste para traducir, las
 * pistas y la revisión. Desde 2026-11-15 cuenta para el repaso al revisarla: en una conversación,
 * los objetivos de la sesión (`StudyRepository.applyConversation`); en una escucha, lo que
 * preguntaste en las pausas (`applyListenQuestions`). Una sola vez por sesión ([fsrsApplied]).
 */
data class ConversationRecord(
    val id: Long,
    val startedAt: Long,
    val durationSec: Int = 0,
    val model: String = "",
    val turnMode: String = "",
    val topic: String = "",
    val lines: List<Line> = emptyList(),
    /** Objetivos de repaso que se le pasaron al modelo de voz. */
    val targets: List<PromptItem> = emptyList(),
    /** Objetivos que la IA resaltó (flotaron) durante la sesión, en orden. */
    val highlighted: List<String> = emptyList(),
    /** Lo que preguntaste con "¿Cómo digo?": "idea → frase". */
    val askedHowTo: List<String> = emptyList(),
    /** Palabras que tocaste para traducir: "forma: significado". */
    val lookups: List<String> = emptyList(),
    val hintsUsed: Int = 0,
    /** Cuántas de esas pistas aparecieron solas (pista automática). */
    val autoHints: Int = 0,
    /** Suma de totalTokenCount de cada mensaje de uso (aprox. lo que cuenta para la cuota). */
    val tokensTotal: Long = 0,
    /** Tamaño del contexto en el último turno. */
    val lastPromptTokens: Int = 0,
    val reconnections: Int = 0,
    /** Avisos técnicos de la sesión (p. ej. planes B de configuración), para diagnosticar. */
    val notes: List<String> = emptyList(),
    /** Por qué terminó: tú, el tiempo o un error (con el código de cierre). */
    val endReason: String = "",
    /** Respuesta cruda de la revisión final; se vuelve a leer con ConversationParser. */
    val reviewRaw: String? = null,
    /** Práctica en voz alta de las correcciones: cuántas dijiste bien de cuántas. */
    val drillPassed: Int = 0,
    val drillTotal: Int = 0,
    /** [RecordMode.CONVERSATION] o [RecordMode.LISTEN]. */
    val mode: String = RecordMode.CONVERSATION,
    /** Modo Escuchar: el guion (JSON de ListenScriptParser.encode). */
    val scriptRaw: String? = null,
    /** Modo Escuchar: tus respuestas a las preguntas de comprensión, según la IA. */
    val comprehension: List<ComprehensionResult> = emptyList(),
    /** Modo Escuchar: veces que escuchaste cada objetivo en la narración (repeticiones incluidas). */
    val heard: Map<String, Int> = emptyMap(),
    val segmentsHeard: Int = 0,
    val repeats: Int = 0,
    val pauses: Int = 0,
    /** Voz del narrador: "gemini", "sistema" o "gemini+sistema". */
    val narrator: String = "",
    /** Objetivos (refs) que salieron en una ayuda: una pista, «¿Cómo digo?» o abrirlos para verlos. */
    val helped: List<String> = emptyList(),
    /** Ya contó para el repaso: revisarla otra vez no califica de nuevo. */
    val fsrsApplied: Boolean = false,
) {
    val userLines get() = lines.count { it.speaker == Speaker.USER }
    val isListen get() = mode == RecordMode.LISTEN
}

object RecordMode {
    const val CONVERSATION = "conversacion"
    const val LISTEN = "escuchar"
    const val EXTERNAL = "externo"
}

data class ConversationStats(val secondsToday: Int, val secondsTotal: Int, val sessions: Int, val days: Int)

object ConversationMath {
    /** Segundos hablados por día local. */
    fun secondsPerDay(records: List<ConversationRecord>, zone: ZoneId = ZoneId.systemDefault()): Map<LocalDate, Int> =
        records.groupBy { Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() }
            .mapValues { (_, list) -> list.sumOf { it.durationSec } }

    fun stats(records: List<ConversationRecord>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): ConversationStats {
        val perDay = secondsPerDay(records, zone)
        return ConversationStats(
            secondsToday = perDay[today] ?: 0,
            secondsTotal = perDay.values.sum(),
            sessions = records.size,
            days = perDay.size,
        )
    }

    /**
     * Marca aproximada en vivo: ¿apareció la raíz de la palabra en lo que dijiste? (먹다 → 먹).
     * Raíces de una sola sílaba (가다 → 가) darían falsos positivos, así que no se marcan.
     * La revisión final es la que dice de verdad qué usaste.
     */
    fun wordSeen(label: String, userText: String): Boolean {
        val form = label.trim()
        val stem = when {
            // 등산하다 → 등산: "하" se contrae al conjugar (했어요, 해요).
            form.length > 2 && form.endsWith("하다") -> form.dropLast(2)
            form.length > 1 && form.endsWith("다") -> form.dropLast(1)
            else -> form
        }
        return stem.length >= 2 && userText.contains(stem)
    }

    /** "12 min" o "45 s". */
    fun format(seconds: Int): String = if (seconds >= 60) "${(seconds + 30) / 60} min" else "$seconds s"
}

/** Sesiones en archivos (filesDir/conversation/<id>.json), como el workbook: sin migrar la base. */
class ConversationStore(context: Context) {
    private val root = File(context.filesDir, "conversation")
    private val writeMutex = kotlinx.coroutines.sync.Mutex()

    private val _sessions = MutableStateFlow<List<ConversationRecord>>(emptyList())
    val sessions: StateFlow<List<ConversationRecord>> = _sessions.asStateFlow()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        _sessions.value = root.listFiles { f -> f.extension == "json" }
            ?.mapNotNull { runCatching { decode(JSONObject(it.readText())) }.getOrNull() }
            ?.sortedByDescending { it.startedAt } ?: emptyList()
    }

    suspend fun load(id: Long): ConversationRecord? = withContext(Dispatchers.IO) {
        file(id).takeIf { it.exists() }?.let { runCatching { decode(JSONObject(it.readText())) }.getOrNull() }
    }

    suspend fun save(record: ConversationRecord) = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            root.mkdirs()
            val target = file(record.id)
            val tmp = File(root, "${record.id}.json.tmp")
            try {
                tmp.writeText(encode(record).toString())
                if (!tmp.renameTo(target)) {
                    target.delete()
                    if (!tmp.renameTo(target)) throw java.io.IOException("No se pudo guardar la conversación.")
                }
            } finally {
                tmp.delete()
            }
            refresh()
        }
    }

    suspend fun delete(id: Long) = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            file(id).delete()
            refresh()
        }
    }

    private fun file(id: Long) = File(root, "$id.json")

    companion object {
        fun encode(r: ConversationRecord): JSONObject = JSONObject()
            .put("id", r.id)
            .put("startedAt", r.startedAt)
            .put("durationSec", r.durationSec)
            .put("model", r.model)
            .put("turnMode", r.turnMode)
            .put("topic", r.topic)
            .put("lines", JSONArray().apply {
                r.lines.forEach { put(JSONObject().put("s", if (it.speaker == Speaker.USER) "yo" else "ia").put("t", it.text)) }
            })
            .put("targets", JSONArray().apply {
                r.targets.forEach { put(JSONObject().put("ref", it.ref).put("label", it.label).put("kind", it.kind)) }
            })
            .put("lookups", JSONArray(r.lookups))
            .put("askedHowTo", JSONArray(r.askedHowTo))
            .put("highlighted", JSONArray(r.highlighted))
            .put("notes", JSONArray(r.notes))
            .put("hintsUsed", r.hintsUsed)
            .put("autoHints", r.autoHints)
            .put("drillPassed", r.drillPassed)
            .put("drillTotal", r.drillTotal)
            .put("tokensTotal", r.tokensTotal)
            .put("lastPromptTokens", r.lastPromptTokens)
            .put("reconnections", r.reconnections)
            .put("endReason", r.endReason)
            .put("reviewRaw", r.reviewRaw ?: "")
            .put("mode", r.mode)
            .put("scriptRaw", r.scriptRaw ?: "")
            .put("comprehension", JSONArray().apply {
                r.comprehension.forEach { put(JSONObject().put("i", it.index).put("ok", it.correct).put("nota", it.note)) }
            })
            .put("heard", JSONObject().apply { r.heard.forEach { (k, v) -> put(k, v) } })
            .put("segmentsHeard", r.segmentsHeard)
            .put("repeats", r.repeats)
            .put("pauses", r.pauses)
            .put("narrator", r.narrator)
            .put("helped", JSONArray(r.helped))
            .put("fsrsApplied", r.fsrsApplied)

        fun decode(o: JSONObject): ConversationRecord {
            val lines = o.optJSONArray("lines")
            val targets = o.optJSONArray("targets")
            val lookups = o.optJSONArray("lookups")
            val asked = o.optJSONArray("askedHowTo")
            val highlighted = o.optJSONArray("highlighted")
            val notes = o.optJSONArray("notes")
            val comprehension = o.optJSONArray("comprehension")
            val heard = o.optJSONObject("heard")
            val helped = o.optJSONArray("helped")
            return ConversationRecord(
                id = o.getLong("id"),
                startedAt = o.optLong("startedAt", o.getLong("id")),
                durationSec = o.optInt("durationSec"),
                model = o.optString("model"),
                turnMode = o.optString("turnMode"),
                topic = o.optString("topic"),
                lines = (0 until (lines?.length() ?: 0)).mapNotNull { i ->
                    lines!!.optJSONObject(i)?.let { Line(if (it.optString("s") == "yo") Speaker.USER else Speaker.AI, it.optString("t")) }
                },
                targets = (0 until (targets?.length() ?: 0)).mapNotNull { i ->
                    targets!!.optJSONObject(i)?.let { PromptItem(it.optString("ref"), it.optString("label"), it.optString("kind")) }
                },
                lookups = (0 until (lookups?.length() ?: 0)).map { lookups!!.optString(it) },
                askedHowTo = (0 until (asked?.length() ?: 0)).map { asked!!.optString(it) },
                highlighted = (0 until (highlighted?.length() ?: 0)).map { highlighted!!.optString(it) },
                notes = (0 until (notes?.length() ?: 0)).map { notes!!.optString(it) },
                hintsUsed = o.optInt("hintsUsed"),
                autoHints = o.optInt("autoHints"),
                drillPassed = o.optInt("drillPassed"),
                drillTotal = o.optInt("drillTotal"),
                tokensTotal = o.optLong("tokensTotal"),
                lastPromptTokens = o.optInt("lastPromptTokens"),
                reconnections = o.optInt("reconnections"),
                endReason = o.optString("endReason"),
                reviewRaw = o.optString("reviewRaw").ifBlank { null },
                mode = o.optString("mode").ifBlank { RecordMode.CONVERSATION },
                scriptRaw = o.optString("scriptRaw").ifBlank { null },
                comprehension = (0 until (comprehension?.length() ?: 0)).mapNotNull { i ->
                    comprehension!!.optJSONObject(i)?.let { ComprehensionResult(it.optInt("i"), it.optBoolean("ok"), it.optString("nota")) }
                },
                heard = heard?.keys()?.asSequence()?.associateWith { heard.optInt(it) }.orEmpty(),
                segmentsHeard = o.optInt("segmentsHeard"),
                repeats = o.optInt("repeats"),
                pauses = o.optInt("pauses"),
                narrator = o.optString("narrator"),
                helped = (0 until (helped?.length() ?: 0)).map { helped!!.optString(it) },
                fsrsApplied = o.optBoolean("fsrsApplied"),
            )
        }
    }
}
