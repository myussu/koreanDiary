package com.jorge.koreandiary.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.ai.CorrectionRequest
import com.jorge.koreandiary.ai.ExplainParser
import com.jorge.koreandiary.ai.ItemExplanation
import com.jorge.koreandiary.ai.ProviderException
import com.jorge.koreandiary.anki.AnkiCardInfo
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiImportWord
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.ExplanationStore
import com.jorge.koreandiary.data.ItemRef
import com.jorge.koreandiary.data.MissingSpanish
import com.jorge.koreandiary.data.ItemSource
import com.jorge.koreandiary.data.ItemUsage
import com.jorge.koreandiary.data.LevelReport
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.MemoryState
import com.jorge.koreandiary.data.db.PendingWord
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.StdWord
import com.jorge.koreandiary.dictionary.BothMeanings
import com.jorge.koreandiary.dictionary.LexicalIntegrity
import com.jorge.koreandiary.dictionary.SentenceBreakdown
import com.jorge.koreandiary.dictionary.VerbUsage
import com.jorge.koreandiary.dictionary.WordPrefix
import com.jorge.koreandiary.progress.LevelCoverage
import com.jorge.koreandiary.progress.LevelEstimate
import com.jorge.koreandiary.progress.VocabTest
import com.jorge.koreandiary.pronunciation.SoundAlike
import com.jorge.koreandiary.srs.Fsrs
import com.jorge.koreandiary.voice.KoreanSpeech
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Las pestañas de Estudio. */
enum class StudyTab(val label: String) {
    SUMMARY("Resumen"),
    WORDS("Vocabulario"),
    GRAMMAR("Gramática"),
    PENDING("Por revisar"),
    TO_ADD("Para agregar"),
}

private enum class DiaryFilter(val label: String) {
    ALL("Diario: todas"),
    UNUSED("Sin usar"),
    LAPSES("Con fallos"),
    SOLID("Firmes"),
}

private enum class WordSort(val label: String) {
    ALPHA("Orden: A–Z"),
    RECENT("Orden: recientes"),
    URGENCY("Orden: urgencia"),
    LAPSES("Orden: fallos"),
    LEVEL("Orden: nivel"),
}

private enum class GrammarSort(val label: String) {
    GROUPED("Por nivel y unidad"),
    RECENT("Orden: recientes"),
    URGENCY("Orden: urgencia"),
    LAPSES("Orden: fallos"),
    ALPHA("Orden: A–Z"),
}

private const val SOLID_STABILITY_DAYS = 21.0

/**
 * Estudio: tu lista, estado de Anki (`Coreano` sin Evita) y progreso en un solo lugar.
 * - En pantallas anchas (PC ≥ 860 dp): 2 columnas en Resumen y vista maestro-detalle en Vocabulario y Gramática.
 * - En celular: 1 columna con detalle desplegable al tocar cada fila.
 * - Repaso rápido queda congelado/discreto al final de Resumen (Anki + Maru cubren ese hábito).
 */
