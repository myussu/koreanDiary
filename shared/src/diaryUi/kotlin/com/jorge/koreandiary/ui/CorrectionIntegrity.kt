package com.jorge.koreandiary.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.dictionary.DictionaryLookup
import com.jorge.koreandiary.dictionary.LexicalIntegrity
import com.jorge.koreandiary.dictionary.SentenceBreakdown
import com.jorge.koreandiary.dictionary.SentenceLemmas
import com.jorge.koreandiary.dictionary.WordLookupResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Una palabra o una gramática que no está ni en el diccionario ni en el estándar. */
@Composable
fun UnverifiedBadge() {
    val scheme = MaterialTheme.colorScheme
    Text(
        "No en dicc.",
        style = MaterialTheme.typography.labelSmall,
        color = scheme.error,
        modifier = Modifier
            .border(1.dp, scheme.error.copy(alpha = 0.6f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

private val TOKEN_SPACES = Regex("(?<=\\s)|(?=\\s)")
private val WORD_CLEAN_EDGE = Regex("^[^가-힣0-9A-Za-z]+|[^가-힣0-9A-Za-z]+$")

private fun AnnotatedString.Builder.appendTappableKorean(
    text: String,
    linkStyle: SpanStyle,
    onWord: (String) -> Unit,
) {
    text.split(TOKEN_SPACES).forEach { token ->
        if (token.any { it in '가'..'힣' }) {
            val link = LinkAnnotation.Clickable(
                tag = token,
                styles = TextLinkStyles(linkStyle),
                linkInteractionListener = LinkInteractionListener { onWord(token) },
            )
            withLink(link) { append(token) }
        } else {
            pushStyle(linkStyle)
            append(token)
            pop()
        }
    }
}

/** Texto coreano donde cada palabra con hangul es tocable para consultarla en el diccionario local. */
@Composable
fun TappableKoreanText(
    text: String,
    onWord: (String) -> Unit,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextUnit.Unspecified,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    style: TextStyle = LocalTextStyle.current,
) {
    val current by rememberUpdatedState(onWord)
    val linkColor = if (color != Color.Unspecified) color else LocalContentColor.current
    val annotated = remember(text, linkColor, fontWeight) {
        buildAnnotatedString {
            appendTappableKorean(text, SpanStyle(color = linkColor, fontWeight = fontWeight)) { current(it) }
        }
    }
    Text(annotated, modifier = modifier, fontSize = fontSize, color = color, fontWeight = fontWeight, style = style)
}

/**
 * Línea «original → sugerencia» (o «original · si querías: sugerencia») donde las palabras coreanas de la
 * sugerencia se pueden tocar para contrastarlas contra el 한국어기초사전 sin gastar IA.
 */
@Composable
fun CorrectionChangeText(
    original: String,
    separator: String,
    suggestion: String,
    originalColor: Color,
    suggestionColor: Color,
    strikeOriginal: Boolean,
    onWord: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val current by rememberUpdatedState(onWord)
    val annotated = remember(original, separator, suggestion, originalColor, suggestionColor, strikeOriginal, scheme.onSurfaceVariant) {
        buildAnnotatedString {
            pushStyle(
                SpanStyle(
                    color = originalColor,
                    textDecoration = if (strikeOriginal) TextDecoration.LineThrough else TextDecoration.None,
                )
            )
            append(original)
            pop()
            pushStyle(SpanStyle(color = scheme.onSurfaceVariant))
            append(separator)
            pop()
            appendTappableKorean(
                suggestion,
                SpanStyle(color = suggestionColor, fontWeight = FontWeight.SemiBold),
            ) { current(it) }
        }
    }
    Text(annotated, modifier = modifier)
}

/**
 * Contraste local silencioso de una corrección o sugerencia de la IA contra el 한국어기초사전 (sin IA ni
 * red, y sin cargar Kiwi si no está ya en memoria). Solo muestra un aviso discreto si encuentra alguna
 * palabra coreana que no existe en el diccionario local.
 */
@Composable
fun CorrectionIntegrityNote(
    text: String,
    container: AppContainer,
    onInspectWord: ((word: String, sentence: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val audit by produceState<LexicalIntegrity.SentenceAudit?>(null, text) {
        value = if (text.isBlank()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                LexicalIntegrity.auditSentence(
                    sentence = text,
                    dictionary = container.dictionary,
                    catalog = container.catalog,
                    analyzer = container.kiwi.loadedOrNull(),
                    soundAlike = container.soundAlike,
                )
            }
        }
    }
    val unknown = audit?.unknownTokens.orEmpty()
    if (unknown.isEmpty()) return
    val summary = unknown.take(3).joinToString(", ") { tok ->
        val hint = tok.suggestions.firstOrNull()?.entry?.form
        if (hint != null) "«${tok.surface}» (¿«$hint»?)" else "«${tok.surface}»"
    }
    val extra = if (unknown.size > 3) " y ${unknown.size - 3} más" else ""
    val clickable = if (onInspectWord != null) {
        modifier.clickable { onInspectWord(unknown.first().surface, text) }
    } else {
        modifier
    }
    Text(
        "Revisar en diccionario: $summary$extra no aparece en 한국어기초사전.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.error,
        modifier = clickable.testTag("correccion_aviso_diccionario"),
    )
}

private sealed interface OfflineLookupState {
    data object Loading : OfflineLookupState
    data class Dict(val result: WordLookupResult) : OfflineLookupState
    data class Missing(val check: LexicalIntegrity.WordCheck) : OfflineLookupState
    data class Breakdown(val result: SentenceBreakdown.Result) : OfflineLookupState
}

/**
 * Diálogo liviano y 100 % offline para inspeccionar cualquier palabra tocada dentro de una corrección
 * de la IA (Diario / Escenas) directamente contra el 한국어기초사전, con opción de desglosar la oración.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfflineWordLookupDialog(
    initialWord: String,
    sentence: String,
    container: AppContainer,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var currentWord by remember(initialWord, sentence) { mutableStateOf(initialWord) }
    var showBreakdown by remember(initialWord, sentence) { mutableStateOf(false) }

    val lookupState by produceState<OfflineLookupState>(OfflineLookupState.Loading, currentWord, sentence, showBreakdown) {
        value = OfflineLookupState.Loading
        value = withContext(Dispatchers.Default) {
            val analyzer = container.kiwi.loadedOrNull()
            if (showBreakdown) {
                OfflineLookupState.Breakdown(SentenceBreakdown.of(container.dictionary, sentence, analyzer))
            } else {
                val clean = currentWord.trim().replace(WORD_CLEAN_EDGE, "")
                val tokens = sentence.split(Regex("\\s+")).map { it.replace(WORD_CLEAN_EDGE, "") }
                val previous = tokens.indexOf(clean).takeIf { it > 0 }?.let { tokens[it - 1] }
                val preferred = analyzer?.let { a ->
                    runCatching { SentenceLemmas.lemmaOfWord(a, container.dictionary, sentence, clean) }.getOrNull()
                }
                val dict = if (clean.isNotEmpty()) {
                    runCatching { DictionaryLookup.lookup(container.dictionary, clean, previous, preferred = preferred) }.getOrNull()
                } else {
                    null
                }
                if (dict != null) {
                    OfflineLookupState.Dict(dict)
                } else {
                    OfflineLookupState.Missing(
                        LexicalIntegrity.checkWord(clean.ifEmpty { currentWord.trim() }, container.dictionary, container.catalog, container.soundAlike),
                    )
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { AppTextButton(onClick = onDismiss) { Text("Cerrar") } },
        dismissButton = if (!showBreakdown && sentence.isNotBlank()) {
            { AppTextButton(onClick = { showBreakdown = true }) { Text("Desglosar oración") } }
        } else {
            null
        },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (val s = lookupState) {
                    OfflineLookupState.Loading -> {
                        Text("Buscando en el diccionario…", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                    is OfflineLookupState.Dict -> {
                        val r = s.result
                        val base = r.forms.first()
                        Text(
                            if (base != r.written) "${r.written} → $base" else r.written,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        DictionaryEntries(r)
                    }
                    is OfflineLookupState.Missing -> {
                        Text(
                            "«${s.check.form}»",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "No aparece en el diccionario 한국어기초사전 ni en el estándar. Puede ser un nombre propio, una palabra inventada o un error en la corrección de la IA.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.error,
                        )
                        val candidates = (s.check.baseFormSuggestions + s.check.soundSuggestions.map { it.entry.form }).distinct()
                        if (candidates.isNotEmpty()) {
                            Text("Palabras parecidas en el diccionario:", style = MaterialTheme.typography.labelMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                candidates.forEach { form ->
                                    AppOutlinedButton(onClick = { currentWord = form; showBreakdown = false }) { Text(form) }
                                }
                            }
                        }
                    }
                    is OfflineLookupState.Breakdown -> BreakdownView(s.result)
                }
            }
        },
    )
}
