package com.jorge.koreandiary.data

import androidx.room3.withWriteTransaction
import com.jorge.koreandiary.ai.CorrectionDto
import com.jorge.koreandiary.ai.CorrectionParser
import com.jorge.koreandiary.ai.CorrectionResponse
import com.jorge.koreandiary.ai.ImportPayload
import com.jorge.koreandiary.ai.PromptItem
import com.jorge.koreandiary.ai.UsedItemDto
import com.jorge.koreandiary.ai.WorkbookGrammar
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiImportWord
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.workbook.LessonContext
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.Correction
import com.jorge.koreandiary.data.db.CorrectionStatus
import com.jorge.koreandiary.data.db.DiaryEntry
import com.jorge.koreandiary.data.db.DiaryPage
import com.jorge.koreandiary.data.db.EventKind
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.PageInk
import com.jorge.koreandiary.data.db.PageKind
import com.jorge.koreandiary.data.db.MemoryState
import com.jorge.koreandiary.data.db.PageStatus
import com.jorge.koreandiary.data.db.PendingWord
import com.jorge.koreandiary.data.db.ReviewEvent
import com.jorge.koreandiary.data.db.Sentence
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.GrammarKeys
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.data.standard.StdGrammar
import com.jorge.koreandiary.data.standard.StdWord
import com.jorge.koreandiary.dictionary.BothMeanings
import com.jorge.koreandiary.dictionary.DictEntry
import com.jorge.koreandiary.dictionary.GrammarDraftHint
import com.jorge.koreandiary.dictionary.GrammarSuggest
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.dictionary.LexicalIntegrity
import com.jorge.koreandiary.dictionary.SentenceAnalyzer
import com.jorge.koreandiary.dictionary.SentenceLemmas
import com.jorge.koreandiary.dictionary.WordSense
import com.jorge.koreandiary.pronunciation.SoundAlike
import com.jorge.koreandiary.progress.LevelCoverage
import com.jorge.koreandiary.progress.LevelEstimate
import com.jorge.koreandiary.review.Cloze
import com.jorge.koreandiary.review.DictionaryCloze
import com.jorge.koreandiary.review.ClozeBlank
import com.jorge.koreandiary.review.ClozeKind
import com.jorge.koreandiary.review.ClozeTarget
import com.jorge.koreandiary.review.QuickReviewPick
import com.jorge.koreandiary.srs.Fsrs
import com.jorge.koreandiary.conversation.ExternalAskedItem
import com.jorge.koreandiary.conversation.ExternalUsedItem
import com.jorge.koreandiary.conversation.TargetHelp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import com.jorge.koreandiary.sync.SharedSelection
import com.jorge.koreandiary.scene.SceneData
import java.time.LocalDate
import kotlin.random.Random

/** [pending]: palabras que no están en el estándar ni en el diccionario y quedaron en «Por revisar». */
data class ImportSummary(val wordsAdded: Int, val grammarAdded: Int, val duplicates: Int, val pending: Int = 0)

/** Un repaso registrado en `review_events` con la etiqueta actual del ítem, para mostrarlo en la página o en Estudio. */
data class RecordedReview(
    val ref: ItemRef,
    val label: String,
    val meaning: String?,
    val kind: String,
    val rating: Int,
    val at: Long,
    val pageId: Long?,
) {
    val isFailed: Boolean get() = rating == Fsrs.Rating.AGAIN.value
    val isNew: Boolean get() = kind == EventKind.DISCOVERED
    val isSuggested: Boolean get() = kind == EventKind.CORRECT_SUGGESTED || (isNew && rating == Fsrs.Rating.HARD.value)
}

data class ApplySummary(
    val corrections: Int,
    val reviewed: Int,
    val newWords: Int,
    val newGrammar: Int,
    val pendingWords: Int,
    val improvements: Int,
    /** Escenas: notas de sentido (lo escrito dice otra cosa que la idea). */
    val notes: Int = 0,
    /** Oraciones correctas con una versión más natural. */
    val naturals: Int = 0,
    /** Correcciones de errores que ya cometió en las últimas dos semanas. */
    val repeated: Int = 0,
)

/** Fuentes de un ítem en la base. */
object ItemSource {
    const val IMPORT = "import"
    /** Detectado en un diario (lo usaste sin tenerlo en tus listas). */
    const val DIARY = "diario"
    /** Sugerido como posible laguna del estándar y usado después. */
    const val GAP = "laguna"
    /** Del workbook: vocabulario impreso o gramática que elegiste agregar (aún no practicado). */
    const val WORKBOOK = "workbook"
    /** Del estándar, desde «Para agregar» («Agregar» o «Ya lo sé»). */
    const val STANDARD = "estandar"
    /** Una palabra que tocaste en una oración del repaso rápido y agregaste. */
    const val REVIEW = "repaso"
    /** Traída desde tus mazos propios de Anki (`Coreano::*`, sin Evita). */
    const val ANKI = "anki"
    /** Agregada manualmente desde Estudio. */
    const val MANUAL = "manual"
    /** Practicada o consultada en una conversación externa (Gemini / ChatGPT / Claude). */
    const val CONVERSATION = "conversacion"
}

/** Una palabra de Estudio que solo tiene el inglés de su tarjeta ([now]) y cómo queda con los dos idiomas ([both]). */
data class MissingSpanish(val id: Long, val form: String, val now: String, val both: String)

/** Resultado al agregar o editar una palabra desde Estudio. */
sealed interface WordSaveResult {
    data class Saved(val word: Word) : WordSaveResult
    data object Exists : WordSaveResult
    data object Invalid : WordSaveResult
}

/** Resultado al agregar o editar un punto de gramática desde Estudio. */
sealed interface GrammarSaveResult {
    data class Saved(val point: GrammarPoint) : GrammarSaveResult
    data object Exists : GrammarSaveResult
    data object Invalid : GrammarSaveResult
}

/** Sugerencia rápida del diccionario/estándar al agregar una palabra a mano en Estudio. */
data class WordDraftHint(val baseForm: String, val type: String, val meaning: String?, val level: String)

/** Cómo terminó «Corregir» una palabra en Estudio. */
enum class WordFix {
    RENAMED,
    /** Igual que antes: no había nada que cambiar. */
    UNCHANGED,
    /** La forma nueva ya está en tu lista: se quita esta en vez de juntarlas. */
    EXISTS,
    /** No es una palabra en coreano (vacía, con espacios o letras sueltas). */
    INVALID,
}

/** «Tu nivel»: cuánto cubres de cada nivel del estándar y la gramática que te falta. */
data class LevelReport(
    val grammar: List<LevelCoverage>,
    val words: List<LevelCoverage>,
    val missingGrammar: List<StdGrammar>,
)

/** Tus oraciones con un ítem (de las páginas donde lo usaste) y las correcciones que tuvo. */
data class ItemUsage(val sentences: List<String>, val corrections: List<String>)

data class UsageSummary(val reviewed: Int = 0, val newWords: Int = 0, val newGrammar: Int = 0, val pending: Int = 0)

/** Escuchar: cuántas preguntas volvieron al repaso y cuántas palabras quedaron en «Por revisar». */
data class ListenSummary(val again: Int = 0, val pending: Int = 0)

/** Qué hará Estudio con cada ítem de una conversación externa antes de aplicarlo. */
enum class ExternalStudyAction {
    /** Ya está en Estudio: actualizará su repaso FSRS. */
    UPDATE_EXISTING,
    /** Nueva y validada (diccionario o estándar): entra a Estudio. */
    ADD_NEW,
    /** Palabra ausente del diccionario y del estándar: quedará en «Por revisar». */
    PENDING_REVIEW,
    /** Gramática que no parece válida ni está en el estándar: se omitirá al aplicar. */
    SKIP,
}

/** Vista previa de cómo clasificará Estudio los ítems de una conversación externa. */
data class ExternalStudyPreview(
    val usedActions: Map<Pair<String, Boolean>, ExternalStudyAction> = emptyMap(),
    val askedActions: Map<Pair<String, Boolean>, ExternalStudyAction> = emptyMap(),
    /** Gramáticas nuevas que no están ni en el estándar ni en el diccionario: entran igual, marcadas (D-26). */
    val unverifiedGrammar: Set<String> = emptySet(),
)

/** Resumen de lo aplicado a Estudio tras importar una conversación externa. */
data class ExternalStudySummary(
    val reviewedUsed: Int = 0,
    val newUsedWords: Int = 0,
    val newUsedGrammar: Int = 0,
    val askedAgain: Int = 0,
    val askedNewWords: Int = 0,
    val askedNewGrammar: Int = 0,
    val pending: Int = 0,
    /** Esta conversación ya se había registrado: no se tocó nada. */
    val alreadyApplied: Boolean = false,
) {
    val totalApplied: Int get() = reviewedUsed + askedAgain + askedNewWords + askedNewGrammar + pending

    fun describe(): String {
        val parts = mutableListOf<String>()
        if (reviewedUsed > 0) {
            val newUsed = newUsedWords + newUsedGrammar
            val extra = if (newUsed > 0) " ($newUsed ${if (newUsed == 1) "nuevo" else "nuevos"})" else ""
            parts += "$reviewedUsed ${if (reviewedUsed == 1) "practicado" else "practicados"}$extra"
        }
        if (askedAgain > 0) {
            parts += "$askedAgain ${if (askedAgain == 1) "duda a repasar pronto" else "dudas a repasar pronto"}"
        }
        val askedNew = askedNewWords + askedNewGrammar
        if (askedNew > 0) {
            parts += "$askedNew ${if (askedNew == 1) "nueva sin usar" else "nuevas sin usar"}"
        }
        if (pending > 0) {
            parts += "$pending en «Por revisar»"
        }
        return if (parts.isEmpty()) "No había cambios nuevos para Estudio." else "Registrado en Estudio: ${parts.joinToString(" · ")}."
    }
}

/**
 * Referencia a un ítem: "w12" (palabra), "g3" (gramática) en tu base;
 * "sv465" / "sg12" en el catálogo estándar (aún no están en tu base).
 */
data class ItemRef(val type: String, val id: Long) {
    val code: String
        get() = when (type) {
            ItemType.WORD -> "w$id"
            ItemType.GRAMMAR -> "g$id"
            ItemType.STD_WORD -> "sv$id"
            else -> "sg$id"
        }

    val isStandard get() = type == ItemType.STD_WORD || type == ItemType.STD_GRAMMAR

    companion object {
        fun parse(code: String): ItemRef? {
            val (type, digits) = when {
                code.startsWith("sv") -> ItemType.STD_WORD to code.drop(2)
                code.startsWith("sg") -> ItemType.STD_GRAMMAR to code.drop(2)
                code.startsWith("w") -> ItemType.WORD to code.drop(1)
                code.startsWith("g") -> ItemType.GRAMMAR to code.drop(1)
                else -> return null
            }
            return digits.toLongOrNull()?.let { ItemRef(type, it) }
        }

        /** "word:12,grammar:3,stdword:465" → lista de referencias. */
        fun decodeList(encoded: String): List<ItemRef> = encoded.split(',').mapNotNull { part ->
            val (type, id) = part.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
            id.toLongOrNull()?.let { ItemRef(type, it) }
        }
    }
}

/**
 * [dictionary]: el 한국어기초사전 para verificar que una palabra existe antes de agregarla. Sin él
 * (algunos tests) se usa la validación simple de antes.
 */
