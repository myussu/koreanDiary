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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.anki.AnkiCase
import com.jorge.koreandiary.anki.SentenceOrigin
import com.jorge.koreandiary.anki.SentenceProposal
import com.jorge.koreandiary.anki.WordProposal
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.ui.AnkiCaseActions
import com.jorge.koreandiary.ui.AppButton
import com.jorge.koreandiary.ui.AppOutlinedButton
import com.jorge.koreandiary.ui.AppTextButton
import com.jorge.koreandiary.ui.CorrectionIntegrityNote
import com.jorge.koreandiary.ui.MissingAnalyzerNote
import com.jorge.koreandiary.ui.SpeakButton
import com.jorge.koreandiary.voice.KoreanSpeech

/**
 * «Tarjetas para Anki»: las palabras de la página (con la oración donde aparecen) y las oraciones (tus respuestas
 * corregidas; las respuestas modelo y los ejemplos de las pistas, si los quieres), en el formato de Maru y con
 * audio. Se mandan a AnkiDroid, que las sube a AnkiWeb al sincronizar.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AnkiSection(
    container: AppContainer,
    voice: KoreanSpeech,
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
    onSelectAll: (words: Boolean, selectAll: Boolean) -> Unit,
    onEditWord: (key: String, english: String, spanish: String, sentence: String, translation: String) -> Unit,
    onResetWord: (String) -> Unit,
    onRemoveManualWord: (String) -> Unit,
    onEditSentence: (String, String, String, String) -> Unit,
    onResetSentence: (String, String) -> Unit,
    onAddWord: (String, Boolean) -> Unit,
    onDismissManualWarning: () -> Unit,
    onWordLookup: (String, String?, Int) -> Unit,
    onRereadHints: () -> Unit,
    onRereview: () -> Unit,
    onPermission: () -> Unit,
    onSend: () -> Unit,
    onSync: () -> Unit,
    onDecks: (String, String) -> Unit,
    /** Los botones de una palabra que Anki tiene con otro significado: su clave y si va en una tarjeta aparte. */
    onPut: (key: String, apart: Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var editingDecks by rememberSaveable { mutableStateOf(false) }
    var showHintExamples by rememberSaveable { mutableStateOf(false) }
    var editingKey by rememberSaveable { mutableStateOf<String?>(null) }
    var editingWordKey by rememberSaveable { mutableStateOf<String?>(null) }
    val busy = state.sending != null || !enabled

    val editingWordProposal = editingWordKey?.let { k -> state.words.firstOrNull { WorkbookCards.key(it.card) == k } }
    editingWordProposal?.let { proposal ->
        val wordKey = WorkbookCards.key(proposal.card)
        var englishText by rememberSaveable(wordKey, proposal.card.meaningEn) { mutableStateOf(proposal.card.meaningEn) }
        var spanishText by rememberSaveable(wordKey, proposal.card.meaningEs) { mutableStateOf(proposal.card.meaningEs) }
        var sentenceText by rememberSaveable(wordKey, proposal.card.sentence) { mutableStateOf(proposal.card.sentence) }
        var translationText by rememberSaveable(wordKey, proposal.card.translation) { mutableStateOf(proposal.card.translation) }
        AlertDialog(
            onDismissRequest = { editingWordKey = null },
            title = { Text("Editar «${proposal.card.word}»") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = englishText,
                        onValueChange = { englishText = it },
                        label = { Text("Significado en inglés") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = spanishText,
                        onValueChange = { spanishText = it },
                        label = { Text("Significado en español") },
                        supportingText = if (proposal.meaningByAi) ({ Text("Según la IA: no coincide con los del diccionario.") }) else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = sentenceText,
                        onValueChange = { sentenceText = it },
                        label = { Text("Oración de ejemplo (opcional)") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = translationText,
                        onValueChange = { translationText = it },
                        label = { Text("Traducción de la oración al inglés") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                AppButton(
                    onClick = {
                        onEditWord(wordKey, englishText, spanishText, sentenceText, translationText)
                        editingWordKey = null
                    },
                ) { Text("Guardar") }
            },
            dismissButton = {
                Row {
                    if (proposal.edited) {
                        AppTextButton(onClick = { onResetWord(wordKey); editingWordKey = null }) {
                            Text("Restablecer")
                        }
                    }
                    AppTextButton(onClick = { editingWordKey = null }) { Text("Cancelar") }
                }
            },
        )
    }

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

        val pendingVerifiedWordKeys = state.words.filter { it.verified }.map { WorkbookCards.key(it.card) }.filter { it !in state.inAnki }
        val allWordsSelected = pendingVerifiedWordKeys.isNotEmpty() && pendingVerifiedWordKeys.all { it in state.selected }
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("PALABRAS", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            if (pendingVerifiedWordKeys.size >= 2) {
                AppTextButton(
                    onClick = { onSelectAll(true, !allWordsSelected) },
                    enabled = !busy,
                ) { Text(if (allWordsSelected) "Desmarcar todas" else "Marcar todas") }
            }
        }
        state.words.forEach { p ->
            val key = WorkbookCards.key(p.card)
            val isManual = p.card.word in state.manualForms
            WordRow(
                p = p,
                checked = key in state.selected,
                inAnki = key in state.inAnki,
                isManual = isManual,
                enabled = !busy,
                case = state.cases[key],
                caseNote = state.caseNote?.takeIf { it.first == key }?.second,
                onPut = { apart -> onPut(key, apart) },
                onToggle = { onToggle(key) },
                onEdit = { editingWordKey = key },
                onRemove = if (isManual) ({ onRemoveManualWord(p.card.word) }) else null,
                onInspectWord = { onWordLookup(p.card.word, p.card.sentence.ifBlank { null }, 0) },
                onSentenceWord = { w, occ -> onWordLookup(w, p.card.sentence, occ) },
            )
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
            val pendingSentenceKeys = state.sentences.map { WorkbookCards.key(it.card) }.filter { it !in state.inAnki }
            val allSentencesSelected = pendingSentenceKeys.isNotEmpty() && pendingSentenceKeys.all { it in state.selected }
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("ORACIONES", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                if (pendingSentenceKeys.size >= 2) {
                    AppTextButton(
                        onClick = { onSelectAll(false, !allSentencesSelected) },
                        enabled = !busy,
                    ) { Text(if (allSentencesSelected) "Desmarcar todas" else "Marcar todas") }
                }
            }
            MissingAnalyzerNote(container.kiwi)
        }
        mainSentences.forEach { p ->
            val key = WorkbookCards.key(p.card)
            SentenceRow(
                container = container,
                voice = voice,
                p = p,
                checked = key in state.selected,
                inAnki = key in state.inAnki,
                enabled = !busy,
                onToggle = { onToggle(key) },
                onEdit = { editingKey = key },
                onWordLookup = onWordLookup,
            )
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
                SentenceRow(
                    container = container,
                    voice = voice,
                    p = p,
                    checked = key in state.selected,
                    inAnki = key in state.inAnki,
                    enabled = !busy,
                    onToggle = { onToggle(key) },
                    onEdit = { editingKey = key },
                    onWordLookup = onWordLookup,
                )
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordRow(
    p: WordProposal,
    checked: Boolean,
    inAnki: Boolean,
    isManual: Boolean,
    enabled: Boolean,
    /** Está en Anki, pero con otro significado o es otra palabra que se escribe igual (D-24). */
    case: AnkiCase?,
    caseNote: String?,
    onPut: (apart: Boolean) -> Unit,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onRemove: (() -> Unit)?,
    onInspectWord: () -> Unit,
    onSentenceWord: (String, Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val card = p.card
    // Marcada y fija: Anki ya la tiene como está aquí.
    val done = inAnki && case == null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Row(
            Modifier.weight(1f)
                .toggleable(value = checked || done, enabled = enabled && !inAnki, role = Role.Checkbox) { onToggle() }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Checkbox(checked = checked || done, onCheckedChange = null, enabled = enabled && !inAnki)
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        card.word,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable(onClick = onInspectWord),
                    )
                    val tags = listOfNotNull(
                        card.pos.takeIf { it.isNotBlank() },
                        card.level.takeIf { it.isNotBlank() },
                        if (isManual) "manual" else null,
                        if (p.edited) "editada" else null,
                    ).joinToString(" · ")
                    if (tags.isNotEmpty()) Text(tags, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
                val meaning = listOf(card.meaningEn, card.meaningEs).filter { it.isNotBlank() }.joinToString(" · ")
                if (meaning.isNotEmpty()) Text(meaning, style = MaterialTheme.typography.bodySmall)
                if (p.meaningByAi && p.verified && !done) {
                    Text(
                        WorkbookCards.aiMeaningNote(card),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.error,
                    )
                }
                if (card.usage.isNotBlank()) Text(card.usage, style = MaterialTheme.typography.bodySmall, color = scheme.primary)
                if (card.sentence.isNotBlank()) {
                    TappableKorean(
                        text = card.sentence,
                        onWord = onSentenceWord,
                        fontSize = 15.sp,
                        highlight = card.surface,
                        highlightColor = scheme.primary,
                    )
                    if (card.translation.isNotBlank()) {
                        Text(card.translation, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
                if (!p.verified && !inAnki) {
                    Text(
                        "No aparece en el diccionario: verifica que esté bien escrita antes de marcarla.",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.error,
                    )
                }
                if (done) Text("ya en Anki", style = MaterialTheme.typography.labelSmall, color = scheme.secondary)
                AnkiCaseActions(case, card, caseNote, enabled, onPut)
            }
        }
        if (!done) {
            Column(horizontalAlignment = Alignment.End) {
                AppTextButton(onClick = onEdit, enabled = enabled) { Text("Editar") }
                if (onRemove != null && !inAnki) {
                    AppTextButton(onClick = onRemove, enabled = enabled) { Text("Quitar") }
                }
            }
        }
    }
}

@Composable
private fun SentenceRow(
    container: AppContainer,
    voice: KoreanSpeech,
    p: SentenceProposal,
    checked: Boolean,
    inAnki: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onWordLookup: (String, String?, Int) -> Unit,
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
                TappableKorean(p.card.sentence, onWord = { w, occ -> onWordLookup(w, p.card.sentence, occ) }, fontSize = 16.sp)
                CorrectionIntegrityNote(p.card.sentence, container, onInspectWord = { w, s -> onWordLookup(w, s, 0) })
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
        Column(horizontalAlignment = Alignment.End) {
            SpeakButton(p.card.sentence, voice)
            if (!inAnki) {
                AppTextButton(onClick = onEdit, enabled = enabled) { Text("Editar") }
            }
        }
    }
}
