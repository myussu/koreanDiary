package com.jorge.koreandiary.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.PromptItem
import com.jorge.koreandiary.anki.AnkiBatchOutcome
import com.jorge.koreandiary.anki.AnkiCase
import com.jorge.koreandiary.anki.ConversationCards
import com.jorge.koreandiary.anki.ConversationSentenceProposal
import com.jorge.koreandiary.anki.ConversationWordOrigin
import com.jorge.koreandiary.anki.ConversationWordProposal
import com.jorge.koreandiary.anki.SentenceEdit
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.anki.casesOf
import com.jorge.koreandiary.conversation.ExternalAskedItem
import com.jorge.koreandiary.conversation.ExternalChatParser
import com.jorge.koreandiary.conversation.ExternalChatPrompts
import com.jorge.koreandiary.conversation.ExternalChatSession
import com.jorge.koreandiary.conversation.ExternalUsedItem
import com.jorge.koreandiary.data.ExternalStudyAction
import com.jorge.koreandiary.data.ExternalStudyPreview
import com.jorge.koreandiary.data.ItemRef
import com.jorge.koreandiary.data.db.ItemType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val externalDateFormat = DateTimeFormatter.ofPattern("d MMM · HH:mm", Locale.forLanguageTag("es"))

private fun formatExternalDate(ms: Long): String =
    externalDateFormat.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

private object ExternalTopic {
    const val FREE = "libre"
    const val DIARY = "diario"
    const val OTHER = "otro"
}

/**
 * Pantalla completa de «Chat externo» (usada en Windows). En Android el mismo panel
 * ([ExternalChatPanel]) se incrusta como tercera pestaña de «Hablar y escuchar».
 */
@Composable
fun ExternalChatScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    var activeSessionId by rememberSaveable { mutableStateOf<Long?>(null) }
    val scroll = rememberScrollState()
    LaunchedEffect(activeSessionId) { scroll.scrollTo(0) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .fillMaxSize()
                .widthIn(max = 860.dp)
                .verticalScroll(scroll)
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppTextButton(
                    onClick = {
                        if (activeSessionId != null) activeSessionId = null else onBack()
                    },
                ) { Text(if (activeSessionId != null) "‹ Sesiones" else "‹ Diario") }
                Text("Chat externo", style = MaterialTheme.typography.titleLarge)
            }
            ExternalChatPanel(
                container = container,
                activeSessionId = activeSessionId,
                onActiveSessionChange = { activeSessionId = it },
                showSessionBackButton = false,
            )
            Spacer(Modifier.padding(bottom = 16.dp))
        }
    }
}