class StudyRepository(
    private val db: AppDatabase,
    private val catalog: StandardCatalog,
    private val dictionary: KoreanDictionary? = null,
) {
    private val study = db.studyDao()
    private val memory = db.memoryDao()

    val words = study.observeWords()
    val grammar = study.observeGrammar()
    /** ¿Hay vocabulario o gramática? El inicio solo necesita saber eso, no cargar las listas. */
    val hasItems = study.observeHasItems()
    val pendingWords = study.observePendingWords()
    val memoryStates = memory.observeAll()

    /** Qué ítems quedaron calificados en una página concreta (en orden de registro). */
    fun observePageReviews(pageId: Long): Flow<List<RecordedReview>> = combine(
        memory.observeEventsForPage(pageId),
        words,
        grammar,
    ) { events, wordList, grammarList ->
        val byWord = wordList.associateBy { it.id }
        val byGrammar = grammarList.associateBy { it.id }
        events.mapNotNull { e -> toRecordedReview(e, byWord, byGrammar) }
    }

    /** Ítems calificados por una sesión del workbook (panel «Repasado · N» en Paso 2). */
    fun observeWorkbookReviews(sessionId: Long): Flow<List<RecordedReview>> = combine(
        memory.observeEventsForOrigin(workbookOrigin(sessionId)),
        words,
        grammar,
    ) { events, wordList, grammarList ->
        val byWord = wordList.associateBy { it.id }
        val byGrammar = grammarList.associateBy { it.id }
        events.mapNotNull { e -> toRecordedReview(e, byWord, byGrammar) }
    }

    /** True si esta sesión del workbook ya dejó eventos etiquetados con `originPage = wb:<id>`. */
    suspend fun hasWorkbookEvents(sessionId: Long): Boolean =
        memory.eventsForOrigin(workbookOrigin(sessionId)).isNotEmpty()

    /** Últimos ítems calificados en toda la app (sin repetir ítem, el evento más reciente de cada uno). */
    fun observeRecentReviews(limit: Int = 12): Flow<List<RecordedReview>> = combine(
        memory.observeRecentRated(limit * 4),
        words,
        grammar,
    ) { events, wordList, grammarList ->
        val byWord = wordList.associateBy { it.id }
        val byGrammar = grammarList.associateBy { it.id }
        val seen = HashSet<ItemRef>()
        buildList {
            for (e in events) {
                val item = toRecordedReview(e, byWord, byGrammar) ?: continue
                if (seen.add(item.ref)) {
                    add(item)
                    if (size >= limit) break
                }
            }
        }
    }

    private fun toRecordedReview(
        e: ReviewEvent,
        byWord: Map<Long, Word>,
        byGrammar: Map<Long, GrammarPoint>,
    ): RecordedReview? {
        val rating = e.rating ?: return null
        return when (e.itemType) {
            ItemType.WORD -> byWord[e.itemId]?.let { w ->
                RecordedReview(ItemRef(ItemType.WORD, w.id), w.baseForm, w.meaning, e.kind, rating, e.at, e.pageId)
            }
            ItemType.GRAMMAR -> byGrammar[e.itemId]?.let { g ->
                RecordedReview(ItemRef(ItemType.GRAMMAR, g.id), g.pattern, g.meaning, e.kind, rating, e.at, e.pageId)
            }
            else -> null
        }
    }

    /** Texto para mostrar de cada ítem (palabra o patrón), por tipo e id. */
    suspend fun labels(states: List<MemoryState>): Map<Pair<String, Long>, String> {
        val result = mutableMapOf<Pair<String, Long>, String>()
        val wordIds = states.filter { it.itemType == ItemType.WORD }.map { it.itemId }
        val grammarIds = states.filter { it.itemType == ItemType.GRAMMAR }.map { it.itemId }
        if (wordIds.isNotEmpty()) study.wordsByIds(wordIds).forEach { w ->
            result[ItemType.WORD to w.id] = listOfNotNull(w.baseForm, w.meaning).joinToString(" · ")
        }
        if (grammarIds.isNotEmpty()) study.grammarByIds(grammarIds).forEach { g ->
            result[ItemType.GRAMMAR to g.id] = listOfNotNull(g.pattern, g.meaning).joinToString(" · ")
        }
        return result
    }

    /** En una sola transacción: una lista grande entra completa (y de una vez al disco) o no entra. */
    suspend fun import(payload: ImportPayload, source: String = ItemSource.IMPORT): ImportSummary = db.withWriteTransaction {
        var words = 0
        var grammar = 0
        var dupes = 0
        var pending = 0
        for (w in payload.words) {
            val base = w.baseForm.trim()
            if (base.isEmpty() || study.findWord(base) != null) { dupes++; continue }
            val std = standardWord(base)
            // Lo que no está en el estándar ni en el diccionario puede venir mal escrito: «Por revisar».
            if (std == null && dictionary != null && dictionaryWord(base) == null) {
                if (study.findPendingWord(base) == null) {
                    study.insertPendingWord(PendingWord(baseForm = base, type = w.type, meaning = w.meaning, pageId = null, createdAt = System.currentTimeMillis()))
                }
                pending++
                continue
            }
            // Si no trae nivel, se toma del estándar.
            val level = w.level.takeUnless { it.isBlank() || it == "desconocido" }
                ?: std?.let { "${it.level}급" } ?: "desconocido"
            val meaning = w.meaning?.takeIf { it.isNotBlank() } ?: dictionaryMeaning(base, w.type)
            study.insertWord(Word(baseForm = base, type = w.type, meaning = meaning, level = level, irregular = w.irregular, source = source))
            words++
        }
        for (g in payload.grammar) {
            val pattern = g.pattern.trim()
            if (pattern.isEmpty() || study.findGrammar(pattern) != null) { dupes++; continue }
            study.insertGrammar(
                GrammarPoint(
                    unit = g.unit, level = g.level, pattern = pattern,
                    variants = g.variants.joinToString(" | "), appliesTo = g.appliesTo,
                    meaning = g.meaning, example = g.example, tags = g.tags.joinToString(","), source = source,
                )
            )
            grammar++
        }
        ImportSummary(words, grammar, dupes, pending)
    }

    /**
     * Qué significa y para qué sirve cada ítem, con lo que ya está en tu base o en el catálogo
     * (mismo texto que las sugerencias del diario). Clave: el código del ítem ("w12", "sg3").
     */
    suspend fun details(refs: List<ItemRef>): Map<String, String> {
        val result = mutableMapOf<String, String>()
        study.wordsByIds(refs.filter { it.type == ItemType.WORD }.map { it.id }).forEach {
            result["w${it.id}"] = listOfNotNull(it.type, it.meaning).joinToString(" · ")
        }
        study.grammarByIds(refs.filter { it.type == ItemType.GRAMMAR }.map { it.id }).forEach { g ->
            result["g${g.id}"] = listOfNotNull(g.meaning, g.example).joinToString(" — ").ifEmpty { "Gramática ${g.level}" }
        }
        withContext(Dispatchers.Default) {
            refs.forEach { ref ->
                when (ref.type) {
                    ItemType.STD_WORD -> catalog.wordById(ref.id.toInt())?.let {
                        result[ref.code] = "Posible laguna · nivel ${it.level} del estándar · ${it.type} · ej.: ${it.guide}"
                    }
                    ItemType.STD_GRAMMAR -> catalog.grammarById(ref.id.toInt())?.let {
                        val extra = listOf(it.category, it.meaning).filter { s -> s.isNotBlank() }.joinToString(" · ")
                        result[ref.code] = "Posible laguna · nivel ${it.level} del estándar · $extra"
                    }
                }
            }
        }
        return result
    }

    /** Ítems para el prompt de corrección, con su id para que la IA los nombre sin ambigüedad. */
    suspend fun promptItems(refs: List<ItemRef>): List<PromptItem> {
        val words = study.wordsByIds(refs.filter { it.type == ItemType.WORD }.map { it.id })
        val grammar = study.grammarByIds(refs.filter { it.type == ItemType.GRAMMAR }.map { it.id })
        val std = withContext(Dispatchers.Default) {
            refs.mapNotNull { ref ->
                when (ref.type) {
                    ItemType.STD_WORD -> catalog.wordById(ref.id.toInt())?.let { PromptItem(ref.code, it.word, it.type) }
                    ItemType.STD_GRAMMAR -> catalog.grammarById(ref.id.toInt())?.let { PromptItem(ref.code, it.form, "gramática") }
                    else -> null
                }
            }
        }
        return words.map { PromptItem("w${it.id}", it.baseForm, it.type) } +
            grammar.map { PromptItem("g${it.id}", it.pattern, "gramática") } + std
    }

    suspend fun approvePendingWord(p: PendingWord, now: Long): Unit = db.withWriteTransaction {
        if (study.findWord(p.baseForm) == null) {
            val source = if (p.pageId == null) ItemSource.IMPORT else ItemSource.DIARY
            val level = standardWord(p.baseForm)?.let { "${it.level}급" } ?: "desconocido"
            val id = study.insertWord(Word(baseForm = p.baseForm, type = p.type, meaning = p.meaning, level = level, source = source))
            if (p.pageId != null) review(ItemRef(ItemType.WORD, id), Fsrs.Rating.GOOD, EventKind.DISCOVERED, now, p.pageId)
        }
        study.deletePendingWord(p.id)
    }

    suspend fun rejectPendingWord(p: PendingWord) = study.deletePendingWord(p.id)

    /**
     * Aplica la respuesta de la IA: guarda correcciones, mejoras y oraciones, y actualiza FSRS con
     * TODO lo usado. Lo que no está en tu base se busca en el catálogo estándar (para su nivel) y se agrega.
     * FSRS solo se actualiza en la primera revisión de la página, para no contar dos veces.
     *
     * Todo va en una transacción, junto con marcar la página como revisada: si la app se cierra a la
     * mitad no queda nada aplicado, y al reintentar no se cuenta dos veces.
     */
    suspend fun applyCorrection(
        page: DiaryPage,
        response: CorrectionResponse,
        now: Long,
        analyzer: SentenceAnalyzer? = null,
        replaceReview: Boolean = false,
    ): ApplySummary {
        // Con el analizador (Kiwi) se suma lo de tu lista que usaste bien y la IA no puso en «usados»
        // (pedido por Jorge el 2026-11-24): así el repaso no depende de que la IA no se olvide.
        val extra = if (analyzer != null && dictionary != null) usedByAnalyzer(response, analyzer, dictionary) else emptyList()
        return applyCorrectionNow(page, if (extra.isEmpty()) response else response.copy(used = response.used + extra), now, replaceReview)
    }

    /**
     * Las palabras de tu lista que están en las oraciones sin ninguna corrección (ahí se usaron bien) y
     * que la IA no nombró. Solo palabras de la lista: lo nuevo lo sigue decidiendo la IA.
     */
    suspend fun usedByAnalyzer(response: CorrectionResponse, analyzer: SentenceAnalyzer, dictionary: KoreanDictionary): List<UsedItemDto> {
        val corrected = response.corrections.map { it.sentence }.toSet()
        val clean = response.sentences.filter { it.number !in corrected }.map { it.text }
        return usedByAnalyzer(clean, response.used, analyzer, dictionary)
    }

    /**
     * Las palabras de tu lista en [clean] (oraciones sin errores) que la IA no puso en [used]. Lo usan
     * «Revisar» del diario y la revisión del workbook (desde el 2026-11-30, `WorkbookPractice.cleanSentences`).
     */
    suspend fun usedByAnalyzer(clean: List<String>, used: List<UsedItemDto>, analyzer: SentenceAnalyzer, dictionary: KoreanDictionary): List<UsedItemDto> {
        if (clean.isEmpty()) return emptyList()
        val lemmas = withContext(Dispatchers.Default) {
            runCatching { SentenceLemmas.lemmasIn(analyzer, dictionary, clean) }.getOrDefault(emptySet())
        }
        val named = used.map { it.form }.toSet()
        val namedRefs = used.mapNotNull { it.itemRef }.toSet()
        return lemmas.filter { it !in named }.sorted().mapNotNull { lemma ->
            study.findWord(lemma)?.takeIf { "w${it.id}" !in namedRefs }?.let { w ->
                UsedItemDto(itemRef = "w${w.id}", form = w.baseForm, kind = w.type, correct = true, meaning = w.meaning)
            }
        }
    }

    private suspend fun applyCorrectionNow(
        page: DiaryPage,
        response: CorrectionResponse,
        now: Long,
        replaceReview: Boolean = false,
    ): ApplySummary = db.withWriteTransaction {
        val diary = db.diaryDao()
        // La página se pudo borrar mientras la IA respondía (la revisión sigue aunque salgas): de una
        // página que ya no existe no se guarda nada. Usamos la fila fresca para ver el estado y las sugerencias actuales.
        val current = diary.page(page.id) ?: return@withWriteTransaction ApplySummary(0, 0, 0, 0, 0, 0)
        // Además del estado se mira si la página ya dejó repasos: el estado viaja con cada guardado de
        // la tinta, y uno atrasado podría devolverla a "pendiente" con su uso ya contado.
        val firstReview = current.status != PageStatus.REVIEWED && memory.eventCountForPage(current.id) == 0

        if (replaceReview && !firstReview) {
            val oldEvents = memory.eventsForPage(page.id)
            val affectedBefore = oldEvents.filter { it.rating != null }.map { ItemRef(it.itemType, it.itemId) }.distinct()
            memory.deleteEventsForPage(page.id)
            study.deletePendingWordsForPage(page.id)
            affectedBefore.forEach { recalculateMemory(it) }
            for (ref in affectedBefore) {
                if (memory.get(ref.type, ref.id) != null || memory.eventCountForItem(ref.type, ref.id) > 0) continue
                val source = when (ref.type) {
                    ItemType.WORD -> study.wordsByIds(listOf(ref.id)).firstOrNull()?.source
                    ItemType.GRAMMAR -> study.grammarByIds(listOf(ref.id)).firstOrNull()?.source
                    else -> null
                }
                if (source != ItemSource.DIARY && source != ItemSource.GAP) continue
                diary.unlinkCorrections(ref.type, ref.id)
                if (ref.type == ItemType.WORD) study.deleteWord(ref.id) else db.syncDao().deleteGrammar(ref.id)
            }
        }

        val suggested = ItemRef.decodeList(current.suggestedItems).toSet()
        // Al revisar otra vez (sigues escribiendo después de revisar) solo cuenta lo que esta página
        // no calificó todavía, salvo que el usuario pida explícitamente reemplazar el repaso anterior.
        val linkCandidates = mutableListOf<CorrectionLinkCandidate>()
        val usage = if (firstReview || replaceReview) {
            registerUsage(response.used, suggested, now, page.id, linkCandidates = linkCandidates)
        } else {
            val already = memory.ratedOnPage(page.id).map { ItemRef(it.itemType, it.itemId) }.toSet()
            registerUsage(response.used, suggested, now, page.id, alreadyCounted = already, recordUnused = false, linkCandidates = linkCandidates)
        }

        diary.deleteCorrections(page.id)
        diary.deleteSentences(page.id)
        val tenseBySentence = response.sentences.associate { it.number to it.tense }
        val textBySentence = response.sentences.associate { it.number to it.text }
        response.sentences.forEach { diary.insertSentence(Sentence(pageId = page.id, number = it.number, text = it.text, tense = it.tense)) }
        response.corrections.forEach { c ->
            val explicit = c.itemRef?.let(ItemRef::parse)?.takeUnless { it.isStandard }?.takeIf {
                refMatches(it, listOf(c.original, c.suggestion), inSentence = true)
            }
            val ref = explicit ?: matchCorrectionItem(c, linkCandidates)
            diary.insertCorrection(
                Correction(
                    pageId = page.id, sentence = c.sentence, original = c.original, suggestion = c.suggestion,
                    type = c.type, explanation = repeatNote(c.repeats) + c.explanation, tense = tenseBySentence[c.sentence],
                    itemType = ref?.type, itemId = ref?.id,
                )
            )
        }
        response.naturals.forEach { n ->
            diary.insertCorrection(
                Correction(
                    pageId = page.id, sentence = n.sentence, original = n.original, suggestion = n.suggestion,
                    type = CorrectionType.NATURAL, explanation = n.explanation, tense = tenseBySentence[n.sentence],
                    itemType = null, itemId = null, status = CorrectionStatus.NATURAL,
                )
            )
        }
        response.improvements.forEach { m ->
            diary.insertCorrection(
                Correction(
                    pageId = page.id, sentence = m.sentence, original = textBySentence[m.sentence].orEmpty(),
                    suggestion = if (m.example.isBlank()) m.structure else "${m.structure} — ${m.example}",
                    type = CorrectionType.IMPROVEMENT, explanation = m.explanation, tense = tenseBySentence[m.sentence],
                    itemType = null, itemId = null, status = CorrectionStatus.SUGGESTION,
                )
            )
        }

        response.notes.forEach { n ->
            diary.insertCorrection(
                Correction(
                    pageId = page.id, sentence = n.sentence, original = n.original, suggestion = n.suggestion,
                    type = CorrectionType.MEANING, explanation = n.explanation, tense = tenseBySentence[n.sentence],
                    itemType = null, itemId = null, status = CorrectionStatus.NOTE,
                )
            )
        }

        diary.setPageStatus(page.id, PageStatus.REVIEWED)
        ApplySummary(
            response.corrections.size, usage.reviewed, usage.newWords, usage.newGrammar, usage.pending,
            response.improvements.size, response.notes.size,
            naturals = response.naturals.size,
            repeated = response.corrections.count { it.repeats >= 2 },
        )
    }

    /**
     * Recalcula el estado FSRS de [ref] a partir de su historial restante en `review_events`
     * (y de cualquier semilla de sincronización `seed/...`), igual que `StudyProjection`.
     */
    private suspend fun recalculateMemory(ref: ItemRef) {
        val remaining = memory.ratedEventsForItem(ref.type, ref.id)
        val previous = memory.get(ref.type, ref.id)
        val itemName = when (ref.type) {
            ItemType.WORD -> study.wordsByIds(listOf(ref.id)).firstOrNull()?.baseForm
            ItemType.GRAMMAR -> study.grammarByIds(listOf(ref.id)).firstOrNull()?.pattern
            else -> null
        }
        val seed = itemName?.let { db.syncDao().record("seed/${ref.type}/$it")?.body }
            ?.let { runCatching { JSONArray(it) }.getOrNull() }
        var model = seed?.let {
            Fsrs.Memory(it.getDouble(0), it.getDouble(1), it.getLong(2), it.getInt(3), it.getInt(4))
        }
        var due = seed?.getLong(5) ?: 0L
        for (e in remaining) {
            if (seed != null && e.at <= seed.getLong(2)) continue
            val rating = Fsrs.Rating.entries.firstOrNull { it.value == e.rating } ?: continue
            val next = Fsrs.review(model, rating, e.at)
            model = next.memory
            due = next.dueAt
        }
        if (model == null) {
            if (previous != null) memory.deleteState(ref.type, ref.id)
        } else {
            memory.upsert(
                MemoryState(
                    itemType = ref.type,
                    itemId = ref.id,
                    stability = model.stability,
                    difficulty = model.difficulty,
                    lastReviewAt = model.lastReviewAt,
                    dueAt = due,
                    reps = model.reps,
                    lapses = model.lapses,
                    sentToAnki = previous?.sentToAnki ?: false,
                )
            )
        }
    }

    /**
     * Las correcciones de las últimas dos semanas, sin las de [exceptPage], para que la IA avise si un
     * error se repite: «학교에 → 학교에서 (particula)». Solo errores (sin mejoras, notas ni versiones
     * más naturales), las más recientes primero.
     */
    suspend fun recentErrors(now: Long, exceptPage: Long, limit: Int = 20): List<String> =
        db.diaryDao().recentErrors(now - RECENT_ERRORS_MS, exceptPage, limit)
            .map { "${it.original.trim()} → ${it.suggestion.trim()} (${it.type})" }
            .distinct()


    /**
     * Marca, sin IA, qué estructuras y palabras de una respuesta ya están en tus listas.
     * Las que no, se buscan en el estándar para mostrar su nivel.
     */
    suspend fun annotate(grammar: List<String>, words: List<Pair<String, String>>): List<AnnotatedItem> {
        val myGrammar = if (grammar.isEmpty()) emptyList() else study.allGrammar()
        val out = mutableListOf<AnnotatedItem>()
        for (g in grammar.distinct()) {
            val mine = withContext(Dispatchers.Default) {
                myGrammar.firstOrNull { GrammarKeys.matches(listOf(it.pattern) + it.variants.split(" | "), listOf(g)) }
            }
            out += if (mine != null) {
                AnnotatedItem(g, known = true, level = null, ref = ItemRef(ItemType.GRAMMAR, mine.id), isGrammar = true, meaning = mine.meaning)
            } else {
                val std = standardGrammar(g)
                AnnotatedItem(g, known = false, level = std?.level, ref = std?.let { ItemRef(ItemType.STD_GRAMMAR, it.id.toLong()) }, isGrammar = true, meaning = std?.meaning)
            }
        }
        for ((form, meaning) in words.distinctBy { it.first }) {
            val mine = study.findWord(form)
            out += if (mine != null) {
                AnnotatedItem(form, known = true, level = null, ref = ItemRef(ItemType.WORD, mine.id), isGrammar = false, meaning = meaning)
            } else {
                val std = standardWord(form)
                AnnotatedItem(form, known = false, level = std?.level, ref = std?.let { ItemRef(ItemType.STD_WORD, it.id.toLong()) }, isGrammar = false, meaning = meaning)
            }
        }
        return out
    }

    /**
     * Actualiza FSRS con lo que el estudiante usó. Lo que no está en su base se crea.
     * [suggested]: lo que vio sugerido (cuenta como "Hard" si lo usa); lo sugerido y no usado se registra sin calificación.
     */
    suspend fun applyUsage(used: List<UsedItemDto>, suggested: Set<ItemRef>, now: Long, pageId: Long?): UsageSummary =
        db.withWriteTransaction { registerUsage(used, suggested, now, pageId) }

    /**
     * Aplica a Estudio y FSRS una revisión de página del workbook:
     * - No registra filas `SUGGESTED_UNUSED` por las decenas de palabras/gramáticas impresas de la hoja.
     * - Las palabras/gramáticas nuevas descubiertas entran con `source = ItemSource.WORKBOOK` y significado
     *   del diccionario primero.
     * - Etiqueta cada evento con `originPage = "wb:<sessionId>"` (sincronizable por Drive sin migrar Room):
     *   - Con `replaceReview = false`: al agregar otra página y revisar otra vez, suma solo ítems aún no calificados
     *     por esta sesión (sin contar dos veces los ya revisados).
     *   - Con `replaceReview = true`: borra los eventos de esta sesión, recalcula FSRS desde el historial restante,
     *     limpia altas espurias creadas solo por la lectura mala (sin tocar el vocabulario/gramática impresa del paso 1)
     *     y vuelve a registrar la revisión limpia.
     * - [helpedIndices]: posiciones de [used] que en el chat salieron con ayuda (D-33): cuentan como «difícil».
     */
    suspend fun applyWorkbookUsage(
        sessionId: Long,
        used: List<UsedItemDto>,
        suggested: Set<ItemRef>,
        now: Long,
        replaceReview: Boolean = false,
        protectedWords: Set<String> = emptySet(),
        protectedGrammar: Set<String> = emptySet(),
        helpedIndices: Set<Int> = emptySet(),
    ): UsageSummary = db.withWriteTransaction {
        val origin = workbookOrigin(sessionId)
        val diary = db.diaryDao()
        if (replaceReview) {
            val oldEvents = memory.eventsForOrigin(origin)
            val affectedBefore = oldEvents.filter { it.rating != null }.map { ItemRef(it.itemType, it.itemId) }.distinct()
            memory.deleteEventsForOrigin(origin)
            affectedBefore.forEach { recalculateMemory(it) }
            val cleanProtectedWords = protectedWords.map { it.trim() }.toSet()
            val cleanProtectedGrammar = protectedGrammar.map { it.trim() }.toSet()
            for (ref in affectedBefore) {
                if (memory.get(ref.type, ref.id) != null || memory.eventCountForItem(ref.type, ref.id) > 0) continue
                when (ref.type) {
                    ItemType.WORD -> {
                        val w = study.wordsByIds(listOf(ref.id)).firstOrNull() ?: continue
                        if (w.source != ItemSource.WORKBOOK && w.source != ItemSource.GAP) continue
                        if (w.baseForm in cleanProtectedWords) continue
                        diary.unlinkCorrections(ref.type, ref.id)
                        study.deleteWord(ref.id)
                    }
                    ItemType.GRAMMAR -> {
                        val g = study.grammarByIds(listOf(ref.id)).firstOrNull() ?: continue
                        if (g.source != ItemSource.WORKBOOK && g.source != ItemSource.GAP) continue
                        val forms = listOf(g.pattern) + g.variants.split(" | ").filter { it.isNotBlank() }
                        if (cleanProtectedGrammar.isNotEmpty() && GrammarKeys.matches(forms, cleanProtectedGrammar.toList())) continue
                        diary.unlinkCorrections(ref.type, ref.id)
                        db.syncDao().deleteGrammar(ref.id)
                    }
                }
            }
        }
        val already = if (replaceReview) emptySet() else memory.ratedOnOrigin(origin).map { ItemRef(it.itemType, it.itemId) }.toSet()
        registerUsage(
            used = used,
            suggested = suggested,
            now = now,
            pageId = null,
            originPage = origin,
            alreadyCounted = already,
            recordUnused = false,
            helpedIndices = helpedIndices,
            defaultSource = ItemSource.WORKBOOK,
            preferDictionaryMeaning = true,
        )
    }

    /**
     * La conversación cuenta para el repaso, pero solo con los objetivos de la sesión ([targets]):
     * usado sin ayuda = bien; usado con ayuda ([helped]: salió en una pista, en «¿Cómo digo?» o lo
     * miraste) = difícil; usado mal o corregido ([corrected]) = otra vez. Lo que no usaste no se
     * califica. Un objetivo del catálogo que usaste entra a tu lista, como en el diario.
     * [used] y [corrected] vienen de la revisión de la conversación (ids de los objetivos).
     */
    suspend fun applyConversation(
        targets: List<PromptItem>,
        used: List<UsedItemDto>,
        corrected: Set<String>,
        helped: Set<String>,
        now: Long,
    ): UsageSummary = db.withWriteTransaction {
        val byRef = targets.associateBy { it.ref }
        val fromUsed = used.filter { it.itemRef in byRef }
            .map { u -> if (u.itemRef in corrected) u.copy(correct = false) else u }
        // Corregido aunque la IA no lo haya puesto en "usados": igual lo intentó y falló.
        val onlyCorrected = (corrected - fromUsed.mapNotNull { it.itemRef }.toSet()).mapNotNull { ref ->
            byRef[ref]?.let { t -> UsedItemDto(itemRef = t.ref, form = t.label, kind = if (t.kind == "gramática") "gramatica" else t.kind, correct = false) }
        }
        val helpedRefs = helped.mapNotNull { ItemRef.parse(it) }.toSet()
        val once = CorrectionParser.mergeUsed(fromUsed + onlyCorrected) { it.itemRef }
        registerUsage(once, helpedRefs, now, pageId = null, recordUnused = false)
    }

    /**
     * Escuchar: lo que oyes no se califica (oír no prueba que lo recuerdes), pero lo que preguntaste en
     * una pausa ([asked]) sí dice que no lo sabías. Si está en tu lista vuelve pronto al repaso (otra
     * vez); si es una palabra que no está, queda en «Por revisar» para que decidas.
     */
    suspend fun applyListenQuestions(asked: List<UsedItemDto>, now: Long): ListenSummary = db.withWriteTransaction {
        var again = 0
        var pending = 0
        val myGrammar = study.allGrammar()
        val counted = mutableSetOf<ItemRef>()
        for (a in asked) {
            val form = a.form.trim()
            if (form.isEmpty()) continue
            // Un id que la IA devuelve y no está en tu lista no se califica: se busca por su forma.
            val explicit = a.itemRef?.let(ItemRef::parse)?.takeUnless { it.isStandard }?.takeIf { refMatches(it, listOf(form)) }
            val ref = explicit ?: if (a.isGrammar) {
                findMine(form, myGrammar)?.let { ItemRef(ItemType.GRAMMAR, it.id) }
            } else {
                study.findWord(form)?.let { ItemRef(ItemType.WORD, it.id) }
            }
            if (ref != null) {
                if (!counted.add(ref)) continue
                review(ref, Fsrs.Rating.AGAIN, EventKind.ASKED, now, pageId = null)
                again++
            } else if (!a.isGrammar && study.findPendingWord(form) == null && form.all { it in '가'..'힣' }) {
                study.insertPendingWord(PendingWord(baseForm = form, type = a.kind, meaning = a.meaning, pageId = null, createdAt = now))
                pending++
            }
        }
        ListenSummary(again, pending)
    }

    /**
     * Vista previa sin tocar la base: dice si cada ítem de una conversación externa ya está en Estudio,
     * entrará como nuevo o quedará en «Por revisar» porque no aparece en el diccionario ni en el estándar.
     */
    suspend fun previewExternalChat(
        used: List<ExternalUsedItem>,
        asked: List<ExternalAskedItem>,
    ): ExternalStudyPreview {
        val myWords = study.allWords()
        val wordsByForm = myWords.associateBy { it.baseForm }
        val wordsById = myWords.associateBy { it.id }
        val myGrammar = study.allGrammar()
        val usedActions = linkedMapOf<Pair<String, Boolean>, ExternalStudyAction>()
        for (u in used) {
            val form = u.form.trim()
            if (form.isEmpty()) continue
            val key = form to u.isGrammar
            val explicit = u.itemRef?.let(ItemRef::parse)
            // Mismo criterio que resolve() (D-15): un id explícito solo cuenta si coincide con `form`.
            val matchedWord = if (explicit?.type == ItemType.WORD) {
                wordsById[explicit.id]?.takeIf { wordMatches(it.baseForm, form) }
            } else null
            val matchedStdWord = if (explicit?.type == ItemType.STD_WORD) {
                standardWordById(explicit.id)?.takeIf { wordMatches(it.word, form) }
            } else null
            val matchedGrammar = if (explicit?.type == ItemType.GRAMMAR) {
                myGrammar.find {
                    it.id == explicit.id && GrammarKeys.matches(listOf(it.pattern) + it.variants.split(" | "), listOf(form))
                }
            } else null
            val matchedStdGrammar = if (explicit?.type == ItemType.STD_GRAMMAR) {
                standardGrammarById(explicit.id)?.takeIf { GrammarKeys.matches(listOf(it.form) + it.related, listOf(form)) }
            } else null
            val isGrammarBranch = matchedGrammar != null || matchedStdGrammar != null ||
                (matchedWord == null && matchedStdWord == null && u.isGrammar)
            val action = if (isGrammarBranch) {
                val matchedExisting = matchedGrammar != null || findMine(form, myGrammar) != null
                when {
                    matchedExisting -> ExternalStudyAction.UPDATE_EXISTING
                    matchedStdGrammar != null || standardGrammar(form) != null || looksLikeGrammar(form) -> ExternalStudyAction.ADD_NEW
                    else -> ExternalStudyAction.SKIP
                }
            } else {
                val base = matchedWord?.baseForm ?: matchedStdWord?.word ?: form
                val mine = matchedWord ?: wordsByForm[base]
                when {
                    mine != null -> ExternalStudyAction.UPDATE_EXISTING
                    matchedStdWord != null || standardWord(base) != null -> ExternalStudyAction.ADD_NEW
                    dictionary != null -> if (dictionaryWord(base) != null) ExternalStudyAction.ADD_NEW else ExternalStudyAction.PENDING_REVIEW
                    looksLikeKoreanWord(base) && u.correct -> ExternalStudyAction.ADD_NEW
                    else -> ExternalStudyAction.PENDING_REVIEW
                }
            }
            usedActions[key] = action
        }
        val askedActions = linkedMapOf<Pair<String, Boolean>, ExternalStudyAction>()
        for (a in asked) {
            val form = a.form.trim()
            if (form.isEmpty()) continue
            val key = form to a.isGrammar
            val action = if (a.isGrammar) {
                when {
                    findMine(form, myGrammar) != null -> ExternalStudyAction.UPDATE_EXISTING
                    standardGrammar(form) != null || looksLikeGrammar(form) -> ExternalStudyAction.ADD_NEW
                    else -> ExternalStudyAction.SKIP
                }
            } else {
                when {
                    wordsByForm[form] != null -> ExternalStudyAction.UPDATE_EXISTING
                    standardWord(form) != null -> ExternalStudyAction.ADD_NEW
                    dictionary != null -> if (dictionaryWord(form) != null) ExternalStudyAction.ADD_NEW else ExternalStudyAction.PENDING_REVIEW
                    looksLikeKoreanWord(form) -> ExternalStudyAction.ADD_NEW
                    else -> ExternalStudyAction.PENDING_REVIEW
                }
            }
            askedActions[key] = action
        }
        val newGrammar = (usedActions + askedActions).filter { (item, action) -> item.second && action == ExternalStudyAction.ADD_NEW }
        return ExternalStudyPreview(usedActions, askedActions, unverifiedGrammar(newGrammar.keys.map { it.first }))
    }

    /**
     * Aplica a Estudio y FSRS el resumen seleccionado de una conversación externa (Gemini / ChatGPT / Claude):
     * - [used]: califica en FSRS (`ok && !helped` → GOOD; `ok && helped` → HARD; `!ok` → AGAIN). Lo nuevo y
     *   validado por el diccionario/estándar entra con fuente `conversacion`; lo dudoso va a «Por revisar».
     * - [asked]: si ya estaba en Estudio, marca AGAIN (`preguntada`) para volver pronto; si es nuevo y
     *   validado, entra a Estudio sin estado FSRS («sin usar», para que el diario lo sugiera); si no está
     *   en el diccionario ni en el estándar, queda en «Por revisar». Si ya entró por [used], [used] prevalece.
     *
     * Cada conversación ([sessionId]) cuenta una sola vez: sus eventos llevan `originPage = "xc:<id>"` y, si ya
     * hay alguno, no se vuelve a calificar nada. La marca de la sesión (`fsrsApplied`) se guarda aparte, en su
     * archivo, y si la app se cerraba entre una cosa y la otra la conversación contaba dos veces.
     */
    suspend fun applyExternalChat(
        sessionId: Long,
        used: List<ExternalUsedItem>,
        asked: List<ExternalAskedItem>,
        now: Long,
    ): ExternalStudySummary = db.withWriteTransaction {
        val origin = externalChatOrigin(sessionId)
        if (memory.eventsForOrigin(origin).isNotEmpty()) return@withWriteTransaction ExternalStudySummary(alreadyApplied = true)
        // Lo consultado que entra como nuevo no se califica, pero deja constancia: así también cuenta una sola
        // vez una conversación donde solo preguntaste palabras nuevas.
        suspend fun noteAsked(ref: ItemRef) = memory.insertEvent(
            ReviewEvent(itemType = ref.type, itemId = ref.id, at = now, kind = EventKind.ASKED, rating = null, pageId = null, originPage = origin)
        )
        val usedDtos = used.map { u ->
            UsedItemDto(
                itemRef = u.itemRef,
                form = u.form.trim(),
                kind = u.kind,
                correct = u.correct,
                meaning = u.meaningEs.trim().takeIf { it.isNotEmpty() },
            )
        }
        val helpedIndices = used.indices.filter { used[it].helped }.toSet()
        val counted = mutableSetOf<ItemRef>()
        val pendingForms = mutableSetOf<Pair<String, Boolean>>()
        val usage = registerUsage(
            used = usedDtos,
            suggested = emptySet(),
            now = now,
            pageId = null,
            recordUnused = false,
            helpedIndices = helpedIndices,
            defaultSource = ItemSource.CONVERSATION,
            preferDictionaryMeaning = true,
            countedOut = counted,
            pendingFormsOut = pendingForms,
            originPage = origin,
        )

        var askedAgain = 0
        var askedNewWords = 0
        var askedNewGrammar = 0
        var askedPending = 0
        val myGrammar = study.allGrammar().toMutableList()
        for (a in asked) {
            val form = a.form.trim()
            if (form.isEmpty()) continue
            if (a.isGrammar) {
                val mine = findMine(form, myGrammar)
                if (mine != null) {
                    val ref = ItemRef(ItemType.GRAMMAR, mine.id)
                    if (counted.add(ref)) {
                        review(ref, Fsrs.Rating.AGAIN, EventKind.ASKED, now, pageId = null, originPage = origin)
                        askedAgain++
                    }
                    continue
                }
                val std = standardGrammar(form)
                if (std == null && !looksLikeGrammar(form)) continue
                val pattern = std?.form ?: form
                val existing = study.findGrammar(pattern)
                if (existing != null) {
                    val ref = ItemRef(ItemType.GRAMMAR, existing.id)
                    if (counted.add(ref)) {
                        review(ref, Fsrs.Rating.AGAIN, EventKind.ASKED, now, pageId = null, originPage = origin)
                        askedAgain++
                    }
                    continue
                }
                val point = GrammarPoint(
                    unit = null,
                    level = std?.let { "${it.level}급" } ?: "?",
                    pattern = pattern,
                    variants = (listOf(pattern, form) + std?.related.orEmpty()).distinct().joinToString(" | "),
                    appliesTo = "",
                    meaning = a.meaningEs.trim().takeIf { it.isNotEmpty() } ?: std?.meaning?.takeIf { it.isNotBlank() },
                    source = ItemSource.CONVERSATION,
                )
                val id = study.insertGrammar(point)
                myGrammar += point.copy(id = id)
                counted.add(ItemRef(ItemType.GRAMMAR, id))
                noteAsked(ItemRef(ItemType.GRAMMAR, id))
                askedNewGrammar++
            } else {
                val mine = study.findWord(form)
                if (mine != null) {
                    val ref = ItemRef(ItemType.WORD, mine.id)
                    if (counted.add(ref)) {
                        review(ref, Fsrs.Rating.AGAIN, EventKind.ASKED, now, pageId = null, originPage = origin)
                        askedAgain++
                    }
                    continue
                }
                if ((form to false) in pendingForms) continue
                val std = standardWord(form)
                val dict = if (std == null) dictionaryWord(form) else null
                val valid = std != null || (if (dictionary != null) dict != null else looksLikeKoreanWord(form))
                if (valid) {
                    val type = if (a.kind in WORD_KINDS) a.kind else std?.type ?: dict?.wordType ?: "otro"
                    val meaning = dictionaryMeaning(form, type, a.meaningEs) ?: a.meaningEs.trim().takeIf { it.isNotEmpty() }
                    val id = study.insertWord(
                        Word(
                            baseForm = form,
                            type = type,
                            meaning = meaning,
                            level = std?.let { "${it.level}급" } ?: "desconocido",
                            source = ItemSource.CONVERSATION,
                        )
                    )
                    counted.add(ItemRef(ItemType.WORD, id))
                    noteAsked(ItemRef(ItemType.WORD, id))
                    askedNewWords++
                } else if (form.any { it in '가'..'힣' } && study.findPendingWord(form) == null) {
                    study.insertPendingWord(
                        PendingWord(
                            baseForm = form,
                            type = a.kind,
                            meaning = a.meaningEs.trim().takeIf { it.isNotEmpty() },
                            pageId = null,
                            createdAt = now,
                        )
                    )
                    pendingForms += form to false
                    askedPending++
                }
            }
        }
        ExternalStudySummary(
            reviewedUsed = usage.reviewed,
            newUsedWords = usage.newWords,
            newUsedGrammar = usage.newGrammar,
            askedAgain = askedAgain,
            askedNewWords = askedNewWords,
            askedNewGrammar = askedNewGrammar,
            pending = usage.pending + askedPending,
        )
    }

    private fun wordMatches(base: String, text: String, inSentence: Boolean = false): Boolean {
        if (base == text) return true
        if (inSentence && TargetHelp.stemIn(base, text)) return true
        val dict = dictionary
        if (dict != null) {
            val tokens = if (inSentence) HANGUL_TOKEN.findAll(text).map { it.value } else sequenceOf(text)
            if (tokens.any { token -> dict.baseForms(token).any { it.form == base } }) return true
        }
        return !inSentence && base.length > 1 && base.endsWith("다") && Cloze.conjugated(Cloze.stem(base), text)
    }

    /** Contrasta un identificador de la lista con la pregunta de Escuchar o ambos textos de una corrección. */
    private suspend fun refMatches(ref: ItemRef, texts: List<String>, inSentence: Boolean = false): Boolean =
        when (ref.type) {
            ItemType.WORD -> study.wordsByIds(listOf(ref.id)).firstOrNull()?.let { word ->
                texts.any { wordMatches(word.baseForm, it, inSentence) }
            } == true
            ItemType.GRAMMAR -> study.grammarByIds(listOf(ref.id)).firstOrNull()?.let { grammar ->
                val forms = listOf(grammar.pattern) + grammar.variants.split(" | ")
                GrammarKeys.matches(forms, texts) || (inSentence && texts.any { text ->
                    forms.any { WorkbookCards.matchesGrammar(text, it, dictionary) }
                })
            } == true
            else -> false
        }

    /**
     * Lo que tiene prioridad entre los candidatos (de «Actualizar» y de los objetivos de la
     * conversación), sin forzarlo: la gramática de las lecciones recientes del workbook
     * ([lessonForms]) y lo que fallaste en las últimas dos semanas. Lo de la lección que no está en
     * tu lista va como ítem del catálogo.
     */
    suspend fun priorityItems(now: Long, lessonForms: List<String>, limit: Int = 6): List<ItemRef> {
        val myGrammar = study.allGrammar()
        val lesson = lessonForms.map { it.trim() }.filter { it.isNotEmpty() }.distinct().mapNotNull { form ->
            findMine(form, myGrammar)?.let { ItemRef(ItemType.GRAMMAR, it.id) }
                ?: standardGrammar(form)?.let { ItemRef(ItemType.STD_GRAMMAR, it.id.toLong()) }
        }
        val failed = memory.failedSince(now - RECENT_ERRORS_MS, limit).map { ItemRef(it.itemType, it.itemId) }
        return (lesson + failed).distinct().take(limit)
    }

    /**
     * «Tu nivel»: cobertura de cada nivel del estándar en gramática y vocabulario, y la gramática que
     * te falta hasta [maxLevel]. «Usado bien» = al menos un acierto en el repaso.
     */
    suspend fun levelReport(maxLevel: Int): LevelReport {
        val grammar = study.allGrammar()
        val words = study.allWords()
        val wellGrammar = memory.allOfType(ItemType.GRAMMAR).filter { it.reps > it.lapses }.map { it.itemId }.toSet()
        val wellWords = memory.allOfType(ItemType.WORD).filter { it.reps > it.lapses }.map { it.itemId }.toSet()
        return withContext(Dispatchers.Default) {
            LevelReport(
                LevelEstimate.grammarCoverage(catalog.grammar, grammar, wellGrammar),
                LevelEstimate.wordCoverage(catalog.words, words, wellWords),
                LevelEstimate.missingGrammar(catalog.grammar, grammar, maxLevel.coerceIn(1, 6)),
            )
        }
    }

    /** La muestra de la prueba corta de vocabulario (palabras que no están en tu lista). */
    suspend fun vocabSample(): Map<Int, List<StdWord>> {
        val mine = study.allWordForms().toSet()
        return withContext(Dispatchers.Default) { LevelEstimate.sample(catalog.words, mine) }
    }

    /** Las palabras del estándar con esas formas, sin las que ya están en tu lista (para «Para agregar»). */
    suspend fun missingWords(forms: List<String>): List<StdWord> {
        val mine = study.allWordForms().toSet()
        return withContext(Dispatchers.Default) {
            forms.distinct().filter { it !in mine }.mapNotNull { catalog.word(it) }.sortedWith(compareBy({ it.level }, { it.id }))
        }
    }

    /**
     * «Para agregar»: suma un ítem del estándar a tu lista. Con [known] («Ya lo sé») cuenta como
     * «fácil» y vuelve mucho después; sin él es nuevo y la app te lo va a sugerir. Si ya estaba (o
     * una tuya comparte la clave), usa esa.
     */
    suspend fun addStandard(ref: ItemRef, known: Boolean, now: Long): ItemRef? = db.withWriteTransaction {
        val added: ItemRef? = when (ref.type) {
            ItemType.STD_GRAMMAR -> standardGrammarById(ref.id)?.let { std ->
                findMine(std.form, study.allGrammar())?.let { ItemRef(ItemType.GRAMMAR, it.id) }
                    ?: ItemRef(
                        ItemType.GRAMMAR,
                        study.insertGrammar(
                            GrammarPoint(
                                unit = null, level = "${std.level}급", pattern = std.form,
                                variants = (listOf(std.form) + std.related).distinct().joinToString(" | "),
                                appliesTo = "", meaning = std.meaning.takeIf { it.isNotBlank() }, source = ItemSource.STANDARD,
                            )
                        ),
                    )
            }
            ItemType.STD_WORD -> standardWordById(ref.id)?.let { std ->
                study.findWord(std.word)?.let { ItemRef(ItemType.WORD, it.id) }
                    ?: ItemRef(
                        ItemType.WORD,
                        study.insertWord(Word(baseForm = std.word, type = std.type, level = "${std.level}급", source = ItemSource.STANDARD)),
                    )
            }
            else -> ref
        }
        if (added != null && known) review(added, Fsrs.Rating.EASY, EventKind.DECLARED, now, pageId = null)
        added
    }

    /**
     * «Corregir» en Estudio: una palabra que quedó mal escrita (como «이난», que entró así del diario)
     * pasa a [newForm] con su historial, porque lo que usaste era la palabra que querías. El tipo y el
     * nivel salen del estándar si la tiene. Si [newForm] ya está en tu lista no se juntan: [WordFix.EXISTS],
     * para que quites esta.
     */
    suspend fun correctWord(id: Long, newForm: String): WordFix = db.withWriteTransaction {
        val form = newForm.trim()
        val word = study.wordsByIds(listOf(id)).firstOrNull()
        when {
            word == null || !looksLikeKoreanWord(form) -> WordFix.INVALID
            form == word.baseForm -> WordFix.UNCHANGED
            study.findWord(form) != null -> WordFix.EXISTS
            else -> {
                val std = standardWord(form)
                study.updateWord(
                    word.copy(
                        baseForm = form,
                        type = std?.type?.takeIf { word.type !in WORD_KINDS } ?: word.type,
                        level = std?.let { "${it.level}급" } ?: "desconocido",
                        irregular = null,
                    )
                )
                WordFix.RENAMED
            }
        }
    }

    /**
     * «Quitar de mi lista»: la palabra, su memoria y su historial de repaso. Las correcciones que la
     * nombraban se quedan, sin enlace a ella.
     */
    suspend fun removeWord(id: Long): Unit = db.withWriteTransaction {
        memory.deleteState(ItemType.WORD, id)
        memory.deleteEvents(ItemType.WORD, id)
        db.diaryDao().unlinkCorrections(ItemType.WORD, id)
        study.deleteWord(id)
    }

    /** Busca pistas del diccionario y del estándar para autocompletar «+ Agregar palabra». */
    suspend fun lookupWordDraft(raw: String): WordDraftHint? {
        val base = raw.trim()
        if (base.isEmpty() || base.any { it.isWhitespace() }) return null
        val std = standardWord(base)
        val dict = dictionaryWord(base)
        if (std == null && dict == null) return null
        val type = std?.type ?: dict?.wordType ?: "otro"
        val meaning = dictionaryMeaning(base, type)
        val level = std?.let { "${it.level}급" } ?: "desconocido"
        return WordDraftHint(base, type, meaning, level)
    }

    /** Verifica si [raw] existe como forma base real en el estándar o en el 한국어기초사전. */
    suspend fun checkWord(raw: String, soundAlike: SoundAlike? = null): LexicalIntegrity.WordCheck =
        withContext(Dispatchers.Default) {
            LexicalIntegrity.checkWord(raw, dictionary, catalog, soundAlike)
        }

    /** Verifica si [raw] coincide con el catálogo estándar o con el 한국어기초사전. */
    suspend fun checkGrammar(raw: String): LexicalIntegrity.GrammarCheck =
        withContext(Dispatchers.Default) {
            LexicalIntegrity.checkGrammar(raw, dictionary, catalog)
        }

    /** Busca coincidencias en el estándar y el 한국어기초사전 para autocompletar «+ Agregar gramática». */
    suspend fun suggestGrammarDrafts(raw: String, limit: Int = 6, excludeId: Long? = null): List<GrammarDraftHint> =
        withContext(Dispatchers.Default) {
            val mine = study.allGrammar()
                .filter { excludeId == null || it.id != excludeId }
                .flatMap { g ->
                    listOf(g.pattern) + g.variants.split('|').map { it.trim() }.filter { it.isNotEmpty() }
                }
            GrammarSuggest.search(raw, dictionary, catalog, mine, limit)
        }

    /** IDs de tus palabras que no aparecen ni en el estándar ni en el 한국어기초사전 (para auditar Estudio). */
    suspend fun unverifiedWordIds(list: List<Word>): Set<Long> =
        withContext(Dispatchers.Default) {
            if (dictionary == null) return@withContext emptySet()
            list.filter { !LexicalIntegrity.isKnownWord(it.baseForm, dictionary, catalog) }.map { it.id }.toSet()
        }

    /**
     * De [patterns], las gramáticas que no aparecen ni en el estándar ni en el 한국어기초사전, enteras o por partes.
     * Solo para marcarlas: las que trae la IA entran igual, porque los libros usan formas que ninguno de los dos
     * tiene (D-26).
     */
    suspend fun unverifiedGrammar(patterns: Collection<String>): Set<String> =
        withContext(Dispatchers.Default) {
            if (dictionary == null) return@withContext emptySet()
            patterns.filter { !LexicalIntegrity.isKnownGrammar(it, dictionary, catalog) }.toSet()
        }

    /** Las de [reviews] que entraron nuevas a tu lista en ese repaso y no aparecen en el diccionario. */
    suspend fun unverifiedNewGrammar(reviews: List<RecordedReview>): Set<String> =
        unverifiedGrammar(reviews.filter { it.isNew && it.ref.type == ItemType.GRAMMAR }.map { it.label })

    /**
     * Agrega una palabra manualmente desde Estudio (autocompleta tipo, nivel y significado si faltan).
     * [type] en null: no elegiste ninguno; vale el del estándar o el del diccionario, como en la ficha que
     * ofrece el diálogo, y si nadie la conoce queda como sustantivo, que es lo que se ve marcado.
     */
    suspend fun addManualWord(baseForm: String, type: String?, meaning: String?, level: String?): WordSaveResult {
        val base = baseForm.trim()
        if (base.isEmpty() || base.any { it.isWhitespace() } || !base.any { it in '가'..'힣' }) return WordSaveResult.Invalid
        val std = standardWord(base)
        val resolvedType = if (type == null) std?.type ?: dictionaryWord(base)?.wordType ?: "sustantivo"
        else type.trim().lowercase().takeIf { it in WORD_KINDS || it == "otro" } ?: std?.type ?: "otro"
        val resolvedMeaning = meaning?.trim()?.takeIf { it.isNotEmpty() } ?: dictionaryMeaning(base, resolvedType)
        val resolvedLevel = level?.trim()?.takeIf { it.isNotEmpty() && it != "desconocido" }
            ?: std?.let { "${it.level}급" } ?: "desconocido"
        return db.withWriteTransaction {
            if (study.findWord(base) != null) return@withWriteTransaction WordSaveResult.Exists
            val word = Word(
                baseForm = base,
                type = resolvedType,
                meaning = resolvedMeaning,
                level = resolvedLevel,
                source = ItemSource.MANUAL,
            )
            WordSaveResult.Saved(word.copy(id = study.insertWord(word)))
        }
    }

    /** Edita forma, tipo, significado y nivel de una palabra conservando su historial FSRS. */
    suspend fun updateWord(id: Long, baseForm: String, type: String, meaning: String?, level: String?): WordSaveResult {
        val base = baseForm.trim()
        if (base.isEmpty() || base.any { it.isWhitespace() } || !base.any { it in '가'..'힣' }) return WordSaveResult.Invalid
        val std = standardWord(base)
        return db.withWriteTransaction {
            val current = study.wordsByIds(listOf(id)).firstOrNull() ?: return@withWriteTransaction WordSaveResult.Invalid
            if (base != current.baseForm && study.findWord(base) != null) return@withWriteTransaction WordSaveResult.Exists
            val resolvedType = type.trim().lowercase().takeIf { it in WORD_KINDS || it == "otro" } ?: current.type
            val resolvedLevel = level?.trim()?.takeIf { it.isNotEmpty() }
                ?: std?.let { "${it.level}급" } ?: current.level
            val updated = current.copy(
                baseForm = base,
                type = resolvedType,
                meaning = meaning?.trim()?.takeIf { it.isNotEmpty() },
                level = resolvedLevel,
            )
            study.updateWord(updated)
            WordSaveResult.Saved(updated)
        }
    }

    /** Agrega un punto de gramática manualmente desde Estudio. */
    suspend fun addManualGrammar(
        pattern: String,
        level: String,
        unit: Int?,
        meaning: String?,
        variants: String,
        example: String?,
    ): GrammarSaveResult {
        val clean = pattern.trim()
        if (!looksLikeGrammar(clean)) return GrammarSaveResult.Invalid
        val std = standardGrammar(clean)
        val resolvedLevel = level.trim().ifEmpty { std?.let { "${it.level}급" } ?: "?" }
        val resolvedMeaning = meaning?.trim()?.takeIf { it.isNotEmpty() } ?: std?.meaning?.takeIf { it.isNotBlank() }
        val resolvedVariants = variants.split('|').map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { listOf(clean) + std?.related.orEmpty() }
            .distinct()
            .joinToString(" | ")
        return db.withWriteTransaction {
            if (study.findGrammar(clean) != null) return@withWriteTransaction GrammarSaveResult.Exists
            val point = GrammarPoint(
                unit = unit,
                level = resolvedLevel,
                pattern = clean,
                variants = resolvedVariants,
                appliesTo = "",
                meaning = resolvedMeaning,
                example = example?.trim()?.takeIf { it.isNotEmpty() },
                source = ItemSource.MANUAL,
            )
            GrammarSaveResult.Saved(point.copy(id = study.insertGrammar(point)))
        }
    }

    /** Edita patrón, nivel, unidad, significado, variantes y ejemplo de una gramática. */
    suspend fun updateGrammar(
        id: Long,
        pattern: String,
        level: String,
        unit: Int?,
        meaning: String?,
        variants: String,
        example: String?,
    ): GrammarSaveResult {
        val clean = pattern.trim()
        if (!looksLikeGrammar(clean)) return GrammarSaveResult.Invalid
        return db.withWriteTransaction {
            val current = study.grammarByIds(listOf(id)).firstOrNull() ?: return@withWriteTransaction GrammarSaveResult.Invalid
            if (clean != current.pattern && study.findGrammar(clean) != null) return@withWriteTransaction GrammarSaveResult.Exists
            val resolvedVariants = variants.split('|').map { it.trim() }.filter { it.isNotEmpty() }
                .ifEmpty { listOf(clean) }
                .distinct()
                .joinToString(" | ")
            val updated = current.copy(
                unit = unit,
                level = level.trim().ifEmpty { current.level },
                pattern = clean,
                variants = resolvedVariants,
                meaning = meaning?.trim()?.takeIf { it.isNotEmpty() },
                example = example?.trim()?.takeIf { it.isNotEmpty() },
            )
            db.syncDao().updateGrammar(updated)
            GrammarSaveResult.Saved(updated)
        }
    }

    /** Quita un punto de gramática de tu lista junto con su memoria y su historial de repaso. */
    suspend fun removeGrammar(id: Long): Unit = db.withWriteTransaction {
        memory.deleteState(ItemType.GRAMMAR, id)
        memory.deleteEvents(ItemType.GRAMMAR, id)
        db.diaryDao().unlinkCorrections(ItemType.GRAMMAR, id)
        db.syncDao().deleteGrammar(id)
    }

    /**
     * Trae palabras nuevas desde tus mazos propios de `Coreano` (sin Evita) hacia Estudio.
     * Entran sin repaso previo en el diario para que Diario y Escenas las sugieran al escribir.
     */
    suspend fun importFromAnki(items: List<AnkiImportWord>): Int {
        if (items.isEmpty()) return 0
        val prepared = items.distinctBy { it.baseForm.trim() }.mapNotNull { item ->
            val base = item.baseForm.trim()
            if (base.isEmpty() || !base.any { it in '가'..'힣' }) return@mapNotNull null
            val std = standardWord(base)
            val dict = if (std == null) dictionaryWord(base) else null
            // El del diccionario es más amplio que el del estándar: solo vale si el estándar no tiene la palabra.
            val level = item.level.takeUnless { it.isBlank() || it == "desconocido" || (std != null && it in AnkiDecks.DICTIONARY_LEVELS) }
                ?: std?.let { "${it.level}급" } ?: "desconocido"
            val type = item.type.takeIf { it in WORD_KINDS } ?: std?.type ?: dict?.wordType ?: "otro"
            val english = item.meaningEn?.trim().orEmpty()
            // Van los dos idiomas (D-28). El español es el de la tarjeta o, si solo está en inglés, el del diccionario que dice lo mismo.
            val spanish = item.meaning?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (english.isEmpty()) dictionaryMeaning(base, type) else dictionaryMeaningFor(base, english)
            val meaning = BothMeanings.join(spanish, english)
            Word(baseForm = base, type = type, meaning = meaning, level = level, source = ItemSource.ANKI)
        }
        return db.withWriteTransaction {
            var added = 0
            for (w in prepared) {
                if (study.findWord(w.baseForm) != null) continue
                study.insertWord(w)
                added++
            }
            added
        }
    }

    /**
     * De tus palabras ([mine]), las que tienen de significado solo el inglés de su tarjeta de Anki ([cards]), con el español
     * que les falta: el de la tarjeta o el del diccionario que dice lo mismo. No cuentan las que cambiaste tú ni las que no se
     * sabe cuál es. Solo mira; las cambia [addSpanish] (D-29). No consulta la base: la pantalla ya las tiene, y una consulta
     * que empieza justo al cerrar la ventana la deja abierta.
     */
    suspend fun missingSpanish(cards: List<AnkiImportWord>, mine: List<Word>): List<MissingSpanish> {
        val byForm = cards.filter { !it.meaningEn.isNullOrBlank() }.associateBy { it.baseForm.trim() }
        if (byForm.isEmpty()) return emptyList()
        return mine.mapNotNull { w ->
            val card = byForm[w.baseForm] ?: return@mapNotNull null
            val now = w.meaning?.trim().orEmpty()
            if (now.isEmpty() || now != card.meaningEn?.trim()) return@mapNotNull null
            val spanish = card.meaning?.trim()?.takeIf { it.isNotEmpty() } ?: dictionaryMeaningFor(w.baseForm, now)
            val both = BothMeanings.join(spanish, now)?.takeUnless { it.equals(now, ignoreCase = true) } ?: return@mapNotNull null
            MissingSpanish(w.id, w.baseForm, now, both)
        }
    }

    /** Pone el español a las que elegiste de [missingSpanish]. Dice cuántas; una que cambió mientras tanto queda como está. */
    suspend fun addSpanish(chosen: List<MissingSpanish>): Int = db.withWriteTransaction {
        chosen.count { c ->
            val word = study.wordsByIds(listOf(c.id)).firstOrNull()?.takeIf { it.meaning?.trim() == c.now } ?: return@count false
            study.updateWord(word.copy(meaning = c.both))
            true
        }
    }

    /** ¿Esta palabra (forma de diccionario) ya está en tu lista? */
    suspend fun hasWord(form: String): Boolean = study.findWord(form.trim()) != null

    /**
     * Una palabra que tocaste en el repaso rápido y no conocías: entra a tu lista como nueva, sin
     * contar como repaso, así la app te la sugiere y la trae al repaso como algo que nunca usaste. El
     * tipo y el nivel salen del estándar si la tiene; si no, del tipo que dijo la IA.
     */
    suspend fun addLookedUpWord(form: String, type: String?, meaning: String?): ItemRef = db.withWriteTransaction {
        val base = form.trim()
        val id = study.findWord(base)?.id ?: run {
            val std = standardWord(base)
            val kind = type?.trim()?.lowercase()?.takeIf { it in WORD_KINDS } ?: std?.type ?: "otro"
            study.insertWord(
                Word(baseForm = base, type = kind, meaning = meaning?.trim(), level = std?.let { "${it.level}급" } ?: "desconocido", source = ItemSource.REVIEW)
            )
        }
        ItemRef(ItemType.WORD, id)
    }

    /**
     * Tus oraciones con un ítem, de las páginas (diario y escenas) donde lo usaste, ya corregidas con
     * las correcciones de cada página y filtradas estrictamente a las que de verdad usan el ítem
     * (nunca devuelve oraciones ajenas de la misma página). Y las correcciones que tuvo («원래 → 수정»).
     */
    suspend fun itemUsage(
        ref: ItemRef,
        label: String,
        limit: Int = 3,
        analyzer: SentenceAnalyzer? = null,
    ): ItemUsage {
        val diary = db.diaryDao()
        val pages = memory.pagesUsing(ref.type, ref.id, 6)
        val form = label.trim()
        val dict = dictionary
        val wordKind = if (ref.type == ItemType.WORD) {
            val type = study.wordsByIds(listOf(ref.id)).firstOrNull()?.type
            val isVerb = type == "verbo" || type == "adjetivo" ||
                (type == null && form.length > 1 && form.endsWith("다")) ||
                (dict != null && dict.entries(form).any { !it.grammar && it.isVerb })
            if (isVerb) ClozeKind.VERB else ClozeKind.WORD
        } else ClozeKind.GRAMMAR
        val knownInDict = dict != null && ref.type == ItemType.WORD && dict.entries(form).any { !it.grammar }
        val grammarKeys = if (ref.type == ItemType.GRAMMAR) GrammarKeys.keys(form).map { it.substringAfter(':') } else emptyList()

        fun matches(text: String): Boolean {
            if (form.isEmpty() || text.isEmpty()) return false
            return when (ref.type) {
                ItemType.GRAMMAR -> when {
                    dict != null -> WorkbookCards.matchesGrammar(text, form, dict)
                    else -> Cloze.blankIn(text, form, ClozeKind.GRAMMAR) != null ||
                        grammarKeys.any { k -> k.length >= 2 && text.replace(" ", "").contains(k) }
                }
                else -> when {
                    dict != null && knownInDict ->
                        runCatching { DictionaryCloze.wordBlank(dict, text, form, wordKind, analyzer) }.getOrNull() != null
                    else -> Cloze.blankIn(text, form, wordKind) != null || TargetHelp.stemIn(form, text)
                }
            }
        }

        val matching = mutableListOf<String>()
        if (pages.isNotEmpty()) {
            val byPage = diary.sentencesOf(pages).groupBy { it.pageId }
            for (page in pages) {
                val fixes = diary.corrections(page).filter {
                    it.status == CorrectionStatus.PENDING || it.status == CorrectionStatus.REWRITTEN
                }
                for (s in byPage[page].orEmpty()) {
                    val corrected = Cloze.applyCorrections(
                        s.text.trim(),
                        fixes.filter { it.sentence == s.number }.map { it.original to it.suggestion },
                    ).trim()
                    if (corrected.isNotEmpty() && matches(corrected)) matching += corrected
                }
            }
        }
        val corrections = diary.correctionsForItem(ref.type, ref.id, limit).map { "${it.original.trim()} → ${it.suggestion.trim()}" }
        return ItemUsage(matching.distinct().take(limit), corrections)
    }

    /**
     * Repaso rápido: hasta [limit] ítems de tu lista para completar en una oración. Primero lo que te
     * toca repasar (lo que menos recuerdas) y unos pocos que nunca usaste (gramática de tus niveles y
     * palabras). Cada uno trae, si la hay, una oración tuya ya corregida donde aparece; si no, la IA
     * escribe una. No entra lo que repasaste en las últimas 12 horas.
     */
    suspend fun quickReviewTargets(
        now: Long,
        grammarLevels: List<String>,
        limit: Int = 10,
        random: Random = Random.Default,
        analyzer: SentenceAnalyzer? = null,
    ): List<ClozeTarget> {
        val wordStates = memory.allOfType(ItemType.WORD)
        val grammarStates = memory.allOfType(ItemType.GRAMMAR)
        val recent = now - 12 * 60 * 60 * 1000L
        fun recall(s: MemoryState) = Fsrs.retrievabilityAt(Fsrs.Memory(s.stability, s.difficulty, s.lastReviewAt, s.reps, s.lapses), now)
        val due = (wordStates + grammarStates)
            .filter { it.dueAt <= now && it.lastReviewAt < recent }
            .sortedBy { recall(it) }
            .map { ItemRef(it.itemType, it.itemId) }
        val seenWords = wordStates.map { it.itemId }.toSet()
        val seenGrammar = grammarStates.map { it.itemId }.toSet()
        val unseenGrammar = study.grammarIdsForLevels(grammarLevels).filter { it !in seenGrammar }.shuffled(random).map { ItemRef(ItemType.GRAMMAR, it) }
        val unseenWords = study.allWordIds().filter { it !in seenWords }.shuffled(random).map { ItemRef(ItemType.WORD, it) }
        // Lo nuevo, mezclado: una gramática y dos palabras.
        val unseen = buildList {
            val g = ArrayDeque(unseenGrammar)
            val w = ArrayDeque(unseenWords)
            while (g.isNotEmpty() || w.isNotEmpty()) {
                g.removeFirstOrNull()?.let { add(it) }
                repeat(2) { w.removeFirstOrNull()?.let { add(it) } }
            }
        }
        val picked = QuickReviewPick.pick(due, unseen, limit)
        val words = study.wordsByIds(picked.filter { it.type == ItemType.WORD }.map { it.id }).associateBy { it.id }
        val grammar = study.grammarByIds(picked.filter { it.type == ItemType.GRAMMAR }.map { it.id }).associateBy { it.id }
        return picked.mapNotNull { ref ->
            val target = when (ref.type) {
                ItemType.WORD -> words[ref.id]?.let { w ->
                    val kind = if (w.type == "verbo" || w.type == "adjetivo") ClozeKind.VERB else ClozeKind.WORD
                    ClozeTarget(ref.code, w.baseForm, kind, w.meaning)
                }
                else -> grammar[ref.id]?.let { g -> ClozeTarget(ref.code, g.pattern, ClozeKind.GRAMMAR, g.meaning) }
            } ?: return@mapNotNull null
            val own = ownSentence(ref, target.label, target.kind, analyzer)
            if (own == null) target else target.copy(sentence = own.first, blank = own.second)
        }
    }

    /**
     * Una oración tuya donde está el ítem, con sus correcciones aplicadas (la versión buena), de la
     * página más reciente donde lo usaste. Null si no hay o si el celular no encuentra dónde está.
     */
    private suspend fun ownSentence(ref: ItemRef, label: String, kind: ClozeKind, analyzer: SentenceAnalyzer? = null): Pair<String, ClozeBlank>? {
        val pages = memory.pagesUsing(ref.type, ref.id, 6)
        if (pages.isEmpty()) return null
        val diary = db.diaryDao()
        val sentences = diary.sentencesOf(pages).groupBy { it.pageId }
        for (page in pages) {
            val fixes = diary.corrections(page).filter { it.status == CorrectionStatus.PENDING || it.status == CorrectionStatus.REWRITTEN }
            for (s in sentences[page].orEmpty()) {
                val text = Cloze.applyCorrections(s.text.trim(), fixes.filter { it.sentence == s.number }.map { it.original to it.suggestion })
                // Con el diccionario también los irregulares (고팠다, 덥군요) y la gramática escrita de
                // otra forma (-ㄹ 수 있다), que antes no se encontraban.
                // Con el analizador (Kiwi) decide la oración: en «사과를 사는 사람» no está 살다. Sin él
                // (no está bajado: celular nuevo, tras «Quitar»), las palabras van igual por el
                // diccionario y no por la comparación a ojo de [Cloze.blankIn], que ponía el hueco de
                // 읽다 en 있어요, el de 같다 en 갔어요 y el de 일 en 일요일, y el repaso calificaba mal.
                val dict = dictionary
                val blank = if (dict != null && kind != ClozeKind.GRAMMAR) {
                    runCatching { DictionaryCloze.wordBlank(dict, text, label, kind, analyzer) }.getOrNull() ?: continue
                } else {
                    Cloze.blankIn(text, label, kind)
                        ?: dict?.let { d -> runCatching { DictionaryCloze.blank(d, text, label, kind) }.getOrNull() }
                        ?: continue
                }
                return text to blank
            }
        }
        return null
    }

    /** El resultado de una tarjeta del repaso rápido, al momento: si sales a la mitad, lo hecho ya cuenta. */
    suspend fun applyQuickReview(code: String, rating: Fsrs.Rating, now: Long): Unit = db.withWriteTransaction {
        val ref = ItemRef.parse(code)
        if (ref != null && !ref.isStandard) review(ref, rating, EventKind.QUICK_REVIEW, now, pageId = null)
    }

    /**
     * El trabajo de [applyUsage]. Quien llama ya abrió la transacción. [alreadyCounted]: lo que esta
     * página ya calificó (no se califica dos veces). Con [recordUnused] se anota lo sugerido que no usaste.
     */
    private suspend fun registerUsage(
        used: List<UsedItemDto>,
        suggested: Set<ItemRef>,
        now: Long,
        pageId: Long?,
        alreadyCounted: Set<ItemRef> = emptySet(),
        recordUnused: Boolean = true,
        linkCandidates: MutableList<CorrectionLinkCandidate>? = null,
        helpedIndices: Set<Int> = emptySet(),
        defaultSource: String = ItemSource.DIARY,
        preferDictionaryMeaning: Boolean = false,
        countedOut: MutableSet<ItemRef>? = null,
        pendingFormsOut: MutableSet<Pair<String, Boolean>>? = null,
        originPage: String? = null,
    ): UsageSummary {
        var newWords = 0
        var newGrammar = 0
        var pending = 0
        val myGrammar = study.allGrammar().toMutableList()
        // La IA a veces nombra lo mismo dos veces, una bien y otra mal. Primero se junta todo y después se
        // califica cada ítem una sola vez: si falló en una, es un fallo; si en una tuvo ayuda, «difícil».
        // Antes valía la primera, y un error podía contar como acierto.
        val uses = linkedMapOf<ItemRef, ItemUse>()
        for ((index, u) in used.withIndex()) {
            val resolved = resolve(
                u, suggested, myGrammar, pageId, now,
                defaultSource = defaultSource,
                preferDictionaryMeaning = preferDictionaryMeaning,
                onPending = {
                    pending++
                    pendingFormsOut?.add(u.form.trim() to u.isGrammar)
                },
            ) ?: continue
            linkCandidates?.add(CorrectionLinkCandidate(resolved.ref, resolved.form, resolved.variants, u.correct))
            if (resolved.ref in alreadyCounted) continue
            // Sin id de la IA (p. ej. en el workbook) se compara el ítem encontrado con lo que viste.
            val wasSuggested = resolved.wasSuggested || resolved.ref in suggested || index in helpedIndices
            val before = uses[resolved.ref]
            uses[resolved.ref] = ItemUse(
                isNew = before?.isNew ?: resolved.isNew,
                correct = u.correct && before?.correct != false,
                helped = wasSuggested || before?.helped == true,
            )
        }
        for ((ref, use) in uses) {
            val rating = when {
                !use.correct -> Fsrs.Rating.AGAIN
                // Usarlo tras verlo sugerido o con ayuda es reconocimiento, no recuerdo libre: cuenta como "Hard".
                use.helped -> Fsrs.Rating.HARD
                else -> Fsrs.Rating.GOOD
            }
            val kind = when {
                use.isNew -> EventKind.DISCOVERED
                !use.correct -> EventKind.INCORRECT
                use.helped -> EventKind.CORRECT_SUGGESTED
                else -> EventKind.CORRECT_SPONTANEOUS
            }
            review(ref, rating, kind, now, pageId, originPage)
            if (use.isNew) {
                if (ref.type == ItemType.WORD) newWords++ else newGrammar++
            }
        }
        countedOut?.addAll(uses.keys)
        // Sugerido y no usado: se registra sin calificación. No es un fallo.
        if (recordUnused) {
            (suggested.filterNot { it.isStandard }.toSet() - uses.keys).forEach { ref ->
                memory.insertEvent(ReviewEvent(itemType = ref.type, itemId = ref.id, at = now, kind = EventKind.SUGGESTED_UNUSED, rating = null, pageId = pageId))
            }
        }
        return UsageSummary(uses.size, newWords, newGrammar, pending)
    }

    /** Cómo te fue con un ítem en toda la revisión, aunque la IA lo haya nombrado varias veces. */
    private data class ItemUse(val isNew: Boolean, val correct: Boolean, val helped: Boolean)

    /**
     * Palabras impresas en una página del workbook: se agregan a la base como "vistas" (con su nivel del
     * estándar) pero SIN contar como repaso. Cuentan para FSRS solo cuando el estudiante las usa.
     */
    suspend fun registerSeenWords(vocab: List<UsedItemDto>): Int = db.withWriteTransaction {
        var added = 0
        for (v in vocab.distinctBy { it.form.trim() }) {
            val base = v.form.trim()
            if (base.isEmpty() || v.isGrammar || study.findWord(base) != null) continue
            val std = standardWord(base)
            val dict = if (std == null) dictionaryWord(base) else null
            // Impresas en el libro: si no está en el estándar ni en el diccionario, la foto se leyó mal.
            if (std == null && (if (dictionary != null) dict == null else !looksLikeKoreanWord(base))) continue
            val type = if (v.kind in WORD_KINDS) v.kind else std?.type ?: dict?.wordType ?: "otro"
            study.insertWord(
                Word(
                    // El diccionario primero, como en el resto de la app; lo de la IA elige entre sus significados y
                    // va solo si no la tiene.
                    baseForm = base, type = type, meaning = dictionaryMeaning(base, type, v.meaning) ?: v.meaning,
                    level = std?.let { "${it.level}급" } ?: "desconocido",
                    source = ItemSource.WORKBOOK,
                )
            )
            added++
        }
        added
    }

    /** ¿Ya está en tu lista? Mismo criterio que al registrar uso: tu forma, luego la del estándar y sus relacionadas. */
    private suspend fun findMine(form: String, myGrammar: List<GrammarPoint>): GrammarPoint? = withContext(Dispatchers.Default) {
        fun match(forms: List<String>) = myGrammar.firstOrNull { g -> GrammarKeys.matches(listOf(g.pattern) + g.variants.split(" | "), forms) }
        match(listOf(form)) ?: catalog.grammar(listOf(form))?.let { std -> match(listOf(std.form) + std.related) }
    }

    /** De estas formas, cuáles ya están en tu lista de gramática. */
    suspend fun knownGrammar(forms: List<String>): Set<String> {
        if (forms.isEmpty()) return emptySet()
        val mine = study.allGrammar()
        return forms.filter { findMine(it, mine) != null }.toSet()
    }

    /**
     * Gramática que elegiste de una página del workbook (p. ej. la que enseña la lección).
     * Entra a tu lista sin contar como repaso, para que el diario te la sugiera. Devuelve lo agregado por forma de la página.
     */
    suspend fun registerWorkbookGrammar(items: List<WorkbookGrammar>, unit: Int?): Map<String, GrammarPoint> = db.withWriteTransaction {
        val mine = study.allGrammar().toMutableList()
        val added = linkedMapOf<String, GrammarPoint>()
        for (g in items.distinctBy { it.form.trim() }) {
            val form = g.form.trim()
            if (form.isEmpty() || findMine(form, mine) != null) continue
            val std = standardGrammar(form)
            if (std == null && !looksLikeGrammar(form)) continue
            val pattern = std?.form ?: form
            if (study.findGrammar(pattern) != null) continue
            val point = GrammarPoint(
                unit = unit,
                level = std?.let { "${it.level}급" } ?: "?",
                pattern = pattern,
                // Se guarda también la forma del libro, para reconocerla igual que aparece ahí.
                variants = (listOf(pattern, form) + (std?.related ?: emptyList())).distinct().joinToString(" | "),
                appliesTo = "",
                meaning = g.meaning ?: std?.meaning?.takeIf { it.isNotBlank() },
                source = ItemSource.WORKBOOK,
            )
            val stored = point.copy(id = study.insertGrammar(point))
            mine += stored
            added[g.form] = stored
        }
        added
    }

    suspend fun allGrammarPoints(): List<GrammarPoint> = study.allGrammar()

    /**
     * Tu gramática (la de tus niveles, la detectada y la que practicaste), para que la IA proponga combinaciones
     * con ella: aparte, la que ya practicaste y la que no. Ver [LessonContext.previousGrammar].
     */
    suspend fun previousGrammar(levels: List<String>, focus: List<String>): LessonContext.Studied {
        val poolIds = study.grammarIdsForLevels(levels).toSet()
        val states = memory.allOfType(ItemType.GRAMMAR).associateBy { it.itemId }
        val pool = study.allGrammar().filter { it.id in poolIds || it.id in states }
        return withContext(Dispatchers.Default) { LessonContext.previousGrammar(pool, states, focus) }
    }

    private data class Resolved(
        val ref: ItemRef,
        val isNew: Boolean,
        val wasSuggested: Boolean,
        val form: String,
        val variants: List<String> = emptyList(),
    )

    /** Encuentra o crea el ítem usado. Devuelve null si quedó en "Por revisar". */
    private suspend fun resolve(
        u: UsedItemDto,
        suggested: Set<ItemRef>,
        myGrammar: MutableList<GrammarPoint>,
        pageId: Long?,
        now: Long,
        onPending: () -> Unit,
        defaultSource: String = ItemSource.DIARY,
        preferDictionaryMeaning: Boolean = false,
    ): Resolved? {
        val form = u.form.trim()
        val explicit = u.itemRef?.let(ItemRef::parse)
        fun acceptsWord(base: String) = form.isEmpty() || wordMatches(base, form)
        fun acceptsGrammar(forms: List<String>) = form.isEmpty() || GrammarKeys.matches(forms, listOf(form))
        val word = if (explicit?.type == ItemType.WORD) {
            study.wordsByIds(listOf(explicit.id)).firstOrNull()?.takeIf { acceptsWord(it.baseForm) }
        } else null
        val grammar = if (explicit?.type == ItemType.GRAMMAR) {
            myGrammar.find { it.id == explicit.id && acceptsGrammar(listOf(it.pattern) + it.variants.split(" | ")) }
        } else null
        val stdWord = if (explicit?.type == ItemType.STD_WORD) {
            standardWordById(explicit.id)?.takeIf { acceptsWord(it.word) }
        } else null
        val stdGrammar = if (explicit?.type == ItemType.STD_GRAMMAR) {
            standardGrammarById(explicit.id)?.takeIf { acceptsGrammar(listOf(it.form) + it.related) }
        } else null
        if (form.isEmpty() && word == null && grammar == null && stdWord == null && stdGrammar == null) return null

        if (grammar != null || stdGrammar != null || (word == null && stdWord == null && u.isGrammar)) {
            val std = stdGrammar ?: standardGrammar(grammar?.pattern ?: form)
            val directForms = if (stdGrammar == null) listOf(form) else listOf(stdGrammar.form) + stdGrammar.related
            val forms = directForms + listOfNotNull(std?.form) + std?.related.orEmpty()
            fun findByForms(keys: List<String>) = myGrammar.firstOrNull {
                GrammarKeys.matches(listOf(it.pattern) + it.variants.split(" | "), keys)
            }
            val mine = grammar ?: findByForms(directForms) ?: std?.let { findByForms(listOf(it.form) + it.related) }
            val resolvedForms = forms + listOfNotNull(mine?.pattern) + mine?.variants?.split(" | ").orEmpty()
            val wasSuggested = suggested.any { ref ->
                when (ref.type) {
                    ItemType.GRAMMAR -> ref.id == mine?.id
                    ItemType.STD_GRAMMAR -> ref.id == std?.id?.toLong() || standardGrammarById(ref.id)?.let {
                        GrammarKeys.matches(listOf(it.form) + it.related, resolvedForms)
                    } == true
                    else -> false
                }
            }
            if (mine != null) {
                return Resolved(ItemRef(ItemType.GRAMMAR, mine.id), false, wasSuggested, mine.pattern, mine.variants.split(" | "))
            }
            if (std == null && !looksLikeGrammar(u.form)) return null
            val point = GrammarPoint(
                unit = null,
                level = std?.let { "${it.level}급" } ?: "?",
                pattern = std?.form ?: u.form.trim(),
                variants = (listOfNotNull(std?.form ?: u.form.trim()) + (std?.related ?: emptyList())).joinToString(" | "),
                appliesTo = "",
                meaning = u.meaning ?: std?.meaning?.takeIf { it.isNotBlank() },
                source = if (wasSuggested) ItemSource.GAP else defaultSource,
            )
            study.findGrammar(point.pattern)?.let {
                return Resolved(ItemRef(ItemType.GRAMMAR, it.id), false, wasSuggested, form = it.pattern, variants = it.variants.split(" | "))
            }
            val id = study.insertGrammar(point)
            myGrammar += point.copy(id = id)
            return Resolved(ItemRef(ItemType.GRAMMAR, id), isNew = true, wasSuggested = wasSuggested, form = point.pattern, variants = point.variants.split(" | "))
        }

        // 3. Palabra: tu base, luego el estándar (para el nivel), luego validación simple.
        val base = word?.baseForm ?: stdWord?.word ?: form
        val std = stdWord ?: standardWord(base)
        val mine = word ?: study.findWord(base)
        val wasSuggested = (std != null && ItemRef(ItemType.STD_WORD, std.id.toLong()) in suggested) ||
            (mine != null && ItemRef(ItemType.WORD, mine.id) in suggested)
        if (mine != null) return Resolved(ItemRef(ItemType.WORD, mine.id), false, wasSuggested, mine.baseForm)
        val dict = if (std == null) dictionaryWord(base) else null
        // Lo que no está en el estándar ni en el 한국어기초사전 va a «Por revisar»: puede ser una palabra
        // mal escrita o mal leída (así entró «이난», pedido por Jorge el 2026-11-21). Sin diccionario
        // (tests): lo que no parece palabra, o lo que usaste mal.
        val doubtful = if (dictionary != null) std == null && dict == null else std == null && (!looksLikeKoreanWord(base) || !u.correct)
        if (doubtful) {
            if (study.findPendingWord(base) == null) {
                study.insertPendingWord(PendingWord(baseForm = base, type = u.kind, meaning = u.meaning, pageId = pageId, createdAt = now))
                onPending()
            }
            return null
        }
        val type = if (u.kind in WORD_KINDS) u.kind else std?.type ?: dict?.wordType ?: "otro"
        val resolvedMeaning = if (preferDictionaryMeaning) dictionaryMeaning(base, type, u.meaning) ?: u.meaning else u.meaning ?: dictionaryMeaning(base, type)
        val id = study.insertWord(
            Word(
                baseForm = base, type = type, meaning = resolvedMeaning,
                level = std?.let { "${it.level}급" } ?: "desconocido",
                source = if (wasSuggested) ItemSource.GAP else defaultSource,
            )
        )
        return Resolved(ItemRef(ItemType.WORD, id), isNew = true, wasSuggested = wasSuggested, form = base)
    }

    /** La palabra en el 한국어기초사전 (la más común si hay homónimos); null si no está o no hay diccionario. */
    private suspend fun dictionaryWord(form: String): DictEntry? =
        dictionary?.let { d -> withContext(Dispatchers.Default) { d.entries(form).firstOrNull { !it.grammar } } }

    /**
     * La traducción corta del diccionario, en el español de Perú: la del significado que dijo la IA ([hint]; manda lo
     * primero que dijo, como en las tarjetas, D-23) o la de su [type] (D-22); si no deciden nada, el primer sentido de la
     * más común: aquí nunca va lo de la IA.
     */
    private suspend fun dictionaryMeaning(form: String, type: String? = null, hint: String? = null): String? = dictionary?.let { d ->
        withContext(Dispatchers.Default) {
            WordSense.studyMeaning(d, WordSense.of(d, form, type, hint, inSentence = true))
                ?: WordSense.studyMeaning(d, WordSense.of(d, form, type))
        }
    }

    private suspend fun dictionaryMeaningFor(form: String, english: String): String? = dictionary?.let { d ->
        withContext(Dispatchers.Default) { WordSense.inSpanish(d, form, english) }
    }

    private suspend fun standardWord(form: String): StdWord? = withContext(Dispatchers.Default) { catalog.word(form) }
    private suspend fun standardWordById(id: Long): StdWord? = withContext(Dispatchers.Default) { catalog.wordById(id.toInt()) }
    private suspend fun standardGrammar(form: String): StdGrammar? = withContext(Dispatchers.Default) { catalog.grammar(listOf(form)) }
    private suspend fun standardGrammarById(id: Long): StdGrammar? = withContext(Dispatchers.Default) { catalog.grammarById(id.toInt()) }

    private suspend fun review(
        ref: ItemRef,
        rating: Fsrs.Rating,
        kind: String,
        now: Long,
        pageId: Long?,
        originPage: String? = null,
    ) {
        val stored = memory.get(ref.type, ref.id)
        val prev = stored?.let { Fsrs.Memory(it.stability, it.difficulty, it.lastReviewAt, it.reps, it.lapses) }
        val result = Fsrs.review(prev, rating, now)
        memory.upsert(
            MemoryState(
                itemType = ref.type, itemId = ref.id,
                stability = result.memory.stability, difficulty = result.memory.difficulty,
                lastReviewAt = now, dueAt = result.dueAt,
                reps = result.memory.reps, lapses = result.memory.lapses, sentToAnki = stored?.sentToAnki ?: false,
            )
        )
        memory.insertEvent(
            ReviewEvent(
                itemType = ref.type,
                itemId = ref.id,
                at = now,
                kind = kind,
                rating = rating.value,
                pageId = pageId,
                originPage = originPage,
            )
        )
    }

    /**
     * Validación simple, solo cuando no hay diccionario (algunos tests): sílabas hangul y largo
     * razonable. En la app las palabras se verifican contra el 한국어기초사전 ([dictionary]).
     */
    private fun looksLikeKoreanWord(s: String): Boolean =
        s.length in 1..12 && s.all { it in '가'..'힣' }

    /** Gramática fuera del estándar: debe tener hangul y no ser una frase entera. */
    private fun looksLikeGrammar(s: String): Boolean {
        val t = s.trim()
        return t.length in 1..30 && t.any { it in '가'..'힣' || it in 'ㄱ'..'ㆎ' }
    }

    companion object {
        private val WORD_KINDS = setOf("sustantivo", "verbo", "adjetivo", "adverbio")

        /** Identificador `originPage` en `review_events` para una sesión del workbook (sincronizable vía Drive). */
        fun workbookOrigin(sessionId: Long): String = "wb:$sessionId"

        /** Lo mismo para una conversación externa: con esto cuenta una sola vez. */
        fun externalChatOrigin(sessionId: Long): String = "xc:$sessionId"

        /** Dos semanas: lo que la revisión mira para avisar que un error se repite. */
        const val RECENT_ERRORS_MS = 14L * 24 * 60 * 60 * 1000

        /** «Tercera vez en dos semanas. »: va delante de la explicación de un error que se repite. */
        fun repeatNote(repeats: Int): String = if (repeats >= 2) "${ordinal(repeats)} vez en dos semanas. " else ""

        private fun ordinal(n: Int): String = when (n) {
            2 -> "Segunda"
            3 -> "Tercera"
            4 -> "Cuarta"
            5 -> "Quinta"
            else -> "La $n.ª"
        }

        private val HANGUL_TOKEN = Regex("[가-힣]+")
        private val GRAMMAR_ERROR_TYPES = setOf("gramatica", "particula", "conjugacion")

        /**
         * Enlaza una corrección sin `item_id` con el ítem correspondiente de `usados` para que
         * «Te corrigieron» en Estudio muestre los fallos reales. Prioriza ítems marcados `ok = false`;
         * en errores de ortografía también acepta un ítem cuya raíz aparezca en `sugerencia` y no en `original`.
         */
        internal fun matchCorrectionItem(
            correction: CorrectionDto,
            candidates: List<CorrectionLinkCandidate>,
        ): ItemRef? {
            if (candidates.isEmpty()) return null
            val type = correction.type.trim().lowercase()
            val preferGrammar = type in GRAMMAR_ERROR_TYPES
            val origCompact = correction.original.replace(" ", "")
            val sugCompact = correction.suggestion.replace(" ", "")

            fun score(cand: CorrectionLinkCandidate): Int {
                val isGrammar = cand.ref.type == ItemType.GRAMMAR
                val typeBonus = if (isGrammar == preferGrammar) 100 else 0
                return if (!isGrammar) {
                    val inSug = TargetHelp.stemIn(cand.form, correction.suggestion)
                    val inOrig = TargetHelp.stemIn(cand.form, correction.original)
                    when {
                        !cand.correct && inSug != inOrig -> 300 + typeBonus + cand.form.length
                        !cand.correct && (inSug || inOrig) -> 200 + typeBonus + cand.form.length
                        cand.correct && type == "ortografia" && inSug && !inOrig -> 150 + typeBonus + cand.form.length
                        else -> 0
                    }
                } else {
                    if (cand.correct) return 0
                    val keys = GrammarKeys.keys(listOf(cand.form) + cand.variants)
                        .map { it.substringAfter(':') }
                        .filter { it.length >= 2 }
                    val matchedSug = keys.filter { it in sugCompact }.maxOfOrNull { it.length } ?: 0
                    val matchedOrig = keys.filter { it in origCompact }.maxOfOrNull { it.length } ?: 0
                    val maxLen = maxOf(matchedSug, matchedOrig)
                    when {
                        (matchedSug > 0) != (matchedOrig > 0) -> 300 + typeBonus + maxLen
                        maxLen > 0 -> 200 + typeBonus + maxLen
                        else -> 0
                    }
                }
            }

            return candidates.asSequence()
                .map { it to score(it) }
                .filter { it.second > 0 }
                .maxByOrNull { it.second }
                ?.first?.ref
        }
    }
}

