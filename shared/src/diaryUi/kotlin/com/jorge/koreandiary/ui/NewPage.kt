package com.jorge.koreandiary.ui

import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.PageKind
import com.jorge.koreandiary.scene.SceneData
import java.time.LocalDate
import kotlin.random.Random

suspend fun newPageWithSuggestions(container: AppContainer, kind: String): Long {
    val s = container.settings.state.value
    val now = System.currentTimeMillis()
    container.driveSync.selection(kind)?.let { chosen ->
        val scene = if (kind == PageKind.SCENE) SceneData(newGrammar = chosen.newGrammar).toJson() else null
        return container.diary.newPage(now, chosen.items, kind, scene)
    }
    // También coincide la primera página del día, aunque los dos la abran antes de intercambiarla.
    val linked = container.driveSync.state.value.connected
    val day = LocalDate.now().toEpochDay()
    val random = if (linked) Random(day * 31 + kind.hashCode()) else Random.Default
    val reference = if (linked) day * com.jorge.koreandiary.srs.Fsrs.DAY_MS else now
    val ankiStages = container.driveSync.sharedAnkiStatus()?.stageByWord().orEmpty()
    val suggestions = container.suggestions.suggest(reference, s.grammarLevelList, s.standardLevel, ankiStages = ankiStages, random = random)
    if (kind != PageKind.SCENE) return container.diary.newPage(now, suggestions.encode(), kind)
    val fresh = container.suggestions.newGrammarForScene(s.standardLevel, exclude = suggestions.gapGrammar.map { it.id }.toSet(), random = random)
    val items = (listOf(suggestions.encode()) + fresh.map { "${ItemType.STD_GRAMMAR}:${it.id}" })
        .filter { it.isNotEmpty() }
        .joinToString(",")
    return container.diary.newPage(now, items, kind, SceneData(newGrammar = fresh.map { it.id }).toJson())
}
