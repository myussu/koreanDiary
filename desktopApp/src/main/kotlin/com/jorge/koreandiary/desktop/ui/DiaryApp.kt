package com.jorge.koreandiary.desktop.ui

import com.jorge.koreandiary.desktop.DesktopUpdate
import com.jorge.koreandiary.desktop.DesktopUpdater
import kotlinx.coroutines.delay
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.mascot.MascotBrain
import com.jorge.koreandiary.ui.LocalDiaryContainer
import com.jorge.koreandiary.ui.LocalPaperStyle
import com.jorge.koreandiary.ui.paperFor
import com.jorge.koreandiary.ui.ScenesScreen
import com.jorge.koreandiary.ui.SceneDrawingsScreen
import com.jorge.koreandiary.ui.AddSentencesScreen
import com.jorge.koreandiary.ui.ExternalChatScreen
import com.jorge.koreandiary.ui.ImportScreen
import com.jorge.koreandiary.ui.QuickReviewScreen
import com.jorge.koreandiary.ui.StudyScreen
import com.jorge.koreandiary.ui.newPageWithSuggestions
import com.jorge.koreandiary.ui.page.PageScreen
import kotlinx.coroutines.runBlocking
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.backup.BackupException
import com.jorge.koreandiary.backup.BackupFormat
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.DiaryPage
import com.jorge.koreandiary.data.db.PageStatus
import com.jorge.koreandiary.data.db.PageKind
import com.jorge.koreandiary.data.db.PageSummary
import com.jorge.koreandiary.desktop.BackupImporter
import com.jorge.koreandiary.desktop.DesktopPaths
import com.jorge.koreandiary.desktop.ImportResult
import com.jorge.koreandiary.desktop.openDatabase
import com.jorge.koreandiary.ink.InkOps
import com.jorge.koreandiary.ink.InkSerializer
import com.jorge.koreandiary.ink.pressureWidth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class Screen { HOME, SCENES, DRAWINGS, SETTINGS, PAGE, STUDY, QUICK_REVIEW, IMPORT, EXTERNAL_CHAT, SENTENCES }

