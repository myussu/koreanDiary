package com.jorge.koreandiary.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.anki.AnkiCardInfo
import com.jorge.koreandiary.anki.AnkiImportWord
import com.jorge.koreandiary.anki.AnkiSnapshot
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.MemoryState
import com.jorge.koreandiary.data.db.Word
import java.text.DateFormat
import java.util.Date

/** Filtro rápido de Vocabulario por estado en Anki (solo mazos propios de `Coreano`, sin Evita). */
internal enum class WordAnkiFilter(val label: String) {
    ALL("Anki: todas"),
    NOT_IN_ANKI("Sin Anki"),
    IN_ANKI("En Anki"),
    MATURE_UNUSED("Maduras sin usar"),
    NEW("Nueva"),
    LEARNING("En repaso"),
    MATURE("Madura"),
}

/**
 * Panel principal de Anki en Estudio › Resumen: muestra cobertura de tus mazos propios dentro de
 * `Coreano` (excluyendo `Evita`), maduras sin producir en el diario, mazo destino configurable y
 * botón manual para actualizar etapas y traer palabras nuevas.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StudyAnkiCard(
    words: List<Word>,
    stateMap: Map<Pair<String, Long>, MemoryState>,
    snapshot: AnkiSnapshot?,
    pendingImport: List<AnkiImportWord>,
    /** Cuántas palabras tienen solo el inglés de su tarjeta y se les puede agregar el español. */
    missingSpanish: Int,
    targetDeck: String,
    defaultDeck: String,
    sourceLabel: String,
    needsPermission: Boolean,
    busy: Boolean,
    note: String?,
    /** Lo abierto en Anki no parece tu colección ([com.jorge.koreandiary.anki.AnkiRefreshResult.otherCollection]): solo si tú lo dices se usa. */
    otherCollection: Boolean,
    onRequestPermission: () -> Unit,
    onRefresh: () -> Unit,
    onAcceptOther: () -> Unit,
    onImportNew: () -> Unit,
    onAddSpanish: () -> Unit,
    onSaveDeck: (String) -> Unit,
    onOpenFilter: (WordAnkiFilter) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var editingDeck by rememberSaveable { mutableStateOf(false) }

    val cards = snapshot?.cards.orEmpty()
    val inAnkiWords = words.filter { it.baseForm in cards }
    val missingInAnki = words.size - inAnkiWords.size
    val matureCount = inAnkiWords.count { cards[it.baseForm]?.stage == AnkiStage.MATURE }
    val learningCount = inAnkiWords.count { cards[it.baseForm]?.stage == AnkiStage.LEARNING }
    val newCount = inAnkiWords.count { cards[it.baseForm]?.stage == AnkiStage.NEW }
    val matureUnused = inAnkiWords.count { w ->
        cards[w.baseForm]?.stage == AnkiStage.MATURE && stateMap[ItemType.WORD to w.id] == null
    }
    val subdecks = snapshot?.subdeckCounts().orEmpty()

    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, scheme.outlineVariant)
            .padding(12.dp)
            .testTag("estudio_anki_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "ANKI · COREANO (PROPIOS + EVITA MADURAS)",
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            snapshot?.updatedAt?.takeIf { it > 0L }?.let { ts ->
                Text(
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ts)),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }

        if (snapshot == null) {
            Text(
                "Sin lectura de Anki todavía. Cuenta tus mazos propios de «Coreano» y solo las palabras maduras de Evita (≥ 21 días). Pulsa «Actualizar Anki» en la PC con Anki abierto para ver tus etapas y sincronizarlo al celular.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                AnkiStatTile(
                    title = "En Anki",
                    value = inAnkiWords.size,
                    subtitle = "$matureCount mad. · $learningCount rep. · $newCount nva.",
                    highlight = false,
                    modifier = Modifier.weight(1f),
                    onClick = { onOpenFilter(WordAnkiFilter.IN_ANKI) },
                )
                AnkiStatTile(
                    title = "Sin Anki",
                    value = missingInAnki,
                    subtitle = "de ${words.size} en Estudio",
                    highlight = missingInAnki > 0,
                    modifier = Modifier.weight(1f),
                    onClick = { onOpenFilter(WordAnkiFilter.NOT_IN_ANKI) },
                )
            }

            if (matureUnused > 0) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(scheme.surfaceContainerHigh)
                        .clickable { onOpenFilter(WordAnkiFilter.MATURE_UNUSED) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "$matureUnused ${if (matureUnused == 1) "palabra madura" else "palabras maduras"} en Anki sin usar en el diario",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "Ya las reconoces al leer: toca para verlas y llevarlas a producción.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Text("Ver ›", style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                }
            }

            if (subdecks.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    subdecks.forEach { (deck, count) ->
                        Text(
                            "$deck: $count",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier
                                .border(1.dp, scheme.outlineVariant)
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        }

        // Mazo destino configurable (por defecto Coreano::<nivel>::Words, editable a cualquier submazo).
        if (editingDeck) {
            var draft by rememberSaveable(targetDeck) { mutableStateOf(targetDeck) }
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text("Mazo destino al mandar palabras") },
                placeholder = { Text(defaultDeck) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Vacío usa $defaultDeck. Usa «::» para submazos (p. ej. Coreano::MiMazo::Words).",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AppButton(onClick = { onSaveDeck(draft); editingDeck = false }) { Text("Guardar mazo") }
                AppTextButton(onClick = { editingDeck = false }) { Text("Cancelar") }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Destino al enviar: $targetDeck", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                AppTextButton(onClick = { editingDeck = true }) { Text("Cambiar mazo") }
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (needsPermission) {
                AppButton(onClick = onRequestPermission, enabled = !busy) { Text("Dar permiso a AnkiDroid") }
            }
            AppOutlinedButton(onClick = onRefresh, enabled = !busy, modifier = Modifier.testTag("estudio_anki_actualizar")) {
                Text(if (busy) "Consultando $sourceLabel…" else "Actualizar Anki")
            }
            if (pendingImport.isNotEmpty()) {
                AppButton(onClick = onImportNew, enabled = !busy, modifier = Modifier.testTag("estudio_anki_traer")) {
                    Text("Traer ${pendingImport.size} nuevas de Anki")
                }
            }
            if (missingSpanish > 0) {
                AppOutlinedButton(onClick = onAddSpanish, enabled = !busy, modifier = Modifier.testTag("estudio_anki_espanol")) {
                    Text("Agregar el español a $missingSpanish")
                }
            }
        }

        note?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.secondary)
        }
        if (otherCollection) {
            AppTextButton(onClick = onAcceptOther, enabled = !busy, modifier = Modifier.testTag("estudio_anki_usar_otra")) {
                Text("Usar lo que hay en Anki")
            }
        }
    }
}

