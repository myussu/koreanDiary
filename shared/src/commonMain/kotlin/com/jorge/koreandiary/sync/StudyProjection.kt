package com.jorge.koreandiary.sync

import com.jorge.koreandiary.data.db.*
import com.jorge.koreandiary.scene.SceneData
import com.jorge.koreandiary.srs.Fsrs
import org.json.JSONArray
import org.json.JSONObject

internal fun array(vararg values: Any?): JSONArray = JSONArray().apply {
    values.forEach { put(it ?: JSONObject.NULL) }
}
internal fun JSONArray.textOrNull(index: Int): String? = if (isNull(index)) null else getString(index)
internal fun JSONArray.intOrNull(index: Int): Int? = if (isNull(index)) null else getInt(index)
internal fun JSONArray.strings() = (0 until length()).map { getString(it) }

/**
 * Lo de Ajustes que es parte del estudio: tu nivel, los niveles de gramática a sugerir y el resultado
 * de la «Prueba de vocabulario» ([vocabTest], el JSON de `progress.VocabTest`; "" si no la hiciste).
 */
data class StudyLevels(val level: String, val grammar: String, val vocabTest: String = "")

/** Clave de los niveles del diario (nivel actual y niveles de gramática a sugerir). */
internal const val STUDY_LEVELS_KEY = "levels/study"

/** True si los niveles siguen en el valor de fábrica (un equipo recién instalado que aún no eligió nivel). */
internal fun StudyLevels.isFactoryStudy(): Boolean {
    val defaults = com.jorge.koreandiary.settings.AppSettings()
    return level == defaults.level && grammar == defaults.grammarLevels
}

/**
 * Clave del resultado de la prueba de vocabulario. No tenerla en un equipo no es haberla borrado. Su
 * cuerpo es, como todos, un arreglo JSON (con el texto de la prueba adentro): las versiones anteriores
 * leen cada cuerpo como arreglo antes de mirar la clave, y con otra cosa dejarían de sincronizar.
 */
internal const val VOCAB_TEST_KEY = "levels/vocab"

/** La prueba de vocabulario que trae el cuerpo registrado, o null si no hay una que se pueda leer. */
internal fun vocabTestIn(body: String?): String? = runCatching { body?.let { JSONArray(it).textOrNull(0) } }.getOrNull()
    ?.takeIf { com.jorge.koreandiary.progress.VocabTest.decode(it) != null }
data class SharedSelection(val items: String, val newGrammar: List<Int>)

/** Traduce únicamente datos de estudio. Los ids de SQLite pertenecen a cada dispositivo. */
internal class StudyProjection(private val db: AppDatabase) {
    private val dao = db.syncDao()
    private val study = db.studyDao()
    private val memory = db.memoryDao()
    private val ids = mutableMapOf<String, Long>()
    private val keys = mutableMapOf<Pair<String, Long>, String>()
    private lateinit var pages: Map<String, PageSelection>
    private lateinit var pageKeys: Map<Long, String>
    private lateinit var events: Map<String, ReviewEvent>

    private fun index(type: String, form: String, id: Long) {
        ids["$type/$form"] = id
        keys[type to id] = "$type/$form"
    }

    private fun key(type: String, id: Long): String? = when (type) {
        ItemType.STD_WORD, ItemType.STD_GRAMMAR -> "$type/$id"
        else -> keys[type to id]
    }

    private fun localId(key: String): Long? = when (key.substringBefore('/')) {
        ItemType.STD_WORD, ItemType.STD_GRAMMAR -> key.substringAfter('/').toLongOrNull()
        else -> ids[key]
    }

    suspend fun catalog(): Map<String, String> = buildMap {
        ids.clear()
        keys.clear()
        for (w in study.allWords()) {
            index(ItemType.WORD, w.baseForm, w.id)
            put("word/" + w.baseForm, array(w.type, w.meaning, w.level, w.irregular, w.source).toString())
        }
        for (g in study.allGrammar()) {
            index(ItemType.GRAMMAR, g.pattern, g.id)
            put("grammar/" + g.pattern, array(g.unit, g.level, g.variants, g.appliesTo, g.meaning, g.example, g.tags, g.source).toString())
        }
    }

