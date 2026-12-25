package com.jorge.koreandiary.anki

import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.DictEntry
import com.jorge.koreandiary.dictionary.KoreanDictionary

/**
 * El nivel que lleva una tarjeta: el del estándar (`1급`–`6급`) o, si no tiene la palabra, el del diccionario (`초급`, `중급`,
 * `고급`). Un verbo o adjetivo hecho con 하다 o 되다 que no lo tiene en ninguno lleva el de su sustantivo (이용하다, el de 이용),
 * como en Maru (D-29). Es una aproximación y va solo en la tarjeta: en Estudio la palabra sigue sin nivel, porque ahí el
 * nivel decide qué te sugiere el diario.
 */
internal object CardLevel {
    /** El nivel de [form], que en el diccionario es [entry]; vacío si no se sabe. Llamar fuera del hilo principal. */
    fun of(form: String, entry: DictEntry?, dictionary: KoreanDictionary?, catalog: StandardCatalog?): String =
        catalog?.let { runCatching { it.word(form) }.getOrNull() }?.let { "${it.level}급" }
            ?: entry?.level?.let(WorkbookCards::dictionaryLevel)
            ?: runCatching { ofNoun(form, entry, dictionary, catalog) }.getOrNull().orEmpty()

    private fun ofNoun(form: String, entry: DictEntry?, dictionary: KoreanDictionary?, catalog: StandardCatalog?): String? {
        if (dictionary == null || entry == null || !entry.isVerb) return null
        val ending = ENDINGS.firstOrNull { form.endsWith(it) && form.length > it.length } ?: return null
        val noun = form.removeSuffix(ending)
        val verb = dictionary.detail(entry) ?: return null
        // El diccionario dice de cuál sale, con su número si hay varios que se escriben igual (수도하다 → 수도03).
        val link = verb.related.firstNotNullOfOrNull { (kind, word) ->
            LINK.matchEntire(word.trim())?.takeIf { kind == "가봐라" && it.groupValues[1] == noun }
        } ?: return null
        val number = link.groupValues[2].toIntOrNull()
        val nouns = dictionary.entries(noun).filter { it.pos == "명사" && it.level in 1..3 && (number == null || it.homonym == number) }
        val origin = verb.origin?.removeSuffix(ending)?.trim()
        val same = nouns.filter { n -> origin != null && dictionary.detail(n)?.origin == origin }.ifEmpty { nouns }
        val level = same.map { it.level }.distinct().singleOrNull() ?: return null
        // El estándar no dice cuál de las que se escriben igual es; los dos coinciden de a dos niveles (1급 y 2급 son 초급).
        val standard = catalog?.levels(noun).orEmpty().filter { (it + 1) / 2 == level }.singleOrNull()
        return standard?.let { "${it}급" } ?: WorkbookCards.dictionaryLevel(level)
    }

    private val ENDINGS = listOf("하다", "되다")
    private val LINK = Regex("(.+?)(\\d*)")
}
