package com.jorge.koreandiary.ui.workbook

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.ai.CorrectionRequest
import com.jorge.koreandiary.ai.ExplainParser
import com.jorge.koreandiary.ai.ImageAttachment
import com.jorge.koreandiary.ai.ItemExplanation
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.ProviderException
import com.jorge.koreandiary.ai.ShareFlow
import com.jorge.koreandiary.ai.WorkbookHints
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.ai.WorkbookReview
import com.jorge.koreandiary.anki.AnkiMiner
import com.jorge.koreandiary.anki.SentenceEdit
import com.jorge.koreandiary.anki.SentenceProposal
import com.jorge.koreandiary.anki.WordProposal
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.conversation.ConversationParser
import com.jorge.koreandiary.conversation.ConversationPrompts
import com.jorge.koreandiary.conversation.Drill
import com.jorge.koreandiary.conversation.DrillResult
import com.jorge.koreandiary.conversation.WordGloss
import com.jorge.koreandiary.data.ExplanationStore
import com.jorge.koreandiary.data.ItemSource
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.dictionary.DictionaryLookup
import com.jorge.koreandiary.dictionary.LexicalIntegrity
import com.jorge.koreandiary.dictionary.SentenceBreakdown
import com.jorge.koreandiary.dictionary.WordLookupResult
import com.jorge.koreandiary.settings.ExplainChoice
import com.jorge.koreandiary.ui.canAskAi
import com.jorge.koreandiary.settings.ExplainOption
import com.jorge.koreandiary.settings.ProviderId
import com.jorge.koreandiary.ui.DrillState
import com.jorge.koreandiary.voice.KoreanSpeech
import com.jorge.koreandiary.workbook.LessonContext
import com.jorge.koreandiary.workbook.ManualWord
import com.jorge.koreandiary.workbook.WorkbookPractice
import com.jorge.koreandiary.workbook.WorkbookSession
import com.jorge.koreandiary.workbook.WorkbookStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.YearMonth

/** Paso del workbook: pistas de la página o revisión de lo escrito. */
enum class WorkbookStage { HINTS, REVIEW }

data class WorkbookUiState(
    val session: WorkbookSession? = null,
    val hints: WorkbookHints? = null,
    val review: WorkbookReview? = null,
    val provider: String = ProviderId.SHARE,
    val busy: String? = null,
    /** En qué paso se está ejecutando la operación actual (para mostrar el progreso ahí mismo). */
    val busyStage: WorkbookStage? = null,
    val message: String? = null,
    /** En qué paso corresponde mostrar el aviso/error; null = aviso general (p. ej. gramática o Anki). */
    val messageStage: WorkbookStage? = null,
    /** Se agregaron o quitaron fotos después de pedir pistas/revisión: invita a pedir otra vez. */
    val hintsDirty: Boolean = false,
    val reviewDirty: Boolean = false,
    /** Sin API: se compartió con un chat y falta pegar la respuesta de este paso. */
    val awaitingPaste: WorkbookStage? = null,
    /** Gramáticas de la página que ya están en tu lista. */
    val knownGrammar: Set<String> = emptySet(),
    /** Gramáticas marcadas para agregar a tu lista. */
    val grammarSelection: Set<String> = emptySet(),
    /** Gramáticas de la lección que practicas (una o varias formas); vacía = que la IA la detecte en la página. */
    val focus: List<String> = emptyList(),
    /** Tu lista de gramática, para el buscador del selector. */
    val myGrammar: List<GrammarPoint> = emptyList(),
    /** Las tarjetas de la página para Anki. */
    val anki: AnkiState = AnkiState(),
    /** El pedido de este paso falló: se ofrece «Reintentar» y «Probar con [alternative]». */
    val failed: WorkbookStage? = null,
    val alternative: ExplainOption? = null,
    /** Lo que se muestra al tocar una palabra o una gramática. */
    val lookup: WorkbookLookup? = null,
    /** El significado de cada palabra impresa: el del diccionario, o el de la IA si no la tiene. */
    val vocabGloss: Map<String, String> = emptyMap(),
    /** «Practicar correcciones»: dices en voz alta cada corrección. */
    val drill: DrillState? = null,
)

/**
 * Lo que se abre al tocar algo de la página (acordado con Jorge el 2026-11-30): una palabra de una oración
 * va al diccionario como en la conversación; una gramática o una palabra impresa, a «Más sobre esto».
 */
sealed interface WorkbookLookup {
    data class Loading(val label: String) : WorkbookLookup
    /** Del 한국어기초사전, sin IA. [sentence]: de dónde se tocó, para «Desglosar la oración». */
    data class Dict(val result: WordLookupResult, val sentence: String?) : WorkbookLookup
    /** No está en el diccionario: la explicó la IA (se marca). */
    data class Ai(val gloss: WordGloss, val sentence: String?) : WorkbookLookup
    /**
     * La explicación de una gramática o una palabra impresa. [aiLoading], [aiNote] y [retry]: lo de la IA, que
     * va debajo de lo del diccionario; [askAi]: «Explicar también con IA».
     */
    data class Explained(
        val label: String,
        val explanation: ItemExplanation,
        val isGrammar: Boolean = false,
        val aiLoading: Boolean = false,
        val aiNote: String? = null,
        val retry: (() -> Unit)? = null,
        val askAi: (() -> Unit)? = null,
    ) : WorkbookLookup
    data class Breakdown(val result: SentenceBreakdown.Result) : WorkbookLookup
    /** [retry]: si falló la IA, con «Reintentar» y «Probar con …». [grammar]: con «Buscar en internet». */
    data class Failed(val message: String, val grammar: String? = null, val retry: (() -> Unit)? = null) : WorkbookLookup
}

/** Las tarjetas para Anki de una página: qué se propone, qué está marcado y qué ya tiene Anki. */
data class AnkiState(
    /** Ya se armaron (con las pistas; las respuestas entran cuando se revisan). */
    val ready: Boolean = false,
    val installed: Boolean = false,
    val permitted: Boolean = false,
    val words: List<WordProposal> = emptyList(),
    val sentences: List<SentenceProposal> = emptyList(),
    /** Marcadas para mandar ([WorkbookCards.key]). */
    val selected: Set<String> = emptySet(),
    /** Las que ya están en Anki: de antes o mandadas desde esta página. */
    val inAnki: Set<String> = emptySet(),
    val wordDeck: String = "",
    val sentenceDeck: String = "",
    /** Mandando: en qué va. */
    val sending: String? = null,
    /** Se mandó algo en esta visita: se ofrece sincronizar AnkiDroid. */
    val sent: Boolean = false,
    /** Tipos de nota de Maru que AnkiDroid no tiene: se pregunta antes de crearlos. */
    val missingTypes: List<String> = emptyList(),
    /** Agregando una palabra a mano: en qué va. */
    val adding: String? = null,
    /** Palabra escrita a mano que no aparece en el diccionario: pide confirmación antes de llamar a la IA o sumarla. */
    val manualWarning: LexicalIntegrity.WordCheck? = null,
) {
    /** Marcadas y que todavía no están en Anki. */
    val toSend: Int get() = selected.count { it !in inAnki }
}