@Composable
fun StudyScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onImport: () -> Unit,
    onSettings: () -> Unit = {},
    onQuickReview: () -> Unit = {},
    onAddSentences: () -> Unit = {},
    initialTab: StudyTab = StudyTab.SUMMARY,
) {
    val words by container.study.words.collectAsStateWithLifecycle(emptyList())
    val grammar by container.study.grammar.collectAsStateWithLifecycle(emptyList())
    val pending by container.study.pendingWords.collectAsStateWithLifecycle(emptyList())
    val states by container.study.memoryStates.collectAsStateWithLifecycle(emptyList())
    val settings by container.settings.state.collectAsStateWithLifecycle()
    val ankiSnapshot by container.anki.status.collectAsStateWithLifecycle()
    val stateMap = remember(states) { states.associateBy { it.itemType to it.itemId } }
    val wordForms = remember(words) { words.map { it.baseForm }.toSet() }

    var tab by rememberSaveable { mutableStateOf(initialTab) }
    var query by rememberSaveable { mutableStateOf("") }
    var openCode by rememberSaveable { mutableStateOf<String?>(null) }
    val open = openCode?.let { ItemRef.parse(it) }

    // Filtros y orden de Vocabulario
    var ankiFilter by rememberSaveable { mutableStateOf(WordAnkiFilter.ALL) }
    var wordDiaryFilter by rememberSaveable { mutableStateOf(DiaryFilter.ALL) }
    var wordTypeFilter by rememberSaveable { mutableStateOf("") }
    var onlyUnverified by rememberSaveable { mutableStateOf(false) }
    var onlyUnverifiedGrammar by rememberSaveable { mutableStateOf(false) }
    var wordSort by rememberSaveable { mutableStateOf(WordSort.ALPHA) }

    // Filtros y orden de Gramática
    var grammarLevelFilter by rememberSaveable { mutableStateOf("") }
    var grammarDiaryFilter by rememberSaveable { mutableStateOf(DiaryFilter.ALL) }
    var grammarSort by rememberSaveable { mutableStateOf(GrammarSort.GROUPED) }

    // Diálogos de creación / edición
    var showAddChooser by rememberSaveable { mutableStateOf(false) }
    var editingWord by remember { mutableStateOf<Word?>(null) }
    var creatingWord by rememberSaveable { mutableStateOf(false) }
    var editingGrammar by remember { mutableStateOf<GrammarPoint?>(null) }
    var creatingGrammar by rememberSaveable { mutableStateOf(false) }

    // Estado de lectura/importación manual con Anki
    var ankiBusy by remember { mutableStateOf(false) }
    var ankiNote by remember { mutableStateOf<String?>(null) }
    /** Lo abierto en Anki no parece tu colección: el panel ofrece usarlo igual. */
    var ankiOther by remember { mutableStateOf(false) }
    var rawNewFromAnki by remember { mutableStateOf<List<AnkiImportWord>>(emptyList()) }
    val pendingAnkiImport = remember(rawNewFromAnki, wordForms) {
        rawNewFromAnki.filter { it.baseForm !in wordForms }
    }
    /** Lo que dice cada tarjeta: de ahí se sabe qué palabras tuyas se quedaron solo con el inglés. */
    var ankiWords by remember { mutableStateOf<List<AnkiImportWord>>(emptyList()) }
    val foundSpanish by produceState(emptyList<MissingSpanish>(), ankiWords, words) {
        value = container.study.missingSpanish(ankiWords, words)
    }
    val missingSpanish = remember(foundSpanish, words) {
        val now = words.associate { it.id to it.meaning?.trim() }
        foundSpanish.filter { now[it.id] == it.now }
    }
    var addingSpanish by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val now = remember { System.currentTimeMillis() }
    val voice = rememberKoreanVoice()

    fun runAnkiRefresh(silent: Boolean, acceptOther: Boolean = false) {
        if (ankiBusy) return
        ankiBusy = true
        if (!silent) ankiNote = null
        scope.launch {
            try {
                val res = container.anki.refresh(wordForms, acceptOther)
                ankiOther = res.otherCollection
                if (res.available) {
                    rawNewFromAnki = res.newWords
                    ankiWords = res.words
                    if (!silent) {
                        val total = res.snapshot?.cards?.size ?: 0
                        ankiNote = when {
                            res.newWords.isNotEmpty() ->
                                "Estado actualizado ($total en Coreano). Hay ${res.newWords.size} nuevas listas para traer."
                            else -> "Estado de Anki actualizado ($total palabras en Coreano: mazos propios y maduras de Evita)."
                        }
                    }
                } else if (!silent || res.otherCollection) {
                    ankiNote = res.note
                }
            } finally {
                ankiBusy = false
            }
        }
    }

    val requestAnkiPermission = rememberAnkiPermissionRequester { granted ->
        if (granted) runAnkiRefresh(silent = false)
        else ankiNote = "Sin permiso de AnkiDroid no se pueden leer ni mandar tarjetas desde el celular."
    }

    // Al abrir Estudio consulta Anki en silencio para refrescar etapas y contar nuevas disponibles.
    LaunchedEffect(container) { runAnkiRefresh(silent = true) }

    val report by produceState<LevelReport?>(null, words, grammar, states, settings.standardLevel) {
        value = container.study.levelReport(maxLevel = settings.standardLevel + 1)
    }
    val unverifiedWordIds by produceState(emptySet<Long>(), words) {
        value = container.study.unverifiedWordIds(words)
    }
    val unverifiedGrammar by produceState(emptySet<String>(), grammar) {
        value = container.study.unverifiedGrammar(grammar.map { it.pattern })
    }
    val vocabTest = remember(settings.vocabTest) { VocabTest.decode(settings.vocabTest) }
    var testing by rememberSaveable { mutableStateOf(false) }

    val ankiCards = ankiSnapshot?.cards.orEmpty()
    val hasAnkiSnapshot = ankiSnapshot != null
    val q = query.trim().lowercase()

    val shownWords = remember(words, q, ankiFilter, wordDiaryFilter, wordTypeFilter, onlyUnverified, unverifiedWordIds, wordSort, ankiCards, stateMap, now) {
        words.filter { w ->
            val matchesQ = q.isEmpty() || w.baseForm.contains(q) || w.meaning?.lowercase()?.contains(q) == true
            val info = ankiCards[w.baseForm]
            val mem = stateMap[ItemType.WORD to w.id]
            val matchesAnki = when (ankiFilter) {
                WordAnkiFilter.ALL -> true
                WordAnkiFilter.NOT_IN_ANKI -> info == null
                WordAnkiFilter.IN_ANKI -> info != null
                WordAnkiFilter.MATURE_UNUSED -> info?.stage == AnkiStage.MATURE && mem == null
                WordAnkiFilter.NEW -> info?.stage == AnkiStage.NEW
                WordAnkiFilter.LEARNING -> info?.stage == AnkiStage.LEARNING
                WordAnkiFilter.MATURE -> info?.stage == AnkiStage.MATURE
            }
            val matchesDiary = matchesDiaryFilter(mem, wordDiaryFilter)
            val matchesType = wordTypeFilter.isEmpty() || w.type == wordTypeFilter
            val matchesVerified = !onlyUnverified || w.id in unverifiedWordIds
            matchesQ && matchesAnki && matchesDiary && matchesType && matchesVerified
        }.let { list ->
            when (wordSort) {
                WordSort.ALPHA -> list.sortedBy { it.baseForm }
                WordSort.RECENT -> list.sortedWith(compareByDescending<Word> { stateMap[ItemType.WORD to it.id]?.lastReviewAt ?: 0L }.thenBy { it.baseForm })
                WordSort.URGENCY -> list.sortedWith(compareBy<Word> { urgencyScore(stateMap[ItemType.WORD to it.id], now) }.thenBy { it.baseForm })
                WordSort.LAPSES -> list.sortedWith(compareByDescending<Word> { stateMap[ItemType.WORD to it.id]?.lapses ?: 0 }.thenBy { it.baseForm })
                WordSort.LEVEL -> list.sortedWith(compareBy<Word> { levelSortKey(it.level) }.thenBy { it.baseForm })
            }
        }
    }

    val grammarLevels = remember(grammar) {
        grammar.map { it.level.trim() }.filter { it.isNotEmpty() }.distinct().sortedWith(compareBy(::levelSortKey).thenBy { it })
    }
    val shownGrammar = remember(grammar, q, grammarLevelFilter, grammarDiaryFilter, onlyUnverifiedGrammar, unverifiedGrammar, grammarSort, stateMap, now) {
        grammar.filter { g ->
            val matchesQ = q.isEmpty() ||
                g.pattern.lowercase().contains(q) ||
                g.variants.lowercase().contains(q) ||
                g.meaning?.lowercase()?.contains(q) == true
            val matchesLevel = grammarLevelFilter.isEmpty() || g.level.trim() == grammarLevelFilter
            val matchesDiary = matchesDiaryFilter(stateMap[ItemType.GRAMMAR to g.id], grammarDiaryFilter)
            val matchesVerified = !onlyUnverifiedGrammar || g.pattern in unverifiedGrammar
            matchesQ && matchesLevel && matchesDiary && matchesVerified
        }.let { list ->
            when (grammarSort) {
                GrammarSort.GROUPED -> list.sortedWith(
                    compareBy<GrammarPoint> { levelSortKey(it.level) }
                        .thenBy { it.level }
                        .thenBy { it.unit ?: Int.MAX_VALUE }
                        .thenBy { it.pattern },
                )
                GrammarSort.RECENT -> list.sortedWith(compareByDescending<GrammarPoint> { stateMap[ItemType.GRAMMAR to it.id]?.lastReviewAt ?: 0L }.thenBy { it.pattern })
                GrammarSort.URGENCY -> list.sortedWith(compareBy<GrammarPoint> { urgencyScore(stateMap[ItemType.GRAMMAR to it.id], now) }.thenBy { it.pattern })
                GrammarSort.LAPSES -> list.sortedWith(compareByDescending<GrammarPoint> { stateMap[ItemType.GRAMMAR to it.id]?.lapses ?: 0 }.thenBy { it.pattern })
                GrammarSort.ALPHA -> list.sortedBy { it.pattern }
            }
        }
    }

    val targetDeck = settings.ankiDeck(words = true)
    val defaultDeck = settings.copy(ankiWordDeck = "").ankiDeck(words = true)

    fun saveTargetDeck(raw: String) {
        container.settings.update { s ->
            s.copy(ankiWordDeck = AnkiDecks.chosenDeck(raw, s.copy(ankiWordDeck = "").ankiDeck(words = true)))
        }
    }

    fun importNewFromAnki() {
        if (ankiBusy || pendingAnkiImport.isEmpty()) return
        ankiBusy = true
        val batch = pendingAnkiImport
        scope.launch {
            try {
                // Primero refresca etapas y lista real, luego importa lo nuevo en Room.
                val res = container.anki.refresh(wordForms)
                ankiOther = res.otherCollection
                val toImport = res.toImport(before = batch)
                if (toImport.isEmpty()) {
                    if (res.available) rawNewFromAnki = emptyList()
                    ankiNote = res.note ?: "Esas palabras ya no están en Anki: no traje nada."
                    return@launch
                }
                val added = container.appScope.async { container.study.importFromAnki(toImport) }.await()
                rawNewFromAnki = emptyList()
                ankiNote = if (added == 0) "Esas palabras ya estaban en tu lista de Estudio."
                else "Listo: $added ${if (added == 1) "palabra traída" else "palabras traídas"} de Anki. Ya entran en las sugerencias del diario."
            } finally {
                ankiBusy = false
            }
        }
    }

    if (addingSpanish) {
        MissingSpanishDialog(
            words = missingSpanish,
            onAdd = { chosen ->
                addingSpanish = false
                scope.launch {
                    val done = container.appScope.async { container.study.addSpanish(chosen) }.await()
                    ankiNote = "Listo: $done ${if (done == 1) "palabra tiene" else "palabras tienen"} ahora los dos idiomas. Lo que no te guste se cambia con «Editar»."
                }
            },
            onDismiss = { addingSpanish = false },
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 860.dp
        val maxContentWidth = if (wide) 1240.dp else maxWidth
        Column(Modifier.widthIn(max = maxContentWidth).fillMaxSize().padding(horizontal = if (wide) 24.dp else 16.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AppTextButton(onClick = onBack) { Text("‹ Diario") }
                Text("Estudio", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                AppOutlinedButton(
                    onClick = {
                        when (tab) {
                            StudyTab.WORDS -> creatingWord = true
                            StudyTab.GRAMMAR -> creatingGrammar = true
                            else -> showAddChooser = true
                        }
                    },
                    modifier = Modifier.testTag("estudio_agregar"),
                ) { Text("+ Agregar") }
                AppButton(onClick = onImport) { Text("Importar") }
            }

            ScrollRow(Modifier.padding(vertical = 8.dp)) {
                StudyTab.entries.forEach { t ->
                    val label = when (t) {
                        StudyTab.WORDS -> "${t.label} (${words.size})"
                        StudyTab.GRAMMAR -> "${t.label} (${grammar.size})"
                        StudyTab.PENDING -> "${t.label} (${pending.size})"
                        else -> t.label
                    }
                    AppToggle(label, tab == t) { tab = t; openCode = null }
                }
            }

            when (tab) {
                StudyTab.SUMMARY -> SummaryTab(
                    wide = wide,
                    container = container,
                    words = words,
                    grammarCount = grammar.size,
                    stateMap = stateMap,
                    ankiSnapshot = ankiSnapshot,
                    pendingAnkiImport = pendingAnkiImport,
                    missingSpanish = missingSpanish.size,
                    targetDeck = targetDeck,
                    defaultDeck = defaultDeck,
                    ankiNeedsPermission = container.anki.needsPermission(),
                    ankiBusy = ankiBusy,
                    ankiNote = ankiNote,
                    ankiOther = ankiOther,
                    report = report,
                    vocabTest = vocabTest,
                    levelSetting = settings.level,
                    standardLevel = settings.standardLevel,
                    onRequestAnkiPermission = requestAnkiPermission,
                    onRefreshAnki = { runAnkiRefresh(silent = false) },
                    onAcceptOtherAnki = { runAnkiRefresh(silent = false, acceptOther = true) },
                    onImportAnki = ::importNewFromAnki,
                    onAddSpanish = { addingSpanish = true },
                    onSaveDeck = ::saveTargetDeck,
                    onOpenWordFilter = { filter ->
                        ankiFilter = filter
                        wordDiaryFilter = DiaryFilter.ALL
                        wordTypeFilter = ""
                        onlyUnverified = false
                        query = ""
                        openCode = null
                        tab = StudyTab.WORDS
                    },
                    onOpenHardestItem = { ref ->
                        query = ""
                        if (ref.type == ItemType.WORD) {
                            ankiFilter = WordAnkiFilter.ALL
                            wordDiaryFilter = DiaryFilter.ALL
                            wordTypeFilter = ""
                            onlyUnverified = false
                            tab = StudyTab.WORDS
                        } else {
                            grammarLevelFilter = ""
                            grammarDiaryFilter = DiaryFilter.ALL
                            onlyUnverifiedGrammar = false
                            tab = StudyTab.GRAMMAR
                        }
                        openCode = ref.code
                    },
                    onTest = { testing = true },
                    onSettings = onSettings,
                    onQuickReview = onQuickReview,
                    hasItems = words.isNotEmpty() || grammar.isNotEmpty(),
                )

                StudyTab.WORDS -> WordsTab(
                    wide = wide,
                    container = container,
                    allCount = words.size,
                    shownWords = shownWords,
                    query = query,
                    onQueryChange = { query = it },
                    ankiFilter = ankiFilter,
                    onAnkiFilter = { ankiFilter = it },
                    diaryFilter = wordDiaryFilter,
                    onDiaryFilter = { wordDiaryFilter = it },
                    typeFilter = wordTypeFilter,
                    onTypeFilter = { wordTypeFilter = it },
                    onlyUnverified = onlyUnverified,
                    onOnlyUnverified = { onlyUnverified = it },
                    unverifiedWordIds = unverifiedWordIds,
                    sort = wordSort,
                    onSort = { wordSort = it },
                    hasAnkiSnapshot = hasAnkiSnapshot,
                    ankiCards = ankiCards,
                    stateMap = stateMap,
                    now = now,
                    open = open,
                    onSelect = { code -> openCode = code },
                    targetDeck = targetDeck,
                    voice = voice,
                    onEdit = { editingWord = it },
                    onClearFilters = {
                        query = ""
                        ankiFilter = WordAnkiFilter.ALL
                        wordDiaryFilter = DiaryFilter.ALL
                        wordTypeFilter = ""
                        onlyUnverified = false
                    },
                )

                StudyTab.GRAMMAR -> GrammarTab(
                    wide = wide,
                    container = container,
                    allCount = grammar.size,
                    shownGrammar = shownGrammar,
                    levels = grammarLevels,
                    query = query,
                    onQueryChange = { query = it },
                    levelFilter = grammarLevelFilter,
                    onLevelFilter = { grammarLevelFilter = it },
                    diaryFilter = grammarDiaryFilter,
                    onDiaryFilter = { grammarDiaryFilter = it },
                    onlyUnverified = onlyUnverifiedGrammar,
                    onOnlyUnverified = { onlyUnverifiedGrammar = it },
                    unverified = unverifiedGrammar,
                    sort = grammarSort,
                    onSort = { grammarSort = it },
                    stateMap = stateMap,
                    now = now,
                    open = open,
                    onSelect = { code -> openCode = code },
                    voice = voice,
                    onEdit = { editingGrammar = it },
                    onClearFilters = {
                        query = ""
                        grammarLevelFilter = ""
                        grammarDiaryFilter = DiaryFilter.ALL
                        onlyUnverifiedGrammar = false
                    },
                )

                StudyTab.PENDING -> PendingTab(container, pending)
                StudyTab.TO_ADD -> ToAddTab(container, report, vocabTest, onTest = { testing = true })
            }
        }
    }

    if (showAddChooser) {
        AlertDialog(
            onDismissRequest = { showAddChooser = false },
            title = { Text("¿Qué quieres agregar?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Una palabra o una gramática van a tu lista. Una oración va a Anki: escríbela o sácala de una foto o de un audio.")
                    AppButton(onClick = { showAddChooser = false; creatingWord = true }, modifier = Modifier.fillMaxWidth()) { Text("Palabra") }
                    AppOutlinedButton(onClick = { showAddChooser = false; creatingGrammar = true }, modifier = Modifier.fillMaxWidth()) { Text("Gramática") }
                    AppOutlinedButton(
                        onClick = { showAddChooser = false; onAddSentences() },
                        modifier = Modifier.fillMaxWidth().testTag("estudio_agregar_oracion"),
                    ) { Text("Oración para Anki") }
                }
            },
            confirmButton = { AppTextButton(onClick = { showAddChooser = false }) { Text("Cancelar") } },
        )
    }

    if (creatingWord || editingWord != null) {
        AddOrEditWordDialog(
            container = container,
            initial = editingWord,
            onDismiss = { creatingWord = false; editingWord = null },
            onSaved = { saved ->
                creatingWord = false
                editingWord = null
                tab = StudyTab.WORDS
                openCode = ItemRef(ItemType.WORD, saved.id).code
            },
        )
    }

    if (creatingGrammar || editingGrammar != null) {
        AddOrEditGrammarDialog(
            container = container,
            initial = editingGrammar,
            defaultLevel = settings.level,
            onDismiss = { creatingGrammar = false; editingGrammar = null },
            onSaved = { saved ->
                creatingGrammar = false
                editingGrammar = null
                tab = StudyTab.GRAMMAR
                openCode = ItemRef(ItemType.GRAMMAR, saved.id).code
            },
        )
    }

    if (testing) {
        VocabTestDialog(
            container,
            onDone = { result ->
                testing = false
                if (result != null) container.settings.update { it.copy(vocabTest = result.encode()) }
            },
        )
    }
}

// ---------------------------------------------------------------- Resumen

@Composable
private fun SummaryTab(
    wide: Boolean,
    container: AppContainer,
    words: List<Word>,
    grammarCount: Int,
    stateMap: Map<Pair<String, Long>, MemoryState>,
    ankiSnapshot: com.jorge.koreandiary.anki.AnkiSnapshot?,
    pendingAnkiImport: List<AnkiImportWord>,
    missingSpanish: Int,
    targetDeck: String,
    defaultDeck: String,
    ankiNeedsPermission: Boolean,
    ankiBusy: Boolean,
    ankiNote: String?,
    ankiOther: Boolean,
    report: LevelReport?,
    vocabTest: VocabTest?,
    levelSetting: String,
    standardLevel: Int,
    onRequestAnkiPermission: () -> Unit,
    onRefreshAnki: () -> Unit,
    onAcceptOtherAnki: () -> Unit,
    onImportAnki: () -> Unit,
    onAddSpanish: () -> Unit,
    onSaveDeck: (String) -> Unit,
    onOpenWordFilter: (WordAnkiFilter) -> Unit,
    onOpenHardestItem: (ItemRef) -> Unit,
    onTest: () -> Unit,
    onSettings: () -> Unit,
    onQuickReview: () -> Unit,
    hasItems: Boolean,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (wide) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    StudyAnkiCard(
                        words = words,
                        stateMap = stateMap,
                        snapshot = ankiSnapshot,
                        pendingImport = pendingAnkiImport,
                        missingSpanish = missingSpanish,
                        targetDeck = targetDeck,
                        defaultDeck = defaultDeck,
                        sourceLabel = container.anki.sourceLabel,
                        needsPermission = ankiNeedsPermission,
                        busy = ankiBusy,
                        note = ankiNote,
                        otherCollection = ankiOther,
                        onRequestPermission = onRequestAnkiPermission,
                        onRefresh = onRefreshAnki,
                        onAcceptOther = onAcceptOtherAnki,
                        onImportNew = onImportAnki,
                        onAddSpanish = onAddSpanish,
                        onSaveDeck = onSaveDeck,
                        onOpenFilter = onOpenWordFilter,
                    )
                    LevelCard(report, vocabTest, levelSetting, standardLevel, onTest = onTest, onSettings = onSettings)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    ProgressSummary(
                        container = container,
                        totalWords = words.size,
                        totalGrammar = grammarCount,
                        onOpenItem = onOpenHardestItem,
                    )
                }
            }
        } else {
            StudyAnkiCard(
                words = words,
                stateMap = stateMap,
                snapshot = ankiSnapshot,
                pendingImport = pendingAnkiImport,
                missingSpanish = missingSpanish,
                targetDeck = targetDeck,
                defaultDeck = defaultDeck,
                sourceLabel = container.anki.sourceLabel,
                needsPermission = ankiNeedsPermission,
                busy = ankiBusy,
                note = ankiNote,
                otherCollection = ankiOther,
                onRequestPermission = onRequestAnkiPermission,
                onRefresh = onRefreshAnki,
                onAcceptOther = onAcceptOtherAnki,
                onImportNew = onImportAnki,
                onAddSpanish = onAddSpanish,
                onSaveDeck = onSaveDeck,
                onOpenFilter = onOpenWordFilter,
            )
            LevelCard(report, vocabTest, levelSetting, standardLevel, onTest = onTest, onSettings = onSettings)
            ProgressSummary(
                container = container,
                totalWords = words.size,
                totalGrammar = grammarCount,
                onOpenItem = onOpenHardestItem,
            )
        }
        // Repaso rápido congelado: queda discreto al pie de Resumen por si algún día se quiere usar.
        HorizontalDivider()
        Row(
            Modifier.fillMaxWidth().padding(bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Práctica rápida en la app (en pausa mientras usas Anki)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            AppTextButton(onClick = onQuickReview, enabled = hasItems) { Text("Repaso rápido") }
        }
    }
}

