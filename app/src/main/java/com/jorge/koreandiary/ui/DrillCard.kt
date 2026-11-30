package com.jorge.koreandiary.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.conversation.DrillItem
import com.jorge.koreandiary.conversation.DrillResult

/** Práctica en voz alta de las correcciones, una por una (conversación y workbook). */
data class DrillState(
    val items: List<DrillItem>,
    val index: Int = 0,
    val listening: Boolean = false,
    val heard: String = "",
    val result: DrillResult? = null,
    val error: String? = null,
    /** Índices que ya dijiste bien (cuentan una vez aunque repitas). */
    val passed: Set<Int> = emptySet(),
) {
    val current get() = items.getOrNull(index)
}

/** Una corrección a la vez: escucharla, decirla y ver si se entendió bien. */
@Composable
internal fun DrillCard(
    d: DrillState,
    onClose: () -> Unit,
    onHear: () -> Unit,
    onListen: () -> Unit,
    onNext: () -> Unit,
) {
    val item = d.current ?: return
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.surfaceContainer,
        contentColor = scheme.onSurface,
        modifier = Modifier.fillMaxWidth().border(1.dp, scheme.outline),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Práctica ${d.index + 1}/${d.items.size}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                AppTextButton(onClick = onClose) { Text("Terminar") }
            }
            if (item.natural) Text("MÁS NATURAL", style = MaterialTheme.typography.labelSmall, color = scheme.secondary)
            Text(item.target, style = MaterialTheme.typography.headlineSmall)
            if (item.original.isNotBlank()) {
                Text(
                    if (item.natural) "Dijiste: ${item.original}" else "${item.original} → ${item.fix}",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            if (item.explanation.isNotBlank()) Text(item.explanation, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AppOutlinedButton(onClick = onHear) { Text("Escuchar") }
                AppButton(onClick = onListen, modifier = Modifier.weight(1f)) {
                    Text(if (d.listening) "Escuchando… (toca para parar)" else "Decir")
                }
            }
            if (d.heard.isNotBlank()) Text("Entendí: ${d.heard}", style = MaterialTheme.typography.bodyMedium)
            when (d.result) {
                DrillResult.OK -> Text("✓ ¡Bien dicho!", color = scheme.primary, fontWeight = FontWeight.SemiBold)
                DrillResult.MISSING_FIX -> Text("Casi: no escuché «${item.fix}». Dila otra vez fijándote en esa parte.", color = scheme.error)
                DrillResult.DIFFERENT -> Text("Sonó distinto. Escúchala y vuelve a intentarlo.", color = scheme.error)
                null -> Unit
            }
            d.error?.let { Text(it, color = scheme.error, style = MaterialTheme.typography.bodySmall) }
            Text(
                "Esto confirma que dijiste las palabras correctas, no evalúa tu pronunciación.",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
            AppOutlinedButton(onClick = onNext, modifier = Modifier.fillMaxWidth()) {
                Text(if (d.index + 1 < d.items.size) (if (d.result == DrillResult.OK) "Siguiente" else "Saltar") else "Terminar práctica")
            }
        }
    }
}
