package com.jorge.koreandiary

import com.jorge.koreandiary.ai.CorrectionRequest
import com.jorge.koreandiary.ai.ExplainParser
import com.jorge.koreandiary.ai.FixedProvider
import com.jorge.koreandiary.ai.ItemExplanation
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.ProviderException
import com.jorge.koreandiary.ai.WebSource
import com.jorge.koreandiary.data.ExplanationStore
import com.jorge.koreandiary.dictionary.DictionaryExplain
import com.jorge.koreandiary.dictionary.GrammarWeb
import com.jorge.koreandiary.dictionary.WebPage
import com.jorge.koreandiary.dictionary.WebPages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Buscar con IA» (D-35): lee páginas gratis que explican la gramática ([GrammarWeb]) y la IA de las explicaciones la resume en
 * español. En el alcance de la app: si cierras el cuadro a la mitad, lo ya pedido no se pierde (D-20) y queda guardado como la
 * explicación de esa gramática.
 */
class GrammarSearch(private val scope: CoroutineScope, private val ai: DiaryAi, private val web: GrammarWeb = GrammarWeb()) {
    /** [step]: en qué va; null si terminó. [note]: por qué no se pudo, o de dónde salió lo que dice. */
    data class Search(val step: String?, val explanation: ItemExplanation? = null, val note: String? = null)

    private val _all = MutableStateFlow<Map<String, Search>>(emptyMap())

    /** Las búsquedas de esta sesión, por la gramática tal como se escribió. */
    val all: StateFlow<Map<String, Search>> = _all.asStateFlow()

    fun start(label: String) {
        val key = label.trim()
        if (key.isEmpty()) return
        val before = _all.getAndUpdate { if (it[key]?.step != null) it else it + (key to Search("Buscando páginas que la expliquen…")) }
        if (before[key]?.step != null) return
        scope.launch {
            val result = try {
                search(key) { step -> _all.update { it + (key to Search(step)) } }
            } catch (e: CancellationException) {
                _all.update { it - key }
                throw e
            } catch (e: Exception) {
                Search(null, note = e.message ?: "No se pudo buscar.")
            }
            _all.update { it + (key to result) }
        }
    }

    private suspend fun search(label: String, step: (String) -> Unit): Search {
        val (id, provider) = ai.explainProvider() ?: return Search(null, note = "Configura Gemini, Claude o Azure en Ajustes › IA para buscar con IA.")
        val settings = ai.settings.state.value
        if (ai.settings.usageToday(id) >= settings.dailyLimit(id)) return Search(null, note = "Llegaste al límite diario de la IA.")
        // Con respuestas fijas no se usa la red.
        val found = if (provider is FixedProvider) WebPages(listOf(TEST_PAGE)) else web.find(label)
        step(
            when (found.pages.size) {
                0 -> "No encontré páginas: le pregunto a la IA…"
                1 -> "Leyendo ${found.pages[0].site}…"
                else -> "Leyendo ${found.pages.joinToString(" y ") { it.site }}…"
            },
        )
        val reference = withContext(Dispatchers.Default) { runCatching { DictionaryExplain.references(ai.dictionary, label) }.getOrNull() }
        val prompt = Prompts.grammarFromWeb(
            settings.profile, settings.level, settings.standardLevel, label, reference, found.pages.map { Triple(it.site, it.title, it.text) },
        )
        return try {
            val raw = provider.complete(CorrectionRequest(prompt))
            ai.settings.registerUse(id)
            val explanation = ExplainParser.parseWeb(raw, found.pages.map { WebSource("${it.site} · ${it.title}", it.url) }).copy(form = label)
            ai.explanations.putAll(mapOf(ExplanationStore.key(label, isGrammar = true) to explanation))
            Search(
                step = null,
                explanation = explanation,
                note = when {
                    explanation.sources.isNotEmpty() -> null
                    found.offline -> "Las páginas no contestaron: esto es lo que sabe la IA. Compruébalo antes de guardarlo."
                    else -> "No encontré una página gratis que la explique: esto es lo que sabe la IA. Compruébalo antes de guardarlo."
                },
            )
        } catch (e: ProviderException) {
            Search(null, note = ai.explainError(e, id))
        }
    }

    private companion object {
        val TEST_PAGE = WebPage("Página de prueba", "Lección fija", "https://www.howtostudykorean.com/", "Texto fijo de la versión de prueba.")
    }
}