internal data class CorrectionLinkCandidate(
    val ref: ItemRef,
    val form: String,
    val variants: List<String>,
    val correct: Boolean,
)

/** Una estructura o palabra de "¿Cómo digo esto?", marcada según tus listas. */
data class AnnotatedItem(
    val label: String,
    /** Ya está en tu vocabulario o gramática. */
    val known: Boolean,
    /** Nivel 1–6 del estándar, si no está en tus listas pero sí en el estándar. */
    val level: Int?,
    val ref: ItemRef?,
    val isGrammar: Boolean,
    val meaning: String?,
)

object CorrectionType {
    /** Sugerencia de estructura de su nivel; no exige reescritura. */
    const val IMPROVEMENT = "mejora"
    /** Escenas: lo escrito dice otra cosa que lo que dijiste que querías decir. */
    const val MEANING = "sentido"
    /** Correcto pero más natural (no es un error). */
    const val NATURAL = "natural"

    /**
     * El tipo para mostrar. La IA devuelve claves sin tildes («conjugacion») a propósito, para que el
     * JSON sea estable; en pantalla van con tilde (pruebas del 2026-11-15). Lo desconocido, tal cual.
     */
    fun label(type: String): String = when (type.trim().lowercase()) {
        "ortografia" -> "ortografía"
        "particula" -> "partícula"
        "conjugacion" -> "conjugación"
        "gramatica" -> "gramática"
        "naturalidad" -> "naturalidad"
        "vocabulario" -> "vocabulario"
        "tiempo" -> "tiempo verbal"
        IMPROVEMENT -> "mejora"
        MEANING -> "sentido"
        NATURAL -> "más natural"
        else -> type
    }
}

