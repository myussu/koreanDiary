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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.data.GrammarSaveResult
import com.jorge.koreandiary.data.WordDraftHint
import com.jorge.koreandiary.data.WordSaveResult
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.data.db.Word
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
    var type by rememberSaveable(initial?.id) { mutableStateOf(initial?.type ?: "sustantivo") }
    var meaning by rememberSaveable(initial?.id) { mutableStateOf(initial?.meaning.orEmpty()) }
    var level by rememberSaveable(initial?.id) { mutableStateOf(initial?.level?.takeUnless { it == "desconocido" }.orEmpty()) }
    var hint by remember { mutableStateOf<WordDraftHint?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    // Al escribir coreano al agregar una palabra, ofrece autocompletar desde el diccionario integrado.
    LaunchedEffect(baseForm, initial?.id) {
        if (initial != null) return@LaunchedEffect
        val q = baseForm.trim()
        if (q.isEmpty() || !q.any { it in '가'..'힣' }) {
            hint = null
            return@LaunchedEffect
        }
        delay(220)
        hint = container.study.lookupWordDraft(q)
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
                    onValueChange = { baseForm = it; error = null },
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
                Text("Tipo", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    WORD_TYPES.forEach { (id, label) ->
                        AppToggle(label, type == id) { type = id }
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
                    saving = true
                    scope.launch {
                        try {
                            val result = container.appScope.async {
                                if (initial == null) {
                                    container.study.addManualWord(baseForm, type, meaning, level)
                                } else {
                                    container.study.updateWord(initial.id, baseForm, type, meaning, level)
                                }
                            }.await()
                            when (result) {
                                is WordSaveResult.Saved -> onSaved(result.word)
                                WordSaveResult.Exists -> error = "Ya tienes «${baseForm.trim()}» en tu lista."
                                WordSaveResult.Invalid -> error = "Escribe la palabra en coreano, sin espacios."
                            }
                        } finally {
                            saving = false
                        }
                    }
                },
            ) { Text(if (saving) "Guardando…" else "Guardar") }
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
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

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
                    onValueChange = { pattern = it; error = null },
                    label = { Text("Patrón (ej. V-자마자)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("editor_gramatica_patron"),
                )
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
                    saving = true
                    scope.launch {
                        try {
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
                                GrammarSaveResult.Exists -> error = "Ya tienes «${pattern.trim()}» en tu lista."
                                GrammarSaveResult.Invalid -> error = "Escribe un patrón de gramática en coreano."
                            }
                        } finally {
                            saving = false
                        }
                    }
                },
            ) { Text(if (saving) "Guardando…" else "Guardar") }
        },
        dismissButton = { AppTextButton(onClick = onDismiss, enabled = !saving) { Text("Cancelar") } },
    )
}
