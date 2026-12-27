package com.jorge.koreandiary.ui.workbook

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.workbook.GrammarSearch
import androidx.compose.ui.semantics.Role
import com.jorge.koreandiary.ai.WorkbookGrammar
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.ai.ReviewStatus
import com.jorge.koreandiary.ai.WorkbookExercise
import com.jorge.koreandiary.ai.WorkbookReviewItem
import com.jorge.koreandiary.anki.AnkiDroid
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.RecordedReview
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.settings.ProviderId
import com.jorge.koreandiary.ui.AppButton
import com.jorge.koreandiary.ui.AppOutlinedButton
import com.jorge.koreandiary.ui.AppTag
import com.jorge.koreandiary.ui.AppTextButton
import com.jorge.koreandiary.ui.AppToggle
import com.jorge.koreandiary.ui.CorrectionIntegrityNote
import com.jorge.koreandiary.ui.DrillCard
import com.jorge.koreandiary.ui.MissingAnkiTypesDialog
import com.jorge.koreandiary.ui.SpeakButton
import com.jorge.koreandiary.ui.UnverifiedBadge
import com.jorge.koreandiary.ui.rememberCopyText
import com.jorge.koreandiary.ui.rememberKoreanVoice
import com.jorge.koreandiary.voice.KoreanSpeech
import com.jorge.koreandiary.workbook.WorkbookPractice
import com.jorge.koreandiary.workbook.WorkbookStore
import com.jorge.koreandiary.ui.formatDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Lista de páginas de workbook trabajadas. */
@Composable
fun WorkbookListScreen(container: AppContainer, onBack: () -> Unit, onOpen: (Long) -> Unit, onAddSentences: (source: String) -> Unit) {
    val sessions by container.workbook.sessions.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { container.workbook.refresh() }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AppTextButton(onClick = onBack) { Text("‹ Diario") }
            Text("Workbook", style = MaterialTheme.typography.titleLarge)
        }
        Text(
            "Sirve para cualquier página de tu libro (student book o workbook). Si la página está en blanco, pide pistas antes de resolverla; " +
                "si ya terminaste la unidad en tu libro, toma foto y pulsa «Ya la resolví: revisar directo» en una sola llamada. " +
                "También puedes hacerla conversando con Gemini, ChatGPT o Claude y traer aquí el resumen.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        AppButton(
            onClick = {
                if (creating) return@AppButton
                creating = true
                scope.launch {
                    try {
                        onOpen(container.workbook.create().id)
                    } finally {
                        creating = false
                    }
                }
            },
            enabled = !creating,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Nueva página") }
        AppOutlinedButton(
            onClick = { onAddSentences(WorkbookCards.source(container.settings.state.value.level, null)) },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("workbook_agregar_oracion"),
        ) { Text("+ Agregar oración a Anki") }
        sessions.forEach { s ->
            val scheme = MaterialTheme.colorScheme
            Card(Modifier.fillMaxWidth().padding(top = 8.dp).clickable { onOpen(s.id) }) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (s.title.isNotBlank()) "${s.title} · ${formatDate(s.createdAt)}" else formatDate(s.createdAt),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        s.unit?.let {
                            Text("Unidad $it", style = MaterialTheme.typography.labelSmall, color = scheme.primary)
                        }
                    }
                    if (s.displayGrammar.isNotEmpty()) {
                        Text(
                            s.displayGrammar.joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = scheme.primary,
                        )
                    }
                    val status = buildList {
                        when {
                            s.reviewRaw != null -> add(
                                if (s.reviewTotal > 0) "revisada · ${s.reviewOk}/${s.reviewTotal} bien"
                                else "revisada · ${s.exerciseCount} ej."
                            )
                            s.hintsRaw != null -> add(
                                if (s.exerciseCount > 0) "con pistas · ${s.exerciseCount} ej."
                                else "solo gramática/vocab"
                            )
                            s.awaitingPaste == WorkbookStage.CHAT.name -> add("en un chat")
                            s.pagePhotos.size > 1 -> add("${s.pagePhotos.size} fotos listas")
                            s.pagePhotos.isNotEmpty() -> add("foto lista")
                            else -> add("sin foto")
                        }
                        if (s.drillTotal > 0) add("voz ${s.drillPassed}/${s.drillTotal}")
                        if (s.ankiSent.isNotEmpty()) add("${s.ankiSent.size} en Anki")
                        when (s.awaitingPaste) {
                            null -> {}
                            WorkbookStage.CHAT.name -> add("falta traer el resumen")
                            else -> add("esperando pegar respuesta")
                        }
                    }.joinToString(" · ")
                    Text(status, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkbookSessionScreen(container: AppContainer, sessionId: Long, onBack: () -> Unit, onAddSentences: (source: String) -> Unit) {
    val vm: WorkbookViewModel = viewModel(key = "workbook-$sessionId") { WorkbookViewModel(container, sessionId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val voice = rememberKoreanVoice()
    val scope = rememberCoroutineScope()
    val copyText = rememberCopyText()
    var pendingStage by rememberSaveable { mutableStateOf(WorkbookStage.HINTS) }
    var confirmDelete by remember { mutableStateOf(false) }
    var editingTitle by rememberSaveable { mutableStateOf(false) }
    var pasteDialogStage by rememberSaveable { mutableStateOf<WorkbookStage?>(null) }
    var onlyPendingFix by rememberSaveable { mutableStateOf(false) }

    fun leaveScreen() {
        vm.deleteIfEmptyDraft()
        onBack()
    }
    BackHandler { leaveScreen() }

    LaunchedEffect(vm) {
        vm.shareIntents.collect {
            runCatching { context.startActivity(it) }
                .onFailure { vm.showMessage("No se encontró ninguna app para compartir.", vm.state.value.awaitingPaste ?: WorkbookStage.HINTS) }
        }
    }

    val captureUri = remember(sessionId) {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", container.workbook.captureFile(sessionId, ensureDir = false))
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) vm.onPhoto(pendingStage, captureUri) else vm.onCameraCancelled()
    }
    val gallery = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(WorkbookStore.MAX_PHOTOS_PER_STAGE),
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) vm.onPhotos(pendingStage, uris)
    }
    fun takePhoto(stage: WorkbookStage) {
        pendingStage = stage
        runCatching {
            container.workbook.captureFile(sessionId, ensureDir = true)
            camera.launch(captureUri)
        }.onFailure { vm.showMessage("No se pudo abrir la cámara en este dispositivo.", stage) }
    }
    fun pickPhoto(stage: WorkbookStage) {
        pendingStage = stage
        runCatching { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            .onFailure { vm.showMessage("No se pudo abrir la galería en este dispositivo.", stage) }
    }
    fun pasteFromClipboard(stage: WorkbookStage) {
        val text = runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        }.getOrNull()
        if (text.isNullOrBlank()) vm.showMessage("El portapapeles está vacío.", stage)
        else vm.submitPaste(text, stageOverride = stage)
    }
    fun copyChatPrompt(summary: Boolean) {
        scope.launch {
            val prompt = vm.chatPrompt(summary) ?: return@launch
            vm.showMessage(
                when {
                    !copyText(prompt) -> "No se pudo copiar al portapapeles."
                    summary -> "Prompt de resumen copiado. Pégalo al final de tu chat, copia lo que responda y tráelo aquí."
                    else -> "Prompt copiado. Pégalo en Gemini, ChatGPT o Claude y agrega ahí la foto de la página."
                },
                WorkbookStage.CHAT,
            )
        }
    }
    val ankiPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.onAnkiPermission(granted)
    }
    // «Decir» en la práctica: el micrófono se pide la primera vez.
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.drillListen() else vm.drillNoMicrophone()
    }
    fun sayWithPermission() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted || state.drill?.listening == true) vm.drillListen() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    val ankiWordsSet = remember(state.anki.words) { state.anki.words.map { it.card.word }.toSet() }
    state.lookup?.let {
        LookupDialog(
            lookup = it,
            onClose = vm::closeLookup,
            onBreakdown = vm::breakdown,
            canAddToAnki = state.hints != null && state.anki.installed,
            alreadyInAnkiList = ankiWordsSet,
            onAddToAnki = vm::addWordFromLookup,
        )
    }
    fun syncAnki() {
        try {
            context.startActivity(AnkiDroid.syncIntent())
        } catch (e: ActivityNotFoundException) {
            vm.showMessage("No se pudo abrir AnkiDroid para sincronizar. Ábrelo y sincroniza desde ahí.")
        }
    }

    pasteDialogStage?.let { stage ->
        var raw by rememberSaveable(stage) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pasteDialogStage = null },
            title = {
                Text(
                    when (stage) {
                        WorkbookStage.HINTS -> "Pegar respuesta de pistas"
                        WorkbookStage.CHAT -> "Pegar el resumen del chat"
                        WorkbookStage.REVIEW, WorkbookStage.DIRECT -> "Pegar respuesta de revisión"
                    }
                )
            },
            text = {
                OutlinedTextField(
                    value = raw,
                    onValueChange = { raw = it },
                    label = { Text("JSON que respondió el chat") },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                AppButton(
                    onClick = {
                        vm.submitPaste(raw, stageOverride = stage)
                        pasteDialogStage = null
                    },
                    enabled = raw.isNotBlank(),
                ) { Text("Aplicar") }
            },
            dismissButton = { AppTextButton(onClick = { pasteDialogStage = null }) { Text("Cancelar") } },
        )
    }

    if (editingTitle) {
        val initial = state.session?.title.orEmpty()
        var draft by rememberSaveable(initial) { mutableStateOf(initial) }
        AlertDialog(
            onDismissRequest = { editingTitle = false },
            title = { Text("Etiqueta de la página") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("Ej. 4A pág. 84 (opcional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                AppButton(onClick = { vm.setTitle(draft); editingTitle = false }) { Text("Guardar") }
            },
            dismissButton = { AppTextButton(onClick = { editingTitle = false }) { Text("Cancelar") } },
        )
    }

    if (state.anki.missingTypes.isNotEmpty()) {
        MissingAnkiTypesDialog(
            names = state.anki.missingTypes,
            onCreate = { vm.sendToAnki(createMissing = true) },
            onSync = ::syncAnki,
            onDismiss = vm::dismissMissingTypes,
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("¿Borrar esta página del workbook?") },
            text = { Text("Se borran las fotos, las pistas y la revisión. Lo que ya contó para tu repaso se conserva.") },
            confirmButton = { AppButton(onClick = { confirmDelete = false; vm.delete(onBack) }) { Text("Borrar") } },
            dismissButton = { AppTextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } },
        )
    }

    val session = state.session
    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val compactPad = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AppTextButton(onClick = ::leaveScreen, contentPadding = compactPad) { Text("‹ Workbook") }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    session?.title?.takeIf { it.isNotBlank() } ?: session?.let { formatDate(it.createdAt) }.orEmpty(),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (session != null && session.title.isNotBlank()) {
                    Text(formatDate(session.createdAt), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
            }
            AppTextButton(onClick = { editingTitle = true }, contentPadding = compactPad) { Text("Nota") }
            AppTextButton(onClick = { confirmDelete = true }, contentPadding = compactPad) { Text("Borrar") }
        }

    val isDirect = session?.directReview == true
    val fromChat = session?.fromChat == true
        // Proveedor elegible en cada paso. Una página hecha en un chat ya no manda fotos a ninguno.
        if (!fromChat) {
            Text("REVISAR CON", style = MaterialTheme.typography.labelMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                vm.providerOptions.forEach { (id, label) -> AppToggle(label, state.provider == id) { vm.setProvider(id) } }
            }
        }

    val step1Stage = if (isDirect) WorkbookStage.DIRECT else WorkbookStage.HINTS
    val activeStep1Stage = when {
        isDirect -> WorkbookStage.DIRECT
        state.busyStage == WorkbookStage.DIRECT || state.messageStage == WorkbookStage.DIRECT ||
            state.failed == WorkbookStage.DIRECT || state.awaitingPaste == WorkbookStage.DIRECT -> WorkbookStage.DIRECT
        else -> WorkbookStage.HINTS
    }

    // Paso 1: la página (en blanco para pedir pistas, o ya resuelta para revisar directo en 1 sola llamada).
    StepHeader(if (isDirect && !fromChat) "1. Tus páginas resueltas" else "1. La página")
        LessonPicker(
            focus = state.focus,
            recent = vm.recentGrammar,
            all = state.myGrammar,
            enabled = state.busy == null,
            onToggle = vm::toggleFocus,
            onClear = vm::clearFocus,
        )
        val pagePhotos = vm.photoFiles(session?.pagePhotos.orEmpty())
        if (pagePhotos.isNotEmpty()) {
            PhotoStrip(
                photos = pagePhotos,
                photoVersion = state.photoVersion,
                enabled = state.busy == null,
                onRemove = { vm.removePhoto(step1Stage, it) },
                onMove = { idx, delta -> vm.reorderPhoto(step1Stage, idx, delta) },
                onRotate = { vm.rotatePhoto(step1Stage, it) },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val canAddMore = state.busy == null && pagePhotos.size < WorkbookStore.MAX_PHOTOS_PER_STAGE
            if (pagePhotos.isEmpty()) {
                if (fromChat) AppOutlinedButton(onClick = { takePhoto(step1Stage) }, enabled = canAddMore) { Text("Tomar foto") }
                else AppButton(onClick = { takePhoto(step1Stage) }, enabled = canAddMore) { Text("Tomar foto") }
                AppOutlinedButton(onClick = { pickPhoto(step1Stage) }, enabled = canAddMore) { Text("Galería") }
            } else {
                AppOutlinedButton(onClick = { takePhoto(step1Stage) }, enabled = canAddMore) { Text("+ Otra página") }
                AppOutlinedButton(onClick = { pickPhoto(step1Stage) }, enabled = canAddMore) { Text("+ Galería") }
            }
        }
        if (fromChat) {
            if (pagePhotos.isEmpty()) {
                Text(
                    "La hiciste en un chat: la foto es opcional, para acordarte de cuál era.",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        } else if (pagePhotos.isEmpty()) {
            Text(
                "Puedes agregar hasta ${WorkbookStore.MAX_PHOTOS_PER_STAGE} páginas consecutivas. " +
                    "Si está en blanco pide pistas; si ya la resolviste a mano, revísala directo sin paso previo.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        } else if (isDirect) {
            if (state.canReplaceReview) {
                ReplaceReviewRow(state.replaceReview, enabled = state.busy == null, onChange = vm::setReplaceReview)
            }
            val pagesNote = if (pagePhotos.size > 1) " (${pagePhotos.size} páginas)" else ""
            val needsDirect = state.review == null || state.reviewDirty || state.replaceReview || state.focus != session.focus
            val directLabel = when {
                state.replaceReview -> "Reemplazar repaso$pagesNote"
                else -> "Revisar directo otra vez$pagesNote"
            }
            if (needsDirect) {
                AppButton(
                    onClick = { vm.request(WorkbookStage.DIRECT) },
                    enabled = state.busy == null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(directLabel) }
            } else {
                AppOutlinedButton(
                    onClick = { vm.request(WorkbookStage.DIRECT) },
                    enabled = state.busy == null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(directLabel) }
            }
        } else {
            val pagesNote = if (pagePhotos.size > 1) " (${pagePhotos.size} páginas)" else ""
            val needsHints = state.hints == null || state.hintsDirty || state.focus != session?.focus.orEmpty()
            val focusHint = if (state.focus.isEmpty()) " · detectar gramática" else " · con ${state.focus.joinToString(" · ")}"
            val label = when {
                state.hints == null -> "Pedir pistas$pagesNote$focusHint"
                state.focus != session?.focus.orEmpty() && state.focus.size > 1 -> "Pedir pistas otra vez con estas gramáticas$pagesNote"
                state.focus != session?.focus.orEmpty() -> "Pedir pistas otra vez con esta gramática$pagesNote"
                else -> "Pedir pistas otra vez$pagesNote"
            }
            if (needsHints) {
                AppButton(
                    onClick = { vm.request(WorkbookStage.HINTS) },
                    enabled = state.busy == null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(label) }
            } else {
                AppTextButton(
                    onClick = { vm.request(WorkbookStage.HINTS) },
                    enabled = state.busy == null,
                ) { Text(label) }
            }
            if (state.hints == null && state.review == null) {
                AppOutlinedButton(
                    onClick = { vm.request(WorkbookStage.DIRECT) },
                    enabled = state.busy == null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Ya la resolví: revisar directo$pagesNote") }
            }
        }
        val ankiShowsMessage = state.hints != null &&
            (state.hints!!.vocab.isNotEmpty() || state.hints!!.exercises.isNotEmpty()) &&
            state.anki.ready && state.anki.installed
        StageFeedback(
            stage = activeStep1Stage,
            state = state,
            // Con el resumen del chat pendiente, los únicos botones de pegar son los suyos.
            hasPhotos = pagePhotos.isNotEmpty() && !fromChat && state.awaitingPaste != WorkbookStage.CHAT,
            showGeneralMessage = !ankiShowsMessage,
            vm = vm,
            onPaste = { pasteFromClipboard(activeStep1Stage) },
            onPasteManual = { pasteDialogStage = activeStep1Stage },
        )
        if (fromChat || state.awaitingPaste == WorkbookStage.CHAT || (session != null && state.hints == null && state.review == null)) {
            ChatCard(
                done = fromChat,
                state = state,
                onCopy = ::copyChatPrompt,
                onReplace = vm::setReplaceReview,
            ) {
                StageFeedback(
                    stage = WorkbookStage.CHAT,
                    state = state,
                    hasPhotos = false,
                    showGeneralMessage = false,
                    vm = vm,
                    onPaste = { pasteFromClipboard(WorkbookStage.CHAT) },
                    onPasteManual = { pasteDialogStage = WorkbookStage.CHAT },
                )
            }
        }

        // Pistas por ejercicio (y la revisión de cada uno, si ya la hay).
        state.hints?.let { hints ->
            val matchedReviews = remember(hints.exercises, state.review) {
                WorkbookPractice.matchReviews(hints.exercises, state.review?.items.orEmpty())
            }
            if (isDirect) {
                state.review?.let { review ->
                    ReviewSummaryCard(review.items, showDetailsAboveHint = false)
                }
                if (state.reviews.isNotEmpty()) {
                    WorkbookReviewsPanel(
                        reviews = state.reviews,
                        unverified = state.unverifiedReviews,
                        onWord = { vm.lookupWord(it, null) },
                        onGrammar = { vm.explainItem(it, isGrammar = true, meaning = null) },
                    )
                }
            }
            if (hints.grammar.isNotEmpty()) {
                PageGrammarCard(
                    grammar = hints.grammar,
                    known = state.knownGrammar,
                    unverified = state.unverifiedGrammar,
                    selected = state.grammarSelection,
                    unit = hints.unit,
                    onToggle = vm::toggleGrammar,
                    onAdd = vm::addSelectedGrammar,
                    onExplain = { form, meaning -> vm.explainItem(form, isGrammar = true, meaning = meaning) },
                )
            }
            Text(
                "Toca una palabra coreana para ver qué dice el diccionario, o una gramática para ver cómo se usa.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            val nonOkCount = remember(matchedReviews) {
                matchedReviews.byExerciseIndex.values.count { it.status != ReviewStatus.OK }
            }
            val okCount = remember(matchedReviews) {
                matchedReviews.byExerciseIndex.values.count { it.status == ReviewStatus.OK }
            }
            if (nonOkCount > 0 && okCount > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppToggle("Todos (${hints.exercises.size})", !onlyPendingFix) { onlyPendingFix = false }
                    AppToggle("Por corregir / mejorar ($nonOkCount)", onlyPendingFix) { onlyPendingFix = true }
                }
            }
            hints.exercises.forEachIndexed { index, ex ->
                val reviewItem = matchedReviews.byExerciseIndex[index]
                if (!onlyPendingFix || reviewItem == null || reviewItem.status != ReviewStatus.OK) {
                    ExerciseCard(
                        container = container,
                        voice = voice,
                        exerciseKey = "$sessionId:$index:${ex.number}",
                        ex = ex,
                        review = reviewItem,
                        known = state.knownGrammar,
                        onWord = vm::lookupWord,
                        onItem = vm::explainItem,
                    )
                }
            }
            if (hints.vocab.isNotEmpty()) {
                VocabCard(hints.vocab.map { it.form }, state.vocabGloss) { form, gloss -> vm.explainItem(form, isGrammar = false, meaning = gloss) }
            }

            if (isDirect) {
                // Practicar correcciones en voz alta (también disponible en revisión directa).
                val drillItems = remember(state.review) { state.review?.let(WorkbookPractice::drill).orEmpty() }
                val drill = state.drill
                if (drill != null) {
                    DrillCard(drill, onClose = vm::closeDrill, onHear = vm::drillHear, onListen = ::sayWithPermission, onNext = vm::drillNext)
                } else if (drillItems.isNotEmpty()) {
                    Text(
                        "Di en voz alta cada corrección y cada versión más natural para fijarlas." +
                            (session.takeIf { it.drillTotal > 0 }?.let { " Última vez: ${it.drillPassed} de ${it.drillTotal}." } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    AppOutlinedButton(onClick = vm::startDrill, enabled = state.busy == null, modifier = Modifier.fillMaxWidth()) {
                        Text("Practicar correcciones")
                    }
                }
            } else if (hints.exercises.isEmpty()) {
                Text(
                    "Esta página no tiene ejercicios: solo se detectó su gramática y vocabulario.",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                // Paso 2: revisar lo escrito (admite varias páginas consecutivas de respuestas).
                StepHeader("2. Tus respuestas")
                Text(
                    if (state.canReplaceReview) {
                        "Si agregaste otra página con «+ Otra página», revisar otra vez suma solo los ítems nuevos. " +
                            "Si la primera foto se leyó mal, marca «Reemplazar el repaso anterior»."
                    } else {
                        "Resuelve los ejercicios en tu libro, toma una o más fotos y pulsa «Revisar respuestas». Lo que escribiste cuenta para tu repaso."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                val reviewPhotos = vm.photoFiles(session?.reviewPhotos.orEmpty())
                if (reviewPhotos.isNotEmpty()) {
                    PhotoStrip(
                        photos = reviewPhotos,
                        photoVersion = state.photoVersion,
                        enabled = state.busy == null,
                        onRemove = { vm.removePhoto(WorkbookStage.REVIEW, it) },
                        onMove = { idx, delta -> vm.reorderPhoto(WorkbookStage.REVIEW, idx, delta) },
                        onRotate = { vm.rotatePhoto(WorkbookStage.REVIEW, it) },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val canAddMore = state.busy == null && reviewPhotos.size < WorkbookStore.MAX_PHOTOS_PER_STAGE
                    if (reviewPhotos.isEmpty()) {
                        AppButton(onClick = { takePhoto(WorkbookStage.REVIEW) }, enabled = canAddMore) { Text("Foto de mis respuestas") }
                        AppOutlinedButton(onClick = { pickPhoto(WorkbookStage.REVIEW) }, enabled = canAddMore) { Text("Galería") }
                    } else {
                        AppOutlinedButton(onClick = { takePhoto(WorkbookStage.REVIEW) }, enabled = canAddMore) { Text("+ Otra página") }
                        AppOutlinedButton(onClick = { pickPhoto(WorkbookStage.REVIEW) }, enabled = canAddMore) { Text("+ Galería") }
                    }
                }
                if (reviewPhotos.isNotEmpty() && state.canReplaceReview) {
                    ReplaceReviewRow(state.replaceReview, enabled = state.busy == null, onChange = vm::setReplaceReview)
                }
                if (reviewPhotos.isNotEmpty()) {
                    val pagesNote = if (reviewPhotos.size > 1) " (${reviewPhotos.size} páginas)" else ""
                    val needsReview = state.review == null || state.reviewDirty || state.replaceReview
                    val label = when {
                        state.review == null -> "Revisar respuestas$pagesNote"
                        state.replaceReview -> "Reemplazar repaso$pagesNote"
                        else -> "Revisar otra vez$pagesNote"
                    }
                    if (needsReview) {
                        AppButton(
                            onClick = { vm.request(WorkbookStage.REVIEW) },
                            enabled = state.busy == null,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(label) }
                    } else {
                        AppOutlinedButton(
                            onClick = { vm.request(WorkbookStage.REVIEW) },
                            enabled = state.busy == null,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(label) }
                    }
                }
                StageFeedback(
                    stage = WorkbookStage.REVIEW,
                    state = state,
                    hasPhotos = reviewPhotos.isNotEmpty(),
                    showGeneralMessage = false,
                    vm = vm,
                    onPaste = { pasteFromClipboard(WorkbookStage.REVIEW) },
                    onPasteManual = { pasteDialogStage = WorkbookStage.REVIEW },
                )
                state.review?.let { review ->
                    ReviewSummaryCard(review.items)
                }
                if (state.reviews.isNotEmpty()) {
                    WorkbookReviewsPanel(
                        reviews = state.reviews,
                        unverified = state.unverifiedReviews,
                        onWord = { vm.lookupWord(it, null) },
                        onGrammar = { vm.explainItem(it, isGrammar = true, meaning = null) },
                    )
                }
                // Respuestas que la IA no pudo asociar a ningún ejercicio de las pistas (sin perder ninguna).
                matchedReviews.unmatched.forEach { item ->
                    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) { ReviewBlock(container, voice, item, onWord = vm::lookupWord) } }
                }

                // Practicar las correcciones en voz alta, como en la conversación.
                val drillItems = remember(state.review) { state.review?.let(WorkbookPractice::drill).orEmpty() }
                val drill = state.drill
                if (drill != null) {
                    DrillCard(drill, onClose = vm::closeDrill, onHear = vm::drillHear, onListen = ::sayWithPermission, onNext = vm::drillNext)
                } else if (drillItems.isNotEmpty()) {
                    Text(
                        "Di en voz alta cada corrección y cada versión más natural para fijarlas." +
                            (session?.takeIf { it.drillTotal > 0 }?.let { " Última vez: ${it.drillPassed} de ${it.drillTotal}." } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    AppOutlinedButton(onClick = vm::startDrill, enabled = state.busy == null, modifier = Modifier.fillMaxWidth()) {
                        Text("Practicar correcciones")
                    }
                }
            }

            if (hints.vocab.isNotEmpty() || hints.exercises.isNotEmpty()) {
                StepHeader("Tarjetas para Anki")
                AnkiSection(
                    container = container,
                    voice = voice,
                    state = state.anki,
                    reviewed = state.review != null,
                    hasExercises = hints.exercises.isNotEmpty(),
                    // Lo de un chat no se vuelve a pedir desde aquí: se trae otra vez el resumen.
                    staleHints = !fromChat && WorkbookCards.hintsLackCardData(hints),
                    staleReview = !fromChat && WorkbookCards.reviewLacksCardData(state.review),
                    enabled = state.busy == null,
                    message = state.message.takeIf { state.messageStage == null },
                    onDismissMessage = vm::dismissMessage,
                    onToggle = vm::toggleAnki,
                    onSelectAll = vm::setSectionSelected,
                    onEditWord = vm::editAnkiWord,
                    onResetWord = vm::resetAnkiWord,
                    onRemoveManualWord = vm::removeManualWord,
                    onEditSentence = vm::editAnkiSentence,
                    onResetSentence = vm::resetAnkiSentence,
                    onAddWord = { text, allow -> vm.addManualWord(text, allowUnverified = allow) },
                    onDismissManualWarning = vm::dismissManualWarning,
                    onWordLookup = vm::lookupWord,
                    onRereadHints = { vm.request(if (isDirect) WorkbookStage.DIRECT else WorkbookStage.HINTS) },
                    onRereview = { vm.request(if (isDirect) WorkbookStage.DIRECT else WorkbookStage.REVIEW) },
                    onPermission = { ankiPermission.launch(AnkiDroid.PERMISSION) },
                    onSend = { vm.sendToAnki() },
                    onSync = ::syncAnki,
                    onDecks = vm::setAnkiDecks,
                    onPut = vm::putInAnki,
                )
            }
        }
        // Una oración que la página no trajo: la del audio del ejercicio, una foto de otra parte o una que escribas.
        AppOutlinedButton(
            onClick = { onAddSentences(WorkbookCards.source(container.settings.state.value.level, state.hints?.unit ?: state.session?.unit)) },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        ) { Text("+ Agregar oración a Anki") }
        Spacer(Modifier.height(16.dp))
    }
    state.quickNotice?.let { notice ->
        Surface(
            color = scheme.inverseSurface,
            contentColor = scheme.inverseOnSurface,
            tonalElevation = 4.dp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(16.dp)
                .clickable { vm.dismissQuickNotice() },
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(notice, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Text("OK", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    }
}

/**
 * Hacer la página conversando con una IA externa (D-33), como «Chat externo»: el prompt para empezar, el de resumen y
 * traer lo que hicieron ([feedback]). [done]: ya se trajo; queda pedirlo otra vez por si seguiste en el chat o faltó algo.
 */
@Composable
private fun ChatCard(
    done: Boolean,
    state: WorkbookUiState,
    onCopy: (summary: Boolean) -> Unit,
    onReplace: (Boolean) -> Unit,
    feedback: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val enabled = state.busy == null
    Column(
        Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(if (done) "Hecha en un chat" else "O hazla en un chat", style = MaterialTheme.typography.titleSmall)
        if (!done) {
            Text(
                "Conversando con Gemini, ChatGPT o Claude, con tu suscripción: te da pistas y corrige cada respuesta. " +
                    "La foto va en el chat; aquí no hace falta.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            AppOutlinedButton(onClick = { onCopy(false) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text("Copiar prompt para empezar")
            }
        }
        Text(
            if (done) "Si seguiste en el chat o faltó algo, trae el resumen otra vez: suma solo lo nuevo."
            else "Al terminar, o si ya la hiciste en un chat por tu cuenta, pega este otro prompt al final de ese chat y trae su respuesta.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        AppOutlinedButton(onClick = { onCopy(true) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text("Copiar prompt de resumen")
        }
        if (done && state.canReplaceReview && state.awaitingPaste == WorkbookStage.CHAT) {
            ReplaceReviewRow(state.replaceReview, enabled = enabled, onChange = onReplace)
        }
        feedback()
    }
}

/** «Reemplazar el repaso anterior de esta página»: lo que ya contó se borra y se cuenta otra vez. */
@Composable
private fun ReplaceReviewRow(checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(
            "Reemplazar el repaso anterior de esta página",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

/** Progreso, avisos, reintento y pegar respuesta mostrados directamente en el paso donde estás trabajando. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StageFeedback(
    stage: WorkbookStage,
    state: WorkbookUiState,
    hasPhotos: Boolean,
    showGeneralMessage: Boolean,
    vm: WorkbookViewModel,
    onPaste: () -> Unit,
    onPasteManual: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    if (state.busy != null && state.busyStage == stage) {
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = scheme.primary, trackColor = scheme.surfaceContainerHighest)
        Text(state.busy, style = MaterialTheme.typography.bodySmall)
    }
    val msg = state.message
    val showMsg = msg != null && (state.messageStage == stage || (showGeneralMessage && state.messageStage == null))
    if (showMsg) {
        Text(
            msg,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).clickable { vm.dismissMessage() }.padding(10.dp),
        )
    }
    if (state.failed == stage && state.busy == null) {
        RetryRow(alternative = state.alternative?.label, onRetry = vm::retry, onAlternative = vm::retryWithAlternative)
    }
    if (state.awaitingPaste == stage || (state.provider == ProviderId.SHARE && hasPhotos)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AppOutlinedButton(onClick = onPaste, enabled = state.busy == null) { Text("Pegar del portapapeles") }
            AppTextButton(onClick = onPasteManual, enabled = state.busy == null) { Text("Pegar en caja") }
        }
    }
}

/** Panel plegable «REPASADO · N» (paridad con Diario/Escenas, D-12) para inspeccionar qué contó para FSRS. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkbookReviewsPanel(
    reviews: List<RecordedReview>,
    unverified: Set<String>,
    onWord: (String) -> Unit,
    onGrammar: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var expanded by rememberSaveable { mutableStateOf(false) }
    val failed = reviews.count { it.isFailed }
    val ordered = remember(reviews) {
        reviews.sortedWith(
            compareBy<RecordedReview> {
                when {
                    it.isFailed -> 0
                    it.isNew -> 1
                    it.isSuggested -> 2
                    else -> 3
                }
            }.thenBy { it.label }
        )
    }
    Column(
        Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildString {
                    append("REPASADO · ${reviews.size}")
                    if (failed > 0) append(" · $failed ${if (failed == 1) "fallo" else "fallos"}")
                    if (unverified.isNotEmpty()) append(" · ${unverified.size} sin diccionario")
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (failed > 0) scheme.error else scheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            AppTextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Plegar" else "Ver") }
        }
        if (expanded) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ordered.forEach { item ->
                    val badge = when {
                        item.isFailed -> "✗"
                        item.isNew -> "+"
                        item.isSuggested -> "~"
                        else -> "✓"
                    }
                    AppTag(
                        text = "$badge ${item.label}" + if (item.label in unverified) " · no en dicc." else "",
                        accent = item.isFailed || item.isNew,
                        fontSize = 14.sp,
                    ) {
                        if (item.ref.type == ItemType.GRAMMAR) onGrammar(item.label) else onWord(item.label)
                    }
                }
            }
            Text(
                "✓ bien · ~ pista/impreso · + nueva · ✗ fallo. Toca cualquiera para consultar.",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

/** Resumen de la revisión para confirmar al instante qué resultó bien y qué hay que corregir. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewSummaryCard(items: List<WorkbookReviewItem>, showDetailsAboveHint: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    val ok = items.count { it.status == ReviewStatus.OK }
    val fix = items.count { it.status == ReviewStatus.FIX }
    val nat = items.count { it.status == ReviewStatus.NATURAL }
    Column(
        Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            if (items.isEmpty()) "La IA no encontró respuestas escritas en las fotos."
            else "Resumen: $ok bien · $fix por corregir" + if (nat > 0) " · $nat más natural" else "",
            style = MaterialTheme.typography.titleSmall,
        )
        if (items.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items.forEach { item ->
                    val mark = when (item.status) {
                        ReviewStatus.OK -> "✓"
                        ReviewStatus.FIX -> "✗"
                        ReviewStatus.NATURAL -> "~"
                    }
                    AppTag("${item.number} $mark", accent = item.status == ReviewStatus.OK)
                }
            }
            if (showDetailsAboveHint) {
                Text(
                    "El detalle completo aparece arriba dentro de cada ejercicio.",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StepHeader(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
}

/** Una o varias fotos consecutivas de un paso, numeradas («Pág. 1», «Pág. 2»…), con zoom, rotar, ordenar y quitar. */
@Composable
private fun PhotoStrip(
    photos: List<Pair<String, File>>,
    photoVersion: Int,
    enabled: Boolean,
    onRemove: (String) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRotate: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    if (photos.size == 1) {
        val (name, file) = photos.single()
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Pág. 1 · toca para ampliar", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                AppTextButton(onClick = { onRotate(name) }, enabled = enabled) { Text("Rotar") }
                AppTextButton(onClick = { onRemove(name) }, enabled = enabled) { Text("Quitar") }
            }
            PhotoPreview(file, photoVersion, Modifier.fillMaxWidth().height(180.dp))
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val tinyPad = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                photos.forEachIndexed { index, (name, file) ->
                    Column(Modifier.width(175.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Pág. ${index + 1}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                            AppTextButton(
                                onClick = { onRemove(name) },
                                enabled = enabled,
                                modifier = Modifier.defaultMinSize(minWidth = 36.dp, minHeight = 36.dp),
                                contentPadding = tinyPad,
                            ) { Text("✕") }
                        }
                        PhotoPreview(file, photoVersion, Modifier.fillMaxWidth().height(180.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            AppTextButton(
                                onClick = { onMove(index, -1) },
                                enabled = enabled && index > 0,
                                modifier = Modifier.defaultMinSize(minWidth = 36.dp, minHeight = 36.dp),
                                contentPadding = tinyPad,
                            ) { Text("‹") }
                            AppTextButton(
                                onClick = { onRotate(name) },
                                enabled = enabled,
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 36.dp),
                                contentPadding = tinyPad,
                            ) { Text("Rotar", style = MaterialTheme.typography.labelSmall) }
                            AppTextButton(
                                onClick = { onMove(index, +1) },
                                enabled = enabled && index < photos.lastIndex,
                                modifier = Modifier.defaultMinSize(minWidth = 36.dp, minHeight = 36.dp),
                                contentPadding = tinyPad,
                            ) { Text("›") }
                        }
                    }
                }
            }
            Text(
                "Se envían juntas en este orden (${photos.size} páginas). Toca una foto para ampliarla.",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PhotoPreview(file: File, photoVersion: Int, modifier: Modifier = Modifier.fillMaxWidth().height(180.dp)) {
    var zoomOpen by remember { mutableStateOf(false) }
    val bitmap by produceState<ImageBitmap?>(null, file.path, file.lastModified(), photoVersion) {
        value = withContext(Dispatchers.IO) {
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            BitmapFactory.decodeFile(file.path, opts)?.asImageBitmap()
        }
    }
    bitmap?.let {
        Image(
            bitmap = it,
            contentDescription = "Foto (toca para ampliar)",
            contentScale = ContentScale.Fit,
            modifier = modifier
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                .clickable { zoomOpen = true },
        )
    }
    if (zoomOpen) ZoomDialog(file, photoVersion) { zoomOpen = false }
}

/** Foto a pantalla completa con zoom (pellizcar) y desplazamiento, para leer la página con detalle. */
@Composable
private fun ZoomDialog(file: File, photoVersion: Int, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        // Versión con centroide (la de 3 parámetros quedó obsoleta).
        val transform = rememberTransformableState { _, zoom, pan, _ ->
            scale = (scale * zoom).coerceIn(1f, 6f)
            offset = if (scale == 1f) Offset.Zero else offset + pan
        }
        val bitmap by produceState<ImageBitmap?>(null, file.path, file.lastModified(), photoVersion) {
            value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }
        }
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim)) {
            bitmap?.let {
                Image(
                    bitmap = it,
                    contentDescription = "Foto ampliada",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().transformable(transform).graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
                )
            }
            AppButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(16.dp)) { Text("Cerrar") }
        }
    }
}

/**
 * Todas las gramáticas impresas en la página. Solo entran a tu lista las que elijas: la de la lección
 * sí, la de las instrucciones o los textos de alrededor no. Las marcadas ★ son las que la IA cree que enseña la lección.
 */
@Composable
private fun PageGrammarCard(
    grammar: List<WorkbookGrammar>,
    known: Set<String>,
    unverified: Set<String>,
    selected: Set<String>,
    unit: Int?,
    onToggle: (String) -> Unit,
    onAdd: () -> Unit,
    onExplain: (String, String?) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    // Primero las de la lección, luego las que te faltan, al final las que ya tienes.
    val ordered = remember(grammar, known) { grammar.sortedWith(compareBy({ !it.focus }, { it.form in known })) }
    val toAdd = selected.count { it !in known }
    Column(
        Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "GRAMÁTICA DE LA PÁGINA" + (unit?.let { " · UNIDAD $it" } ?: ""),
            style = MaterialTheme.typography.labelMedium,
        )
        Text(
            "Elige la que estás aprendiendo para agregarla a tu lista; el diario te la sugerirá. ★ = parece ser la de esta lección.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        ordered.forEach { g ->
            val isKnown = g.form in known
            Row(
                Modifier.fillMaxWidth()
                    .toggleable(value = isKnown || g.form in selected, enabled = !isKnown, role = Role.Checkbox) { onToggle(g.form) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = isKnown || g.form in selected, onCheckedChange = null, enabled = !isKnown)
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(g.form, fontSize = 17.sp, fontWeight = if (g.focus) FontWeight.SemiBold else FontWeight.Normal)
                        if (g.focus) Text("★", color = scheme.secondary)
                        if (g.form in unverified) UnverifiedBadge()
                    }
                    val detail = listOfNotNull(g.meaning, g.where, if (isKnown) "ya en tu lista" else null).joinToString(" · ")
                    if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                // Cómo se usa: el diccionario primero, como en el resto de la app.
                AppTextButton(onClick = { onExplain(g.form, g.meaning) }) { Text("Ver") }
            }
        }
        if (unverified.isNotEmpty()) {
            Text(
                "«No en dicc.»: no aparece en el diccionario ni en el estándar. Mira en el libro si se leyó bien antes de agregarla.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.error,
            )
        }
        if (toAdd > 0) {
            AppButton(onClick = onAdd, modifier = Modifier.padding(top = 4.dp)) {
                Text(if (toAdd == 1) "Agregar 1 a mi lista" else "Agregar $toAdd a mi lista")
            }
        }
    }
}

/**
 * "¿Qué gramática practicas?": una o varias (las formas de la misma lección, como -다는 것이다 y -다는 점이다;
 * pedido por Jorge el 2026-11-30). Vienen elegidas las últimas; se marcan o desmarcan con un toque entre las
 * recientes o con el buscador (ignora guiones, A/V/N y (으)), o se deja que la IA la detecte en la página.
 */
@Composable
private fun LessonPicker(
    focus: List<String>,
    recent: List<GrammarPoint>,
    all: List<GrammarPoint>,
    enabled: Boolean,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val scheme = MaterialTheme.colorScheme
    val chosen = remember(focus, all) { focus.map { f -> f to all.firstOrNull { it.pattern == f }?.meaning } }
    Column(
        Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(if (focus.size > 1) "GRAMÁTICAS QUE PRACTICAS" else "GRAMÁTICA QUE PRACTICAS", style = MaterialTheme.typography.labelMedium)
                if (chosen.isEmpty()) {
                    Text("Detectar en la página", fontSize = 18.sp, color = scheme.onSurfaceVariant)
                }
                chosen.forEach { (pattern, meaning) ->
                    Text(pattern, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    meaning?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
                }
            }
            AppTextButton(onClick = { open = !open; if (!open) query = "" }, enabled = enabled) { Text(if (open) "Listo" else "Cambiar") }
        }
        if (!open && focus.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "¿Otro capítulo?",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                AppTextButton(onClick = onClear, enabled = enabled) { Text("Detectar en la página") }
            }
        }
        if (open) {
            Text(
                "Puedes marcar varias: las formas de la misma lección. Las pistas no te las repiten: las combinan con gramáticas que ya estudiaste.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AppTag("Detectar en la página", selected = focus.isEmpty(), fontSize = 15.sp) { onClear() }
                // Las elegidas primero (para poder quitarlas), después las recientes.
                (focus + recent.map { it.pattern }).distinct().forEach { p ->
                    AppTag(p, selected = p in focus, fontSize = 15.sp) { onToggle(p) }
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Buscar en tu lista (느라, 텐데, causa…)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (query.isNotBlank()) {
                val results = remember(query, all) { GrammarSearch.search(query, all, limit = 8) }
                if (results.isEmpty()) {
                    Text(
                        "No está en tu lista. Elige “Detectar en la página” y agrégala desde la foto.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                results.forEach { g ->
                    val selected = g.pattern in focus
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(value = selected, role = Role.Checkbox) { onToggle(g.pattern) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = selected, onCheckedChange = null)
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(g.pattern, fontSize = 17.sp)
                            g.meaning?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
                        }
                        Text(
                            listOfNotNull(g.level, g.unit?.let { "u. $it" }).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExerciseCard(
    container: AppContainer,
    voice: KoreanSpeech,
    exerciseKey: String,
    ex: WorkbookExercise,
    review: WorkbookReviewItem?,
    known: Set<String>,
    onWord: (String, String, Int) -> Unit,
    onItem: (String, Boolean, String?) -> Unit,
) {
    var showAnswer by rememberSaveable(exerciseKey) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Ejercicio ${ex.number}", style = MaterialTheme.typography.titleSmall)
            if (ex.ask.isNotBlank()) Text(ex.ask, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            ex.hints.forEach { h ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppTag(h.form, accent = h.isGrammar, fontSize = 16.sp) { onItem(h.form, h.isGrammar, h.use.ifBlank { null }) }
                        Text(
                            h.kind + if (h.form in known) " · de tu lista" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (h.form in known) scheme.secondary else scheme.onSurfaceVariant,
                        )
                    }
                    if (h.use.isNotBlank()) Text(h.use, style = MaterialTheme.typography.bodySmall)
                    if (h.example.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TappableKorean(
                                h.example,
                                onWord = { w, occ -> onWord(w, h.example, occ) },
                                fontSize = 17.sp,
                                modifier = Modifier.weight(1f),
                            )
                            SpeakButton(h.example, voice)
                        }
                    }
                    if (h.english.isNotBlank()) Text(h.english, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            if (ex.answer.isNotBlank()) {
                AppTextButton(onClick = { showAnswer = !showAnswer }) { Text(if (showAnswer) "Ocultar respuesta" else "Ver respuesta") }
                if (showAnswer) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TappableKorean(
                            ex.answer,
                            onWord = { w, occ -> onWord(w, ex.answer, occ) },
                            fontSize = 17.sp,
                            color = scheme.tertiary,
                            modifier = Modifier.weight(1f),
                        )
                        SpeakButton(ex.answer, voice)
                    }
                    CorrectionIntegrityNote(ex.answer, container, onInspectWord = { w, s -> onWord(w, s, 0) })
                }
            }
            review?.let { ReviewBlock(container, voice, it, onWord) }
        }
    }
}

@Composable
private fun ReviewBlock(
    container: AppContainer,
    voice: KoreanSpeech,
    item: WorkbookReviewItem,
    onWord: (String, String, Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val (label, color) = when (item.status) {
        ReviewStatus.OK -> "✓ Bien" to scheme.tertiary
        ReviewStatus.FIX -> "Corregir" to scheme.error
        ReviewStatus.NATURAL -> "Correcto · más natural así" to scheme.secondary
    }
    Column(
        Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("TU RESPUESTA ${item.number} · $label", style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.Medium)
        if (item.written.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TappableKorean(
                    item.written,
                    onWord = { w, occ -> onWord(w, item.written, occ) },
                    fontSize = 17.sp,
                    modifier = Modifier.weight(1f),
                )
                if (item.status == ReviewStatus.OK) SpeakButton(item.written, voice)
            }
        }
        item.corrected?.let { c ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                TappableKorean(
                    "→ $c",
                    onWord = { w, occ -> onWord(w, c, occ) },
                    fontSize = 17.sp,
                    color = scheme.tertiary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                SpeakButton(c, voice)
            }
            CorrectionIntegrityNote(c, container, onInspectWord = { w, s -> onWord(w, s, 0) })
        }
        item.natural?.let { n ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                TappableKorean(
                    "Natural: $n",
                    onWord = { w, occ -> onWord(w, n, occ) },
                    fontSize = 16.sp,
                    color = scheme.secondary,
                    modifier = Modifier.weight(1f),
                )
                SpeakButton(n, voice)
            }
            CorrectionIntegrityNote(n, container, onInspectWord = { w, s -> onWord(w, s, 0) })
        }
        val full = item.fullSentence.trim()
        if (full.isNotEmpty() && WorkbookCards.normalized(full) != WorkbookCards.normalized(item.answerSentence)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TappableKorean(
                    "Oración: $full",
                    onWord = { w, occ -> onWord(w, full, occ) },
                    fontSize = 16.sp,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                SpeakButton(full, voice)
            }
            CorrectionIntegrityNote(full, container, onInspectWord = { w, s -> onWord(w, s, 0) })
        }
        if (item.explanation.isNotBlank()) Text(item.explanation, style = MaterialTheme.typography.bodySmall)
    }
}

/** «Reintentar» el pedido que falló o «Probar con …» el siguiente modelo (Gemini liviano, Azure…). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RetryRow(alternative: String?, onRetry: () -> Unit, onAlternative: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AppOutlinedButton(onClick = onRetry) { Text("Reintentar") }
        alternative?.let { AppOutlinedButton(onClick = onAlternative) { Text("Probar con $it") } }
    }
}

/**
 * Las palabras impresas en la página, cada una con lo que dice el diccionario (si no la tiene, la IA). Al
 * tocarla, «Más sobre esto».
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VocabCard(forms: List<String>, gloss: Map<String, String>, onWord: (String, String?) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("VOCABULARIO DE LA PÁGINA", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            forms.distinct().forEach { form ->
                val meaning = gloss[form]?.takeIf { it.isNotBlank() }
                AppTag(if (meaning != null) "$form · $meaning" else form, fontSize = 15.sp) { onWord(form, meaning) }
            }
        }
        Text("El significado es el del diccionario para esa oración; si no lo tiene, el de la IA.", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
    }
}
