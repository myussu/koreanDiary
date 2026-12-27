package com.jorge.koreandiary.dictionary

import com.jorge.koreandiary.data.standard.GrammarKeys
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.data.standard.StdGrammar

/** Sugerencia para autocompletar «+ Agregar gramática» desde el catálogo estándar y el 한국어기초사전. */
data class GrammarDraftHint(
    /** Patrón principal sugerido (`-자마자`, `-게 마련이다`, `-으니까`, `에 대해서`). */
    val pattern: String,
    /** Nivel del estándar (`1급`–`6급`); vacío si viene solo del diccionario (conserva tu nivel actual). */
    val level: String,
    /** Significado corto en español del diccionario (o nota del estándar si el diccionario no la tiene). */
    val meaning: String?,
    /** Variantes separadas por ` | ` (vacío si no tiene). */
    val variants: String,
    /** Oración de ejemplo en estilo cortés (`-요`) del diccionario, si existe. */
    val example: String?,
    /** Etiqueta corta de origen: `Estándar · 3급` o `Diccionario · intermedio`. */
    val sourceLabel: String,
    /** True si ya existe en tu lista de Estudio (misma clave gramatical). */
    val alreadyMine: Boolean = false,
    /** [pattern] es lo que escribiste y sale de esta expresión: -다가 보다 para «V-다 보면» (D-34). */
    val variantOf: String? = null,
)

/**
 * Buscador offline de 문법 para autocompletar «+ Agregar gramática» combinando:
 * 1) El catálogo estándar del 국립국어원 (`standard/grammar.tsv`, 336 formas, `1급`–`6급`).
 * 2) El 한국어기초사전 (`문법‧표현`, `어미`, `조사`, ~1.656 entradas con definición y ejemplos en español).
 *
 * Lee únicamente el índice en memoria para puntuar coincidencias y consulta el detalle JSONL solo
 * para los [limit] resultados finales, manteniendo la búsqueda instantánea mientras se escribe.
 */
object GrammarSuggest {
    private val BOOK_PREFIX = Regex("^(?:(?:[AVN](?:/[AVN])*)\\s*[-+]?\\s*)+", RegexOption.IGNORE_CASE)
    private val PAREN = Regex("\\([^)]*\\)")
    private val SPACES = Regex("\\s+")