// ---------------------------------------------------------------- Vocabulario

@Composable
private fun ColumnScope.WordsTab(
    wide: Boolean,
    container: AppContainer,
    allCount: Int,
    shownWords: List<Word>,
    query: String,
    onQueryChange: (String) -> Unit,
    ankiFilter: WordAnkiFilter,
    onAnkiFilter: (WordAnkiFilter) -> Unit,
    diaryFilter: DiaryFilter,
    onDiaryFilter: (DiaryFilter) -> Unit,
    typeFilter: String,
    onTypeFilter: (String) -> Unit,
    onlyUnverified: Boolean,
    onOnlyUnverified: (Boolean) -> Unit,
    unverifiedWordIds: Set<Long>,
    sort: WordSort,
    onSort: (WordSort) -> Unit,
    hasAnkiSnapshot: Boolean,
    ankiCards: Map<String, AnkiCardInfo>,
    stateMap: Map<Pair<String, Long>, MemoryState>,
    now: Long,
    open: ItemRef?,
    onSelect: (String?) -> Unit,
    targetDeck: String,
    voice: KoreanSpeech,
    onEdit: (Word) -> Unit,
    onClearFilters: () -> Unit,
) {
    val filtered = query.isNotBlank() || ankiFilter != WordAnkiFilter.ALL || diaryFilter != DiaryFilter.ALL || typeFilter.isNotEmpty() || onlyUnverified
    val selectedWord = remember(open, shownWords) {
        if (open?.type == ItemType.WORD) shownWords.firstOrNull { it.id == open.id } else null
    }

    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = { Text("Buscar palabra o significado") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
    )

    ScrollRow(Modifier.padding(bottom = 4.dp)) {
        // Auditoría rápida: palabras en tu lista que no aparecen en el diccionario ni en el estándar.
        if (unverifiedWordIds.isNotEmpty() || onlyUnverified) {
            AppToggle(
                "Sin diccionario (${unverifiedWordIds.size})",
                onlyUnverified,
            ) { onOnlyUnverified(!onlyUnverified) }
        }
        // Filtro Anki
        WordAnkiFilter.entries.forEach { f ->
            if (!hasAnkiSnapshot && f != WordAnkiFilter.ALL) return@forEach
            AppToggle(f.label, ankiFilter == f) { onAnkiFilter(if (ankiFilter == f) WordAnkiFilter.ALL else f) }
        }
        // Filtro Diario
        DiaryFilter.entries.filter { it != DiaryFilter.ALL }.forEach { f ->
            AppToggle(f.label, diaryFilter == f) { onDiaryFilter(if (diaryFilter == f) DiaryFilter.ALL else f) }
        }
        // Tipo
        listOf("sustantivo" to "Sustantivo", "verbo" to "Verbo", "adjetivo" to "Adjetivo", "adverbio" to "Adverbio").forEach { (id, label) ->
            AppToggle(label, typeFilter == id) { onTypeFilter(if (typeFilter == id) "" else id) }
        }
        // Orden (ciclo en un chip compacto)
        AppOutlinedButton(onClick = {
            val all = WordSort.entries
            onSort(all[(all.indexOf(sort) + 1) % all.size])
        }) { Text(sort.label) }
    }

    if (filtered) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Mostrando ${shownWords.size} de $allCount",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            AppTextButton(onClick = onClearFilters) { Text("Limpiar filtros") }
        }
    }

    val listContent: @Composable (Modifier) -> Unit = { mod ->
        LazyColumn(mod, contentPadding = PaddingValues(bottom = 24.dp)) {
            if (shownWords.isEmpty()) {
                item {
                    EmptyNote(
                        if (allCount == 0) "Todavía no tienes vocabulario. Usa «+ Agregar», «Importar» o «Traer de Anki»."
                        else "Ninguna palabra coincide con estos filtros.",
                    )
                }
            }
            items(shownWords, key = { "w${it.id}" }) { w ->
                val ref = ItemRef(ItemType.WORD, w.id)
                val isOpen = open == ref
                val info = ankiCards[w.baseForm]
                val mem = stateMap[ItemType.WORD to w.id]
                val verified = w.id !in unverifiedWordIds
                ItemRow(
                    title = w.baseForm,
                    subtitle = listOfNotNull(
                        w.type,
                        w.level.takeUnless { it == "desconocido" },
                        w.meaning,
                        w.irregular?.let { "irregular $it" },
                        sourceLabel(w.source),
                    ).joinToString(" · "),
                    memory = mem,
                    now = now,
                    selected = wide && isOpen,
                    expanded = !wide && isOpen,
                    badge = {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (!verified) UnverifiedBadge()
                            AnkiBadge(info, hasAnkiSnapshot)
                        }
                    },
                    onClick = { onSelect(if (isOpen && !wide) null else ref.code) },
                ) {
                    WordDetailPane(
                        container = container,
                        word = w,
                        verified = verified,
                        memory = mem,
                        ankiInfo = info,
                        hasAnkiSnapshot = hasAnkiSnapshot,
                        now = now,
                        targetDeck = targetDeck,
                        voice = voice,
                        onEdit = { onEdit(w) },
                        onRemoved = { onSelect(null) },
                    )
                }
            }
        }
    }

    if (wide) {
        Row(Modifier.weight(1f).fillMaxWidth()) {
            listContent(Modifier.weight(0.45f).fillMaxHeight())
            VerticalDivider(Modifier.padding(horizontal = 12.dp))
            Box(Modifier.weight(0.55f).fillMaxHeight()) {
                if (selectedWord == null) {
                    EmptyNote("Elige una palabra de la lista para ver su memoria, estado en Anki, diccionario y tus oraciones.")
                } else {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                        WordDetailPane(
                            container = container,
                            word = selectedWord,
                            verified = selectedWord.id !in unverifiedWordIds,
                            memory = stateMap[ItemType.WORD to selectedWord.id],
                            ankiInfo = ankiCards[selectedWord.baseForm],
                            hasAnkiSnapshot = hasAnkiSnapshot,
                            now = now,
                            targetDeck = targetDeck,
                            voice = voice,
                            onEdit = { onEdit(selectedWord) },
                            onRemoved = { onSelect(null) },
                            showHeader = true,
                        )
                    }
                }
            }
        }
    } else {
        listContent(Modifier.weight(1f).fillMaxWidth())
    }
}