    suspend fun read(levels: StudyLevels): Map<String, String> = buildMap {
        putAll(catalog())
        pages = dao.selections().associateBy { it.syncId }
        pageKeys = pages.values.associate { it.id to it.syncId }
        for (p in pages.values) {
            val words = p.suggestedItems.split(',').mapNotNull { code ->
                code.substringAfter(':').toLongOrNull()?.let { key(code.substringBefore(':'), it) }
            }
            put("page/" + p.syncId, array(p.date, p.kind, p.createdAt, JSONArray(words), p.newGrammar?.let(::JSONArray) ?: JSONArray()).toString())
        }
        events = dao.events().associateBy { it.syncId }
        for (e in events.values) {
            val item = key(e.itemType, e.itemId) ?: continue
            put("event/" + e.syncId, array(item, e.at, e.kind, e.rating, e.originPage ?: pageKeys[e.pageId]).toString())
        }
        for (p in dao.pendingWords()) {
            put("pending/" + p.baseForm, array(p.type, p.meaning, p.createdAt, pageKeys[p.pageId]).toString())
        }
        put(STUDY_LEVELS_KEY, array(levels.level, levels.grammar).toString())
        if (levels.vocabTest.isNotBlank()) put(VOCAB_TEST_KEY, array(levels.vocabTest).toString())
    }

    /** Solo para bases antiguas con una memoria más extensa que su historial disponible. */
    suspend fun initialSeeds(): Map<String, String> {
        val counts = events.values.filter { it.rating != null }.groupingBy { it.itemType to it.itemId }.eachCount()
        return buildMap {
            for (m in dao.memories()) {
                if (m.reps <= (counts[m.itemType to m.itemId] ?: 0)) continue
                val item = key(m.itemType, m.itemId) ?: continue
                put("seed/$item", array(m.stability, m.difficulty, m.lastReviewAt, m.reps, m.lapses, m.dueAt).toString())
            }
        }
    }

    fun selection(body: JSONArray): SharedSelection {
        val items = body.getJSONArray(3).strings().mapNotNull { item ->
            localId(item)?.let { item.substringBefore('/') + ":" + it }
        }
        val extra = body.getJSONArray(4)
        return SharedSelection(items.joinToString(","), (0 until extra.length()).map { extra.getInt(it) })
    }

