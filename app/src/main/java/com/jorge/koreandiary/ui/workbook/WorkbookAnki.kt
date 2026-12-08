package com.jorge.koreandiary.ui.workbook

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jorge.koreandiary.anki.SentenceOrigin
import com.jorge.koreandiary.anki.SentenceProposal
import com.jorge.koreandiary.anki.WordProposal
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.ui.AppButton
import com.jorge.koreandiary.ui.AppOutlinedButton
import com.jorge.koreandiary.ui.AppTextButton

/**
 * «Tarjetas para Anki»: las palabras de la página (con la oración donde aparecen) y las oraciones (tus respuestas
 * corregidas; las respuestas modelo y los ejemplos de las pistas, si los quieres), en el formato de Maru y con
 * audio. Se mandan a AnkiDroid, que las sube a AnkiWeb al sincronizar.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AnkiSection(
    state: AnkiState,
    reviewed: Boolean,
    hasExercises: Boolean,
    /** Pistas leídas antes de las tarjetas: les falta el inglés y las oraciones de las palabras. */
    staleHints: Boolean,
    /** Revisión de antes de las tarjetas: las respuestas no traen su traducción. */
    staleReview: Boolean,
    enabled: Boolean,
    message: String?,
    onDismissMessage: () -> Unit,
    onToggle: (String) -> Unit,
    onEditSentence: (String, String, String, String) -> Unit,
    onResetSentence: (String, String) -> Unit,
    onAddWord: (String, Boolean) -> Unit,
    onDismissManualWarning: () -> Unit,
    onRereadHints: () -> Unit,
    onRereview: () -> Unit,
    onPermission: () -> Unit,
    onSend: () -> Unit,
    onSync: () -> Unit,
    onDecks: (String, String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var editingDecks by rememberSaveable { mutableStateOf(false) }
    var showHintExamples by rememberSaveable { mutableStateOf(false) }
    var editingKey by rememberSaveable { mutableStateOf<String?>(null) }
    val busy = state.sending != null || !enabled

    val editingProposal = editingKey?.let { k -> state.sentences.firstOrNull { WorkbookCards.key(it.card) == k } }
    editingProposal?.let { proposal ->
        val currentKey = WorkbookCards.key(proposal.card)
        var sentenceText by rememberSaveable(proposal.rawKey, currentKey, proposal.card.translation) { mutableStateOf(proposal.card.sentence) }
        var translationText by rememberSaveable(proposal.rawKey, currentKey, proposal.card.translation) { mutableStateOf(proposal.card.translation) }
        AlertDialog(
            onDismissRequest = { editingKey = null },
            title = { Text("Editar oración") },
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
                    onClick = {
                        onEditSentence(proposal.rawKey, currentKey, sentenceText, translationText)
                        editingKey = null
                    },
                    enabled = sentenceText.isNotBlank(),
                ) { Text("Guardar") }
            },
            dismissButton = {
                Row {
                    if (proposal.edited) {
                        AppTextButton(onClick = { onResetSentence(proposal.rawKey, currentKey); editingKey = null }) {
                            Text("Restablecer")
                        }
                    }
                    AppTextButton(onClick = { editingKey = null }) { Text("Cancelar") }
                }
            },
        )
    }
    Column(
        Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "Palabras de la página con la oración donde aparecen y oraciones para entender la gramática, " +
                "en el formato de Maru y con audio. Van a tu AnkiDroid.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        if (!state.ready) {
            Text("Armando las tarjetas…", style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        if (!state.installed) {
            Text(
                "Instala AnkiDroid en este celular para mandarlas a tu mazo.",
                style = MaterialTheme.typography.bodyMedium,
            )
            return@Column
        }
        if (staleHints || staleReview) {
            Text(
                "Esta página se leyó antes de las tarjetas para Anki: le falta el inglés (significados, oraciones de la página y " +
                    "traducciones). Cada botón es un pedido a la IA con la misma foto.",
                style = MaterialTheme.typography.bodySmall,
            )
            // Uno debajo del otro: juntos no caben en un celular angosto.
            if (staleHints) AppOutlinedButton(onClick = onRereadHints, enabled = !busy) { Text("Pedir pistas otra vez") }
            if (staleReview) AppOutlinedButton(onClick = onRereview, enabled = !busy) { Text("Revisar otra vez") }
        }

        // Los mazos: los de tu nivel, o los que elijas.
        if (editingDecks) {
            var words by rememberSaveable(state.wordDeck) { mutableStateOf(state.wordDeck) }
            var sentences by rememberSaveable(state.sentenceDeck) { mutableStateOf(state.sentenceDeck) }
            OutlinedTextField(words, { words = it }, label = { Text("Mazo de las palabras") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(sentences, { sentences = it }, label = { Text("Mazo de las oraciones") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text(
                "Vacío = el de tu nivel. «::» arma submazos, como en Anki.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AppButton(onClick = { onDecks(words, sentences); editingDecks = false }) { Text("Guardar") }
                AppTextButton(onClick = { editingDecks = false }) { Text("Cancelar") }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("MAZOS", style = MaterialTheme.typography.labelMedium)
                    Text(state.wordDeck, style = MaterialTheme.typography.bodySmall)
                    Text(state.sentenceDeck, style = MaterialTheme.typography.bodySmall)
                }
                AppTextButton(onClick = { editingDecks = true }, enabled = !busy) { Text("Cambiar") }
            }
        }

        Text("PALABRAS", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
        state.words.forEach { p ->
            val key = WorkbookCards.key(p.card)
            WordRow(p, checked = key in state.selected, inAnki = key in state.inAnki, enabled = !busy) { onToggle(key) }
        }
        // Lo que la página no trajo (los verbos y adjetivos de un recuadro, como 강하다): lo agregas tú.
        var manual by rememberSaveable { mutableStateOf("") }
        Text(
            "¿Falta una palabra? Escríbela (강하다): sale del diccionario, con la oración de la página que la usa.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = manual,
                onValueChange = { manual = it },
                label = { Text("Agregar una palabra") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            AppOutlinedButton(
                onClick = {
                    onAddWord(manual, false)
                    manual = ""
                },
                enabled = !busy && state.adding == null && manual.isNotBlank(),
            ) { Text("Agregar") }
        }
        state.manualWarning?.let { warn ->
            Column(
                Modifier.fillMaxWidth().border(1.dp, scheme.error).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "«${warn.form}» no aparece en el diccionario 한국어기초사전 ni en el estándar. Verifica la escritura antes de crear una tarjeta en Anki.",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.error,
                )
                val candidates = (warn.baseFormSuggestions + warn.soundSuggestions.map { it.entry.form }).distinct()
                if (candidates.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        candidates.forEach { suggested ->
                            AppButton(onClick = { onAddWord(suggested, false) }, enabled = !busy) { Text("Usar «$suggested»") }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppTextButton(onClick = { onAddWord(warn.form, true) }, enabled = !busy) { Text("Agregar «${warn.form}» igual") }
                    AppTextButton(onClick = onDismissManualWarning, enabled = !busy) { Text("Cancelar") }
                }
            }
        }
        state.adding?.let {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = scheme.primary, trackColor = scheme.surfaceContainerHighest)
            Text(it, style = MaterialTheme.typography.bodySmall)
        }

        val (hintExamples, mainSentences) = state.sentences.partition { it.origin == SentenceOrigin.HINT }
        if (state.sentences.isNotEmpty()) {
            Text("ORACIONES", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
        }
        mainSentences.forEach { p ->
            val key = WorkbookCards.key(p.card)
            SentenceRow(p, checked = key in state.selected, inAnki = key in state.inAnki, enabled = !busy, onToggle = { onToggle(key) }, onEdit = { editingKey = key })
        }
        if (hasExercises && !reviewed) {
            Text(
                "Tus respuestas, ya corregidas, se suman aquí cuando las revises.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        if (hintExamples.isNotEmpty()) {
            AppTextButton(onClick = { showHintExamples = !showHintExamples }) {
                Text(if (showHintExamples) "Ocultar los ejemplos de las pistas" else "Ejemplos de las pistas (${hintExamples.size})")
            }
            // Los marcados se ven aunque la lista esté cerrada: no se manda nada que no se vea.
            hintExamples.filter { showHintExamples || WorkbookCards.key(it.card) in state.selected }.forEach { p ->
                val key = WorkbookCards.key(p.card)
                SentenceRow(p, checked = key in state.selected, inAnki = key in state.inAnki, enabled = !busy, onToggle = { onToggle(key) }, onEdit = { editingKey = key })
            }
        }

        state.sending?.let {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = scheme.primary, trackColor = scheme.surfaceContainerHighest)
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        if (!message.isNullOrBlank()) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant).clickable { onDismissMessage() }.padding(10.dp),
            )
        }
        if (!state.permitted) {
            Text(
                "La app necesita permiso para escribir en AnkiDroid.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            AppButton(onClick = onPermission, enabled = !busy) { Text("Permitir acceso a AnkiDroid") }
        } else {
            val n = state.toSend
            AppButton(onClick = onSend, enabled = !busy && n > 0) {
                Text(
                    when (n) {
                        0 -> "Enviar a Anki"
                        1 -> "Enviar 1 a Anki"
                        else -> "Enviar $n a Anki"
                    }
                )
            }
        }
        if (state.sent) {
            Text(
                "Para verlas en la PC, AnkiDroid tiene que sincronizar con AnkiWeb.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            AppOutlinedButton(onClick = onSync, enabled = state.sending == null) { Text("Sincronizar AnkiDroid") }
        }
    }
}

@Composable
private fun WordRow(p: WordProposal, checked: Boolean, inAnki: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val card = p.card
    CheckRow(checked = checked || inAnki, enabled = enabled && !inAnki, onToggle = onToggle) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(card.word, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            val tags = listOf(card.pos, card.level).filter { it.isNotBlank() }.joinToString(" · ")
            if (tags.isNotEmpty()) Text(tags, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
        val meaning = listOf(card.meaningEn, card.meaningEs).filter { it.isNotBlank() }.joinToString(" · ")
        if (meaning.isNotEmpty()) Text(meaning, style = MaterialTheme.typography.bodySmall)
        if (card.usage.isNotBlank()) Text(card.usage, style = MaterialTheme.typography.bodySmall, color = scheme.primary)
        if (card.sentence.isNotBlank()) Text(highlight(card.sentence, card.surface, scheme.primary), fontSize = 15.sp)
        if (card.sentence.isNotBlank() && card.translation.isNotBlank()) {
            Text(card.translation, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        if (!p.verified && !inAnki) {
            Text(
                "No aparece en el diccionario: verifica que esté bien escrita antes de marcarla.",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.error,
            )
        }
        if (inAnki) Text("ya en Anki", style = MaterialTheme.typography.labelSmall, color = scheme.secondary)
    }
}

@Composable
private fun SentenceRow(
    p: SentenceProposal,
    checked: Boolean,
    inAnki: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Row(
            Modifier.weight(1f)
                .toggleable(value = checked || inAnki, enabled = enabled && !inAnki, role = Role.Checkbox) { onToggle() }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Checkbox(checked = checked || inAnki, onCheckedChange = null, enabled = enabled && !inAnki)
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text(p.card.sentence, fontSize = 16.sp)
                if (p.card.translation.isNotBlank()) {
                    Text(p.card.translation, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                val grammarHeads = p.card.grammar.map { it.head.trim() }.filter { it.isNotEmpty() }.distinct()
                if (grammarHeads.isNotEmpty()) {
                    Text(
                        "Gramática: ${grammarHeads.joinToString(" · ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.primary,
                    )
                }
                val meta = listOfNotNull(
                    p.origin.label,
                    if (p.edited) "editada" else null,
                    if (inAnki) "ya en Anki" else null,
                ).joinToString(" · ")
                Text(
                    meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (inAnki) scheme.secondary else scheme.onSurfaceVariant,
                )
            }
        }
        if (!inAnki) {
            AppTextButton(onClick = onEdit, enabled = enabled) { Text("Editar") }
        }
    }
}

@Composable
private fun CheckRow(checked: Boolean, enabled: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox) { onToggle() }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Column(Modifier.weight(1f).padding(start = 8.dp)) { content() }
    }
}

/** La oración con la palabra resaltada, como queda en la tarjeta. */
private fun highlight(sentence: String, surface: String, color: Color): AnnotatedString = buildAnnotatedString {
    val at = if (surface.isBlank()) -1 else sentence.indexOf(surface)
    if (at < 0) {
        append(sentence)
        return@buildAnnotatedString
    }
    append(sentence.substring(0, at))
    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = color)) { append(surface) }
    append(sentence.substring(at + surface.length))
}
