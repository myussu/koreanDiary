package com.jorge.koreandiary.conversation

import com.jorge.koreandiary.ai.PromptItem
import com.jorge.koreandiary.data.standard.GrammarKeys
import com.jorge.koreandiary.dictionary.NounParticles
import com.jorge.koreandiary.review.Cloze
import com.jorge.koreandiary.review.ClozeKind

/**
 * ¿Qué objetivos de la sesión te mostró una ayuda? Si un objetivo salió en una pista, en «¿Cómo
 * digo?» o lo abriste para verlo, usarlo después cuenta como «difícil» (lo reconociste) y no como
 * «bien» (lo recordaste solo). Funciones puras para poder probarlas.
 */
object TargetHelp {
    /**
     * Los refs de [targets] que aparecen en lo que mostró una ayuda: [texts] (frases en coreano o
     * la clave de una pista), [grammar] (estructuras en notación estándar) y [words] (palabras en
     * forma de diccionario).
     */
    fun shown(targets: List<PromptItem>, texts: List<String>, grammar: List<String> = emptyList(), words: List<String> = emptyList()): Set<String> {
        val wordSet = words.map { it.trim() }.toSet()
        val grammarKeys = GrammarKeys.keys(grammar)
        return targets.filter { t ->
            if (t.kind == "gramática") {
                GrammarKeys.keys(t.label).any { it in grammarKeys }
            } else {
                t.label.trim() in wordSet || texts.any { stemIn(t.label, it) }
            }
        }.map { it.ref }.toSet()
    }

    /**
     * ¿Aparece la palabra en el texto? Reconoce conjugaciones contraídas e irregulares (긴장되다 →
     * 긴장됐는데, 만나다 → 만났어요, 공부하다 → 공부했어요) sin falsos positivos de raíces de una
     * sílaba (가다 no coincide con 가방, ni 일 con 내일).
     */
    fun stemIn(label: String, text: String): Boolean {
        val form = label.trim()
        if (form.isEmpty()) return false
        val isVerb = form.length > 1 && form.endsWith("다")
        if (isVerb && Cloze.blankIn(text, form, ClozeKind.VERB) != null) return true
        // Una palabra de una sílaba solo cuenta entera, con sus partículas: 일이 sí, 내일 no.
        if (form.length == 1) return NounParticles.wholeWord(text, form) >= 0
        val stem = when {
            form.length > 2 && form.endsWith("하다") -> form.dropLast(2)
            isVerb -> form.dropLast(1)
            else -> form
        }
        return if (stem.length >= 2) text.contains(stem) else text.contains(form)
    }
}
