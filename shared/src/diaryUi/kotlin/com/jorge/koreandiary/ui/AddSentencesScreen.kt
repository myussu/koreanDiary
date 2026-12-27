package com.jorge.koreandiary.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.SentenceMiner
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.GrammarNote
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.listen.PcmAudio
import com.jorge.koreandiary.mining.MinedCards
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.YearMonth

private const val SEND_ID = "oraciones"

/**
 * «Agregar oraciones» (pedido por Jorge el 2026-12-27, D-35): de un texto, una foto o un audio a tarjetas de oración para Anki,
 * con el audio del libro o con la voz de Gemini. Lo que se lee y lo elegido vive en [AppContainer.miner]: al volver, sigue ahí.
 */
@Composable
fun AddSentencesScreen(container: AppContainer, source: String, onBack: () -> Unit) {
    val miner = container.miner
    val state by miner.state.collectAsState()
    LaunchedEffect(source) { miner.open(source) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .fillMaxSize()
                .widthIn(max = 860.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppTextButton(onClick = onBack) { Text("‹ Volver") }
                Text("Agregar oraciones", style = MaterialTheme.typography.titleLarge)
            }
            Text(
                "Para llevar a Anki una oración que viste u oíste: escríbela, tómale una foto o elige el audio. Revisas todo antes de enviarlo.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SourcePanel(container, state)
            state.working?.let {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("oraciones_trabajando"))
            }
            state.error?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("oraciones_error"))
            }
            if (state.items.isNotEmpty()) SentenceList(container, state)
            Spacer(Modifier.padding(bottom = 16.dp))
        }
    }
}