class DiaryRepository(private val db: AppDatabase) {
    private val diary = db.diaryDao()

    private val allSummaries = diary.observePageSummaries()
    /** Páginas del diario. Las escenas tienen su propia lista. */
    val pageSummaries = allSummaries.map { list -> list.filter { it.kind != PageKind.SCENE } }
    val sceneSummaries = allSummaries.map { list -> list.filter { it.kind == PageKind.SCENE } }
    val tenseCounts = diary.observeTenseCounts()
    /** Días con páginas que cuentan para la racha (ver `COUNTS_FOR_STREAK` en Daos.kt). */
    val pagesPerDay = diary.observePagesPerDay()

    suspend fun hasPageToday(kind: String, date: String = LocalDate.now().toString()): Boolean =
        diary.hasPageForDateAndKind(date, kind)

    /** Solo la primera página local de cada tipo comparte selección o semilla con el otro equipo. */
    suspend fun newPageWithSelection(
        now: Long,
        today: LocalDate,
        kind: String,
        linked: Boolean,
        sharedSelection: suspend () -> SharedSelection?,
        generate: suspend (Random) -> SharedSelection,
    ): Long {
        val date = today.toString()
        val first = !hasPageToday(kind, date)
        val shared = if (first && linked) sharedSelection() else null
        val chosen = shared ?: generate(
            if (first && linked) Random(today.toEpochDay() * 31 + kind.hashCode()) else Random.Default
        )
        val scene = if (kind == PageKind.SCENE) SceneData(newGrammar = chosen.newGrammar).toJson() else null
        return db.withWriteTransaction { insertPage(now, chosen.items, kind, scene, date) }
    }

