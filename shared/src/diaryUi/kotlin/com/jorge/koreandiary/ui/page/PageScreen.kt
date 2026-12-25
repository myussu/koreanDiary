package com.jorge.koreandiary.ui.page

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.data.AnnotatedItem
import com.jorge.koreandiary.data.RecordedReview
import com.jorge.koreandiary.data.db.Correction
import com.jorge.koreandiary.data.CorrectionType
import com.jorge.koreandiary.data.db.CorrectionStatus
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.PageKind
import com.jorge.koreandiary.data.db.PageStatus
import com.jorge.koreandiary.ink.InkCanvas
import com.jorge.koreandiary.ink.InkScrollState
import com.jorge.koreandiary.ink.InkTool
import com.jorge.koreandiary.ink.rememberInkScrollState
import com.jorge.koreandiary.mascot.MascotMood
import com.jorge.koreandiary.settings.ProviderId
import com.jorge.koreandiary.ai.ReviewLevels
import com.jorge.koreandiary.ui.AppButton
import com.jorge.koreandiary.ui.AppOutlinedButton
import com.jorge.koreandiary.ui.AppTag
import com.jorge.koreandiary.ui.CorrectionChangeText
import com.jorge.koreandiary.ui.CorrectionIntegrityNote
import com.jorge.koreandiary.ui.ExplainRetryRow
import com.jorge.koreandiary.ui.OfflineWordLookupDialog
import com.jorge.koreandiary.ui.TappableKoreanText
import com.jorge.koreandiary.ui.AppTextButton
import com.jorge.koreandiary.ui.AppToggle
import com.jorge.koreandiary.ui.LocalPaperStyle
import com.jorge.koreandiary.ui.ExplanationBody
import com.jorge.koreandiary.ui.GrammarActions
import com.jorge.koreandiary.ui.canAskAi
import com.jorge.koreandiary.ui.ReviewLevelsLine
import com.jorge.koreandiary.ui.testIds
import com.jorge.koreandiary.ui.ScrollRow
import com.jorge.koreandiary.ui.fadingEdges
import com.jorge.koreandiary.ui.formatDate
import com.jorge.koreandiary.ui.pageStatusLabel
import com.jorge.koreandiary.ui.paperBackground
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun PageScreen(container: AppContainer, pageId: Long, onBack: () -> Unit) {
    val vm: PageViewModel = viewModel(key = "page-$pageId") { PageViewModel(container, pageId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val corrections by vm.corrections.collectAsStateWithLifecycle()
    val sentenceNumbers by vm.sentenceNumbers.collectAsStateWithLifecycle()
    val pageReviews by vm.pageReviews.collectAsStateWithLifecycle()
    val howTo by vm.howTo.collectAsStateWithLifecycle()
    val explain by vm.explain.collectAsStateWithLifecycle()
    val voice by vm.voice.collectAsStateWithLifecycle()
    val reaction by vm.mascotMood.collectAsStateWithLifecycle()
    var howToOpen by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val settings by container.settings.state.collectAsStateWithLifecycle()
    val paper = LocalPaperStyle.current
    val scheme = MaterialTheme.colorScheme
    var tool by rememberSaveable { mutableStateOf(InkTool.PEN) }
    val density = LocalDensity.current
    // El renglón es una parte fija del ancho de la hoja, igual que la tinta (que se guarda relativa a
    // ese ancho). La primera vez se fija con el renglón de siempre, 64 dp en este celular; desde
    // entonces se usa esa proporción, así la letra sigue sobre sus renglones aunque cambies de celular
    // o de «zoom de pantalla» (con 64 dp fijos quedaba corrida y «Revisar» mezclaba renglones).
    val fullPaperWidth = rememberPaperWidth()
    val lineRatio = when {
        settings.lineRatio > 0f -> settings.lineRatio
        fullPaperWidth.value > 0f -> 64f / fullPaperWidth.value
        else -> 0f
    }
    LaunchedEffect(lineRatio) {
        if (settings.lineRatio <= 0f && lineRatio > 0f) container.settings.update { it.copy(lineRatio = lineRatio) }
    }
    val strokeWidthPx = with(density) { settings.penWidthDp.dp.toPx() }
    // El último toque en la hoja (también el lápiz flotando sobre ella). No es estado: tocar no
    // recompone la pantalla; de él dependen la pantalla encendida y el descanso de la escena viva.
    val lastTouch = remember { longArrayOf((System.nanoTime() / 1_000_000L)) }
    // Pantalla encendida mientras estás en la página: pensar qué escribir no debería apagarla. Pero
    // no para siempre: si pasa un buen rato sin tocar la hoja (dejaste el celular con la página
    // abierta), vuelve a apagarse sola como en cualquier app. Al tocar la hoja se queda otra vez.
    var screenAwake by remember { mutableStateOf(true) }
    KeepPageAwake(screenAwake)
    LaunchedEffect(screenAwake) {
        if (!screenAwake) return@LaunchedEffect
        while (true) {
            val left = lastTouch[0] + KEEP_SCREEN_ON_MS - (System.nanoTime() / 1_000_000L)
            if (left <= 0) break
            delay(left)
        }
        screenAwake = false
    }
    // Al salir de la app (o apagar la pantalla) lo escrito se guarda en el momento, sin esperar la pausa.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.saveNow() }
    val inkScroll = rememberInkScrollState()
    var zoom by remember { mutableFloatStateOf(if (pageZoomEnabled) settings.pageZoom.coerceIn(MIN_ZOOM, MAX_ZOOM) else 1f) }
    LaunchedEffect(zoom) {
        if (!pageZoomEnabled) return@LaunchedEffect
        delay(300)
        if (abs(container.settings.state.value.pageZoom - zoom) > 0.005f) {
            container.settings.update { it.copy(pageZoom = zoom) }
        }
    }
    fun applyZoom(target: Float, anchorY: Float? = null) {
        if (!pageZoomEnabled) return
        val next = target.coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (abs(next - zoom) < 0.001f) return
        inkScroll.keepAnchorOnZoom(zoom, next, anchorY ?: (inkScroll.viewportHeight / 2f))
        zoom = next
    }

    val sharing = HandlePageShare(vm)
    // Android puede cerrar la app mientras estás en el chat: se le deja anotado que falta pegar la respuesta
    // (y si reemplaza el repaso anterior), porque el ViewModel no sobrevive a eso.
    val sharedReview by vm.sharedReview.collectAsStateWithLifecycle()
    var savedSharedReview by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(vm) {
        vm.restoreSharedReview(savedSharedReview)
        vm.sharedReview.collect { savedSharedReview = it }
    }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(vm) {
        vm.feedback.collect {
            haptics.performHapticFeedback(
                when (it) {
                    Feedback.SUCCESS -> HapticFeedbackType.Confirm
                    Feedback.FAIL -> HapticFeedbackType.Reject
                    Feedback.TICK -> HapticFeedbackType.SegmentTick
                }
            )
        }
    }

    val page = state.page
    val pendingCorrections = corrections.count { it.status == CorrectionStatus.PENDING }

    // Al llegar correcciones (o al abrir una página revisada), baja hasta donde toca reescribir. Solo
    // entonces: antes también saltaba con «+ Línea» dentro de la zona revisada y con «Descartar»,
    // lejos del renglón que estabas mirando.
    LaunchedEffect(page?.id, corrections.isNotEmpty(), state.reviewSeq) {
        if (page != null && page.status != PageStatus.DRAFT && corrections.isNotEmpty()) {
            inkScroll.scrollToLine(page.reviewedLineCount)
        }
    }

    // La página ya no existe (se borró por vacía y la pantalla se restauró después): se vuelve atrás en
    // vez de dejar escribir en una hoja que no se puede guardar.
    LaunchedEffect(state.missing) {
        if (state.missing) onBack()
    }

    // Mientras la IA trabaja, la mascota piensa; si no, muestra su última reacción.
    val mascotMood = if (state.phase is Phase.Busy || howTo == HowTo.Asking || explain?.loading == true) MascotMood.THINKING else reaction

    val isScene = page?.kind == PageKind.SCENE
    // La escena viva se queda quieta si no tocas la hoja un rato: sus dibujos y el filtro de acuarela
    // se calculan en cada cuadro y calientan el celular aunque nadie los mire. El lápiz (también
    // flotando sobre la hoja) o un dedo la despiertan; solo cambia `sceneAwake` al dormirse o despertarse.
    var sceneAwake by remember { mutableStateOf(true) }
    LaunchedEffect(sceneAwake) {
        if (!sceneAwake) return@LaunchedEffect
        while (true) {
            val left = lastTouch[0] + SCENE_IDLE_MS - (System.nanoTime() / 1_000_000L)
            if (left <= 0) break
            delay(left)
        }
        sceneAwake = false
    }
    val header: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppTextButton(onClick = onBack) { Text(if (isScene) "‹ Escenas" else "‹ Diario") }
            Text(
                page?.let { formatDate(it.createdAt) } ?: "",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            page?.let { AppTag(pageStatusLabel(it.status), accent = it.status == PageStatus.PENDING, fontSize = 12.sp) }
            if (isScene && page != null) SceneImageActions(container, page.id, vm)
            AppTextButton(onClick = { confirmDelete = true }) { Text("Borrar") }
        }
    }

    // Sugerencias, "¿Cómo digo?", correcciones y avisos: arriba en vertical, al costado en horizontal.
    val panels: @Composable (sideBySide: Boolean) -> Unit = { sideBySide ->
        SuggestionsBar(
            state.suggestions,
            newGrammar = state.newGrammar,
            // Sugerencias que siguen a lo que llevas escrito, también después de revisar (se sigue
            // escribiendo). Igual en el diario y en las escenas.
            onRefresh = vm::refreshSuggestions,
            refreshing = state.refreshing,
            explain = explain,
            onChip = vm::toggleExplain,
            onCloseExplain = vm::closeExplain,
            onRetryExplain = vm::retryExplain,
            onAskExplainParts = vm::askExplainParts,
            onAskAiExplain = vm::askAiExplain,
            onHowTo = { howToOpen = !howToOpen },
            sideBySide = sideBySide,
            mascot = if (settings.showMascot) {
                { PageMascot(container, mascotMood, 36.dp, Modifier.padding(end = 6.dp)) }
            } else null,
        )

        if (howToOpen || howTo != HowTo.Idle) {
            HowToSayPanel(
                state = howTo,
                voice = voice,
                onDictate = vm::dictateHowTo,
                onMore = vm::moreHowTo,
                onAsk = vm::askHowTo,
                onPaste = vm::submitHowToPaste,
                onClose = {
                    howToOpen = false
                    vm.closeHowTo()
                },
            )
        }

        if (corrections.isNotEmpty()) CorrectionsPanel(
            container = container,
            corrections = corrections,
            sentenceNumbers = sentenceNumbers,
            sideBySide = sideBySide,
            onMarkDone = vm::markRewritten,
            onDismissNote = vm::dismissNote,
        )

        if (pageReviews.isNotEmpty()) PageReviewsPanel(
            reviews = pageReviews,
            container = container,
            sideBySide = sideBySide,
        )

        // El aviso nunca tapa la hoja: hasta tres renglones, y la ✕ dice que se quita tocándolo.
        state.message?.let { msg ->
            Surface(
                color = scheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth().clickable { vm.dismissMessage() },
            ) {
                Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Top) {
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text("✕", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }

    val paperAndTools: @Composable ColumnScope.(basePaperWidth: Dp, availableWidth: Dp) -> Unit = { basePaperWidth, availableWidth ->
        // Con la hoja a su ancho base, lo mismo que 64 dp; si la hoja base se achica (pantalla
        // dividida), el renglón se achica con ella, como la tinta. El zoom en PC solo escala la vista
        // sin alterar ni el renglón ni las coordenadas guardadas.
        val basePaperWidthPx = with(density) { basePaperWidth.toPx() }
        val lineHeightPx = if (lineRatio > 0f) basePaperWidthPx * lineRatio else with(density) { 64.dp.toPx() }
        val fitZoom = if (pageZoomEnabled && basePaperWidth.value > 0f) {
            (availableWidth.value / basePaperWidth.value).coerceIn(MIN_ZOOM, MAX_ZOOM)
        } else 1f
        val activeZoom = if (pageZoomEnabled) zoom.coerceIn(MIN_ZOOM, MAX_ZOOM) else 1f
        val visibleSheetWidth = minOf(basePaperWidth * activeZoom, availableWidth)
        val centeredSheet = availableWidth - visibleSheetWidth >= 24.dp
        var viewportHeightPx by remember { mutableFloatStateOf(0f) }
        LaunchedEffect(basePaperWidthPx, lineHeightPx, viewportHeightPx) {
            if (basePaperWidthPx > 0f && viewportHeightPx > 0f) {
                vm.onCanvasSized(basePaperWidthPx, (viewportHeightPx / activeZoom).coerceAtLeast(1f), lineHeightPx)
            }
        }
        val latestZoom by rememberUpdatedState(activeZoom)
        val latestLineHeightPx by rememberUpdatedState(lineHeightPx)
        val latestApplyZoom by rememberUpdatedState<(Float, Float?) -> Unit> { t, ay -> applyZoom(t, ay) }
        val watchTouches = Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    // Solo mira (pasada inicial, sin consumir): el lienzo recibe todo igual.
                    awaitPointerEvent(PointerEventPass.Initial)
                    lastTouch[0] = (System.nanoTime() / 1_000_000L)
                    if (!sceneAwake) sceneAwake = true
                    if (!screenAwake) screenAwake = true
                }
            }
        }
        // En PC la rueda del ratón funciona tanto sobre la hoja como sobre los márgenes vacíos a los lados:
        // rueda = desplazar arriba/abajo, Shift + rueda = izquierda/derecha, Ctrl + rueda = zoom.
        val wheelScroll = if (pageZoomEnabled) {
            Modifier.pointerInput(inkScroll) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        if (change.isConsumed) continue
                        val delta = change.scrollDelta
                        if (delta == Offset.Zero) continue
                        if (event.keyboardModifiers.isCtrlPressed && delta.y != 0f) {
                            val factor = if (delta.y < 0f) ZOOM_WHEEL_FACTOR else 1f / ZOOM_WHEEL_FACTOR
                            latestApplyZoom(latestZoom * factor, change.position.y)
                            change.consume()
                        } else {
                            val step = latestLineHeightPx * latestZoom
                            val dx = if (event.keyboardModifiers.isShiftPressed && delta.x == 0f) delta.y else delta.x
                            val dy = if (event.keyboardModifiers.isShiftPressed && delta.x == 0f) 0f else delta.y
                            if (dy != 0f) inkScroll.scrollBy(dy * step)
                            if (dx != 0f) inkScroll.scrollByX(dx * step)
                            change.consume()
                        }
                    }
                }
            }
        } else {
            Modifier
        }
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .background(if (centeredSheet) scheme.surfaceContainerLowest else paper.background)
                .then(watchTouches)
                .then(wheelScroll),
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(
                if (centeredSheet) Modifier.width(visibleSheetWidth).fillMaxHeight().paperBackground(paper)
                else Modifier.fillMaxSize().paperBackground(paper),
            ) {
                if (centeredSheet) {
                    VerticalDivider(color = scheme.outlineVariant, modifier = Modifier.align(Alignment.CenterStart).fillMaxHeight())
                    VerticalDivider(color = scheme.outlineVariant, modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                }
                // La imagen de la escena, muy suave, y encima la escena viva; la tinta siempre arriba de todo.
                if (isScene && settings.sceneImageBackground && page != null) {
                    SceneImageBackground(container.sceneImages, page.id, dark = paper.background.luminance() < 0.5f)
                }
                // Escena viva: detrás del lienzo, así la tinta queda siempre encima con su contraste.
                if (isScene && settings.liveScene && (state.sceneElements.isNotEmpty() || state.sceneMood != null)) {
                    SceneVignette(
                        state.sceneElements,
                        state.sceneMood,
                        dark = paper.background.luminance() < 0.5f,
                        modifier = Modifier.fillMaxSize(),
                        active = sceneAwake,
                        custom = state.sceneCustom,
                    )
                }
                if (keyboardEntryAvailable && state.strokes.isEmpty()) {
                    page?.confirmedText?.takeIf(String::isNotBlank)?.let { text ->
                        Text(
                            text,
                            modifier = Modifier.align(Alignment.TopStart).padding(20.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = paper.ink,
                        )
                    }
                }
                InkCanvas(
                    strokes = state.strokes,
                    tool = tool,
                    stylusOnly = settings.stylusOnly,
                    lineHeightPx = lineHeightPx,
                    reviewedLines = page?.takeIf { it.status != PageStatus.DRAFT }?.reviewedLineCount ?: 0,
                    inkColor = paper.ink,
                    lineColor = paper.line,
                    reviewedTint = paper.reviewedTint,
                    strokeWidthPx = strokeWidthPx,
                    pressureEnabled = settings.penPressure,
                    onStrokeFinished = vm::addStroke,
                    onErase = vm::eraseAt,
                    onInsertLine = { line ->
                        vm.insertLine(line)
                        // Una inserción por toque, como en Excel; luego se vuelve al lápiz.
                        tool = InkTool.PEN
                    },
                    scroll = inkScroll,
                    zoom = activeZoom,
                    pageWidthPx = basePaperWidthPx,
                    scrollBeyondContent = pageZoomEnabled,
                    handleScrollWheel = !pageZoomEnabled,
                    // Ancho visual escalado por zoom (centrado si sobra espacio). clipToBounds: si el lienzo se achica
                    // (panel abierto), los trazos no se dibujan encima de los botones.
                    modifier = Modifier.align(Alignment.TopCenter).width(visibleSheetWidth).fillMaxHeight().clipToBounds().testTag("hoja").onSizeChanged {
                        viewportHeightPx = it.height.toFloat()
                        vm.onCanvasSized(basePaperWidthPx, (it.height / activeZoom).coerceAtLeast(1f), lineHeightPx)
                    },
                )
            }
            if (pageZoomEnabled && inkScroll.maxOffset > 1f) {
                InkVerticalScrollbar(
                    scroll = inkScroll,
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                        .padding(bottom = if (inkScroll.maxOffsetX > 1f) 14.dp else 0.dp),
                )
            }
            if (pageZoomEnabled && inkScroll.maxOffsetX > 1f) {
                InkHorizontalScrollbar(
                    scroll = inkScroll,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .padding(end = if (inkScroll.maxOffset > 1f) 14.dp else 0.dp),
                )
            }
            (state.phase as? Phase.Busy)?.let { busy ->
                Surface(
                    color = scheme.background.copy(alpha = 0.85f),
                    modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                        // Consumir punteros mientras la IA o el reconocedor trabajan: evita trazos sobre el lienzo debajo.
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    },
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(color = scheme.primary, strokeWidth = 2.dp)
                        Spacer(Modifier.padding(8.dp))
                        Text(busy.message, Modifier.padding(horizontal = 32.dp))
                    }
                }
            }
        }

        // El aviso de «+ Línea» va fuera de la hoja, encima de la barra: antes tapaba el primer renglón,
        // justo donde a veces hay que tocar (pruebas del 2026-11-15).
        if (tool == InkTool.INSERT_LINE) {
            Text(
                "Toca la línea donde quieres una línea vacía: esa y las de abajo bajan un renglón.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onPrimary,
                modifier = Modifier.fillMaxWidth().background(scheme.primary).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        HorizontalDivider(color = scheme.outlineVariant)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Row(
                Modifier.widthIn(max = if (centeredSheet) maxOf(visibleSheetWidth, basePaperWidth) else Dp.Unspecified)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Herramientas a la izquierda (se desplazan si no caben, con un degradado que lo avisa);
                // acciones fijas a la derecha.
                ScrollRow(Modifier.weight(1f)) {
                    AppToggle("Lápiz", tool == InkTool.PEN) { tool = InkTool.PEN }
                    AppToggle("Borrar", tool == InkTool.ERASER) { tool = InkTool.ERASER }
                    AppToggle("+ Línea", tool == InkTool.INSERT_LINE) {
                        tool = if (tool == InkTool.INSERT_LINE) InkTool.PEN else InkTool.INSERT_LINE
                    }
                    AppTextButton(onClick = vm::undo, enabled = state.canUndo) { Text("Deshacer") }
                    AppTextButton(onClick = vm::redo, enabled = state.canRedo) { Text("Rehacer") }
                    if (pageZoomEnabled) {
                        AppTextButton(
                            onClick = { applyZoom(activeZoom - ZOOM_STEP) },
                            enabled = activeZoom > MIN_ZOOM + 0.005f,
                            modifier = Modifier.testTag("zoom_menos"),
                        ) { Text("−") }
                        AppTextButton(
                            onClick = { applyZoom(if (abs(activeZoom - 1f) < 0.02f) fitZoom else 1f) },
                            modifier = Modifier.testTag("zoom_valor"),
                        ) { Text("${(activeZoom * 100).roundToInt()}%") }
                        AppTextButton(
                            onClick = { applyZoom(activeZoom + ZOOM_STEP) },
                            enabled = activeZoom < MAX_ZOOM - 0.005f,
                            modifier = Modifier.testTag("zoom_mas"),
                        ) { Text("+") }
                        if (fitZoom > 1.03f) {
                            val atFit = abs(activeZoom - fitZoom) < 0.03f
                            AppToggle("Ancho", atFit) { applyZoom(if (atFit) 1f else fitZoom) }
                        }
                    }
                }
                val busy = state.phase is Phase.Busy
                if (keyboardEntryAvailable && page != null) KeyboardEntry(vm, page.confirmedText.orEmpty(), !busy && state.phase == Phase.Writing)
                // También al revisar otra vez con un chat: la página sigue «Revisada», pero falta su respuesta.
                if (page?.status == PageStatus.PENDING || sharedReview != null) {
                    AppTextButton(onClick = vm::openPaste, enabled = !busy) { Text("Pegar") }
                }
                if (pendingCorrections > 0) {
                    AppOutlinedButton(onClick = vm::review, enabled = !busy) { Text("Revisar") }
                    AppButton(onClick = vm::verifyRewrite, enabled = !busy) { Text("Verificar") }
                } else {
                    AppButton(onClick = vm::review, enabled = !busy) { Text("Revisar") }
                }
            }
        }
    }

    val latestHeader by rememberUpdatedState<@Composable () -> Unit> { header() }
    val latestPanels by rememberUpdatedState<@Composable (Boolean) -> Unit> { side -> panels(side) }
    val latestPaperAndTools by rememberUpdatedState<@Composable ColumnScope.(Dp, Dp) -> Unit> { base, avail -> paperAndTools(base, avail) }
    // movableContentOf conserva el estado interno (borradores de «¿Cómo digo?», paneles, escena) al cambiar de orientación.
    val movableHeader = remember { movableContentOf { latestHeader() } }
    val movablePanels = remember { movableContentOf<Boolean> { side -> latestPanels(side) } }
    val movablePaperAndTools = remember {
        movableContentOf<Dp, Dp> { base, avail ->
            Column(Modifier.fillMaxSize()) { latestPaperAndTools(this, base, avail) }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(scheme.background)) {
        // La hoja mide siempre el ancho del celular en vertical: lo escrito girado se ve igual al volver.
        val preferredPaper = rememberPaperWidth()
        val minPaperForSide = minOf(preferredPaper, 640.dp)
        // En horizontal sobra ancho: los paneles van a la izquierda (la mano derecha no los tapa)
        // y la hoja usa todo el alto, en vez de quedar aplastada debajo de ellos.
        val sideBySide = maxWidth > maxHeight && maxWidth - minPaperForSide >= 240.dp
        if (sideBySide) {
            // En monitores anchos de PC se acota la barra lateral para no dejar un vacío negro enorme:
            // la hoja queda centrada con bordes suaves y el zoom permite aprovechar el espacio a los lados.
            val minSide = minOf(320.dp, maxWidth - minPaperForSide)
            val sidebarWidth = (maxWidth - preferredPaper).coerceIn(minSide, 460.dp)
            val rightPaneWidth = maxWidth - sidebarWidth
            val basePaperWidth = minOf(preferredPaper, rightPaneWidth)
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.width(sidebarWidth).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    movableHeader()
                    movablePanels(true)
                }
                VerticalDivider(color = scheme.outlineVariant)
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    movablePaperAndTools(basePaperWidth, rightPaneWidth)
                }
            }
        } else {
            val totalWidth = maxWidth
            val basePaperWidth = minOf(preferredPaper, totalWidth)
            Column(Modifier.fillMaxSize()) {
                movableHeader()
                movablePanels(false)
                HorizontalDivider(color = scheme.outlineVariant)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    movablePaperAndTools(basePaperWidth, totalWidth)
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (isScene) "¿Borrar esta escena?" else "¿Borrar esta página?") },
            text = { Text("Se borran la escritura, las correcciones y las oraciones. Lo que ya contó para tu repaso se conserva.") },
            confirmButton = { AppButton(onClick = { confirmDelete = false; vm.deletePage(onBack) }) { Text("Borrar") } },
            dismissButton = { AppTextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } },
        )
    }

    when (val phase = state.phase) {
        is Phase.Confirm -> {
            // Solo proveedores configurados; el predeterminado primero.
            val options = listOf(
                ProviderId.SHARE to "Compartir con un chat",
                ProviderId.GEMINI to "Gemini",
                ProviderId.AZURE to "Azure OpenAI",
                ProviderId.CLAUDE to "Claude",
            ).filter { container.isConfigured(it.first) }
                .sortedByDescending { it.first == settings.defaultProvider }
            ConfirmDialog(
                phase = phase,
                options = options,
                onRereadWithAi = vm::rereadWithAi,
                onConfirm = vm::confirm,
                onDismiss = vm::cancelConfirm,
            )
        }
        Phase.AwaitingPaste -> if (!sharing) PasteDialog(onSubmit = vm::submitPasted, onDismiss = vm::cancelConfirm)
        else -> Unit
    }
}

