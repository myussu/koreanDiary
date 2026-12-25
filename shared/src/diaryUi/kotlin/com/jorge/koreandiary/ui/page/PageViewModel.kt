package com.jorge.koreandiary.ui.page

import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jorge.koreandiary.ui.currentAnkiStages
import com.jorge.koreandiary.ui.endOfLocalDay
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.ai.CorrectionParser
import com.jorge.koreandiary.ai.CorrectionRequest
import com.jorge.koreandiary.ai.ExplainParser
import com.jorge.koreandiary.ai.HandwritingTranscriptionParser
import com.jorge.koreandiary.ai.HowToSayParser
import com.jorge.koreandiary.ai.HowToSayResponse
import com.jorge.koreandiary.ai.ItemExplanation
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.ProviderException
import com.jorge.koreandiary.ai.SceneSuggestionsParser
import com.jorge.koreandiary.data.AnnotatedItem
import com.jorge.koreandiary.data.ExplanationStore
import com.jorge.koreandiary.data.ItemRef
import com.jorge.koreandiary.data.RecordedReview
import com.jorge.koreandiary.data.db.Correction
import com.jorge.koreandiary.data.db.CorrectionStatus
import com.jorge.koreandiary.data.db.DiaryPage
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.PageKind
import com.jorge.koreandiary.data.db.PageStatus
import com.jorge.koreandiary.ink.InkJsonWriter
import com.jorge.koreandiary.ink.InkOps
import com.jorge.koreandiary.ink.InkSerializer
import com.jorge.koreandiary.ink.HandwritingRecognizer
import com.jorge.koreandiary.ink.InkStroke
import com.jorge.koreandiary.ink.TextMatch
import com.jorge.koreandiary.mascot.MascotMood
import com.jorge.koreandiary.scene.MoodReading
import com.jorge.koreandiary.scene.PendingScene
import com.jorge.koreandiary.scene.SceneData
import com.jorge.koreandiary.scene.SceneDictionary
import com.jorge.koreandiary.scene.art.CustomDrawing
import com.jorge.koreandiary.scene.SceneElement
import com.jorge.koreandiary.scene.SceneIdea
import com.jorge.koreandiary.ink.strokesNear
import com.jorge.koreandiary.settings.AiTask
import com.jorge.koreandiary.settings.ProviderId
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/** El sistema presenta el texto y, para una página manuscrita, la hoja que se adjunta. */
data class PageShare(val prompt: String, val strokes: List<InkStroke> = emptyList(), val width: Int = 0, val height: Int = 0, val lineHeight: Float = 0f)

sealed interface Phase {
    data object Writing : Phase
    data class Busy(val message: String) : Phase
    data class Confirm(
        val text: String,
        /** Sube cuando «Releer con IA» reemplaza el texto, para refrescar el cuadro aunque el usuario haya editado algo. */
        val textVersion: Int = 0,
        /** Hay tinta manuscrita y al menos una API configurada para leer la hoja como imagen. */
        val canRereadWithAi: Boolean = false,
        /** Lectura de la hoja con la IA en curso dentro del diálogo. */
        val rereading: Boolean = false,
        /** Aviso breve si falló la lectura por imagen o si se volvió al reconocedor local. */
        val rereadNotice: String? = null,
        /** Nombre del modelo que transcribió la imagen, si el texto actual vino de la IA. */
        val aiReadLabel: String? = null,
        /** La página ya fue revisada antes: ofrece la opción explícita de reemplazar el repaso anterior. */
        val alreadyReviewed: Boolean = false,
    ) : Phase
    data object AwaitingPaste : Phase
}

/** Estado de "¿Cómo digo esto?". */
sealed interface HowTo {
    data object Idle : HowTo
    data object Asking : HowTo
    /** Sin API: el prompt se compartió con un chat; falta pegar la respuesta. */
    data object AwaitingPaste : HowTo
    data class Result(
        val response: HowToSayResponse,
        val mineTags: List<AnnotatedItem>,
        val naturalTags: List<AnnotatedItem>,
        val wordTags: List<AnnotatedItem>,
        /**
         * Cuánto se muestra: 1 = palabras, 2 = cómo unirlas, 3 = la frase. En el diario se ve todo
         * de una vez (3); en las escenas se avanza con «Más ayuda».
         */
        val shown: Int = 3,
    ) : HowTo
    data class Error(val message: String) : HowTo
}

/** Dictado de la idea en español para «¿Cómo digo?». */
data class HowToVoice(val listening: Boolean = false, val text: String = "", val error: String? = null)

/** Vibración breve para los momentos clave (como el clic de un botón físico). */
enum class Feedback { SUCCESS, FAIL, TICK }

data class SuggestionChip(
    val label: String,
    val detail: String,
    val isGrammar: Boolean,
    val isGap: Boolean = false,
    /** Escenas: una de las gramáticas nuevas de esta página (va en su propio grupo). */
    val isNew: Boolean = false,
    val ref: ItemRef? = null,
) {
    /** Clave de su explicación guardada. */
    val key: String get() = ExplanationStore.key(label, isGrammar)
}

/**
 * Tarjeta al tocar una sugerencia: lo que dice el 한국어기초사전, sin IA. Si no lo tiene, al instante
 * lo que la app ya sabe y la explicación de la IA, que se pide una sola vez y queda guardada.
 */
data class ExplainCard(
    val chip: SuggestionChip,
    val explanation: ItemExplanation? = null,
    val loading: Boolean = false,
    val note: String? = null,
    val canRetry: Boolean = false,
    /** «¿De qué partes se forma?» (palabra nativa del diccionario): lo que dijo la IA. */
    val parts: String? = null,
    val partsLoading: Boolean = false,
    /** Falló la IA al pedir las partes: sale «Reintentar» o «Probar con …». */
    val partsFailed: Boolean = false,
    /**
     * A esta tarjeta le falta la IA: no hay nada, la gramática solo está por partes en el diccionario o
     * pulsaste «Explicar también con IA». Solo entonces se avisa si la IA no la devolvió.
     */
    val wantsAi: Boolean = false,
)

data class PageUiState(
    val page: DiaryPage? = null,
    val strokes: List<InkStroke> = emptyList(),
    val suggestions: List<SuggestionChip> = emptyList(),
    /** Escenas: las gramáticas nuevas, aparte de las sugerencias. */
    val newGrammar: List<SuggestionChip> = emptyList(),
    /** Escenas: «Actualizar sugerencias» en curso. */
    val refreshing: Boolean = false,
    /** Escenas: lo que se dibuja en los bordes, en el orden en que apareció. */
    val sceneElements: List<SceneElement> = emptyList(),
    /** Escenas: el tono que leyó la IA; cambia la luz de los bordes. */
    val sceneMood: MoodReading? = null,
    /** Escenas: los dibujos nuevos (de Claude) que están en la escena. */
    val sceneCustom: List<CustomDrawing> = emptyList(),
    val phase: Phase = Phase.Writing,
    val message: String? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** Sube con cada revisión aplicada: la pantalla baja entonces a la zona de reescritura. */
    val reviewSeq: Int = 0,
    /** La página no existe en la base: la pantalla vuelve atrás. */
    val missing: Boolean = false,
)

class PageViewModel(internal val c: AppContainer, internal val pageId: Long) : ViewModel() {

    private val _state = MutableStateFlow(PageUiState())
    /** El diccionario de la escena con los dibujos de fábrica y los nuevos sumados. */
    @Volatile private var lexicon = SceneDictionary.withCustom(c.sceneDrawings.drawings())
    val state: StateFlow<PageUiState> = _state.asStateFlow()

