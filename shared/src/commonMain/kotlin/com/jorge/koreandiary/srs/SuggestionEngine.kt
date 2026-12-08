package com.jorge.koreandiary.srs

import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.MemoryDao
import com.jorge.koreandiary.data.db.MemoryState
import com.jorge.koreandiary.data.db.StudyDao
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.GrammarKeys
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.data.standard.StdGrammar
import com.jorge.koreandiary.data.standard.StdWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.random.Random

data class Suggestions(
    val words: List<Word>,
    val grammar: List<GrammarPoint>,
    /** Posibles lagunas: del estándar, de tu nivel o del anterior, que no están en tu base. */
    val gapWords: List<StdWord> = emptyList(),
    val gapGrammar: List<StdGrammar> = emptyList(),
) {
    val isEmpty get() = words.isEmpty() && grammar.isEmpty() && gapWords.isEmpty() && gapGrammar.isEmpty()

    /** Formato guardado en DiaryPage.suggestedItems: "word:12,grammar:3,stdword:465,stdgrammar:12". */
    fun encode(): String =
        (words.map { "${ItemType.WORD}:${it.id}" } + grammar.map { "${ItemType.GRAMMAR}:${it.id}" } +
            gapWords.map { "${ItemType.STD_WORD}:${it.id}" } + gapGrammar.map { "${ItemType.STD_GRAMMAR}:${it.id}" })
            .joinToString(",")
}

/**
 * Elige qué sugerir al abrir una página, sin IA: solo con el estado FSRS.
 *
 * Reserva un mínimo de `newWordsPerPage` plazas (dos por defecto) si hay suficientes palabras nunca usadas. Las vencidas de menor retención ocupan
 * las demás plazas. Si quedan huecos, entran más palabras nunca usadas antes que las próximas
 * a vencer. Se excluye lo repasado en las últimas 12 horas reales.
 */