/**
 * Flujo compartido de conversación externa (Gemini / ChatGPT / Claude → Estudio + Anki).
 * No tiene scroll vertical propio para incrustarse limpiamente tanto en [ExternalChatScreen]
 * como en la pestaña «Chat externo» de `ConversationScreen`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExternalChatPanel(
    container: AppContainer,
    activeSessionId: Long?,
    onActiveSessionChange: (Long?) -> Unit,
    modifier: Modifier = Modifier,
    showSessionBackButton: Boolean = true,
) {
    val sessions by container.externalChats.sessions.collectAsState()
    val settings by container.settings.state.collectAsState()
    val copyText = rememberCopyText()
    val scope = rememberCoroutineScope()

    var loadingSetup by remember(container) { mutableStateOf(true) }
    var targets by remember(container) { mutableStateOf<List<PromptItem>>(emptyList()) }
    var details by remember(container) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var excluded by remember(container) { mutableStateOf<Set<String>>(emptySet()) }
    var inspectedRef by remember(container) { mutableStateOf<String?>(null) }
    var diaryToday by remember(container) { mutableStateOf<String?>(null) }
    var topicMode by rememberSaveable { mutableStateOf(ExternalTopic.FREE) }
    var customTopic by rememberSaveable { mutableStateOf("") }
    var rawInput by rememberSaveable { mutableStateOf("") }
    var lobbyMessage by remember { mutableStateOf<String?>(null) }
    var lobbyError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(container, settings.level, settings.grammarLevels) {
        loadingSetup = true
        container.externalChats.refresh()
        val today = LocalDate.now().toString()
        val diary = runCatching {
            container.diary.pageSummaries.first()
                .filter { it.date == today }
                .mapNotNull { it.preview?.takeIf { p -> p.isNotBlank() } }
                .joinToString("\n")
                .ifBlank { null }
        }.getOrNull()
        val loaded = runCatching {
            val now = System.currentTimeMillis()
            val sug = container.suggestions.suggest(
                now,
                settings.grammarLevelList,
                settings.standardLevel,
                wordCount = 4,
                grammarCount = 2,
                newWordsPerPage = 1,
                gapWordCount = 0,
                gapGrammarCount = 1,
                ankiStages = currentAnkiStages(container),
                dueCutoff = endOfLocalDay(now),
            )
            val fsrs = sug.words.map { ItemRef(ItemType.WORD, it.id) } +
                sug.grammar.map { ItemRef(ItemType.GRAMMAR, it.id) } +
                sug.gapGrammar.map { ItemRef(ItemType.STD_GRAMMAR, it.id.toLong()) }
            val lessons = container.driveSync.lessonGrammar(container.workbook.recentLessonGrammar(now))
            val priority = container.study.priorityItems(now, lessons)
                .filterNot { it in fsrs }
                .take(2)
            val refs = priority + fsrs
            container.study.promptItems(refs) to container.study.details(refs)
        }.getOrDefault(emptyList<PromptItem>() to emptyMap())
        diaryToday = diary
        targets = loaded.first
        details = loaded.second
        if (diary != null && topicMode == ExternalTopic.FREE) topicMode = ExternalTopic.DIARY
        if (diary == null && topicMode == ExternalTopic.DIARY) topicMode = ExternalTopic.FREE
        loadingSetup = false
    }

    val activeSession = activeSessionId?.let { id -> sessions.firstOrNull { it.id == id } }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (activeSession != null) {
            ExternalSessionDetail(
                container = container,
                session = activeSession,
                showBackButton = showSessionBackButton,
                onBack = { onActiveSessionChange(null) },
                onDeleted = { onActiveSessionChange(null) },
            )
            return@Column
        }

        val scheme = MaterialTheme.colorScheme
        val activeTargets = remember(targets, excluded) { targets.filter { it.ref !in excluded } }

        Text(
            "Practica en Gemini, ChatGPT o Claude con tu suscripción y pega aquí el resumen para registrar " +
                "lo practicado en Estudio (FSRS) y mandar oraciones o palabras a Anki en formato Maru.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )

        // 1. Prompt de inicio (opcional)
        SquareCard {
            Text("1. Empezar la charla (opcional)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Incluye tu perfil, nivel (${settings.level}) y los objetivos FSRS del día para que la IA los saque de forma natural.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            SectionLabel("Tema")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AppToggle("Libre", topicMode == ExternalTopic.FREE) { topicMode = ExternalTopic.FREE }
                if (diaryToday != null) {
                    AppToggle("Mi diario de hoy", topicMode == ExternalTopic.DIARY) { topicMode = ExternalTopic.DIARY }
                }
                AppToggle("Otro", topicMode == ExternalTopic.OTHER) { topicMode = ExternalTopic.OTHER }
            }
            if (topicMode == ExternalTopic.OTHER) {
                OutlinedTextField(
                    value = customTopic,
                    onValueChange = { customTopic = it },
                    singleLine = true,
                    label = { Text("¿De qué quieres hablar?") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            SectionLabel("Objetivos de repaso")
            when {
                loadingSetup -> Text("Cargando…", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                targets.isEmpty() -> Text(
                    "Tu lista de estudio está vacía: el prompt saldrá sin objetivos específicos.",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                else -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        targets.forEach { t ->
                            val isExcluded = t.ref in excluded
                            AppTag(
                                text = if (isExcluded) "✕ ${t.label}" else t.label,
                                selected = inspectedRef == t.ref,
                                accent = !isExcluded,
                                onClick = {
                                    excluded = if (isExcluded) excluded - t.ref else excluded + t.ref
                                    inspectedRef = t.ref
                                },
                            )
                        }
                    }
                    inspectedRef?.let { ref ->
                        val item = targets.firstOrNull { it.ref == ref }
                        val detail = details[ref]
                        if (item != null) {
                            val stateText = if (ref in excluded) "quitado de este prompt" else "incluido"
                            Text(
                                "${item.label} ($stateText)" + (detail?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        "Toca un objetivo para quitarlo o volver a incluirlo en el prompt.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }

            AppOutlinedButton(
                onClick = {
                    val topicText = when (topicMode) {
                        ExternalTopic.DIARY -> "mi diario de hoy"
                        ExternalTopic.OTHER -> customTopic.trim().ifEmpty { "vida diaria" }
                        else -> "vida diaria (mi día, comida, trabajo, planes)"
                    }
                    val prompt = ExternalChatPrompts.startPrompt(
                        profile = settings.profile,
                        level = settings.level,
                        standardLevel = settings.standardLevel,
                        topic = topicText,
                        diaryText = if (topicMode == ExternalTopic.DIARY) diaryToday else null,
                        targets = activeTargets,
                    )
                    lobbyError = null
                    lobbyMessage = if (copyText(prompt)) {
                        "Prompt de inicio copiado. Pégalo en Gemini, ChatGPT o Claude."
                    } else {
                        "No se pudo copiar al portapapeles."
                    }
                },
            ) { Text("Copiar prompt para empezar") }
        }

        // 2. Traer el resumen al terminar
        SquareCard {
            Text("2. Traer el resumen al terminar", style = MaterialTheme.typography.titleMedium)
            Text(
                "Funciona con cualquier conversación (hayas usado o no el prompt de arriba). " +
                    "Copia el prompt de resumen, pégalo al final de tu chat y trae aquí el JSON.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            AppOutlinedButton(
                onClick = {
                    val prompt = ExternalChatPrompts.summaryPrompt(
                        level = settings.level,
                        standardLevel = settings.standardLevel,
                        targets = activeTargets,
                    )
                    lobbyError = null
                    lobbyMessage = if (copyText(prompt)) {
                        "Prompt de resumen copiado. Pégalo al final de tu chat y copia el JSON que devuelva."
                    } else {
                        "No se pudo copiar al portapapeles."
                    }
                },
            ) { Text("Copiar prompt de resumen") }

            OutlinedTextField(
                value = rawInput,
                onValueChange = { rawInput = it; lobbyError = null },
                label = { Text("Pega aquí el JSON de la IA") },
                minLines = 4,
                maxLines = 10,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AppButton(
                    enabled = rawInput.isNotBlank(),
                    onClick = {
                        val trimmed = rawInput.trim()
                        val parsed = try {
                            ExternalChatParser.parse(trimmed)
                        } catch (e: ParseException) {
                            lobbyError = e.message ?: "No se pudo leer el JSON."
                            return@AppButton
                        }
                        scope.launch {
                            try {
                                val now = System.currentTimeMillis()
                                val nextId = maxOf(now, (sessions.maxOfOrNull { it.id } ?: 0L) + 1L)
                                val session = ExternalChatSession(
                                    id = nextId,
                                    createdAt = now,
                                    rawJson = trimmed,
                                    summary = parsed,
                                )
                                container.externalChats.save(session)
                                rawInput = ""
                                lobbyError = null
                                lobbyMessage = null
                                onActiveSessionChange(session.id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                lobbyError = e.message ?: "No se pudo guardar la sesión."
                            }
                        }
                    },
                ) { Text("Leer respuesta") }
                if (rawInput.isNotBlank()) {
                    AppTextButton(onClick = { rawInput = ""; lobbyError = null }) { Text("Limpiar") }
                }
            }

            lobbyMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.secondary)
            }
            lobbyError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error)
            }
        }

        // 3. Sesiones anteriores
        if (sessions.isNotEmpty()) {
            SectionLabel("Sesiones anteriores")
            sessions.forEach { s ->
                ExternalSessionRow(s) { onActiveSessionChange(s.id) }
            }
        }
    }
}

@Composable
private fun ExternalSessionRow(session: ExternalChatSession, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val sum = session.summary
    val counts = buildList {
        if (sum.used.isNotEmpty()) add("${sum.used.size} ${if (sum.used.size == 1) "practicada" else "practicadas"}")
        if (sum.asked.isNotEmpty()) add("${sum.asked.size} ${if (sum.asked.size == 1) "duda" else "dudas"}")
        if (sum.sentences.isNotEmpty()) add("${sum.sentences.size} ${if (sum.sentences.size == 1) "oración" else "oraciones"}")
    }.joinToString(" · ")
    val duration = if (sum.durationMin > 0) " · ${sum.durationMin} min" else ""
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, scheme.outlineVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                sum.topic.ifBlank { "Conversación externa" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                "${formatExternalDate(session.createdAt)}$duration" + if (counts.isNotEmpty()) " · $counts" else "",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                if (session.fsrsApplied) "Estudio ✓" else "Sin registrar",
                style = MaterialTheme.typography.labelMedium,
                color = if (session.fsrsApplied) scheme.primary else scheme.onSurfaceVariant,
            )
            if (session.ankiSent.isNotEmpty()) {
                Text(
                    "Anki (${session.ankiSent.size})",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.secondary,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExternalSessionDetail(
    container: AppContainer,
    session: ExternalChatSession,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val settings by container.settings.state.collectAsState()
    val scope = rememberCoroutineScope()
    val sum = session.summary

    var confirmDelete by remember { mutableStateOf(false) }
    var lookupTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

    // ─── Estado de Estudio / FSRS ───
    val preview by produceState(ExternalStudyPreview(), session.id, session.fsrsApplied) {
        value = if (session.fsrsApplied) {
            ExternalStudyPreview()
        } else {
            runCatching { container.study.previewExternalChat(sum.used, sum.asked) }
                .getOrDefault(ExternalStudyPreview())
        }
    }
    var selectedUsed by remember(session.id) { mutableStateOf(sum.used.indices.toSet()) }
    var selectedAsked by remember(session.id) { mutableStateOf(sum.asked.indices.toSet()) }
    var applyingStudy by remember(session.id) { mutableStateOf(false) }
    var studyError by remember(session.id) { mutableStateOf<String?>(null) }
    var showAppliedDetails by remember(session.id) { mutableStateOf(false) }

    // ─── Estado de Anki ───
    val wordDeck = settings.ankiConversationDeck(words = true)
    val sentenceDeck = settings.ankiConversationDeck(words = false)
    val source = remember(sum.topic) { ConversationCards.source(sum.topic) }
    val month = remember(session.createdAt) {
        YearMonth.from(Instant.ofEpochMilli(session.createdAt).atZone(ZoneId.systemDefault())).toString()
    }
    val proposals by produceState<Pair<List<ConversationSentenceProposal>, List<ConversationWordProposal>>?>(
        null,
        session.id,
        session.ankiSentenceEdits,
    ) {
        value = withContext(Dispatchers.Default) {
            // Cargándolo, como en Workbook: sin él las oraciones salían explicadas palabra por palabra. Sin Anki no hay
            // tarjetas que mandar, y ahí no vale la memoria.
            val analyzer = if (container.anki.isInstalled()) container.kiwi.analyzer() else container.kiwi.loadedOrNull()
            val sentences = ConversationCards.sentences(
                summary = sum,
                dictionary = container.dictionary,
                analyzer = analyzer,
                source = source,
                month = month,
                edits = session.ankiSentenceEdits,
            )
            val words = ConversationCards.words(
                summary = sum,
                dictionary = container.dictionary,
                catalog = container.catalog,
                analyzer = analyzer,
                source = source,
                month = month,
                edits = session.ankiSentenceEdits,
            )
            sentences to words
        }
    }
    val sentenceProposals = proposals?.first.orEmpty()
    val wordProposals = proposals?.second.orEmpty()

    var permissionTick by remember { mutableIntStateOf(0) }
    var liveExisting by remember(session.id) { mutableStateOf<Set<String>>(emptySet()) }
    // De las palabras que ya están en Anki, lo que les falta ahí, y en qué va o cómo terminó lo que pediste con sus botones (D-24).
    var ankiCases by remember(session.id) { mutableStateOf<Map<String, AnkiCase>>(emptyMap()) }
    var caseNote by remember(session.id) { mutableStateOf<Pair<String, String>?>(null) }
    val alreadyInAnki = remember(session.ankiSent, liveExisting, ankiCases) { session.ankiSent + liveExisting + ankiCases.keys }

    var initializedForSession by remember(session.id) { mutableStateOf(false) }
    var selectedAnki by remember(session.id) { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(proposals, session.id) {
        val loaded = proposals ?: return@LaunchedEffect
        if (!initializedForSession) {
            initializedForSession = true
            val initial = buildSet {
                loaded.first.filter { it.preselected }.forEach { add(WorkbookCards.key(it.card)) }
                loaded.second.filter { it.preselected }.forEach { add(WorkbookCards.key(it.card)) }
            }
            selectedAnki = initial - alreadyInAnki
        }
    }

    LaunchedEffect(proposals, session.id, permissionTick) {
        val loaded = proposals ?: return@LaunchedEffect
        val live = runCatching {
            container.anki.existingKeys(loaded.second.map { it.card }, loaded.first.map { it.card })
        }.getOrDefault(emptySet())
        liveExisting = live
        if (live.isNotEmpty()) selectedAnki = selectedAnki - live
        ankiCases = container.anki.casesOf(container.dictionary, loaded.second.map { it.card to it.hint })
    }

    var editingDecks by remember { mutableStateOf(false) }
    var editingSentenceKey by remember { mutableStateOf<String?>(null) }
    var showPracticedWords by remember(session.id) { mutableStateOf(false) }
    var sendingProgress by remember(session.id) { mutableStateOf<String?>(null) }
    var ankiMessage by remember(session.id) { mutableStateOf<String?>(null) }
    var missingTypesDialog by remember(session.id) { mutableStateOf<List<String>?>(null) }

    val requestAnkiPermission = rememberAnkiPermissionRequester { granted ->
        permissionTick++
        ankiMessage = if (granted) {
            "Permiso de AnkiDroid concedido."
        } else {
            "Sin permiso de AnkiDroid no se pueden mandar tarjetas."
        }
    }
    val syncAnkiLauncher = rememberAnkiSyncLauncher { err -> ankiMessage = err }

    fun sendSelectedToAnki(createMissing: Boolean) {
        val chosenWords = wordProposals.filter { WorkbookCards.key(it.card) in selectedAnki && WorkbookCards.key(it.card) !in alreadyInAnki }
            .map { it.card }
        val chosenSentences = sentenceProposals.filter { WorkbookCards.key(it.card) in selectedAnki && WorkbookCards.key(it.card) !in alreadyInAnki }
            .map { it.card }
        if (chosenWords.isEmpty() && chosenSentences.isEmpty()) return
        scope.launch {
            sendingProgress = "Preparando tarjetas para Anki…"
            ankiMessage = null
            try {
                when (
                    val outcome = container.anki.sendBatch(
                        words = chosenWords,
                        sentences = chosenSentences,
                        wordDeck = wordDeck,
                        sentenceDeck = sentenceDeck,
                        createMissing = createMissing,
                        progress = { sendingProgress = it },
                    )
                ) {
                    is AnkiBatchOutcome.MissingTypes -> {
                        missingTypesDialog = outcome.names
                    }
                    is AnkiBatchOutcome.Sent -> {
                        if (outcome.keys.isNotEmpty()) {
                            container.externalChats.update(session.id) { cur ->
                                cur.copy(ankiSent = cur.ankiSent + outcome.keys)
                            }
                            selectedAnki = selectedAnki - outcome.keys
                            liveExisting = liveExisting + outcome.keys
                        }
                        ankiMessage = outcome.message
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ankiMessage = e.message ?: "No se pudieron mandar las tarjetas a Anki."
            } finally {
                sendingProgress = null
            }
        }
    }

    /** Suma el significado de la palabra a la tarjeta que ya tienes o, con [apart], le hace la suya (D-24). */
    fun putInAnki(card: WordCard, apart: Boolean) {
        val key = WorkbookCards.key(card)
        val case = ankiCases[key] ?: return
        if (sendingProgress != null) return
        scope.launch {
            val step: (String) -> Unit = { text ->
                sendingProgress = text
                caseNote = key to text
            }
            step("Preparando…")
            try {
                val result = if (apart) container.anki.sendApart(card, wordDeck, step) else container.anki.addMeaning(card, case.note, step)
                if (result.sent || result.alreadyExists) {
                    container.externalChats.update(session.id) { cur -> cur.copy(ankiSent = cur.ankiSent + key) }
                    liveExisting = liveExisting + key
                    ankiCases = ankiCases - key
                }
                caseNote = key to result.message
            } finally {
                sendingProgress = null
            }
        }
    }

    // ─── Diálogos ───
    lookupTarget?.let { (word, sentence) ->
        OfflineWordLookupDialog(
            initialWord = word,
            sentence = sentence,
            container = container,
            onDismiss = { lookupTarget = null },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("¿Eliminar esta sesión?") },
            text = {
                Text(
                    "Se borrará el registro guardado de esta conversación externa. " +
                        "Lo que ya registraste en Estudio o mandaste a Anki se conserva.",
                )
            },
            confirmButton = {
                AppButton(
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            container.externalChats.delete(session.id)
                            onDeleted()
                        }
                    },
                ) { Text("Eliminar") }
            },
            dismissButton = { AppTextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } },
        )
    }

    if (editingDecks) {
        var wordDeckDraft by remember(wordDeck) { mutableStateOf(wordDeck) }
        var sentenceDeckDraft by remember(sentenceDeck) { mutableStateOf(sentenceDeck) }
        AlertDialog(
            onDismissRequest = { editingDecks = false },
            title = { Text("Mazos de Anki para conversación") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Solo cambian para conversaciones externas; tus mazos de Workbook y Estudio siguen igual.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = wordDeckDraft,
                        onValueChange = { wordDeckDraft = it },
                        label = { Text("Mazo de palabras") },
                        placeholder = { Text("p. ej. Coreano::3 Conversation::Words") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = sentenceDeckDraft,
                        onValueChange = { sentenceDeckDraft = it },
                        label = { Text("Mazo de oraciones") },
                        placeholder = { Text("p. ej. Coreano::3 Conversation::Sentences") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                AppButton(
                    onClick = {
                        val w = wordDeckDraft.trim()
                        val s = sentenceDeckDraft.trim()
                        container.settings.update { cur ->
                            val defW = cur.ankiDeck(words = true)
                            val defS = cur.ankiDeck(words = false)
                            cur.copy(
                                ankiConvWordDeck = if (w.isEmpty() || w == defW) "" else w,
                                ankiConvSentenceDeck = if (s.isEmpty() || s == defS) "" else s,
                            )
                        }
                        editingDecks = false
                    },
                ) { Text("Guardar") }
            },
            dismissButton = {
                Row {
                    if (settings.ankiConvWordDeck.isNotBlank() || settings.ankiConvSentenceDeck.isNotBlank()) {
                        AppTextButton(
                            onClick = {
                                container.settings.update { it.copy(ankiConvWordDeck = "", ankiConvSentenceDeck = "") }
                                editingDecks = false
                            },
                        ) { Text("Por defecto") }
                    }
                    AppTextButton(onClick = { editingDecks = false }) { Text("Cancelar") }
                }
            },
        )
    }

    val editingProposal = editingSentenceKey?.let { k -> sentenceProposals.firstOrNull { WorkbookCards.key(it.card) == k } }
    editingProposal?.let { proposal ->
        val currentKey = WorkbookCards.key(proposal.card)
        var sentenceText by remember(proposal.rawKey, currentKey) { mutableStateOf(proposal.card.sentence) }
        var translationText by remember(proposal.rawKey, currentKey) { mutableStateOf(proposal.card.translation) }
        AlertDialog(
            onDismissRequest = { editingSentenceKey = null },
            title = { Text("Editar oración para Anki") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = sentenceText,
                        onValueChange = { sentenceText = it },
                        label = { Text("Oración en coreano") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = translationText,
                        onValueChange = { translationText = it },
                        label = { Text("Traducción al inglés") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                AppButton(
                    enabled = sentenceText.isNotBlank(),
                    onClick = {
                        val cleanSentence = sentenceText.trim()
                        val cleanTranslation = translationText.trim()
                        val newKey = "s:" + WorkbookCards.normalized(cleanSentence)
                        if (currentKey in selectedAnki) {
                            selectedAnki = (selectedAnki - currentKey) + newKey
                        }
                        editingSentenceKey = null
                        scope.launch {
                            container.externalChats.update(session.id) { cur ->
                                val nextEdits = LinkedHashMap(cur.ankiSentenceEdits).apply {
                                    put(proposal.rawKey, SentenceEdit(cleanSentence, cleanTranslation))
                                }
                                cur.copy(ankiSentenceEdits = nextEdits)
                            }
                        }
                    },
                ) { Text("Guardar") }
            },
            dismissButton = {
                Row {
                    if (proposal.edited) {
                        AppTextButton(
                            onClick = {
                                if (currentKey in selectedAnki) {
                                    selectedAnki = (selectedAnki - currentKey) + proposal.rawKey
                                }
                                editingSentenceKey = null
                                scope.launch {
                                    container.externalChats.update(session.id) { cur ->
                                        val nextEdits = LinkedHashMap(cur.ankiSentenceEdits).apply { remove(proposal.rawKey) }
                                        cur.copy(ankiSentenceEdits = nextEdits)
                                    }
                                }
                            },
                        ) { Text("Restablecer") }
                    }
                    AppTextButton(onClick = { editingSentenceKey = null }) { Text("Cancelar") }
                }
            },
        )
    }

    missingTypesDialog?.let { names ->
        AlertDialog(
            onDismissRequest = { missingTypesDialog = null },
            title = { Text("Crear tipos de nota de Maru") },
            text = {
                Text(
                    "Faltan en AnkiDroid: ${names.joinToString(" y ")}. " +
                        "Si ya los tienes en Anki de tu PC, sincroniza primero AnkiDroid; si no, puedo crearlos ahora.",
                )
            },
            confirmButton = {
                AppButton(
                    onClick = {
                        missingTypesDialog = null
                        sendSelectedToAnki(createMissing = true)
                    },
                ) { Text("Crear y enviar") }
            },
            dismissButton = { AppTextButton(onClick = { missingTypesDialog = null }) { Text("Cancelar") } },
        )
    }

    // ─── Encabezado de la sesión ───
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (showBackButton) {
            AppTextButton(onClick = onBack) { Text("‹ Sesiones") }
        }
        Column(Modifier.weight(1f)) {
            Text(
                sum.topic.ifBlank { "Conversación externa" },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            val dur = if (sum.durationMin > 0) " · ${sum.durationMin} min" else ""
            Text(
                formatExternalDate(session.createdAt) + dur,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        AppTextButton(onClick = { confirmDelete = true }) { Text("Eliminar") }
    }

    if (sum.comment.isNotBlank()) {
        Text(
            sum.comment,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, scheme.outlineVariant)
                .padding(12.dp),
        )
    }

    // ─── Bloque 1: Estudio y repaso (FSRS) ───
    SquareCard {
        Text("Estudio y repaso (FSRS)", style = MaterialTheme.typography.titleMedium)
        if (sum.used.isEmpty() && sum.asked.isEmpty()) {
            Text(
                "Esta sesión no trajo palabras usadas ni consultadas para Estudio.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        } else if (session.fsrsApplied) {
            Text(
                session.studySummaryText.ifBlank { "Ya registrado en Estudio." },
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.primary,
            )
            AppTextButton(onClick = { showAppliedDetails = !showAppliedDetails }) {
                Text(if (showAppliedDetails) "Ocultar detalle ▴" else "Ver detalle (${sum.used.size + sum.asked.size}) ▾")
            }
            if (showAppliedDetails) {
                if (sum.used.isNotEmpty()) {
                    SectionLabel("Practicadas (${sum.used.size})")
                    sum.used.forEach { u ->
                        val badge = usedRatingBadge(u)
                        Text(
                            "${u.form}" + (u.meaningEs.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") + "  [$badge]",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
                if (sum.asked.isNotEmpty()) {
                    SectionLabel("Consultadas (${sum.asked.size})")
                    sum.asked.forEach { a ->
                        Text(
                            "${a.form}" + (a.meaningEs.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            Text(
                "Revisa y desmarca lo que no quieras registrar. Las usadas cuentan para FSRS (bien, con ayuda = difícil, fallo = otra vez); " +
                    "las consultadas que ya tienes vuelven pronto y las nuevas entran sin usar para que el diario las sugiera.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            if (sum.used.isNotEmpty()) {
                SectionLabel("Practicadas y gramática (${sum.used.size})")
                sum.used.forEachIndexed { idx, u ->
                    val action = preview.usedActions[u.form.trim() to u.isGrammar]
                    val skipped = action == ExternalStudyAction.SKIP
                    val checked = !skipped && idx in selectedUsed
                    UsedPreviewRow(
                        item = u,
                        unverified = u.isGrammar && u.form.trim() in preview.unverifiedGrammar,
                        checked = checked,
                        action = action,
                        enabled = !applyingStudy && !skipped,
                        onToggle = {
                            if (!skipped) {
                                selectedUsed = if (checked) selectedUsed - idx else selectedUsed + idx
                            }
                        },
                        onInspect = if (!u.isGrammar) {
                            { lookupTarget = u.form to "" }
                        } else null,
                    )
                }
            }
            if (sum.asked.isNotEmpty()) {
                SectionLabel("Consultadas / no entendidas (${sum.asked.size})")
                sum.asked.forEachIndexed { idx, a ->
                    val action = preview.askedActions[a.form.trim() to a.isGrammar]
                    val skipped = action == ExternalStudyAction.SKIP
                    val checked = !skipped && idx in selectedAsked
                    AskedPreviewRow(
                        item = a,
                        unverified = a.isGrammar && a.form.trim() in preview.unverifiedGrammar,
                        checked = checked,
                        action = action,
                        enabled = !applyingStudy && !skipped,
                        onToggle = {
                            if (!skipped) {
                                selectedAsked = if (checked) selectedAsked - idx else selectedAsked + idx
                            }
                        },
                        onInspect = if (!a.isGrammar) {
                            { lookupTarget = a.form to "" }
                        } else null,
                    )
                }
            }
            val effectiveUsed = sum.used.indices.filter { idx ->
                idx in selectedUsed && preview.usedActions[sum.used[idx].form.trim() to sum.used[idx].isGrammar] != ExternalStudyAction.SKIP
            }
            val effectiveAsked = sum.asked.indices.filter { idx ->
                idx in selectedAsked && preview.askedActions[sum.asked[idx].form.trim() to sum.asked[idx].isGrammar] != ExternalStudyAction.SKIP
            }
            val totalSelected = effectiveUsed.size + effectiveAsked.size
            AppButton(
                enabled = !applyingStudy && totalSelected > 0,
                onClick = {
                    val chosenUsed = effectiveUsed.map { sum.used[it] }
                    val chosenAsked = effectiveAsked.map { sum.asked[it] }
                    scope.launch {
                        applyingStudy = true
                        studyError = null
                        try {
                            // En el alcance de la app: si sales de la pantalla a la mitad, igual queda anotado
                            // que esta conversación ya contó (antes, al volver, se podía registrar otra vez).
                            container.appScope.async {
                                val result = container.study.applyExternalChat(
                                    sessionId = session.id,
                                    used = chosenUsed,
                                    asked = chosenAsked,
                                    now = System.currentTimeMillis(),
                                )
                                val text = if (result.alreadyApplied) "" else result.describe()
                                container.externalChats.update(session.id) { cur ->
                                    cur.copy(fsrsApplied = true, studySummaryText = text.ifBlank { cur.studySummaryText })
                                }
                                container.driveSync.request()
                            }.await()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            studyError = "No se pudo registrar en Estudio: ${e.message ?: e.javaClass.simpleName}"
                        } finally {
                            applyingStudy = false
                        }
                    }
                },
            ) {
                Text(if (applyingStudy) "Registrando…" else "Registrar en Estudio ($totalSelected)")
            }
            studyError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error)
            }
        }
    }

    // ─── Bloque 2: Tarjetas para Anki ───
    SquareCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Tarjetas para Anki", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            AppTextButton(onClick = { editingDecks = true }, enabled = sendingProgress == null) {
                Text("Cambiar mazos")
            }
        }
        Text(
            "Palabras: $wordDeck\nOraciones: $sentenceDeck",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )

        if (proposals == null) {
            Text("Preparando tarjetas con el diccionario…", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        } else if (sentenceProposals.isEmpty() && wordProposals.isEmpty()) {
            Text(
                "Esta sesión no trae oraciones ni palabras para enviar a Anki.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        } else {
            // ORACIONES
            if (sentenceProposals.isNotEmpty()) {
                HorizontalDivider(color = scheme.outlineVariant)
                SectionLabel("Oraciones · Maru Korean Sentence (${sentenceProposals.size})")
                MissingAnalyzerNote(container.kiwi)
                sentenceProposals.forEach { proposal ->
                    val key = WorkbookCards.key(proposal.card)
                    val inAnki = key in alreadyInAnki
                    val checked = !inAnki && key in selectedAnki
                    SentenceProposalRow(
                        proposal = proposal,
                        container = container,
                        checked = checked,
                        inAnki = inAnki,
                        enabled = sendingProgress == null,
                        onToggle = {
                            if (!inAnki) {
                                selectedAnki = if (checked) selectedAnki - key else selectedAnki + key
                            }
                        },
                        onEdit = { editingSentenceKey = key },
                        onInspectWord = { w, s -> lookupTarget = w to s },
                    )
                }
            }

            // PALABRAS
            if (wordProposals.isNotEmpty()) {
                val primaryWords = wordProposals.filterNot { it.origin.secondary }
                val practicedWords = wordProposals.filter { it.origin.secondary }

                HorizontalDivider(color = scheme.outlineVariant)
                SectionLabel("Palabras · Maru Korean (${wordProposals.size})")
                if (primaryWords.isEmpty()) {
                    Text(
                        "No hubo palabras consultadas ni con error. Puedes elegir alguna de las practicadas abajo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                } else {
                    primaryWords.forEach { proposal ->
                        val key = WorkbookCards.key(proposal.card)
                        val inAnki = key in alreadyInAnki
                        val checked = !inAnki && key in selectedAnki
                        WordProposalRow(
                            proposal = proposal,
                            checked = checked,
                            inAnki = inAnki,
                            enabled = sendingProgress == null,
                            case = ankiCases[key],
                            caseNote = caseNote?.takeIf { it.first == key }?.second,
                            onPut = { apart -> putInAnki(proposal.card, apart) },
                            onToggle = {
                                if (!inAnki) {
                                    selectedAnki = if (checked) selectedAnki - key else selectedAnki + key
                                }
                            },
                            onInspectWord = { lookupTarget = proposal.card.word to proposal.card.sentence },
                        )
                    }
                }
                if (practicedWords.isNotEmpty()) {
                    val chosenPracticed = practicedWords.count {
                        val k = WorkbookCards.key(it.card)
                        k !in alreadyInAnki && k in selectedAnki
                    }
                    val extraCount = if (chosenPracticed > 0) " · $chosenPracticed marcadas" else ""
                    AppTextButton(onClick = { showPracticedWords = !showPracticedWords }) {
                        Text(
                            if (showPracticedWords) "Ocultar palabras practicadas (${practicedWords.size}$extraCount) ▴"
                            else "Otras palabras practicadas (${practicedWords.size}$extraCount) ▾",
                        )
                    }
                    if (showPracticedWords) {
                        practicedWords.forEach { proposal ->
                            val key = WorkbookCards.key(proposal.card)
                            val inAnki = key in alreadyInAnki
                            val checked = !inAnki && key in selectedAnki
                            WordProposalRow(
                                proposal = proposal,
                                checked = checked,
                                inAnki = inAnki,
                                enabled = sendingProgress == null,
                                case = ankiCases[key],
                                caseNote = caseNote?.takeIf { it.first == key }?.second,
                                onPut = { apart -> putInAnki(proposal.card, apart) },
                                onToggle = {
                                    if (!inAnki) {
                                        selectedAnki = if (checked) selectedAnki - key else selectedAnki + key
                                    }
                                },
                                onInspectWord = { lookupTarget = proposal.card.word to proposal.card.sentence },
                            )
                        }
                    }
                }
            }

            // Permisos / estado de Anki + botón de envío
            val needsPermission = remember(permissionTick) { container.anki.needsPermission() }
            val installed = remember(permissionTick) { container.anki.isInstalled() }
            val readyCount = (
                sentenceProposals.map { WorkbookCards.key(it.card) } +
                    wordProposals.map { WorkbookCards.key(it.card) }
                ).distinct().count { it in selectedAnki && it !in alreadyInAnki }

            if (!installed) {
                Text(
                    "Instala AnkiDroid en este celular para enviar tarjetas (o hazlo desde KoreanDiary en Windows con Anki abierto).",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            } else if (needsPermission) {
                Text(
                    "Falta conceder acceso a AnkiDroid para comprobar duplicados y crear tarjetas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                AppOutlinedButton(onClick = requestAnkiPermission) { Text("Permitir acceso a AnkiDroid") }
            }

            sendingProgress?.let { msg ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            ankiMessage?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall, color = scheme.secondary)
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AppButton(
                    enabled = readyCount > 0 && sendingProgress == null && installed && !needsPermission,
                    onClick = { sendSelectedToAnki(createMissing = false) },
                ) {
                    Text(if (readyCount == 0) "Enviar a Anki" else "Enviar $readyCount a Anki")
                }
                if (syncAnkiLauncher != null && installed) {
                    AppOutlinedButton(onClick = syncAnkiLauncher, enabled = sendingProgress == null) {
                        Text("Sincronizar AnkiDroid")
                    }
                }
            }
        }
    }
}

@Composable
private fun UsedPreviewRow(
    item: ExternalUsedItem,
    unverified: Boolean,
    checked: Boolean,
    action: ExternalStudyAction?,
    enabled: Boolean,
    onToggle: () -> Unit,
    onInspect: (() -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    val ratingText = usedRatingBadge(item)
    val ratingColor = when {
        !item.correct -> scheme.error
        item.helped -> scheme.secondary
        else -> scheme.primary
    }
    val actionText = when (action) {
        ExternalStudyAction.UPDATE_EXISTING -> "en Estudio"
        ExternalStudyAction.ADD_NEW -> "+ nueva"
        ExternalStudyAction.PENDING_REVIEW -> "→ Por revisar"
        ExternalStudyAction.SKIP -> "se omitirá"
        null -> null
    }
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    item.form,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = if (onInspect != null) Modifier.clickable(onClick = onInspect) else Modifier,
                )
                Text(ratingText, style = MaterialTheme.typography.labelSmall, color = ratingColor)
                actionText?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (action == ExternalStudyAction.PENDING_REVIEW) scheme.error else scheme.onSurfaceVariant,
                    )
                }
                if (unverified) UnverifiedBadge()
            }
            if (item.meaningEs.isNotBlank()) {
                Text(item.meaningEs, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun AskedPreviewRow(
    item: ExternalAskedItem,
    unverified: Boolean,
    checked: Boolean,
    action: ExternalStudyAction?,
    enabled: Boolean,
    onToggle: () -> Unit,
    onInspect: (() -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    val (badgeText, badgeColor) = when (action) {
        ExternalStudyAction.UPDATE_EXISTING -> "✗ repasar pronto" to scheme.error
        ExternalStudyAction.ADD_NEW -> "+ nueva (sin usar)" to scheme.secondary
        ExternalStudyAction.PENDING_REVIEW -> "→ Por revisar" to scheme.error
        ExternalStudyAction.SKIP -> "se omitirá" to scheme.onSurfaceVariant
        null -> "duda" to scheme.onSurfaceVariant
    }
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    item.form,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = if (onInspect != null) Modifier.clickable(onClick = onInspect) else Modifier,
                )
                Text(badgeText, style = MaterialTheme.typography.labelSmall, color = badgeColor)
                if (unverified) UnverifiedBadge()
            }
            if (item.meaningEs.isNotBlank()) {
                Text(item.meaningEs, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SentenceProposalRow(
    proposal: ConversationSentenceProposal,
    container: AppContainer,
    checked: Boolean,
    inAnki: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onInspectWord: (String, String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val card = proposal.card
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, scheme.outlineVariant)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Checkbox(
                checked = checked || inAnki,
                onCheckedChange = { if (!inAnki) onToggle() },
                enabled = enabled && !inAnki,
            )
            Column(Modifier.weight(1f).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                TappableKoreanText(
                    text = card.sentence,
                    onWord = { w -> onInspectWord(w, card.sentence) },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (inAnki) scheme.onSurfaceVariant else scheme.onSurface,
                )
                if (card.translation.isNotBlank()) {
                    Text(card.translation, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                CorrectionIntegrityNote(
                    text = card.sentence,
                    container = container,
                    onInspectWord = onInspectWord,
                )
                if (card.grammar.isNotEmpty()) {
                    card.grammar.forEach { g ->
                        val line = when {
                            g.head.isNotBlank() && g.body.isNotBlank() -> "${g.head}: ${g.body}"
                            else -> g.head.ifBlank { g.body }
                        }
                        Text(line, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        proposal.reason.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (proposal.reason.defaultSelected) scheme.primary else scheme.onSurfaceVariant,
                    )
                    if (proposal.edited) {
                        Text("editada", style = MaterialTheme.typography.labelSmall, color = scheme.secondary)
                    }
                    if (inAnki) {
                        Text("ya en Anki", style = MaterialTheme.typography.labelSmall, color = scheme.secondary)
                    }
                }
            }
            if (!inAnki) {
                AppTextButton(onClick = onEdit, enabled = enabled) { Text("Editar") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordProposalRow(
    proposal: ConversationWordProposal,
    checked: Boolean,
    inAnki: Boolean,
    enabled: Boolean,
    /** Está en Anki, pero con otro significado o es otra palabra que se escribe igual (D-24). */
    case: AnkiCase?,
    caseNote: String?,
    onPut: (apart: Boolean) -> Unit,
    onToggle: () -> Unit,
    onInspectWord: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val card = proposal.card
    // Marcada y fija: Anki ya la tiene como está aquí.
    val done = inAnki && case == null
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, scheme.outlineVariant)
            .toggleable(value = checked, enabled = enabled && !inAnki, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Checkbox(checked = checked || done, onCheckedChange = null, enabled = enabled && !inAnki)
        Column(Modifier.weight(1f).padding(start = 4.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    card.word,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (done) scheme.onSurfaceVariant else scheme.onSurface,
                    modifier = Modifier.clickable(onClick = onInspectWord),
                )
                if (card.pronunciation.isNotBlank()) {
                    Text("[${card.pronunciation}]", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                val meta = listOf(card.pos, card.level).filter { it.isNotBlank() }.joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(meta, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
                Text(
                    proposal.origin.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (proposal.origin) {
                        ConversationWordOrigin.ASKED -> scheme.primary
                        ConversationWordOrigin.FAILED -> scheme.error
                        ConversationWordOrigin.HELPED -> scheme.secondary
                        ConversationWordOrigin.PRACTICED -> scheme.onSurfaceVariant
                    },
                )
                if (done) {
                    Text("ya en Anki", style = MaterialTheme.typography.labelSmall, color = scheme.secondary)
                }
            }
            val meaningLine = listOf(card.meaningEn, card.meaningEs).filter { it.isNotBlank() }.joinToString(" · ")
            if (meaningLine.isNotBlank()) {
                Text(meaningLine, style = MaterialTheme.typography.bodySmall, color = scheme.onSurface)
            }
            if (proposal.meaningByAi && proposal.verified && !done) {
                Text(
                    WorkbookCards.aiMeaningNote(card),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.error,
                )
            }
            if (card.usage.isNotBlank()) {
                Text(card.usage, style = MaterialTheme.typography.bodySmall, color = scheme.secondary)
            }
            if (card.sentence.isNotBlank()) {
                Text(
                    highlightSurface(card.sentence, card.surface, scheme.primary),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                if (card.translation.isNotBlank()) {
                    Text(card.translation, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
            }
            if (!proposal.verified) {
                Text(
                    "No aparece en 한국어기초사전 ni en el estándar; revísala antes de mandarla a Anki.",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.error,
                )
            }
            AnkiCaseActions(case, card, caseNote, enabled, onPut)
        }
    }
}

private fun usedRatingBadge(u: ExternalUsedItem): String = when {
    !u.correct -> "✗ fallo"
    u.helped -> "~ con ayuda"
    else -> "✓ bien"
}

private fun highlightSurface(sentence: String, surface: String, accent: Color): AnnotatedString {
    val clean = surface.trim()
    val idx = if (clean.isEmpty()) -1 else sentence.indexOf(clean)
    if (idx < 0) return AnnotatedString(sentence)
    return buildAnnotatedString {
        append(sentence.substring(0, idx))
        withStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold)) {
            append(sentence.substring(idx, idx + clean.length))
        }
        append(sentence.substring(idx + clean.length))
    }
}

@Composable
private fun SquareCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