@Composable
fun DiaryApp(
    closing: Boolean = false,
    onClosed: () -> Unit = {},
    onInstall: (File) -> Unit = {},
    chooseDriveClient: suspend () -> File? = ::chooseDriveClientFile,
    chooseZip: () -> File?,
) {
    var container by remember { mutableStateOf<AppContainer?>(AppContainer(openDatabase())) }
    val database = container?.database
    val current by rememberUpdatedState(container)
    DisposableEffect(Unit) { onDispose { current?.let { runBlocking { it.close() } } } }
    var screen by remember { mutableStateOf(Screen.HOME) }
    var pageId by remember { mutableLongStateOf(0L) }
    var pageBack by remember { mutableStateOf(Screen.HOME) }
    var settingsBack by remember { mutableStateOf(Screen.HOME) }
    var drawingsBack by remember { mutableStateOf(Screen.SCENES) }

    fun openPage(id: Long) {
        pageBack = screen
        pageId = id
        screen = Screen.PAGE
    }

    val summaries by remember(database) {
        database?.diaryDao()?.observePageSummaries() ?: flowOf(emptyList())
    }.collectAsState(emptyList())
    var selected by remember(database) { mutableStateOf<PageSummary?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<ImportResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    // «?»: la lista de lo que puede hacer la app, en lugar de las páginas.
    var showFeatures by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Al volver a la ventana se pide sincronizar, como al volver a la app en el celular: lo repasado
    // allá llega antes de abrir una página o Estudio aquí. Sin Drive conectado no hace nada.
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused, container) { if (focused) container?.driveSync?.request() }

    LaunchedEffect(closing, busy) {
        if (closing && !busy) {
            val old = container
            container = null
            withFrameNanos { }
            try {
                old?.close()
            } finally {
                onClosed()
            }
        }
    }

    // Actualizaciones: se busca al abrir y cada 6 horas; con «Actualizar y reiniciar» se baja y, ya
    // comprobada, la app se cierra guardando como siempre e instala (DesktopUpdater).
    val update by DesktopUpdater.state.collectAsState()
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { DesktopUpdater.lastResult() }.getOrNull() }?.let { message = it }
        while (true) {
            DesktopUpdater.check(silent = true)
            delay(6 * 60 * 60 * 1000L)
        }
    }
    LaunchedEffect(update) { (update as? DesktopUpdate.Ready)?.let { onInstall(it.zip) } }

    fun applyImport(result: ImportResult) {
        busy = true
        scope.launch {
            try {
                val old = container
                container = null
                // Dos cuadros: la interfaz se redibuja sin la base y deja de observarla.
                withFrameNanos { }
                withFrameNanos { }
                withContext(Dispatchers.IO) {
                    old?.close()
                    BackupImporter.apply()
                }
                container = AppContainer(openDatabase())
                message = "Listo: ${BackupFormat.pagesLabel(result.pages)} de la copia del " +
                    "${BackupFormat.dateLabel(result.manifest.exportedAt)}."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                container = AppContainer(openDatabase())
                message = "No se pudo importar: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun startImport() {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                val zip = awaitSwingDialog { chooseZip() }
                if (zip == null) {
                    busy = false
                    return@launch
                }
                val result = withContext(Dispatchers.IO) { BackupImporter.prepare(zip) }
                val existing = withContext(Dispatchers.IO) { database?.diaryDao()?.pageCount() ?: 0 }
                busy = false
                // Si esta computadora ya tiene páginas, se pide confirmación antes de reemplazarlas.
                if (existing == 0) applyImport(result) else pending = result
            } catch (e: kotlinx.coroutines.CancellationException) {
                busy = false
                throw e
            } catch (e: BackupException) {
                message = e.message
                busy = false
            } catch (e: Exception) {
                message = "No se pudo leer la copia: ${e.message}"
                busy = false
            }
        }
    }

    val scheme = MaterialTheme.colorScheme
    val c = container
    if (closing) {
        Surface(Modifier.fillMaxSize(), color = scheme.background, contentColor = scheme.onBackground) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Guardando el diario…", Modifier.padding(32.dp))
            }
        }
        return
    }
    if (c != null && screen != Screen.HOME) {
        val settings by c.settings.state.collectAsState()
        CompositionLocalProvider(LocalDiaryContainer provides c,
            LocalPaperStyle provides paperFor(scheme.background.luminance() < .5f, settings.darkPaper)) {
            Surface(Modifier.fillMaxSize(), color = scheme.background) {
                when (screen) {
                    Screen.SCENES -> ScenesScreen(c, { screen = Screen.HOME }, ::openPage, { drawingsBack = Screen.SCENES; screen = Screen.DRAWINGS })
                    // Dibujos y Ajustes se abren uno desde el otro: si ya se vino del otro, se vuelve a él
                    // (sin esto, «‹» saltaría entre los dos para siempre).
                    Screen.DRAWINGS -> SceneDrawingsScreen(c, { screen = drawingsBack }, {
                        if (drawingsBack != Screen.SETTINGS) settingsBack = Screen.DRAWINGS
                        screen = Screen.SETTINGS
                    })
                    Screen.SETTINGS -> DiarySettings(
                        c,
                        onBack = { screen = settingsBack },
                        onOpenDrawings = {
                            if (settingsBack != Screen.DRAWINGS) drawingsBack = Screen.SETTINGS
                            screen = Screen.DRAWINGS
                        },
                        pickDriveClient = chooseDriveClient,
                    )
                    Screen.STUDY -> StudyScreen(
                        c,
                        onBack = { screen = Screen.HOME },
                        onImport = { screen = Screen.IMPORT },
                        onSettings = { settingsBack = Screen.STUDY; screen = Screen.SETTINGS },
                        onQuickReview = { screen = Screen.QUICK_REVIEW },
                        onAddSentences = { screen = Screen.SENTENCES },
                    )
                    // Un ViewModel por vez que se abre: cada repaso arma su propia sesión.
                    Screen.QUICK_REVIEW -> key(c) {
                        val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
                        DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
                        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                            StudyColumn { QuickReviewScreen(c) { screen = Screen.STUDY } }
                        }
                    }
                    Screen.IMPORT -> key(c) {
                        val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
                        DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
                        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                            StudyColumn { ImportScreen(c) { screen = Screen.STUDY } }
                        }
                    }
                    Screen.EXTERNAL_CHAT -> ExternalChatScreen(c) { screen = Screen.HOME }
                    Screen.SENTENCES -> AddSentencesScreen(c, "") { screen = Screen.STUDY }
                    Screen.PAGE -> key(c, pageId) {
                        val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
                        DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
                        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { PageScreen(c, pageId) { screen = pageBack } }
                    }
                    Screen.HOME -> Unit
                }
            }
        }
        return
    }
    Surface(color = scheme.background, contentColor = scheme.onBackground, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("일기", style = MaterialTheme.typography.headlineMedium)
                Text("Diario coreano · escritorio", style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                AppOutlinedButton(onClick = { startImport() }, enabled = !busy) {
                    Text(if (busy) "Importando…" else "Importar copia del celular…")
                }
                AppOutlinedButton(
                    onClick = { showFeatures = !showFeatures },
                    modifier = Modifier.semantics { contentDescription = "Qué puede hacer la app" },
                ) { Text("?") }
            }
            if (c != null && !showFeatures) {
                val counted by c.diary.pagesPerDay.collectAsState(emptyList())
                val streak = remember(counted, LocalDate.now()) {
                    MascotBrain.streak(counted.mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull() }, LocalDate.now())
                }
                FlowRow(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppButton(onClick = {
                        busy = true
                        scope.launch {
                            try { openPage(newPageWithSuggestions(c, PageKind.DIARY)) }
                            catch (e: Exception) { message = "No se pudo crear la página: " + e.message }
                            finally { busy = false }
                        }
                    }, enabled = !busy) { Text("Nueva página") }
                    AppOutlinedButton(onClick = { screen = Screen.SCENES }, enabled = !busy) { Text("Escenas") }
                    AppOutlinedButton(onClick = { screen = Screen.STUDY }, enabled = !busy) { Text("Estudio") }
                    AppOutlinedButton(onClick = { screen = Screen.EXTERNAL_CHAT }, enabled = !busy) { Text("Chat externo") }
                    AppOutlinedButton(onClick = { settingsBack = Screen.HOME; screen = Screen.SETTINGS }, enabled = !busy) { Text("Ajustes") }
                    if (streak > 0) Text("Racha: $streak " + if (streak == 1) "día" else "días", Modifier.padding(10.dp))
                }
            }
            UpdateBanner(update)
            message?.let {
                Text(it, color = scheme.secondary, modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 10.dp))
            }
            HorizontalDivider(color = scheme.outlineVariant)

            val db = database
            when {
                showFeatures -> FeaturesView(onBack = { showFeatures = false }, Modifier.weight(1f).fillMaxWidth())
                db == null -> Text(
                    "Importando la copia…",
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(48.dp),
                )
                summaries.isEmpty() -> EmptyState(Modifier.weight(1f).fillMaxWidth())
                else -> Row(Modifier.weight(1f).fillMaxWidth()) {
                    PageList(summaries, selected?.pageId, { selected = it }, Modifier.width(360.dp).fillMaxHeight())
                    VerticalDivider(color = scheme.outlineVariant)
                    PageDetail(db, summaries.firstOrNull { it.pageId == selected?.pageId }, Modifier.weight(1f).fillMaxHeight(), ::openPage)
                }
            }

            HorizontalDivider(color = scheme.outlineVariant)
            Text(
                "Datos de esta computadora: ${DesktopPaths.dataDir}",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }
    }

    pending?.let { result ->
        AlertDialog(
            onDismissRequest = { BackupImporter.discard(); pending = null },
            shape = Square,
            title = { Text("¿Reemplazar el diario de esta computadora?") },
            text = {
                Text(
                    "La copia del ${BackupFormat.dateLabel(result.manifest.exportedAt)} trae " +
                        "${BackupFormat.pagesLabel(result.pages)}. Lo que hay ahora queda guardado en " +
                        "${DesktopPaths.beforeImport}.",
                )
            },
            confirmButton = { AppButton(onClick = { pending = null; applyImport(result) }) { Text("Reemplazar") } },
            dismissButton = { AppTextButton(onClick = { BackupImporter.discard(); pending = null }) { Text("Cancelar") } },
        )
    }
}