class WorkbookViewModel(private val c: AppContainer, private val sessionId: Long) : ViewModel() {

    private val _state = MutableStateFlow(WorkbookUiState())
    val state: StateFlow<WorkbookUiState> = _state.asStateFlow()

    private val _shareIntents = Channel<Intent>(Channel.BUFFERED)
    val shareIntents = _shareIntents.receiveAsFlow()

    /** Proveedores disponibles: las API configuradas y siempre "Compartir con un chat". */
    val providerOptions: List<Pair<String, String>>
        get() = listOf(
            ProviderId.GEMINI to "Gemini",
            ProviderId.AZURE to "Azure OpenAI",
            ProviderId.CLAUDE to "Claude",
            ProviderId.SHARE to "Compartir con un chat",
        ).filter { c.isConfigured(it.first) }

    /** Carga inicial de la sesión: `onPhoto` la espera para no descartar fotos tras recreación de proceso. */
    private val loadJob: Job

    init {
        val settings = c.settings.state.value
        val default = settings.defaultProvider.takeIf { c.isConfigured(it) }
            ?: providerOptions.first().first
        _state.update { it.copy(provider = default) }
        loadJob = viewModelScope.launch {
            val session = c.workbook.load(sessionId) ?: return@launch
            val hints = session.hintsRaw?.let { raw -> runCatching { WorkbookParser.parseHints(raw) }.getOrNull() }
            val myGrammar = c.study.allGrammarPoints()
            _state.update {
                it.copy(
                    session = session,
                    hints = hints,
                    review = session.reviewRaw?.let { raw -> runCatching { WorkbookParser.parseReview(raw) }.getOrNull() },
                    myGrammar = myGrammar,
                    // Con pistas ya pedidas, la de esa vez; si no, la última que practicaste (otra página del mismo capítulo).
                    focus = if (hints != null) session.focus else defaultFocus(myGrammar),
                )
            }
            hints?.let {
                refreshPageGrammar(it)
                refreshVocabGloss(it)
            }
            refreshAnki()
        }
    }

    // ---------- Gramática de la lección ----------

    /** Las últimas elegidas; si nunca elegiste, la última que agregaste desde una página; si no, que la IA la detecte. */
    private fun defaultFocus(myGrammar: List<GrammarPoint>): List<String> =
        LessonContext.parseChoice(c.settings.state.value.lessonGrammar).ifEmpty {
            listOfNotNull(myGrammar.filter { it.source == ItemSource.WORKBOOK }.maxByOrNull { it.id }?.pattern)
        }

    /**
     * Marcar o desmarcar una gramática que practicas: puede haber varias (las formas de la misma lección,
     * como -다는 것이다 y -다는 점이다). Se recuerdan para las páginas siguientes.
     */
    fun toggleFocus(pattern: String) {
        val current = _state.value.focus
        applyFocus(if (pattern in current) current - pattern else current + pattern)
    }

    /** «Detectar en la página»: ninguna elegida, la detecta la IA. */
    fun clearFocus() = applyFocus(emptyList())

    private fun applyFocus(patterns: List<String>) {
        _state.update { it.copy(focus = patterns) }
        c.settings.update { it.copy(lessonGrammar = LessonContext.joinChoice(patterns)) }
    }

    /** Las agregadas más recientemente, para elegir con un toque. */
    val recentGrammar: List<GrammarPoint>
        get() = _state.value.myGrammar.sortedByDescending { it.id }.take(6)

    // ---------- Gramática de la página ----------

    /** Marca cuáles ya tienes y preselecciona las de la lección (las "foco") que aún no están en tu lista. */
    private suspend fun refreshPageGrammar(hints: WorkbookHints) {
        // También las de las pistas, para marcar las que salen de tu lista.
        val forms = hints.grammar.map { it.form } + hints.exercises.flatMap { e -> e.hints.filter { it.isGrammar }.map { it.form } }
        val known = c.study.knownGrammar(forms.distinct())
        _state.update { st ->
            st.copy(
                knownGrammar = known,
                grammarSelection = hints.grammar.filter { it.focus && it.form !in known }.map { it.form }.toSet(),
            )
        }
    }

    fun toggleGrammar(form: String) = _state.update { st ->
        if (form in st.knownGrammar) st
        else st.copy(grammarSelection = if (form in st.grammarSelection) st.grammarSelection - form else st.grammarSelection + form)
    }

    fun addSelectedGrammar() {
        val st = _state.value
        val hints = st.hints ?: return
        val chosen = hints.grammar.filter { it.form in st.grammarSelection && it.form !in st.knownGrammar }
        if (chosen.isEmpty()) return
        viewModelScope.launch {
            val added = c.study.registerWorkbookGrammar(chosen, hints.unit)
            refreshPageGrammar(hints)
            // Las de la lección (★) pasan a ser las que practicas: las páginas siguientes ya las traen elegidas.
            val lessons = chosen.filter { it.focus }.mapNotNull { added[it.form]?.pattern }.distinct()
            if (lessons.isNotEmpty()) {
                c.settings.update { it.copy(lessonGrammar = LessonContext.joinChoice(lessons)) }
                val session = _state.value.session
                if (session != null && session.focus.isEmpty()) {
                    val updated = session.copy(focus = lessons)
                    saveSession(updated)
                    _state.update { it.copy(session = updated, focus = lessons) }
                }
            }
            val myGrammar = c.study.allGrammarPoints()
            _state.update {
                it.copy(
                    myGrammar = myGrammar,
                    message = when (added.size) {
                        0 -> "Ya estaban en tu lista."
                        1 -> "1 gramática agregada a tu lista. El diario te la va a sugerir."
                        else -> "${added.size} gramáticas agregadas a tu lista. El diario te las va a sugerir."
                    },
                    messageStage = WorkbookStage.HINTS,
                )
            }
        }
    }

