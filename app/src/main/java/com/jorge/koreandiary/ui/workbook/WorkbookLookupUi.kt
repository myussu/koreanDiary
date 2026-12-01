package com.jorge.koreandiary.ui.workbook

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.ui.AppTextButton
import com.jorge.koreandiary.ui.BreakdownView
import com.jorge.koreandiary.ui.DictionaryEntries
import com.jorge.koreandiary.ui.ExplainRetryRow
import com.jorge.koreandiary.ui.ExplanationBody
import com.jorge.koreandiary.ui.GrammarActions
import com.jorge.koreandiary.ui.PartsLine

private val SPACES = Regex("(?<=\\s)|(?=\\s)")

/**
 * Texto con cada palabra coreana tocable (como las burbujas de la conversación): al tocarla, [onWord]
 * recibe la palabra tal como está escrita, con su partícula o su terminación.
 */
@Composable
internal fun TappableKorean(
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
    val annotated = remember(text, linkColor) {
        buildAnnotatedString {
            text.split(SPACES).forEach { token ->
                if (token.any { it in '가'..'힣' }) {
                    val link = LinkAnnotation.Clickable(
                        tag = token,
                        styles = TextLinkStyles(SpanStyle(color = linkColor)),
                        linkInteractionListener = LinkInteractionListener { current(token) },
                    )
                    withLink(link) { append(token) }
                } else {
                    append(token)
                }
            }
        }
    }
    Text(annotated, modifier = modifier, fontSize = fontSize, color = color, fontWeight = fontWeight, style = style)
}

/**
 * Lo que se abre al tocar algo de la página: el diccionario de una palabra (con «Desglosar la oración»),
 * la explicación de una gramática o de una palabra impresa, o el desglose. Si la IA falla, «Reintentar» y
 * «Probar con …» el siguiente modelo de las explicaciones.
 */
@Composable
internal fun LookupDialog(lookup: WorkbookLookup, onClose: () -> Unit, onBreakdown: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val sentence = when (lookup) {
        is WorkbookLookup.Dict -> lookup.sentence
        is WorkbookLookup.Ai -> lookup.sentence
        else -> null
    }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { AppTextButton(onClick = onClose) { Text("Cerrar") } },
        dismissButton = sentence?.let { s -> { AppTextButton(onClick = { onBreakdown(s) }) { Text("Desglosar la oración") } } },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (lookup) {
                    is WorkbookLookup.Loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = scheme.primary, trackColor = scheme.surfaceContainerHighest)
                        Text(lookup.label, style = MaterialTheme.typography.bodySmall)
                    }
                    is WorkbookLookup.Dict -> {
                        val r = lookup.result
                        val base = r.forms.first()
                        Text(if (base != r.written) "${r.written} → $base" else r.written, fontWeight = FontWeight.SemiBold)
                        DictionaryEntries(r)
                    }
                    is WorkbookLookup.Ai -> {
                        val g = lookup.gloss
                        Text(if (g.form != g.word) "${g.word} → ${g.form}" else g.word, fontWeight = FontWeight.SemiBold)
                        Text("No está en el diccionario. Según la IA:", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                        Text(g.meaning)
                        g.parts?.let { PartsLine(g.form, it) }
                        g.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    is WorkbookLookup.Explained -> {
                        Text(lookup.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        ExplanationBody(lookup.explanation)
                        if (lookup.aiLoading) {
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = scheme.primary, trackColor = scheme.surfaceContainerHighest)
                            Text("La IA explica la gramática entera…", style = MaterialTheme.typography.bodySmall)
                        }
                        lookup.aiNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error) }
                        lookup.retry?.let { ExplainRetryRow(onRetry = it) }
                        if (lookup.isGrammar) GrammarActions(lookup.label, onAskAi = lookup.askAi)
                    }
                    is WorkbookLookup.Breakdown -> BreakdownView(lookup.result)
                    is WorkbookLookup.Failed -> {
                        Text(lookup.message)
                        lookup.retry?.let { ExplainRetryRow(onRetry = it) }
                        lookup.grammar?.let { GrammarActions(it, onAskAi = null) }
                    }
                }
            }
        },
    )
}
