package com.jorge.koreandiary.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.anki.AnkiCase
import com.jorge.koreandiary.anki.WordCard

/**
 * Una palabra que Anki ya tiene con otro significado, o que es otra que solo se escribe igual (D-24): qué dice tu tarjeta y
 * los dos botones, primero el que corresponde. [case] en null: no le falta nada. [note]: en qué va o cómo terminó lo que
 * pediste con ellos. [onPut]: con `true`, en una tarjeta aparte.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnkiCaseActions(case: AnkiCase?, card: WordCard, note: String?, enabled: Boolean, onPut: (apart: Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    if (case != null) {
        Text(
            when (case.kind) {
                AnkiCase.Kind.MEANING -> "En Anki la tienes como «${case.note.label}». Aquí significa otra cosa."
                AnkiCase.Kind.WORD -> "En Anki tienes otra palabra que se escribe igual: «${case.note.label}»."
            },
            style = MaterialTheme.typography.bodySmall,
            color = scheme.secondary,
        )
        // Sin una oración por delante no habría cómo saber cuál de las dos tarjetas es.
        val ways = listOf(false to "Agregar a mi tarjeta", true to "Hacer otra tarjeta").filter { (apart, _) -> !apart || card.sentence.isNotBlank() }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            (if (case.kind == AnkiCase.Kind.WORD) ways.reversed() else ways).forEachIndexed { i, (apart, label) ->
                if (i == 0) AppOutlinedButton(onClick = { onPut(apart) }, enabled = enabled) { Text(label) }
                else AppTextButton(onClick = { onPut(apart) }, enabled = enabled) { Text(label) }
            }
        }
    }
    if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = scheme.secondary)
}