/** Cuánto sigue moviéndose la escena viva después del último toque en la hoja. */
private const val SCENE_IDLE_MS = 30_000L

/** Cuánto se mantiene la pantalla encendida sin que toques la hoja. */
private const val KEEP_SCREEN_ON_MS = 5 * 60_000L

private const val MIN_ZOOM = 0.75f
private const val MAX_ZOOM = 2.5f
private const val ZOOM_STEP = 0.15f
private const val ZOOM_WHEEL_FACTOR = 1.12f

/** Barra de desplazamiento vertical arrastrable para la hoja en PC. */
@Composable
private fun InkVerticalScrollbar(scroll: InkScrollState, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    var dragging by remember { mutableStateOf(false) }
    var trackHeight by remember { mutableFloatStateOf(0f) }
    Canvas(
        modifier
            .width(14.dp)
            .onSizeChanged { trackHeight = it.height.toFloat() }
            .pointerInput(scroll) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    val maxOff = scroll.maxOffset
                    val h = trackHeight
                    if (maxOff <= 1f || h <= 1f) return@awaitEachGesture
                    val total = scroll.viewportHeight + maxOff
                    val thumbH = (h * (scroll.viewportHeight / total)).coerceIn(36f, h)
                    val scrollable = (h - thumbH).coerceAtLeast(1f)
                    val thumbTop = scrollable * (scroll.offset / maxOff)
                    if (down.position.y < thumbTop || down.position.y > thumbTop + thumbH) {
                        scroll.scrollTo(((down.position.y - thumbH / 2f) / scrollable) * maxOff)
                    }
                    dragging = true
                    down.consume()
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val dy = change.positionChange().y
                            if (dy != 0f) {
                                val curMax = scroll.maxOffset
                                val curTotal = scroll.viewportHeight + curMax
                                val curThumbH = (trackHeight * (scroll.viewportHeight / curTotal)).coerceIn(36f, trackHeight)
                                val curScrollable = (trackHeight - curThumbH).coerceAtLeast(1f)
                                scroll.scrollBy((dy / curScrollable) * curMax)
                                change.consume()
                            }
                        }
                    } finally {
                        dragging = false
                    }
                }
            },
    ) {
        val maxOff = scroll.maxOffset
        if (maxOff <= 1f || size.height <= 1f) return@Canvas
        val total = scroll.viewportHeight + maxOff
        val thumbH = (size.height * (scroll.viewportHeight / total)).coerceIn(36f, size.height)
        val scrollable = (size.height - thumbH).coerceAtLeast(1f)
        val thumbTop = scrollable * (scroll.offset / maxOff).coerceIn(0f, 1f)
        val barW = if (dragging) 7.dp.toPx() else 5.dp.toPx()
        drawRoundRect(
            color = color.copy(alpha = if (dragging) 0.72f else 0.42f),
            topLeft = Offset(size.width - barW - 3.dp.toPx(), thumbTop),
            size = Size(barW, thumbH),
            cornerRadius = CornerRadius(barW / 2f, barW / 2f),
        )
    }
}

