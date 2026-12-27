package com.jorge.koreandiary.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jorge.koreandiary.ai.ItemExplanation
import com.jorge.koreandiary.ai.WebSource
import com.jorge.koreandiary.ai.WordParts
import com.jorge.koreandiary.dictionary.WebSearch
import com.jorge.koreandiary.voice.KoreanSpeech

/**
 * Lo que se sabe de una palabra o una gramática: significado con «Escuchar», origen o partes, cómo
 * se pronuncia, sinónimos, mismo hanja y modismos, cómo se usa, sus formas y ejemplos. La usan la tarjeta de una sugerencia y «Más sobre esto» del repaso rápido, así
 * se ve igual en los dos lados. Viene del 한국어기초사전 y, si no lo tiene, de la IA, marcada
 * «Según la IA» (decidido con Jorge el 2026-11-22).
 *
 * Para una palabra nativa el diccionario no dice de qué partes se forma: con [onAskParts] sale
 * «¿De qué partes se forma?», que se le pregunta a la IA; su respuesta llega en [parts].
 *
 * En una gramática, debajo de la del diccionario (entera o por partes) va la de la IA si ya está
 * ([ItemExplanation.ai]), marcada «Según la IA» (pedido por Jorge el 2026-12-01).
 */
@Composable
fun ExplanationBody(
    e: ItemExplanation,
    modifier: Modifier = Modifier,
    parts: String? = null,
    partsLoading: Boolean = false,
    onAskParts: (() -> Unit)? = null,
    voice: KoreanSpeech = rememberKoreanVoice(),
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!e.fromDictionary) {
            Text("Según la IA", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
        e.variantOf?.let {
            Text("Es una forma de $it, que significa:", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.meaning, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f, fill = false))
            SpeakButton(e.form, voice)
        }
        e.structure?.let {
            if (e.fromDictionary) Text("Origen: $it", style = MaterialTheme.typography.bodySmall, color = scheme.secondary)
            else PartsLine(e.form, it)
        }
        e.extras?.let { DictionaryExtrasView(it) }
        if (e.fromDictionary && e.structure == null && onAskParts != null) {
            when {
                parts != null -> Column {
                    Text("Según la IA", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                    PartsLine(e.form, parts)
                }
                partsLoading -> Text("Preguntando a la IA…", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                else -> AppTextButton(onClick = onAskParts, modifier = Modifier.testTag("explicacion_partes")) {
                    Text("¿De qué partes se forma?")
                }
            }
        }
        e.usage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        e.conjugation?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.secondary) }
        e.caution?.let { Text("Ojo: $it", style = MaterialTheme.typography.bodySmall) }
        if (e.variants.isNotEmpty()) {
            Text("También se escribe: ${e.variants.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        e.examples.forEach { ex ->
            Column(Modifier.padding(top = 4.dp)) {
                Text(ex.korean, fontSize = 17.sp)
                ex.english?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
            }
        }
        if (e.sources.isNotEmpty()) SourceLinks(e.sources)
        if (e.fromDictionary) {
            Text(
                if (e.pieces) "Del diccionario 한국어기초사전, por partes" else "Del diccionario 한국어기초사전",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
        e.ai?.let { ai ->
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = scheme.outlineVariant)
            // Reutiliza la misma instancia de voz para no abrir un segundo motor TTS por tarjeta.
            ExplanationBody(ai, voice = voice)
        }
    }
}

/**
 * Debajo de una gramática: «Explicar también con IA» ([onAskAi], cuando solo está la del diccionario) y
 * «Buscar en internet», que abre Google con la gramática como la escribe tu libro (pedido por Jorge el
 * 2026-12-01: muchas ya están explicadas con ejemplos en internet, aunque el diccionario no las tenga).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GrammarActions(label: String, onAskAi: (() -> Unit)?, modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        onAskAi?.let { AppTextButton(onClick = it, modifier = Modifier.testTag("explicacion_ia")) { Text("Explicar también con IA") } }
        AppTextButton(
            // Sin navegador (raro) no pasa nada.
            onClick = { runCatching { uriHandler.openUri(WebSearch.grammarUrl(label)) } },
            modifier = Modifier.testTag("explicacion_internet"),
        ) { Text("Buscar en internet") }
    }
}

/** Las páginas de las que salió la explicación: al tocarlas se abren, para leer la lección entera. */
@Composable
private fun SourceLinks(sources: List<WebSource>) {
    val uriHandler = LocalUriHandler.current
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.padding(top = 4.dp).testTag("explicacion_fuentes"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("De estas páginas (toca para abrirlas):", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        sources.forEach { s ->
            Text(
                s.title,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.primary,
                textDecoration = TextDecoration.Underline,
                // Sin navegador (raro) no pasa nada.
                modifier = Modifier.clickable { runCatching { uriHandler.openUri(s.url) } }.padding(vertical = 4.dp),
            )
        }
    }
}

/** ¿Se ofrece «Explicar también con IA»? Una gramática que el diccionario explica entera y sin la IA todavía. */
fun canAskAi(e: ItemExplanation?): Boolean = e != null && e.fromDictionary && !e.pieces && e.variantOf == null && e.ai == null

/**
 * «Partes: …», el desglose de la IA. Si las partes no forman [form] letra por letra
 * ([WordParts.fits]), sale como dudoso con el porqué, sin esconderlo: puede ser una palabra
 * irregular o un desglose inventado (pedido por Jorge el 2026-11-20).
 */
@Composable
fun PartsLine(form: String, parts: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val doubtful = WordParts.fits(form, parts) == false
    Column(modifier) {
        Text(
            (if (doubtful) "Partes (dudoso): " else "Partes: ") + parts,
            style = MaterialTheme.typography.bodySmall,
            color = if (doubtful) scheme.onSurfaceVariant else scheme.secondary,
        )
        if (doubtful) {
            Text(
                "No forman «${form.trim()}» letra por letra: puede ser una palabra irregular o un error de la IA.",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.error,
            )
        }
    }
}
