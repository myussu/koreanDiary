package com.jorge.koreandiary.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.GrammarSearch
import com.jorge.koreandiary.data.GrammarSaveResult
import com.jorge.koreandiary.data.WordDraftHint
import com.jorge.koreandiary.data.WordSaveResult
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.dictionary.GrammarDraftHint
import com.jorge.koreandiary.dictionary.LexicalIntegrity
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val WORD_TYPES = listOf(
    "sustantivo" to "Sustantivo",
    "verbo" to "Verbo",
    "adjetivo" to "Adjetivo",
    "adverbio" to "Adverbio",
    "otro" to "Otro",
)

/** El tipo que se ve mientras el diccionario no diga otro (y el que queda si no conoce la palabra). */
private const val DEFAULT_WORD_TYPE = "sustantivo"

/** Diálogo para agregar una palabra nueva o editar una existente (forma, tipo, significado y nivel). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddOrEditWordDialog(
    container: AppContainer,
    initial: Word?,
    onDismiss: () -> Unit,
    onSaved: (Word) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var baseForm by rememberSaveable(initial?.id) { mutableStateOf(initial?.baseForm.orEmpty()) }
    var type by rememberSaveable(initial?.id) { mutableStateOf(initial?.type ?: DEFAULT_WORD_TYPE) }
    // En una palabra nueva el tipo sigue al diccionario hasta que tocas uno: antes quedaba «Sustantivo»
    // aunque fuera un verbo, si no tocabas la ficha del diccionario.
    var typePicked by rememberSaveable(initial?.id) { mutableStateOf(initial != null) }
    var meaning by rememberSaveable(initial?.id) { mutableStateOf(initial?.meaning.orEmpty()) }
    var level by rememberSaveable(initial?.id) { mutableStateOf(initial?.level?.takeUnless { it == "desconocido" }.orEmpty()) }
    var hint by remember { mutableStateOf<WordDraftHint?>(null) }
    var wordCheck by remember { mutableStateOf<LexicalIntegrity.WordCheck?>(null) }
    var confirmUnverified by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    // Al escribir coreano verifica contra el diccionario integrado y ofrece autocompletar o sugerencias.
    LaunchedEffect(baseForm, initial?.id) {
        confirmUnverified = false
        val q = baseForm.trim()
        if (q.isEmpty() || q.any { it.isWhitespace() } || !q.any { it in '가'..'힣' }) {
            hint = null
            wordCheck = null
            if (!typePicked) type = DEFAULT_WORD_TYPE
            return@LaunchedEffect
        }
        delay(220)
        hint = if (initial == null || q != initial.baseForm) container.study.lookupWordDraft(q) else null
        if (!typePicked) type = hint?.type ?: DEFAULT_WORD_TYPE
        wordCheck = container.study.checkWord(q, container.soundAlike)
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (initial == null) "Agregar palabra" else "Editar palabra") },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = baseForm,
                    onValueChange = { baseForm = it; error = null; confirmUnverified = false },
                    label = { Text("Palabra en coreano (forma base)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("editor_palabra_forma"),
                )
                hint?.let { h ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .border(1.dp, scheme.outlineVariant)
                            .clickable {
                                type = h.type
                                typePicked = initial != null
                                h.meaning?.takeIf { it.isNotBlank() }?.let { meaning = it }
                                if (h.level != "desconocido") level = h.level
                            }
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            "Del diccionario: ${h.baseForm} (${h.type}${h.level.takeUnless { it == "desconocido" }?.let { " · $it" } ?: ""})",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.primary,
                        )
                        h.meaning?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        Text("Toca para rellenar los campos", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                    }
                }
                wordCheck?.takeIf { !it.verified && it.form == baseForm.trim() }?.let { check ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .border(1.dp, scheme.error)
                            .padding(8.dp)
                            .testTag("editor_palabra_aviso"),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val headline = when {
                            check.baseFormSuggestions.isNotEmpty() ->
                                "«${check.form}» parece una forma conjugada o con partícula. Conviene guardar la forma base:"
                            check.soundSuggestions.isNotEmpty() ->
                                "«${check.form}» no aparece en el diccionario 한국어기초사전 ni en el estándar. ¿Quisiste escribir otra palabra?"
                            else ->
                                "«${check.form}» no aparece en el diccionario 한국어기초사전 ni en el estándar. Verifica la escritura antes de guardarla."
                        }
                        Text(headline, style = MaterialTheme.typography.bodySmall, color = scheme.error)
                        if (check.baseFormSuggestions.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                check.baseFormSuggestions.forEach { base ->
                                    AppButton(onClick = { baseForm = base; error = null; confirmUnverified = false }) {
                                        Text("Usar «$base»")
                                    }
                                }
                            }
                        } else if (check.soundSuggestions.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                check.soundSuggestions.forEach { s ->
                                    AppButton(onClick = {
                                        baseForm = s.entry.form
                                        type = s.entry.wordType
                                        typePicked = initial != null
                                        error = null
                                        confirmUnverified = false
                                    }) { Text("Usar «${s.entry.form}»") }
                                }
                            }
                        }
                        if (confirmUnverified) {
                            Text(
                                "Si es un término propio o de ficción y estás seguro de cómo se escribe, pulsa «Guardar de todos modos».",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Text("Tipo", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    WORD_TYPES.forEach { (id, label) ->
                        AppToggle(label, type == id) { type = id; typePicked = true }
                    }
                }
                OutlinedTextField(
                    value = meaning,
                    onValueChange = { meaning = it },
                    label = { Text("Significado (vacío = del diccionario)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("editor_palabra_significado"),
                )
                OutlinedTextField(
                    value = level,
                    onValueChange = { level = it },
                    label = { Text("Nivel (opcional, ej. 3급 o 4A)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error) }
            }
        },
        confirmButton = {
            AppButton(
                enabled = !saving,
                modifier = Modifier.testTag("editor_palabra_guardar"),
                onClick = {
                    if (saving) return@AppButton
                    val clean = baseForm.trim()
                    if (clean.isEmpty() || clean.any { it.isWhitespace() } || !clean.any { it in '가'..'힣' }) {
                        error = "Escribe la palabra en coreano, sin espacios."
                        return@AppButton
                    }
                    saving = true
                    scope.launch {
                        try {
                            val formChanged = initial == null || clean != initial.baseForm
                            if (formChanged && !confirmUnverified) {
                                val check = container.study.checkWord(clean, container.soundAlike)
                                if (!check.verified) {
                                    wordCheck = check
                                    confirmUnverified = true
                                    return@launch
                                }
                            }
                            val result = container.appScope.async {
                                if (initial == null) {
                                    // Sin elegir tipo lo decide el diccionario al guardar: puedes tocar «Guardar» antes
                                    // de que aparezca su ficha.
                                    container.study.addManualWord(baseForm, type.takeIf { typePicked }, meaning, level)
                                } else {
                                    container.study.updateWord(initial.id, baseForm, type, meaning, level)
                                }
                            }.await()
                            when (result) {
                                is WordSaveResult.Saved -> onSaved(result.word)
                                WordSaveResult.Exists -> error = "Ya tienes «$clean» en tu lista."
                                WordSaveResult.Invalid -> error = "Escribe la palabra en coreano, sin espacios."
                            }
                        } finally {
                            saving = false
                        }
                    }
                },
            ) {
                Text(
                    when {
                        saving -> "Guardando…"
                        confirmUnverified -> "Guardar de todos modos"
                        else -> "Guardar"
                    }
                )
            }
        },
        dismissButton = { AppTextButton(onClick = onDismiss, enabled = !saving) { Text("Cancelar") } },
    )
}

/** Diálogo para agregar una gramática nueva o editar una existente (patrón, nivel, unidad, significado, variantes, ejemplo). */
@Composable
internal fun AddOrEditGrammarDialog(
    container: AppContainer,
    initial: GrammarPoint?,
    defaultLevel: String,
    onDismiss: () -> Unit,
    onSaved: (GrammarPoint) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var pattern by rememberSaveable(initial?.id) { mutableStateOf(initial?.pattern.orEmpty()) }
    var level by rememberSaveable(initial?.id) { mutableStateOf(initial?.level ?: defaultLevel) }
    var unitText by rememberSaveable(initial?.id) { mutableStateOf(initial?.unit?.toString().orEmpty()) }
    var meaning by rememberSaveable(initial?.id) { mutableStateOf(initial?.meaning.orEmpty()) }
    var variants by rememberSaveable(initial?.id) { mutableStateOf(initial?.variants.orEmpty()) }
    var example by rememberSaveable(initial?.id) { mutableStateOf(initial?.example.orEmpty()) }
    var grammarCheck by remember { mutableStateOf<LexicalIntegrity.GrammarCheck?>(null) }
    var suggestions by remember { mutableStateOf<List<GrammarDraftHint>>(emptyList()) }
    var pickedPattern by remember(initial?.id) { mutableStateOf<String?>(null) }
    var confirmUnverified by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    // «Buscar con IA» sigue aunque cierres el cuadro; al volver a escribir la gramática, está lo que encontró (D-35).
    val searches by container.grammarSearch.all.collectAsState()
    val search = searches[pattern.trim()]
    LaunchedEffect(search?.explanation) {
        val e = search?.explanation ?: return@LaunchedEffect
        // Solo llena lo vacío: lo que escribiste o elegiste no se toca.
        if (meaning.isBlank()) meaning = e.meaning
        if (variants.isBlank()) variants = e.variants.joinToString("|")
        if (example.isBlank()) example = e.examples.firstOrNull()?.korean.orEmpty()
    }

    LaunchedEffect(pattern, initial?.id) {
        confirmUnverified = false
        val q = pattern.trim()
        if (q.isEmpty() || !q.any { it in '가'..'힣' || it in 'ㄱ'..'ㆎ' }) {
            grammarCheck = null
            suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(180)
        val check = container.study.checkGrammar(q)
        // Las dos a la vez: si no, el aviso de que no hay significado saldría un momento mientras busca.
        suggestions = if ((initial == null || q != initial.pattern) && q != pickedPattern) {
            container.study.suggestGrammarDrafts(q, excludeId = initial?.id)
        } else {
            emptyList()
        }
        grammarCheck = check
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (initial == null) "Agregar gramática" else "Editar gramática") },
        text = {
            Column(
                Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it; pickedPattern = null; error = null; confirmUnverified = false },
                    label = { Text("Patrón (ej. V-자마자, 마련)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("editor_gramatica_patron"),
                )
                if (suggestions.isNotEmpty()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .border(1.dp, scheme.outlineVariant)
                            .testTag("editor_gramatica_sugerencias"),
                    ) {
                        Text(
                            "Toca para rellenar (estándar y diccionario):",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                        suggestions.forEachIndexed { idx, s ->
                            if (idx > 0) HorizontalDivider(color = scheme.outlineVariant)
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        pickedPattern = s.pattern
                                        pattern = s.pattern
                                        level = s.level.ifBlank { initial?.level ?: defaultLevel }
                                        meaning = s.meaning?.takeIf { it.isNotBlank() } ?: initial?.meaning.orEmpty()
                                        variants = s.variants
                                        example = s.example?.takeIf { it.isNotBlank() } ?: initial?.example.orEmpty()
                                        suggestions = emptyList()
                                        error = null
                                        confirmUnverified = false
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                                    .testTag("editor_gramatica_sugerencia_$idx"),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(s.pattern, style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                                    Text(s.sourceLabel, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                                    if (s.alreadyMine) {
                                        Text("· ya en tu lista", style = MaterialTheme.typography.labelSmall, color = scheme.secondary)
                                    }
                                }
                                s.meaning?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                grammarCheck?.takeIf { !it.verified && it.pattern == pattern.trim() }?.let { check ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .border(1.dp, scheme.error)
                            .padding(8.dp)
                            .testTag("editor_gramatica_aviso"),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "«${check.pattern}» no coincide con el catálogo estándar ni con el diccionario 한국어기초사전. Revisa la escritura antes de guardar.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.error,
                        )
                        if (confirmUnverified) {
                            Text(
                                "Si es una forma propia de tu libro y estás seguro de cómo se escribe, pulsa «Guardar de todos modos».",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                // Bien escrita, pero sin nada para rellenar (-기는 하지만): antes no salía nada y parecía un fallo.
                if (initial == null && meaning.isBlank() && suggestions.isEmpty() && pickedPattern != pattern &&
                    grammarCheck?.let { it.verified && it.pattern == pattern.trim() } == true
                ) {
                    Text(
                        "Está bien escrita, pero el diccionario no trae su significado: escríbelo tú o pulsa «Buscar con IA».",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.testTag("editor_gramatica_sin_significado"),
                    )
                }
                if (pattern.any { it in '가'..'힣' || it in 'ㄱ'..'ㆎ' }) {
                    GrammarSearchBox(
                        search = search,
                        meaning = meaning,
                        onSearch = { container.grammarSearch.start(pattern) },
                        onUseMeaning = { meaning = it },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = level,
                        onValueChange = { level = it },
                        label = { Text("Nivel (ej. 4A, base)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = unitText,
                        onValueChange = { s -> unitText = s.filter { it.isDigit() }.take(3) },
                        label = { Text("Unidad (opc.)") },
                        singleLine = true,
                        modifier = Modifier.weight(0.7f),
                    )
                }
                OutlinedTextField(
                    value = meaning,
                    onValueChange = { meaning = it },
                    label = { Text("Significado") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("editor_gramatica_significado"),
                )
                OutlinedTextField(
                    value = variants,
                    onValueChange = { variants = it },
                    label = { Text("Variantes separadas por | (opcional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = example,
                    onValueChange = { example = it },
                    label = { Text("Ejemplo (opcional)") },
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error) }
            }
        },
        confirmButton = {
            AppButton(
                enabled = !saving,
                modifier = Modifier.testTag("editor_gramatica_guardar"),
                onClick = {
                    if (saving) return@AppButton
                    val clean = pattern.trim()
                    if (clean.isEmpty() || !clean.any { it in '가'..'힣' || it in 'ㄱ'..'ㆎ' }) {
                        error = "Escribe un patrón de gramática en coreano."
                        return@AppButton
                    }
                    saving = true
                    scope.launch {
                        try {
                            val patternChanged = initial == null || clean != initial.pattern
                            if (patternChanged && !confirmUnverified) {
                                val check = container.study.checkGrammar(clean)
                                if (!check.verified) {
                                    grammarCheck = check
                                    confirmUnverified = true
                                    return@launch
                                }
                            }
                            val unit = unitText.trim().toIntOrNull()
                            val result = container.appScope.async {
                                if (initial == null) {
                                    container.study.addManualGrammar(pattern, level, unit, meaning, variants, example)
                                } else {
                                    container.study.updateGrammar(initial.id, pattern, level, unit, meaning, variants, example)
                                }
                            }.await()
                            when (result) {
                                is GrammarSaveResult.Saved -> onSaved(result.point)
                                GrammarSaveResult.Exists -> error = "Ya tienes «$clean» en tu lista."
                                GrammarSaveResult.Invalid -> error = "Escribe un patrón de gramática en coreano."
                            }
                        } finally {
                            saving = false
                        }
                    }
                },
            ) {
                Text(
                    when {
                        saving -> "Guardando…"
                        confirmUnverified -> "Guardar de todos modos"
                        else -> "Guardar"
                    }
                )
            }
        },
        dismissButton = { AppTextButton(onClick = onDismiss, enabled = !saving) { Text("Cancelar") } },
    )
}

/** «Buscar con IA»: lee páginas gratis que la explican y la resume en español, con sus enlaces. Se guarda solo lo que confirmes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GrammarSearchBox(search: GrammarSearch.Search?, meaning: String, onSearch: () -> Unit, onUseMeaning: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val found = search?.explanation
    if (found == null) {
        AppOutlinedButton(onClick = onSearch, enabled = search?.step == null, modifier = Modifier.testTag("editor_gramatica_buscar")) {
            Text(if (search?.step == null) "Buscar con IA" else "Buscando…")
        }
        Text(
            search?.step ?: search?.note ?: "Lee páginas gratis (How to Study Korean, Tammy Korean, GO! Billy) y te la explica en español.",
            style = MaterialTheme.typography.bodySmall,
            color = if (search?.note != null) scheme.error else scheme.onSurfaceVariant,
        )
        return
    }
    Column(
        Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).padding(10.dp).testTag("editor_gramatica_encontrado"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ExplanationBody(found)
        Text("Llené abajo lo que tenías vacío: revísalo antes de guardar.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        search.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (meaning.trim() != found.meaning) {
                AppOutlinedButton(onClick = { onUseMeaning(found.meaning) }) { Text("Usar este significado") }
            }
            AppTextButton(onClick = onSearch) { Text("Buscar otra vez") }
        }
    }
}
