package com.jorge.koreandiary.ui.workbook

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.text.font.FontWeight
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
import com.jorge.koreandiary.ui.AppButton
import com.jorge.koreandiary.ui.AppOutlinedButton
import com.jorge.koreandiary.ui.AppTag
import com.jorge.koreandiary.ui.AppTextButton
import com.jorge.koreandiary.ui.AppToggle
import com.jorge.koreandiary.ui.CorrectionIntegrityNote
import com.jorge.koreandiary.ui.DrillCard
import com.jorge.koreandiary.workbook.WorkbookPractice
import com.jorge.koreandiary.workbook.WorkbookStore
import com.jorge.koreandiary.ui.formatDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Lista de páginas de workbook trabajadas. */
@Composable
fun WorkbookListScreen(container: AppContainer, onBack: () -> Unit, onOpen: (Long) -> Unit) {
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
            "Sirve para cualquier página de tu libro (student book o workbook). La IA detecta su gramática y tú eliges cuál agregar a tu lista. " +
                "Si tiene ejercicios, te da pistas para combinar la gramática de la lección con las que ya estudiaste. " +
                "Después fotografías lo que escribiste y te dice qué está bien, qué corregir y cómo lo diría un coreano.",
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
        sessions.forEach { s ->
            Card(Modifier.fillMaxWidth().padding(top = 8.dp).clickable { onOpen(s.id) }) {
                Column(Modifier.padding(14.dp)) {
                    Text(formatDate(s.createdAt), style = MaterialTheme.typography.titleSmall)
                    val status = when {
                        s.reviewRaw != null -> "revisada · ${s.exerciseCount} ejercicios"
                        s.hintsRaw != null -> "con pistas · ${s.exerciseCount} ejercicios"
                        s.pagePhotos.size > 1 -> "${s.pagePhotos.size} fotos listas"
                        s.pagePhotos.isNotEmpty() -> "foto lista"
                        else -> "sin foto"
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
fun WorkbookSessionScreen(container: AppContainer, sessionId: Long, onBack: () -> Unit) {
    val vm: WorkbookViewModel = viewModel(key = "workbook-$sessionId") { WorkbookViewModel(container, sessionId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var pendingStage by rememberSaveable { mutableStateOf(WorkbookStage.HINTS) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(vm) {
        vm.shareIntents.collect {
            runCatching { context.startActivity(it) }
                .onFailure { vm.showMessage("No se encontró ninguna app para compartir.", vm.state.value.awaitingPaste ?: WorkbookStage.HINTS) }
        }
    }

    val captureUri = remember(sessionId) {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", container.workbook.captureFile(sessionId))
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) vm.onPhoto(pendingStage, captureUri)
    }
    val gallery = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(WorkbookStore.MAX_PHOTOS_PER_STAGE),
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) vm.onPhotos(pendingStage, uris)
    }
    fun takePhoto(stage: WorkbookStage) {
        pendingStage = stage
        runCatching { camera.launch(captureUri) }
            .onFailure { vm.showMessage("No se pudo abrir la cámara en este dispositivo.", stage) }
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
        else vm.submitPaste(text)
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

    state.lookup?.let { LookupDialog(it, onClose = vm::closeLookup, onBreakdown = vm::breakdown) }
    fun syncAnki() {
        try {
            context.startActivity(AnkiDroid.syncIntent())
        } catch (e: ActivityNotFoundException) {
            vm.showMessage("No se pudo abrir AnkiDroid para sincronizar. Ábrelo y sincroniza desde ahí.")
        }
    }

    if (state.anki.missingTypes.isNotEmpty()) {
        val names = state.anki.missingTypes.joinToString(" ni ") { "«$it»" }
        AlertDialog(
            onDismissRequest = vm::dismissMissingTypes,
            title = { Text("Falta el formato de Maru en AnkiDroid") },
            text = {
                Text(
                    "AnkiDroid no tiene $names. Si lo usas en la PC con Maru, sincroniza AnkiDroid para que llegue y vuelve a enviar: " +
                        "así no queda repetido. Si nunca lo usaste, se crea aquí igual al de Maru."
                )
            },
            confirmButton = { AppButton(onClick = { vm.sendToAnki(createMissing = true) }) { Text("Crearlo y enviar") } },
            dismissButton = {
                Row {
                    AppTextButton(onClick = { vm.dismissMissingTypes(); syncAnki() }) { Text("Sincronizar") }
                    AppTextButton(onClick = vm::dismissMissingTypes) { Text("Cancelar") }
                }
            },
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
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AppTextButton(onClick = onBack) { Text("‹ Workbook") }
            Text(session?.let { formatDate(it.createdAt) } ?: "", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            AppTextButton(onClick = { confirmDelete = true }) { Text("Borrar") }
        }

        // Proveedor elegible en cada paso.
        Text("REVISAR CON", style = MaterialTheme.typography.labelMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            vm.providerOptions.forEach { (id, label) -> AppToggle(label, state.provider == id) { vm.setProvider(id) } }
        }

        // Paso 1: la página (una o varias fotos consecutivas si la indicación sigue en otra página).
        StepHeader("1. La página")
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
                enabled = state.busy == null,
                onRemove = { vm.removePhoto(WorkbookStage.HINTS, it) },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val canAddMore = state.busy == null && pagePhotos.size < WorkbookStore.MAX_PHOTOS_PER_STAGE
            if (pagePhotos.isEmpty()) {
                AppButton(onClick = { takePhoto(WorkbookStage.HINTS) }, enabled = canAddMore) { Text("Tomar foto") }
                AppOutlinedButton(onClick = { pickPhoto(WorkbookStage.HINTS) }, enabled = canAddMore) { Text("Galería") }
            } else {
                AppOutlinedButton(onClick = { takePhoto(WorkbookStage.HINTS) }, enabled = canAddMore) { Text("+ Otra página") }
                AppOutlinedButton(onClick = { pickPhoto(WorkbookStage.HINTS) }, enabled = canAddMore) { Text("+ Galería") }
            }
        }
        if (pagePhotos.isEmpty()) {
            Text(
                "Si el ejercicio sigue en la página siguiente, puedes agregar varias fotos antes de pedir pistas.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        } else {
            val pagesNote = if (pagePhotos.size > 1) " (${pagePhotos.size} páginas)" else ""
            val needsHints = state.hints == null || state.hintsDirty || state.focus != session?.focus.orEmpty()
            val label = when {
                state.hints == null -> "Pedir pistas$pagesNote"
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
        }
        val ankiShowsMessage = state.hints != null &&
            (state.hints!!.vocab.isNotEmpty() || state.hints!!.exercises.isNotEmpty()) &&
            state.anki.ready && state.anki.installed
        StageFeedback(
            stage = WorkbookStage.HINTS,
            state = state,
            showGeneralMessage = !ankiShowsMessage,
            vm = vm,
            onPaste = { pasteFromClipboard(WorkbookStage.HINTS) },
        )

        // Pistas por ejercicio (y la revisión de cada uno, si ya la hay).
        state.hints?.let { hints ->
            val reviewByNumber = state.review?.items?.associateBy { it.number } ?: emptyMap()
            if (hints.grammar.isNotEmpty()) {
                PageGrammarCard(
                    grammar = hints.grammar,
                    known = state.knownGrammar,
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
            hints.exercises.forEach { ex ->
                ExerciseCard(
                    container,
                    ex,
                    reviewByNumber[ex.number],
                    state.knownGrammar,
                    onWord = vm::lookupWord,
                    onItem = vm::explainItem,
                )
            }
            if (hints.vocab.isNotEmpty()) {
                VocabCard(hints.vocab.map { it.form }, state.vocabGloss) { form, gloss -> vm.explainItem(form, isGrammar = false, meaning = gloss) }
            }

            if (hints.exercises.isEmpty()) {
                Text(
                    "Esta página no tiene ejercicios: solo se detectó su gramática y vocabulario.",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                // Paso 2: revisar lo escrito (admite varias páginas consecutivas de respuestas).
                StepHeader("2. Tus respuestas")
                Text(
                    "Resuelve los ejercicios en tu libro, toma una o más fotos y pulsa «Revisar respuestas». Lo que escribiste cuenta para tu repaso" +
                        if (session?.fsrsApplied == true) " (ya se contó en la primera revisión)." else ".",
                    style = MaterialTheme.typography.bodySmall,
                )
                val reviewPhotos = vm.photoFiles(session?.reviewPhotos.orEmpty())
                if (reviewPhotos.isNotEmpty()) {
                    PhotoStrip(
                        photos = reviewPhotos,
                        enabled = state.busy == null,
                        onRemove = { vm.removePhoto(WorkbookStage.REVIEW, it) },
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
                if (reviewPhotos.isNotEmpty()) {
                    val pagesNote = if (reviewPhotos.size > 1) " (${reviewPhotos.size} páginas)" else ""
                    val needsReview = state.review == null || state.reviewDirty
                    val label = if (state.review == null) "Revisar respuestas$pagesNote" else "Revisar otra vez$pagesNote"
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
                    showGeneralMessage = false,
                    vm = vm,
                    onPaste = { pasteFromClipboard(WorkbookStage.REVIEW) },
                )
                state.review?.let { review ->
                    ReviewSummaryCard(review.items)
                }
                // Respuestas que la IA no pudo asociar a un ejercicio de las pistas.
                state.review?.items?.filter { it.number !in hints.exercises.map { e -> e.number } }?.forEach { item ->
                    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) { ReviewBlock(container, item, onWord = vm::lookupWord) } }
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
                    state = state.anki,
                    reviewed = state.review != null,
                    hasExercises = hints.exercises.isNotEmpty(),
                    staleHints = WorkbookCards.hintsLackCardData(hints),
                    staleReview = WorkbookCards.reviewLacksCardData(state.review),
                    enabled = state.busy == null,
                    message = state.message.takeIf { state.messageStage == null },
                    onDismissMessage = vm::dismissMessage,
                    onToggle = vm::toggleAnki,
                    onEditSentence = vm::editAnkiSentence,
                    onResetSentence = vm::resetAnkiSentence,
                    onAddWord = vm::addManualWord,
                    onDismissManualWarning = vm::dismissManualWarning,
                    onRereadHints = { vm.request(WorkbookStage.HINTS) },
                    onRereview = { vm.request(WorkbookStage.REVIEW) },
                    onPermission = { ankiPermission.launch(AnkiDroid.PERMISSION) },
                    onSend = { vm.sendToAnki() },
                    onSync = ::syncAnki,
                    onDecks = vm::setAnkiDecks,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** Progreso, avisos, reintento y pegar respuesta mostrados directamente en el paso donde estás trabajando. */
@Composable
private fun StageFeedback(
    stage: WorkbookStage,
    state: WorkbookUiState,
    showGeneralMessage: Boolean,
    vm: WorkbookViewModel,
    onPaste: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    if (state.busy != null && state.busyStage == stage) {
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = scheme.primary, trackColor = scheme.surfaceContainerHighest)
        Text(state.busy, style = MaterialTheme.typography.bodySmall)
    }
    val showMsg = state.message != null && (state.messageStage == stage || (showGeneralMessage && state.messageStage == null))
    if (showMsg) {
        Text(
            state.message!!,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).clickable { vm.dismissMessage() }.padding(10.dp),
        )
    }
    if (state.failed == stage && state.busy == null) {
        RetryRow(alternative = state.alternative?.label, onRetry = vm::retry, onAlternative = vm::retryWithAlternative)
    }
    if (state.awaitingPaste == stage) {
        AppOutlinedButton(onClick = onPaste) { Text("Pegar respuesta del chat") }
    }
}

/** Resumen de la revisión justo en el paso 2 para confirmar al instante qué resultó bien y qué hay que corregir. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewSummaryCard(items: List<WorkbookReviewItem>) {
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
            Text(
                "El detalle completo aparece arriba dentro de cada ejercicio.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StepHeader(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
}

/** Una o varias fotos consecutivas de un paso, numeradas («Pág. 1», «Pág. 2»…), con zoom y «Quitar». */
@Composable
private fun PhotoStrip(photos: List<Pair<String, File>>, enabled: Boolean, onRemove: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    if (photos.size == 1) {
        val (name, file) = photos.single()
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Pág. 1 · toca la foto para ampliarla", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                AppTextButton(onClick = { onRemove(name) }, enabled = enabled) { Text("Quitar") }
            }
            PhotoPreview(file, Modifier.fillMaxWidth().height(180.dp))
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                photos.forEachIndexed { index, (name, file) ->
                    Column(Modifier.width(165.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Pág. ${index + 1}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                            AppTextButton(onClick = { onRemove(name) }, enabled = enabled) { Text("✕") }
                        }
                        PhotoPreview(file, Modifier.fillMaxWidth().height(180.dp))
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
private fun PhotoPreview(file: File, modifier: Modifier = Modifier.fillMaxWidth().height(180.dp)) {
    var zoomOpen by remember { mutableStateOf(false) }
    val bitmap by produceState<ImageBitmap?>(null, file.path, file.lastModified()) {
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
    if (zoomOpen) ZoomDialog(file) { zoomOpen = false }
}

/** Foto a pantalla completa con zoom (pellizcar) y desplazamiento, para leer la página con detalle. */
@Composable
private fun ZoomDialog(file: File, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        // Versión con centroide (la de 3 parámetros quedó obsoleta).
        val transform = rememberTransformableState { _, zoom, pan, _ ->
            scale = (scale * zoom).coerceIn(1f, 6f)
            offset = if (scale == 1f) Offset.Zero else offset + pan
        }
        val bitmap by produceState<ImageBitmap?>(null, file.path) {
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
                    }
                    val detail = listOfNotNull(g.meaning, g.where, if (isKnown) "ya en tu lista" else null).joinToString(" · ")
                    if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                // Cómo se usa: el diccionario primero, como en el resto de la app.
                AppTextButton(onClick = { onExplain(g.form, g.meaning) }) { Text("Ver") }
            }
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
    ex: WorkbookExercise,
    review: WorkbookReviewItem?,
    known: Set<String>,
    onWord: (String, String) -> Unit,
    onItem: (String, Boolean, String?) -> Unit,
) {
    var showAnswer by remember(ex.number) { mutableStateOf(false) }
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
                    if (h.example.isNotBlank()) TappableKorean(h.example, onWord = { onWord(it, h.example) }, fontSize = 17.sp)
                    if (h.english.isNotBlank()) Text(h.english, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            if (ex.answer.isNotBlank()) {
                AppTextButton(onClick = { showAnswer = !showAnswer }) { Text(if (showAnswer) "Ocultar respuesta" else "Ver respuesta") }
                if (showAnswer) {
                    TappableKorean(ex.answer, onWord = { onWord(it, ex.answer) }, fontSize = 17.sp, color = scheme.tertiary)
                    CorrectionIntegrityNote(ex.answer, container, onInspectWord = onWord)
                }
            }
            review?.let { ReviewBlock(container, it, onWord) }
        }
    }
}

@Composable
private fun ReviewBlock(container: AppContainer, item: WorkbookReviewItem, onWord: (String, String) -> Unit) {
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
        if (item.written.isNotBlank()) TappableKorean(item.written, onWord = { onWord(it, item.written) }, fontSize = 17.sp)
        item.corrected?.let { c ->
            TappableKorean("→ $c", onWord = { onWord(it, c) }, fontSize = 17.sp, color = scheme.tertiary, fontWeight = FontWeight.SemiBold)
            CorrectionIntegrityNote(c, container, onInspectWord = onWord)
        }
        item.natural?.let { n ->
            TappableKorean("Natural: $n", onWord = { onWord(it, n) }, fontSize = 16.sp, color = scheme.secondary)
            CorrectionIntegrityNote(n, container, onInspectWord = onWord)
        }
        val full = item.fullSentence.trim()
        if (full.isNotEmpty() && WorkbookCards.normalized(full) != WorkbookCards.normalized(item.answerSentence)) {
            TappableKorean("Oración: $full", onWord = { onWord(it, full) }, fontSize = 16.sp, color = scheme.onSurfaceVariant)
            CorrectionIntegrityNote(full, container, onInspectWord = onWord)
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
        Text("El significado es el del diccionario; si no la tiene, el de la IA.", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
    }
}