// ---------------------------------------------------------------- Gramática

@Composable
private fun ColumnScope.GrammarTab(
    wide: Boolean,
    container: AppContainer,
    allCount: Int,
    shownGrammar: List<GrammarPoint>,
    levels: List<String>,
    query: String,
    onQueryChange: (String) -> Unit,
    levelFilter: String,
    onLevelFilter: (String) -> Unit,
    diaryFilter: DiaryFilter,
    onDiaryFilter: (DiaryFilter) -> Unit,
    onlyUnverified: Boolean,
    onOnlyUnverified: (Boolean) -> Unit,
    unverified: Set<String>,
    sort: GrammarSort,
    onSort: (GrammarSort) -> Unit,
    stateMap: Map<Pair<String, Long>, MemoryState>,
    now: Long,
    open: ItemRef?,
    onSelect: (String?) -> Unit,
    voice: KoreanSpeech,
    onEdit: (GrammarPoint) -> Unit,
    onClearFilters: () -> Unit,
) {
    val filtered = query.isNotBlank() || levelFilter.isNotEmpty() || diaryFilter != DiaryFilter.ALL || onlyUnverified
    val selectedGrammar = remember(open, shownGrammar) {
        if (open?.type == ItemType.GRAMMAR) shownGrammar.firstOrNull { it.id == open.id } else null
    }

    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = { Text("Buscar gramática o significado") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
    )

    ScrollRow(Modifier.padding(bottom = 4.dp)) {
        // Como en Vocabulario: solo si hay alguna.
        if (unverified.isNotEmpty() || onlyUnverified) {
            AppToggle("Sin diccionario (${unverified.size})", onlyUnverified) { onOnlyUnverified(!onlyUnverified) }
        }
        levels.forEach { lv ->
            AppToggle(lv, levelFilter == lv) { onLevelFilter(if (levelFilter == lv) "" else lv) }
        }
        DiaryFilter.entries.filter { it != DiaryFilter.ALL }.forEach { f ->
            AppToggle(f.label, diaryFilter == f) { onDiaryFilter(if (diaryFilter == f) DiaryFilter.ALL else f) }
        }
        AppOutlinedButton(onClick = {
            val all = GrammarSort.entries
            onSort(all[(all.indexOf(sort) + 1) % all.size])
        }) { Text(sort.label) }
    }

    if (filtered) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Mostrando ${shownGrammar.size} de $allCount",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            AppTextButton(onClick = onClearFilters) { Text("Limpiar filtros") }
        }
    }

    val grouped = remember(shownGrammar, sort) {
        if (sort != GrammarSort.GROUPED) null
        else shownGrammar.groupBy { g ->
            g.level.trim().ifEmpty { "Sin nivel" } + (g.unit?.let { " · Unidad $it" } ?: "")
        }.toList()
    }

    val listContent: @Composable (Modifier) -> Unit = { mod ->
        LazyColumn(mod, contentPadding = PaddingValues(bottom = 24.dp)) {
            if (shownGrammar.isEmpty()) {
                item {
                    EmptyNote(
                        if (allCount == 0) "Todavía no tienes gramática. Usa «+ Agregar», «Importar» o «Para agregar»."
                        else "Ningún punto de gramática coincide con estos filtros.",
                    )
                }
            }
            if (grouped != null) {
                grouped.forEach { (header, itemsInGroup) ->
                    item(key = "gh-$header") {
                        Text(
                            header.uppercase(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        )
                    }
                    items(itemsInGroup, key = { "g${it.id}" }) { g ->
                        GrammarListItem(g, g.pattern !in unverified, stateMap, now, open, wide, onSelect, container, voice, onEdit)
                    }
                }
            } else {
                items(shownGrammar, key = { "g${it.id}" }) { g ->
                    GrammarListItem(g, g.pattern !in unverified, stateMap, now, open, wide, onSelect, container, voice, onEdit)
                }
            }
        }
    }

    if (wide) {
        Row(Modifier.weight(1f).fillMaxWidth()) {
            listContent(Modifier.weight(0.45f).fillMaxHeight())
            VerticalDivider(Modifier.padding(horizontal = 12.dp))
            Box(Modifier.weight(0.55f).fillMaxHeight()) {
                if (selectedGrammar == null) {
                    EmptyNote("Elige una gramática de la lista para ver variantes, ejemplo, explicación y tus oraciones.")
                } else {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                        GrammarDetailPane(
                            container = container,
                            point = selectedGrammar,
                            verified = selectedGrammar.pattern !in unverified,
                            memory = stateMap[ItemType.GRAMMAR to selectedGrammar.id],
                            now = now,
                            voice = voice,
                            onEdit = { onEdit(selectedGrammar) },
                            onRemoved = { onSelect(null) },
                            showHeader = true,
                        )
                    }
                }
            }
        }
    } else {
        listContent(Modifier.weight(1f).fillMaxWidth())
    }
}