    /** Lleva [changed] a las tablas locales. Devuelve los niveles como quedan, o null si [current] no cambia. */
    suspend fun apply(records: Map<String, StudyChange>, changed: Set<String>, current: StudyLevels): StudyLevels? {
        val affected = mutableSetOf<String>()
        for (k in changed) {
            val r = records.getValue(k)
            val type = k.substringBefore('/')
            val name = k.substringAfter('/')
            val body = r.body?.let(::JSONArray)
            if (type == "word" || type == "grammar") {
                val id = ids[k]
                if (body == null && id != null) {
                    db.diaryDao().unlinkCorrections(type, id)
                    memory.deleteState(type, id)
                    if (type == "word") study.deleteWord(id) else dao.deleteGrammar(id)
                    ids.remove(k)
                    keys.remove(type to id)
                } else if (body != null && type == "word") {
                    val w = Word(id ?: 0, name, body.getString(0), body.textOrNull(1), body.getString(2), body.textOrNull(3), body.getString(4))
                    if (id == null) index(type, name, study.insertWord(w)) else study.updateWord(w)
                } else if (body != null) {
                    val g = GrammarPoint(id ?: 0, body.intOrNull(0), body.getString(1), name, body.getString(2),
                        body.getString(3), body.textOrNull(4), body.textOrNull(5), body.getString(6), body.getString(7))
                    if (id == null) index(type, name, study.insertGrammar(g)) else dao.updateGrammar(g)
                }
                affected += k
            }
            if (type == "seed") affected += name
        }
        // Un lote puede traer el repaso antes que la palabra (también después de un reintento).
        val eventsToApply = records.values.filter { r ->
            r.key.startsWith("event/") && (r.key in changed || r.body?.let { JSONArray(it).getString(0) in affected } == true)
        }
        for (r in eventsToApply) {
            val guid = r.key.substringAfter('/')
            val old = events[guid]
            old?.let { keys[it.itemType to it.itemId]?.let(affected::add) }
            val body = r.body?.let(::JSONArray)
            val item = body?.getString(0)
            val id = item?.let(::localId)
            if (body == null || id == null) {
                if (old != null) dao.deleteEvent(old.id)
                continue
            }
            affected += item
            val page = body.textOrNull(4)
            val e = ReviewEvent(old?.id ?: 0, item.substringBefore('/'), id, body.getLong(1), body.getString(2),
                body.intOrNull(3), pages[page]?.id, guid, page)
            if (old == null) memory.insertEvent(e) else if (old != e) dao.updateEvent(e)
        }
        val rated = if (affected.isEmpty()) emptyMap() else dao.events().filter { it.rating != null }.groupBy { it.itemType to it.itemId }
        for (item in affected) {
            val id = localId(item) ?: continue
            val type = item.substringBefore('/')
            val seed = records["seed/$item"]?.body?.let(::JSONArray)
            var model = seed?.let { Fsrs.Memory(it.getDouble(0), it.getDouble(1), it.getLong(2), it.getInt(3), it.getInt(4)) }
            var due = seed?.getLong(5) ?: 0
            val history = rated[type to id].orEmpty().sortedWith(compareBy({ it.at }, { it.syncId }))
            for (e in history) {
                if (seed != null && e.at <= seed.getLong(2)) continue
                val rating = Fsrs.Rating.entries.firstOrNull { it.value == e.rating } ?: continue
                val next = Fsrs.review(model, rating, e.at)
                model = next.memory
                due = next.dueAt
            }
            val previous = memory.get(type, id)
            if (model == null) {
                if (previous != null) memory.deleteState(type, id)
            } else {
                val m = MemoryState(type, id, model.stability, model.difficulty, model.lastReviewAt, due, model.reps,
                    model.lapses, previous?.sentToAnki ?: false)
                if (previous != m) memory.upsert(m)
            }
        }
        // Volver a proyectar las listas cuando llegaron referencias en otro lote.
        val catalogChanged = changed.any { it.startsWith("word/") || it.startsWith("grammar/") }
        for ((guid, p) in pages) {
            val k = "page/$guid"
            if (k !in changed && !catalogChanged) continue
            val body = records[k]?.body?.let(::JSONArray) ?: continue
            val selected = selection(body)
            val newGrammarChanged = p.kind == PageKind.SCENE && (p.newGrammar ?: "[]") != JSONArray(selected.newGrammar).toString()
            if (selected.items != p.suggestedItems || newGrammarChanged) {
                val localScene = db.diaryDao().page(p.id)?.sceneJson
                val json = if (newGrammarChanged) SceneData.parse(localScene).copy(newGrammar = selected.newGrammar).toJson() else localScene
                dao.updateSelection(p.id, selected.items, json)
            }
        }
        for (k in changed.filter { it.startsWith("pending/") }) {
            val form = k.substringAfter('/')
            val old = study.findPendingWord(form)
            val body = records.getValue(k).body?.let(::JSONArray)
            if (body == null) {
                if (old != null) study.deletePendingWord(old.id)
            } else {
                val p = PendingWord(old?.id ?: 0, form, body.getString(0), body.textOrNull(1),
                    pages[body.textOrNull(3)]?.id, body.getLong(2))
                if (old == null) study.insertPendingWord(p) else if (old != p) dao.updatePending(p)
            }
        }
        var levels = current
        if ("levels/study" in changed) records["levels/study"]?.body?.let {
            JSONArray(it).let { a -> levels = levels.copy(level = a.getString(0), grammar = a.getString(1)) }
        }
        // La prueba de vocabulario del otro equipo, solo si se puede leer.
        if (VOCAB_TEST_KEY in changed) vocabTestIn(records[VOCAB_TEST_KEY]?.body)?.let { levels = levels.copy(vocabTest = it) }
        return levels.takeIf { it != current }
    }
}