    suspend fun newPage(now: Long, suggestedItems: String, kind: String = PageKind.DIARY, sceneJson: String? = null): Long =
        db.withWriteTransaction { insertPage(now, suggestedItems, kind, sceneJson, LocalDate.now().toString()) }

    private suspend fun insertPage(now: Long, suggestedItems: String, kind: String, sceneJson: String?, today: String): Long {
        val entryId = diary.entryForDate(today)?.id ?: diary.insertEntry(DiaryEntry(date = today, createdAt = now))
        return diary.insertPage(
            DiaryPage(entryId = entryId, suggestedItems = suggestedItems, createdAt = now, updatedAt = now, kind = kind, sceneJson = sceneJson)
        )
    }

    suspend fun page(id: Long) = diary.page(id)

    /** La tinta de una página (ver InkSerializer); null si no tiene trazos. */
    suspend fun ink(pageId: Long): String? = diary.ink(pageId)

    /** ¿La página tiene trazos guardados? No lee la tinta. */
    suspend fun hasInk(pageId: Long): Boolean = diary.hasInk(pageId)

    /** Guarda los datos de la página sin tocar su tinta (un cambio de estado, de sugerencias, de escena). */
    suspend fun save(page: DiaryPage) = diary.updatePage(page.withoutInk())

    /** La selección puede haber llegado de Drive (o la página haberse revisado) mientras el editor serializaba la tinta. */
    suspend fun saveFromEditor(before: DiaryPage, edited: DiaryPage, inkChanged: Boolean, ink: String?): DiaryPage? = db.withWriteTransaction {
        val stored = diary.page(edited.id) ?: return@withWriteTransaction null
        val items = if (stored.suggestedItems == before.suggestedItems) edited.suggestedItems else {
            val added = ItemRef.decodeList(edited.suggestedItems) - ItemRef.decodeList(before.suggestedItems).toSet()
            (added + ItemRef.decodeList(stored.suggestedItems)).distinct().joinToString(",") { it.type + ":" + it.id }
        }
        var scene = edited.sceneJson
        if (edited.kind == PageKind.SCENE && before.sceneJson != stored.sceneJson) {
            val fresh = com.jorge.koreandiary.scene.SceneData.parse(stored.sceneJson).newGrammar
            val local = com.jorge.koreandiary.scene.SceneData.parse(scene)
            if (local.newGrammar != fresh) scene = local.copy(newGrammar = fresh).toJson()
        }
        // Una página ya revisada nunca vuelve a pendiente/borrador por un guardado atrasado del editor
        // (devolverla a pendiente sacaba la escena de la racha).
        val status = if (stored.status == PageStatus.REVIEWED) PageStatus.REVIEWED else edited.status
        val merged = edited.copy(status = status, suggestedItems = items, sceneJson = scene).withoutInk()
        diary.updatePage(merged)
        if (inkChanged) writeInk(edited.id, ink)
        merged
    }

