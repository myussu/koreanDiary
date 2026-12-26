package com.jorge.koreandiary.dictionary

/**
 * Las correcciones al español del diccionario que revisó Jorge (`spanish_fixes.tsv`, D-31): otro texto para un significado
 * (배고프다 «hambriento, famélico» → «tener hambre») y qué significado sale primero (만나다 «encontrarse con alguien» y no
 * «confluirse», que es de dos ríos). Se aplican al leer: los archivos del diccionario no cambian, y los significados tampoco
 * cambian de lugar, porque el inglés va por su orden ([KoreanDictionary.englishOfSenses]).
 */
internal class SpanishFixes(lines: List<String>) {

    private class Fix(val id: Int, val form: String, val homonym: Int, val sense: Int, val first: String, val old: String, val new: String?) {
        val text: String? get() = new ?: old.ifEmpty { null }
    }

    private val byId: Map<Int, List<Fix>> = lines.filter { it.isNotBlank() && !it.startsWith("#") }.mapNotNull { line ->
        val p = line.split('\t')
        if (p.size < 8) return@mapNotNull null
        Fix(
            id = p[0].toIntOrNull() ?: return@mapNotNull null,
            form = p[1],
            homonym = p[2].toIntOrNull() ?: 0,
            sense = p[4].toIntOrNull() ?: return@mapNotNull null,
            first = p[5],
            old = p[6],
            new = p[7].trim().ifEmpty { null },
        )
    }.groupBy { it.id }

    private val byForm: Map<String, List<List<Fix>>> = byId.values.groupBy { it.first().form }

    /**
     * [senses], los de la entrada [id] como vienen en el diccionario, con su español corregido. Uno que ya no dice lo que
     * decía al revisarlo queda igual: la corrección era para otro texto.
     */
    fun apply(id: Int, senses: List<DictSense>): List<DictSense> {
        val fixes = byId[id].orEmpty().filter { it.new != null && fits(it, senses) }.associateBy { it.sense - 1 }
        return if (fixes.isEmpty()) senses else senses.mapIndexed { i, s -> fixes[i]?.let { s.copy(lemma = it.new, before = s) } ?: s }
    }

    /** Cuál de [senses], los de la entrada [id] como vienen en el diccionario, sale primero. */
    fun first(id: Int, senses: List<DictSense>): Int =
        byId[id].orEmpty().firstOrNull { it.first.isNotEmpty() && fits(it, senses) }?.let { it.sense - 1 } ?: 0

    private fun fits(fix: Fix, senses: List<DictSense>): Boolean =
        senses.getOrNull(fix.sense - 1)?.let { clean(it.lemma) == fix.old } == true

    /** ¿La entrada [id] va antes que las que se escriben igual (타다 «subir a» antes que «arder»)? */
    fun goesFirst(id: Int): Boolean = byId[id].orEmpty().any { it.first == ALWAYS }

    /** ¿Va antes solo si no es sustantivo, verbo, adjetivo ni adverbio (새 «nuevo», no «pájaro»)? */
    fun goesFirstAsOther(id: Int): Boolean = byId[id].orEmpty().any { it.first.isNotEmpty() && it.first != ALWAYS }

    /** El significado que sale primero en cada entrada donde no es el primero del diccionario: (forma, homónimo) → id y su lugar. */
    val moved: Map<Pair<String, Int>, Pair<Int, Int>> =
        byId.values.flatten().filter { it.first.isNotEmpty() && it.sense > 1 }.associate { (it.form to it.homonym) to (it.id to it.sense - 1) }

    /** La traducción corta de la entrada [id] que otra palabra lleva copiada ([gloss]), corregida. */
    fun gloss(id: Int, gloss: String): String = byId[id]?.let { now(it, gloss) } ?: gloss

    /** Igual, si solo se sabe cómo se escribe la palabra: la que tenía esa traducción. [alone]: si no hay otra que se escriba igual. */
    fun gloss(form: String, gloss: String, alone: (String) -> Boolean): String =
        byForm[form].orEmpty().firstNotNullOfOrNull { now(it, gloss) }?.takeIf { gloss.isNotBlank() || alone(form) } ?: gloss

    private fun now(fixes: List<Fix>, gloss: String): String? =
        if (fixes.none { it.sense == 1 && it.old == clean(gloss) }) null
        else (fixes.firstOrNull { it.first.isNotEmpty() } ?: fixes.first { it.sense == 1 }).text

    private fun clean(text: String?): String = text.orEmpty().replace(SPACES, " ").trim()

    companion object {
        const val FILE = "spanish_fixes.tsv"
        private const val ALWAYS = "1"
        private val SPACES = Regex("[\\s\\u00A0]+")
    }
}