/** Barra de desplazamiento horizontal arrastrable cuando el zoom supera el ancho disponible en PC. */
@Composable
private fun InkHorizontalScrollbar(scroll: InkScrollState, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    var dragging by remember { mutableStateOf(false) }
    var trackWidth by remember { mutableFloatStateOf(0f) }
    Canvas(
        modifier
            .height(14.dp)
            .onSizeChanged { trackWidth = it.width.toFloat() }
            .pointerInput(scroll) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    val maxOff = scroll.maxOffsetX
                    val w = trackWidth
                    if (maxOff <= 1f || w <= 1f) return@awaitEachGesture
                    val total = scroll.viewportWidth + maxOff
                    val thumbW = (w * (scroll.viewportWidth / total)).coerceIn(36f, w)
                    val scrollable = (w - thumbW).coerceAtLeast(1f)
                    val thumbLeft = scrollable * (scroll.offsetX / maxOff)
                    if (down.position.x < thumbLeft || down.position.x > thumbLeft + thumbW) {
                        scroll.scrollToX(((down.position.x - thumbW / 2f) / scrollable) * maxOff)
                    }
                    dragging = true
                    down.consume()
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val dx = change.positionChange().x
                            if (dx != 0f) {
                                val curMax = scroll.maxOffsetX
                                val curTotal = scroll.viewportWidth + curMax
                                val curThumbW = (trackWidth * (scroll.viewportWidth / curTotal)).coerceIn(36f, trackWidth)
                                val curScrollable = (trackWidth - curThumbW).coerceAtLeast(1f)
                                scroll.scrollByX((dx / curScrollable) * curMax)
                                change.consume()
                            }
                        }
                    } finally {
                        dragging = false
                    }
                }
            },
    ) {
        val maxOff = scroll.maxOffsetX
        if (maxOff <= 1f || size.width <= 1f) return@Canvas
        val total = scroll.viewportWidth + maxOff
        val thumbW = (size.width * (scroll.viewportWidth / total)).coerceIn(36f, size.width)
        val scrollable = (size.width - thumbW).coerceAtLeast(1f)
        val thumbLeft = scrollable * (scroll.offsetX / maxOff).coerceIn(0f, 1f)
        val barH = if (dragging) 7.dp.toPx() else 5.dp.toPx()
        drawRoundRect(
            color = color.copy(alpha = if (dragging) 0.72f else 0.42f),
            topLeft = Offset(thumbLeft, size.height - barH - 3.dp.toPx()),
            size = Size(thumbW, barH),
            cornerRadius = CornerRadius(barH / 2f, barH / 2f),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SuggestionsBar(
    chips: List<SuggestionChip>,
    newGrammar: List<SuggestionChip>,
    onRefresh: (() -> Unit)?,
    refreshing: Boolean,
    explain: ExplainCard?,
    onChip: (SuggestionChip) -> Unit,
    onCloseExplain: () -> Unit,
    onRetryExplain: () -> Unit,
    onAskExplainParts: () -> Unit,
    onAskAiExplain: () -> Unit,
    onHowTo: () -> Unit,
    sideBySide: Boolean = false,
    mascot: (@Composable () -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(true) }
    val selected = explain?.chip
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            mascot?.invoke()
            // El título en un renglón; los botones se deslizan si no caben (antes «SUGERENCIAS» se partía).
            Text("SUGERENCIAS", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false, modifier = Modifier.padding(end = 4.dp))
            ScrollRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                onRefresh?.let { refresh ->
                    AppTextButton(onClick = refresh, enabled = !refreshing) { Text(if (refreshing) "Buscando…" else "Actualizar") }
                }
                AppTextButton(onClick = onHowTo) { Text("¿Cómo digo?") }
                AppTextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Ocultar" else "Mostrar") }
            }
        }
        if (!expanded) return@Column
        // Escenas: las gramáticas nuevas, un paso por encima de tu nivel, en su propio grupo.
        if (newGrammar.isNotEmpty()) {
            Text(
                "NUEVAS PARA ESTA ESCENA",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            if (sideBySide) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = 6.dp),
                ) {
                    newGrammar.forEach { chip ->
                        AppTag(text = "★ ${chip.label}", selected = chip == selected, accent = true, fontSize = 17.sp, onClick = { onChip(chip) })
                    }
                }
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                    items(newGrammar) { chip ->
                        AppTag(text = "★ ${chip.label}", selected = chip == selected, accent = true, fontSize = 17.sp, onClick = { onChip(chip) })
                    }
                }
            }
        }
        if (chips.isEmpty()) {
            Text(
                "Todavía no hay vocabulario ni gramática. Impórtalos en Estudio.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            return@Column
        }
        if (sideBySide) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                chips.forEach { chip ->
                    val isSelected = chip == selected
                    AppTag(
                        text = if (chip.isGap) "+ ${chip.label}" else chip.label,
                        selected = isSelected,
                        accent = chip.isGrammar,
                        fontSize = 17.sp,
                        onClick = { onChip(chip) },
                    )
                }
            }
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(chips) { chip ->
                    val isSelected = chip == selected
                    AppTag(
                        text = if (chip.isGap) "+ ${chip.label}" else chip.label,
                        selected = isSelected,
                        accent = chip.isGrammar,
                        fontSize = 17.sp,
                        onClick = { onChip(chip) },
                    )
                }
            }
        }
        explain?.let {
            SuggestionCard(
                it,
                maxHeight = if (sideBySide) 460.dp else 280.dp,
                onClose = onCloseExplain,
                onRetry = onRetryExplain,
                onAskParts = onAskExplainParts,
                onAskAi = onAskAiExplain,
            )
        }
        if (selected == null && chips.any { it.isGap }) {
            Text(
                "“+” = posible laguna: de tu nivel según el estándar, pero no está en tus listas.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.padding(bottom = 4.dp))
    }
}

