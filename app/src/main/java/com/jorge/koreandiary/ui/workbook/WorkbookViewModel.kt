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
import com.jorge.koreandiary.ai.ReviewStatus
import com.jorge.koreandiary.ai.WorkbookHints
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.ai.WorkbookReview
import com.jorge.koreandiary.anki.AnkiCase
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiSends
import com.jorge.koreandiary.anki.SentenceEdit
import com.jorge.koreandiary.anki.SentenceProposal
import com.jorge.koreandiary.anki.WordEdit
import com.jorge.koreandiary.anki.WordProposal
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.anki.casesOf
import com.jorge.koreandiary.conversation.ConversationParser
import com.jorge.koreandiary.conversation.ConversationPrompts
import com.jorge.koreandiary.conversation.Drill
import com.jorge.koreandiary.conversation.DrillResult
import com.jorge.koreandiary.conversation.WordGloss
import com.jorge.koreandiary.data.ExplanationStore
import com.jorge.koreandiary.data.ItemSource
import com.jorge.koreandiary.data.RecordedReview
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.data.standard.GrammarKeys
import com.jorge.koreandiary.dictionary.DictionaryLookup
import com.jorge.koreandiary.dictionary.LexicalIntegrity
import com.jorge.koreandiary.dictionary.SentenceBreakdown
import com.jorge.koreandiary.dictionary.WordLookupResult
import com.jorge.koreandiary.dictionary.WordSense
import com.jorge.koreandiary.settings.AiTask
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.YearMonth
import java.util.concurrent.ConcurrentHashMap

/**
 * Paso del workbook: pistas de la página, revisión del paso 2, revisión directa de una página ya resuelta o el resumen de
 * una página que hiciste en un chat ([CHAT]: solo se pega, no se pide desde aquí).
 */