    /**
     * Actualiza el estado a revisada (y la escena viva, si aplica) sobre la fila actual de la base sin
     * tocar la tinta ni columnas editadas después (cuando la revisión termina tras cerrar la pantalla).
     */
    suspend fun applyReviewScene(
        pageId: Long,
        elements: List<String>,
        mood: com.jorge.koreandiary.scene.MoodReading?,
        imagePrompt: String?,
    ): DiaryPage? = db.withWriteTransaction {
        val stored = diary.page(pageId) ?: return@withWriteTransaction null
        val scene = if (stored.kind == PageKind.SCENE) {
            com.jorge.koreandiary.scene.SceneData.parse(stored.sceneJson)
                .withElements(elements)
                .withMood(mood)
                .withImagePrompt(imagePrompt)
                .revealWritten(stored.confirmedText.orEmpty())
                .toJson()
        } else {
            stored.sceneJson
        }
        val updated = stored.copy(status = PageStatus.REVIEWED, sceneJson = scene, updatedAt = System.currentTimeMillis()).withoutInk()
        diary.updatePage(updated)
        updated
    }

    /**
     * Guarda la página y su tinta juntas, o nada. [inkJson] null = la página quedó sin trazos: se
     * borra su fila de tinta, que es como la racha sabe que está vacía (ver `PageInk`).
     */
    suspend fun save(page: DiaryPage, inkJson: String?): Unit = db.withWriteTransaction {
        // Un guardado atrasado de una página ya borrada no deja su tinta suelta en la base.
        if (diary.page(page.id) == null) return@withWriteTransaction
        diary.updatePage(page.withoutInk())
        writeInk(page.id, inkJson)
    }