/** «Hay una versión nueva»: con un botón se baja, se instala al cerrar y la app se vuelve a abrir sola. */
@Composable
private fun UpdateBanner(update: DesktopUpdate) {
    val scheme = MaterialTheme.colorScheme
    val text: String
    var action: Pair<String, () -> Unit>? = null
    when (update) {
        is DesktopUpdate.Available -> {
            text = "Hay una versión nueva de la app: ${update.release.versionName} (tienes la ${DesktopUpdater.currentName})."
            action = "Actualizar y reiniciar" to DesktopUpdater::download
        }
        is DesktopUpdate.Downloading -> text = "Bajando la versión ${update.release.versionName}… ${update.percent} %"
        is DesktopUpdate.Ready -> text = "Instalando la versión ${update.release.versionName}: la app se cierra guardando y se vuelve a abrir sola."
        is DesktopUpdate.Failed -> {
            if (update.release == null) return
            text = update.message
            action = "Reintentar" to DesktopUpdater::download
        }
        else -> return
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 10.dp)
            .border(1.dp, scheme.outlineVariant).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text, modifier = Modifier.weight(1f))
        action?.let { (label, run) -> AppButton(onClick = run) { Text(label) } }
    }
}

/**
 * Estudio, el repaso rápido e Importar están pensados para el ancho de un celular: en la ventana de
 * la PC van en una columna centrada, para que las filas y el recuadro de escribir no se estiren.
 */
@Composable
private fun StudyColumn(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 760.dp).fillMaxSize()) { content() }
    }
}