@Composable
private fun AnkiStatTile(
    title: String,
    value: Int,
    subtitle: String,
    highlight: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .border(1.dp, scheme.outlineVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        Text(
            "$value",
            style = MaterialTheme.typography.titleLarge,
            color = if (highlight) scheme.secondary else scheme.onSurface,
        )
        Text(subtitle, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
    }
}

/** Etiqueta compacta del estado en Anki para filas y detalle de Vocabulario. */
@Composable
internal fun AnkiBadge(info: AnkiCardInfo?, hasSnapshot: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (label, color) = when {
        info != null -> when (info.stage) {
            AnkiStage.MATURE -> "Anki · ${info.deck} · Madura" to scheme.tertiary
            AnkiStage.LEARNING -> "Anki · ${info.deck} · En repaso" to scheme.primary
            AnkiStage.NEW -> "Anki · ${info.deck} · Nueva" to scheme.onSurfaceVariant
        }
        hasSnapshot -> "Sin Anki" to scheme.secondary
        else -> return
    }
    Text(
        label,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier = modifier
            .border(1.dp, color.copy(alpha = 0.45f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** AnkiDroid no tiene los tipos de nota [names] de Maru: crearlos o esperar a que lleguen de la PC lo decides tú. */
@Composable
internal fun MissingAnkiTypesDialog(names: List<String>, onCreate: () -> Unit, onSync: (() -> Unit)?, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Falta el formato de Maru en AnkiDroid") },
        text = {
            Text(
                "AnkiDroid no tiene ${names.joinToString(" ni ") { "«$it»" }}. Si lo usas en la PC con Maru, sincroniza AnkiDroid para que llegue y vuelve a enviar: " +
                    "así no queda repetido. Si nunca lo usaste, se crea aquí igual al de Maru."
            )
        },
        confirmButton = { AppButton(onClick = onCreate) { Text("Crearlo y enviar") } },
        dismissButton = {
            Row {
                if (onSync != null) AppTextButton(onClick = { onDismiss(); onSync() }) { Text("Sincronizar") }
                AppTextButton(onClick = onDismiss) { Text("Cancelar") }
            }
        },
    )
}
