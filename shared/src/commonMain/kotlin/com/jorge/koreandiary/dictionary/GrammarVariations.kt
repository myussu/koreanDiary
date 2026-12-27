package com.jorge.koreandiary.dictionary

/**
 * De una gramática como la escribe el libro a la expresión del diccionario de la que sale (pedido por Jorge el
 * 2026-12-27, D-34): «V-다 보면» y «V-다보니까» son -다가 보다, «V-게 되면» es -게 되다. Deshace la variación por pasos:
 * el paréntesis del final, el espacio, el verbo conjugado y la contracción -다가 → -다.
 *
 * No adivina: solo vale si la expresión entera que queda está en el diccionario. Y no dice que signifiquen lo mismo
 * (-다 보면 «si sigues…», -다 보니 «de tanto…»): por eso el repaso y las tarjetas, que buscan oraciones con la
 * gramática exacta, no la usan ([DictionaryExplain.grammarEntries]).
 */
internal class GrammarVariations(private val dictionary: KoreanDictionary) {

    /** [entries]: la expresión del diccionario y sus otras formas. [written]: la del libro, con sus espacios (-다 보면). */
    class Variation(val entries: List<DictEntry>, val written: List<String>)

    /** Las expresiones que terminan en un verbo, sin espacios: «-다가보다» → -다가 보다. */
    private val expressions: Map<String, List<DictEntry>> = dictionary.allEntries()
        .filter { it.grammar && it.form.startsWith("-") && ' ' in it.form && it.form.endsWith("다") }
        .groupBy { it.form.replace(" ", "") }

    /** Null si no sale de ninguna. Para las que el diccionario ya tiene tal cual, ver [DictionaryExplain.grammarEntries]. */
    fun find(label: String): Variation? {
        val candidates = withoutFinalParens(label).flatMap(DictionaryExplain::grammarCandidates).distinct()
        val whole = candidates.mapNotNull { c -> dictionary.entries(c).filter { it.grammar }.takeIf { it.isNotEmpty() }?.let { Variation(it, listOf(c)) } }
        val endings = candidates.filter { it.startsWith("-") }
        // Primero el verbo que el libro separa; si no hay, puede venir todo junto (-다보면) o mal separado (-을수 있어서).
        return join(whole) ?: join(endings.mapNotNull(::lastWord)) ?: join(endings.mapNotNull(::anywhere))
    }

    private fun join(found: List<Variation>): Variation? =
        if (found.isEmpty()) null else Variation(found.flatMap { it.entries }.distinctBy { it.id }, found.flatMap { it.written }.distinct())

    private fun lastWord(form: String): Variation? {
        val head = form.substringBeforeLast(' ', "")
        return if (head.isEmpty()) null else base(head.replace(" ", ""), form.substringAfterLast(' '))
    }

    private fun anywhere(form: String): Variation? {
        val joined = form.replace(" ", "")
        return (2 until joined.length).firstNotNullOfOrNull { i -> base(joined.substring(0, i), joined.substring(i)) }
    }

    /** [head] sin espacios y [verb] como lo escribe el libro: «-다» + «보면» → -다가 보다. */
    private fun base(head: String, verb: String): Variation? {
        val verbs = (listOf(verb).filter { it.endsWith("다") } + dictionary.baseForms(verb).filter { it.isVerb }.map { it.form }).distinct()
            // La raíz sola (-고 나) es una gramática a medio escribir.
            .filter { it != verb + "다" }
        for (v in verbs) for (h in if (head.endsWith("다")) listOf(head, head + "가") else listOf(head)) {
            val entries = expressions[h + v] ?: continue
            // Con los espacios del diccionario, el verbo del libro y su contracción: -다가 보다 → -다 보면.
            val spaced = entries.first().form.substringBeforeLast(' ')
            return Variation(entries, listOf((if (h == head) spaced else spaced.dropLast(1)) + " " + verb))
        }
        return null
    }

    private companion object {
        /** «보니(까)», «봐(서)»: lo opcional del final. «(으)ㄹ» y «(이)라고» van al principio y no son esto. */
        val FINAL_PARENS = Regex("""(?<=[가-힣])\(([가-힣]{1,2})\)(?=\s|$)""")

        fun withoutFinalParens(label: String): List<String> =
            listOf(label.replace(FINAL_PARENS, "$1"), label.replace(FINAL_PARENS, "")).distinct()
    }
}