    val corrections: StateFlow<List<Correction>> = c.diary.corrections(pageId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Números de las oraciones revisadas, para el resumen bien / corregir / más natural. */
    val sentenceNumbers: StateFlow<List<Int>> = c.diary.sentenceNumbers(pageId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Ítems registrados en el repaso (FSRS) en esta página, para verificarlos en pantalla. */
    val pageReviews: StateFlow<List<RecordedReview>> = c.study.observePageReviews(pageId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Reacción de la mascota; vuelve a "normal" sola tras unos segundos. */
    private val _mascotMood = MutableStateFlow(MascotMood.IDLE)
    val mascotMood: StateFlow<MascotMood> = _mascotMood.asStateFlow()
    private val mascotJob = AtomicReference<Job?>(null)

    private fun react(mood: MascotMood, holdMs: Long = 7_000) {
        _mascotMood.value = mood
        val next = viewModelScope.launch {
            delay(holdMs)
            _mascotMood.value = MascotMood.IDLE
        }
        mascotJob.getAndSet(next)?.cancel()
    }

    private val _howTo = MutableStateFlow<HowTo>(HowTo.Idle)
    val howTo: StateFlow<HowTo> = _howTo.asStateFlow()

    private val _explain = MutableStateFlow<ExplainCard?>(null)
    val explain: StateFlow<ExplainCard?> = _explain.asStateFlow()
    private var explainJob: Job? = null
    /** Claves pedidas en el `explainJob` en curso, para detectar si el usuario pidió otra tarjeta mientras tanto. */
    @Volatile private var explainRequestedKeys: Set<String> = emptySet()
    @Volatile private var explainRecheck = false

    private val _shareIntents = Channel<PageShare>(Channel.BUFFERED)
    val shareIntents = _shareIntents.receiveAsFlow()

    private val _feedback = Channel<Feedback>(Channel.CONFLATED)
    val feedback = _feedback.receiveAsFlow()

    @Volatile private var width = 0f
    @Volatile private var height = 0f
    @Volatile private var lineHeight = 0f
    /** La tinta guardada ya está en pantalla. Hasta entonces no se escribe tinta en la base. */
    @Volatile private var strokesLoaded = false
    private var loadingStrokes = false
    /** La lista de trazos que ya está en la base: si no cambió, guardar la página no reescribe la tinta. */
    @Volatile private var savedStrokes: List<InkStroke>? = null
    /** Último `reviewedLineCount` ya persistido en la base, para guardarlo también en `onCleared()`. */
    @Volatile private var savedReviewedLineCount = -1
    /** Recuerda el texto de cada trazo ya guardado: cada guardado convierte solo lo nuevo. */
    private val inkWriter = InkJsonWriter()
    /** Cada paso guarda los trazos y la zona revisada (insertar una línea puede moverla). */
    private data class Snapshot(val strokes: List<InkStroke>, val reviewedLines: Int)
    private val undoStack = ArrayDeque<Snapshot>()
    /** Lo deshecho, para rehacerlo. Se vacía con cualquier cambio nuevo. */
    private val redoStack = ArrayDeque<Snapshot>()
    private var saveJob: Job? = null
    private var rereadJob: Job? = null

    /**
     * «Guarda ya» para quien no puede esperar la pausa: el actualizador lo pide justo antes de
     * instalar, porque Android cierra la app al reemplazarla sin avisar a la pantalla.
     */
    private val flush: suspend () -> Unit = {
        if (!deleted) {
            dirtySince = 0L
            persist()
        }
    }

    fun onCanvasSized(w: Float, h: Float, line: Float) {
        if (w <= 0f || h <= 0f) return
        val previous = width
        width = w
        height = h
        lineHeight = line
        // La hoja mide lo mismo en vertical y en horizontal; si aun así cambia (pantalla dividida,
        // otra pantalla), se escala la tinta igual que al guardar, para que nada quede fuera.
        if (strokesLoaded && previous > 0f && abs(w - previous) > 0.5f) {
            val factor = w / previous
            _state.update { it.copy(strokes = InkOps.scale(it.strokes, factor)) }
            listOf(undoStack, redoStack).forEach { stack ->
                val scaled = stack.map { snap -> snap.copy(strokes = InkOps.scale(snap.strokes, factor)) }
                stack.clear()
                stack.addAll(scaled)
            }
        }
        tryLoadStrokes()
    }

    /**
     * Trae la tinta de la base y la arma fuera del hilo principal: una página llena son decenas de
     * miles de puntos y antes la pantalla se trababa al abrirla.
     */
    private fun tryLoadStrokes() {
        val page = _state.value.page ?: return
        if (strokesLoaded || loadingStrokes || width <= 0f) return
        loadingStrokes = true
        viewModelScope.launch {
            val json = c.diary.ink(page.id)
            val w = width
            val (read, refit) = withContext(Dispatchers.Default) {
                val strokes = InkSerializer.fromJson(json, w)
                // Páginas que quedaron con tinta fuera de la hoja al girar el celular: se achican para verse enteras.
                val fitted = InkOps.fitToWidth(strokes, w)
                (fitted ?: strokes) to (fitted != null)
            }
            // La hoja pudo cambiar de ancho mientras se leía (pantalla dividida).
            val loaded = if (abs(width - w) > 0.5f) InkOps.scale(read, width / w) else read
            // Lo que alcanzaste a escribir antes de que apareciera la tinta guardada va después de ella,
            // también en los pasos de deshacer (si no, deshacer dejaría la página en blanco).
            // Siempre, aunque ahora no quede nada de lo temprano en pantalla: si hiciste un trazo y lo
            // deshiciste antes de que cargara, «Rehacer» ponía solo ese trazo y la página se guardaba así.
            val early = _state.value.strokes
            listOf(undoStack, redoStack).forEach { stack ->
                if (stack.isEmpty()) return@forEach
                val merged = stack.map { snap -> snap.copy(strokes = loaded + snap.strokes) }
                stack.clear()
                stack.addAll(merged)
            }
            val all = if (early.isEmpty()) loaded else loaded + early
            strokesLoaded = true
            loadingStrokes = false
            _state.update { it.copy(strokes = all) }
            if (refit || early.isNotEmpty()) scheduleSave() else savedStrokes = all
            // Con lo ya leído de cada renglón guardado, esto casi nunca llama al reconocedor.
            scheduleLiveScene(delayMs = LIVE_SCENE_OPEN_DELAY_MS)
        }
    }

    /** Pone la página en pantalla con sus sugerencias, separando las gramáticas nuevas de la escena. */
    private suspend fun showPage(page: DiaryPage) {
        // Lo que sumó «Actualizar sugerencias» va primero, para que se vea.
        val chips = loadSuggestions(page)
        if (savedReviewedLineCount < 0) savedReviewedLineCount = page.reviewedLineCount
        _state.update { it.copy(page = page, suggestions = chips.filterNot { c -> c.isNew }, newGrammar = chips.filter { c -> c.isNew }) }
        if (page.kind == PageKind.SCENE) {
            // Hasta que se lea la tinta, la escena parte del texto ya confirmado (Kiwi JNI fuera de Main).
            if (lineTexts.isEmpty()) {
                val confirmed = page.confirmedText.orEmpty()
                detected = withContext(Dispatchers.Default) { lexicon.detect(confirmed, c.kiwi.loadedOrNull()) }
            }
            publishScene()
            // En una escena, Kiwi (si está bajado) mira cada palabra para que 산 de «어제 산 옷» no traiga
            // una montaña. Se carga en segundo plano y la escena se vuelve a armar cuando está.
            viewModelScope.launch {
                val analyzer = c.kiwi.analyzer() ?: return@launch
                val text = if (lineTexts.isEmpty()) _state.value.page?.confirmedText.orEmpty() else liveText()
                detected = withContext(Dispatchers.Default) { lexicon.detect(text, analyzer) }
                publishScene()
            }
        }
    }

    private suspend fun loadSuggestions(page: DiaryPage): List<SuggestionChip> {
        val refs = ItemRef.decodeList(page.suggestedItems)
        val newIds = SceneData.parse(page.sceneJson).newGrammar.toSet()
        val dao = c.database.studyDao()
        val words = dao.wordsByIds(refs.filter { it.type == ItemType.WORD }.map { it.id })
            .map { SuggestionChip(it.baseForm, listOfNotNull(it.type, it.meaning).joinToString(" · "), false, ref = ItemRef(ItemType.WORD, it.id)) }
        val grammar = dao.grammarByIds(refs.filter { it.type == ItemType.GRAMMAR }.map { it.id })
            .map { g ->
                SuggestionChip(
                    g.pattern, listOfNotNull(g.meaning, g.example).joinToString(" — ").ifEmpty { "Gramática ${g.level}" }, true,
                    ref = ItemRef(ItemType.GRAMMAR, g.id),
                )
            }
        val gaps = withContext(Dispatchers.Default) {
            refs.mapNotNull { ref ->
                when (ref.type) {
                    ItemType.STD_WORD -> c.catalog.wordById(ref.id.toInt())?.let {
                        SuggestionChip(it.word, "Posible laguna · nivel ${it.level} del estándar · ${it.type}" + (it.guide.takeIf { g -> g.isNotBlank() }?.let { g -> " · «$g»" } ?: ""), false, isGap = true, ref = ref)
                    }
                    ItemType.STD_GRAMMAR -> c.catalog.grammarById(ref.id.toInt())?.let {
                        val extra = listOf(it.category, it.meaning).filter { s -> s.isNotBlank() }.joinToString(" · ")
                        if (it.id in newIds) {
                            SuggestionChip(it.form, "Nueva para esta escena · nivel ${it.level} del estándar · $extra", true, isGap = true, isNew = true, ref = ref)
                        } else {
                            SuggestionChip(it.form, "Posible laguna · nivel ${it.level} del estándar · $extra", true, isGap = true, ref = ref)
                        }
                    }
                    else -> null
                }
            }
        }
        val chips = (words + grammar + gaps).associateBy { it.ref }
        return refs.mapNotNull(chips::get)
    }

    // ---------- Trazos ----------

    fun addStroke(stroke: InkStroke) = mutate { it + stroke }

    fun eraseAt(point: Offset) {
        val hits = strokesNear(_state.value.strokes, point, (lineHeight * 0.18f).coerceAtLeast(MIN_ERASE_RADIUS))
        if (hits.isNotEmpty()) mutate { strokes -> strokes.filterIndexed { i, _ -> i !in hits } }
    }

    fun undo() {
        val previous = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(currentSnapshot())
        restore(previous)
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(currentSnapshot())
        restore(next)
    }

    private fun currentSnapshot() = Snapshot(_state.value.strokes, _state.value.page?.reviewedLineCount ?: 0)

    private fun restore(snapshot: Snapshot) {
        _state.update {
            it.copy(
                strokes = snapshot.strokes,
                page = it.page?.copy(reviewedLineCount = snapshot.reviewedLines),
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty(),
            )
        }
        scheduleSave()
        scheduleLiveScene()
    }

    /**
     * Inserta una línea vacía en [line], como "insertar fila" en Excel: esa línea y todo lo de abajo
     * baja un renglón. Si cae dentro de la zona revisada, la zona crece para seguir cubriendo el original.
     */
    fun insertLine(line: Int) {
        if (lineHeight <= 0f) return
        val page = _state.value.page ?: return
        val shift = lineHeight
        _feedback.trySend(Feedback.TICK)
        mutate(reviewedLines = if (line < page.reviewedLineCount) page.reviewedLineCount + 1 else page.reviewedLineCount) { strokes ->
            strokes.map { s ->
                if (s.lineIndex(lineHeight) >= line) InkStroke(s.points.map { p -> p.copy(y = p.y + shift) }) else s
            }
        }
    }

    private fun mutate(
        reviewedLines: Int? = null,
        transform: (List<InkStroke>) -> List<InkStroke>,
    ) {
        val current = _state.value.strokes
        val currentReviewed = _state.value.page?.reviewedLineCount ?: 0
        undoStack.addLast(Snapshot(current, currentReviewed))
        if (undoStack.size > 60) undoStack.removeFirst()
        redoStack.clear()
        _state.update {
            it.copy(
                strokes = transform(current),
                page = if (reviewedLines != null) it.page?.copy(reviewedLineCount = reviewedLines) else it.page,
                canUndo = true,
                canRedo = false,
            )
        }
        scheduleSave()
        scheduleLiveScene()
    }

    /** Cuándo quedó el primer cambio sin guardar (0 = todo guardado). */
    @Volatile private var dirtySince = 0L

    /**
     * Guarda un rato después del último trazo, no entre letra y letra: cada guardado escribe toda la
     * tinta de la página en la base. Si no paras de escribir, igual se guarda cada [SAVE_MAX_WAIT_MS].
     * Al salir de la página o de la app se guarda en el momento ([saveNow], `onCleared`).
     */
    private fun scheduleSave() {
        val now = System.nanoTime() / 1_000_000L
        if (dirtySince == 0L) dirtySince = now
        val wait = minOf(SAVE_DELAY_MS, (dirtySince + SAVE_MAX_WAIT_MS - now).coerceAtLeast(0L))
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(wait)
            dirtySince = 0L
            persist()
        }
    }

    /** La app pasa a segundo plano: lo pendiente se guarda ya, sin esperar la pausa. */
    fun saveNow() {
        if (dirtySince == 0L) return
        dirtySince = 0L
        saveJob?.cancel()
        saveJob = viewModelScope.launch { persist() }
    }

    /**
     * Un guardado a la vez: cada uno parte de la página que dejó el anterior. Sin esto, un guardado
     * de la tinta que venía atrasado podía pisar un cambio de estado (p. ej. devolver "revisada" a "pendiente").
     */
    private val saveMutex = Mutex()

    private suspend fun persist(transform: (DiaryPage) -> DiaryPage = { it }): DiaryPage? = saveMutex.withLock {
        if (_state.value.page == null) return@withLock null
        val strokes = _state.value.strokes
        val w = width
        // La tinta solo se escribe si cambió desde el último guardado (un cambio de estado o de
        // sugerencias no la reescribe) y nunca antes de que cargue la guardada: se borraría.
        val inkChanged = strokesLoaded && w > 0f && strokes !== savedStrokes
        // Va fuera del hilo principal para no trabar el lápiz. Sin trazos no queda tinta guardada.
        val inkJson = if (inkChanged && strokes.isNotEmpty()) withContext(Dispatchers.Default) { inkWriter.toJson(strokes, w) } else null
        // La página se lee después de serializar, para partir de lo último que haya en pantalla.
        val page = _state.value.page ?: return@withLock null
        val updated = transform(page).copy(
            canvasWidth = if (w > 0f) w.toInt() else page.canvasWidth,
            updatedAt = System.currentTimeMillis(),
        )
        val merged = c.diary.saveFromEditor(page, updated, inkChanged, inkJson)
        if (merged == null) {
            // La página ya no existe en la base (p. ej. borrada externamente o en otro flujo): volver atrás.
            if (!deleted) _state.update { it.copy(missing = true) }
            return@withLock null
        }
        if (inkChanged) savedStrokes = strokes
        savedReviewedLineCount = merged.reviewedLineCount
        if (merged.suggestedItems != updated.suggestedItems) showPage(merged)
        else _state.update { it.copy(page = merged) }
        merged
    }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    fun showMessage(text: String) = _state.update { it.copy(message = text) }

    // ---------- Revisión ----------

    private sealed interface AiReadResult {
        data class Ok(val text: String, val label: String) : AiReadResult
        data class Failed(val message: String) : AiReadResult
    }

    private suspend fun readHandwritingWithAi(strokes: List<InkStroke>): AiReadResult {
        val picked = c.handwritingReadProvider()
            ?: return AiReadResult.Failed("Configura Gemini, Azure o Claude en Ajustes › IA para leer tu letra con IA.")
        val (option, api) = picked
        val settings = c.settings.state.value
        val limit = settings.dailyLimit(option.providerId)
        if (c.settings.usageToday(option.providerId) >= limit) {
            return AiReadResult.Failed("Llegaste al límite diario de ${providerName(option.providerId)} ($limit).")
        }
        return try {
            val png = renderSheetPng(strokes, width.toInt(), height.toInt(), lineHeight)
            val raw = api.complete(CorrectionRequest(Prompts.transcribeHandwriting(), image = png, imageMime = "image/png"))
            c.settings.registerUse(option.providerId)
            val text = HandwritingTranscriptionParser.parse(raw)
            AiReadResult.Ok(text, option.label)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ProviderException) {
            AiReadResult.Failed(c.explainError(e, option.providerId, option.label))
        } catch (e: ParseException) {
            AiReadResult.Failed(e.message ?: "No se pudo leer la transcripción de la IA.")
        } catch (e: Exception) {
            AiReadResult.Failed("No se pudo leer con IA: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun recognizeLocalLines(strokes: List<InkStroke>) = run {
        if (!c.recognizer.isModelDownloaded()) {
            setPhase(Phase.Busy("Descargando el modelo de escritura coreana (solo la primera vez)…"))
            c.recognizer.downloadModel()
            setPhase(Phase.Busy("Leyendo tu letra…"))
        }
        c.recognizer.recognizeLines(strokes, lineHeight, width)
    }

    fun review() {
        if (_state.value.phase is Phase.Busy || _state.value.phase is Phase.Confirm) return
        val strokes = _state.value.strokes
        if (strokes.isEmpty()) {
            val text = _state.value.page?.confirmedText
            if (!text.isNullOrBlank()) reviewTyped(text) else _state.update { it.copy(message = "La página está vacía.") }
            return
        }
        rereadJob?.cancel()
        val canAiRead = c.handwritingReadOption() != null
        val preferAi = c.settings.state.value.aiHandwritingRead && canAiRead
        val alreadyReviewed = _state.value.page?.status == PageStatus.REVIEWED
        setPhase(Phase.Busy(if (preferAi) "Leyendo tu letra con IA…" else "Leyendo tu letra…"))
        viewModelScope.launch {
            if (preferAi) {
                when (val ai = readHandwritingWithAi(strokes)) {
                    is AiReadResult.Ok -> {
                        recognizedForReview = ai.text
                        // No persistir reviewedLineCount hasta confirmar: cancelar el diálogo no debe marcar líneas revisadas.
                        pendingReviewedLineCount = if (lineHeight > 0f) strokes.maxOf { it.lineIndex(lineHeight) } + 1 else null
                        setPhase(Phase.Confirm(ai.text, canRereadWithAi = true, aiReadLabel = ai.label, alreadyReviewed = alreadyReviewed))
                        return@launch
                    }
                    is AiReadResult.Failed -> {
                        // Sin red, límite diario o error de API: respaldo limpio al reconocedor local si está disponible.
                        val fallback = try {
                            if (c.recognizer.isModelDownloaded()) {
                                setPhase(Phase.Busy("Sin lectura por IA; leyendo con el reconocedor local…"))
                                c.recognizer.recognizeLines(strokes, lineHeight, width)
                            } else {
                                emptyList()
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                        if (fallback.isNotEmpty()) {
                            val localText = fallback.joinToString("\n") { it.text }
                            recognizedForReview = localText
                            pendingReviewedLineCount = fallback.maxOf { l -> l.line } + 1
                            setPhase(
                                Phase.Confirm(
                                    text = localText,
                                    canRereadWithAi = true,
                                    rereadNotice = "No se pudo leer con IA (${ai.message}). Se usó el reconocedor local.",
                                    alreadyReviewed = alreadyReviewed,
                                )
                            )
                        } else {
                            setPhase(Phase.Writing, ai.message)
                        }
                        return@launch
                    }
                }
            }
            try {
                val lines = recognizeLocalLines(strokes)
                if (lines.isEmpty()) {
                    setPhase(Phase.Writing, "No se reconoció texto.")
                    return@launch
                }
                val text = lines.joinToString("\n") { it.text }
                recognizedForReview = text
                // No persistir reviewedLineCount hasta confirmar: cancelar el diálogo no debe marcar líneas revisadas.
                pendingReviewedLineCount = lines.maxOf { l -> l.line } + 1
                setPhase(Phase.Confirm(text, canRereadWithAi = canAiRead, alreadyReviewed = alreadyReviewed))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                setPhase(Phase.Writing, HandwritingRecognizer.inkMessage(e) ?: "No se pudo reconocer la escritura: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** Vuelve a leer la hoja manuscrita enviándola como imagen PNG a la IA configurada. */
    fun rereadWithAi() {
        val current = _state.value.phase as? Phase.Confirm ?: return
        if (current.rereading) return
        val strokes = _state.value.strokes
        if (strokes.isEmpty()) return
        rereadJob?.cancel()
        setPhase(current.copy(rereading = true, rereadNotice = null))
        rereadJob = viewModelScope.launch {
            val result = readHandwritingWithAi(strokes)
            val latest = _state.value.phase as? Phase.Confirm ?: return@launch
            when (result) {
                is AiReadResult.Ok -> {
                    // Si ya tenemos la lectura local en `recognizedForReview`, la conservamos para «Verificar».
                    if (recognizedForReview == null) recognizedForReview = result.text
                    if (pendingReviewedLineCount == null && lineHeight > 0f) {
                        pendingReviewedLineCount = strokes.maxOf { it.lineIndex(lineHeight) } + 1
                    }
                    setPhase(
                        latest.copy(
                            text = result.text,
                            textVersion = latest.textVersion + 1,
                            rereading = false,
                            rereadNotice = null,
                            aiReadLabel = result.label,
                        )
                    )
                }
                is AiReadResult.Failed -> {
                    setPhase(latest.copy(rereading = false, rereadNotice = result.message))
                }
            }
        }
    }

    fun reviewTyped(text: String) {
        if (_state.value.phase is Phase.Busy) return
        rereadJob?.cancel()
        recognizedForReview = null
        pendingReviewedLineCount = null
        setPhase(Phase.Confirm(text, canRereadWithAi = false, alreadyReviewed = _state.value.page?.status == PageStatus.REVIEWED))
    }

    fun saveTypedDraft(text: String) = c.appScope.async(start = CoroutineStart.UNDISPATCHED) {
        val draft = text.trim()
        _state.update { it.copy(page = it.page?.copy(confirmedText = draft)) }
        val updated = persist { it.copy(confirmedText = draft) }
        if (updated != null) showPage(updated)
    }

    fun cancelConfirm() {
        rereadJob?.cancel()
        recognizedForReview = null
        pendingReviewedLineCount = null
        setPhase(Phase.Writing)
    }

    /**
     * Lo que la app leyó en el "Revisar" en curso. Se guarda en la página recién al confirmar: es la
     * base con la que "Verificar" distingue lo reescrito de lo que ya estaba, y si se guardara al
     * pulsar "Revisar", cancelar el diálogo dejaría las reescrituras ya hechas como texto "de antes".
     */
    private var recognizedForReview: String? = null
    private var pendingReviewedLineCount: Int? = null

    /**
     * La página se compartió con un chat y falta pegar su respuesta (null: no hay nada por pegar). El valor
     * dice si esa revisión reemplaza el repaso anterior: se elige al compartir y vale hasta que la respuesta
     * se aplique, aunque un pegado falle o cierres el diálogo para volver al chat.
     */
    val sharedReview: StateFlow<Boolean?> = sharedReviews.map { it[pageId] }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sharedReviews.value[pageId])
    private var sharedReviewRestored = false

    /**
     * Lo que Android le guardó a la pantalla, por si cerró la app mientras estabas en el chat. Solo vale la
     * primera vez: al girar el celular manda lo que este ViewModel ya sabe.
     */
    fun restoreSharedReview(replaces: Boolean?) {
        if (sharedReviewRestored) return
        sharedReviewRestored = true
        if (replaces != null) sharedReviews.update { if (pageId in it) it else it + (pageId to replaces) }
    }

    // ---------- Significado y ejemplos de las sugerencias ----------

    /**
     * Tocar una sugerencia abre su tarjeta; tocarla otra vez la cierra. Primero el diccionario (sin
     * IA), luego lo guardado de la IA; si no hay nada, se le pregunta.
     */
    fun toggleExplain(chip: SuggestionChip) {
        if (_explain.value?.chip == chip) {
            _explain.value = null
            return
        }
        viewModelScope.launch {
            val known = c.knownExplanation(chip.label, chip.isGrammar, meaningOf(chip))
            // Sin nada, o una gramática que el diccionario solo tiene por partes: también se le pide a la IA.
            val wantsAi = c.needsAi(known)
            _explain.value = ExplainCard(chip, known, wantsAi = wantsAi)
            if (wantsAi) fetchExplanations()
        }
    }

    /** Lo que dice tu lista de una palabra (su detalle es «tipo · significado»), para elegir el sentido. */
    private fun meaningOf(chip: SuggestionChip): String? =
        chip.detail.takeIf { !chip.isGrammar && !chip.isGap }?.substringAfter(" · ", chip.detail)

    /** «¿De qué partes se forma?» en la tarjeta: el diccionario no desglosa las palabras nativas. */
    fun askExplainParts() {
        val card = _explain.value ?: return
        val e = card.explanation ?: return
        if (card.partsLoading || card.parts != null) return
        updateExplain { it.copy(partsLoading = true, note = null, partsFailed = false) }
        viewModelScope.launch {
            val (parts, note) = c.askParts(e.form, "")
            _explain.update { open ->
                if (open?.chip == card.chip) open.copy(parts = parts, partsLoading = false, note = note, partsFailed = parts == null && note != null) else open
            }
        }
    }

    fun closeExplain() {
        _explain.value = null
    }

    fun retryExplain() = fetchExplanations()

    /** «Explicar también con IA» en una gramática que el diccionario sí tiene: la IA la explica debajo. */
    fun askAiExplain() {
        val card = _explain.value ?: return
        if (card.loading) return
        updateExplain { it.copy(wantsAi = true, note = null, canRetry = false) }
        fetchExplanations()
    }

    private fun updateExplain(transform: (ExplainCard) -> ExplainCard) = _explain.update { it?.let(transform) }

    /**
     * Pide en una sola llamada las explicaciones de todas las sugerencias de la página que aún no
     * tienen: tocar las demás después es instantáneo y no gasta más. Solo con API (no tiene sentido
     * compartir con un chat por cada palabra); sin API se queda lo que la app ya sabe.
     */
    private fun fetchExplanations() {
        if (explainJob?.isActive == true) {
            val openKey = _explain.value?.chip?.key
            if (openKey != null && openKey !in explainRequestedKeys) explainRecheck = true
            updateExplain { it.copy(loading = true, note = null, canRetry = false) }
            return
        }
        explainRecheck = false
        explainJob = viewModelScope.launch {
            val settings = c.settings.state.value
            // El modelo de las explicaciones (Ajustes › IA › Explicaciones), más fuerte que el de corregir.
            val explainer = c.explainProvider()
            val providerId = explainer?.first
            val api = explainer?.second
            if (providerId == null || api == null) {
                updateExplain { it.copy(loading = false, note = "Para ver el significado con ejemplos naturales, configura Gemini (es gratis), Claude o Azure en Ajustes › IA.") }
                return@launch
            }
            if (c.settings.usageToday(providerId) >= settings.dailyLimit(providerId)) {
                // Con «Probar con …» se puede seguir con otro modelo registrado.
                updateExplain { it.copy(loading = false, note = "Llegaste al límite diario de ${providerName(providerId)}.", canRetry = true) }
                return@launch
            }
            val open = _explain.value?.chip
            // La abierta y las demás que el diccionario no tiene enteras (las que sí tiene se explican sin
            // IA al tocarlas; las que tiene por partes, con las partes y la IA debajo).
            val others = (_state.value.newGrammar + _state.value.suggestions).filter { it.key != open?.key && !c.dictionaryCovers(it.label, it.isGrammar) }
            val missing = (listOfNotNull(open) + others)
                .distinctBy { it.key }
                .filter { c.explanations.get(it.key) == null }
                .take(MAX_EXPLAIN)
                .map { it.label to it.isGrammar }
            if (missing.isEmpty()) {
                // La explicación ya estaba guardada (o llegó en paralelo): refrescar la tarjeta abierta.
                val current = _explain.value ?: return@launch
                val found = c.knownExplanation(current.chip.label, current.chip.isGrammar, meaningOf(current.chip))
                _explain.update { openNow ->
                    if (openNow?.chip == current.chip) openNow.copy(explanation = found, loading = false, note = null, canRetry = false) else openNow
                }
                return@launch
            }
            val askedKeys = missing.map { ExplanationStore.key(it.first, it.second) }.toSet()
            explainRequestedKeys = askedKeys
            updateExplain { it.copy(loading = true, note = null, canRetry = false) }
            val error = try {
                val raw = api.complete(CorrectionRequest(c.explainPrompt(missing)))
                c.settings.registerUse(providerId)
                c.explanations.putAll(ExplanationStore.match(missing, ExplainParser.parse(raw)))
                null
            } catch (e: ProviderException) {
                c.explainError(e, providerId)
            } catch (e: ParseException) {
                "No se pudo leer la respuesta: ${e.message}"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            } finally {
                explainRequestedKeys = emptySet()
            }
            // La tarjeta abierta puede ser otra que la que se tocó primero.
            val current = _explain.value ?: return@launch
            val found = c.knownExplanation(current.chip.label, current.chip.isGrammar, meaningOf(current.chip))
            val stillNeedsAi = current.wantsAi && c.explanations.get(current.chip.key) == null
            // Si mientras corría este lote el usuario pidió IA para otra tarjeta que no iba en `askedKeys`,
            // no estampamos un error falso: lanzamos una nueva consulta para esa tarjeta.
            if (stillNeedsAi && error == null && (current.chip.key !in askedKeys || explainRecheck)) {
                explainRecheck = false
                explainJob = null
                fetchExplanations()
                return@launch
            }
            // Actualización atómica para no pisar `parts`/`partsLoading` de un `askExplainParts()` concurrente.
            _explain.update { openNow ->
                if (openNow?.chip != current.chip) openNow
                else openNow.copy(
                    explanation = found,
                    loading = false,
                    note = if (stillNeedsAi) error ?: "La IA no devolvió esta sugerencia." else null,
                    canRetry = stillNeedsAi,
                )
            }
        }
    }

    // ---------- ¿Cómo digo esto? ----------

    private val isScene get() = _state.value.page?.kind == PageKind.SCENE

    /** La última idea preguntada: se guarda en la página con la pista a la que llegaste (para las notas de sentido). */
    private var lastIdea: String? = null
    private var howToJob: Job? = null

    fun askHowTo(idea: String) {
        if (idea.isBlank()) return
        lastIdea = idea.trim()
        howToJob?.cancel()
        howToJob = viewModelScope.launch {
            val settings = c.settings.state.value
            // Ayuda por partes en el diario y en las escenas; en las escenas además los elementos y el
            // tono, y las gramáticas nuevas como objetivo si encajan.
            val prompt = Prompts.howToSay(
                idea, settings.level, settings.standardLevel,
                scene = isScene,
                targets = if (isScene) _state.value.newGrammar.map { it.label } else emptyList(),
                customScene = if (isScene) c.sceneDrawings.drawings() else emptyList(),
            )
            // El proveedor por defecto si es una API; si no, la primera API configurada; si no hay, un chat.
            val providerId = listOf(settings.defaultProvider, ProviderId.GEMINI, ProviderId.AZURE)
                .firstOrNull { it != ProviderId.SHARE && c.isConfigured(it) }
            val api = providerId?.let { c.apiProvider(it) }
            if (providerId == null || api == null) {
                _shareIntents.send(PageShare(prompt))
                _howTo.value = HowTo.AwaitingPaste
                return@launch
            }
            if (c.settings.usageToday(providerId) >= settings.dailyLimit(providerId)) {
                _howTo.value = HowTo.Error("Llegaste al límite diario de ${providerName(providerId)}.")
                return@launch
            }
            _howTo.value = HowTo.Asking
            try {
                val raw = api.complete(CorrectionRequest(prompt, task = AiTask.QUICK))
                c.settings.registerUse(providerId)
                handleHowTo(raw)
            } catch (e: ProviderException) {
                _howTo.value = HowTo.Error(if (e.offline) "Sin conexión." else e.message ?: "Error del proveedor.")
            } catch (e: ParseException) {
                _howTo.value = HowTo.Error("No se pudo leer la respuesta: ${e.message}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _howTo.value = HowTo.Error(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun submitHowToPaste(raw: String) {
        howToJob?.cancel()
        howToJob = viewModelScope.launch {
            try {
                handleHowTo(raw)
            } catch (e: ParseException) {
                _howTo.value = HowTo.Error("No se pudo leer la respuesta: ${e.message}")
            }
        }
    }

    fun closeHowTo() {
        howToJob?.cancel()
        howToJob = null
        _howTo.value = HowTo.Idle
        if (_voice.value.listening) speech.stopListening()
        _voice.value = HowToVoice()
    }

    private suspend fun handleHowTo(raw: String) {
        val r = HowToSayParser.parse(raw)
        val mineTags = c.study.annotate(r.mine.grammar, emptyList())
        val naturalTags = r.natural?.let { c.study.annotate(it.grammar, emptyList()) } ?: emptyList()
        val wordTags = c.study.annotate(emptyList(), r.words)
        val result = HowTo.Result(r, mineTags, naturalTags, wordTags, shown = 1)
        _howTo.value = result
        react(MascotMood.SURPRISED, holdMs = 4_000)
        revealed(result)
    }

    /** La siguiente pista (palabras → cómo unirlas → la frase). */
    fun moreHowTo() {
        val r = _howTo.value as? HowTo.Result ?: return
        if (r.shown >= 3) return
        val next = r.copy(shown = r.shown + 1)
        _howTo.value = next
        viewModelScope.launch { revealed(next) }
    }

    /**
     * Lo que ya viste pasa a "sugerido" en esta página: si luego lo usas, FSRS lo cuenta como
     * reconocimiento ("Hard"), no como recuerdo libre. Por eso se suma por partes: la gramática de la
     * frase recién cuando ves cómo unir, la versión natural recién con la frase. En la página se guarda
     * además la idea y hasta qué pista llegaste (para las notas de sentido; en `sceneJson`, que en el
     * diario solo lleva las ideas).
     */
    private suspend fun revealed(r: HowTo.Result) {
        val refs = buildList {
            addAll(r.wordTags)
            if (r.shown >= 2) addAll(r.mineTags)
            if (r.shown >= 3) addAll(r.naturalTags)
        }.mapNotNull { it.ref }
        addSuggested(refs)
        val idea = lastIdea ?: return
        val written = if (isScene) liveText() else ""
        val words = if (isScene) PendingScene.wordsFrom(r.response.words.map { it.first }, r.response.mine.text) else emptyList()
        var sceneChanged = false
        // El merge sobre `sceneJson` ocurre dentro de `persist` (bajo `saveMutex`) para no pisar cambios concurrentes.
        persist { page ->
            val scene = SceneData.parse(page.sceneJson)
            val updated = if (page.kind == PageKind.SCENE) {
                // La idea dicha, y lo que la IA vio en ella (elementos y tono) esperando a que lo escribas:
                // la escena reacciona a la tinta, no a lo que pensabas escribir. Si ya está escrito, aparece.
                scene.withIdea(SceneIdea(idea, r.shown))
                    .withPending(PendingScene(r.response.sceneElements, r.response.sceneMood, words))
                    .revealWritten(written)
            } else {
                scene.withIdea(SceneIdea(idea, r.shown))
            }
            if (updated == scene) page else {
                sceneChanged = true
                page.copy(sceneJson = updated.toJson())
            }
        }
        if (sceneChanged && isScene) publishScene()
    }

    // ---------- Actualizar sugerencias ----------

    /**
     * Sugerencias que siguen a lo que escribes (diario o escena): lee lo que llevas escrito (ML Kit, gratis), arma candidatos
     * (lo que FSRS dice que te toca repasar y un poco del catálogo que no está en tu lista) y una
     * llamada a la IA elige lo que encaja. Se suman a las anteriores: lo que ya viste sugerido sigue
     * contando como reconocido si lo usas.
     */
    fun refreshSuggestions() {
        val current = _state.value
        if (current.refreshing) return
        if (current.strokes.isEmpty() && current.page?.confirmedText.isNullOrBlank()) {
            _state.update { it.copy(message = "Escribe algo primero: las sugerencias se eligen según lo que llevas.") }
            return
        }
        viewModelScope.launch {
            val settings = c.settings.state.value
            val providerId = listOf(settings.defaultProvider, ProviderId.GEMINI, ProviderId.AZURE)
                .firstOrNull { it != ProviderId.SHARE && c.isConfigured(it) }
            val api = providerId?.let { c.apiProvider(it) }
            if (providerId == null || api == null) {
                _state.update { it.copy(message = "Para actualizar las sugerencias según lo que escribes, configura Gemini (es gratis) en Ajustes › IA.") }
                return@launch
            }
            if (c.settings.usageToday(providerId) >= settings.dailyLimit(providerId)) {
                _state.update { it.copy(message = "Llegaste al límite diario de ${providerName(providerId)}.") }
                return@launch
            }
            _state.update { it.copy(refreshing = true) }
            val message = try {
                val strokes = _state.value.strokes
                val text = if (strokes.isEmpty()) _state.value.page?.confirmedText.orEmpty() else {
                    if (!c.recognizer.isModelDownloaded()) c.recognizer.downloadModel()
                    c.recognizer.recognizeLines(strokes, lineHeight, width).joinToString("\n") { it.text }
                }
                val page = _state.value.page
                if (text.isBlank() || page == null) {
                    "No pude leer lo escrito todavía."
                } else {
                    val already = ItemRef.decodeList(page.suggestedItems).toSet()
                    val now = System.currentTimeMillis()
                    val ankiStages = currentAnkiStages(c)
                    val pool = c.suggestions.suggest(
                        now, settings.grammarLevelList, settings.standardLevel,
                        wordCount = 30, grammarCount = 6, newWordsPerPage = 8, gapWordCount = 15, gapGrammarCount = 3,
                        ankiStages = ankiStages,
                        dueCutoff = endOfLocalDay(now),
                    )
                    // Con prioridad, si encajan: la lección reciente del workbook y lo que fallaste hace poco.
                    val priority = c.study.priorityItems(now, c.driveSync.lessonGrammar(c.workbook.recentLessonGrammar(now))).filterNot { it in already }
                    val candidates = c.study.promptItems((priority + ItemRef.decodeList(pool.encode())).distinct().filterNot { it in already })
                    if (candidates.isEmpty()) {
                        "No hay más candidatos en tus listas por ahora."
                    } else {
                        val raw = api.complete(
                            CorrectionRequest(
                                Prompts.contextSuggestions(
                                    settings.level, settings.standardLevel, text, candidates,
                                    scene = isScene, priority = priority.map { it.code }.toSet(),
                                ),
                                task = AiTask.QUICK,
                            )
                        )
                        c.settings.registerUse(providerId)
                        val picked = SceneSuggestionsParser.parse(raw, candidates.map { it.ref }.toSet()).mapNotNull { ItemRef.parse(it) }
                        addSuggested(picked)
                        val what = if (isScene) "tu escena" else "lo que escribes"
                        if (picked.isEmpty()) "La IA no encontró nada nuevo que encaje con $what."
                        else "Sumé ${picked.size} sugerencias para $what (van primero). Las anteriores siguen."
                    }
                }
            } catch (e: ProviderException) {
                if (e.offline) "Sin conexión." else e.message ?: "Error del proveedor."
            } catch (e: ParseException) {
                "No se pudo leer la respuesta: ${e.message}"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                HandwritingRecognizer.inkMessage(e) ?: "No se pudieron actualizar: ${e.message ?: e.javaClass.simpleName}"
            }
            _state.update { it.copy(refreshing = false, message = message) }
        }
    }

    // ---------- Escena viva ----------

    /** Texto leído en cada línea de la página, tal como quedó en la última lectura. */
    private var lineTexts: Map<Int, String> = emptyMap()
    /**
     * Lo que el reconocedor leyó de cada renglón, por la huella de sus trazos (`InkOps.lineKey`): solo
     * se vuelve a leer el renglón que cambió. Se guarda con la escena (`SceneData.reads`), así que al
     * volver a abrirla tampoco se lee todo de nuevo.
     */
    private val readCache = HashMap<Long, String>()
    /** Lo que el diccionario encuentra en la tinta (en vivo). */
    @Volatile private var detected: List<SceneElement> = emptyList()
    private var liveJob: Job? = null

    /**
     * Los bordes: lo del diccionario y lo que vio la IA, sin repetir, en el orden en que aparecieron,
     * y el último tono que leyó la IA.
     */
    private fun publishScene() {
        val scene = SceneData.parse(_state.value.page?.sceneJson)
        val ai = scene.elements.mapNotNull { lexicon.element(it) }
        val all = (detected + ai).distinctBy { it.id }.take(SceneData.MAX_ELEMENTS)
        val drawings = c.sceneDrawings.drawings().associateBy { it.id }
        val custom = all.mapNotNull { drawings[it.id] }
        if (all != _state.value.sceneElements || scene.mood != _state.value.sceneMood || custom != _state.value.sceneCustom) {
            _state.update { it.copy(sceneElements = all, sceneMood = scene.mood, sceneCustom = custom) }
        }
    }

    /** Un rato después del último trazo (no en cada uno), se lee lo que cambió. */
    private fun scheduleLiveScene(delayMs: Long = LIVE_SCENE_DELAY_MS) {
        if (!isScene || !c.settings.state.value.liveScene) return
        liveJob?.cancel()
        liveJob = viewModelScope.launch {
            delay(delayMs)
            updateLiveScene()
        }
    }

    /**
     * Lee con ML Kit solo los renglones cuyos trazos cambiaron y busca en todo lo leído las palabras
     * del diccionario. Sin IA ni cuota. No descarga el modelo por su cuenta: eso lo hace Revisar o la
     * precarga por Wi-Fi al abrir la app.
     */
    private suspend fun updateLiveScene() {
        val lh = lineHeight
        val w = width
        if (lh <= 0f || w <= 0f || !strokesLoaded) return
        val byLine = _state.value.strokes.groupBy { it.lineIndex(lh) }
        val keys = byLine.mapValues { InkOps.lineKey(it.value) }
        // El reconocedor solo hace falta si algún renglón no está leído ya.
        if (keys.values.any { it !in readCache } && !runCatching { c.recognizer.isModelDownloaded() }.getOrDefault(false)) return
        val texts = HashMap<Int, String>()
        // En orden: cada renglón se lee con el anterior como contexto (como en Revisar).
        var previous = ""
        for ((line, strokes) in byLine.toSortedMap()) {
            val key = keys.getValue(line)
            val text = readCache[key] ?: try {
                c.recognizer.recognizeLines(strokes, lh, w, preContext = previous).joinToString(" ") { it.text }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            // Se recuerda en cuanto se lee: si un trazo nuevo corta esta pasada, lo leído no se pierde.
            readCache[key] = text
            texts[line] = text
            previous = text
        }
        readCache.keys.retainAll(keys.values.toSet())
        lineTexts = texts
        val text = liveText()
        detected = withContext(Dispatchers.Default) { lexicon.detect(text, c.kiwi.loadedOrNull()) }
        // Lo que vio la IA en «¿Cómo digo?» aparece cuando escribes sus palabras; y lo leído de cada
        // renglón queda guardado con la escena.
        val reads = HashMap(readCache)
        val scene = SceneData.parse(_state.value.page?.sceneJson)
        if (scene.revealWritten(text).withReads(reads) != scene) {
            persist { it.copy(sceneJson = SceneData.parse(it.sceneJson).revealWritten(text).withReads(reads).toJson()) }
        }
        publishScene()
    }

    /** Lo que leyó ML Kit en la página, línea por línea, en orden. */
    private fun liveText(): String = lineTexts.toSortedMap().values.joinToString(" ")

    // ---------- Dictar la idea ----------

    private val _voice = MutableStateFlow(HowToVoice())
    val voice: StateFlow<HowToVoice> = _voice.asStateFlow()
    private var speechUsed = false
    private val speech by lazy { speechUsed = true; c.pageSpeech() }

    /**
     * Dictar en español lo que quieres decir (permiso de micrófono ya concedido). Al terminar de
     * hablar se pregunta solo; tocar otra vez para de escuchar.
     */
    fun dictateHowTo() {
        if (_voice.value.listening) {
            speech.stopListening()
            _voice.update { it.copy(listening = false) }
            return
        }
        if (!speech.recognitionAvailable()) {
            _voice.value = HowToVoice(error = "No hay reconocimiento de voz disponible. Puedes escribir tu idea.")
            return
        }
        _voice.value = HowToVoice(listening = true)
        speech.listen(
            onPartial = { text -> _voice.update { it.copy(text = text) } },
            onResult = { results ->
                val text = results.first()
                _voice.value = HowToVoice(text = text)
                askHowTo(text)
            },
            onError = { message -> _voice.value = HowToVoice(text = _voice.value.text, error = message) },
            language = "es-PE",
        )
    }

    private suspend fun addSuggested(refs: List<ItemRef>) {
        // También en páginas revisadas: si usas una de estas en lo que sigues escribiendo, la próxima
        // revisión la cuenta (cada ítem se califica una sola vez por página, ver StudyRepository.applyCorrection).
        if (refs.isEmpty()) return
        var added = false
        val updated = persist { page ->
            val existing = ItemRef.decodeList(page.suggestedItems)
            val merged = ((refs - existing.toSet()) + existing).distinct()
            if (merged.size == existing.size) page
            else {
                added = true
                page.copy(suggestedItems = merged.joinToString(",") { r -> "${r.type}:${r.id}" })
            }
        } ?: return
        if (added) showPage(updated)
    }

    fun confirm(text: String, provider: String, replaceReview: Boolean = false) {
        if (_state.value.phase is Phase.Busy) return
        rereadJob?.cancel()
        setPhase(Phase.Busy("Preparando la revisión…"))
        val reviewedLines = pendingReviewedLineCount
        pendingReviewedLineCount = null
        viewModelScope.launch {
            val page = persist {
                it.copy(
                    recognizedText = recognizedForReview ?: it.recognizedText,
                    confirmedText = text.trim(),
                    reviewedLineCount = reviewedLines ?: it.reviewedLineCount,
                    status = if (it.status == PageStatus.REVIEWED) PageStatus.REVIEWED else PageStatus.PENDING,
                )
            }
            if (page == null) {
                setPhase(Phase.Writing)
                return@launch
            }
            val settings = c.settings.state.value
            val items = c.study.promptItems(ItemRef.decodeList(page.suggestedItems))
            val isScene = page.kind == PageKind.SCENE
            // Lo que dijiste en «¿Cómo digo?», para avisar si lo escrito dice otra cosa (diario y escenas).
            val ideas = SceneData.parse(page.sceneJson).ideas.map { it.text }
            val custom = if (isScene) c.sceneDrawings.drawings() else emptyList()
            // Tus errores de las últimas dos semanas: la IA avisa si uno se repite.
            val recent = c.study.recentErrors(System.currentTimeMillis(), page.id)

            if (provider != ProviderId.SHARE) {
                val name = providerName(provider)
                val api = c.apiProvider(provider)
                if (api == null) {
                    setPhase(Phase.Writing, "Falta configurar $name en Ajustes › IA. La página quedó pendiente.")
                    return@launch
                }
                val limit = settings.dailyLimit(provider)
                if (c.settings.usageToday(provider) >= limit) {
                    setPhase(Phase.Writing, "Llegaste al límite diario de $name ($limit). Usa “Compartir con un chat”.")
                    return@launch
                }
                setPhase(Phase.Busy("$name está revisando tu página…"))
                // En el scope de la app: si sales de la página mientras la IA responde, la corrección
                // igual se guarda (el ViewModel se limpia al volver atrás).
                reviewOutcomes.remove(pageId)
                reviewing.update { it + pageId }
                c.appScope.launch {
                    try {
                        val prompt = Prompts.correction(
                            settings.profile, settings.level, settings.standardLevel, items, text, hasImage = false,
                            scene = isScene, ideas = ideas, customScene = custom, recentErrors = recent,
                        )
                        val raw = api.complete(CorrectionRequest(prompt))
                        c.settings.registerUse(provider)
                        val summaryMessage = applyResponse(raw, replaceReview)
                        reviewOutcomes[pageId] = ReviewOutcome(success = true, message = summaryMessage)
                    } catch (e: ProviderException) {
                        val msg = if (e.offline) "Sin conexión. La página quedó pendiente de revisión." else e.message
                        reviewOutcomes[pageId] = ReviewOutcome(success = false, message = msg)
                        setPhase(Phase.Writing, msg)
                    } catch (e: ParseException) {
                        val msg = "La respuesta de $name no se pudo leer: ${e.message}"
                        reviewOutcomes[pageId] = ReviewOutcome(success = false, message = msg)
                        setPhase(Phase.Writing, msg)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val msg = "Error inesperado con $name: ${e.message ?: e.javaClass.simpleName}"
                        reviewOutcomes[pageId] = ReviewOutcome(success = false, message = msg)
                        setPhase(Phase.Writing, msg)
                    } finally {
                        reviewing.update { it - pageId }
                    }
                }
            } else {
                val prompt = Prompts.correction(
                    settings.profile, settings.level, settings.standardLevel, items, text, hasImage = _state.value.strokes.isNotEmpty(),
                    scene = isScene, ideas = ideas, customScene = custom, recentErrors = recent,
                )
                sharedReviews.update { it + (pageId to replaceReview) }
                _shareIntents.send(PageShare(prompt, _state.value.strokes, width.toInt(), height.toInt(), lineHeight))
                setPhase(Phase.AwaitingPaste, "Pega aquí la respuesta que te dé el chat.")
            }
        }
    }

    fun openPaste() = setPhase(Phase.AwaitingPaste)

    fun submitPasted(raw: String) {
        if (_state.value.phase is Phase.Busy) return
        setPhase(Phase.Busy("Aplicando la respuesta…"))
        viewModelScope.launch {
            try {
                val applied = applyResponse(raw, replaceReview = sharedReviews.value[pageId] == true)
                if (applied == null && _state.value.phase is Phase.Busy) setPhase(Phase.Writing)
            } catch (e: ParseException) {
                setPhase(Phase.AwaitingPaste, "No se pudo leer la respuesta: ${e.message}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                setPhase(Phase.AwaitingPaste, "No se pudo aplicar la respuesta: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun applyResponse(raw: String, replaceReview: Boolean = false): String? {
        val response = CorrectionParser.parse(raw)
        // Borraste la página mientras la IA respondía: no hay dónde aplicar la respuesta.
        if (deleted) return null
        val page = _state.value.page ?: return null
        // Una sola transacción: correcciones, FSRS y el estado "revisada" quedan todos o ninguno.
        // Con Kiwi, lo de tu lista que usaste bien y la IA no nombró también cuenta para el repaso.
        val summary = c.study.applyCorrection(page, response, System.currentTimeMillis(), analyzer = c.kiwi.analyzer(), replaceReview = replaceReview)
        // Recién aplicada deja de esperarse la respuesta del chat: si antes algo falló, se puede pegar de nuevo.
        sharedReviews.update { it - pageId }
        if (deleted) return null
        // Si esta instancia ya se cerró (el usuario salió o reabrió otra), actualizamos solo estado/escena
        // sobre la fila viva de la base sin tocar `page_ink`, `reviewedLineCount` ni `confirmedText`.
        val savedPage = if (cleared) {
            c.diary.applyReviewScene(page.id, response.sceneElements, response.sceneMood, response.sceneImagePrompt)
        } else {
            _state.update { it.copy(reviewSeq = it.reviewSeq + 1) }
            // El estado ya está en la base; esto lo refleja en pantalla y guarda la tinta más reciente.
            // En una escena, suma lo que la IA vio en la página a la escena viva.
            persist {
                val scene = if (it.kind == PageKind.SCENE) {
                    SceneData.parse(it.sceneJson).withElements(response.sceneElements).withMood(response.sceneMood)
                        .withImagePrompt(response.sceneImagePrompt).revealWritten(it.confirmedText.orEmpty()).toJson()
                } else {
                    it.sceneJson
                }
                it.copy(status = PageStatus.REVIEWED, sceneJson = scene)
            }
        } ?: return null
        if (deleted) return null
        if (!cleared && isScene) publishScene()
        if (!deleted && savedPage.kind == PageKind.SCENE && response.sceneNew.isNotEmpty()) {
            // Lo que se ve y no tiene dibujo: Claude lo dibuja (o queda en espera en «Dibujos de la escena»).
            c.sceneDrawings.offer(response.sceneNew, savedPage.confirmedText.orEmpty())
        }
        val parts = buildList {
            add(if (summary.corrections == 0) "¡Sin errores!" else countOf(summary.corrections, "corrección", "correcciones"))
            if (summary.repeated > 0) add(countOf(summary.repeated, "error que se repite", "errores que se repiten"))
            if (summary.naturals > 0) add(countOf(summary.naturals, "más natural", "más naturales"))
            if (summary.reviewed > 0) add(countOf(summary.reviewed, "ítem repasado", "ítems repasados"))
            if (summary.newWords > 0) add(countOf(summary.newWords, "palabra nueva", "palabras nuevas"))
            if (summary.newGrammar > 0) add(countOf(summary.newGrammar, "gramática nueva", "gramáticas nuevas"))
            if (summary.improvements > 0) add(countOf(summary.improvements, "mejora sugerida", "mejoras sugeridas"))
            if (summary.notes > 0) add(countOf(summary.notes, "nota de sentido", "notas de sentido"))
            if (summary.pendingWords > 0) add("${summary.pendingWords} por revisar en Estudio")
        }
        val hint = if (summary.corrections > 0) " Reescribe las correcciones debajo y pulsa “Verificar”." else ""
        val message = parts.joinToString(" · ") + "." + hint
        if (!cleared) {
            react(
                when {
                    summary.corrections == 0 -> MascotMood.HAPPY
                    summary.newWords + summary.newGrammar > 0 -> MascotMood.SURPRISED
                    else -> MascotMood.ENCOURAGE
                }
            )
            _feedback.trySend(if (summary.corrections == 0) Feedback.SUCCESS else Feedback.TICK)
            setPhase(Phase.Writing, message)
        }
        if (!deleted && summary.corrections == 0) c.onSceneFinished?.invoke(savedPage)
        return message
    }

    /**
     * Busca en la página las sugerencias pendientes ya reescritas. Sin IA. Solo cuenta lo que no
     * estaba cuando se revisó (ver [TextMatch.isRewritten]): ni el original ni repetir el mismo error.
     */
    fun verifyRewrite() {
        if (_state.value.phase is Phase.Busy) return
        val page = _state.value.page ?: return
        setPhase(Phase.Busy("Leyendo tu reescritura…"))
        viewModelScope.launch {
            val pending = c.diary.correctionsNow(pageId).filter { it.status == CorrectionStatus.PENDING }
            if (pending.isEmpty()) {
                setPhase(Phase.Writing, "No hay correcciones pendientes.")
                return@launch
            }
            try {
                // Toda la página: puedes reescribir debajo o borrar y reescribir en el mismo lugar.
                val lines = c.recognizer.recognizeLines(_state.value.strokes, lineHeight, width)
                if (lines.isEmpty()) {
                    setPhase(Phase.Writing, "No se reconoció texto en la página.")
                    return@launch
                }
                // Se unen las líneas para encontrar también correcciones que quedaron partidas en dos renglones.
                val written = lines.joinToString("") { it.text }
                val recognizedBefore = page.recognizedText.orEmpty()
                val confirmedBefore = page.confirmedText.orEmpty()
                val done = withContext(Dispatchers.Default) {
                    pending.filter { TextMatch.isRewritten(written, it.suggestion, recognizedBefore, confirmedBefore) }
                }
                done.forEach { c.diary.markRewritten(it) }
                val ok = done.size
                react(
                    when {
                        ok == pending.size -> MascotMood.HAPPY
                        ok > 0 -> MascotMood.ENCOURAGE
                        else -> MascotMood.IDLE
                    }
                )
                _feedback.trySend(if (ok == pending.size) Feedback.SUCCESS else Feedback.FAIL)
                if (ok == pending.size) c.onSceneFinished?.invoke(_state.value.page)
                val read = lines.joinToString(" / ") { it.text }.let { if (it.length > 160) "…" + it.takeLast(160) else it }
                setPhase(Phase.Writing, "$ok de ${countOf(pending.size, "corrección", "correcciones")} bien ${if (ok == 1) "reescrita" else "reescritas"}. Leí: “$read”")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                setPhase(Phase.Writing, HandwritingRecognizer.inkMessage(e) ?: "No se pudo reconocer: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Nota de sentido o versión más natural que no aplica: se quita de la lista. Si arriba quedó el
     * resumen de la revisión, se actualiza (antes seguía contando lo descartado, F10 de las pruebas).
     */
    fun dismissNote(correction: Correction) {
        viewModelScope.launch {
            c.diary.dismissNote(correction)
            if (_state.value.message != null) setPhase(_state.value.phase, panelStatus())
        }
    }

    /** Lo que queda en el panel de correcciones, para el aviso después de «Descartar» o «Hecho». */
    private suspend fun panelStatus(): String {
        val all = c.diary.correctionsNow(pageId)
        val pending = all.count { it.status == CorrectionStatus.PENDING }
        val naturals = all.count { it.status == CorrectionStatus.NATURAL }
        return buildList {
            add(
                when {
                    pending > 0 -> "Queda${if (pending == 1) "" else "n"} ${countOf(pending, "corrección", "correcciones")} por reescribir"
                    all.any { it.status == CorrectionStatus.REWRITTEN } -> "Todas las correcciones reescritas ✓"
                    else -> "Sin correcciones por reescribir"
                }
            )
            if (naturals > 0) add(countOf(naturals, "más natural", "más naturales"))
        }.joinToString(" · ") + "."
    }

    /** Para cuando el reconocimiento falla aunque lo hayas reescrito bien. */
    fun markRewritten(correction: Correction) {
        viewModelScope.launch {
            c.diary.markRewritten(correction)
            val left = c.diary.correctionsNow(pageId).count { it.status == CorrectionStatus.PENDING }
            // El aviso de «Verificar» (p. ej. «1 de 2 bien reescritas») ya no vale: se cambia por lo que queda.
            setPhase(_state.value.phase, panelStatus())
            if (left == 0) {
                react(MascotMood.HAPPY)
                _feedback.trySend(Feedback.SUCCESS)
                c.onSceneFinished?.invoke(_state.value.page)
            }
        }
    }

    private fun providerName(id: String) = when (id) {
        ProviderId.GEMINI -> "Gemini"
        ProviderId.AZURE -> "Azure OpenAI"
        ProviderId.CLAUDE -> "Claude"
        else -> id
    }

    private fun setPhase(phase: Phase, message: String? = _state.value.message) =
        _state.update { it.copy(phase = phase, message = message) }

    @Volatile private var deleted = false
    @Volatile private var cleared = false

    fun deletePage(onDone: () -> Unit) {
        val page = _state.value.page ?: return
        deleted = true
        saveJob?.cancel()
        sharedReviews.update { it - pageId }
        viewModelScope.launch {
            c.diary.deletePage(page.id)
            c.sceneImages.delete(page.id)
            onDone()
        }
    }

    override fun onCleared() {
        cleared = true
        c.openPages -= flush
        if (speechUsed) speech.release()
        // Guardado final: el scope del ViewModel ya se canceló, así que se usa el de la app.
        if (deleted) return
        val page = _state.value.page
        val strokes = _state.value.strokes
        val w = width
        val reviewedLinesChanged = page != null && savedReviewedLineCount >= 0 && page.reviewedLineCount != savedReviewedLineCount

        // Registramos el trabajo de cierre por `pageId` para que reabrir la misma página enseguida
        // espere a que termine antes de leer tinta/estado (evita pisar trazos o borrar la página reabierta).
        fun launchClosing(block: suspend () -> Unit) {
            val prev = closingJobs[pageId]
            val job = c.appScope.launch {
                prev?.join()
                saveMutex.withLock { block() }
            }
            closingJobs[pageId] = job
            job.invokeOnCompletion { closingJobs.remove(pageId, job) }
        }

        if (page == null) {
            // Saliste antes de que `init` terminara de leer `diary.page(pageId)`: si era un borrador vacío, borrarlo.
            launchClosing {
                val stored = c.diary.page(pageId) ?: return@launchClosing
                if (stored.status == PageStatus.DRAFT && stored.confirmedText.isNullOrBlank() && c.diary.ink(pageId) == null) {
                    c.diary.deletePage(pageId)
                }
            }
            return
        }
        val emptyDraft = page.status == PageStatus.DRAFT && page.confirmedText.isNullOrBlank()
        if (!strokesLoaded) {
            // Saliste antes de que cargara la tinta guardada: la lista en memoria no es la página.
            launchClosing {
                val saved = c.diary.ink(page.id)
                when {
                    // Alcanzaste a escribir algo: va después de lo que ya estaba guardado.
                    strokes.isNotEmpty() && w > 0f ->
                        c.diary.saveInk(
                            page.id,
                            InkSerializer.toJson(InkSerializer.fromJson(saved, w) + strokes, w),
                            w.toInt(),
                            System.currentTimeMillis(),
                            reviewedLineCount = if (reviewedLinesChanged) page.reviewedLineCount else null,
                        )
                    // Página abierta por error y sin nada escrito ni guardado: se borra.
                    saved == null && emptyDraft -> c.diary.deletePage(page.id)
                    reviewedLinesChanged -> c.diary.saveReviewedLineCount(page.id, page.reviewedLineCount, System.currentTimeMillis())
                }
            }
            return
        }
        // Página abierta por error y sin escribir nada: se borra en vez de quedar vacía en la lista.
        if (strokes.isEmpty() && emptyDraft) {
            launchClosing { c.diary.deletePage(page.id) }
            return
        }
        // Solo la tinta (y `reviewedLineCount` si se movieron líneas con «+ Línea»/Deshacer) y solo si cambió:
        // una revisión que sigue en curso puede cambiar el estado después de esto. Sin trazos no queda tinta guardada.
        val inkChanged = w > 0f && strokes !== savedStrokes
        if (inkChanged || reviewedLinesChanged) {
            launchClosing {
                if (inkChanged) {
                    val json = if (strokes.isEmpty()) null else inkWriter.toJson(strokes, w)
                    c.diary.saveInk(
                        page.id,
                        json,
                        w.toInt(),
                        System.currentTimeMillis(),
                        reviewedLineCount = if (reviewedLinesChanged) page.reviewedLineCount else null,
                    )
                } else {
                    c.diary.saveReviewedLineCount(page.id, page.reviewedLineCount, System.currentTimeMillis())
                }
            }
        }
    }

    // El init va al final de la clase a propósito. Kotlin inicializa los campos en el orden en que
    // aparecen, y lo que se lanza aquí puede correr dentro del constructor (si la base contesta sin
    // pausa, todo el primer tramo se ejecuta antes de que el constructor termine). Con el init arriba,
    // `saveMutex`, `readCache` y `lineTexts` todavía no existían (NullPointerException al abrir una
    // página, visto en Actions el 2026-11-30) y sus valores iniciales podían borrar lo que el init ya
    // había cargado (lo leído de cada renglón de la escena). Un campo nuevo va arriba de este bloque.
    init {
        c.openPages += flush
        // Los dibujos de fábrica y los nuevos entran al diccionario de la escena: uno que llega mientras
        // la página está abierta (se terminaron de leer al abrir la app, o Claude terminó de dibujar)
        // aparece enseguida si su palabra ya está escrita.
        viewModelScope.launch {
            c.sceneDrawings.all.collect { list ->
                lexicon = SceneDictionary.withCustom(list)
                if (isScene) {
                    val text = if (lineTexts.isEmpty()) _state.value.page?.confirmedText.orEmpty() else liveText()
                    detected = withContext(Dispatchers.Default) { lexicon.detect(text, c.kiwi.loadedOrNull()) }
                    publishScene()
                }
            }
        }
        viewModelScope.launch {
            // Si una instancia previa de esta misma página todavía está guardando al cerrarse, esperamos primero.
            closingJobs[pageId]?.join()
            val page = c.diary.page(pageId)
            if (page == null) {
                // Sin página no hay dónde guardar: antes la hoja se mostraba igual y lo escrito se perdía.
                _state.update { it.copy(missing = true) }
                return@launch
            }
            // Lo que ya se leyó de cada renglón de la escena la última vez: no se lee todo de nuevo.
            if (page.kind == PageKind.SCENE) readCache.putAll(SceneData.parse(page.sceneJson).reads)
            showPage(page)
            tryLoadStrokes()
            // Saliste mientras la IA revisaba y volviste: se espera a que termine y se relee la página,
            // para no pisar con el estado viejo lo que la revisión guarde.
            if (pageId in reviewing.value) {
                setPhase(Phase.Busy("La IA sigue revisando esta página…"))
                reviewing.first { pageId !in it }
                val outcome = reviewOutcomes.remove(pageId)
                val fresh = c.diary.page(pageId) ?: return@launch
                showPage(fresh)
                _state.update { it.copy(reviewSeq = it.reviewSeq + 1) }
                val notice = when {
                    outcome != null && !outcome.success -> outcome.message
                    outcome != null && outcome.success -> outcome.message ?: "La revisión terminó mientras no estabas. Reescribe las correcciones y pulsa “Verificar”."
                    fresh.status == PageStatus.REVIEWED -> "La revisión terminó mientras no estabas. Reescribe las correcciones y pulsa “Verificar”."
                    else -> null
                }
                setPhase(Phase.Writing, notice)
            }
            c.database.syncDao().observeSelection(pageId).collect { selection ->
                saveMutex.withLock {
                    val local = _state.value.page ?: return@withLock
                    if (selection != null && local.suggestedItems != selection) {
                        val fresh = c.diary.page(pageId) ?: return@withLock
                        showPage(local.copy(suggestedItems = fresh.suggestedItems, sceneJson = fresh.sceneJson))
                    }
                }
            }
        }
    }

    companion object {
        private data class ReviewOutcome(val success: Boolean, val message: String?)

        /** Páginas con una revisión de la IA en curso; sigue aunque salgas de la página. */
        private val reviewing = MutableStateFlow<Set<Long>>(emptySet())
        /** Resultado real (éxito o error) de la última revisión en segundo plano por página. */
        private val reviewOutcomes = ConcurrentHashMap<Long, ReviewOutcome>()
        /** Páginas compartidas con un chat cuya respuesta falta pegar; quedan aunque salgas de la página. */
        private val sharedReviews = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
        /** Guardados/borrados finales de `onCleared()` en curso por `pageId`, para que reabrir espere. */
        private val closingJobs = ConcurrentHashMap<Long, Job>()

        /**
         * Pausa después del último trazo antes de leer el renglón para la escena viva. Leerlo es una
         * pasada del reconocedor de escritura; con menos pausa se leía el mismo renglón varias veces
         * mientras lo ibas escribiendo.
         */
        private const val LIVE_SCENE_DELAY_MS = 2_000L

        /** Al abrir la escena los renglones ya están leídos y guardados: no hace falta esperar tanto. */
        private const val LIVE_SCENE_OPEN_DELAY_MS = 300L

        /** Pausa después del último trazo antes de guardar la página. */
        private const val SAVE_DELAY_MS = 2_500L

        /** Si no paras de escribir, igual se guarda cada tanto. */
        private const val SAVE_MAX_WAIT_MS = 10_000L

        /** Radio mínimo del borrador (px); el normal es ~18 % del alto de línea. */
        private const val MIN_ERASE_RADIUS = 24f
        /** Máximo de sugerencias por llamada de explicaciones (una página trae menos). */
        private const val MAX_EXPLAIN = 12
    }
}

/** «1 corrección», «3 correcciones». */
internal fun countOf(n: Int, one: String, many: String): String = "$n ${if (n == 1) one else many}"
