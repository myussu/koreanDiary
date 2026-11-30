package com.jorge.koreandiary.ui.workbook

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.ai.CorrectionRequest
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.ProviderException
import com.jorge.koreandiary.ai.ShareFlow
import com.jorge.koreandiary.ai.WorkbookHints
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.ai.WorkbookReview
import com.jorge.koreandiary.anki.AnkiMiner
import com.jorge.koreandiary.anki.SentenceProposal
import com.jorge.koreandiary.anki.WordProposal
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.ItemSource
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.settings.ProviderId
import com.jorge.koreandiary.workbook.WorkbookSession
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
    val message: String? = null,
    /** Sin API: se compartió con un chat y falta pegar la respuesta de este paso. */
    val awaitingPaste: WorkbookStage? = null,
    /** Gramáticas de la página que ya están en tu lista. */
    val knownGrammar: Set<String> = emptySet(),
    /** Gramáticas marcadas para agregar a tu lista. */
    val grammarSelection: Set<String> = emptySet(),
    /** Gramática de la lección que practicas; null = que la IA la detecte en la página. */
    val focus: String? = null,
    /** Tu lista de gramática, para el buscador del selector. */
    val myGrammar: List<GrammarPoint> = emptyList(),
    /** Las tarjetas de la página para Anki. */
    val anki: AnkiState = AnkiState(),
)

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
            ProviderId.SHARE to "Compartir con un chat",
        ).filter { c.isConfigured(it.first) }

    init {
        val settings = c.settings.state.value
        val default = settings.defaultProvider.takeIf { c.isConfigured(it) }
            ?: providerOptions.first().first
        _state.update { it.copy(provider = default) }
        viewModelScope.launch {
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
            hints?.let { refreshPageGrammar(it) }
            refreshAnki()
        }
    }

    // ---------- Gramática de la lección ----------

    /** La última elegida; si nunca elegiste, la última que agregaste desde una página; si no, que la IA la detecte. */
    private fun defaultFocus(myGrammar: List<GrammarPoint>): String? =
        c.settings.state.value.lessonGrammar.ifBlank { null }
            ?: myGrammar.filter { it.source == ItemSource.WORKBOOK }.maxByOrNull { it.id }?.pattern

    /** Elegir la gramática que practicas (null = detectar en la página). Se recuerda para las páginas siguientes. */
    fun setFocus(pattern: String?) {
        _state.update { it.copy(focus = pattern) }
        c.settings.update { it.copy(lessonGrammar = pattern ?: "") }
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
            // La de la lección (★) pasa a ser la que practicas: las páginas siguientes ya la traen elegida.
            val lesson = chosen.firstOrNull { it.focus }?.let { added[it.form] }?.pattern
            if (lesson != null) {
                c.settings.update { it.copy(lessonGrammar = lesson) }
                val session = _state.value.session
                if (session != null && session.focus == null) {
                    val updated = session.copy(focus = lesson)
                    saveSession(updated)
                    _state.update { it.copy(session = updated, focus = lesson) }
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
                    }
                )
            }
        }
    }

    fun setProvider(id: String) = _state.update { it.copy(provider = id) }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    fun showMessage(text: String) = _state.update { it.copy(message = text) }

    /** Foto de la cámara o la galería. Al guardarla, se pide el paso correspondiente. */
    fun onPhoto(stage: WorkbookStage, source: Uri) {
        viewModelScope.launch {
            val session = _state.value.session ?: return@launch
            _state.update { it.copy(busy = "Preparando la foto…", message = null) }
            try {
                val name = if (stage == WorkbookStage.HINTS) "pagina.jpg" else "respuestas.jpg"
                val file = c.workbook.importPhoto(session.id, source, name)
                c.workbook.captureFile(session.id).delete()
                val updated = if (stage == WorkbookStage.HINTS) session.copy(pagePhoto = file.name) else session.copy(reviewPhoto = file.name)
                saveSession(updated)
                _state.update { it.copy(session = updated, busy = null) }
                request(stage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busy = null, message = "No se pudo guardar la foto: ${e.message}") }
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
        requestJob = viewModelScope.launch {
            val st = _state.value
            val session = st.session ?: return@launch
            val settings = c.settings.state.value
            val photoName = if (stage == WorkbookStage.HINTS) session.pagePhoto else session.reviewPhoto
            if (photoName == null) {
                _state.update { it.copy(message = "Primero toma la foto.") }
                return@launch
            }
            val prompt = when (stage) {
                WorkbookStage.HINTS -> {
                    // Se guarda con qué gramática se pidieron, para la revisión y para reabrir la sesión.
                    if (session.focus != st.focus) {
                        val updated = session.copy(focus = st.focus)
                        saveSession(updated)
                        _state.update { it.copy(session = updated) }
                    }
                    val previous = c.study.previousGrammar(settings.grammarLevelList, st.focus, System.currentTimeMillis())
                    Prompts.workbookHints(settings.level, settings.standardLevel, st.focus, previous)
                }
                WorkbookStage.REVIEW -> {
                    val hints = st.hints ?: run {
                        _state.update { it.copy(message = "Primero pide las pistas de la página.") }
                        return@launch
                    }
                    val lesson = listOfNotNull(_state.value.session?.focus).ifEmpty { hints.grammar.filter { it.focus }.map { it.form } }
                    Prompts.workbookReview(settings.level, settings.standardLevel, hints.exercises, lesson)
                }
            }
            val photo = c.workbook.file(session.id, photoName)
            if (!withContext(Dispatchers.IO) { photo.exists() }) {
                _state.update { it.copy(message = "Esa foto ya no está en este celular (las fotos no viajan en la copia de Google). Toma otra.") }
                return@launch
            }

            if (st.provider == ProviderId.SHARE) {
                _shareIntents.send(ShareFlow.photoIntent(c.app, prompt, photo))
                _state.update { it.copy(awaitingPaste = stage, message = "El prompt también quedó copiado. Copia la respuesta del chat y pégala aquí.") }
                return@launch
            }
            val api = c.apiProvider(st.provider) ?: run {
                _state.update { it.copy(message = "Falta configurar ese proveedor en Ajustes › IA.") }
                return@launch
            }
            val limit = settings.dailyLimit(st.provider)
            if (c.settings.usageToday(st.provider) >= limit) {
                _state.update { it.copy(message = "Llegaste al límite diario de ese proveedor ($limit).") }
                return@launch
            }
            _state.update {
                it.copy(busy = if (stage == WorkbookStage.HINTS) "Leyendo la página y buscando pistas…" else "Revisando tus respuestas…", message = null)
            }
            try {
                val bytes = withContext(Dispatchers.IO) { photo.readBytes() }
                val raw = api.complete(CorrectionRequest(prompt, bytes, "image/jpeg"))
                c.settings.registerUse(st.provider)
                handle(stage, raw)
            } catch (e: ProviderException) {
                _state.update { it.copy(busy = null, message = if (e.offline) "Sin conexión." else e.message) }
            } catch (e: ParseException) {
                _state.update { it.copy(busy = null, message = "No se pudo leer la respuesta: ${e.message}") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busy = null, message = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    fun submitPaste(raw: String) {
        val stage = _state.value.awaitingPaste ?: return
        viewModelScope.launch {
            try {
                handle(stage, raw)
                _state.update { it.copy(awaitingPaste = null) }
            } catch (e: ParseException) {
                _state.update { it.copy(message = "No se pudo leer la respuesta: ${e.message}") }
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
                    it.copy(session = updated, hints = hints, busy = null, message = "$exercisesNote$vocabNote$grammarNote")
                }
                refreshPageGrammar(hints)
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
                    val usage = c.study.applyUsage(review.used, suggested, System.currentTimeMillis(), pageId = null)
                    updated = updated.copy(fsrsApplied = true, reviewedItems = usage.reviewed)
                    fsrsNote = " ${usage.reviewed} ítems repasados" +
                        (if (usage.newWords + usage.newGrammar > 0) " (${usage.newWords + usage.newGrammar} nuevos)" else "") + "."
                }
                saveSession(updated)
                val ok = review.items.count { it.status == com.jorge.koreandiary.ai.ReviewStatus.OK }
                _state.update {
                    it.copy(session = updated, review = review, busy = null, message = "$ok de ${review.items.size} respuestas bien.$fsrsNote")
                }
                refreshAnki()
            }
        }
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
                WorkbookCards.words(hints, c.dictionary, c.catalog, analyzer, source, month) to
                    WorkbookCards.sentences(hints, st.review, session.focus, c.dictionary, analyzer, source, month)
            }
            val permitted = miner.droid.permitted()
            val inAnki = session.ankiSent + miner.alreadyInAnki(words.map { it.card }, sentences.map { it.card })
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

    fun toggleAnki(key: String) = _state.update { st ->
        val a = st.anki
        if (key in a.inAnki || a.sending != null) st
        else st.copy(anki = a.copy(selected = if (key in a.selected) a.selected - key else a.selected + key))
    }

    /** Respuesta al pedido del permiso de AnkiDroid. */
    fun onAnkiPermission(granted: Boolean) {
        if (granted) {
            refreshAnki()
        } else {
            _state.update {
                it.copy(message = "Sin ese permiso la app no puede escribir en AnkiDroid. Si lo negaste dos veces, dalo en los ajustes de Android: Apps › esta app › Permisos.")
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
            _state.update { it.copy(anki = it.anki.copy(sending = "Preparando…", missingTypes = emptyList()), message = null) }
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
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(anki = it.anki.copy(sending = null), message = "No se pudo mandar a AnkiDroid: ${e.message ?: e.javaClass.simpleName}")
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
}