@Composable
private fun EmptyState(modifier: Modifier) {
    Column(modifier.padding(48.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("El diario de esta computadora está vacío.", style = MaterialTheme.typography.titleLarge)
        Text(
            "Usa «Nueva página» para empezar a escribir. Para traer tu diario del celular, en la app, Ajustes › Copia y actualizaciones → Exportar copia. " +
                "Pasa el .zip a esta computadora e impórtalo con el botón de arriba.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val DayFormat = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM yyyy", Locale.forLanguageTag("es"))

private fun dayLabel(date: String): String =
    runCatching { LocalDate.parse(date).format(DayFormat).replaceFirstChar { it.uppercase() } }.getOrDefault(date)

/** Igual que en la pantalla de inicio del celular. */
private fun statusLabel(status: String): String = when (status) {
    PageStatus.DRAFT -> "Borrador"
    PageStatus.PENDING -> "Esperando corrección"
    PageStatus.REVIEWED -> "Revisada ✓"
    else -> status
}

@Composable
private fun PageList(
    summaries: List<PageSummary>,
    selectedId: Long?,
    onSelect: (PageSummary) -> Unit,
    modifier: Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val byDay = remember(summaries) { summaries.groupBy { it.date }.toList() }
    LazyColumn(modifier) {
        byDay.forEach { (date, pages) ->
            item(key = "d-$date") {
                Text(
                    dayLabel(date),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp),
                )
            }
            items(pages, key = { "p-${it.pageId}" }) { p ->
                val isSelected = p.pageId == selectedId
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(if (isSelected) scheme.surfaceContainerHigh else scheme.background)
                        .clickable { onSelect(p) }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Text(
                        (if (p.kind == PageKind.SCENE) "Escena · " else "") + statusLabel(p.status),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (p.status == PageStatus.PENDING) scheme.secondary else scheme.onSurfaceVariant,
                    )
                    Text(
                        p.preview?.takeIf { it.isNotBlank() } ?: "Sin texto todavía",
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = if (p.preview.isNullOrBlank()) scheme.onSurfaceVariant else scheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun PageDetail(database: AppDatabase, summary: PageSummary?, modifier: Modifier, onOpen: (Long) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    if (summary == null) {
        Column(modifier.padding(32.dp)) {
            Text("Elige una página a la izquierda.", color = scheme.onSurfaceVariant)
        }
        return
    }
    // La página y su tinta (la tinta vive en su propia tabla; null si la página no tiene trazos).
    val loaded by produceState<Pair<DiaryPage, String?>?>(null, database, summary.pageId, summary.updatedAt) {
        value = withContext(Dispatchers.IO) {
            val dao = database.diaryDao()
            dao.page(summary.pageId)?.let { it to dao.ink(summary.pageId) }
        }
    }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(dayLabel(summary.date), style = MaterialTheme.typography.titleLarge)
        AppButton(onClick = { onOpen(summary.pageId) }) { Text(if (summary.kind == PageKind.SCENE) "Abrir escena" else "Abrir página") }
        val (p, ink) = loaded ?: return@Column
        InkView(
            ink.orEmpty(),
            Modifier
                .widthIn(max = 900.dp)
                .fillMaxWidth()
                .border(1.dp, scheme.outlineVariant, Square)
                .background(scheme.surfaceContainerLowest),
        )
        val text = p.confirmedText?.takeIf { it.isNotBlank() } ?: p.recognizedText
        if (!text.isNullOrBlank()) {
            Text(if (p.confirmedText.isNullOrBlank()) "Texto reconocido" else "Texto", style = MaterialTheme.typography.labelLarge)
            Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = 900.dp))
        }
    }
}

/** Dibuja la tinta guardada (relativa al ancho de la hoja) al ancho disponible, de solo lectura. */
@Composable
private fun InkView(inkJson: String, modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.onSurface
    BoxWithConstraints(modifier) {
        val widthPx = constraints.maxWidth.toFloat()
        val strokes = remember(inkJson, widthPx) {
            val loaded = InkSerializer.fromJson(inkJson, widthPx)
            InkOps.fitToWidth(loaded, widthPx) ?: loaded
        }
        // Grosor proporcional al ancho, parecido al del lápiz en el celular.
        val base = widthPx * 0.008f
        val maxY = strokes.maxOfOrNull { s -> s.points.maxOf { it.y } } ?: 0f
        val heightPx = (maxY + base * 10).coerceAtLeast(widthPx * 0.25f)
        val density = LocalDensity.current
        Canvas(Modifier.fillMaxWidth().height(with(density) { heightPx.toDp() })) {
            for (s in strokes) {
                val pts = s.points
                if (pts.size == 1) {
                    drawCircle(ink, pressureWidth(base, pts[0].p) / 2f, Offset(pts[0].x, pts[0].y))
                    continue
                }
                for (i in 1 until pts.size) {
                    val a = pts[i - 1]
                    val b = pts[i]
                    drawLine(
                        ink,
                        Offset(a.x, a.y),
                        Offset(b.x, b.y),
                        strokeWidth = pressureWidth(base, (a.p + b.p) / 2f),
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}
