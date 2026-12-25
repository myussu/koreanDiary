package com.jorge.koreandiary.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.data.MissingSpanish

/** Las palabras que solo tienen el inglés de Anki, con lo que diría cada una: eliges a cuáles ponerles el español (D-29). */
@Composable
internal fun MissingSpanishDialog(words: List<MissingSpanish>, onAdd: (List<MissingSpanish>) -> Unit, onDismiss: () -> Unit) {
    var skipped by remember { mutableStateOf(emptySet<Long>()) }
    val chosen = words.filter { it.id !in skipped }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Agregar el español") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Estas palabras solo tienen el inglés de tu tarjeta. El español sale del diccionario, del significado que dice lo mismo. " +
                        "Desmarca las que no te convenzan: quedan como están.",
                    style = MaterialTheme.typography.bodySmall,
                )
                LazyColumn(Modifier.heightIn(max = 360.dp).testTag("estudio_espanol_lista")) {
                    items(words, key = { it.id }) { w ->
                        val toggle = { skipped = if (w.id in skipped) skipped - w.id else skipped + w.id }
                        Row(
                            Modifier.fillMaxWidth().clickable(onClick = toggle).padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = w.id !in skipped, onCheckedChange = { toggle() })
                            Column(Modifier.weight(1f)) {
                                Text(w.form, style = MaterialTheme.typography.bodyLarge)
                                Text(w.both, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            AppButton(onClick = { onAdd(chosen) }, enabled = chosen.isNotEmpty(), modifier = Modifier.testTag("estudio_espanol_agregar")) {
                Text("Agregar a ${chosen.size}")
            }
        },
        dismissButton = { AppTextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