/** De dónde salen: el texto, las fotos o el audio. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourcePanel(container: AppContainer, state: SentenceMiner.State) {
    val miner = container.miner
    val scheme = MaterialTheme.colorScheme
    val idle = state.working == null
    val photos = rememberPhotoPicker(container, onPicked = miner::addPhotos, onError = miner::fail)
    val pickAudio = rememberAudioPicker(container, onPicked = miner::loadRecording, onError = miner::fail)

    Panel {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SentenceMiner.Mode.entries.forEach { m ->
                AppToggle(m.label, state.mode == m, Modifier.testTag("oraciones_modo_${m.name}")) { miner.setMode(m) }
            }
        }
        when (state.mode) {
            SentenceMiner.Mode.TEXT -> {
                OutlinedTextField(
                    value = state.text,
                    onValueChange = miner::setText,
                    label = { Text("Oraciones en coreano") },
                    placeholder = { Text("Una o varias; también un diálogo") },
                    minLines = 3,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth().testTag("oraciones_texto"),
                )
                Actions {
                    AppButton(onClick = miner::readText, enabled = idle && state.text.isNotBlank(), modifier = Modifier.testTag("oraciones_leer")) { Text("Agregar con IA") }
                    AppOutlinedButton(onClick = miner::addText, enabled = idle && state.text.isNotBlank(), modifier = Modifier.testTag("oraciones_sin_ia")) { Text("Agregar sin IA") }
                }
                Hint("Con IA vienen traducidas y con su gramática explicada. Sin IA, eso lo escribes tú con «Editar».")
            }
            SentenceMiner.Mode.PHOTO -> {
                Actions {
                    photos.camera?.let { AppOutlinedButton(onClick = it, enabled = idle) { Text("Tomar foto") } }
                    AppOutlinedButton(onClick = photos.pick, enabled = idle) { Text("Elegir foto") }
                }
                state.photos.forEachIndexed { i, p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Foto ${i + 1} · ${p.bytes.size / 1024} KB", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        AppTextButton(onClick = { miner.removePhoto(i) }, enabled = idle) { Text("Quitar") }
                    }
                }
                if (state.photos.isNotEmpty()) {
                    AppButton(onClick = miner::readPhotos, enabled = idle, modifier = Modifier.testTag("oraciones_leer")) { Text("Leer oraciones") }
                }
                Hint("La IA copia las oraciones completas que se lean bien; salta las que tienen espacios por llenar.")
            }
            SentenceMiner.Mode.AUDIO -> {
                val recording = state.recording
                Actions {
                    AppOutlinedButton(onClick = pickAudio, enabled = idle, modifier = Modifier.testTag("oraciones_elegir_audio")) {
                        Text(if (recording == null) "Elegir audio" else "Elegir otro audio")
                    }
                }
                if (recording == null) {
                    Hint("Un archivo de audio de tu libro (MP3, M4A, WAV…), de hasta una hora.")
                } else {
                    val read = recording.parts.getOrNull(recording.read - 1)?.toMs ?: 0
                    Text(
                        "${recording.name} · ${clock(recording.wav.durationMs)}" +
                            when {
                                recording.done -> " · leído completo"
                                recording.read > 0 -> " · leído hasta ${clock(read)}"
                                else -> ""
                            },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text("En la tarjeta suena:", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AppToggle("Audio original", state.original) { miner.setOriginal(true) }
                        AppToggle("Voz de Gemini", !state.original, Modifier.testTag("oraciones_voz_todas")) { miner.setOriginal(false) }
                    }
                    if (!recording.done) {
                        Actions {
                            AppButton(onClick = miner::readRecording, enabled = idle, modifier = Modifier.testTag("oraciones_leer")) {
                                Text(if (recording.read == 0) "Leer oraciones" else "Seguir leyendo")
                            }
                            AppOutlinedButton(onClick = miner::addParts, enabled = idle, modifier = Modifier.testTag("oraciones_trozos")) { Text("Elegir los trozos yo") }
                        }
                        Hint("Gemini escribe y traduce lo que oye. Con «Elegir los trozos yo» el audio no sale de aquí: lo oyes por partes y escribes la oración.")
                    }
                }
            }
        }
        OutlinedTextField(
            value = state.source,
            onValueChange = miner::setSource,
            label = { Text("De dónde es (opcional)") },
            placeholder = { Text("p. ej. Workbook 4A · unidad 5") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Las oraciones encontradas o escritas, y el envío. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SentenceList(container: AppContainer, state: SentenceMiner.State) {
    val miner = container.miner
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val settings by container.settings.state.collectAsState()
    val deck = settings.ankiDeck(words = false)
    val sends by container.ankiSends.all.collectAsState()
    val send = sends[SEND_ID]
    val idle = state.working == null && send?.step == null

    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var editingDeck by rememberSaveable { mutableStateOf(false) }
    var lookup by remember { mutableStateOf<Pair<String, String>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var missingTypes by remember { mutableStateOf<List<String>?>(null) }
    var permissionTick by remember { mutableIntStateOf(0) }
    val requestPermission = rememberAnkiPermissionRequester { granted ->
        permissionTick++
        message = if (granted) "Permiso de AnkiDroid concedido." else "Sin permiso de AnkiDroid no se pueden mandar tarjetas."
    }
    val syncAnki = rememberAnkiSyncLauncher { message = it }

    // Cuáles ya tienes, mandadas desde aquí, desde Workbook o hechas por Maru.
    val written = remember(state.items) { state.items.map { it.sentence }.filter { it.isNotBlank() }.toSet() }
    LaunchedEffect(written, permissionTick) {
        if (written.isEmpty()) return@LaunchedEffect
        val existing = try {
            container.anki.existingKeys(emptyList(), written.map { SentenceCard(it, "") }, deck)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptySet()
        }
        miner.markSent(existing)
    }
    LaunchedEffect(send?.outcome) {
        val done = send?.outcome ?: return@LaunchedEffect
        if (done.missingTypes.isNotEmpty()) missingTypes = done.missingTypes else message = done.message
        container.ankiSends.seen(SEND_ID)
    }

    val player = rememberClipPlayer { message = it }
    val ready = state.items.filter { it.checked && it.sentence.isNotBlank() && it.key !in state.sent }.distinctBy { it.key }
    var preparing by remember { mutableStateOf(false) }

    fun sendAll(createMissing: Boolean) {
        if (preparing) return
        preparing = true
        message = null
        player.stop()
        scope.launch {
            try {
                // Cada tarjeta con las palabras del diccionario, como la de una página del workbook.
                val month = YearMonth.now().toString()
                val chosen = withContext(Dispatchers.Default) {
                    val analyzer = container.kiwi.analyzer()
                    ready.map { miner.withClip(it, MinedCards.card(it.sentence, it.english, it.grammar, it.words, it.source, month, container.dictionary, analyzer)) }
                }
                container.ankiSends.batch(SEND_ID, emptyList(), chosen, settings.ankiDeck(words = true), deck, createMissing) { miner.markSent(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "No se pudo preparar el audio."
            } finally {
                preparing = false
            }
        }
    }

    lookup?.let { (word, sentence) -> OfflineWordLookupDialog(initialWord = word, sentence = sentence, container = container, onDismiss = { lookup = null }) }
    missingTypes?.let { names ->
        MissingAnkiTypesDialog(
            names = names,
            onCreate = { missingTypes = null; sendAll(createMissing = true) },
            onSync = syncAnki?.let { sync -> { missingTypes = null; sync() } },
            onDismiss = { missingTypes = null },
        )
    }
    if (editingDeck) DeckDialog(container, deck) { editingDeck = false }
    state.items.firstOrNull { it.id == editingId }?.let { item ->
        EditSentenceDialog(item, onDismiss = { editingId = null }) { sentence, english, grammar ->
            miner.change(item.id) { it.copy(sentence = sentence, english = english, grammar = grammar, checked = it.checked || it.sentence.isBlank()) }
            editingId = null
        }
    }

    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Oraciones (${state.items.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (state.items.any { it.key in state.sent }) AppTextButton(onClick = miner::clearSent, enabled = idle) { Text("Quitar las enviadas") }
        }
        MissingAnalyzerNote(container.kiwi)
        state.items.forEach { item ->
            SentenceItem(
                item = item,
                inAnki = item.sentence.isNotBlank() && item.key in state.sent,
                enabled = idle,
                container = container,
                player = player,
                onEdit = { editingId = item.id },
                onWord = { lookup = it to item.sentence },
            )
        }
        val incomplete = state.items.count { it.incomplete }
        if (incomplete > 0) {
            AppOutlinedButton(onClick = miner::complete, enabled = idle, modifier = Modifier.testTag("oraciones_completar")) { Text("Completar con IA ($incomplete)") }
            Hint("Traduce y explica la gramática de las que no tienen traducción. No cambia lo que ya escribiste.")
        }
    }

    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Mazo: $deck", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            AppTextButton(onClick = { editingDeck = true }, enabled = idle) { Text("Cambiar mazo") }
        }
        val installed = remember(permissionTick) { container.anki.isInstalled() }
        val needsPermission = remember(permissionTick) { container.anki.needsPermission() }
        when {
            !installed -> Hint("Instala AnkiDroid en este celular para enviar tarjetas (o hazlo desde KoreanDiary en Windows con Anki abierto).")
            needsPermission -> {
                Hint("Falta el permiso de AnkiDroid para comprobar duplicados y crear tarjetas.")
                AppOutlinedButton(onClick = requestPermission) { Text("Permitir acceso a AnkiDroid") }
            }
        }
        send?.step?.let {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Hint(it)
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.secondary, modifier = Modifier.testTag("oraciones_resultado")) }
        Actions {
            AppButton(
                onClick = { sendAll(createMissing = false) },
                enabled = idle && !preparing && installed && !needsPermission && ready.isNotEmpty(),
                modifier = Modifier.testTag("oraciones_enviar"),
            ) { Text(if (ready.isEmpty()) "Enviar a Anki" else "Enviar ${ready.size} a Anki") }
            if (syncAnki != null && installed) AppOutlinedButton(onClick = syncAnki, enabled = idle) { Text("Sincronizar AnkiDroid") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SentenceItem(
    item: SentenceMiner.Item,
    inAnki: Boolean,
    enabled: Boolean,
    container: AppContainer,
    player: ClipPlayer,
    onEdit: () -> Unit,
    onWord: (String) -> Unit,
) {
    val miner = container.miner
    val scheme = MaterialTheme.colorScheme
    val empty = item.sentence.isBlank()
    Row(Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).padding(horizontal = 6.dp, vertical = 6.dp).testTag("oracion_${item.id}")) {
        Checkbox(
            checked = !empty && (item.checked || inAnki),
            onCheckedChange = { checked -> miner.change(item.id) { it.copy(checked = checked) } },
            enabled = enabled && !inAnki && !empty,
        )
        Column(Modifier.weight(1f).padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (empty) {
                Text("Escucha el trozo y escribe la oración con «Editar».", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            } else {
                TappableKoreanText(text = item.sentence, onWord = onWord, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Text(
                    item.english.ifBlank { "Sin traducción todavía." },
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                item.warning?.let { Text("Posible error: $it", style = MaterialTheme.typography.bodySmall, color = scheme.error) }
                CorrectionIntegrityNote(text = item.sentence, container = container, onInspectWord = { w, _ -> onWord(w) })
                item.grammar.forEach { g -> Text(grammarLine(g), style = MaterialTheme.typography.bodySmall) }
            }
            item.clip?.let { clip ->
                val playing = player.playing == item.id
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppOutlinedButton(onClick = { if (playing) player.stop() else player.play(item.id) { miner.audioOf(clip) } }) {
                        Text(if (playing) "■ Parar" else "▶ Oír ${seconds(clip.range.lengthMs)}")
                    }
                    if (!inAnki && !empty) {
                        AppTextButton(onClick = { miner.change(item.id) { it.copy(original = !it.original) } }, enabled = enabled) {
                            Text(if (item.original) "Con el audio original" else "Con la voz de Gemini")
                        }
                    }
                }
                if (!inAnki && item.original) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        Trim("Inicio", clip.range.fromMs, enabled) { miner.trim(item.id, from = it) }
                        Trim("Fin", clip.range.toMs, enabled) { miner.trim(item.id, to = it) }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (inAnki) {
                    Text("ya en Anki", style = MaterialTheme.typography.labelMedium, color = scheme.secondary, modifier = Modifier.weight(1f))
                } else {
                    AppTextButton(onClick = onEdit, enabled = enabled) { Text("Editar") }
                    Spacer(Modifier.weight(1f))
                }
                AppTextButton(onClick = { miner.remove(item.id) }, enabled = enabled) { Text("Quitar") }
            }
        }
    }
}

/** «Inicio» o «Fin» del trozo, de a dos décimas. */
@Composable
private fun Trim(label: String, at: Long, enabled: Boolean, onMove: (Long) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label ${clock(at, tenths = true)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AppTextButton(onClick = { onMove(-STEP_MS) }, enabled = enabled) { Text("−") }
        AppTextButton(onClick = { onMove(STEP_MS) }, enabled = enabled) { Text("+") }
    }
}