    fun setProvider(id: String) {
        chosenModel = null
        _state.update { it.copy(provider = id, failed = null, alternative = null) }
    }

    fun dismissMessage() = _state.update { it.copy(message = null, messageStage = null, failed = null, alternative = null) }

    fun showMessage(text: String, stage: WorkbookStage? = null) =
        _state.update { it.copy(message = text, messageStage = stage) }

    /** Foto de la cámara o la galería. Solo la agrega al paso para permitir varias páginas antes de enviar. */
    fun onPhoto(stage: WorkbookStage, source: Uri) = onPhotos(stage, listOf(source))

    /** Agrega una o varias fotos consecutivas al paso (hasta [WorkbookStore.MAX_PHOTOS_PER_STAGE]). */
    fun onPhotos(stage: WorkbookStage, sources: List<Uri>) {
        if (sources.isEmpty()) return
        viewModelScope.launch {
            loadJob.join()
            val session = _state.value.session ?: return@launch
            val current = if (stage == WorkbookStage.HINTS) session.pagePhotos else session.reviewPhotos
            val remaining = WorkbookStore.MAX_PHOTOS_PER_STAGE - current.size
            if (remaining <= 0) {
                _state.update {
                    it.copy(
                        message = "Máximo ${WorkbookStore.MAX_PHOTOS_PER_STAGE} páginas por paso. Quita una si quieres cambiarla.",
                        messageStage = stage,
                    )
                }
                return@launch
            }
            val toImport = sources.take(remaining)
            _state.update {
                it.copy(
                    busy = if (toImport.size == 1) "Preparando la foto…" else "Preparando ${toImport.size} fotos…",
                    busyStage = stage,
                    message = null,
                    messageStage = null,
                )
            }
            try {
                val prefix = if (stage == WorkbookStage.HINTS) "pagina" else "respuestas"
                val names = current.toMutableList()
                for (source in toImport) {
                    val name = WorkbookStore.nextPhotoName(prefix, names)
                    val file = c.workbook.importPhoto(session.id, source, name)
                    names += file.name
                }
                c.workbook.captureFile(session.id).delete()
                val updated = if (stage == WorkbookStage.HINTS) {
                    session.copy(pagePhotos = names)
                } else {
                    session.copy(reviewPhotos = names)
                }
                saveSession(updated)
                val clipped = if (sources.size > remaining) {
                    "Solo se agregaron $remaining (máximo ${WorkbookStore.MAX_PHOTOS_PER_STAGE} páginas por paso)."
                } else null
                _state.update {
                    it.copy(
                        session = updated,
                        busy = null,
                        busyStage = null,
                        hintsDirty = it.hintsDirty || (stage == WorkbookStage.HINTS && it.hints != null),
                        reviewDirty = it.reviewDirty || (stage == WorkbookStage.REVIEW && it.review != null),
                        message = clipped,
                        messageStage = if (clipped != null) stage else null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        busy = null,
                        busyStage = null,
                        message = "No se pudo guardar la foto: ${e.message}",
                        messageStage = stage,
                    )
                }
            }
        }
    }

    /** Quita una foto agregada por error o movida antes de enviarla a la IA. */
    fun removePhoto(stage: WorkbookStage, name: String) {
        if (requestJob?.isActive == true) return
        viewModelScope.launch {
            val session = _state.value.session ?: return@launch
            val updated = if (stage == WorkbookStage.HINTS) {
                session.copy(pagePhotos = session.pagePhotos.filterNot { it == name })
            } else {
                session.copy(reviewPhotos = session.reviewPhotos.filterNot { it == name })
            }
            saveSession(updated)
            c.workbook.removePhoto(session.id, name)
            _state.update {
                it.copy(
                    session = updated,
                    hintsDirty = it.hintsDirty || (stage == WorkbookStage.HINTS && it.hints != null && updated.pagePhotos.isNotEmpty()),
                    reviewDirty = it.reviewDirty || (stage == WorkbookStage.REVIEW && it.review != null && updated.reviewPhotos.isNotEmpty()),
                )
            }
        }
    }

    /** El pedido a la IA en curso, para cortarlo si borras la página. */
    private var requestJob: Job? = null
    @Volatile private var deleted = false

    /** Nada se guarda de una página ya borrada: guardar volvía a crear su carpeta y reaparecía en la lista. */
    private suspend fun saveSession(session: WorkbookSession) {
        if (!deleted) c.workbook.save(session)
    }