@Composable
private fun GrammarListItem(
    g: GrammarPoint,
    verified: Boolean,
    stateMap: Map<Pair<String, Long>, MemoryState>,
    now: Long,
    open: ItemRef?,
    wide: Boolean,
    onSelect: (String?) -> Unit,
    container: AppContainer,
    voice: KoreanSpeech,
    onEdit: (GrammarPoint) -> Unit,
) {
    val ref = ItemRef(ItemType.GRAMMAR, g.id)
    val isOpen = open == ref
    val mem = stateMap[ItemType.GRAMMAR to g.id]
    ItemRow(
        title = g.pattern,
        subtitle = listOfNotNull(g.level + (g.unit?.let { " · U$it" } ?: ""), g.meaning, sourceLabel(g.source)).joinToString(" · "),
        memory = mem,
        now = now,
        selected = wide && isOpen,
        expanded = !wide && isOpen,
        badge = if (verified) null else ({ UnverifiedBadge() }),
        onClick = { onSelect(if (isOpen && !wide) null else ref.code) },
    ) {
        GrammarDetailPane(
            container = container,
            point = g,
            verified = verified,
            memory = mem,
            now = now,
            voice = voice,
            onEdit = { onEdit(g) },
            onRemoved = { onSelect(null) },
        )
    }
}

// ---------------------------------------------------------------- Detalles enriquecidos

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordDetailPane(
    container: AppContainer,
    word: Word,
    verified: Boolean,
    memory: MemoryState?,
    ankiInfo: AnkiCardInfo?,
    hasAnkiSnapshot: Boolean,
    now: Long,
    targetDeck: String,
    voice: KoreanSpeech,
    onEdit: () -> Unit,
    onRemoved: () -> Unit,
    showHeader: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val ref = ItemRef(ItemType.WORD, word.id)
    val usage by produceState<ItemUsage?>(null, ref, word.baseForm) {
        value = withContext(Dispatchers.Default) {
            container.study.itemUsage(ref, word.baseForm, analyzer = container.kiwi.loadedOrNull())
        }
    }
    val wordUsage by produceState<String?>(null, word.id, word.baseForm, word.type, word.meaning, usage?.sentences?.firstOrNull()) {
        value = withContext(Dispatchers.Default) {
            runCatching {
                val isVerb = word.type == "verbo" ||
                    container.dictionary.entries(word.baseForm).any { !it.grammar && it.pos == "동사" }
                val verb = if (isVerb) {
                    VerbUsage.analyze(
                        dictionary = container.dictionary,
                        form = word.baseForm,
                        sentence = usage?.sentences?.firstOrNull(),
                        meaningEs = BothMeanings.spanish(word.meaning),
                    )
                } else null
                WordPrefix.combinedUsage(container.dictionary, word.baseForm, verb).takeIf { it.isNotBlank() }
            }.getOrNull()
        }
    }
    // El envío sigue aunque salgas de aquí: al volver se ve en qué va o cómo terminó (D-28).
    val sendId = "word:${word.id}"
    val sends by container.ankiSends.all.collectAsStateWithLifecycle()
    val send = sends[sendId]
    val sendingAnki = send?.step != null
    var ankiMessage by remember(word.id) { mutableStateOf<String?>(null) }
    var missingAnkiTypes by remember(word.id) { mutableStateOf<List<String>>(emptyList()) }
    val syncAnki = rememberAnkiSyncLauncher { err -> ankiMessage = err }
    var unverifiedAnkiCheck by remember(word.id) { mutableStateOf<LexicalIntegrity.WordCheck?>(null) }
    var confirmingRemove by remember(word.id) { mutableStateOf(false) }
    var removing by remember(word.id) { mutableStateOf(false) }

    LaunchedEffect(send?.outcome) {
        val done = send?.outcome ?: return@LaunchedEffect
        ankiMessage = done.message?.takeIf { it.isNotEmpty() }
        missingAnkiTypes = done.missingTypes
        container.ankiSends.seen(sendId)
    }

    fun sendNow(createMissing: Boolean = false) {
        ankiMessage = null
        unverifiedAnkiCheck = null
        missingAnkiTypes = emptyList()
        val known = usage
        container.ankiSends.word(sendId, word, targetDeck, createMissing) {
            val resolvedUsage = known ?: withContext(Dispatchers.Default) {
                container.study.itemUsage(ref, word.baseForm, analyzer = container.kiwi.loadedOrNull())
            }
            resolvedUsage.sentences.firstOrNull(WorkbookCards::hasContext)
        }
    }

    if (missingAnkiTypes.isNotEmpty()) {
        MissingAnkiTypesDialog(
            names = missingAnkiTypes,
            onCreate = { sendNow(createMissing = true) },
            onSync = syncAnki,
            onDismiss = { missingAnkiTypes = emptyList() },
        )
    }

    Column(Modifier.padding(top = 6.dp, start = if (showHeader) 0.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showHeader) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(word.baseForm, style = MaterialTheme.typography.headlineSmall)
                SpeakButton(word.baseForm, voice)
                if (!verified) UnverifiedBadge()
                AnkiBadge(ankiInfo, hasAnkiSnapshot)
            }
            val meta = listOfNotNull(
                word.type,
                word.level.takeUnless { it == "desconocido" },
                word.meaning,
                word.irregular?.let { "irregular $it" },
                sourceLabel(word.source),
            ).joinToString(" · ")
            if (meta.isNotBlank()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }

        if (!verified) {
            Text(
                "No aparece en el diccionario 한국어기초사전 ni en el estándar. Verifica que esté bien escrita antes de estudiarla o mandarla a Anki.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.error,
            )
        }

        wordUsage?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.primary)
        }

        MemorySummaryLine(memory, now)

        if (ankiInfo != null) {
            Text(
                "Anki: ${ankiInfo.deck} · ${ankiInfo.stage.label}",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.primary,
            )
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!showHeader) SpeakButton(word.baseForm, voice)
            if (ankiInfo == null) {
                AppOutlinedButton(
                    enabled = !sendingAnki,
                    modifier = Modifier.testTag("palabra_mandar_anki"),
                    onClick = {
                        if (verified) {
                            sendNow()
                        } else {
                            scope.launch {
                                unverifiedAnkiCheck = container.study.checkWord(word.baseForm, container.soundAlike)
                            }
                        }
                    },
                ) { Text(if (sendingAnki) "Mandando…" else "Mandar a Anki") }
            }
            AppTextButton(onClick = onEdit, modifier = Modifier.testTag("palabra_corregir")) { Text("Editar") }
            AppTextButton(onClick = { confirmingRemove = true }, modifier = Modifier.testTag("palabra_quitar")) { Text("Quitar de mi lista") }
        }

        unverifiedAnkiCheck?.let { check ->
            Column(
                Modifier.fillMaxWidth().border(1.dp, scheme.error).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val hint = (check.baseFormSuggestions + check.soundSuggestions.map { it.entry.form }).distinct()
                Text(
                    "«${word.baseForm}» no aparece en el diccionario 한국어기초사전. " +
                        if (hint.isNotEmpty()) "¿Quisiste decir ${hint.joinToString(" o ") { "«$it»" }}? Conviene corregirla con «Editar» antes de mandarla a Anki."
                        else "Verifica que esté bien escrita antes de crear la tarjeta en Anki.",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.error,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AppButton(onClick = { unverifiedAnkiCheck = null; onEdit() }) { Text("Editar") }
                    AppOutlinedButton(enabled = !sendingAnki, onClick = { sendNow() }) { Text("Mandar de todos modos") }
                    AppTextButton(onClick = { unverifiedAnkiCheck = null }) { Text("Cancelar") }
                }
            }
        }

        ankiMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.secondary) }

        if (confirmingRemove) {
            Column(Modifier.border(1.dp, scheme.outlineVariant).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("¿Quitar «${word.baseForm}» de tu lista? Se borra también su historial de repaso.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppButton(
                        enabled = !removing,
                        modifier = Modifier.testTag("palabra_quitar_confirmar"),
                        onClick = {
                            if (removing) return@AppButton
                            removing = true
                            scope.launch {
                                try {
                                    container.appScope.async { container.study.removeWord(word.id) }.await()
                                    onRemoved()
                                } finally {
                                    removing = false
                                }
                            }
                        },
                    ) { Text("Quitar") }
                    AppTextButton(onClick = { confirmingRemove = false }) { Text("Cancelar") }
                }
            }
        }

        ItemExplanationBox(container, label = word.baseForm, isGrammar = false, meaning = word.meaning, voice = voice)
        ItemUsageSection(usage)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GrammarDetailPane(
    container: AppContainer,
    point: GrammarPoint,
    verified: Boolean,
    memory: MemoryState?,
    now: Long,
    voice: KoreanSpeech,
    onEdit: () -> Unit,
    onRemoved: () -> Unit,
    showHeader: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val ref = ItemRef(ItemType.GRAMMAR, point.id)
    val usage by produceState<ItemUsage?>(null, ref, point.pattern) {
        value = withContext(Dispatchers.Default) {
            container.study.itemUsage(ref, point.pattern, analyzer = container.kiwi.loadedOrNull())
        }
    }
    // Si está mal leída, la del diccionario que se escribe casi igual.
    val similar by produceState<String?>(null, point.pattern, verified) {
        value = if (verified) null else container.study.checkGrammar(point.pattern).similar
    }
    var confirmingRemove by remember(point.id) { mutableStateOf(false) }
    var removing by remember(point.id) { mutableStateOf(false) }

    Column(Modifier.padding(top = 6.dp, start = if (showHeader) 0.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showHeader) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(point.pattern, style = MaterialTheme.typography.headlineSmall)
                if (!verified) UnverifiedBadge()
            }
            val meta = listOfNotNull(
                point.level + (point.unit?.let { " · Unidad $it" } ?: ""),
                point.meaning,
                sourceLabel(point.source),
            ).joinToString(" · ")
            if (meta.isNotBlank()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }

        if (!verified) {
            Text(
                "No aparece en el diccionario 한국어기초사전 ni en el estándar. " +
                    (similar?.let { "¿Quisiste decir «$it»? Si es esa, corrígela con «Editar»." }
                        ?: "Verifica que esté bien escrita antes de estudiarla."),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.error,
                modifier = Modifier.testTag("gramatica_sin_diccionario"),
            )
        }

        val extraVariants = point.variants.split(" | ").map { it.trim() }.filter { it.isNotEmpty() && it != point.pattern }
        if (extraVariants.isNotEmpty()) {
            Text("Variantes: ${extraVariants.joinToString(" · ")}", style = MaterialTheme.typography.bodySmall, color = scheme.secondary)
        }
        point.example?.takeIf { it.isNotBlank() }?.let { ex ->
            Text("Ejemplo: $ex", style = MaterialTheme.typography.bodyMedium)
        }

        MemorySummaryLine(memory, now)

        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AppTextButton(onClick = onEdit, modifier = Modifier.testTag("gramatica_editar")) { Text("Editar") }
            AppTextButton(onClick = { confirmingRemove = true }, modifier = Modifier.testTag("gramatica_quitar")) { Text("Quitar de mi lista") }
        }

        if (confirmingRemove) {
            Column(Modifier.border(1.dp, scheme.outlineVariant).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("¿Quitar «${point.pattern}» de tu lista? Se borra también su historial de repaso.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppButton(
                        enabled = !removing,
                        modifier = Modifier.testTag("gramatica_quitar_confirmar"),
                        onClick = {
                            if (removing) return@AppButton
                            removing = true
                            scope.launch {
                                try {
                                    container.appScope.async { container.study.removeGrammar(point.id) }.await()
                                    onRemoved()
                                } finally {
                                    removing = false
                                }
                            }
                        },
                    ) { Text("Quitar") }
                    AppTextButton(onClick = { confirmingRemove = false }) { Text("Cancelar") }
                }
            }
        }

        ItemExplanationBox(container, label = point.pattern, isGrammar = true, meaning = point.meaning, voice = voice)
        ItemUsageSection(usage)
    }
}