@Composable
private fun EditSentenceDialog(item: SentenceMiner.Item, onDismiss: () -> Unit, onSave: (String, String, List<GrammarNote>) -> Unit) {
    var sentence by rememberSaveable(item.id) { mutableStateOf(item.sentence) }
    var english by rememberSaveable(item.id) { mutableStateOf(item.english) }
    var grammar by rememberSaveable(item.id) { mutableStateOf(item.grammar.joinToString("\n", transform = ::grammarLine)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Editar oración") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(sentence, { sentence = it }, label = { Text("Oración en coreano") }, minLines = 2, modifier = Modifier.fillMaxWidth().testTag("oracion_editar_coreano"))
                OutlinedTextField(english, { english = it }, label = { Text("Traducción al inglés") }, minLines = 2, modifier = Modifier.fillMaxWidth().testTag("oracion_editar_ingles"))
                OutlinedTextField(
                    grammar, { grammar = it },
                    label = { Text("Gramática (una por línea)") },
                    placeholder = { Text("-느라고: por estar haciendo algo") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                Hint("Las palabras de la tarjeta salen solas del diccionario.")
            }
        },
        confirmButton = {
            AppButton(
                enabled = sentence.isNotBlank(),
                onClick = { onSave(sentence.trim().replace(Regex("\\s+"), " "), english.trim(), grammar.lines().mapNotNull(::grammarNote)) },
                modifier = Modifier.testTag("oracion_editar_guardar"),
            ) { Text("Guardar") }
        },
        dismissButton = { AppTextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun DeckDialog(container: AppContainer, deck: String, onDismiss: () -> Unit) {
    var draft by rememberSaveable { mutableStateOf(deck) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mazo de oraciones") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Hint("Es el mismo mazo de las oraciones de Workbook: si lo cambias aquí, cambia allí. Vacío, vuelve al de tu nivel.")
                OutlinedTextField(draft, { draft = it }, label = { Text("Mazo de oraciones") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            AppButton(onClick = {
                container.settings.update { s -> s.copy(ankiSentenceDeck = AnkiDecks.chosenDeck(draft, s.copy(ankiSentenceDeck = "").ankiDeck(words = false))) }
                onDismiss()
            }) { Text("Guardar") }
        },
        dismissButton = { AppTextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** Suena un trozo a la vez; [playing] es el de esa oración. */
private class ClipPlayer(val playing: Long?, val play: (Long, () -> PcmAudio) -> Unit, val stop: () -> Unit)

@Composable
private fun rememberClipPlayer(onError: (String) -> Unit): ClipPlayer {
    val scope = rememberCoroutineScope()
    val output = remember { PcmOutput() }
    var playing by remember { mutableStateOf<Long?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(output) { onDispose { output.stop() } }
    fun stop() {
        job?.cancel()
        output.stop()
        playing = null
    }
    return ClipPlayer(
        playing = playing,
        play = { id, audio ->
            stop()
            playing = id
            job = scope.launch {
                try {
                    val pcm = withContext(Dispatchers.IO) { audio() }
                    output.play(pcm)
                    delay(pcm.durationMs + 150)
                    output.stop()
                    playing = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    playing = null
                    onError("No se pudo oír el trozo: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        },
        stop = ::stop,
    )
}

private const val STEP_MS = 200L

private fun grammarLine(g: GrammarNote): String = listOf(g.head, g.body).filter { it.isNotBlank() }.joinToString(": ")

/** «-느라고: por estar haciendo» → forma y explicación. Sin dos puntos, es solo la forma. */
internal fun grammarNote(line: String): GrammarNote? {
    val head = line.substringBefore(':').trim()
    val body = line.substringAfter(':', "").trim()
    return if (head.isEmpty() && body.isEmpty()) null else GrammarNote(head, body)
}

private fun clock(ms: Long, tenths: Boolean = false): String {
    val s = ms / 1000
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}" + if (tenths) ",${ms % 1000 / 100}" else ""
}

private fun seconds(ms: Long): String = "${ms / 1000},${ms % 1000 / 100} s"

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant).padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
    content = content,
)
