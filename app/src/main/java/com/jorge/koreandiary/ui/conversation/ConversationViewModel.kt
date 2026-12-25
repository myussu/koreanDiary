package com.jorge.koreandiary.ui.conversation

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.jorge.koreandiary.dictionary.WordLookupResult
import com.jorge.koreandiary.dictionary.SentenceBreakdown
import com.jorge.koreandiary.dictionary.DictionaryLookup
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.ai.CorrectionRequest
import com.jorge.koreandiary.ai.HowToSayParser
import com.jorge.koreandiary.ai.HowToSayResponse
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.PromptItem
import com.jorge.koreandiary.ai.ProviderException
import com.jorge.koreandiary.conversation.ConversationMath
import com.jorge.koreandiary.conversation.ConversationParser
import com.jorge.koreandiary.conversation.ConversationPrompts
import com.jorge.koreandiary.conversation.ConversationRecord
import com.jorge.koreandiary.conversation.Drill
import com.jorge.koreandiary.conversation.DrillResult
import com.jorge.koreandiary.conversation.ConversationReview
import com.jorge.koreandiary.conversation.Hint
import com.jorge.koreandiary.conversation.ItemExplanation
import com.jorge.koreandiary.conversation.Line
import com.jorge.koreandiary.conversation.RecordMode
import com.jorge.koreandiary.conversation.SentenceGloss
import com.jorge.koreandiary.conversation.Speaker
import com.jorge.koreandiary.conversation.TargetHelp
import com.jorge.koreandiary.conversation.WordGloss
import com.jorge.koreandiary.data.ItemRef
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.settings.AiTask
import com.jorge.koreandiary.settings.ProviderId
import com.jorge.koreandiary.settings.SecretStore
import com.jorge.koreandiary.ui.DrillState
import com.jorge.koreandiary.ui.currentAnkiStages
import com.jorge.koreandiary.ui.endOfLocalDay
import com.jorge.koreandiary.voice.KoreanSpeech
import com.jorge.koreandiary.voice.LiveConfig
import com.jorge.koreandiary.voice.LiveEvent
import com.jorge.koreandiary.voice.LiveProtocol
import com.jorge.koreandiary.voice.LiveSession
import com.jorge.koreandiary.voice.Microphone
import com.jorge.koreandiary.voice.SessionSignal
import com.jorge.koreandiary.voice.Speaker as AudioOut
import com.jorge.koreandiary.voice.TurnMode
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate

sealed interface ConvStage {
    data object Setup : ConvStage
    data object Live : ConvStage
    data object Review : ConvStage
}

object Topic {
    const val FREE = "libre"
    const val DIARY = "diario"
    const val OTHER = "otro"
}

/** Una línea en pantalla. [open] = todavía llega texto de la transcripción. */
data class UiLine(val id: Int, val speaker: Speaker, val text: String, val open: Boolean)

/** Panel del coach, encima de los botones. */
sealed interface CoachPanel {
    data object None : CoachPanel
    data class Loading(val what: String) : CoachPanel
    /** [level]: 1 = palabra o patrón, 2 = media oración, 3 = oración completa. */
    data class HintShown(val hint: Hint, val level: Int, val auto: Boolean = false) : CoachPanel
    /** Lo que dijo la IA de una palabra que el diccionario no tiene. */
    data class WordShown(val gloss: WordGloss) : CoachPanel
    /** Lo que dice el 한국어기초사전 de una palabra tocada (sin IA); [sentence], la oración donde estaba. */
    data class DictShown(val result: WordLookupResult, val sentence: String? = null) : CoachPanel
    /** «Desglosar la oración»: cómo suena y cada palabra por partes, sin IA. */
    data class BreakdownShown(val result: SentenceBreakdown.Result) : CoachPanel
    data class SentenceShown(val gloss: SentenceGloss) : CoachPanel
    /** Un objetivo de repaso: lo que dice tu lista y, si la pides, la explicación de la IA. */
    data class TargetShown(val item: PromptItem, val detail: String?, val explanation: ItemExplanation? = null) : CoachPanel
    /** "¿Cómo digo?": escribes o dictas en español lo que quieres decir. */
    data class HowToInput(val text: String = "", val listening: Boolean = false, val error: String? = null) : CoachPanel
    /** La ayuda por partes, como en el diario: [shown] 1 = palabras, 2 = cómo unirlas, 3 = la frase. */
    data class HowToShown(val idea: String, val answer: HowToSayResponse, val shown: Int = 1) : CoachPanel
    /** [retry]: falló la IA de las explicaciones; se puede reintentar o probar con otro modelo. */
    data class Error(val message: String, val retry: (() -> Unit)? = null) : CoachPanel
}

data class ConvUiState(
    val stage: ConvStage = ConvStage.Setup,
    /** Conversar o Escuchar ([RecordMode]). */
    val mode: String = RecordMode.CONVERSATION,
    // Escuchar: tema en una frase (escrito o dictado), búsqueda en Google y duración.
    val listenTopic: String = "",
    val listenSearch: Boolean = false,
    val listenMinutes: Int = 10,
    val dictatingTopic: Boolean = false,
    // Preparación
    val loadingTargets: Boolean = true,
    val targets: List<PromptItem> = emptyList(),
    val excluded: Set<String> = emptySet(),
    /** Significado y uso de cada objetivo según tu lista o el catálogo, por código ("w12"). */
    val details: Map<String, String> = emptyMap(),
    val diaryToday: String? = null,
    val topic: String = Topic.FREE,
    val customTopic: String = "",
    val minutes: Int = 10,
    val secondsToday: Int = 0,
    val hasVoiceKey: Boolean = false,
    val hasCoach: Boolean = false,
    // En vivo
    val status: String = "",
    val connected: Boolean = false,
    val lines: List<UiLine> = emptyList(),
    val talking: Boolean = false,
    val muted: Boolean = false,
    val aiSpeaking: Boolean = false,
    val elapsedSec: Int = 0,
    val totalSec: Int = 0,
    val panel: CoachPanel = CoachPanel.None,
    val tokensTotal: Long = 0,
    val contextTokens: Int = 0,
    val turnMode: String = TurnMode.PUSH_TO_TALK,
    /** Objetivo que la IA acaba de pedir con su pregunta: flota en pantalla hasta que respondas. */
    val floating: String? = null,
    // Revisión
    val record: ConversationRecord? = null,
    val edits: Map<Int, String> = emptyMap(),
    val reviewing: Boolean = false,
    val review: ConversationReview? = null,
    val reviewError: String? = null,
    val drill: DrillState? = null,
    val message: String? = null,
) {
    val activeTargets get() = targets.filter { it.ref !in excluded }
}

class ConversationViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(ConvUiState())
    val state: StateFlow<ConvUiState> = _state.asStateFlow()

    private var session: LiveSession? = null
    private var mic: Microphone? = null
    /** La sesión ya abrió su micrófono: al volver del segundo plano hay que abrirlo otra vez. */
    private var micWanted = false
    /** Espera en segundo plano: si no vuelves, termina la sesión. */
    private var backgroundJob: Job? = null
    /** Cuándo saliste de la app con la sesión en curso; 0 si estás en ella. */
    private var backgroundSinceMs = 0L
    /** Sesiones con una revisión de la IA en curso: evita duplicar cuota o FSRS si cambias entre sesiones. */
    private val reviewingIds = mutableSetOf<Long>()
    private var dictateGen = 0
    private var speaker: AudioOut? = null
    private var ticker: Job? = null
    private var record: ConversationRecord? = null
    private var startedAtMs = 0L
    private var nextLineId = 0
    private var wrapUpSent = false
    private var ending = false
    private var lookups = mutableListOf<String>()
    private var askedHowTo = mutableListOf<String>()
    /** Objetivos que salieron en una ayuda en esta sesión (usarlos después cuenta como «difícil»). */
    private var helped = mutableSetOf<String>()
    private var hintsUsed = 0
    private var autoHints = 0
    /** Pista automática: desde cuándo la IA terminó y tú no respondes, y para qué línea ya se pidió. */
    private var quietSince = 0L
    private var autoHintLineId = -1
    private val speech by lazy { KoreanSpeech(c.app) }
    private var reconnections = 0
    private var highlighted = mutableListOf<String>()
    /** Id de la primera línea creada después de que el objetivo empezó a flotar. */
    private var floatingSince = Int.MAX_VALUE
    /**
     * Línea tuya del intercambio actual. La transcripción de lo que dices a veces llega tarde,
     * cuando la IA ya empezó a responder: así se suma a tu línea y no aparece después de la IA.
     */
    private var userLineId = -1
    private var notes = mutableListOf<String>()
    private var coachJob: Job? = null
    /** Guardado pendiente: la pantalla de inicio lo espera para contar bien los minutos de hoy. */
    private var saveJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null

    init {
        val s = c.settings.state.value
        _state.update {
            it.copy(minutes = s.voiceSessionMinutes, turnMode = s.voiceTurnMode, listenSearch = s.listenSearch, listenMinutes = s.listenMinutes)
        }
    }

    /**
     * Cada vez que entras a la pantalla. El ViewModel vive mientras la app esté abierta, así que sin
     * esto verías los objetivos y los minutos de hoy de la última vez.
     */
    fun onEnter() {
        if (_state.value.stage == ConvStage.Setup) loadSetup()
    }

    // ---------- Preparación ----------

    fun loadSetup() {
        viewModelScope.launch {
            val s = c.settings.state.value
            _state.update {
                it.copy(
                    hasVoiceKey = c.isConfigured(ProviderId.GEMINI),
                    hasCoach = c.coachProvider() != null,
                    turnMode = s.voiceTurnMode,
                )
            }
            saveJob?.join()
            c.conversations.refresh()
            val today = LocalDate.now()
            val todaySec = ConversationMath.stats(c.conversations.sessions.value, today).secondsToday
            val diary = c.diary.pageSummaries.first()
                .filter { it.date == today.toString() }
                .mapNotNull { it.preview?.takeIf { p -> p.isNotBlank() } }
                .joinToString("\n")
                .ifBlank { null }
            // Los objetivos salen de FSRS igual que en el diario, más hasta 2 con prioridad (la lección
            // reciente del workbook o lo que fallaste hace poco); la IA los usa solo si encajan con el tema.
            val targets = runCatching {
                val now = System.currentTimeMillis()
                val sug = c.suggestions.suggest(
                    now, s.grammarLevelList, s.standardLevel,
                    wordCount = 4, grammarCount = 2, newWordsPerPage = 1, gapWordCount = 0, gapGrammarCount = 1,
                    ankiStages = currentAnkiStages(c),
                    dueCutoff = endOfLocalDay(now),
                )
                val fsrs = sug.words.map { ItemRef(ItemType.WORD, it.id) } +
                    sug.grammar.map { ItemRef(ItemType.GRAMMAR, it.id) } +
                    sug.gapGrammar.map { ItemRef(ItemType.STD_GRAMMAR, it.id.toLong()) }
                val lessons = c.driveSync.lessonGrammar(c.workbook.recentLessonGrammar(now))
                val priority = c.study.priorityItems(now, lessons).filterNot { it in fsrs }.take(2)
                val refs = priority + fsrs
                c.study.promptItems(refs) to c.study.details(refs)
            }.getOrDefault(emptyList<PromptItem>() to emptyMap())
            _state.update {
                it.copy(
                    loadingTargets = false, targets = targets.first, details = targets.second,
                    diaryToday = diary, secondsToday = todaySec,
                    topic = if (diary != null && it.topic == Topic.FREE) Topic.DIARY else it.topic,
                )
            }
        }
    }

    fun setTopic(topic: String) = _state.update { it.copy(topic = topic) }
    fun setCustomTopic(text: String) = _state.update { it.copy(customTopic = text) }
    fun setMinutes(m: Int) = _state.update { it.copy(minutes = m) }
    fun toggleTarget(ref: String) = _state.update {
        it.copy(excluded = if (ref in it.excluded) it.excluded - ref else it.excluded + ref)
    }
    fun dismissMessage() = _state.update { it.copy(message = null) }
    fun showMessage(text: String) = _state.update { it.copy(message = text) }

    // ---------- Escuchar ----------

    fun setMode(mode: String) = _state.update { it.copy(mode = mode, message = null) }
    fun setListenTopic(text: String) = _state.update { it.copy(listenTopic = text) }

    fun setListenSearch(on: Boolean) {
        _state.update { it.copy(listenSearch = on) }
        c.settings.update { it.copy(listenSearch = on) }
    }

    fun setListenMinutes(m: Int) {
        _state.update { it.copy(listenMinutes = m) }
        c.settings.update { it.copy(listenMinutes = m) }
    }

    /** Dictar el tema en español. */
    fun dictateTopic() {
        if (_state.value.dictatingTopic) {
            speech.stopListening()
            return
        }
        if (!speech.recognitionAvailable()) {
            _state.update { it.copy(message = "Tu celular no tiene reconocimiento de voz: escríbelo.") }
            return
        }
        _state.update { it.copy(dictatingTopic = true, message = null) }
        speech.listen(
            onPartial = { text -> setListenTopic(text) },
            onResult = { results -> _state.update { it.copy(listenTopic = results.first(), dictatingTopic = false) } },
            onError = { message -> _state.update { it.copy(dictatingTopic = false, message = message) } },
            language = "es-PE",
        )
    }

    /** Empieza la escucha (permiso de micrófono ya concedido: lo usa para tus preguntas). */
    fun startListening() {
        val st = _state.value
        if (st.stage == ConvStage.Live) return
        if (st.dictatingTopic) speech.cancelListening()
        val topic = st.listenTopic.trim()
        val error = c.listen.start(topic, topic.ifBlank { "Tema libre" }, st.listenMinutes, st.listenSearch, st.activeTargets)
        if (error != null) {
            _state.update { it.copy(message = error, dictatingTopic = false) }
            return
        }
        _state.update { it.copy(message = null, dictatingTopic = false, panel = CoachPanel.None) }
        if (topic.isNotEmpty()) {
            c.settings.update { s ->
                val recent = (listOf(topic) + s.recentTopics.filterNot { it.equals(topic, ignoreCase = true) }).take(6)
                s.copy(listenRecentTopics = recent.joinToString("\n"))
            }
        }
    }

    /** Empieza la sesión. Llamar con el permiso de micrófono ya concedido. */
    fun start() {
        if (_state.value.stage == ConvStage.Live) return
        if (c.listen.state.value.phase.active) {
            _state.update { it.copy(message = "Hay una sesión de escucha en curso: termínala primero.") }
            return
        }
        val s = c.settings.state.value
        val st = _state.value
        val key = c.secrets.get(SecretStore.GEMINI_KEY)
        if (key == null) {
            _state.update { it.copy(message = "Falta tu clave de Gemini: pégala en Ajustes › IA (es la misma del diario).") }
            return
        }
        val remaining = s.voiceDailyMinutes * 60 - st.secondsToday
        if (remaining < 60) {
            _state.update { it.copy(message = "Llegaste a tu límite de ${s.voiceDailyMinutes} min por hoy. Puedes subirlo en Ajustes › Hablar y escuchar.") }
            return
        }
        val total = minOf(st.minutes * 60, remaining)
        val topic = when (st.topic) {
            Topic.DIARY -> "what he wrote in his diary today"
            Topic.OTHER -> st.customTopic.trim().ifBlank { "" }
            else -> ""
        }
        val diary = if (st.topic == Topic.DIARY) st.diaryToday else null
        val targets = st.activeTargets
        val system = ConversationPrompts.voiceSystem(s.profile, s.level, s.standardLevel, topic, diary, targets, total / 60, s.voiceCorrection)
        val vocabulary = ConversationPrompts.vocabulary(targets, st.diaryToday)

        val now = System.currentTimeMillis()
        record = ConversationRecord(
            id = now, startedAt = now, model = s.voiceModel, turnMode = s.voiceTurnMode,
            topic = when (st.topic) { Topic.DIARY -> "Diario de hoy"; Topic.OTHER -> st.customTopic.trim(); else -> "Libre" },
            targets = targets,
        )
        startedAtMs = now
        backgroundSinceMs = 0L
        nextLineId = 0
        wrapUpSent = false
        ending = false
        lookups = mutableListOf()
        askedHowTo = mutableListOf()
        helped = mutableSetOf()
        hintsUsed = 0
        autoHints = 0
        quietSince = 0L
        autoHintLineId = -1
        reconnections = 0
        highlighted = mutableListOf()
        floatingSince = Int.MAX_VALUE
        userLineId = -1
        notes = mutableListOf()

        speaker = try {
            AudioOut(viewModelScope)
        } catch (e: Exception) {
            _state.update { it.copy(message = "No se pudo abrir el audio del celular: ${e.message}") }
            return
        }
        val live = LiveSession(key, viewModelScope, webSocketFactory = c.liveHttpClient) { handle, fallback ->
            LiveConfig(
                model = s.voiceModel, voice = s.voiceName, systemInstruction = system,
                turnMode = s.voiceTurnMode, silenceMs = s.voiceSilenceMs,
                vocabulary = vocabulary, resumeHandle = handle, fallback = fallback,
                highlightTool = targets.isNotEmpty(),
            )
        }
        session = live
        _state.update {
            it.copy(
                stage = ConvStage.Live, status = "Conectando…", connected = false, lines = emptyList(),
                talking = false, muted = false, aiSpeaking = false, elapsedSec = 0, totalSec = total,
                panel = CoachPanel.None, tokensTotal = 0, contextTokens = 0, turnMode = s.voiceTurnMode, floating = null,
                review = null, reviewError = null, record = null, message = null,
            )
        }
        viewModelScope.launch { live.events.collect { onSignal(it) } }
        requestAudioFocus()
        live.start()
        startTicker()
    }

    // ---------- En vivo ----------

    private fun onSignal(signal: SessionSignal) {
        when (signal) {
            is SessionSignal.Connected -> {
                _state.update { it.copy(status = "En vivo", connected = true) }
                if (!signal.resumed) {
                    startMic()
                    // Sin esto el modelo espera a que hables primero.
                    session?.send(LiveProtocol.context("[APP] Empieza la conversación.", respond = true))
                } else {
                    reconnections++
                    // La reconexión cerró tu turno a medias: se vuelve a abrir.
                    if (_state.value.talking) session?.send(LiveProtocol.activityStart())
                }
            }
            SessionSignal.Reconnecting -> _state.update { it.copy(status = "Reconectando…", connected = false) }
            is SessionSignal.Fallback -> {
                val what = if (signal.level == 1) "sin idiomas ni vocabulario en la transcripción" else "sin la función de objetivos que flotan"
                notes += "Gemini rechazó la configuración; se reintentó $what. Motivo: ${signal.reason}"
            }
            is SessionSignal.Closed -> if (!ending) end(if (signal.error) "Se cortó: ${signal.reason}" else signal.reason)
            is SessionSignal.Event -> onEvent(signal.event)
        }
    }

    private fun onEvent(e: LiveEvent) {
        when (e) {
            // Mientras hablas (pulsar para hablar) se descarta lo que quedaba en camino de la respuesta anterior.
            is LiveEvent.Audio -> if (!_state.value.talking) speaker?.play(e.pcm)
            is LiveEvent.InputText -> appendUser(e.text)
            is LiveEvent.OutputText -> if (!_state.value.talking) appendAi(e.text)
            LiveEvent.Interrupted -> {
                speaker?.flush()
                userLineId = -1
                closeLines()
            }
            LiveEvent.TurnComplete -> {
                userLineId = -1
                closeLines(Speaker.AI)
                // El objetivo deja de flotar cuando respondiste y la IA terminó de contestarte.
                val st = _state.value
                if (st.floating != null && st.lines.any { it.speaker == Speaker.USER && it.id >= floatingSince && it.text.isNotBlank() }) {
                    _state.update { it.copy(floating = null) }
                    floatingSince = Int.MAX_VALUE
                }
            }
            is LiveEvent.ToolCall -> {
                session?.send(LiveProtocol.toolResponse(e.id, e.name))
                val ref = e.args["ref"]?.trim()
                if (e.name == LiveProtocol.TOOL_HIGHLIGHT && ref != null && _state.value.targets.any { it.ref == ref }) {
                    highlighted += ref
                    floatingSince = nextLineId
                    _state.update { it.copy(floating = ref) }
                }
            }
            is LiveEvent.Usage -> _state.update {
                it.copy(tokensTotal = it.tokensTotal + e.total, contextTokens = maxOf(e.prompt, 0))
            }
            else -> Unit
        }
    }

    /** Lo que dices llega en trozos: se suma a tu línea del intercambio actual, aunque la IA ya responda. */
    private fun appendUser(text: String) = _state.update { st ->
        val last = st.lines.lastOrNull()
        val target = when {
            last != null && last.speaker == Speaker.USER && last.open -> last.id
            userLineId >= 0 && st.lines.any { it.id == userLineId } -> userLineId
            else -> -1
        }
        if (target >= 0) {
            st.copy(lines = st.lines.map { if (it.id == target) it.copy(text = it.text + text) else it })
        } else {
            val id = nextLineId++
            userLineId = id
            st.copy(lines = st.lines.map { if (it.open) it.copy(open = false) else it } + UiLine(id, Speaker.USER, text.trimStart(), open = true))
        }
    }

    private fun appendAi(text: String) = _state.update { st ->
        val last = st.lines.lastOrNull()
        if (last != null && last.speaker == Speaker.AI && last.open) {
            st.copy(lines = st.lines.dropLast(1) + last.copy(text = last.text + text))
        } else {
            st.copy(lines = st.lines.map { if (it.open) it.copy(open = false) else it } + UiLine(nextLineId++, Speaker.AI, text.trimStart(), open = true))
        }
    }

    private fun closeLines(only: Speaker? = null) = _state.update { st ->
        st.copy(lines = st.lines.map { if (it.open && (only == null || it.speaker == only)) it.copy(open = false) else it })
    }

    private fun startMic() {
        if (mic != null) return
        micWanted = true
        var created: Microphone? = null
        val m = Microphone(
            onLost = {
                // El sistema cortó el micrófono: sin él no hay conversación; se termina y se guarda.
                // Solo actúa si sigue siendo este mismo micrófono (no uno soltado al dictar o salir a segundo plano).
                viewModelScope.launch {
                    if (_state.value.stage == ConvStage.Live && created != null && mic === created) {
                        _state.update { it.copy(message = "El micrófono dejó de responder.") }
                        end("Se perdió el micrófono.")
                    }
                }
            },
        ) { buffer, n ->
            val st = _state.value
            val send = if (st.turnMode == TurnMode.PUSH_TO_TALK) st.talking else !st.muted
            if (send && st.connected) session?.send(LiveProtocol.audio(buffer, n))
        }
        created = m
        try {
            m.start(viewModelScope)
            mic = m
        } catch (e: Exception) {
            _state.update { it.copy(message = e.message ?: "No se pudo abrir el micrófono.") }
            end("Sin micrófono.")
        }
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (isActive) {
                delay(250)
                val st = _state.value
                if (st.stage != ConvStage.Live) break
                val elapsed = ((System.currentTimeMillis() - startedAtMs) / 1000).toInt()
                val speaking = (speaker?.pendingMs() ?: 0) > 0
                _state.update { it.copy(elapsedSec = elapsed, aiSpeaking = speaking) }
                checkAutoHint(st, speaking)
                if (!wrapUpSent && elapsed >= st.totalSec - 60) {
                    wrapUpSent = session?.send(LiveProtocol.context(ConversationPrompts.WRAP_UP, respond = false)) == true
                }
                // Al cumplirse el tiempo se espera a que la IA termine de despedirse (máximo un minuto extra).
                if (elapsed >= st.totalSec && (!speaking && !st.talking || elapsed >= st.totalSec + 60)) {
                    end("Se cumplió el tiempo.")
                    break
                }
            }
        }
    }

    /**
     * Pista automática: la IA terminó de hablar, no hay nada tuyo después y pasaron N segundos.
     * Una sola vez por cada intervención de la IA, y nunca si se acabó la cuota del coach.
     */
    private fun checkAutoHint(st: ConvUiState, speaking: Boolean) {
        val s = c.settings.state.value
        val last = st.lines.lastOrNull()
        val waiting = s.voiceAutoHint && st.connected && !speaking && !st.talking && st.panel == CoachPanel.None &&
            st.elapsedSec < st.totalSec - 60 &&
            last != null && last.speaker == Speaker.AI && !last.open && last.id != autoHintLineId
        if (!waiting) {
            quietSince = 0L
            return
        }
        val now = System.currentTimeMillis()
        if (quietSince == 0L) quietSince = now
        if (now - quietSince < s.voiceAutoHintSec * 1000L) return
        autoHintLineId = last!!.id
        quietSince = 0L
        val (providerId, _) = c.coachProvider() ?: return
        if (c.settings.usageToday(providerId) >= s.dailyLimit(providerId)) return
        hint(auto = true)
    }

    /** Pulsar para hablar: abre tu turno. Si la IA estaba hablando, la corta. */
    fun startTalking() {
        val st = _state.value
        if (!st.connected || st.talking) return
        if (session?.send(LiveProtocol.activityStart()) != true) return
        speaker?.flush()
        // Línea tuya vacía desde ya: tu transcripción la llena aunque llegue cuando la IA ya contesta.
        _state.update { cur ->
            val id = nextLineId++
            userLineId = id
            cur.copy(
                talking = true,
                lines = cur.lines.map { if (it.open) it.copy(open = false) else it } + UiLine(id, Speaker.USER, "", open = true),
            )
        }
    }

    fun stopTalking() {
        if (!_state.value.talking) return
        session?.send(LiveProtocol.activityEnd())
        _state.update { it.copy(talking = false) }
    }

    fun toggleMute() {
        val muted = !_state.value.muted
        _state.update { it.copy(muted = muted) }
        if (muted) session?.send(LiveProtocol.audioStreamEnd())
    }

    /**
     * La app pasó a segundo plano (otra app o la pantalla apagada): sin servicio en primer plano no se
     * puede seguir grabando. Se suelta el micrófono, que antes seguía grabando aunque no se enviara
     * nada, y si no vuelves pronto la sesión termina y se guarda: antes quedaba conectada, con la
     * pantalla apagada, hasta agotar su tiempo.
     */
    fun onBackground() {
        val st = _state.value
        if (st.stage != ConvStage.Live) return
        if (st.talking) stopTalking()
        if (st.turnMode == TurnMode.AUTO && !st.muted) toggleMute()
        mic?.stop()
        mic = null
        if (backgroundSinceMs == 0L) backgroundSinceMs = System.currentTimeMillis()
        // Una copia de lo que va: antes la sesión solo existía en memoria hasta terminar, y si Android
        // cerraba la app en segundo plano se perdía entera. Al terminar de verdad se reemplaza.
        snapshot("La app se cerró mientras estaba en segundo plano.")?.let { saveInOrder(it) }
        backgroundJob?.cancel()
        backgroundJob = viewModelScope.launch {
            delay(BACKGROUND_GRACE_MS)
            backgroundJob = null
            end("Saliste de la app.")
        }
    }

    /** Volviste a tiempo: la sesión sigue. En automático queda en silencio hasta que quites el silencio. */
    fun onForeground() {
        val leftAt = backgroundSinceMs
        // El celular estuvo dormido y el minuto de gracia no llegó a correr: la sesión termina ahora,
        // con la duración de cuando saliste.
        if (leftAt > 0L && _state.value.stage == ConvStage.Live && System.currentTimeMillis() - leftAt > BACKGROUND_GRACE_MS) {
            end("Saliste de la app.")
            backgroundSinceMs = 0L
            return
        }
        backgroundSinceMs = 0L
        backgroundJob?.cancel()
        backgroundJob = null
        if (_state.value.stage == ConvStage.Live && micWanted) startMic()
    }

    fun slower() {
        if (_state.value.talking) return
        session?.send(LiveProtocol.context(ConversationPrompts.SLOWER, respond = true))
    }

    // ---------- Coach: pistas y traducciones (texto, no corta la conversación) ----------

    fun hint() = hint(auto = false)

    private fun hint(auto: Boolean) {
        val st = _state.value
        val current = st.panel
        if (!auto && current is CoachPanel.HintShown && current.level < 3) {
            _state.update { it.copy(panel = current.copy(level = current.level + 1)) }
            return
        }
        // «¿Cómo digo?»: la siguiente parte (palabras → cómo unirlas → la frase).
        if (!auto && current is CoachPanel.HowToShown) {
            if (current.shown < 3) _state.update { it.copy(panel = current.copy(shown = current.shown + 1)) }
            return
        }
        val s = c.settings.state.value
        val recent = st.lines.filter { it.text.isNotBlank() }.map { Line(it.speaker, it.text) }
        if (recent.none { it.speaker == Speaker.AI }) return
        coach("Pensando una pista…", ConversationPrompts.hint(s.level, s.standardLevel, recent, record?.targets.orEmpty())) { raw ->
            val hint = ConversationParser.hint(raw)
            markHelped(TargetHelp.shown(sessionTargets(), listOf(hint.half, hint.full), grammar = listOf(hint.key.substringBefore(':'))))
            hintsUsed++
            if (auto) autoHints++
            CoachPanel.HintShown(hint, level = 1, auto = auto)
        }
    }

    fun translateLast() {
        val last = _state.value.lines.lastOrNull { it.speaker == Speaker.AI && it.text.isNotBlank() } ?: return
        val s = c.settings.state.value
        coach("Traduciendo…", ConversationPrompts.sentence(last.text, s.standardLevel)) { raw ->
            CoachPanel.SentenceShown(ConversationParser.sentence(raw, last.text))
        }
    }

    /**
     * Tocar una palabra: primero el 한국어기초사전, sin IA (decidido con Jorge el 2026-11-22); si no
     * la tiene, la IA con el modelo de las explicaciones, marcada.
     */
    fun lookup(word: String, sentence: String) {
        val clean = word.trim { !it.isLetterOrDigit() }
        if (clean.isEmpty()) return
        coachJob?.cancel()
        _state.update { it.copy(panel = CoachPanel.Loading("Buscando «$clean»…")) }
        coachJob = viewModelScope.launch {
            val previous = sentence.split(Regex("\\s+")).map { it.trim { ch -> !ch.isLetterOrDigit() } }.let { t ->
                t.indexOf(clean).takeIf { it > 0 }?.let { t[it - 1] }
            }
            // Con Kiwi, primero la que corresponde a esta oración (들어요 → 듣다 o 들다).
            val preferred = c.contextLemma(clean, sentence)
            val dict = withContext(Dispatchers.Default) { DictionaryLookup.lookup(c.dictionary, clean, previous, preferred = preferred) }
            if (!isActive) return@launch
            if (dict != null) {
                val first = dict.entries.first()
                noteLookup(clean, "${first.entry.form}: ${first.senses.firstOrNull()?.lemma ?: first.senses.firstOrNull()?.definition.orEmpty()}")
                _state.update { it.copy(panel = CoachPanel.DictShown(dict, sentence)) }
                return@launch
            }
            coach("Buscando «$clean»…", ConversationPrompts.word(clean, sentence), explains = true) { raw ->
                val gloss = ConversationParser.word(raw, clean)
                noteLookup(clean, "${gloss.form}: ${gloss.meaning}")
                CoachPanel.WordShown(gloss)
            }
        }
    }

    /** «Desglosar la oración» desde una palabra tocada: cómo suena y cada palabra por partes, sin IA. */
    fun breakdown(sentence: String) {
        coachJob?.cancel()
        _state.update { it.copy(panel = CoachPanel.Loading("Desglosando la oración…")) }
        coachJob = viewModelScope.launch {
            val result = c.breakdown(sentence)
            if (!isActive) return@launch
            _state.update { it.copy(panel = if (result != null) CoachPanel.BreakdownShown(result) else CoachPanel.Error("No se pudo desglosar la oración.")) }
        }
    }

    /** Lo que buscaste: queda para la revisión y el modelo de voz se entera en silencio (y baja el nivel). */
    private fun noteLookup(word: String, line: String) {
        if (c.listen.state.value.phase.active) {
            c.listen.noteLookup(word, line)
        } else {
            lookups += line
            session?.send(LiveProtocol.context(ConversationPrompts.unknownWord(word), respond = false))
        }
    }

    /** Tocar un objetivo: muestra qué significa y para qué sirve (otra vez lo cierra). */
    fun showTarget(ref: String) {
        val st = _state.value
        val current = st.panel
        if (current is CoachPanel.TargetShown && current.item.ref == ref) {
            closePanel()
            return
        }
        val item = (st.targets + record?.targets.orEmpty()).firstOrNull { it.ref == ref } ?: return
        // Mirarlo durante la conversación es una ayuda (antes de empezar, no: ahí eliges qué practicar).
        if (record != null && st.stage == ConvStage.Live) markHelped(setOf(ref))
        _state.update { it.copy(panel = CoachPanel.TargetShown(item, st.details[ref]?.takeIf { d -> d.isNotBlank() })) }
    }

    /** Los objetivos de la sesión en curso. */
    private fun sessionTargets(): List<PromptItem> = record?.targets.orEmpty()

    private fun markHelped(refs: Set<String>) {
        if (refs.isNotEmpty()) helped += refs
    }

    /** Explicación de la IA para el objetivo abierto: significado, uso y un ejemplo. */
    fun explainTarget() {
        val shown = _state.value.panel as? CoachPanel.TargetShown ?: return
        val s = c.settings.state.value
        coach("Explicando «${shown.item.label}»…", ConversationPrompts.item(shown.item.label, shown.item.kind, s.standardLevel)) { raw ->
            shown.copy(explanation = ConversationParser.item(raw))
        }
    }

    // ---------- ¿Cómo digo? (texto o dictado en español, sin depender del modelo de voz) ----------

    fun openHowTo() {
        if (_state.value.talking) stopTalking()
        _state.update { it.copy(panel = CoachPanel.HowToInput()) }
    }

    fun setHowToText(text: String) = _state.update {
        val p = it.panel as? CoachPanel.HowToInput ?: return@update it
        it.copy(panel = p.copy(text = text, error = null))
    }

    /**
     * Dictar la pregunta en español con el reconocimiento de Android. El micrófono de la
     * conversación se suelta mientras tanto (dos grabaciones a la vez suelen fallar).
     */
    fun dictateHowTo() {
        val p = _state.value.panel as? CoachPanel.HowToInput ?: return
        if (p.listening) {
            speech.stopListening()
            return
        }
        if (!speech.recognitionAvailable()) {
            _state.update { it.copy(panel = p.copy(error = "Tu celular no tiene reconocimiento de voz: escríbelo.")) }
            return
        }
        mic?.stop()
        mic = null
        val gen = ++dictateGen
        _state.update { it.copy(panel = p.copy(listening = true, error = null)) }
        fun done(transform: (CoachPanel.HowToInput) -> CoachPanel.HowToInput) {
            if (gen != dictateGen) return
            _state.update { st -> (st.panel as? CoachPanel.HowToInput)?.let { st.copy(panel = transform(it)) } ?: st }
            if (_state.value.stage == ConvStage.Live && !ending) startMic()
        }
        speech.listen(
            onPartial = { text -> if (gen == dictateGen) setHowToText(text) },
            onResult = { results -> done { it.copy(text = results.first(), listening = false) } },
            onError = { message -> done { it.copy(listening = false, error = message) } },
            language = "es-PE",
        )
    }

    fun askHowTo() {
        val p = _state.value.panel as? CoachPanel.HowToInput ?: return
        val idea = p.text.trim()
        if (idea.isEmpty()) return
        val s = c.settings.state.value
        val recent = _state.value.lines.filter { it.text.isNotBlank() }.map { Line(it.speaker, it.text) }
        coach("Buscando cómo decirlo…", ConversationPrompts.howToSay(idea, s.level, s.standardLevel, recent)) { raw ->
            val answer = HowToSayParser.parse(raw)
            markHelped(
                TargetHelp.shown(
                    sessionTargets(),
                    listOfNotNull(answer.mine.text, answer.natural?.text),
                    grammar = answer.mine.grammar + answer.natural?.grammar.orEmpty(),
                    words = answer.words.map { it.first },
                )
            )
            askedHowTo += "$idea → ${answer.mine.text}"
            session?.send(LiveProtocol.context(ConversationPrompts.askedHowTo(idea, answer.mine.text), respond = false))
            CoachPanel.HowToShown(idea, answer)
        }
    }

    /**
     * Escuchar la frase: se la pide al modelo de voz (y no a la voz del celular), así en modo
     * automático el micrófono no la toma como si la hubieras dicho tú, y la IA sabe qué esperar.
     */
    fun hear(text: String) {
        if (_state.value.talking) return
        session?.send(LiveProtocol.context("[APP] Di despacio y claro: «$text». Luego espera a que lo repita.", respond = true))
    }

    fun closePanel() {
        if ((_state.value.panel as? CoachPanel.HowToInput)?.listening == true) {
            dictateGen++
            // cancelListening suelta el reconocedor al instante para no competir con AudioRecord al reabrir el micrófono.
            speech.cancelListening()
            if (mic == null && _state.value.stage == ConvStage.Live && !ending) startMic()
        }
        _state.update { it.copy(panel = CoachPanel.None) }
    }

    /** [explains]: explicar una palabra, con el modelo de las explicaciones (más fuerte) en vez del coach. */
    private fun coach(loading: String, prompt: String, explains: Boolean = false, onResult: (String) -> CoachPanel) {
        val (providerId, provider) = (if (explains) c.explainProvider() else c.coachProvider()) ?: run {
            _state.update { it.copy(panel = CoachPanel.Error("Configura Gemini o Azure en Ajustes › IA para usar pistas y traducciones.")) }
            return
        }
        val s = c.settings.state.value
        // Explicando, si falla se puede reintentar o pasar a otro modelo registrado (Azure…).
        val retry: (() -> Unit)? = if (explains) ({ coach(loading, prompt, explains, onResult) }) else null
        if (c.settings.usageToday(providerId) >= s.dailyLimit(providerId)) {
            _state.update { it.copy(panel = CoachPanel.Error("Llegaste al límite diario de consultas de ${providerName(providerId)}.", retry)) }
            return
        }
        _state.update { it.copy(panel = CoachPanel.Loading(loading)) }
        // Una consulta a la vez: si pides otra, la anterior se descarta y no pisa la nueva.
        coachJob?.cancel()
        coachJob = viewModelScope.launch {
            val panel = try {
                val raw = provider.complete(CorrectionRequest(prompt, task = AiTask.QUICK))
                c.settings.registerUse(providerId)
                // La llamada HTTP no se puede interrumpir: si mientras tanto pediste otra cosa, se ignora.
                if (!isActive) return@launch
                onResult(raw)
            } catch (e: ProviderException) {
                CoachPanel.Error(if (explains) c.explainError(e, providerId) else if (e.offline) "Sin conexión." else e.message ?: "Error del proveedor.", retry)
            } catch (e: ParseException) {
                CoachPanel.Error("No se pudo leer la respuesta: ${e.message}", retry)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                CoachPanel.Error(e.message ?: e.javaClass.simpleName, retry)
            }
            if (isActive) _state.update { it.copy(panel = panel) }
        }
    }

    // ---------- Fin y revisión ----------

    /** Termina la sesión y la guarda. */
    fun end(reason: String = "Terminaste la sesión.") {
        if (ending || _state.value.stage != ConvStage.Live) return
        ending = true
        micWanted = false
        // Si es la espera en segundo plano la que termina la sesión, ya dejó de apuntar a sí misma.
        backgroundJob?.cancel()
        backgroundJob = null
        ticker?.cancel()
        coachJob?.cancel()
        abandonAudioFocus()
        mic?.stop()
        mic = null
        speaker?.release()
        speaker = null
        session?.close()
        session = null
        if (record == null) return
        // Nada que guardar (p. ej. no se pudo conectar): de vuelta a la preparación con el motivo,
        // sin crear una sesión vacía que además contaría para los minutos de hoy.
        val saved = snapshot(reason)
        if (saved == null) {
            val why = (listOf(reason) + notes).joinToString("\n")
            _state.update {
                it.copy(stage = ConvStage.Setup, talking = false, connected = false, floating = null, panel = CoachPanel.None, message = why)
            }
            loadSetup()
            return
        }
        record = saved
        _state.update {
            it.copy(
                stage = ConvStage.Review, record = saved, edits = editsFor(saved), review = null,
                reviewError = null, reviewing = false, panel = CoachPanel.None, talking = false, connected = false, floating = null,
            )
        }
        // appScope: se guarda aunque la pantalla se cierre en este momento.
        saveInOrder(saved)
    }

    /**
     * La sesión como quedaría guardada ahora; null si todavía no hay nada dicho.
     *
     * La duración es el tiempo de conversación, no el del reloj: si saliste de la app, cuenta hasta
     * que saliste más el minuto de gracia, y nunca más que el tiempo de la sesión con su minuto de
     * cierre. Con el celular dormido los temporizadores no avanzan, y una sesión olvidada en segundo
     * plano se guardaba con horas y agotaba los minutos del día.
     */
    private fun snapshot(reason: String): ConversationRecord? {
        val base = record ?: return null
        val st = _state.value
        val lines = st.lines.filter { it.text.isNotBlank() }.map { Line(it.speaker, it.text.trim()) }
        if (lines.isEmpty()) return null
        val now = System.currentTimeMillis()
        val leftAt = backgroundSinceMs
        val endMs = if (leftAt > 0L) minOf(now, leftAt + BACKGROUND_GRACE_MS) else now
        val elapsedSec = ((endMs - startedAtMs) / 1000).toInt().coerceAtLeast(0)
        val capSec = if (st.totalSec > 0) st.totalSec + 60 else Int.MAX_VALUE
        return base.copy(
            durationSec = minOf(elapsedSec, capSec),
            lines = lines,
            lookups = lookups.toList(),
            askedHowTo = askedHowTo.toList(),
            helped = helped.toList(),
            highlighted = highlighted.toList(),
            hintsUsed = hintsUsed,
            autoHints = autoHints,
            tokensTotal = st.tokensTotal,
            lastPromptTokens = st.contextTokens,
            reconnections = reconnections,
            notes = notes.toList(),
            endReason = reason,
        )
    }

    /** Guarda en el alcance de la app y en orden: una copia parcial atrasada nunca pisa la sesión final. */
    private fun saveInOrder(saved: ConversationRecord) {
        val previous = saveJob
        saveJob = c.appScope.launch {
            previous?.join()
            // Sin espacio o sin permiso de escritura, que no se cierre la app: queda lo último guardado.
            runCatching { c.conversations.save(saved) }
        }
    }

    fun openReview(id: Long) {
        viewModelScope.launch {
            val r = c.conversations.load(id) ?: return@launch
            record = r
            val review = r.reviewRaw?.let { runCatching { ConversationParser.review(it) }.getOrNull() }
            _state.update {
                it.copy(
                    stage = ConvStage.Review, record = r, edits = editsFor(r), review = review,
                    // Si su revisión sigue en curso (saliste y volviste), se espera esa: no se pide otra.
                    reviewError = null, reviewing = r.id in reviewingIds, hasCoach = c.coachProvider() != null,
                )
            }
        }
    }

    private fun editsFor(r: ConversationRecord): Map<Int, String> =
        r.lines.withIndex().filter { it.value.speaker == Speaker.USER }.associate { it.index to it.value.text }

    fun editLine(index: Int, text: String) = _state.update { it.copy(edits = it.edits + (index to text)) }

    /**
     * Corrige lo que dijiste y, la primera vez, lo cuenta para el repaso ([countForReview]). El
     * resultado es de la sesión que se pidió revisar: si mientras tanto abriste otra, se guarda en su
     * archivo y no toca lo que estás viendo.
     */
    fun runReview() {
        val st = _state.value
        val r = st.record ?: return
        if (r.id in reviewingIds) return
        val (providerId, provider) = c.coachProvider() ?: run {
            _state.update { it.copy(reviewError = "Configura Gemini o Azure en Ajustes › IA para revisar la conversación.") }
            return
        }
        val s = c.settings.state.value
        if (c.settings.usageToday(providerId) >= s.dailyLimit(providerId)) {
            _state.update { it.copy(reviewError = "Llegaste al límite diario de ${providerName(providerId)}.") }
            return
        }
        // Tus correcciones a la transcripción reemplazan lo que entendió el reconocimiento de voz.
        val lines = r.lines.mapIndexed { i, line ->
            if (line.speaker == Speaker.USER) line.copy(text = st.edits[i]?.trim() ?: line.text) else line
        }.filter { it.text.isNotBlank() }
        if (lines.none { it.speaker == Speaker.USER }) {
            _state.update { it.copy(reviewError = "No hay nada tuyo que revisar.") }
            return
        }
        reviewingIds.add(r.id)
        _state.update { it.copy(reviewing = true, reviewError = null) }
        // Solo toca la pantalla si sigues en esta sesión (saliste a la lista o abriste otra: no).
        fun mine(change: (ConvUiState) -> ConvUiState) = _state.update { if (it.record?.id == r.id) change(it) else it }
        viewModelScope.launch {
            try {
                val prompt = ConversationPrompts.review(s.profile, s.level, s.standardLevel, r.targets, lines, listen = r.isListen)
                val raw = provider.complete(CorrectionRequest(prompt))
                c.settings.registerUse(providerId)
                val review = ConversationParser.review(raw)
                var updated = r.copy(lines = lines, reviewRaw = raw)
                // Cuenta para el repaso una sola vez por sesión, aunque la revises otra vez. Manda lo
                // que quedó guardado: si otra revisión de esta sesión ya contó, esta no vuelve a contar.
                val alreadyCounted = r.fsrsApplied || c.conversations.load(r.id)?.fsrsApplied == true
                val counted = if (alreadyCounted) null else countForReview(updated, review)
                if (counted != null || alreadyCounted) updated = updated.copy(fsrsApplied = true)
                c.conversations.save(updated)
                if (_state.value.record?.id == r.id) record = updated
                mine { it.copy(reviewing = false, review = review, record = updated, edits = editsFor(updated), message = counted ?: it.message) }
            } catch (e: ProviderException) {
                mine { it.copy(reviewing = false, reviewError = if (e.offline) "Sin conexión." else e.message) }
            } catch (e: ParseException) {
                mine { it.copy(reviewing = false, reviewError = "No se pudo leer la respuesta: ${e.message}") }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                mine { it.copy(reviewing = false, reviewError = e.message ?: e.javaClass.simpleName) }
            } finally {
                reviewingIds.remove(r.id)
            }
        }
    }

    /**
     * La revisión cuenta para el repaso. Conversación: los objetivos de la sesión (sin ayuda = bien,
     * con ayuda = difícil, corregido = otra vez). Escucha: lo que preguntaste en las pausas vuelve
     * pronto, o queda en «Por revisar» si no está en tu lista. Devuelve el aviso para la pantalla.
     */
    private suspend fun countForReview(r: ConversationRecord, review: ConversationReview): String {
        val now = System.currentTimeMillis()
        if (r.isListen) {
            val l = c.study.applyListenQuestions(review.asked, now)
            return when {
                l.again == 0 && l.pending == 0 -> "No preguntaste por palabras de tu lista: tu repaso no cambia."
                else -> listOfNotNull(
                    l.again.takeIf { it > 0 }?.let { "$it de lo que preguntaste vuelve pronto a tu repaso" },
                    l.pending.takeIf { it > 0 }?.let { "$it ${if (it == 1) "palabra queda" else "palabras quedan"} en «Por revisar» (Estudio)" },
                ).joinToString(" · ") + "."
            }
        }
        val corrected = review.correction.corrections.mapNotNull { it.itemRef }.toSet()
        val u = c.study.applyConversation(r.targets, review.correction.used, corrected, r.helped.toSet(), now)
        return if (u.reviewed == 0) "No usaste ninguno de los objetivos: tu repaso no cambia."
        else "Cuenta para tu repaso: ${u.reviewed} ${if (u.reviewed == 1) "objetivo" else "objetivos"}" +
            (if (u.newWords + u.newGrammar > 0) " (${u.newWords + u.newGrammar} nuevos en tu lista)" else "") + "."
    }

    // ---------- Práctica en voz alta ----------

    /** Empieza a practicar las correcciones de la revisión, diciéndolas en voz alta. */
    fun startDrill() {
        val st = _state.value
        val r = st.record ?: return
        val review = st.review ?: return
        val items = Drill.build(r.lines, review.correction.corrections, review.correction.naturals)
        if (items.isEmpty()) {
            _state.update { it.copy(message = "No hay correcciones ni versiones más naturales para practicar.") }
            return
        }
        if (!speech.recognitionAvailable()) {
            _state.update { it.copy(message = "Tu celular no tiene reconocimiento de voz disponible.") }
            return
        }
        _state.update { it.copy(drill = DrillState(items)) }
    }

    fun drillListen() {
        val d = _state.value.drill ?: return
        val item = d.current ?: return
        if (d.listening) {
            speech.stopListening()
            return
        }
        // Que el micrófono no escuche la voz del celular leyendo la oración.
        speech.stopSpeaking()
        _state.update { it.copy(drill = d.copy(listening = true, heard = "", result = null, error = null)) }
        speech.listen(
            onPartial = { text -> updateDrill { it.copy(heard = text) } },
            onResult = { results ->
                val result = Drill.evaluate(item, results)
                updateDrill {
                    it.copy(
                        listening = false,
                        heard = results.first(),
                        result = result,
                        passed = if (result == DrillResult.OK) it.passed + it.index else it.passed,
                    )
                }
            },
            onError = { message -> updateDrill { it.copy(listening = false, error = message) } },
        )
    }

    /** Escuchar la oración corregida con la voz coreana del celular. */
    fun drillHear() {
        _state.value.drill?.current?.let { speech.say(it.target) }
    }

    fun drillNext() {
        val d = _state.value.drill ?: return
        speech.stopListening()
        if (d.index + 1 < d.items.size) {
            updateDrill { it.copy(index = it.index + 1, listening = false, heard = "", result = null, error = null) }
        } else {
            finishDrill(d)
        }
    }

    fun closeDrill() {
        _state.value.drill?.let { finishDrill(it) }
    }

    private fun finishDrill(d: DrillState) {
        speech.stopListening()
        val r = _state.value.record
        _state.update {
            it.copy(drill = null, message = "Dijiste bien ${d.passed.size} de ${d.items.size} correcciones.")
        }
        if (r != null && d.passed.isNotEmpty()) {
            // Se guarda el mejor resultado.
            val updated = r.copy(drillPassed = maxOf(r.drillPassed, d.passed.size), drillTotal = d.items.size)
            record = updated
            _state.update { it.copy(record = updated) }
            c.appScope.launch { runCatching { c.conversations.save(updated) } }
        }
    }

    private fun updateDrill(transform: (DrillState) -> DrillState) =
        _state.update { st -> st.drill?.let { st.copy(drill = transform(it)) } ?: st }

    /** Audio guardado de las escuchas, para volver a oírlas desde la revisión. */
    val listenAudio get() = c.listenAudio

    /** Marca o desmarca el audio en `appScope` para que salir rápido no cancele el guardado. */
    fun setListenStarred(recordId: Long, starred: Boolean) {
        c.appScope.launch { runCatching { c.listenAudio.setStarred(recordId, starred) } }
    }

    fun deleteSession(id: Long) {
        viewModelScope.launch {
            c.conversations.delete(id)
            c.listenAudio.delete(id)
            backToSetup()
        }
    }

    fun backToSetup() {
        _state.value.drill?.let { speech.stopListening() }
        _state.update {
            it.copy(stage = ConvStage.Setup, record = null, review = null, reviewError = null, panel = CoachPanel.None, drill = null, message = null)
        }
        loadSetup()
    }

    /** Pausa la música o los podcasts mientras conversas (y los reanuda al terminar). */
    private fun requestAudioFocus() {
        val am = c.app.getSystemService(AudioManager::class.java) ?: return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            .build()
        runCatching { am.requestAudioFocus(request) }
        focusRequest = request
    }

    private fun abandonAudioFocus() {
        val request = focusRequest ?: return
        focusRequest = null
        runCatching { c.app.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(request) }
    }

    private fun providerName(id: String) = when (id) {
        ProviderId.GEMINI -> "Gemini"
        ProviderId.AZURE -> "Azure OpenAI"
        ProviderId.CLAUDE -> "Claude"
        else -> id
    }

    override fun onCleared() {
        if (_state.value.stage == ConvStage.Live) end("Saliste de la pantalla.")
        mic?.stop()
        speaker?.release()
        session?.close()
        abandonAudioFocus()
        speech.release()
    }

    private companion object {
        /** Cuánto espera la sesión en segundo plano antes de terminar sola. */
        const val BACKGROUND_GRACE_MS = 60_000L
    }
}
