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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
 * Importar tu lista: gramática en TXT (sin IA) o cualquier lista con un chat. Se compila en el celular
 * y en la PC; elegir el archivo y copiar al portapapeles los pone cada versión
 * ([rememberTextFilePicker], [rememberCopyText]).
 */
@Composable
fun ImportScreen(container: AppContainer, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var level by remember { mutableStateOf(container.settings.state.value.level) }
    var pasted by remember { mutableStateOf("") }
    var pastedTxt by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<ImportPayload?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val copy = rememberCopyText()

    val pickFile = rememberTextFilePicker { read ->
        if (saving) return@rememberTextFilePicker
        read.fold(
            onSuccess = { text ->
                val chosenLevel = level.trim().ifEmpty { "3A" }
                scope.launch {
                    try {
                        preview = withContext(Dispatchers.Default) { GrammarTxtParser.parse(text, chosenLevel) }
                        message = null
                    } catch (e: ParseException) {
                        message = e.message
                    }
                }
            },
            // Un archivo de Drive sin conexión, uno que ya no está: antes esto cerraba la app.
            onFailure = { message = it.message ?: "No se pudo leer el archivo." },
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
                OutlinedTextField(value = level, onValueChange = { level = it }, label = { Text("Nivel de las unidades (p. ej. 3A)") }, singleLine = true)
                AppButton(onClick = pickFile, enabled = !saving) { Text("Elegir archivo TXT") }
                Text("…o pega el contenido aquí:", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = pastedTxt,
                    onValueChange = { pastedTxt = it },
                    label = { Text("Texto de la lista de gramática") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 240.dp),
                )
                AppOutlinedButton(onClick = {
                    val snapshot = pastedTxt
                    val chosenLevel = level.trim().ifEmpty { "3A" }
                    scope.launch {
                        try {
                            preview = withContext(Dispatchers.Default) { GrammarTxtParser.parse(snapshot, chosenLevel) }
                            message = null
                        } catch (e: ParseException) {
                            message = e.message
                        }
                    }
                }, enabled = !saving && pastedTxt.isNotBlank()) { Text("Leer texto pegado") }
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
                    message = if (copy(Prompts.importList("(pega tu lista aquí)"))) "Prompt copiado. Reemplaza “(pega tu lista aquí)” con tu lista."
                    else "No se pudo copiar: el portapapeles está ocupado. Prueba otra vez."
                }) { Text("Copiar prompt de importación") }
                OutlinedTextField(
                    value = pasted,
                    onValueChange = { pasted = it },
                    label = { Text("Respuesta JSON del chat") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 240.dp),
                )
                AppButton(onClick = {
                    val snapshot = pasted
                    scope.launch {
                        try {
                            preview = withContext(Dispatchers.Default) { ImportParser.parse(snapshot) }
                            message = null
                        } catch (e: ParseException) {
                            message = e.message
                        }
                    }
                }, enabled = !saving && pasted.isNotBlank()) { Text("Leer respuesta") }
            }
        }

        message?.let { Text(it, color = MaterialTheme.colorScheme.secondary) }

        preview?.let { payload ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Vista previa", style = MaterialTheme.typography.titleMedium)
                    Text("${payload.words.size} palabras · ${payload.grammar.size} puntos de gramática")
                    (payload.words.take(5).map { "${it.baseForm} (${it.type})" } + payload.grammar.take(5).map { it.pattern })
                        .forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    AppButton(onClick = {
                        saving = true
                        scope.launch {
                            try {
                                // En el alcance de la app: si sales de la pantalla antes de que termine, la
                                // lista igual se guarda (antes se cancelaba sin aviso y no entraba nada).
                                val r = container.appScope.async { container.study.import(payload) }.await()
                                message = "Guardado: ${r.wordsAdded} palabras y ${r.grammarAdded} puntos de gramática. ${r.duplicates} repetidos omitidos." +
                                    (if (r.pending > 0) " ${r.pending} no están en el diccionario: quedaron en «Por revisar»." else "")
                                preview = null
                                pasted = ""
                                pastedTxt = ""
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                message = "No se pudo guardar: ${e.message ?: e.javaClass.simpleName}"
                            } finally {
                                saving = false
                            }
                        }
                    }, enabled = !saving) { Text(if (saving) "Guardando…" else "Guardar") }
                }
            }
        }
    }
}
