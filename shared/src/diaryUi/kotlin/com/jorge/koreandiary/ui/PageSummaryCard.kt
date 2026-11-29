package com.jorge.koreandiary.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.data.db.PageStatus
import com.jorge.koreandiary.data.db.PageSummary
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dateFormatter = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM, HH:mm", Locale.forLanguageTag("es"))

fun formatDate(millis: Long): String =
    dateFormatter.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
        .replaceFirstChar { it.uppercase() }

private val dayFormatter = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM", Locale.forLanguageTag("es"))
private val dayYearFormatter = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM 'de' yyyy", Locale.forLanguageTag("es"))

/** "2026-11-05" → "Hoy", "Ayer" o "Martes 3 de noviembre" (con año si no es el actual). */
fun relativeDay(isoDate: String, today: LocalDate): String {
    val date = runCatching { LocalDate.parse(isoDate) }.getOrNull() ?: return isoDate
    return when (date) {
        today -> "Hoy"
        today.minusDays(1) -> "Ayer"
        else -> (if (date.year == today.year) dayFormatter else dayYearFormatter).format(date).replaceFirstChar { it.uppercase() }
    }
}

fun pageStatusLabel(status: String) = when (status) {
    PageStatus.DRAFT -> "Borrador"
    PageStatus.PENDING -> "Esperando corrección"
    PageStatus.REVIEWED -> "Revisada ✓"
    else -> status
}

@Composable
fun PageSummaryCard(p: PageSummary, today: LocalDate, onClick: () -> Unit, leading: (@Composable () -> Unit)? = null) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(start = if (leading != null) 10.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            leading?.invoke()
            Column(Modifier.weight(1f).padding(14.dp)) {
                Row {
                    Text(relativeDay(p.date, today), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text(
                        pageStatusLabel(p.status),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (p.status == PageStatus.PENDING) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    p.preview?.takeIf { it.isNotBlank() } ?: "(sin texto reconocido)",
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** La mascota saluda según tu racha y la hora. Toca el globo para ver la traducción. */