class SuggestionEngine(
    private val studyDao: StudyDao,
    private val memoryDao: MemoryDao,
    private val catalog: StandardCatalog,
) {
    suspend fun suggest(
        now: Long,
        grammarLevels: List<String>,
        /** Nivel 1–6 del estándar para buscar lagunas. */
        standardLevel: Int,
        wordCount: Int = 6,
        grammarCount: Int = 2,
        newWordsPerPage: Int = 2,
        gapWordCount: Int = 1,
        gapGrammarCount: Int = 1,
        /** Etapas de Anki para ordenar las palabras nunca usadas según la decisión D-04. */
        ankiStages: Map<String, AnkiStage> = emptyMap(),
        random: Random = Random.Default,
        dueCutoff: Long = now,
    ): Suggestions {
        val allWords = studyDao.allWords().sortedBy { it.baseForm }
        val wordStates = memoryDao.allOfType(ItemType.WORD).associateBy { it.itemId }
        val unseenOrder = withContext(Dispatchers.Default) {
            rankUnseenWords(allWords.filter { it.id !in wordStates }, standardLevel, ankiStages, random)
        }
        val wordIds = pick(allWords.map { it.id }, wordStates, now, wordCount, newWordsPerPage, random, unseenOrder, dueCutoff)
        val words = balanceByType(studyDao.wordsByIds(wordIds), wordIds)

        val grammarStates = memoryDao.allOfType(ItemType.GRAMMAR).associateBy { it.itemId }
        val grammarPool = studyDao.grammarIdsForLevels(grammarLevels)
        val grammarIds = pick(grammarPool, grammarStates, now, grammarCount, newPerPage = 1, random = random, dueCutoff = dueCutoff)
        val grammar = studyDao.grammarByIds(grammarIds).sortedBy { grammarIds.indexOf(it.id) }

        val myWordForms = allWords.map { it.baseForm }.toSet()
        val myGrammar = studyDao.allGrammar()
        val (gapWords, gapGrammar) = withContext(Dispatchers.Default) {
            findGaps(myWordForms, myGrammar, standardLevel, gapWordCount, gapGrammarCount, random)
        }
        return Suggestions(words, grammar, gapWords, gapGrammar)
    }

    /**
     * Filosofía A (equilibrada) solo para palabras *nunca usadas en el diario* (sin estado FSRS):
     * 1. Cotidianas del estándar (`1급`–`6급`, primero hasta tu nivel + 1) que ya están Maduras o En repaso en Anki.
     * 2. Cotidianas del estándar que aún no están en Anki (el vocabulario de clase/base nunca queda desplazado).
     * 3. Cotidianas que siguen como «Nueva» en Anki (aún no vistas en Anki).
     * 4. Palabras fuera del estándar (`desconocido`, p. ej. minadas de ficción) que ya están Maduras o En repaso en Anki.
     * 5. Resto (fuera del estándar y sin Anki o «Nueva»).
     * Dentro de cada franja se mezclan al azar con [random].
     */
    internal fun rankUnseenWords(
        unseen: List<Word>,
        standardLevel: Int,
        ankiStages: Map<String, AnkiStage>,
        random: Random,
    ): List<Long> {
        if (unseen.isEmpty()) return emptyList()
        val targetMax = (standardLevel + 1).coerceIn(1, 6)
        fun stdLevelOf(w: Word): Int? =
            catalog.word(w.baseForm)?.level
                ?: STANDARD_LEVEL.matchEntire(w.level.trim())?.groupValues?.get(1)?.toIntOrNull()

        fun tier(w: Word): Int {
            val std = stdLevelOf(w)
            val stage = ankiStages[w.baseForm]
            val activeInAnki = stage == AnkiStage.MATURE || stage == AnkiStage.LEARNING
            val inTarget = std != null && std <= targetMax
            return when {
                inTarget && activeInAnki -> if (stage == AnkiStage.MATURE) 0 else 1
                std != null && activeInAnki -> 2
                inTarget && stage == null -> 3
                std != null && stage == null -> 4
                inTarget && stage == AnkiStage.NEW -> 5
                std != null && stage == AnkiStage.NEW -> 6
                activeInAnki -> 7
                else -> 8
            }
        }
        // Ordenar por baseForm antes de mezclar mantiene las sugerencias del día independientes de los IDs de SQLite.
        return unseen.sortedBy { it.baseForm }.shuffled(random).sortedBy(::tier).map { it.id }
    }

    /**
     * Gramáticas nuevas para una escena: un paso por encima de lo que ya sabes (ver [pickNewGrammar]).
     * [exclude]: ids del catálogo que ya salen como sugerencia en la misma página.
     */
    suspend fun newGrammarForScene(
        standardLevel: Int,
        count: Int = SCENE_NEW_GRAMMAR,
        exclude: Set<Int> = emptySet(),
        random: Random = Random.Default,
        excludeForms: Set<String> = emptySet(),
    ): List<StdGrammar> {
        val myGrammar = studyDao.allGrammar()
        return withContext(Dispatchers.Default) {
            val myKeys = myGrammar.flatMap { GrammarKeys.keys(listOf(it.pattern) + it.variants.split(" | ")) }.toSet()
            pickNewGrammar(catalog.grammar, myKeys, standardLevel, count, exclude, random, excludeForms)
        }
    }

    /**
     * Lagunas: ítems del estándar de tu nivel o del anterior que no están en tu base ni has usado.
     * Es el "punto medio": ni tan básicos como para sabértelos de memoria, ni por encima de tu nivel.
     */
    private fun findGaps(
        myWordForms: Set<String>,
        myGrammar: List<GrammarPoint>,
        level: Int,
        wordCount: Int,
        grammarCount: Int,
        random: Random,
    ): Pair<List<StdWord>, List<StdGrammar>> {
        val levels = (level - 1).coerceAtLeast(1)..level.coerceIn(1, 6)
        val words = catalog.words.asSequence()
            .filter { it.level in levels && it.type != "otro" && it.word !in myWordForms }
            .distinctBy { it.word }
            .toList()
            .shuffled(random)
            .take(wordCount)
        val myKeys = myGrammar.flatMap { GrammarKeys.keys(listOf(it.pattern) + it.variants.split(" | ")) }.toSet()
        val grammar = catalog.grammar
            .filter { g -> g.level in levels && (g.primaryKeys + g.relatedKeys).none { it in myKeys } }
            .shuffled(random)
            .take(grammarCount)
        return words to grammar
    }

    companion object {
        private val STANDARD_LEVEL = Regex("^([1-6])급$")

        /** Gramáticas nuevas por escena, aparte de las sugerencias normales (decidido con Jorge). */
        const val SCENE_NEW_GRAMMAR = 2

        /**
         * Lo siguiente para aprender: gramáticas del estándar de tu nivel o del siguiente que no están en
         * tu base (ni la forma ni sus variantes). Primero las de tu nivel; al azar dentro de cada nivel.
         * Es "i+1": las lagunas ([findGaps]) repasan tu nivel y el anterior; esto empuja hacia adelante.
         */
        fun pickNewGrammar(
            catalog: List<StdGrammar>,
            myKeys: Set<String>,
            level: Int,
            count: Int,
            exclude: Set<Int> = emptySet(),
            random: kotlin.random.Random = kotlin.random.Random.Default,
            excludeForms: Set<String> = emptySet(),
        ): List<StdGrammar> {
            val from = level.coerceIn(1, 6)
            val levels = from..(from + 1).coerceAtMost(6)
            val excludedKeys = myKeys + GrammarKeys.keys(excludeForms.toList())
            return catalog
                .filter { g ->
                    g.level in levels && g.id !in exclude && g.form !in excludeForms &&
                        (g.primaryKeys + g.relatedKeys).none { it in excludedKeys }
                }
                .distinctBy { it.form }
                .shuffled(random)
                .sortedBy { it.level }
                .take(count)
        }
    }

    private fun pick(
        pool: List<Long>,
        states: Map<Long, MemoryState>,
        now: Long,
        count: Int,
        newPerPage: Int,
        random: Random,
        preorderedUnseen: List<Long>? = null,
        dueCutoff: Long = now,
    ): List<Long> {
        if (pool.isEmpty() || count <= 0) return emptyList()
        val recentCutoff = now - 12 * 60 * 60 * 1000L
        val seen = pool.mapNotNull { states[it] }.filter { it.lastReviewAt < recentCutoff }
        val unseen = preorderedUnseen ?: pool.filter { it !in states }.shuffled(random)

        fun recall(s: MemoryState) = Fsrs.retrievabilityAt(
            Fsrs.Memory(s.stability, s.difficulty, s.lastReviewAt, s.reps, s.lapses), dueCutoff,
        )

        val due = seen.filter { it.dueAt <= dueCutoff }.sortedBy { recall(it) }.map { it.itemId }
        val notDue = seen.filter { it.dueAt > dueCutoff }.sortedBy { it.dueAt }.map { it.itemId }

        val result = mutableListOf<Long>()
        val newQuota = minOf(newPerPage, unseen.size, count)
        result += due.take(count - newQuota)
        result += unseen.take(minOf(newQuota, count - result.size))
        if (result.size < count) result += unseen.drop(newQuota).take(count - result.size)
        if (result.size < count) result += notDue.take(count - result.size)
        return result.distinct()
    }

    /** Mezcla sustantivos, verbos y adjetivos manteniendo la prioridad dentro de cada tipo. */
    private fun balanceByType(words: List<Word>, priority: List<Long>): List<Word> {
        val byType = words.sortedBy { priority.indexOf(it.id) }.groupBy { it.type }.mapValues { ArrayDeque(it.value) }
        val order = listOf("verbo", "sustantivo", "adjetivo") + byType.keys.filterNot { it in setOf("verbo", "sustantivo", "adjetivo") }
        val result = mutableListOf<Word>()
        while (result.size < words.size) {
            for (type in order) byType[type]?.removeFirstOrNull()?.let { result += it }
        }
        return result
    }
}
