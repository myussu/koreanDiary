package com.jorge.koreandiary.ui

import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.PageKind
import com.jorge.koreandiary.anki.AnkiSnapshot
import com.jorge.koreandiary.sync.SharedSelection
import java.time.ZoneId
import java.time.Instant

suspend fun newPageWithSuggestions(container: AppContainer, kind: String): Long {
    val s = container.settings.state.value
    val now = System.currentTimeMillis()
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val dueCutoff = endOfLocalDay(now, zone)
    return container.diary.newPageWithSelection(
        now, today, kind, container.driveSync.state.value.connected,
        sharedSelection = { container.driveSync.selection(kind) },
    ) { random ->
        val suggestions = container.suggestions.suggest(
            now, s.grammarLevelList, s.standardLevel,
            ankiStages = currentAnkiStages(container), random = random, dueCutoff = dueCutoff,
        )
        val fresh = if (kind == PageKind.SCENE) container.suggestions.newGrammarForScene(
            s.standardLevel, exclude = suggestions.gapGrammar.map { it.id }.toSet(),
            excludeForms = suggestions.gapGrammar.map { it.form }.toSet(), random = random,
        ) else emptyList()
        val items = (listOf(suggestions.encode()) + fresh.map { "${ItemType.STD_GRAMMAR}:${it.id}" })
            .filter { it.isNotEmpty() }.joinToString(",")
        SharedSelection(items, fresh.map { it.id })
    }
}

internal fun endOfLocalDay(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
    Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1L

internal suspend fun currentAnkiStages(container: AppContainer) =
    AnkiSnapshot.stagesForSuggestions(container.anki.status.value, container.driveSync.sharedAnkiStatus())