enum class WorkbookStage { HINTS, REVIEW, DIRECT, CHAT }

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
    /** Gramáticas de la página que no están ni en el estándar ni en el diccionario: se marcan, no se bloquean. */
    val unverifiedGrammar: Set<String> = emptySet(),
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
    /** Ítems calificados por esta sesión en FSRS (panel «Repasado · N» en Paso 2). */
    val reviews: List<RecordedReview> = emptyList(),
    /** De [reviews], las gramáticas nuevas que no aparecen en el diccionario. */
    val unverifiedReviews: Set<String> = emptySet(),
    /** True cuando esta sesión tiene eventos etiquetados con `originPage = wb:<id>` y admite reemplazo FSRS. */
    val canReplaceReview: Boolean = false,
    /** Casilla opcional en Paso 2: reemplazar el repaso FSRS anterior de esta sesión (p. ej. foto borrosa). */
    val replaceReview: Boolean = false,
    /** Se incrementa al rotar una foto para forzar recarga de miniatura/zoom en pantalla. */
    val photoVersion: Int = 0,
    /** Aviso breve flotante (p. ej. al agregar una palabra a Anki desde el diccionario de un ejercicio). */
    val quickNotice: String? = null,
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
    /** De las palabras que ya están en Anki, lo que les falta ahí: otro significado, u otra palabra que se escribe igual (D-24). */
    val cases: Map<String, AnkiCase> = emptyMap(),
    /** En qué va o cómo terminó lo que pediste con los botones de esa palabra: su clave y el texto. */
    val caseNote: Pair<String, String>? = null,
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
    /** Formas agregadas manualmente (`session.ankiManual`) para permitir quitarlas. */
    val manualForms: Set<String> = emptySet(),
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
        // Se mira antes de leer la sesión: si el pedido termina mientras se lee, igual se vuelve a leer.
        val running = requests[sessionId]
        loadJob = viewModelScope.launch { loadSession() }
        viewModelScope.launch {
            loadJob.join()
            if (running != null) follow(running)
            showOutcome()
        }
        viewModelScope.launch {
            loadJob.join()
            c.ankiSends.all.map { it[sendId] }.distinctUntilChanged().collect { send -> send?.let(::showSend) }
        }
        viewModelScope.launch {
            c.study.observeWorkbookReviews(sessionId).collect { list ->
                _state.update { it.copy(reviews = list, canReplaceReview = it.canReplaceReview || list.isNotEmpty()) }
                val unverified = c.study.unverifiedNewGrammar(list)
                _state.update { it.copy(unverifiedReviews = unverified) }
            }
        }
    }

    /** Lee la sesión del disco y la muestra: al abrir, y otra vez si la IA terminó mientras no estabas. */
    private suspend fun loadSession() {
        val session = c.workbook.load(sessionId) ?: return
        var parseWarning: String? = null
        val direct = if (session.directReview && session.reviewRaw != null) {
            runCatching { WorkbookParser.parseDirectReview(session.reviewRaw) }
                .onFailure { parseWarning = "No se pudo leer la revisión guardada: revisa otra vez para regenerarla." }
                .getOrNull()
        } else null
        val hints = direct?.hints ?: session.hintsRaw?.let { raw ->
            runCatching { WorkbookParser.parseHints(raw) }
                .onFailure { parseWarning = "No se pudieron leer las pistas guardadas: pide pistas otra vez si falta contenido." }
                .getOrNull()
        }
        val review = direct?.review ?: if (session.directReview) null else session.reviewRaw?.let { raw ->
            runCatching { WorkbookParser.parseReview(raw) }
                .onFailure {
                    parseWarning = parseWarning ?: "No se pudo leer la revisión guardada: revisa otra vez para regenerarla."
                }
                .getOrNull()
        }
        val savedPaste = session.awaitingPaste?.let { runCatching { WorkbookStage.valueOf(it) }.getOrNull() }
        val inChat = savedPaste == WorkbookStage.CHAT
        val myGrammar = c.study.allGrammarPoints()
        val hasOriginEvents = c.study.hasWorkbookEvents(sessionId)
        _state.update {
            it.copy(
                session = session,
                hints = hints,
                review = review,
                provider = if (savedPaste != null && !inChat) ProviderId.SHARE else it.provider,
                awaitingPaste = savedPaste,
                myGrammar = myGrammar,
                canReplaceReview = hasOriginEvents,
                // Con pistas o revisión directa ya pedidas, o en un chat, la de esa vez; si no, la última que practicaste.
                focus = if (hints != null || review != null || inChat) session.focus else defaultFocus(myGrammar),
                message = parseWarning ?: it.message,
                messageStage = if (parseWarning != null) (if (session.directReview) WorkbookStage.DIRECT else WorkbookStage.HINTS) else it.messageStage,
            )
        }
        hints?.let {
            refreshPageGrammar(it)
            refreshVocabGloss(it)
        }
        refreshAnki()
    }

    /** Guarda o limpia la etiqueta corta de la sesión (p. ej. «4A pág. 84»). */
    fun setTitle(title: String) {
        val clean = title.trim()
        viewModelScope.launch {
            updateSession { it.copy(title = clean) }
        }
    }

    /** Activa o desactiva «Reemplazar el repaso anterior» en el Paso 2. */
    fun setReplaceReview(replace: Boolean) = _state.update { it.copy(replaceReview = replace) }

    /** Borra un borrador vacío («sin foto») al salir hacia atrás para no llenar la lista de entradas vacías. */
    fun deleteIfEmptyDraft() {
        val session = _state.value.session ?: return
        if (deleted || _state.value.busy != null || requestActive) return
        if (!session.isEmptyDraft) return
        deleted = true
        c.appScope.launch { c.workbook.delete(sessionId) }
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
        val unverified = c.study.unverifiedGrammar(hints.grammar.map { it.form }.filter { it !in known })
        _state.update { st ->
            st.copy(
                knownGrammar = known,
                unverifiedGrammar = unverified,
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
            val myGrammar = c.study.allGrammarPoints()
            // Todas las de la lección (★) de esta página (las que ya tenías + las recién agregadas) pasan a ser las que practicas.
            val allFocusOnPage = hints.grammar.filter { it.focus }.mapNotNull { g ->
                added[g.form]?.pattern
                    ?: myGrammar.firstOrNull { gp ->
                        GrammarKeys.matches(listOf(gp.pattern) + gp.variants.split(" | "), listOf(g.form))
                    }?.pattern
            }.distinct()
            val addedFocus = chosen.filter { it.focus }.mapNotNull { added[it.form]?.pattern }.distinct()
            val lessons = if (addedFocus.isNotEmpty()) allFocusOnPage.ifEmpty { addedFocus } else emptyList()
            if (lessons.isNotEmpty()) {
                c.settings.update { it.copy(lessonGrammar = LessonContext.joinChoice(lessons)) }
                val updated = updateSession { cur -> if (cur.focus.isEmpty()) cur.copy(focus = lessons) else cur }
                if (updated != null && updated.focus == lessons) {
                    _state.update { it.copy(focus = lessons) }
                    c.driveSync.request()
                }
            }
            _state.update {
                it.copy(
                    myGrammar = myGrammar,
                    message = when (added.size) {
                        0 -> "Ya estaban en tu lista."
                        1 -> "1 gramática agregada a tu lista. El diario te la va a sugerir."
                        else -> "${added.size} gramáticas agregadas a tu lista. El diario te las va a sugerir."
                    },
                    messageStage = if (it.session?.directReview == true) WorkbookStage.DIRECT else WorkbookStage.HINTS,
                )
            }
        }
    }

    fun setProvider(id: String) {
        chosenModel = null
        _state.update { it.copy(provider = id, failed = null, alternative = null) }
    }

    fun dismissMessage() = _state.update { it.copy(message = null, messageStage = null, failed = null, alternative = null) }

    fun dismissQuickNotice() = _state.update { it.copy(quickNotice = null) }

    fun showMessage(text: String, stage: WorkbookStage? = null) =
        _state.update { it.copy(message = text, messageStage = stage) }

    /** Limpia el archivo temporal de la cámara si el usuario canceló sin tomar foto. */
    fun onCameraCancelled() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { c.workbook.captureFile(sessionId).delete() }
        }
    }

    /** Foto de la cámara o la galería. Solo la agrega al paso para permitir varias páginas antes de enviar. */
    fun onPhoto(stage: WorkbookStage, source: Uri) = onPhotos(stage, listOf(source))

    /** Agrega una o varias fotos consecutivas al paso (hasta [WorkbookStore.MAX_PHOTOS_PER_STAGE]). */
    fun onPhotos(stage: WorkbookStage, sources: List<Uri>) {
        if (sources.isEmpty()) return
        viewModelScope.launch {
            loadJob.join()
            val session = _state.value.session ?: return@launch
            val isStep1Photos = stage != WorkbookStage.REVIEW
            val current = if (isStep1Photos) session.pagePhotos else session.reviewPhotos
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
            val addedNames = mutableListOf<String>()
            try {
                val prefix = if (isStep1Photos) "pagina" else "respuestas"
                val existing = current.toMutableList()
                for (source in toImport) {
                    val name = WorkbookStore.nextPhotoName(prefix, existing)
                    val file = c.workbook.importPhoto(session.id, source, name)
                    existing += file.name
                    addedNames += file.name
                }
                val updated = updateSession { cur ->
                    val base = if (isStep1Photos) cur.pagePhotos else cur.reviewPhotos
                    val merged = (base + addedNames).distinct().take(WorkbookStore.MAX_PHOTOS_PER_STAGE)
                    if (isStep1Photos) cur.copy(pagePhotos = merged) else cur.copy(reviewPhotos = merged)
                } ?: return@launch
                val clipped = if (sources.size > remaining) {
                    "Solo se agregaron $remaining (máximo ${WorkbookStore.MAX_PHOTOS_PER_STAGE} páginas por paso)."
                } else null
                _state.update {
                    it.copy(
                        session = updated,
                        busy = null,
                        busyStage = null,
                        hintsDirty = it.hintsDirty || (stage == WorkbookStage.HINTS && !updated.directReview && it.hints != null),
                        reviewDirty = it.reviewDirty || ((stage == WorkbookStage.REVIEW || updated.directReview) && it.review != null),
                        message = clipped,
                        messageStage = if (clipped != null) stage else null,
                    )
                }
            } catch (e: CancellationException) {
                addedNames.forEach { runCatching { c.workbook.removePhoto(session.id, it) } }
                throw e
            } catch (e: Exception) {
                addedNames.forEach { runCatching { c.workbook.removePhoto(session.id, it) } }
                _state.update {
                    it.copy(
                        busy = null,
                        busyStage = null,
                        message = "No se pudo guardar la foto: ${e.message}",
                        messageStage = stage,
                    )
                }
            } finally {
                withContext(Dispatchers.IO) { runCatching { c.workbook.captureFile(session.id).delete() } }
            }
        }
    }

    /** Quita una foto agregada por error o movida antes de enviarla a la IA. */
    fun removePhoto(stage: WorkbookStage, name: String) {
        if (requestActive || _state.value.busy != null) return
        val isStep1Photos = stage != WorkbookStage.REVIEW
        viewModelScope.launch {
            val updated = updateSession { cur ->
                if (isStep1Photos) cur.copy(pagePhotos = cur.pagePhotos.filterNot { it == name })
                else cur.copy(reviewPhotos = cur.reviewPhotos.filterNot { it == name })
            } ?: return@launch
            c.workbook.removePhoto(updated.id, name)
            _state.update {
                it.copy(
                    session = updated,
                    hintsDirty = it.hintsDirty || (stage == WorkbookStage.HINTS && !updated.directReview && it.hints != null && updated.pagePhotos.isNotEmpty()),
                    reviewDirty = it.reviewDirty || ((stage == WorkbookStage.REVIEW || updated.directReview) && it.review != null && (if (isStep1Photos) updated.pagePhotos else updated.reviewPhotos).isNotEmpty()),
                )
            }
        }
    }

    /** Mueve una foto hacia la izquierda (`delta = -1`) o derecha (`delta = +1`) para fijar el orden de envío. */
    fun reorderPhoto(stage: WorkbookStage, index: Int, delta: Int) {
        if (requestActive || _state.value.busy != null) return
        val isStep1Photos = stage != WorkbookStage.REVIEW
        viewModelScope.launch {
            val updated = updateSession { cur ->
                val list = (if (isStep1Photos) cur.pagePhotos else cur.reviewPhotos).toMutableList()
                val target = index + delta
                if (index !in list.indices || target !in list.indices) return@updateSession cur
                val tmp = list[index]
                list[index] = list[target]
                list[target] = tmp
                if (isStep1Photos) cur.copy(pagePhotos = list) else cur.copy(reviewPhotos = list)
            } ?: return@launch
            _state.update {
                it.copy(
                    session = updated,
                    hintsDirty = it.hintsDirty || (stage == WorkbookStage.HINTS && !updated.directReview && it.hints != null),
                    reviewDirty = it.reviewDirty || ((stage == WorkbookStage.REVIEW || updated.directReview) && it.review != null),
                )
            }
        }
    }

    /** Rota 90° en sentido horario una foto guardada (p. ej. captura o toma de costado). */
    fun rotatePhoto(stage: WorkbookStage, name: String) {
        if (requestActive || _state.value.busy != null) return
        viewModelScope.launch {
            _state.update { it.copy(busy = "Rotando foto…", busyStage = stage, message = null, messageStage = null) }
            try {
                c.workbook.rotatePhoto(sessionId, name)
                val direct = _state.value.session?.directReview == true
                _state.update {
                    it.copy(
                        busy = null,
                        busyStage = null,
                        photoVersion = it.photoVersion + 1,
                        hintsDirty = it.hintsDirty || (stage == WorkbookStage.HINTS && !direct && it.hints != null),
                        reviewDirty = it.reviewDirty || ((stage == WorkbookStage.REVIEW || direct) && it.review != null),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        busy = null,
                        busyStage = null,
                        message = "No se pudo rotar la foto: ${e.message ?: e.javaClass.simpleName}",
                        messageStage = stage,
                    )
                }
            }
        }
    }

    /** Hay un pedido a la IA en curso para esta página, de esta pantalla o de una que ya cerraste. */
    private val requestActive: Boolean get() = requests[sessionId]?.job?.isActive == true
    @Volatile private var deleted = false
    @Volatile private var cleared = false

    /**
     * Un pedido a la IA (o una respuesta pegada) a la vez por página, y en el alcance de la app: si sales
     * mientras la IA lee la página, su respuesta igual se guarda (antes se perdía, con el pedido ya gastado).
     * Si vuelves, la pantalla nueva lo sigue ([follow]) y cuenta cómo terminó.
     */
    private fun launchRequest(stage: WorkbookStage, block: suspend () -> Unit) {
        // Guarda síncrona de reentrada: evita doble petición de visión/cuota y doble FSRS en toques rápidos.
        if (requestActive) return
        outcomes.remove(sessionId)
        val job = c.appScope.launch(Dispatchers.Main.immediate, CoroutineStart.LAZY) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        busy = null,
                        busyStage = null,
                        message = "No se pudo terminar: ${e.message ?: e.javaClass.simpleName}",
                        messageStage = stage,
                    )
                }
            }
            // Ya no hay pantalla que lo muestre: queda para cuando vuelvas.
            if (cleared) outcomes[sessionId] = _state.value.run { Outcome(message, messageStage, failed, alternative) }
        }
        val request = Request(stage, job, this)
        requests[sessionId] = request
        job.invokeOnCompletion { requests.remove(sessionId, request) }
        job.start()
    }

    /** Saliste mientras la IA leía la página y volviste: se ve en qué va y, al terminar, lo que trajo. */
    private suspend fun follow(request: Request) {
        if (request.job.isActive) {
            val there = request.screen._state.value
            _state.update { it.copy(busy = there.busy ?: "La IA sigue con esta página…", busyStage = there.busyStage ?: request.stage) }
            request.job.join()
        }
        if (!deleted) loadSession()
        _state.update { it.copy(busy = null, busyStage = null) }
    }

    /** Cómo terminó un pedido que siguió sin ti; si falló, con «Reintentar» y «Probar con …». */
    private fun showOutcome() {
        val outcome = outcomes.remove(sessionId) ?: return
        _state.update {
            it.copy(message = outcome.message, messageStage = outcome.stage, failed = outcome.failed, alternative = outcome.alternative)
        }
    }

    /** Actualización atómica en disco: nunca guarda sobre una sesión borrada ni pisa cambios concurrentes. */
    private suspend fun updateSession(transform: (WorkbookSession) -> WorkbookSession): WorkbookSession? {
        if (deleted) return null
        val saved = c.workbook.update(sessionId, transform) ?: return null
        if (!deleted) _state.update { it.copy(session = saved) }
        return saved
    }

    fun request(stage: WorkbookStage) {
        launchRequest(stage) {
            val st = _state.value
            val session = st.session ?: return@launchRequest
            val settings = c.settings.state.value
            val photoNames = if (stage == WorkbookStage.REVIEW) session.reviewPhotos else session.pagePhotos
            if (photoNames.isEmpty()) {
                _state.update { it.copy(message = "Primero toma al menos una foto.", messageStage = stage) }
                return@launchRequest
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
                return@launchRequest
            }
            val pageCount = photos.size
            val requestedFocus = st.focus
            val replaceReview = st.replaceReview
            val prompt = when (stage) {
                WorkbookStage.HINTS -> {
                    val previous = c.study.previousGrammar(settings.grammarLevelList, requestedFocus).first(LessonContext.MAX_PREVIOUS)
                    Prompts.workbookHints(settings.level, settings.standardLevel, requestedFocus, previous, pageCount = pageCount)
                }
                WorkbookStage.REVIEW -> {
                    val hints = st.hints ?: run {
                        _state.update { it.copy(message = "Primero pide las pistas de la página.", messageStage = stage) }
                        return@launchRequest
                    }
                    val lesson = _state.value.session?.focus.orEmpty().ifEmpty { hints.grammar.filter { it.focus }.map { it.form } }
                    Prompts.workbookReview(settings.level, settings.standardLevel, hints.exercises, lesson, pageCount = pageCount)
                }
                WorkbookStage.DIRECT -> {
                    Prompts.workbookDirectReview(settings.level, settings.standardLevel, requestedFocus, pageCount = pageCount)
                }
                WorkbookStage.CHAT -> return@launchRequest
            }

            if (st.provider == ProviderId.SHARE) {
                // Persistir awaitingPaste para sobrevivir si Android recrea la pantalla al volver de ChatGPT/Claude.
                updateSession { it.copy(awaitingPaste = stage.name) }
                _shareIntents.send(ShareFlow.photosIntent(c.app, prompt, photos))
                _state.update {
                    it.copy(
                        awaitingPaste = stage,
                        message = "El prompt también quedó copiado. Copia la respuesta del chat y pégala aquí.",
                        messageStage = stage,
                    )
                }
                return@launchRequest
            }
            // Leer una foto de letra impresa y a mano es lo más difícil que hace la app: va con el modelo más
            // fuerte (en Gemini, el de las explicaciones), salvo que hayas elegido otro al fallar.
            val model = currentModel()
            val api = model?.let { c.providerFor(it) } ?: run {
                _state.update { it.copy(message = "Falta configurar ese proveedor en Ajustes › IA.", messageStage = stage) }
                return@launchRequest
            }
            val limit = settings.dailyLimit(model.providerId)
            if (c.settings.usageToday(model.providerId) >= limit) {
                fail(stage, model, "Llegaste al límite diario de ${model.label} ($limit).")
                return@launchRequest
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
                handle(stage, raw, requestedFocus = requestedFocus, replaceReview = replaceReview)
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

    /**
     * Hacer la página conversando con una IA externa (D-33): el prompt para empezar o, con [summary], el que trae lo que
     * hicieron. Queda anotado que falta el resumen, con la gramática de ahora: así la página no se borra como borrador
     * vacío y al volver otro día sigue igual. Null si la página ya no existe.
     */
    suspend fun chatPrompt(summary: Boolean): String? {
        loadJob.join()
        val focus = _state.value.focus
        val settings = c.settings.state.value
        val prompt = if (summary) {
            Prompts.workbookChatSummary(settings.level, settings.standardLevel, focus)
        } else {
            // Todas: en el chat no gastan de tu clave, y con 30 la IA creía que no habías estudiado más.
            val previous = c.study.previousGrammar(settings.grammarLevelList, focus)
            Prompts.workbookChatStart(settings.level, settings.standardLevel, focus, previous)
        }
        updateSession { it.copy(awaitingPaste = WorkbookStage.CHAT.name, focus = focus) } ?: return null
        _state.update { it.copy(awaitingPaste = WorkbookStage.CHAT) }
        return prompt
    }

    fun submitPaste(raw: String, stageOverride: WorkbookStage? = null) {
        val stage = stageOverride ?: _state.value.awaitingPaste ?: return
        val requestedFocus = _state.value.focus
        val replaceReview = _state.value.replaceReview
        launchRequest(stage) {
            try {
                handle(stage, raw, requestedFocus = requestedFocus, replaceReview = replaceReview)
                _state.update { it.copy(awaitingPaste = if (it.awaitingPaste == stage) null else it.awaitingPaste) }
            } catch (e: ParseException) {
                _state.update { it.copy(message = "No se pudo leer la respuesta: ${e.message}", messageStage = stage) }
            }
        }
    }

    private suspend fun handle(
        stage: WorkbookStage,
        raw: String,
        requestedFocus: List<String> = _state.value.focus,
        replaceReview: Boolean = false,
    ) {
        if (deleted) return
        val session = _state.value.session ?: return
        when (stage) {
            WorkbookStage.HINTS -> {
                val hints = WorkbookParser.parseHints(raw)
                // Vocabulario impreso: entra a tu base como "visto", sin contar como repaso.
                val added = c.study.registerSeenWords(hints.vocab)
                val detectedFocus = hints.grammar.filter { it.focus }.map { it.form }.distinct()
                val updated = updateSession { cur ->
                    cur.copy(
                        hintsRaw = raw,
                        focus = requestedFocus,
                        vocabAdded = cur.vocabAdded + added,
                        exerciseCount = hints.exercises.size,
                        unit = hints.unit,
                        detectedFocus = detectedFocus,
                        awaitingPaste = if (cur.awaitingPaste == WorkbookStage.HINTS.name) null else cur.awaitingPaste,
                    )
                } ?: return
                c.driveSync.request()
                val vocabNote = seenNote(added)
                val grammarNote = if (hints.grammar.isNotEmpty()) " Elige qué gramática agregar a tu lista." else ""
                val exercisesNote = if (hints.exercises.isEmpty()) "Página sin ejercicios." else "${hints.exercises.size} ejercicios con pistas."
                _state.update {
                    it.copy(
                        session = updated,
                        hints = hints,
                        busy = null,
                        busyStage = null,
                        hintsDirty = false,
                        awaitingPaste = if (it.awaitingPaste == WorkbookStage.HINTS) null else it.awaitingPaste,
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
                val ok = review.items.count { it.status == ReviewStatus.OK }
                val hasOriginEvents = c.study.hasWorkbookEvents(sessionId)
                // Sesiones previas a esta versión tienen eventos sin `originPage`: no se duplican si solo se re-revisan sin fotos nuevas.
                val shouldApplyFsrs = !session.fsrsApplied || hasOriginEvents || replaceReview || _state.value.reviewDirty
                var fsrsNote = ""
                var appliedFsrs = false
                var reviewedDelta = 0
                if (shouldApplyFsrs) {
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
                    val usage = c.study.applyWorkbookUsage(
                        sessionId = sessionId,
                        used = review.used + extra,
                        suggested = suggested,
                        now = System.currentTimeMillis(),
                        replaceReview = replaceReview && hasOriginEvents,
                        protectedWords = hints?.vocab?.map { it.form.trim() }?.toSet().orEmpty(),
                        protectedGrammar = hints?.grammar?.map { it.form.trim() }?.toSet().orEmpty(),
                    )
                    appliedFsrs = true
                    reviewedDelta = usage.reviewed
                    val prefix = if (replaceReview && hasOriginEvents) " Repaso reemplazado:" else ""
                    val pendingNote = when (usage.pending) {
                        0 -> ""
                        1 -> " 1 palabra quedó en «Por revisar»."
                        else -> " ${usage.pending} palabras quedaron en «Por revisar»."
                    }
                    val kiwiNote = when (extra.size) {
                        0 -> ""
                        1 -> " Kiwi encontró 1 palabra de tu lista que la IA no nombró."
                        else -> " Kiwi encontró ${extra.size} palabras de tu lista que la IA no nombró."
                    }
                    fsrsNote = if (usage.reviewed == 0 && !replaceReview && session.fsrsApplied) {
                        pendingNote
                    } else {
                        "$prefix ${usage.reviewed} ítems repasados" +
                            (if (usage.newWords + usage.newGrammar > 0) " (${usage.newWords + usage.newGrammar} nuevos)" else "") +
                            ".$pendingNote$kiwiNote"
                    }
                }
                val updated = updateSession { cur ->
                    cur.copy(
                        reviewRaw = raw,
                        fsrsApplied = cur.fsrsApplied || appliedFsrs,
                        reviewedItems = if (replaceReview && hasOriginEvents) reviewedDelta else cur.reviewedItems + reviewedDelta,
                        reviewOk = ok,
                        reviewTotal = review.items.size,
                        awaitingPaste = cur.awaitingPaste.takeUnless { it == WorkbookStage.REVIEW.name || it == WorkbookStage.CHAT.name },
                    )
                } ?: return
                _state.update {
                    it.copy(
                        session = updated,
                        review = review,
                        busy = null,
                        busyStage = null,
                        reviewDirty = false,
                        replaceReview = false,
                        canReplaceReview = it.canReplaceReview || appliedFsrs,
                        awaitingPaste = it.awaitingPaste.takeUnless { p -> p == WorkbookStage.REVIEW || p == WorkbookStage.CHAT },
                        message = "$ok de ${review.items.size} respuestas bien.$fsrsNote",
                        messageStage = WorkbookStage.REVIEW,
                    )
                }
                refreshAnki()
            }
            WorkbookStage.DIRECT, WorkbookStage.CHAT -> {
                val fromChat = stage == WorkbookStage.CHAT
                val direct = WorkbookParser.parseDirectReview(raw, fromChat)
                val hints = direct.hints
                val review = direct.review
                // Vocabulario impreso: entra a tu base como "visto", sin contar como repaso.
                val added = c.study.registerSeenWords(hints.vocab)
                val detectedFocus = hints.grammar.filter { it.focus }.map { it.form }.distinct()
                val ok = review.items.count { it.status == ReviewStatus.OK }
                val hasOriginEvents = c.study.hasWorkbookEvents(sessionId)
                val shouldApplyFsrs = !session.fsrsApplied || hasOriginEvents || replaceReview || _state.value.reviewDirty
                var fsrsNote = ""
                var appliedFsrs = false
                var reviewedDelta = 0
                if (shouldApplyFsrs) {
                    // Sin pistas de la app: solo lo impreso en la página (y, si la hiciste en un chat, lo que te dio
                    // ese chat) cuenta como visto/sugerido ("Hard"); lo que recordaste por tu cuenta, como recuerdo libre ("Good").
                    val suggested = c.study.annotate(
                        grammar = hints.grammar.map { it.form },
                        words = hints.vocab.map { it.form to "" },
                    ).mapNotNull { it.ref }.toSet()
                    val analyzer = c.kiwi.analyzer()
                    val extra = if (analyzer == null) emptyList() else {
                        c.study.usedByAnalyzer(WorkbookPractice.cleanSentences(review), review.used, analyzer, c.dictionary)
                    }
                    val usage = c.study.applyWorkbookUsage(
                        sessionId = sessionId,
                        used = review.used + extra,
                        suggested = suggested,
                        now = System.currentTimeMillis(),
                        replaceReview = replaceReview && hasOriginEvents,
                        protectedWords = hints.vocab.map { it.form.trim() }.toSet(),
                        protectedGrammar = hints.grammar.map { it.form.trim() }.toSet(),
                        helpedIndices = direct.helped,
                    )
                    appliedFsrs = true
                    reviewedDelta = usage.reviewed
                    val prefix = if (replaceReview && hasOriginEvents) " Repaso reemplazado:" else ""
                    val pendingNote = when (usage.pending) {
                        0 -> ""
                        1 -> " 1 palabra quedó en «Por revisar»."
                        else -> " ${usage.pending} palabras quedaron en «Por revisar»."
                    }
                    val kiwiNote = when (extra.size) {
                        0 -> ""
                        1 -> " Kiwi encontró 1 palabra de tu lista que la IA no nombró."
                        else -> " Kiwi encontró ${extra.size} palabras de tu lista que la IA no nombró."
                    }
                    fsrsNote = if (usage.reviewed == 0 && !replaceReview && session.fsrsApplied) {
                        pendingNote
                    } else {
                        "$prefix ${usage.reviewed} ítems repasados" +
                            (if (usage.newWords + usage.newGrammar > 0) " (${usage.newWords + usage.newGrammar} nuevos)" else "") +
                            ".$pendingNote$kiwiNote"
                    }
                }
                val updated = updateSession { cur ->
                    cur.copy(
                        directReview = true,
                        fromChat = fromChat,
                        hintsRaw = null,
                        reviewRaw = raw,
                        focus = requestedFocus,
                        vocabAdded = cur.vocabAdded + added,
                        exerciseCount = hints.exercises.size,
                        unit = hints.unit,
                        detectedFocus = detectedFocus,
                        fsrsApplied = cur.fsrsApplied || appliedFsrs,
                        reviewedItems = if (replaceReview && hasOriginEvents) reviewedDelta else cur.reviewedItems + reviewedDelta,
                        reviewOk = ok,
                        reviewTotal = review.items.size,
                        awaitingPaste = cur.awaitingPaste.takeUnless { it == WorkbookStage.DIRECT.name || it == WorkbookStage.CHAT.name },
                    )
                } ?: return
                c.driveSync.request()
                val vocabNote = seenNote(added)
                _state.update {
                    it.copy(
                        session = updated,
                        hints = hints,
                        review = review,
                        busy = null,
                        busyStage = null,
                        hintsDirty = false,
                        reviewDirty = false,
                        replaceReview = false,
                        canReplaceReview = it.canReplaceReview || appliedFsrs,
                        awaitingPaste = it.awaitingPaste.takeUnless { p -> p == WorkbookStage.DIRECT || p == WorkbookStage.CHAT },
                        message = "$ok de ${review.items.size} respuestas bien.$fsrsNote$vocabNote",
                        messageStage = stage,
                    )
                }
                refreshPageGrammar(hints)
                refreshVocabGloss(hints)
                refreshAnki()
            }
        }
    }

    private fun seenNote(added: Int): String = when (added) {
        0 -> ""
        1 -> " 1 palabra de la página pasó a tu vocabulario."
        else -> " $added palabras de la página pasaron a tu vocabulario."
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
    fun lookupWord(word: String, sentence: String?, occurrenceIndex: Int = 0) {
        val clean = word.trim { !it.isLetterOrDigit() }
        if (clean.isEmpty()) return
        lookupJob?.cancel()
        _state.update { it.copy(lookup = WorkbookLookup.Loading("Buscando «$clean»…")) }
        lookupJob = viewModelScope.launch {
            val tokens = sentence?.split(Regex("\\s+"))?.map { it.trim { ch -> !ch.isLetterOrDigit() } }.orEmpty()
            val matches = tokens.indices.filter { tokens[it] == clean }
            val matchIdx = matches.getOrNull(occurrenceIndex) ?: matches.firstOrNull()
            val previous = matchIdx?.takeIf { it > 0 }?.let { tokens[it - 1] }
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

    /** El significado de las palabras impresas: el del diccionario primero, como en el resto de la app, y el mismo que su tarjeta. */
    private fun refreshVocabGloss(hints: WorkbookHints) {
        viewModelScope.launch {
            val gloss = withContext(Dispatchers.Default) {
                hints.vocab.associate { v ->
                    // Lo que dijo la IA elige entre los del diccionario (D-22); si no está, va lo suyo (D-23).
                    v.form to (runCatching { WordSense.of(c.dictionary, v.form.trim(), v.kind, v.meaning, inSentence = true)?.gloss }.getOrNull() ?: v.meaning.orEmpty())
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
            val stage = if (_state.value.session?.directReview == true) WorkbookStage.DIRECT else WorkbookStage.REVIEW
            _state.update { it.copy(message = "No hay correcciones ni versiones más naturales para practicar.", messageStage = stage) }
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
        val drillStage = if (_state.value.session?.directReview == true) WorkbookStage.DIRECT else WorkbookStage.REVIEW
        _state.update {
            it.copy(
                drill = null,
                message = "Dijiste bien ${d.passed.size} de ${d.items.size} correcciones.",
                messageStage = drillStage,
            )
        }
        val session = _state.value.session ?: return
        // Se guarda el mejor resultado.
        if (d.passed.isNotEmpty() && d.passed.size >= session.drillPassed) {
            viewModelScope.launch {
                updateSession { cur ->
                    if (d.passed.size >= cur.drillPassed) cur.copy(drillPassed = d.passed.size, drillTotal = d.items.size)
                    else cur
                }
            }
        }
    }

    private fun updateDrill(transform: (DrillState) -> DrillState) =
        _state.update { st -> st.drill?.let { st.copy(drill = transform(it)) } ?: st }

    override fun onCleared() {
        cleared = true
        speech?.release()
        super.onCleared()
    }

    // ---------- Tarjetas para Anki ----------

    private var ankiJob: Job? = null
    private val sendId = "wb:$sessionId"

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
            if (!withContext(Dispatchers.IO) { c.anki.isInstalled() }) {
                _state.update { it.copy(anki = AnkiState(ready = true, installed = false)) }
                return@launch
            }
            val settings = c.settings.state.value
            val source = WorkbookCards.source(settings.level, hints.unit)
            val month = YearMonth.now().toString()
            val analyzer = c.kiwi.analyzer()
            val (words, sentences) = withContext(Dispatchers.Default) {
                val page = WorkbookCards.words(
                    hints, c.dictionary, c.catalog, analyzer, source, month,
                    edits = session.ankiSentenceEdits,
                    wordEdits = session.ankiWordEdits,
                )
                // Las que agregaste a mano, después de las de la página.
                val manual = session.ankiManual.mapNotNull { m ->
                    WorkbookCards.manualWord(
                        m.form, m.english, hints, st.review, c.dictionary, c.catalog, analyzer, source, month,
                        edits = session.ankiSentenceEdits,
                        wordEdits = session.ankiWordEdits,
                        spanish = m.spanish,
                    )
                }
                // En las oraciones, lo que significan las que agregaste o editaste tú, igual que en su tarjeta.
                val mine = session.ankiManual.filter { it.spanish.isNotBlank() }.associate { it.form to it.spanish } +
                    session.ankiWordEdits.mapNotNull { (key, edit) -> edit.spanish?.let { key.removePrefix("w:") to it } }
                (page + manual).distinctBy { WorkbookCards.key(it.card) } to
                    WorkbookCards.sentences(hints, st.review, session.focus, c.dictionary, analyzer, source, month, session.ankiSentenceEdits, mine)
            }
            val permitted = withContext(Dispatchers.IO) { !c.anki.needsPermission() }
            val syncedCards = c.anki.status.value?.cards.orEmpty()
            val alreadyFromSnapshot = words.filter { it.card.word.trim() in syncedCards }.map { WorkbookCards.key(it.card) }
            val existing = c.anki.existingKeys(words.map { it.card }, sentences.map { it.card })
            val inAnki = session.ankiSent + alreadyFromSnapshot + existing
            val cases = c.anki.casesOf(c.dictionary, words.map { it.card to it.hint })
            val keys = words.map { WorkbookCards.key(it.card) } + sentences.map { WorkbookCards.key(it.card) }
            val preselected = words.filter { it.preselected }.map { WorkbookCards.key(it.card) } +
                sentences.filter { it.preselected }.map { WorkbookCards.key(it.card) }
            val manualForms = session.ankiManual.map { it.form }.toSet()
            _state.update { s ->
                // Lo que ya marcaste o desmarcaste se respeta; lo nuevo (las respuestas recién revisadas) llega con su marca.
                val before = s.anki.words.map { WorkbookCards.key(it.card) } + s.anki.sentences.map { WorkbookCards.key(it.card) }
                val kept = s.anki.selected.filter { it in keys }
                val fresh = preselected.filter { it !in before }
                // Un envío pudo terminar mientras se armaban.
                val there = inAnki + cases.keys + s.session?.ankiSent.orEmpty()
                s.copy(
                    anki = s.anki.copy(
                        ready = true,
                        installed = true,
                        permitted = permitted,
                        words = words,
                        sentences = sentences,
                        manualForms = manualForms,
                        selected = (if (s.anki.ready) kept + fresh else preselected).toSet() - there,
                        inAnki = there,
                        cases = cases,
                        wordDeck = settings.ankiDeck(words = true),
                        sentenceDeck = settings.ankiDeck(words = false),
                    )
                )
            }
        }
    }

    /** Agrega desde el diálogo de diccionario una palabra a las tarjetas para Anki en 1 toque. */
    fun addWordFromLookup(word: String) {
        closeLookup()
        addManualWord(word, allowUnverified = false, fromLookup = true)
    }

    /**
     * Una palabra que la página no trajo (los verbos y adjetivos de un recuadro, como 강하다): se busca en el
     * diccionario y en las oraciones de la página, y qué significa ahí se le pide a la IA de las
     * explicaciones (con respaldo offline del diccionario si falla). Si no aparece en el diccionario ni en el
     * estándar, frena y pide confirmación ([allowUnverified]) antes de llamar a la IA o sumarla a las tarjetas.
     */
    fun addManualWord(text: String, allowUnverified: Boolean = false, fromLookup: Boolean = false) {
        val st = _state.value
        val hints = st.hints ?: return
        if (st.session == null || st.anki.adding != null) return
        val typed = text.trim()
        if (typed.isEmpty()) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    anki = it.anki.copy(adding = "Buscando «$typed»…", manualWarning = null),
                    message = null,
                    messageStage = null,
                    quickNotice = if (fromLookup) "Agregando «$typed» a tarjetas para Anki…" else null,
                )
            }
            val settings = c.settings.state.value
            val analyzer = c.kiwi.analyzer()
            val proposal = withContext(Dispatchers.Default) {
                WorkbookCards.manualWord(
                    typed, "", hints, _state.value.review, c.dictionary, c.catalog, analyzer,
                    WorkbookCards.source(settings.level, hints.unit), YearMonth.now().toString(),
                    edits = _state.value.session?.ankiSentenceEdits.orEmpty(),
                    wordEdits = _state.value.session?.ankiWordEdits.orEmpty(),
                )
            }
            if (proposal == null) {
                _state.update { it.copy(anki = it.anki.copy(adding = null), quickNotice = null) }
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
                        quickNotice = if (fromLookup) "«$form» ya está en tus tarjetas para Anki." else null,
                    )
                }
                return@launch
            }
            if (!proposal.verified && !allowUnverified) {
                val check = withContext(Dispatchers.Default) {
                    LexicalIntegrity.checkWord(form, c.dictionary, c.catalog, c.soundAlike)
                }
                _state.update {
                    it.copy(
                        anki = it.anki.copy(adding = null, manualWarning = check),
                        quickNotice = if (fromLookup) "«$form» no aparece en el diccionario: revisa el aviso abajo en Tarjetas para Anki." else null,
                    )
                }
                return@launch
            }
            _state.update {
                it.copy(
                    anki = it.anki.copy(adding = "Buscando el significado de «$form»…"),
                    quickNotice = if (fromLookup) "Buscando significado de «$form» para Anki…" else null,
                )
            }
            val (english, spanish, note) = meaningOf(form, proposal.card.sentence, offline = proposal.card.meaningEn)
            val updated = updateSession { cur ->
                cur.copy(ankiManual = (cur.ankiManual + ManualWord(form, english, spanish)).distinctBy { it.form })
            } ?: return@launch
            val doneMessage = note ?: "«$form» agregada a tarjetas para Anki."
            _state.update {
                it.copy(
                    session = updated,
                    anki = it.anki.copy(adding = null, manualWarning = null),
                    message = doneMessage,
                    messageStage = null,
                    quickNotice = if (fromLookup) doneMessage else null,
                )
            }
            refreshAnki()
        }
    }

    /** Quita una palabra agregada manualmente antes de mandarla a Anki. */
    fun removeManualWord(form: String) {
        if (_state.value.anki.sending != null) return
        val clean = form.trim()
        if (clean.isEmpty()) return
        val wordKey = "w:$clean"
        viewModelScope.launch {
            val updated = updateSession { cur ->
                cur.copy(
                    ankiManual = cur.ankiManual.filterNot { it.form == clean },
                    ankiWordEdits = cur.ankiWordEdits - wordKey,
                )
            } ?: return@launch
            _state.update { s ->
                s.copy(session = updated, anki = s.anki.copy(selected = s.anki.selected - wordKey))
            }
            refreshAnki()
        }
    }

    fun dismissManualWarning() = _state.update { it.copy(anki = it.anki.copy(manualWarning = null)) }

    /**
     * Qué significa la palabra en [sentence], según la IA: en inglés (para la tarjeta, como las de Maru) y en español (para
     * elegir el del diccionario, D-23; vacío sin oración o sin IA), y qué avisar. El inglés tiene respaldo offline:
     * [offline], el del diccionario (`verb_en.tsv`) para la misma palabra que eligió la tarjeta entre las que se escriben igual.
     */
    private suspend fun meaningOf(word: String, sentence: String, offline: String): Triple<String, String, String?> {
        fun without(reason: String) =
            if (offline.isNotEmpty()) Triple(offline, "", null) else Triple("", "", "«$word» quedó sin significado en inglés: $reason")
        val provider = c.explainProvider() ?: return without("para eso, configura Gemini, Claude o Azure en Ajustes › IA.")
        if (c.settings.usageToday(provider.first) >= c.settings.state.value.dailyLimit(provider.first)) {
            return without("llegaste al límite diario de la IA.")
        }
        return try {
            val raw = provider.second.complete(CorrectionRequest(Prompts.wordMeaning(word, sentence.ifBlank { null }), task = AiTask.MEANING))
            c.settings.registerUse(provider.first)
            val (en, es) = WorkbookParser.wordMeaning(raw)
            if (en.isBlank()) without("la IA no lo dio.").copy(second = es) else Triple(en, es, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            without("${e.message ?: "la IA falló"}.")
        }
    }

    fun toggleAnki(key: String) = _state.update { st ->
        val a = st.anki
        if (key in a.inAnki || a.sending != null) st
        else st.copy(anki = a.copy(selected = if (key in a.selected) a.selected - key else a.selected + key))
    }

    /** Marca o desmarca todas las tarjetas pendientes de una sección (palabras u oraciones). */
    fun setSectionSelected(words: Boolean, selectAll: Boolean) = _state.update { st ->
        val a = st.anki
        if (a.sending != null) return@update st
        val sectionKeys = if (words) {
            a.words.filter { it.verified }.map { WorkbookCards.key(it.card) }
        } else {
            a.sentences.map { WorkbookCards.key(it.card) }
        }.filter { it !in a.inAnki }.toSet()
        val next = if (selectAll) a.selected + sectionKeys else a.selected - sectionKeys
        st.copy(anki = a.copy(selected = next))
    }

    private var cardEditJob: Job? = null

    /** Edita los significados, la oración o su traducción en una tarjeta de palabra antes de mandarla a Anki. */
    fun editAnkiWord(wordKey: String, english: String, spanish: String, sentence: String, translation: String) {
        if (_state.value.anki.sending != null) return
        val previous = cardEditJob
        cardEditJob = viewModelScope.launch {
            previous?.join()
            if (_state.value.anki.sending != null) return@launch
            // Vacío: el que elige la app.
            val edit = WordEdit(english.trim(), sentence.trim(), translation.trim(), spanish.trim().takeIf { it.isNotEmpty() })
            val updated = updateSession { cur ->
                cur.copy(ankiWordEdits = cur.ankiWordEdits + (wordKey to edit))
            } ?: return@launch
            _state.update { it.copy(session = updated) }
            refreshAnki()
        }
    }

    /** Quita la edición manual de una tarjeta de palabra para volver a los datos originales. */
    fun resetAnkiWord(wordKey: String) {
        if (_state.value.anki.sending != null) return
        val previous = cardEditJob
        cardEditJob = viewModelScope.launch {
            previous?.join()
            if (_state.value.anki.sending != null) return@launch
            val updated = updateSession { cur ->
                if (wordKey !in cur.ankiWordEdits) cur else cur.copy(ankiWordEdits = cur.ankiWordEdits - wordKey)
            } ?: return@launch
            _state.update { it.copy(session = updated) }
            refreshAnki()
        }
    }

    /** Edita a mano una oración propuesta antes de mandarla a Anki y la guarda en la sesión. */
    fun editAnkiSentence(rawKey: String, currentKey: String, sentence: String, translation: String) {
        val cleanSentence = sentence.trim()
        if (cleanSentence.isEmpty() || _state.value.anki.sending != null) return
        val cleanTranslation = translation.trim()
        val previous = cardEditJob
        cardEditJob = viewModelScope.launch {
            previous?.join()
            if (_state.value.anki.sending != null) return@launch
            val newKey = "s:" + WorkbookCards.normalized(cleanSentence)
            val updated = updateSession { cur ->
                cur.copy(ankiSentenceEdits = cur.ankiSentenceEdits + (rawKey to SentenceEdit(cleanSentence, cleanTranslation)))
            } ?: return@launch
            _state.update { s ->
                val keptSelection = if (currentKey in s.anki.selected) (s.anki.selected - currentKey) + newKey else s.anki.selected
                s.copy(session = updated, anki = s.anki.copy(selected = keptSelection))
            }
            refreshAnki()
        }
    }

    /** Quita la edición manual de una oración para volver al texto original de la página o revisión. */
    fun resetAnkiSentence(rawKey: String, currentKey: String) {
        if (_state.value.anki.sending != null) return
        val previous = cardEditJob
        cardEditJob = viewModelScope.launch {
            previous?.join()
            if (_state.value.anki.sending != null) return@launch
            val updated = updateSession { cur ->
                if (rawKey !in cur.ankiSentenceEdits) cur else cur.copy(ankiSentenceEdits = cur.ankiSentenceEdits - rawKey)
            } ?: return@launch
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
            s.copy(
                ankiWordDeck = AnkiDecks.chosenDeck(words, base.ankiDeck(words = true)),
                ankiSentenceDeck = AnkiDecks.chosenDeck(sentences, base.ankiDeck(words = false)),
            )
        }
        val s = c.settings.state.value
        _state.update { it.copy(anki = it.anki.copy(wordDeck = s.ankiDeck(words = true), sentenceDeck = s.ankiDeck(words = false))) }
    }

    fun dismissMissingTypes() = _state.update { it.copy(anki = it.anki.copy(missingTypes = emptyList())) }

    /** Manda lo marcado a través de `container.anki` (mantiene a Estudio sincronizado al instante). */
    fun sendToAnki(createMissing: Boolean = false) {
        val a = _state.value.anki
        if (a.sending != null) return
        val words = a.words.map { it.card }.filter { WorkbookCards.key(it).let { k -> k in a.selected && k !in a.inAnki } }
        val sentences = a.sentences.map { it.card }.filter { WorkbookCards.key(it).let { k -> k in a.selected && k !in a.inAnki } }
        if (words.isEmpty() && sentences.isEmpty()) return
        _state.update { it.copy(anki = it.anki.copy(sending = AnkiSends.STARTING, missingTypes = emptyList()), message = null, messageStage = null) }
        c.ankiSends.batch(sendId, words, sentences, a.wordDeck, a.sentenceDeck, createMissing, ::saveSent)
    }

    /** Suma el significado de una palabra a la tarjeta que ya tienes o, con [apart], le hace la suya (D-24). */
    fun putInAnki(key: String, apart: Boolean) {
        val a = _state.value.anki
        val case = a.cases[key] ?: return
        val card = a.words.firstOrNull { WorkbookCards.key(it.card) == key }?.card ?: return
        if (a.sending != null) return
        _state.update { it.copy(anki = it.anki.copy(sending = AnkiSends.STARTING)) }
        c.ankiSends.meaning(sendId, card, case, a.wordDeck, apart, ::saveSent)
    }

    /** Lo que ya está en Anki queda anotado en la página aunque hayas salido de ella. */
    private suspend fun saveSent(keys: Set<String>) {
        c.workbook.update(sessionId) { it.copy(ankiSent = it.ankiSent + keys) }
    }

    /** El envío de esta página, que sigue aunque salgas (D-28): en qué va o cómo terminó. */
    private fun showSend(send: AnkiSends.Send) {
        val done = send.outcome
        val card = send.card
        _state.update { s ->
            val a = s.anki
            if (done == null) {
                s.copy(anki = a.copy(sending = send.step, caseNote = if (card != null) card to send.step.orEmpty() else a.caseNote))
            } else {
                val anki = a.copy(
                    sending = null,
                    sent = a.sent || done.added,
                    inAnki = a.inAnki + done.keys,
                    selected = a.selected - done.keys,
                    missingTypes = done.missingTypes,
                )
                val session = s.session?.let { it.copy(ankiSent = it.ankiSent + done.keys) }
                if (card != null) s.copy(session = session, anki = anki.copy(cases = a.cases - done.keys, caseNote = card to done.message.orEmpty()))
                else s.copy(session = session, anki = anki, message = done.message ?: s.message, messageStage = if (done.message != null) null else s.messageStage)
            }
        }
        if (done != null) c.ankiSends.seen(sendId)
    }

    fun delete(onDone: () -> Unit) {
        // Primero se corta el pedido a la IA: antes, su respuesta llegaba después de borrar, metía el
        // vocabulario de la página en tu lista y la página borrada volvía a aparecer.
        deleted = true
        requests[sessionId]?.let {
            // También en la pantalla que lo empezó, si ya la cerraste.
            it.screen.deleted = true
            it.job.cancel()
        }
        viewModelScope.launch {
            c.workbook.delete(sessionId)
            c.driveSync.request()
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

    /** Un pedido en curso y la pantalla que lo empezó (puede que ya la hayas cerrado). */
    private class Request(val stage: WorkbookStage, val job: Job, val screen: WorkbookViewModel)

    /** Cómo terminó un pedido cuando ya habías salido de la página. */
    private class Outcome(val message: String?, val stage: WorkbookStage?, val failed: WorkbookStage?, val alternative: ExplainOption?)

    companion object {
        /** Pedidos en curso por página: siguen aunque salgas de ella. */
        private val requests = ConcurrentHashMap<Long, Request>()
        /** Resultados que todavía no viste, por página. */
        private val outcomes = ConcurrentHashMap<Long, Outcome>()
    }
}