    /**
     * Solo la tinta (y el ancho de la hoja con que se guardó, más `reviewedLineCount` si se indica):
     * no toca el estado, para que el guardado al salir de la página no pise uno que cambió mientras tanto.
     */
    suspend fun saveInk(
        id: Long,
        inkJson: String?,
        canvasWidth: Int,
        updatedAt: Long,
        reviewedLineCount: Int? = null,
    ): Unit = db.withWriteTransaction {
        if (diary.page(id) == null) return@withWriteTransaction
        writeInk(id, inkJson)
        if (reviewedLineCount != null) diary.touchPageWithReviewed(id, canvasWidth, reviewedLineCount, updatedAt)
        else diary.touchPage(id, canvasWidth, updatedAt)
    }

    /** Guarda solo `reviewedLineCount` al salir sin reescribir la tinta. */
    suspend fun saveReviewedLineCount(id: Long, reviewedLineCount: Int, updatedAt: Long): Unit = db.withWriteTransaction {
        if (diary.page(id) == null) return@withWriteTransaction
        diary.touchReviewedLineCount(id, reviewedLineCount, updatedAt)
    }

    private suspend fun writeInk(pageId: Long, inkJson: String?) {
        if (inkJson == null) diary.deleteInk(pageId) else diary.upsertInk(PageInk(pageId, inkJson))
    }