/**
 * Significado, uso natural y ejemplos de una sugerencia. Va arriba, bajo las sugerencias, para que la
 * mano que escribe no la tape; tiene alto máximo y desplazamiento para no comerse el papel.
 */
@Composable
private fun SuggestionCard(
    card: ExplainCard,
    maxHeight: Dp,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onAskParts: () -> Unit,
    onAskAi: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val chip = card.chip
    val e = card.explanation
    val scroll = rememberScrollState()
    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp)
            .border(1.dp, scheme.outlineVariant)
            .heightIn(max = maxHeight)
            .fadingEdges(scroll, vertical = true)
            .verticalScroll(scroll)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(chip.label, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (chip.isGrammar) "  gramática" else "  palabra",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            AppTextButton(onClick = onClose) { Text("Cerrar") }
        }
        if (e != null) {
            ExplanationBody(e, parts = card.parts, partsLoading = card.partsLoading, onAskParts = onAskParts.takeIf { !chip.isGrammar })
        } else {
            // Lo que la app ya sabe, mientras llega la IA o si no hay API.
            Text(chip.detail, style = MaterialTheme.typography.bodySmall)
        }
        if (chip.isGap) {
            Text(
                "“+” = posible laguna: de tu nivel según el estándar, pero no está en tus listas.",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
        if (card.loading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            Text("Buscando el significado y ejemplos naturales…", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
        card.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error) }
        // Falló la IA (saturada, sin cuota…): reintentar o probar con otro modelo registrado.
        if (card.canRetry && !card.loading) ExplainRetryRow(onRetry = onRetry)
        if (card.partsFailed && !card.partsLoading) ExplainRetryRow(onRetry = onAskParts)
        if (chip.isGrammar) GrammarActions(chip.label, onAskAi = onAskAi.takeIf { canAskAi(e) && !card.loading })
    }
}