    fun request(stage: WorkbookStage) {
        // Guarda síncrona de reentrada: evita doble petición de visión/cuota y doble FSRS en toques rápidos.
        if (requestJob?.isActive == true) return
        requestJob = viewModelScope.launch {
            val st = _state.value
            val session = st.session ?: return@launch
            val settings = c.settings.state.value
            val photoNames = if (stage == WorkbookStage.HINTS) session.pagePhotos else session.reviewPhotos
            if (photoNames.isEmpty()) {
                _state.update { it.copy(message = "Primero toma al menos una foto.", messageStage = stage) }
                return@launch
            }
            val photos = withContext(Dispatchers.IO) {
                photoNames.map { c.workbook.file(session.id, it) }.filter { it.exists() }
            }
            if (photos.isEmpty()) {
                _state.update {
                    it.copy(
                        message = "Esas fotos ya no están en este celular (las fotos no viajan en la copia de Google). Toma otra.",
                        messageStage = stage,
                    )
                }
                return@launch
            }
            val pageCount = photos.size
            val prompt = when (stage) {
                WorkbookStage.HINTS -> {
                    // Se guarda con qué gramática se pidieron, para la revisión y para reabrir la sesión.
                    if (session.focus != st.focus) {
                        val updated = session.copy(focus = st.focus)
                        saveSession(updated)
                        _state.update { it.copy(session = updated) }
                    }
                    val previous = c.study.previousGrammar(settings.grammarLevelList, st.focus, System.currentTimeMillis())
                    Prompts.workbookHints(settings.level, settings.standardLevel, st.focus, previous, pageCount = pageCount)
                }
                WorkbookStage.REVIEW -> {
                    val hints = st.hints ?: run {
                        _state.update { it.copy(message = "Primero pide las pistas de la página.", messageStage = stage) }
                        return@launch
                    }
                    val lesson = _state.value.session?.focus.orEmpty().ifEmpty { hints.grammar.filter { it.focus }.map { it.form } }
                    Prompts.workbookReview(settings.level, settings.standardLevel, hints.exercises, lesson, pageCount = pageCount)
                }
            }

            if (st.provider == ProviderId.SHARE) {
                _shareIntents.send(ShareFlow.photosIntent(c.app, prompt, photos))
                _state.update {
                    it.copy(
                        awaitingPaste = stage,
                        message = "El prompt también quedó copiado. Copia la respuesta del chat y pégala aquí.",
                        messageStage = stage,
                    )
                }
                return@launch
            }
            // Leer una foto de letra impresa y a mano es lo más difícil que hace la app: va con el modelo más
            // fuerte (en Gemini, el de las explicaciones), salvo que hayas elegido otro al fallar.
            val model = currentModel()
            val api = model?.let { c.providerFor(it) } ?: run {
                _state.update { it.copy(message = "Falta configurar ese proveedor en Ajustes › IA.", messageStage = stage) }
                return@launch
            }
            val limit = settings.dailyLimit(model.providerId)
            if (c.settings.usageToday(model.providerId) >= limit) {
                fail(stage, model, "Llegaste al límite diario de ${model.label} ($limit).")
                return@launch
            }
            val pagesSuffix = if (pageCount > 1) " ($pageCount páginas)" else ""
            _state.update {
                it.copy(
                    busy = if (stage == WorkbookStage.HINTS) "Leyendo la página$pagesSuffix con ${model.label}…"
                    else "Revisando tus respuestas$pagesSuffix con ${model.label}…",
                    busyStage = stage,
                    message = null,
                    messageStage = null,
                    failed = null,
                    alternative = null,
                )
            }
            try {
                val bytesList = withContext(Dispatchers.IO) { photos.map { it.readBytes() } }
                val request = CorrectionRequest(
                    prompt = prompt,
                    image = bytesList.first(),
                    imageMime = "image/jpeg",
                    extraImages = bytesList.drop(1).map { ImageAttachment(it, "image/jpeg") },
                )
                val raw = api.complete(request)
                c.settings.registerUse(model.providerId)
                handle(stage, raw)
            } catch (e: ProviderException) {
                fail(stage, model, c.explainError(e, model.providerId, model.label))
            } catch (e: ParseException) {
                fail(stage, model, "No se pudo leer la respuesta de ${model.label}: ${e.message}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(stage, model, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    // ---------- Con qué modelo se lee la foto ----------

    /** Elegido con «Probar con …» después de un fallo; null = el más fuerte del proveedor elegido. */
    private var chosenModel: ExplainOption? = null

    /** Los modelos con que se puede leer la foto, el más fuerte del proveedor elegido primero. */
    private fun modelOptions(): List<ExplainOption> {
        val s = c.settings.state.value
        return WorkbookPractice.models(
            chosen = _state.value.provider,
            geminiReady = c.isConfigured(ProviderId.GEMINI),
            azureReady = c.isConfigured(ProviderId.AZURE),
            explainModel = s.explainModel,
            geminiModel = s.geminiModel,
            azureDeployment = s.azureDeployment,
            claudeReady = c.isConfigured(ProviderId.CLAUDE),
            claudeModel = c.claudeTextModel(),
        )
    }

    private fun currentModel(): ExplainOption? = chosenModel?.takeIf { it in modelOptions() } ?: modelOptions().firstOrNull()

    private fun fail(stage: WorkbookStage, model: ExplainOption, message: String) = _state.update {
        it.copy(
            busy = null,
            busyStage = null,
            message = message,
            messageStage = stage,
            failed = stage,
            alternative = ExplainChoice.next(modelOptions(), model),
        )
    }

    /** «Reintentar» el paso que falló, con el mismo modelo. */
    fun retry() {
        val stage = _state.value.failed ?: return
        request(stage)
    }

    /** «Probar con …»: el siguiente modelo registrado, que queda para esta página. */
    fun retryWithAlternative() {
        val st = _state.value
        val stage = st.failed ?: return
        chosenModel = st.alternative ?: return
        request(stage)
    }

    fun submitPaste(raw: String) {
        val stage = _state.value.awaitingPaste ?: return
        // Guarda síncrona: evita aplicar FSRS dos veces con un doble toque al pegar.
        if (requestJob?.isActive == true) return
        requestJob = viewModelScope.launch {
            try {
                handle(stage, raw)
                _state.update { it.copy(awaitingPaste = null) }
            } catch (e: ParseException) {
                _state.update { it.copy(message = "No se pudo leer la respuesta: ${e.message}", messageStage = stage) }
            }
        }
    }

    private suspend fun handle(stage: WorkbookStage, raw: String) {
        if (deleted) return
        val session = _state.value.session ?: return
        when (stage) {
            WorkbookStage.HINTS -> {
                val hints = WorkbookParser.parseHints(raw)
                // Vocabulario impreso: entra a tu base como "visto", sin contar como repaso.
                val added = c.study.registerSeenWords(hints.vocab)
                val updated = session.copy(
                    hintsRaw = raw,
                    vocabAdded = session.vocabAdded + added,
                    exerciseCount = hints.exercises.size,
                )
                saveSession(updated)
                val vocabNote = if (added > 0) " $added palabras de la página pasaron a tu vocabulario." else ""
                val grammarNote = if (hints.grammar.isNotEmpty()) " Elige qué gramática agregar a tu lista." else ""
                val exercisesNote = if (hints.exercises.isEmpty()) "Página sin ejercicios." else "${hints.exercises.size} ejercicios con pistas."
                _state.update {
                    it.copy(
                        session = updated,
                        hints = hints,
                        busy = null,
                        busyStage = null,
                        hintsDirty = false,
                        message = "$exercisesNote$vocabNote$grammarNote",
                        messageStage = WorkbookStage.HINTS,
                    )
                }
                refreshPageGrammar(hints)
                refreshVocabGloss(hints)
                refreshAnki()
            }
            WorkbookStage.REVIEW -> {
                val review = WorkbookParser.parseReview(raw)
                var updated = session.copy(reviewRaw = raw)
                var fsrsNote = ""
                if (!session.fsrsApplied) {
                    // Solo lo que escribiste cuenta; lo visto en pistas o impreso cuenta como sugerido ("Hard").
                    val hints = _state.value.hints
                    val suggested = if (hints == null) emptySet() else {
                        // Lo impreso en la página también lo viste: si lo usas, cuenta como "Hard".
                        val grammar = hints.exercises.flatMap { e -> e.hints.filter { it.isGrammar }.map { it.form } } +
                            hints.grammar.map { it.form }
                        val words = hints.exercises.flatMap { e -> e.hints.filterNot { it.isGrammar }.map { it.form to "" } } +
                            hints.vocab.map { it.form to "" }
                        c.study.annotate(grammar, words).mapNotNull { it.ref }.toSet()
                    }
                    // Con Kiwi, también lo de tu lista que usaste bien y la IA no nombró, como «Revisar» del diario.
                    val analyzer = c.kiwi.analyzer()
                    val extra = if (analyzer == null) emptyList() else {
                        c.study.usedByAnalyzer(WorkbookPractice.cleanSentences(review), review.used, analyzer, c.dictionary)
                    }
                    val usage = c.study.applyUsage(review.used + extra, suggested, System.currentTimeMillis(), pageId = null)
                    updated = updated.copy(fsrsApplied = true, reviewedItems = usage.reviewed)
                    fsrsNote = " ${usage.reviewed} ítems repasados" +
                        (if (usage.newWords + usage.newGrammar > 0) " (${usage.newWords + usage.newGrammar} nuevos)" else "") + "." +
                        when (extra.size) {
                            0 -> ""
                            1 -> " Kiwi encontró 1 palabra de tu lista que la IA no nombró."
                            else -> " Kiwi encontró ${extra.size} palabras de tu lista que la IA no nombró."
                        }
                }
                saveSession(updated)
                val ok = review.items.count { it.status == com.jorge.koreandiary.ai.ReviewStatus.OK }
                _state.update {
                    it.copy(
                        session = updated,
                        review = review,
                        busy = null,
                        busyStage = null,
                        reviewDirty = false,
                        message = "$ok de ${review.items.size} respuestas bien.$fsrsNote",
                        messageStage = WorkbookStage.REVIEW,
                    )
                }
                refreshAnki()
            }
        }
    }

    // ---------- Tocar una palabra o una gramática ----------

    private var lookupJob: Job? = null

    /** Lo que llega tarde no reabre la ventana si ya la cerraste. */
    private fun show(l: WorkbookLookup) = _state.update { if (it.lookup == null) it else it.copy(lookup = l) }

    fun closeLookup() {
        lookupJob?.cancel()
        _state.update { it.copy(lookup = null) }
    }

    /**
     * Una palabra tocada en una oración: primero el 한국어기초사전, sin IA, con Kiwi para elegir la forma de
     * esta oración (들어요 → 듣다 o 들다), como en la conversación; si no la tiene, la IA de las explicaciones.
     */
    fun lookupWord(word: String, sentence: String?) {
        val clean = word.trim { !it.isLetterOrDigit() }
        if (clean.isEmpty()) return
        lookupJob?.cancel()
        _state.update { it.copy(lookup = WorkbookLookup.Loading("Buscando «$clean»…")) }
        lookupJob = viewModelScope.launch {
            val tokens = sentence?.split(Regex("\\s+"))?.map { it.trim { ch -> !ch.isLetterOrDigit() } }.orEmpty()
            val previous = tokens.indexOf(clean).takeIf { it > 0 }?.let { tokens[it - 1] }
            val preferred = sentence?.let { c.contextLemma(clean, it) }
            val dict = withContext(Dispatchers.Default) {
                runCatching { DictionaryLookup.lookup(c.dictionary, clean, previous, preferred = preferred) }.getOrNull()
            }
            if (dict != null) {
                show(WorkbookLookup.Dict(dict, sentence))
                return@launch
            }
            val provider = c.explainProvider() ?: run {
                show(WorkbookLookup.Failed("«$clean» no está en el diccionario. Para que la IA la explique, configura Gemini, Claude o Azure en Ajustes › IA."))
                return@launch
            }
            if (c.settings.usageToday(provider.first) >= c.settings.state.value.dailyLimit(provider.first)) {
                val who = c.currentExplainOption()?.label ?: "la IA"
                show(WorkbookLookup.Failed("«$clean» no está en el diccionario y llegaste al límite diario de $who.") { lookupWord(word, sentence) })
                return@launch
            }
            try {
                val raw = provider.second.complete(CorrectionRequest(ConversationPrompts.word(clean, sentence ?: clean)))
                c.settings.registerUse(provider.first)
                show(WorkbookLookup.Ai(ConversationParser.word(raw, clean), sentence))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProviderException) {
                show(WorkbookLookup.Failed(c.explainError(e, provider.first)) { lookupWord(word, sentence) })
            } catch (e: Exception) {
                show(WorkbookLookup.Failed(e.message ?: e.javaClass.simpleName) { lookupWord(word, sentence) })
            }
        }
    }

    /**
     * Una gramática o una palabra impresa: «Más sobre esto», como en el repaso. Primero el diccionario (cómo
     * se une, ejemplos que de verdad la usan, «Escuchar»); si no lo tiene, la explicación ya guardada; si
     * tampoco, se pide a la IA una vez y queda guardada, marcada «Según la IA». Una gramática que el
     * diccionario solo tiene por partes (하도 A/V-아서/어서) sale por partes y la IA explica debajo la entera;
     * [withAi]: «Explicar también con IA» en una que el diccionario sí tiene (pedido por Jorge el 2026-12-01).
     */
    fun explainItem(label: String, isGrammar: Boolean, meaning: String?, withAi: Boolean = false) {
        val form = label.trim()
        if (form.isEmpty()) return
        lookupJob?.cancel()
        _state.update { it.copy(lookup = WorkbookLookup.Loading("Buscando «$form»…")) }
        lookupJob = viewModelScope.launch {
            val known = c.knownExplanation(form, isGrammar, meaning)
            val askAi = { explainItem(label, isGrammar, meaning, withAi = true) }
            fun explained(e: ItemExplanation, aiLoading: Boolean = false, aiNote: String? = null, retry: Boolean = false) =
                WorkbookLookup.Explained(
                    form, e, isGrammar,
                    aiLoading = aiLoading,
                    aiNote = aiNote,
                    retry = askAi.takeIf { retry },
                    askAi = askAi.takeIf { isGrammar && canAskAi(e) && !aiLoading && aiNote == null },
                )
            if (known != null && !withAi && !c.needsAi(known)) {
                show(explained(known))
                return@launch
            }
            // Con lo del diccionario a la vista, lo que pase con la IA va debajo; sin nada, en su lugar.
            fun failed(message: String, retry: Boolean): WorkbookLookup =
                if (known != null) explained(known, aiNote = message, retry = retry)
                else WorkbookLookup.Failed(message, grammar = form.takeIf { isGrammar }, retry = askAi.takeIf { retry })
            val s = c.settings.state.value
            val provider = c.explainProvider() ?: run {
                show(
                    failed(
                        if (known != null) "Para que la IA también la explique, configura Gemini, Claude o Azure en Ajustes › IA."
                        else "El diccionario no tiene «$form». Para que la IA lo explique, configura Gemini, Claude o Azure en Ajustes › IA.",
                        retry = false,
                    )
                )
                return@launch
            }
            if (c.settings.usageToday(provider.first) >= s.dailyLimit(provider.first)) {
                val who = c.currentExplainOption()?.label ?: "la IA"
                // retry = true habilita «Probar con …» para pasar al siguiente modelo registrado.
                show(failed(if (known != null) "Llegaste al límite diario de $who." else "El diccionario no tiene «$form» y llegaste al límite diario de $who.", retry = true))
                return@launch
            }
            if (known != null) show(explained(known, aiLoading = true))
            try {
                val asked = listOf(form to isGrammar)
                val raw = provider.second.complete(CorrectionRequest(c.explainPrompt(asked)))
                c.settings.registerUse(provider.first)
                c.explanations.putAll(ExplanationStore.match(asked, ExplainParser.parse(raw)))
                val found = c.knownExplanation(form, isGrammar, meaning)
                val gotAi = c.explanations.get(ExplanationStore.key(form, isGrammar)) != null
                show(if (found != null && gotAi) explained(found) else failed("La IA no devolvió esta explicación.", retry = true))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProviderException) {
                show(failed(c.explainError(e, provider.first), retry = true))
            } catch (e: Exception) {
                show(failed(e.message ?: e.javaClass.simpleName, retry = true))
            }
        }
    }

    /** «Desglosar la oración»: cómo suena y cada palabra por partes, sin IA (con Kiwi si está bajado). */
    fun breakdown(sentence: String) {
        lookupJob?.cancel()
        _state.update { it.copy(lookup = WorkbookLookup.Loading("Desglosando la oración…")) }
        lookupJob = viewModelScope.launch {
            val result = c.breakdown(sentence)
            show(if (result != null) WorkbookLookup.Breakdown(result) else WorkbookLookup.Failed("No se pudo desglosar la oración."))
        }
    }

    /** El significado de las palabras impresas: el del diccionario primero, como en el resto de la app. */
    private fun refreshVocabGloss(hints: WorkbookHints) {
        viewModelScope.launch {
            val gloss = withContext(Dispatchers.Default) {
                hints.vocab.associate { v ->
                    v.form to (runCatching { SentenceBreakdown.gloss(c.dictionary, v.form.trim()) }.getOrNull() ?: v.meaning.orEmpty())
                }
            }
            _state.update { it.copy(vocabGloss = gloss) }
        }
    }

    // ---------- Practicar correcciones ----------

    /** Se crea al practicar: abre el reconocimiento de voz y la voz del celular. */
    private var speech: KoreanSpeech? = null
    private fun speech(): KoreanSpeech = speech ?: KoreanSpeech(c.app).also { speech = it }

    /** Como en la conversación: cada corrección y cada versión más natural, dichas en voz alta. */
    fun startDrill() {
        val review = _state.value.review ?: return
        val items = WorkbookPractice.drill(review)
        if (items.isEmpty()) {
            _state.update { it.copy(message = "No hay correcciones ni versiones más naturales para practicar.", messageStage = WorkbookStage.REVIEW) }
            return
        }
        _state.update { it.copy(drill = DrillState(items), message = null, messageStage = null) }
    }

    fun drillListen() {
        val d = _state.value.drill ?: return
        val item = d.current ?: return
        val sp = speech()
        if (d.listening) {
            sp.stopListening()
            return
        }
        if (!sp.recognitionAvailable()) {
            updateDrill { it.copy(error = "Tu celular no tiene reconocimiento de voz disponible. «Escuchar» sí funciona.") }
            return
        }
        // Que el micrófono no escuche la voz del celular leyendo la oración.
        sp.stopSpeaking()
        updateDrill { it.copy(listening = true, heard = "", result = null, error = null) }
        sp.listen(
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

    /** El micrófono no tiene permiso: lo dice en la tarjeta de práctica. */
    fun drillNoMicrophone() =
        updateDrill { it.copy(error = "Sin permiso de micrófono no se puede decir. Puedes darlo en los ajustes del celular.") }

    /** Escuchar la oración corregida con la voz coreana del celular. */
    fun drillHear() {
        _state.value.drill?.current?.let { speech().say(it.target) }
    }

    fun drillNext() {
        val d = _state.value.drill ?: return
        speech?.stopListening()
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
        speech?.stopListening()
        _state.update {
            it.copy(
                drill = null,
                message = "Dijiste bien ${d.passed.size} de ${d.items.size} correcciones.",
                messageStage = WorkbookStage.REVIEW,
            )
        }
        val session = _state.value.session ?: return
        // Se guarda el mejor resultado.
        if (d.passed.isNotEmpty() && d.passed.size >= session.drillPassed) {
            val updated = session.copy(drillPassed = d.passed.size, drillTotal = d.items.size)
            _state.update { it.copy(session = updated) }
            viewModelScope.launch { saveSession(updated) }
        }
    }

    private fun updateDrill(transform: (DrillState) -> DrillState) =
        _state.update { st -> st.drill?.let { st.copy(drill = transform(it)) } ?: st }

    override fun onCleared() {
        speech?.release()
        super.onCleared()
    }

    // ---------- Tarjetas para Anki ----------

    private val miner = AnkiMiner(c)
    private var ankiJob: Job? = null

    /**
     * Arma las tarjetas de la página sin pedir nada a la IA: con lo que trajeron las pistas y la revisión, el
     * diccionario y el analizador. Marca las que ya están en Anki y preselecciona el resto según su origen.
     */
    private fun refreshAnki() {
        val st = _state.value
        val hints = st.hints ?: return
        val session = st.session ?: return
        ankiJob?.cancel()
        ankiJob = viewModelScope.launch {
            // Sin AnkiDroid no se arma nada: armarlas carga el analizador (Kiwi) en cada página.
            if (!withContext(Dispatchers.IO) { miner.droid.installed() }) {
                _state.update { it.copy(anki = AnkiState(ready = true, installed = false)) }
                return@launch
            }
            val settings = c.settings.state.value
            val source = WorkbookCards.source(settings.level, hints.unit)
            val month = YearMonth.now().toString()
            val analyzer = c.kiwi.analyzer()
            val (words, sentences) = withContext(Dispatchers.Default) {
                val page = WorkbookCards.words(hints, c.dictionary, c.catalog, analyzer, source, month)
                // Las que agregaste a mano, después de las de la página.
                val manual = session.ankiManual.mapNotNull { m ->
                    WorkbookCards.manualWord(
                        m.form, m.english, hints, st.review, c.dictionary, c.catalog, analyzer, source, month,
                        edits = session.ankiSentenceEdits,
                    )
                }
                (page + manual).distinctBy { WorkbookCards.key(it.card) } to
                    WorkbookCards.sentences(hints, st.review, session.focus, c.dictionary, analyzer, source, month, session.ankiSentenceEdits)
            }
            val permitted = miner.droid.permitted()
            val syncedCards = c.anki.status.value?.cards.orEmpty()
            val alreadyFromSnapshot = words.filter { it.card.word.trim() in syncedCards }.map { WorkbookCards.key(it.card) }
            val inAnki = session.ankiSent + alreadyFromSnapshot + miner.alreadyInAnki(words.map { it.card }, sentences.map { it.card })
            val keys = words.map { WorkbookCards.key(it.card) } + sentences.map { WorkbookCards.key(it.card) }
            val preselected = words.filter { it.preselected }.map { WorkbookCards.key(it.card) } +
                sentences.filter { it.preselected }.map { WorkbookCards.key(it.card) }
            _state.update { s ->
                // Lo que ya marcaste o desmarcaste se respeta; lo nuevo (las respuestas recién revisadas) llega con su marca.
                val before = s.anki.words.map { WorkbookCards.key(it.card) } + s.anki.sentences.map { WorkbookCards.key(it.card) }
                val kept = s.anki.selected.filter { it in keys }
                val fresh = preselected.filter { it !in before }
                s.copy(
                    anki = s.anki.copy(
                        ready = true,
                        installed = true,
                        permitted = permitted,
                        words = words,
                        sentences = sentences,
                        selected = (if (s.anki.ready) kept + fresh else preselected).toSet() - inAnki,
                        inAnki = inAnki,
                        wordDeck = settings.ankiDeck(words = true),
                        sentenceDeck = settings.ankiDeck(words = false),
                    )
                )
            }
        }
    }

    /**
     * Una palabra que la página no trajo (los verbos y adjetivos de un recuadro, como 강하다): se busca en el
     * diccionario y en las oraciones de la página, y el significado en inglés se le pide a la IA de las
     * explicaciones (sin ella, va sin él). Si no aparece en el diccionario ni en el estándar, frena y pide
     * confirmación ([allowUnverified]) antes de llamar a la IA o sumarla a las tarjetas.
     */
    fun addManualWord(text: String, allowUnverified: Boolean = false) {
        val st = _state.value
        val hints = st.hints ?: return
        if (st.session == null || st.anki.adding != null) return
        val typed = text.trim()
        if (typed.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(anki = it.anki.copy(adding = "Buscando «$typed»…", manualWarning = null), message = null, messageStage = null) }
            val settings = c.settings.state.value
            val analyzer = c.kiwi.analyzer()
            val proposal = withContext(Dispatchers.Default) {
                WorkbookCards.manualWord(
                    typed, "", hints, _state.value.review, c.dictionary, c.catalog, analyzer,
                    WorkbookCards.source(settings.level, hints.unit), YearMonth.now().toString(),
                    edits = _state.value.session?.ankiSentenceEdits.orEmpty(),
                )
            }
            if (proposal == null) {
                _state.update { it.copy(anki = it.anki.copy(adding = null)) }
                return@launch
            }
            val form = proposal.card.word
            val key = WorkbookCards.key(proposal.card)
            if (_state.value.anki.words.any { WorkbookCards.key(it.card) == key }) {
                _state.update {
                    val a = it.anki
                    it.copy(
                        anki = a.copy(adding = null, selected = if (key in a.inAnki) a.selected else a.selected + key),
                        message = "«$form» ya está en la lista.",
                        messageStage = null,
                    )
                }
                return@launch
            }
            if (!proposal.verified && !allowUnverified) {
                val check = withContext(Dispatchers.Default) {
                    LexicalIntegrity.checkWord(form, c.dictionary, c.catalog, c.soundAlike)
                }
                _state.update { it.copy(anki = it.anki.copy(adding = null, manualWarning = check)) }
                return@launch
            }
            _state.update { it.copy(anki = it.anki.copy(adding = "Buscando el significado de «$form» en inglés…")) }
            val (english, note) = englishMeaning(form, proposal.card.sentence)
            val current = _state.value.session ?: return@launch
            val updated = current.copy(ankiManual = (current.ankiManual + ManualWord(form, english)).distinctBy { it.form })
            saveSession(updated)
            _state.update { it.copy(session = updated, anki = it.anki.copy(adding = null, manualWarning = null), message = note, messageStage = null) }
            refreshAnki()
        }
    }

    fun dismissManualWarning() = _state.update { it.copy(anki = it.anki.copy(manualWarning = null)) }

    /** El significado en inglés para la tarjeta (como las de Maru), y qué decir si no se pudo. */
    private suspend fun englishMeaning(word: String, sentence: String): Pair<String, String?> {
        val provider = c.explainProvider()
            ?: return "" to "«$word» quedó sin significado en inglés: para eso, configura Gemini o Azure en Ajustes › IA."
        if (c.settings.usageToday(provider.first) >= c.settings.state.value.dailyLimit(provider.first)) {
            return "" to "«$word» quedó sin significado en inglés: llegaste al límite diario de la IA."
        }
        return try {
            val raw = provider.second.complete(CorrectionRequest(Prompts.wordEnglish(word, sentence.ifBlank { null })))
            c.settings.registerUse(provider.first)
            val english = WorkbookParser.wordEnglish(raw)
            english to (if (english.isEmpty()) "«$word» quedó sin significado en inglés: la IA no lo dio." else null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "" to "«$word» quedó sin significado en inglés: ${e.message ?: "la IA falló"}."
        }
    }

    fun toggleAnki(key: String) = _state.update { st ->
        val a = st.anki
        if (key in a.inAnki || a.sending != null) st
        else st.copy(anki = a.copy(selected = if (key in a.selected) a.selected - key else a.selected + key))
    }

    private var sentenceEditJob: Job? = null

    /** Edita a mano una oración propuesta antes de mandarla a Anki y la guarda en la sesión. */
    fun editAnkiSentence(rawKey: String, currentKey: String, sentence: String, translation: String) {
        val cleanSentence = sentence.trim()
        if (cleanSentence.isEmpty() || _state.value.anki.sending != null) return
        val cleanTranslation = translation.trim()
        val previous = sentenceEditJob
        sentenceEditJob = viewModelScope.launch {
            previous?.join()
            val current = _state.value.session ?: return@launch
            if (_state.value.anki.sending != null) return@launch
            val newKey = "s:" + WorkbookCards.normalized(cleanSentence)
            val updated = current.copy(ankiSentenceEdits = current.ankiSentenceEdits + (rawKey to SentenceEdit(cleanSentence, cleanTranslation)))
            saveSession(updated)
            _state.update { s ->
                val keptSelection = (s.anki.selected - currentKey) + newKey
                s.copy(session = updated, anki = s.anki.copy(selected = keptSelection))
            }
            refreshAnki()
        }
    }

    /** Quita la edición manual de una oración para volver al texto original de la página o revisión. */
    fun resetAnkiSentence(rawKey: String, currentKey: String) {
        if (_state.value.anki.sending != null) return
        val previous = sentenceEditJob
        sentenceEditJob = viewModelScope.launch {
            previous?.join()
            val current = _state.value.session ?: return@launch
            if (_state.value.anki.sending != null || rawKey !in current.ankiSentenceEdits) return@launch
            val updated = current.copy(ankiSentenceEdits = current.ankiSentenceEdits - rawKey)
            saveSession(updated)
            _state.update { s ->
                val keptSelection = if (currentKey in s.anki.selected) (s.anki.selected - currentKey) + rawKey else s.anki.selected
                s.copy(session = updated, anki = s.anki.copy(selected = keptSelection))
            }
            refreshAnki()
        }
    }

    /** Respuesta al pedido del permiso de AnkiDroid. */
    fun onAnkiPermission(granted: Boolean) {
        if (granted) {
            refreshAnki()
        } else {
            _state.update {
                it.copy(
                    message = "Sin ese permiso la app no puede escribir en AnkiDroid. Si lo negaste dos veces, dalo en los ajustes de Android: Apps › esta app › Permisos.",
                    messageStage = null,
                )
            }
        }
    }

    /** Los mazos de Anki. Vacío o igual al de tu nivel = el de tu nivel (sigue a tu nivel si lo cambias). */
    fun setAnkiDecks(words: String, sentences: String) {
        c.settings.update { s ->
            val base = s.copy(ankiWordDeck = "", ankiSentenceDeck = "")
            val w = words.trim().trim(':').trim()
            val t = sentences.trim().trim(':').trim()
            s.copy(
                ankiWordDeck = if (w.isEmpty() || w == base.ankiDeck(words = true)) "" else w,
                ankiSentenceDeck = if (t.isEmpty() || t == base.ankiDeck(words = false)) "" else t,
            )
        }
        val s = c.settings.state.value
        _state.update { it.copy(anki = it.anki.copy(wordDeck = s.ankiDeck(words = true), sentenceDeck = s.ankiDeck(words = false))) }
    }

    fun dismissMissingTypes() = _state.update { it.copy(anki = it.anki.copy(missingTypes = emptyList())) }

    /** Manda lo marcado. [createMissing]: crear los tipos de nota de Maru si AnkiDroid no los tiene. */
    fun sendToAnki(createMissing: Boolean = false) {
        val a = _state.value.anki
        if (a.sending != null) return
        val words = a.words.map { it.card }.filter { WorkbookCards.key(it).let { k -> k in a.selected && k !in a.inAnki } }
        val sentences = a.sentences.map { it.card }.filter { WorkbookCards.key(it).let { k -> k in a.selected && k !in a.inAnki } }
        if (words.isEmpty() && sentences.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(anki = it.anki.copy(sending = "Preparando…", missingTypes = emptyList()), message = null, messageStage = null) }
            try {
                val outcome = miner.send(words, sentences, a.wordDeck, a.sentenceDeck, createMissing) { step ->
                    _state.update { it.copy(anki = it.anki.copy(sending = step)) }
                }
                when (outcome) {
                    is AnkiMiner.Outcome.MissingTypes ->
                        _state.update { it.copy(anki = it.anki.copy(sending = null, missingTypes = outcome.names)) }
                    is AnkiMiner.Outcome.Sent -> {
                        val session = _state.value.session
                        if (session != null && outcome.keys.isNotEmpty()) {
                            val updated = session.copy(ankiSent = session.ankiSent + outcome.keys)
                            saveSession(updated)
                            _state.update { it.copy(session = updated) }
                        }
                        _state.update {
                            it.copy(
                                anki = it.anki.copy(
                                    sending = null,
                                    sent = it.anki.sent || outcome.words + outcome.sentences > 0,
                                    inAnki = it.anki.inAnki + outcome.keys,
                                    selected = it.anki.selected - outcome.keys,
                                ),
                                message = outcome.message,
                                messageStage = null,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        anki = it.anki.copy(sending = null),
                        message = "No se pudo mandar a AnkiDroid: ${e.message ?: e.javaClass.simpleName}",
                        messageStage = null,
                    )
                }
            }
        }
    }

    fun delete(onDone: () -> Unit) {
        // Primero se corta el pedido a la IA: antes, su respuesta llegaba después de borrar, metía el
        // vocabulario de la página en tu lista y la página borrada volvía a aparecer.
        deleted = true
        requestJob?.cancel()
        viewModelScope.launch {
            c.workbook.delete(sessionId)
            onDone()
        }
    }

    /** Foto guardada de la sesión, o null si no hay o ya no está en este celular. */
    fun photoFile(name: String?): File? =
        name?.let { n -> _state.value.session?.let { c.workbook.file(it.id, n) } }?.takeIf { it.exists() }

    /** Fotos existentes en este celular, en el orden en que se agregaron. */
    fun photoFiles(names: List<String>): List<Pair<String, File>> {
        val session = _state.value.session ?: return emptyList()
        return names.mapNotNull { name ->
            c.workbook.file(session.id, name).takeIf { it.exists() }?.let { name to it }
        }
    }
}