    /** La columna vieja de la tinta en `pages` se queda siempre vacía (la tinta vive en `page_ink`). */
    private fun DiaryPage.withoutInk() = if (inkJson == EMPTY_INK) this else copy(inkJson = EMPTY_INK)

    /** Descartar una nota de sentido (cambiaste de idea): se borra, no cuenta para nada. */
    suspend fun dismissNote(correction: Correction) = diary.deleteCorrection(correction.id)
    fun corrections(pageId: Long) = diary.observeCorrections(pageId)
    fun sentenceNumbers(pageId: Long) = diary.observeSentenceNumbers(pageId)
    suspend fun correctionsNow(pageId: Long) = diary.corrections(pageId)
    suspend fun markRewritten(c: Correction) = diary.updateCorrection(c.copy(status = CorrectionStatus.REWRITTEN))
    suspend fun pendingPages() = diary.pagesWithStatus(PageStatus.PENDING)

    /** Borra la página con su tinta, sus correcciones y oraciones. El historial de FSRS se conserva. */
    suspend fun deletePage(id: Long): Unit = db.withWriteTransaction {
        diary.deleteCorrections(id)
        diary.deleteSentences(id)
        diary.deleteInk(id)
        diary.deletePage(id)
    }

    private companion object {
        const val EMPTY_INK = "[]"
    }
}