    fun search(
        query: String,
        dictionary: KoreanDictionary?,
        catalog: StandardCatalog?,
        existingPatterns: Collection<String> = emptyList(),
        limit: Int = 6,
    ): List<GrammarDraftHint> {
        val raw = query.trim()
        if (raw.isEmpty() || !raw.any { it in '가'..'힣' || it in 'ㄱ'..'ㆎ' }) return emptyList()
        val needle = normalize(raw)
        val needleNoParen = normalize(PAREN.replace(raw, ""))
        if (needle.isEmpty() && needleNoParen.isEmpty()) return emptyList()
        val queryKeys = GrammarKeys.keys(raw)
        val mineKeys = GrammarKeys.keys(existingPatterns.toList())

        data class Candidate(
            val form: String,
            val std: StdGrammar?,
            val dict: DictEntry?,
            val matchRank: Int,
            val alreadyMine: Boolean,
            val sortLevel: Int,
        )

        val candidates = mutableListOf<Candidate>()
        val coveredKeys = HashSet<String>()

        // 1. Catálogo estándar (prioridad sobre entradas equivalentes del diccionario).
        if (catalog != null) {
            for (g in catalog.grammar) {
                val rank = rankStandard(g, needle, needleNoParen, queryKeys) ?: continue
                val keys = g.primaryKeys + g.relatedKeys
                coveredKeys.addAll(keys)
                candidates += Candidate(
                    form = g.form,
                    std = g,
                    dict = null,
                    matchRank = rank,
                    alreadyMine = keys.any { it in mineKeys },
                    sortLevel = if (g.level > 0) g.level else 9,
                )
            }
        }

        // 2. 한국어기초사전 (문법‧표현, 어미, 조사) sin duplicar lo que ya salió del estándar ni homónimos repetidos.
        if (dictionary != null) {
            val bestByForm = LinkedHashMap<String, DictEntry>()
            for (e in dictionary.allEntries()) {
                if (!e.grammar) continue
                val prev = bestByForm[e.form]
                if (prev == null || dictPriority(e) < dictPriority(prev)) {
                    bestByForm[e.form] = e
                }
            }
            for (e in bestByForm.values) {
                val keys = GrammarKeys.keys(e.form)
                if (keys.any { it in coveredKeys }) continue
                val rank = rankForm(e.form, needle, needleNoParen, queryKeys, keys) ?: continue
                candidates += Candidate(
                    form = e.form,
                    std = null,
                    dict = e,
                    matchRank = rank,
                    alreadyMine = keys.any { it in mineKeys },
                    sortLevel = when (e.level) {
                        1 -> 2
                        2 -> 4
                        3 -> 6
                        else -> 8
                    },
                )
            }
        }

        val top = candidates
            .sortedWith(
                compareBy<Candidate>(
                    { it.matchRank },
                    { if (it.matchRank == 0) 0 else if (it.alreadyMine) 1 else 0 },
                    { if (it.std != null) 0 else 1 },
                    { it.sortLevel },
                    { it.form.length },
                    { it.form },
                )
            )
            .distinctBy { it.form }
            .take(limit)

        val variation = if (dictionary != null && candidates.none { it.matchRank == 0 }) {
            variation(raw, dictionary, catalog, alreadyMine = queryKeys.any { it in mineKeys })
        } else null
        return (listOfNotNull(variation) + top.map { c -> enrich(c.form, c.std, c.dict, c.alreadyMine, dictionary) }).take(limit)
    }

    /**
     * Lo que escribiste, tal cual, con los datos de la expresión del diccionario de la que sale. Sin variantes a
     * propósito: con la base de variante, -다 보면 y -다 보니 serían la misma en tu repaso.
     */
    private fun variation(raw: String, dictionary: KoreanDictionary, catalog: StandardCatalog?, alreadyMine: Boolean): GrammarDraftHint? {
        // «-고 나서» y «-(으)ㄹ까 봐» ya las encuentra el diccionario; las demás, deshaciendo la variación.
        val known = DictionaryExplain.grammarFamily(dictionary, raw).firstOrNull { it.grammar }
        val found = if (known == null) dictionary.grammarVariations.find(raw) ?: return null else null
        val base = known ?: found?.entries?.firstOrNull() ?: return null
        val written = found?.written ?: DictionaryExplain.grammarCandidates(raw).filter { it.startsWith("-") }
        val explained = runCatching { DictionaryExplain.explain(dictionary, raw, isGrammar = true) }.getOrNull() ?: return null
        val std = catalog?.grammar(listOf(base.form))?.takeIf { it.level in 1..6 }
        return GrammarDraftHint(
            pattern = raw,
            level = std?.let { "${it.level}급" }.orEmpty(),
            meaning = explained.meaning.trim().takeIf { it.isNotEmpty() }?.let { shorten(it, 110) },
            variants = "",
            // Uno con tu forma: el de -고 나면 no sirve de ejemplo de -고 나서.
            example = explained.examples.map { it.korean.trim() }.firstOrNull { ex ->
                written.any { w -> runCatching { GrammarMatch.find(ex, w) != null }.getOrDefault(false) }
            },
            sourceLabel = "Forma de ${base.form} · " + if (std != null) "Estándar ${std.level}급" else "Diccionario",
            alreadyMine = alreadyMine,
            variantOf = base.form,
        )
    }