/**
 * "¿Cómo digo esto?": va arriba, bajo las sugerencias, para que la mano que escribe abajo no lo tape.
 * Al llegar la respuesta se cierra el teclado y queda una tarjeta plegable.
 */
@Composable
private fun HowToSayPanel(
    state: HowTo,
    voice: HowToVoice,
    onDictate: () -> Unit,
    onMore: () -> Unit,
    onAsk: (String) -> Unit,
    onPaste: (String) -> Unit,
    onClose: () -> Unit,
) {
    val pasteText = rememberPasteText()
    val scheme = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    var idea by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf(true) }
    var expanded by rememberSaveable { mutableStateOf(true) }
    // Al girar el celular estos efectos corren otra vez con lo mismo de antes: sin recordar qué ya se mostró,
    // plegaban la pregunta que estabas escribiendo o la cambiaban por lo último que dictaste.
    var shownResult by rememberSaveable { mutableStateOf(0) }
    var heard by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(state) {
        if (state is HowTo.Result && state.hashCode() != shownResult) {
            shownResult = state.hashCode()
            editing = false
            expanded = true
            focus.clearFocus()
        }
    }
    // Lo que vas dictando aparece en el campo; al terminar de hablar se pregunta solo.
    LaunchedEffect(voice.text) {
        if (voice.text == heard) return@LaunchedEffect
        heard = voice.text
        if (voice.text.isNotEmpty()) idea = voice.text
    }
    fun ask() {
        focus.clearFocus()
        onAsk(idea)
    }
    val requestDictation = rememberDictation(voice.listening, onDictate)
    fun dictate() {
        focus.clearFocus()
        requestDictation()
    }

    // Si la ayuda no cabe, se desvanece abajo: se nota que sigue («Como lo diría un coreano»).
    val panelScroll = rememberScrollState()
    Surface(color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.heightIn(max = 300.dp).fadingEdges(panelScroll, vertical = true).verticalScroll(panelScroll).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("¿CÓMO DIGO ESTO?", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                if (state is HowTo.Result) {
                    AppTextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Plegar" else "Ver") }
                    AppTextButton(onClick = { editing = true; expanded = true }) { Text("Otra") }
                }
                AppTextButton(onClick = onClose) { Text("Cerrar") }
            }
            if (editing || state !is HowTo.Result) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = idea,
                        onValueChange = { idea = it },
                        placeholder = { Text("Dila o escríbela, en español") },
                        maxLines = 3,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { ask() }),
                        modifier = Modifier.weight(1f),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AppOutlinedButton(onClick = ::dictate, enabled = state != HowTo.Asking) {
                            Text(if (voice.listening) "Escuchando… (parar)" else "Dictar")
                        }
                        AppButton(onClick = ::ask, enabled = idea.isNotBlank() && state != HowTo.Asking && !voice.listening) { Text("Preguntar") }
                    }
                }
                voice.error?.let { Text(it, color = scheme.error, style = MaterialTheme.typography.bodySmall) }
            }
            when (state) {
                HowTo.Asking -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = scheme.primary, trackColor = scheme.surfaceContainerHighest)
                HowTo.AwaitingPaste -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Envié la pregunta a un chat (también quedó copiada). Copia su respuesta y pégala.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    AppOutlinedButton(onClick = {
                        pasteText()?.let(onPaste)
                    }) { Text("Pegar") }
                }
                is HowTo.Error -> Text(state.message, color = scheme.error, style = MaterialTheme.typography.bodySmall)
                is HowTo.Result -> if (expanded) TieredHowToResult(state, onMore)
                HowTo.Idle -> Unit
            }
        }
    }
}