/** Explicación bajo demanda (primero diccionario integrado sin IA; opcional «Explicar con IA» usando ExplanationStore). */
@Composable
private fun ItemExplanationBox(
    container: AppContainer,
    label: String,
    isGrammar: Boolean,
    meaning: String?,
    voice: KoreanSpeech,
) {
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var expanded by remember(label, isGrammar) { mutableStateOf(false) }
    var explanation by remember(label, isGrammar) { mutableStateOf<ItemExplanation?>(null) }
    var loading by remember(label, isGrammar) { mutableStateOf(false) }
    var note by remember(label, isGrammar) { mutableStateOf<String?>(null) }
    val searches by container.grammarSearch.all.collectAsStateWithLifecycle()
    val search = if (isGrammar) searches[label.trim()] else null
    LaunchedEffect(search?.explanation) {
        if (search?.explanation != null && expanded) explanation = container.knownExplanation(label, isGrammar, meaning)
    }

    fun loadLocal() {
        loading = true
        note = null
        scope.launch {
            try {
                explanation = container.knownExplanation(label, isGrammar, meaning)
                if (explanation == null) note = "No aparece en el diccionario integrado. Puedes pedir una explicación con IA."
            } finally {
                loading = false
            }
        }
    }

    fun askAi() {
        val provider = container.explainProvider()
        if (provider == null) {
            note = "Configura Gemini, Claude o Azure en Ajustes › IA para pedir explicaciones."
            return
        }
        if (container.settings.usageToday(provider.first) >= container.settings.state.value.dailyLimit(provider.first)) {
            note = "Llegaste al límite diario de la IA."
            return
        }
        loading = true
        note = null
        scope.launch {
            try {
                val asked = listOf(label to isGrammar)
                val raw = provider.second.complete(CorrectionRequest(container.explainPrompt(asked)))
                container.settings.registerUse(provider.first)
                container.explanations.putAll(ExplanationStore.match(asked, ExplainParser.parse(raw)))
                explanation = container.knownExplanation(label, isGrammar, meaning)
                if (explanation == null) note = "La IA no devolvió esta explicación."
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProviderException) {
                note = container.explainError(e, provider.first)
            } catch (e: Exception) {
                note = e.message ?: "No se pudo pedir la explicación."
            } finally {
                loading = false
            }
        }
    }

    if (!expanded) {
        AppTextButton(onClick = { expanded = true; loadLocal() }) { Text("Diccionario / Explicar") }
        return
    }
    Column(
        Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (loading) {
            Text("Buscando…", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        explanation?.let { e -> ExplanationBody(e, voice = voice) }
        (search?.step ?: search?.note ?: note)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.secondary) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!loading && search?.step == null) {
                // Con páginas que la explican, lo que dice la IA se puede comprobar (D-35).
                if (isGrammar && (explanation?.ai ?: explanation)?.sources.isNullOrEmpty()) {
                    AppOutlinedButton(onClick = { container.grammarSearch.start(label) }) { Text("Buscar con IA") }
                }
                if (container.needsAi(explanation) || canAskAi(explanation)) {
                    AppOutlinedButton(onClick = ::askAi) { Text("Explicar con IA") }
                }
            }
            AppTextButton(onClick = { expanded = false }) { Text("Ocultar") }
        }
    }
}

