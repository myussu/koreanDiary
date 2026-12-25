package com.jorge.koreandiary.dictionary

/**
 * El significado de una palabra en los dos idiomas, en un solo texto: «ropa, prenda [clothes]». Así entran a Estudio las
 * palabras que traes de Anki (D-28). Va todo junto para no cambiar la base ni lo que viaja por Drive; donde se compara con
 * el diccionario, que está en español, se usa solo [spanish].
 */
object BothMeanings {
    /** Los dos si hay los dos; si no, el que haya. Null si no hay ninguno. */
    fun join(spanish: String?, english: String?): String? {
        val es = spanish?.trim().orEmpty()
        val en = english?.trim().orEmpty().replace('[', '(').replace(']', ')').replace(TIGHT, "; ")
        return when {
            es.isEmpty() -> en.ifEmpty { null }
            en.isEmpty() || en.equals(es, ignoreCase = true) -> es
            else -> "$es [$en]"
        }
    }

    /** Lo que dice [text] sin el inglés: todo, si no lleva los dos idiomas. */
    fun spanish(text: String?): String? = text?.let { BOTH.matchEntire(it.trim())?.groupValues?.get(1) ?: it }

    /** El inglés de [text]; vacío si no lleva los dos idiomas. */
    fun english(text: String?): String = text?.let { BOTH.matchEntire(it.trim())?.groupValues?.get(2) }.orEmpty()

    private val BOTH = Regex("(.*\\S)\\s*\\[([^\\[\\]]+)]")
    private val TIGHT = Regex(";(?=\\S)")
}