    private fun enrich(
        form: String,
        std: StdGrammar?,
        dict: DictEntry?,
        alreadyMine: Boolean,
        dictionary: KoreanDictionary?,
    ): GrammarDraftHint {
        val explained = dictionary?.let { runCatching { DictionaryExplain.explain(it, form, isGrammar = true) }.getOrNull() }
        val meaning = explained?.meaning?.trim()?.takeIf { it.isNotEmpty() }
            ?: std?.meaning?.trim()?.takeIf { it.isNotEmpty() }
        val familyForms = dictionary?.let {
            runCatching { DictionaryExplain.grammarFamily(it, form).map { e -> e.form } }.getOrNull()
        }.orEmpty()
        val variants = buildList {
            if (std != null) addAll(std.related)
            addAll(familyForms)
        }.map { it.trim() }.filter { it.isNotEmpty() && it != form }.distinct().joinToString(" | ")
        val example = explained?.examples?.firstOrNull()?.korean?.trim()?.takeIf { it.isNotEmpty() }

        val level = std?.level?.takeIf { it in 1..6 }?.let { "${it}급" }.orEmpty()
        val sourceLabel = when {
            std != null -> "Estándar · ${std.level}급"
            dict != null -> {
                val lv = when (dict.level) {
                    1 -> "inicial"
                    2 -> "intermedio"
                    3 -> "avanzado"
                    else -> when (dict.pos) {
                        "조사" -> "partícula"
                        "어미" -> "terminación"
                        else -> "문법‧표현"
                    }
                }
                "Diccionario · $lv"
            }
            else -> "Diccionario"
        }

        return GrammarDraftHint(
            pattern = form,
            level = level,
            meaning = meaning?.let { shorten(it, 110) },
            variants = variants,
            example = example,
            sourceLabel = sourceLabel,
            alreadyMine = alreadyMine,
        )
    }

    private fun rankStandard(g: StdGrammar, needle: String, needleNoParen: String, queryKeys: Set<String>): Int? {
        val allKeys = g.primaryKeys + g.relatedKeys
        if (queryKeys.isNotEmpty() && allKeys.any { it in queryKeys }) return 0
        val forms = listOf(g.form) + g.related
        var best: Int? = null
        for (f in forms) {
            val r = matchText(normalize(f), needle, needleNoParen)
            if (r != null && (best == null || r < best)) best = r
        }
        return best
    }

    private fun rankForm(form: String, needle: String, needleNoParen: String, queryKeys: Set<String>, formKeys: Set<String>): Int? {
        if (queryKeys.isNotEmpty() && formKeys.any { it in queryKeys }) return 0
        return matchText(normalize(form), needle, needleNoParen)
    }

    private fun matchText(normalizedForm: String, needle: String, needleNoParen: String): Int? {
        if (normalizedForm.isEmpty()) return null
        val needles = listOf(needle, needleNoParen).filter { it.isNotEmpty() }.distinct()
        if (needles.any { normalizedForm == it }) return 0
        if (needles.any { normalizedForm.startsWith(it) }) return 1
        if (needles.any { normalizedForm.contains(it) }) return 2
        return null
    }

    private fun normalize(raw: String): String {
        val stripped = BOOK_PREFIX.replace(raw.trim(), "")
            .trimStart('-', '+', '~', ' ')
        return SPACES.replace(stripped, " ").trim()
    }

    private fun dictPriority(e: DictEntry): Int {
        val posRank = when {
            e.pos == "품사 없음" -> 0 // 문법‧표현 completas (-게 마련이다, -는 동안…) primero
            e.pos == "어미" -> 1
            else -> 2
        }
        val lvRank = if (e.level == 0) 9 else e.level
        return posRank * 100 + lvRank * 10 + e.homonym.coerceAtMost(9)
    }

    private fun shorten(text: String, max: Int): String {
        if (text.length <= max) return text
        val cut = text.take(max).substringBeforeLast(' ').trimEnd(',', ';', ' ')
        return (if (cut.length >= max / 2) cut else text.take(max)) + "…"
    }
}