@Composable
private fun MemorySummaryLine(memory: MemoryState?, now: Long) {
    Text(
        if (memory == null) "Nunca la usaste en el diario: la app te la va a sugerir."
        else "Usada ${memory.reps} ${if (memory.reps == 1) "vez" else "veces"}" +
            (if (memory.lapses > 0) " · ${memory.lapses} ${if (memory.lapses == 1) "fallo" else "fallos"}" else "") +
            " · ${memoryLabel(memory, now)}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ItemUsageSection(usage: ItemUsage?) {
    val scheme = MaterialTheme.colorScheme
    when {
        usage == null -> Text("…", style = MaterialTheme.typography.bodySmall)
        usage.sentences.isEmpty() && usage.corrections.isEmpty() -> Text(
            "Todavía no hay oraciones tuyas con ella en el diario o las escenas.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        else -> {
            if (usage.sentences.isNotEmpty()) Text("TUS ORACIONES", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            usage.sentences.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (usage.corrections.isNotEmpty()) Text("TE CORRIGIERON", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            usage.corrections.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error) }
        }
    }
}

// ---------------------------------------------------------------- Por revisar

@Composable
private fun PendingTab(container: AppContainer, pending: List<PendingWord>) {
    val scheme = MaterialTheme.colorScheme
    var confirmingRawId by remember { mutableStateOf<Long?>(null) }
    val checks by produceState(emptyMap<Long, LexicalIntegrity.WordCheck>(), pending) {
        value = withContext(Dispatchers.Default) {
            pending.associate { p ->
                p.id to LexicalIntegrity.checkWord(p.baseForm, container.dictionary, container.catalog, container.soundAlike, maxSuggestions = 1)
            }
        }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        if (pending.isEmpty()) {
            item { EmptyNote("Nada por revisar: aquí caen las palabras que la app no reconoció y las que preguntaste al escuchar.") }
        }
        items(pending, key = { "p${it.id}" }) { p ->
            val check = checks[p.id]
            val verified = check?.verified == true
            val sound = check?.soundSuggestions?.firstOrNull()
            val baseSuggestion = check?.baseFormSuggestions?.firstOrNull()
            val hasSuggestion = sound != null || baseSuggestion != null
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(p.baseForm, style = MaterialTheme.typography.titleMedium)
                        if (check != null && !verified) UnverifiedBadge()
                    }
                    Text(listOfNotNull(p.type, p.meaning).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                }
                AppTextButton(onClick = {
                    if (confirmingRawId == p.id) confirmingRawId = null
                    container.appScope.launch { container.study.rejectPendingWord(p) }
                }) { Text("Descartar") }
                val onApproveRaw: () -> Unit = {
                    if (verified) {
                        container.appScope.launch { container.study.approvePendingWord(p, System.currentTimeMillis()) }
                    } else {
                        confirmingRawId = p.id
                    }
                }
                if (hasSuggestion) {
                    AppTextButton(onClick = onApproveRaw) { Text("Agregar") }
                } else if (verified) {
                    AppButton(onClick = onApproveRaw) { Text("Agregar") }
                } else {
                    AppOutlinedButton(onClick = onApproveRaw) { Text("Agregar") }
                }
            }
            if (baseSuggestion != null) {
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Forma base en el diccionario: «$baseSuggestion».",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    AppButton(
                        onClick = {
                            confirmingRawId = null
                            container.appScope.launch {
                                val dict = withContext(Dispatchers.Default) { container.dictionary.entries(baseSuggestion).firstOrNull { !it.grammar } }
                                val meaning = p.meaning ?: withContext(Dispatchers.Default) { SentenceBreakdown.gloss(container.dictionary, baseSuggestion) }
                                container.study.approvePendingWord(
                                    p.copy(baseForm = baseSuggestion, type = dict?.wordType ?: p.type, meaning = meaning),
                                    System.currentTimeMillis(),
                                )
                            }
                        },
                        modifier = Modifier.testTag("revisar_usar"),
                    ) { Text("Usar «$baseSuggestion»") }
                }
            } else if (sound != null) {
                val form = sound.entry.form
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        (if (sound.same) "Suena igual que «$form»" else "Suena casi como «$form»") + ": ¿quisiste escribir esa?",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.primary,
                        modifier = Modifier.weight(1f).testTag("revisar_suena"),
                    )
                    AppButton(
                        onClick = {
                            confirmingRawId = null
                            container.appScope.launch {
                                val meaning = p.meaning ?: withContext(Dispatchers.Default) { SentenceBreakdown.gloss(container.dictionary, form) }
                                container.study.approvePendingWord(p.copy(baseForm = form, type = sound.entry.wordType, meaning = meaning), System.currentTimeMillis())
                            }
                        },
                        modifier = Modifier.testTag("revisar_usar"),
                    ) { Text("Usar «$form»") }
                }
            }
            if (confirmingRawId == p.id) {
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp).border(1.dp, scheme.error).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "«${p.baseForm}» no aparece en el diccionario 한국어기초사전 ni en el estándar. ¿Seguro que está bien escrita y quieres agregarla así?",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.error,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AppOutlinedButton(onClick = {
                            confirmingRawId = null
                            container.appScope.launch { container.study.approvePendingWord(p, System.currentTimeMillis()) }
                        }) { Text("Agregar igual") }
                        AppTextButton(onClick = { confirmingRawId = null }) { Text("Cancelar") }
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

// ---------------------------------------------------------------- Tu nivel

