package com.jorge.koreandiary.workbook

import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.data.db.MemoryState
import com.jorge.koreandiary.data.standard.GrammarKeys
import java.text.Normalizer

/**
 * Búsqueda en tu lista de gramática que ignora la notación del libro: guiones, A/V/N, (으) y espacios.
 * "텐데" encuentra "A/V-(으)ㄹ 텐데", "을 텐데" también; "causa" busca en el significado.
 */
object GrammarSearch {
    fun matches(query: String, g: GrammarPoint): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        val queryKeys = bareKeys(listOf(q))
        if (queryKeys.isNotEmpty()) {
            val hay = bareKeys(forms(g))
            if (queryKeys.any { k -> hay.any { it.contains(k) } }) return true
        }
        val plain = fold(q)
        return plain.isNotEmpty() && (forms(g).any { fold(it).contains(plain) } || g.meaning?.let { fold(it).contains(plain) } == true)
    }

    /** Coincidencias exactas primero, luego las agregadas más recientemente. */
    fun search(query: String, all: List<GrammarPoint>, limit: Int = 20): List<GrammarPoint> {
        val queryKeys = bareKeys(listOf(query.trim()))
        return all.filter { matches(query, it) }
            .sortedWith(compareByDescending<GrammarPoint> { g -> bareKeys(forms(g)).any { it in queryKeys } }.thenByDescending { it.id })
            .take(limit)
    }

    private fun forms(g: GrammarPoint) = listOf(g.pattern) + g.variants.split(" | ").filter { it.isNotBlank() }

    private fun bareKeys(forms: List<String>) = GrammarKeys.keys(forms).map { it.substringAfter(':') }.toSet()

    private fun fold(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "")
        .filterNot { it.isWhitespace() || it == '-' || it == '~' }
}

/** Contexto corto para la IA: la gramática de la lección y las anteriores que estudiaste. */
object LessonContext {
    /** Las que van en «Pedir pistas», que gasta tokens de tu clave. En un chat externo van todas. */
    const val MAX_PREVIOUS = 30

    /**
     * Tu lista de gramática para la IA (D-34). [practiced]: las que ya usaste, de la última a la más antigua, porque en
     * un ejercicio combinado suelen ser esas las que tocan. [pending]: están en tu lista pero nunca las usaste, así que
     * la IA no las puede dar por sabidas.
     */
    data class Studied(val practiced: List<String> = emptyList(), val pending: List<String> = emptyList()) {
        fun first(limit: Int): Studied = Studied(practiced.take(limit), pending.take((limit - practiced.size).coerceAtLeast(0)))
    }

    /**
     * Las gramáticas que practicas, guardadas en un texto (Ajustes, `lessonGrammar`): una por línea. Lo
     * guardado antes del 2026-11-30 (una sola) se lee igual.
     */
    fun parseChoice(saved: String): List<String> = saved.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun joinChoice(patterns: List<String>): String = patterns.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")

    /**
     * Tu gramática para combinar con la de la lección, sin ella: la practicada (la última primero) y la que no (la
     * última que entró a tu lista primero). Solo el patrón, para gastar pocos tokens.
     */
    fun previousGrammar(pool: List<GrammarPoint>, states: Map<Long, MemoryState>, focus: List<String>): Studied {
        val lesson = focus.map { it.trim() }.filter { it.isNotEmpty() }
        val others = if (lesson.isEmpty()) pool
        else pool.filterNot { g -> lesson.any { f -> GrammarKeys.matches(listOf(g.pattern) + g.variants.split(" | "), listOf(f)) } }
        val (used, unused) = others.partition { g -> (states[g.id]?.reps ?: 0) > 0 }
        val practiced = used.sortedByDescending { states.getValue(it.id).lastReviewAt }.map { it.pattern }.distinct()
        return Studied(practiced, unused.sortedByDescending { it.id }.map { it.pattern }.distinct() - practiced.toSet())
    }
}