/**
 * La ayuda por partes, para que intentes armar la frase antes de verla (diario y escenas).
 * 1) las palabras; 2) cómo unirlas (partículas y terminación, sin la frase); 3) la frase.
 */
@Composable
private fun TieredHowToResult(result: HowTo.Result, onMore: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val r = result.response
    Text("1 · PALABRAS", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
    if (result.wordTags.isEmpty()) {
        Text("La IA no separó las palabras; pide la siguiente pista.", style = MaterialTheme.typography.bodySmall)
    } else {
        result.wordTags.forEach { w ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text((if (w.known) "" else "+ ") + w.label, fontSize = 20.sp, color = if (w.known) scheme.onSurface else scheme.secondary)
                w.meaning?.takeIf { it.isNotBlank() }?.let {
                    Text("  $it", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
    if (result.shown >= 2) {
        Text("2 · CÓMO UNIRLAS", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        Text(r.hint?.takeIf { it.isNotBlank() } ?: "La IA no dio la pista; mira la gramática que usa.", style = MaterialTheme.typography.bodyMedium)
        AnnotatedTags(result.mineTags)
    }
    if (result.shown >= 3) {
        Text("3 · LA FRASE", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        Text(r.mine.text, fontSize = 22.sp)
        r.natural?.let { nat ->
            Text("COMO LO DIRÍA UN COREANO", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            Text(nat.text, fontSize = 22.sp)
            AnnotatedTags(result.naturalTags)
        }
        if (r.note.isNotBlank()) Text(r.note, style = MaterialTheme.typography.bodySmall)
        Text("Escríbela a mano en la página.", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (result.shown == 1) "Intenta armar la frase con estas palabras." else "Intenta escribirla antes de verla.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            AppOutlinedButton(onClick = onMore) { Text(if (result.shown == 1) "Más ayuda" else "Ver la frase") }
        }
    }
    if ((result.wordTags + result.mineTags).any { !it.known }) {
        Text("“+” = no está en tus listas.", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
    }
}

@Composable
private fun AnnotatedTags(tags: List<AnnotatedItem>) {
    if (tags.isEmpty()) return
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(tags) { t ->
            val label = if (t.known) t.label else "+ ${t.label}" + (t.level?.let { " · $it" } ?: "")
            AppTag(text = label, accent = !t.known)
        }
    }
}

/**
 * Lo que trajo «Revisar»: arriba el resumen en tres niveles (bien, corregir, más natural) y abajo
 * cada cosa. Solo las correcciones se reescriben; mejoras, notas de sentido y versiones más naturales
 * son para leer.
 */
@Composable
private fun CorrectionsPanel(
    container: AppContainer,
    corrections: List<Correction>,
    sentenceNumbers: List<Int>,
    sideBySide: Boolean = false,
    onMarkDone: (Correction) -> Unit,
    onDismissNote: (Correction) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(true) }
    var inspectTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    // Las correcciones se desvanecen abajo si hay más (antes la explicación quedaba cortada sin pista).
    val listState = rememberLazyListState()
    val pending = corrections.count { it.status == CorrectionStatus.PENDING }
    val levels = remember(corrections, sentenceNumbers) {
        ReviewLevels.of(
            sentenceNumbers.toSet(),
            corrections.filter { it.status == CorrectionStatus.PENDING || it.status == CorrectionStatus.REWRITTEN }.map { it.sentence }.toSet(),
            corrections.filter { it.status == CorrectionStatus.NATURAL }.map { it.sentence }.toSet(),
        )
    }
    inspectTarget?.let { (word, sentence) ->
        OfflineWordLookupDialog(word, sentence, container) { inspectTarget = null }
    }
    Surface(color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (pending > 0) "CORRECCIONES · $pending por reescribir" else "CORRECCIONES",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                // Plegar libera espacio para escribir; la página igual se desplaza con el dedo.
                AppTextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Plegar" else "Ver") }
            }
            if (expanded) ReviewLevelsLine(levels, Modifier.padding(start = 12.dp, bottom = 2.dp))
            if (expanded) LazyColumn(
                Modifier.heightIn(max = if (sideBySide) 480.dp else 190.dp).fadingEdges(listState, vertical = true).padding(horizontal = 12.dp),
                state = listState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(corrections, key = { it.id }) { c ->
                    if (c.status == CorrectionStatus.SUGGESTION) {
                        Row {
                            Text("+", color = scheme.secondary, fontWeight = FontWeight.Bold, modifier = Modifier.width(18.dp))
                            Column(Modifier.weight(1f)) {
                                TappableKoreanText(
                                    c.suggestion,
                                    onWord = { inspectTarget = it to c.suggestion },
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.secondary,
                                )
                                CorrectionIntegrityNote(c.suggestion, container, onInspectWord = { w, s -> inspectTarget = w to s })
                                Text("Mejora de tu nivel · ${c.explanation}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            }
                        }
                        return@items
                    }
                    // Escenas: lo escrito dice otra cosa que tu idea. Solo un aviso: no se reescribe.
                    if (c.status == CorrectionStatus.NOTE) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("≈", color = scheme.secondary, fontWeight = FontWeight.Bold, modifier = Modifier.width(18.dp))
                            Column(Modifier.weight(1f)) {
                                CorrectionChangeText(
                                    original = c.original,
                                    separator = "  ·  si querías: ",
                                    suggestion = c.suggestion,
                                    originalColor = scheme.onSurface,
                                    suggestionColor = scheme.secondary,
                                    strikeOriginal = false,
                                    onWord = { inspectTarget = it to c.suggestion },
                                )
                                CorrectionIntegrityNote(c.suggestion, container, onInspectWord = { w, s -> inspectTarget = w to s })
                                Text("Sentido · ${c.explanation}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            }
                            AppTextButton(onClick = { onDismissNote(c) }) { Text("Descartar") }
                        }
                        return@items
                    }
                    // Correcto pero más natural: para leer (y practicar si quieres); no se reescribe.
                    if (c.status == CorrectionStatus.NATURAL) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("~", color = scheme.secondary, fontWeight = FontWeight.Bold, modifier = Modifier.width(18.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.original, color = scheme.onSurfaceVariant)
                                TappableKoreanText(
                                    c.suggestion,
                                    onWord = { inspectTarget = it to c.suggestion },
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.secondary,
                                )
                                CorrectionIntegrityNote(c.suggestion, container, onInspectWord = { w, s -> inspectTarget = w to s })
                                Text("Más natural · ${c.explanation}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            }
                            AppTextButton(onClick = { onDismissNote(c) }) { Text("Descartar") }
                        }
                        return@items
                    }
                    val done = c.status == CorrectionStatus.REWRITTEN
                    Row {
                        Text(
                            if (done) "✓" else "·",
                            color = if (done) scheme.tertiary else scheme.secondary,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(18.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            CorrectionChangeText(
                                original = c.original,
                                separator = "  →  ",
                                suggestion = c.suggestion,
                                originalColor = scheme.error,
                                suggestionColor = scheme.tertiary,
                                strikeOriginal = true,
                                onWord = { inspectTarget = it to c.suggestion },
                            )
                            CorrectionIntegrityNote(c.suggestion, container, onInspectWord = { w, s -> inspectTarget = w to s })
                            Text("${CorrectionType.label(c.type)} · ${c.explanation}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        }
                        // Si "Verificar" no la detecta aunque esté bien reescrita, se marca a mano.
                        if (!done) AppTextButton(onClick = { onMarkDone(c) }) { Text("Hecho") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PageReviewsPanel(
    reviews: List<RecordedReview>,
    container: AppContainer,
    sideBySide: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    var expanded by rememberSaveable { mutableStateOf(false) }
    var inspectWord by remember { mutableStateOf<String?>(null) }
    var selectedGrammar by remember { mutableStateOf<RecordedReview?>(null) }
    val failed = reviews.count { it.isFailed }
    val unverified by produceState(emptySet<String>(), reviews) { value = container.study.unverifiedNewGrammar(reviews) }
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

    inspectWord?.let { w ->
        OfflineWordLookupDialog(w, "", container) { inspectWord = null }
    }

    Surface(color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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
                Column(
                    Modifier
                        .heightIn(max = if (sideBySide) 240.dp else 140.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ordered.forEach { item ->
                            val (prefix, borderColor, textColor) = when {
                                item.isFailed -> Triple("✗ ", scheme.error, scheme.error)
                                item.isNew -> Triple("+ ", scheme.primary, scheme.primary)
                                item.isSuggested -> Triple("~ ", scheme.secondary, scheme.secondary)
                                else -> Triple("✓ ", scheme.outlineVariant, scheme.onSurface)
                            }
                            Text(
                                text = prefix + item.label + if (item.label in unverified) " · no en dicc." else "",
                                style = MaterialTheme.typography.labelMedium,
                                color = textColor,
                                modifier = Modifier
                                    .border(1.dp, borderColor)
                                    .clickable {
                                        if (item.ref.type == ItemType.WORD) {
                                            selectedGrammar = null
                                            inspectWord = item.label
                                        } else {
                                            selectedGrammar = if (selectedGrammar?.ref == item.ref) null else item
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                    selectedGrammar?.let { g ->
                        val status = when {
                            g.isFailed -> "fallo"
                            g.isNew -> "nueva"
                            g.isSuggested -> "sugerida"
                            else -> "bien"
                        }
                        Text(
                            "${g.label} ($status)" + (g.meaning?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") +
                                if (g.label in unverified) " · No aparece en el diccionario: puede estar mal escrita. Se corrige en Estudio › Gramática." else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.secondary,
                        )
                    }
                    Text(
                        "✓ bien · ~ sugerido · + nueva · ✗ fallo · toca una palabra para ver el diccionario.",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfirmDialog(
    phase: Phase.Confirm,
    options: List<Pair<String, String>>,
    onRereadWithAi: () -> Unit,
    onConfirm: (String, String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    // Lo corregido a mano sobrevive a girar el celular y a un toque fuera del cuadro («Cancelar» o atrás cierran).
    var text by rememberSaveable(phase.text, phase.textVersion) { mutableStateOf(phase.text) }
    var replaceReview by rememberSaveable(phase.alreadyReviewed) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("¿Esto es lo que escribiste?") },
        text = {
            Column(Modifier.testIds().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Corrige lo que se haya leído mal antes de enviarlo.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    enabled = !phase.rereading,
                    modifier = Modifier.fillMaxWidth().testTag("confirmar_texto"),
                    minLines = 3,
                )
                if (phase.canRereadWithAi) {
                    AppOutlinedButton(
                        onClick = onRereadWithAi,
                        enabled = !phase.rereading,
                        modifier = Modifier.fillMaxWidth().testTag("releer_con_ia"),
                    ) {
                        Text(if (phase.rereading) "Leyendo tu hoja con IA…" else "Releer con IA (imagen)")
                    }
                    if (phase.rereading) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                phase.aiReadLabel?.let { label ->
                    Text(
                        "Leído de la imagen con $label. Revisa que conserve tus trazos tal cual.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.secondary,
                    )
                }
                phase.rereadNotice?.let { notice ->
                    Text(notice, style = MaterialTheme.typography.bodySmall, color = scheme.error)
                }
                if (phase.alreadyReviewed) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !phase.rereading) { replaceReview = !replaceReview }
                            .padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = replaceReview,
                            onCheckedChange = { replaceReview = it },
                            enabled = !phase.rereading,
                            modifier = Modifier.testTag("reemplazar_repaso"),
                        )
                        Column(Modifier.weight(1f)) {
                            Text("Reemplazar el repaso anterior de esta página", style = MaterialTheme.typography.bodySmall)
                            Text(
                                "Úsalo si la lectura anterior salió mal y dejó fallos falsos; sin marcar, solo suma lo nuevo.",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                // Versión de prueba: un texto con los errores fijos (docs/PRUEBAS.md), sin escribir coreano.
                if (pageTestTextEnabled) {
                    AppTextButton(
                        onClick = { text = TEST_TEXT },
                        enabled = !phase.rereading,
                        modifier = Modifier.testTag("texto_de_prueba"),
                    ) { Text("Usar texto de prueba") }
                }
                Text("REVISAR CON", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
                options.forEachIndexed { i, (id, label) ->
                    if (i == 0) AppButton(onClick = { onConfirm(text, id, replaceReview) }, enabled = !phase.rereading, modifier = Modifier.fillMaxWidth()) { Text(label) }
                    else AppOutlinedButton(onClick = { onConfirm(text, id, replaceReview) }, enabled = !phase.rereading, modifier = Modifier.fillMaxWidth()) { Text(label) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { AppTextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** El texto de prueba: dos errores fijos en la primera oración y la segunda vuelve como «más natural». */
private const val TEST_TEXT = "어제 친구을 만나요. 공원에 갔어요."

@Composable
private fun PasteDialog(onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    val pasteText = rememberPasteText()
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Pega la respuesta del chat") },
        text = {
            Column {
                Text("Copia toda la respuesta (el JSON) y pégala aquí.", style = MaterialTheme.typography.bodySmall)
                AppTextButton(onClick = {
                    pasteText()?.let { text = it }
                }) { Text("Pegar del portapapeles") }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
                )
            }
        },
        confirmButton = { AppButton(onClick = { onSubmit(text) }, enabled = text.isNotBlank()) { Text("Procesar") } },
        dismissButton = { AppTextButton(onClick = onDismiss) { Text("Cerrar") } },
    )
}