@Composable
private fun LevelCard(
    report: LevelReport?,
    test: VocabTest?,
    levelSetting: String,
    standardLevel: Int,
    onTest: () -> Unit,
    onSettings: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("TU NIVEL", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        if (report == null) {
            Text("Calculando…", style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        val byGrammar = LevelEstimate.estimate(report.grammar)
        val byWords = test?.let { LevelEstimate.estimateFromTest(it.known) }
        Text(
            if (byGrammar == 0) "Todavía no tienes en tu lista el 70 % de la gramática del nivel 1."
            else "Por la gramática de tu lista: nivel $byGrammar del estándar.",
            style = MaterialTheme.typography.titleMedium,
        )
        if (byWords != null) {
            Text(
                if (byWords == 0) "En la prueba de vocabulario no llegaste al 70 % del nivel 1." else "Por la prueba de vocabulario: nivel $byWords.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Row(Modifier.padding(top = 4.dp)) {
            Text("", Modifier.width(56.dp))
            Text("Gramática", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text("Vocabulario", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        }
        report.grammar.forEach { g ->
            val w = report.words.firstOrNull { it.level == g.level }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Nivel ${g.level}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(56.dp))
                CoverageCell(g, Modifier.weight(1f))
                Column(Modifier.weight(1f)) {
                    val share = test?.known?.get(g.level)
                    Text(
                        if (share != null) "prueba ${(share * 100).roundToInt()} %" else "—",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (share != null && share >= LevelEstimate.THRESHOLD) scheme.tertiary else scheme.onSurface,
                    )
                    if (w != null) Text("${w.inList} de ${w.total} en tu lista", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
            }
        }
        Text(
            "«En tu lista» no quiere decir que lo sepas: lo que importaste y nunca usaste también cuenta. Por eso va aparte lo que ya usaste bien.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        val estimate = if (byGrammar > 0) byGrammar else byWords ?: 0
        if (estimate > 0 && estimate != standardLevel) {
            Text(
                "En Ajustes tienes «$levelSetting» (nivel $standardLevel del estándar). Si te parece, cámbialo en Ajustes › General: las sugerencias y las correcciones usan ese nivel.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.secondary,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppOutlinedButton(onClick = onTest) { Text(if (test == null) "Prueba de vocabulario" else "Repetir la prueba") }
            if (estimate > 0 && estimate != standardLevel) AppTextButton(onClick = onSettings) { Text("Ajustes") }
        }
        if (test == null) {
            Text(
                "Unas ${LevelEstimate.SAMPLE_PER_LEVEL} palabras al azar por nivel: tocas las que conoces. Dos o tres minutos.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CoverageCell(c: LevelCoverage, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier) {
        Text(
            "${c.inList} de ${c.total}",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (c.listShare >= LevelEstimate.THRESHOLD) FontWeight.SemiBold else FontWeight.Normal,
            color = if (c.listShare >= LevelEstimate.THRESHOLD) scheme.tertiary else scheme.onSurface,
        )
        Text("${c.usedWell} ${if (c.usedWell == 1) "usada" else "usadas"} bien", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VocabTestDialog(container: AppContainer, onDone: (VocabTest?) -> Unit) {
    var level by rememberSaveable { mutableIntStateOf(1) }
    var knownSaved by rememberSaveable { mutableStateOf("") }
    var sharesSaved by rememberSaveable { mutableStateOf("") }
    var unknownSaved by rememberSaveable { mutableStateOf("") }
    var sampleSaved by rememberSaveable { mutableStateOf<String?>(null) }

    val known = remember {
        mutableStateMapOf<String, Boolean>().apply {
            knownSaved.split('\n').filter { it.isNotBlank() }.forEach { put(it, true) }
        }
    }
    val shares = remember {
        mutableStateMapOf<Int, Float>().apply {
            sharesSaved.split('\n').filter { '=' in it }.forEach { line ->
                val k = line.substringBefore('=').toIntOrNull()
                val v = line.substringAfter('=').toFloatOrNull()
                if (k != null && v != null) put(k, v)
            }
        }
    }
    val unknown = remember {
        mutableStateMapOf<String, Int>().apply {
            unknownSaved.split('\n').filter { '=' in it }.forEach { line ->
                val w = line.substringBefore('=')
                val lv = line.substringAfter('=').toIntOrNull()
                if (w.isNotBlank() && lv != null) put(w, lv)
            }
        }
    }
    val sample by produceState<Map<Int, List<String>>?>(
        initialValue = sampleSaved?.let { decodeSampleWords(it) },
    ) {
        if (value != null) return@produceState
        val fresh = container.study.vocabSample().mapValues { (_, list) -> list.map { it.word } }
        sampleSaved = encodeSampleWords(fresh)
        value = fresh
    }

    fun syncSaved() {
        knownSaved = known.filterValues { it }.keys.joinToString("\n")
        sharesSaved = shares.entries.joinToString("\n") { "${it.key}=${it.value}" }
        unknownSaved = unknown.entries.joinToString("\n") { "${it.key}=${it.value}" }
    }

    fun finishLevel() {
        val words = sample?.get(level) ?: return
        shares[level] = if (words.isEmpty()) 1f else words.count { known[it] == true }.toFloat() / words.size
        words.filter { known[it] != true }.forEach { unknown[it] = level }
        syncSaved()
    }
    fun result(): VocabTest? = if (shares.isEmpty()) null
    else VocabTest(System.currentTimeMillis(), shares.toMap(), unknown.entries.sortedBy { it.value }.map { it.key })

    AlertDialog(
        onDismissRequest = { onDone(null) },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Nivel $level de 6: toca las que conoces") },
        text = {
            val words = sample?.get(level)
            if (words == null) {
                Text("Preparando…")
            } else if (words.isEmpty()) {
                Text("Ya tienes en tu lista todas las palabras que podría preguntarte de este nivel.")
            } else {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        words.forEach { w ->
                            AppToggle(w, known[w] == true) {
                                known[w] = known[w] != true
                                syncSaved()
                            }
                        }
                    }
                    Text(
                        "Cuenta como conocida si sabes qué significa sin pensarlo mucho.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            AppButton(onClick = {
                finishLevel()
                if (level < 6) level++ else onDone(result())
            }, enabled = sample != null) { Text(if (level < 6) "Siguiente nivel" else "Listo") }
        },
        dismissButton = {
            AppTextButton(onClick = { onDone(result()) }) { Text(if (shares.isEmpty()) "Cancelar" else "Terminar aquí") }
        },
    )
}

private fun encodeSampleWords(map: Map<Int, List<String>>): String =
    (1..6).joinToString("\n") { lv -> "$lv:${map[lv].orEmpty().joinToString(",")}" }

private fun decodeSampleWords(raw: String): Map<Int, List<String>> =
    raw.lines().mapNotNull { line ->
        val lv = line.substringBefore(':').toIntOrNull() ?: return@mapNotNull null
        val words = line.substringAfter(':', "").split(',').filter { it.isNotBlank() }
        lv to words
    }.toMap()

// ---------------------------------------------------------------- Para agregar

@Composable
private fun ToAddTab(container: AppContainer, report: LevelReport?, test: VocabTest?, onTest: () -> Unit) {
    var showWords by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var levelFilter by rememberSaveable { mutableIntStateOf(0) }
    var previewKey by rememberSaveable { mutableStateOf<String?>(null) }
    val done = remember { mutableStateMapOf<String, Boolean>() }
    val missingWords by produceState(emptyList<StdWord>(), test) { value = container.study.missingWords(test?.unknown.orEmpty()) }
    val q = search.trim().lowercase()

    fun add(ref: ItemRef, known: Boolean) {
        done[ref.code] = true
        if (previewKey == ref.code) previewKey = null
        container.appScope.launch { container.study.addStandard(ref, known, System.currentTimeMillis()) }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
        AppToggle("Gramática", !showWords) { showWords = false; previewKey = null }
        AppToggle("Vocabulario", showWords) { showWords = true; previewKey = null }
    }
    OutlinedTextField(
        value = search,
        onValueChange = { search = it },
        placeholder = { Text(if (showWords) "Buscar palabra del estándar" else "Buscar gramática del estándar") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
    )
    ScrollRow(Modifier.padding(bottom = 6.dp)) {
        AppToggle("Todos los niveles", levelFilter == 0) { levelFilter = 0 }
        (1..6).forEach { lv ->
            AppToggle("Nivel $lv", levelFilter == lv) { levelFilter = if (levelFilter == lv) 0 else lv }
        }
    }

    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        if (!showWords) {
            val list = report?.missingGrammar.orEmpty().filter { g ->
                "sg${g.id}" !in done &&
                    (levelFilter == 0 || g.level == levelFilter) &&
                    (q.isEmpty() || g.form.lowercase().contains(q) || g.meaning.lowercase().contains(q))
            }
            if (report == null) item { EmptyNote("Calculando…") }
            else if (list.isEmpty()) item { EmptyNote("No hay gramática pendiente con este filtro.") }
            items(list, key = { "sg${it.id}" }) { g ->
                val code = "sg${g.id}"
                AddRow(
                    container = container,
                    title = g.form,
                    subtitle = "Nivel ${g.level}" + (g.meaning.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                    isGrammar = true,
                    previewOpen = previewKey == code,
                    onTogglePreview = { previewKey = if (previewKey == code) null else code },
                ) { known -> add(ItemRef(ItemType.STD_GRAMMAR, g.id.toLong()), known) }
            }
        } else {
            val list = missingWords.filter { w ->
                "sv${w.id}" !in done &&
                    (levelFilter == 0 || w.level == levelFilter) &&
                    (q.isEmpty() || w.word.contains(q) || w.guide.lowercase().contains(q))
            }
            if (test == null) {
                item {
                    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        EmptyNote("Las palabras que te faltan salen de la prueba corta de vocabulario: las que no conociste.")
                        AppOutlinedButton(onClick = onTest) { Text("Prueba de vocabulario") }
                    }
                }
            } else if (list.isEmpty()) {
                item { EmptyNote("Agregaste o ya tenías todas las palabras con este filtro. Puedes repetir la prueba en «Resumen».") }
            }
            items(list, key = { "sv${it.id}" }) { w ->
                val code = "sv${w.id}"
                AddRow(
                    container = container,
                    title = w.word,
                    subtitle = "Nivel ${w.level} · ${w.type}" + (w.guide.takeIf { it.isNotBlank() }?.let { " · «$it»" } ?: ""),
                    isGrammar = false,
                    previewOpen = previewKey == code,
                    onTogglePreview = { previewKey = if (previewKey == code) null else code },
                ) { known -> add(ItemRef(ItemType.STD_WORD, w.id.toLong()), known) }
            }
        }
    }
}

@Composable
private fun AddRow(
    container: AppContainer,
    title: String,
    subtitle: String,
    isGrammar: Boolean,
    previewOpen: Boolean,
    onTogglePreview: () -> Unit,
    onAdd: (known: Boolean) -> Unit,
) {
    val preview by produceState<ItemExplanation?>(null, previewOpen, title, isGrammar) {
        value = if (previewOpen) container.dictionaryExplanation(title, isGrammar) else null
    }
    Column(Modifier.fillMaxWidth().clickable(onClick = onTogglePreview).padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
            AppTextButton(onClick = { onAdd(true) }) { Text("Ya lo sé") }
            AppButton(onClick = { onAdd(false) }) { Text("Agregar") }
        }
        if (previewOpen) {
            val exp = preview
            Text(
                exp?.meaning ?: "Sin entrada en el diccionario integrado.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
    HorizontalDivider()
}

// ---------------------------------------------------------------- Lista compartida

@Composable
private fun ItemRow(
    title: String,
    subtitle: String,
    memory: MemoryState?,
    now: Long,
    selected: Boolean,
    expanded: Boolean,
    badge: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
    detail: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (selected) scheme.surfaceContainerHigh else scheme.background)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = if (selected) 8.dp else 0.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            badge?.invoke()
            Text(memoryLabel(memory, now), style = MaterialTheme.typography.labelMedium)
        }
        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        if (expanded) detail()
    }
    HorizontalDivider()
}

@Composable
private fun EmptyNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
}

private fun matchesDiaryFilter(mem: MemoryState?, filter: DiaryFilter): Boolean = when (filter) {
    DiaryFilter.ALL -> true
    DiaryFilter.UNUSED -> mem == null
    DiaryFilter.LAPSES -> mem != null && mem.lapses > 0
    DiaryFilter.SOLID -> mem != null && mem.stability >= SOLID_STABILITY_DAYS
}

private fun urgencyScore(mem: MemoryState?, now: Long): Double {
    if (mem == null) return 2.0
    val r = Fsrs.retrievabilityAt(Fsrs.Memory(mem.stability, mem.difficulty, mem.lastReviewAt, mem.reps, mem.lapses), now)
    return if (mem.dueAt <= now) r - 1.0 else r
}

private fun levelSortKey(level: String): Int {
    val clean = level.trim().lowercase()
    if (clean == "base") return 0
    val digit = clean.firstOrNull { it.isDigit() }?.digitToIntOrNull()
    if (digit != null) {
        val sub = when {
            clean.contains('a') -> 0
            clean.contains('b') -> 1
            else -> 2
        }
        return digit * 10 + sub
    }
    return 999
}

private fun sourceLabel(source: String): String? = when (source) {
    ItemSource.DIARY -> "detectada en el diario"
    ItemSource.GAP -> "laguna cubierta"
    ItemSource.WORKBOOK -> "vista en el workbook"
    ItemSource.STANDARD -> "del estándar"
    ItemSource.REVIEW -> "buscada en el repaso rápido"
    ItemSource.ANKI -> "de Anki"
    ItemSource.MANUAL -> "agregada a mano"
    ItemSource.CONVERSATION -> "de conversación"
    else -> null
}

private fun memoryLabel(m: MemoryState?, now: Long): String {
    if (m == null) return "nuevo"
    val r = Fsrs.retrievabilityAt(Fsrs.Memory(m.stability, m.difficulty, m.lastReviewAt, m.reps, m.lapses), now)
    val days = ((m.dueAt - now).toDouble() / Fsrs.DAY_MS)
    val due = if (days <= 0) "toca repasar" else "en ${days.roundToInt().coerceAtLeast(1)} d"
    return "${(r * 100).roundToInt()} % · $due"
}
