package com.jorge.koreandiary.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.ai.GrammarTxtParser
import com.jorge.koreandiary.ai.ImportParser
import com.jorge.koreandiary.ai.ImportPayload
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lo que vas pegando en «Importar» y su vista previa. En un ViewModel para que girar el celular no lo borre;
 * no en el estado guardado de la pantalla porque una lista larga pasa del tope de Android (~1 MB) y la app se
 * cerraría al salir de ella.
 */
class ImportDraft(level: String) : ViewModel() {
    var level by mutableStateOf(level)
    var pasted by mutableStateOf("")
    var pastedTxt by mutableStateOf("")
    var preview by mutableStateOf<ImportPayload?>(null)
    var message by mutableStateOf<String?>(null)
    var saving by mutableStateOf(false)
}

/**
 * Importar tu lista: gramática en TXT (sin IA) o cualquier lista con un chat. Se compila en el celular
 * y en la PC; elegir el archivo y copiar al portapapeles los pone cada versión
 * ([rememberTextFilePicker], [rememberCopyText]).
 */
@Composable
fun ImportScreen(container: AppContainer, onBack: () -> Unit) {
    val draft = viewModel { ImportDraft(container.settings.state.value.level) }
    val scope = draft.viewModelScope
    val copy = rememberCopyText()

    val pickFile = rememberTextFilePicker { read ->
        if (draft.saving) return@rememberTextFilePicker
        read.fold(
            onSuccess = { text ->
                val chosenLevel = draft.level.trim().ifEmpty { "3A" }
                scope.launch {
                    try {
                        draft.preview = withContext(Dispatchers.Default) { GrammarTxtParser.parse(text, chosenLevel) }
                        draft.message = null
                    } catch (e: ParseException) {
                        draft.message = e.message
                    }
                }
            },
            // Un archivo de Drive sin conexión, uno que ya no está: antes esto cerraba la app.
            onFailure = { draft.message = it.message ?: "No se pudo leer el archivo." },
        )
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AppTextButton(onClick = onBack) { Text("‹ Estudio") }
            Text("Importar", style = MaterialTheme.typography.titleLarge)
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. Lista de gramática en TXT", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Lee el formato “Unit N: patrón | patrón” (con o sin viñeta o negritas) sin usar IA. El apéndice se guarda como nivel “base”.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(value = draft.level, onValueChange = { draft.level = it }, label = { Text("Nivel de las unidades (p. ej. 3A)") }, singleLine = true)
                AppButton(onClick = pickFile, enabled = !draft.saving) { Text("Elegir archivo TXT") }
                Text("…o pega el contenido aquí:", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = draft.pastedTxt,
                    onValueChange = { draft.pastedTxt = it },
                    label = { Text("Texto de la lista de gramática") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 240.dp).testTag("importar_txt"),
                )
                AppOutlinedButton(onClick = {
                    val snapshot = draft.pastedTxt
                    val chosenLevel = draft.level.trim().ifEmpty { "3A" }
                    scope.launch {
                        try {
                            draft.preview = withContext(Dispatchers.Default) { GrammarTxtParser.parse(snapshot, chosenLevel) }
                            draft.message = null
                        } catch (e: ParseException) {
                            draft.message = e.message
                        }
                    }
                }, enabled = !draft.saving && draft.pastedTxt.isNotBlank()) { Text("Leer texto pegado") }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("2. Cualquier lista, con un chat", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Copia el prompt, pégalo en Claude o ChatGPT junto con tu lista (texto o fotos) y pega aquí la respuesta.",
                    style = MaterialTheme.typography.bodySmall,
                )
                AppOutlinedButton(onClick = {
                    draft.message = if (copy(Prompts.importList("(pega tu lista aquí)"))) "Prompt copiado. Reemplaza “(pega tu lista aquí)” con tu lista."
                    else "No se pudo copiar: el portapapeles está ocupado. Prueba otra vez."
                }) { Text("Copiar prompt de importación") }
                OutlinedTextField(
                    value = draft.pasted,
                    onValueChange = { draft.pasted = it },
                    label = { Text("Respuesta JSON del chat") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 240.dp).testTag("importar_json"),
                )
                AppButton(onClick = {
                    val snapshot = draft.pasted
                    scope.launch {
                        try {
                            draft.preview = withContext(Dispatchers.Default) { ImportParser.parse(snapshot) }
                            draft.message = null
                        } catch (e: ParseException) {
                            draft.message = e.message
                        }
                    }
                }, enabled = !draft.saving && draft.pasted.isNotBlank()) { Text("Leer respuesta") }
            }
        }

        draft.message?.let { Text(it, color = MaterialTheme.colorScheme.secondary) }

        draft.preview?.let { payload ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Vista previa", style = MaterialTheme.typography.titleMedium)
                    Text("${payload.words.size} palabras · ${payload.grammar.size} puntos de gramática")
                    (payload.words.take(5).map { "${it.baseForm} (${it.type})" } + payload.grammar.take(5).map { it.pattern })
                        .forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    AppButton(onClick = {
                        draft.saving = true
                        scope.launch {
                            try {
                                // En el alcance de la app: si sales de la pantalla antes de que termine, la
                                // lista igual se guarda (antes se cancelaba sin aviso y no entraba nada).
                                val r = container.appScope.async { container.study.import(payload) }.await()
                                draft.message = "Guardado: ${r.wordsAdded} palabras y ${r.grammarAdded} puntos de gramática. ${r.duplicates} repetidos omitidos." +
                                    (if (r.pending > 0) " ${r.pending} no están en el diccionario: quedaron en «Por revisar»." else "")
                                draft.preview = null
                                draft.pasted = ""
                                draft.pastedTxt = ""
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                draft.message = "No se pudo guardar: ${e.message ?: e.javaClass.simpleName}"
                            } finally {
                                draft.saving = false
                            }
                        }
                    }, enabled = !draft.saving) { Text(if (draft.saving) "Guardando…" else "Guardar") }
                }
            }
        }
    }
}
