package com.jorge.koreandiary.dictionary

import java.text.Normalizer

/**
 * Qué palabra del diccionario es cuando varias se escriben igual (눈 «ojo» y «nieve», 크다 «crecer» y «grande», 타다
 * «arder» y «montar»), para las tarjetas de Anki y para lo que se guarda en Estudio (D-22). Antes iba siempre la
 * primera. Deciden, en este orden:
 *
 * 1. El significado que ya se sabe (el que dio la IA para esa oración, o el de tu lista).
 * 2. El tipo de palabra.
 * 3. En un verbo, el objeto: en «비행기를 타고» no puede ser 타다 «arder», que nunca lleva objeto.
 *
 * Si nada decide, la más común, como antes. El significado que se escribe sigue saliendo del diccionario (D-06): lo de
 * la IA sirve para elegir entre los del diccionario. Solo en una tarjeta con su oración, si ninguno del diccionario dice lo
 * que dijo la IA, va lo de la IA, marcado para revisarlo ([Choice.byAi], D-23).
 */
object WordSense {

    /**
     * [gloss]: el significado corto, del diccionario («nieve»); null si no lo da. [decided]: la decidió el significado o
     * el objeto; si no, es la más común de su tipo. [byAi]: [gloss] es lo que dijo la IA, no el diccionario.
     */
    class Choice(val entry: DictEntry, val sense: DictSense?, val gloss: String?, val decided: Boolean, val byAi: Boolean = false) {
        /** El homónimo, para [VerbUsage.analyze]; null si nada lo decidió (ahí deciden las pistas de voz de la oración). */
        val homonym: Int? get() = entry.homonym.takeIf { decided && it > 0 }
    }

    /**
     * [type]: «sustantivo», «verbo», «adjetivo» o «adverbio» (otro valor no decide nada). [meaning]: qué significa, en
     * español, si se sabe. [sentence]: la oración donde sale, y [at] dónde empieza ahí la palabra. [typeFirst]: el tipo
     * manda sobre el significado; para las palabras de Estudio, cuyo significado pudo salir de la más común (정말, adverbio
     * con «verdad»). [inSentence]: [meaning] es lo que dijo la IA que significa en su oración ([there]). Null si el
     * diccionario no la tiene. Llamar fuera del hilo principal: lee el diccionario.
     */
    fun of(
        dictionary: KoreanDictionary,
        form: String,
        type: String? = null,
        meaning: String? = null,
        sentence: String? = null,
        at: Int? = null,
        typeFirst: Boolean = false,
        inSentence: Boolean = false,
    ): Choice? {
        val words = dictionary.entries(form).filter { !it.grammar }
        if (words.isEmpty()) return null
        val sameType = words.filter { it.wordType == type && type in TYPES }.ifEmpty { words }
        if (!inSentence) byMeaning(dictionary, if (typeFirst) sameType else words, type, meaning)?.let { return it }
        val byObject = byObject(dictionary, sameType, sentence, at)
        val entry = byObject ?: sameType.first()
        val sense = dictionary.detail(entry)?.senses?.firstOrNull()
        val usual = Choice(entry, sense, gloss(sense), decided = byObject != null)
        return (if (inSentence) there(dictionary, form, words, type, meaning, usual) else null) ?: usual
    }

    /**
     * Qué significa [form] en su oración, según la IA ([meaning]), entre [words], las entradas que puede ser ahí (D-23).
     * Manda lo primero que dijo y lo demás desempata: con una página entera, detrás suele poner otros significados de la
     * palabra («té, carro» en 차가 식기 전에 드세요). Si ninguna traducción es algo de lo que dijo, va lo de la IA: parecerse a
     * la definición acierta poco («perder» está en la de «languidecer»), salvo que diga todo («llamar por teléfono» es
     * «telefonear»). [usual]: la entrada si nada la decide. Null si no se sabe, o si es el significado de otra categoría.
     */
    internal fun there(
        dictionary: KoreanDictionary,
        form: String,
        words: List<DictEntry>,
        type: String?,
        meaning: String?,
        usual: Choice,
    ): Choice? {
        val said = own(meaning) ?: return null
        val all = dictionary.entries(form).filter { !it.grammar }
        // Con un solo significado, lo que dijo la IA es un sinónimo suyo: va el del diccionario.
        if (all.sumOf { dictionary.detail(it)?.senses?.size ?: 0 } == 1) {
            return readable(form, byMeaning(dictionary, all, type, meaning) ?: usual, meaning)
        }
        for (part in meaning.orEmpty().split(SYNONYM_BREAK)) {
            val found = byMeaning(dictionary, words, type, meaning, first = part) ?: continue
            return if (says(found.sense, meaning.orEmpty(), part)) readable(form, found, meaning)
            else Choice(found.entry, found.sense, said, decided = true, byAi = true)
        }
        if (words.size < all.size && byMeaning(dictionary, all, null, meaning) != null) return null
        return Choice(usual.entry, null, said, usual.decided, byAi = true)
    }

    /**
     * El español de una palabra que solo se sabe en inglés, como las tarjetas de Evita (D-28): el del significado del
     * diccionario que en inglés dice lo mismo. 네 «yes» es «sí» y no «tú», su primera entrada; «to write; to use» son dos
     * de 쓰다, y van los dos. Null si ninguno coincide y tiene varios: mejor solo en inglés que con el significado de otra.
     * Llamar fuera del hilo principal: lee el diccionario.
     */
    fun inSpanish(dictionary: KoreanDictionary, form: String, english: String): String? {
        val senses = dictionary.entries(form).filter { !it.grammar }.flatMap { e ->
            val inEnglish = dictionary.englishOfSenses(e)
            dictionary.detail(e)?.senses.orEmpty().mapIndexed { i, s ->
                s to inEnglish.getOrNull(i).orEmpty().split(';').flatMap(::englishItems)
            }
        }
        val found = english.split(';').map(::englishItems).filter { it.isNotEmpty() }.mapNotNull { said ->
            senses.filter { (_, items) -> said.any { it in items } }.maxWithOrNull(
                compareBy(
                    { (_, items) -> said.count { it in items } },
                    { (_, items) -> said.first() in items },
                    { (s, _) -> s.lemma != null },
                    // Lo primero que dice en inglés es lo más propio de ese significado.
                    { (_, items) -> -items.indexOfFirst { it in said } },
                ),
            )?.let { (s, _) -> clearSpanish(form, s) }
        }
        val all = found.ifEmpty { senses.mapNotNull { (s, _) -> clearSpanish(form, s) }.distinct().takeIf { it.size == 1 }.orEmpty() }
        return all.distinct().joinToString("; ").takeIf { it.isNotEmpty() }
    }

    /** Las traducciones de un sentido, hasta [MAX_STUDY] letras y sin las que solo escriben el coreano con nuestras letras. */
    private fun clearSpanish(form: String, sense: DictSense): String? {
        val lemma = sense.lemma?.let(PeruSpanish::adaptLemma) ?: return gloss(sense)
        val all = lemma.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val clear = all.filterNot { spelledOut(form, it) }.ifEmpty { all }
        return clear.reduceOrNull { text, next -> if (text.length + next.length + 2 <= MAX_STUDY) "$text, $next" else text }
    }

    /** Lo que dice un texto en inglés, una por una y sin lo que cambia de un diccionario a otro: «to be big, books» → big, book. */
    private fun englishItems(text: String): List<String> =
        text.lowercase().replace(PARENTHESES, " ").split(',', '/', '·')
            .map { it.replace(NOT_ENGLISH, " ").trim().replace(SPACES, " ").replace(ENGLISH_START, "").replace(PLURAL, "$1") }
            .filter { it.isNotEmpty() }.distinct()

    /** ¿Alguna traducción de [sense] es algo de [meaning], o su definición dice todas las palabras de [part]? Ver [there]. */
    private fun says(sense: DictSense?, meaning: String, part: String): Boolean {
        val lemma = listOfNotNull(sense?.lemma?.let(PeruSpanish::adaptLemma), sense?.lemma).joinToString(", ")
        if (items(meaning).any { it in items(lemma) } || words(meaning).any { w -> words(lemma).any { sameWord(it, w) } }) return true
        val known = words(lemma) + words(sense?.definition.orEmpty())
        return words(part).let { said -> said.size > 1 && said.all { w -> known.any { sameWord(it, w) } } }
    }

    /**
     * [found] con un significado que se entienda: si su traducción es solo la palabra en nuestras letras ([spelledOut]), otra
     * de ese sentido («oehalmeoni, abuela materna» → «abuela materna») o, si no tiene, lo que dijo la IA ([meaning]).
     */
    private fun readable(form: String, found: Choice, meaning: String?): Choice {
        val gloss = found.gloss
        // 피아노 es «piano»: se escribe igual y es su traducción, si la IA también lo dice.
        if (gloss == null || !spelledOut(form, gloss) || plain(gloss) in items(meaning.orEmpty())) return found
        found.sense?.lemma?.split(',', ';')?.map { it.trim() }?.firstOrNull { it.isNotEmpty() && !spelledOut(form, it) }
            ?.let { return Choice(found.entry, found.sense, DictionaryExtrasOf.shortGloss(it), found.decided) }
        return own(meaning)?.let { Choice(found.entry, found.sense, it, found.decided, byAi = true) } ?: found
    }

    /** Lo que dijo la IA, limpio: hasta tres sinónimos sin repetir, en el español de Perú. */
    private fun own(meaning: String?): String? {
        val text = meaning?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: return null
        val parts = if ('(' in text) listOf(text) else text.split(',', ';', '/').map { it.trim() }.filter { it.isNotEmpty() }
        return PeruSpanish.adaptLemma(parts.distinctBy { it.lowercase() }.take(3).joinToString(", ")).takeIf { it.isNotEmpty() }
    }

    /**
     * ¿[text] es solo la palabra coreana escrita con nuestras letras («jeong» en 정, «changga» en 창가)? El diccionario
     * traduce así lo que no tiene equivalente en español; no dice qué significa.
     */
    private fun spelledOut(form: String, text: String): Boolean {
        if (form.any { !Hangul.isSyllable(it) }) return false
        val latin = form.map { c -> c - '가' }.joinToString("") { i -> INITIALS[i / 588] + VOWELS[i % 588 / 28] + FINALS[i % 28] }
        return sounds(text) == sounds(latin)
    }

    /** Sin tildes, guiones ni las letras que cambian según el sonido de al lado (k y g, t y d, p y b, l y r). */
    private fun sounds(text: String): String =
        plain(text).filter { it in 'a'..'z' }.replace("kk", "g").replace('k', 'g').replace('t', 'd').replace('p', 'b').replace('l', 'r')

    /**
     * La traducción de un sentido como se guarda en Estudio: todas las del diccionario, en el español de Perú, o su
     * definición. Hasta [MAX_STUDY] letras: las traducciones que quepan enteras y, de una definición, palabras enteras.
     */
    fun studyMeaning(sense: DictSense?): String? {
        val text = whole(sense) ?: return null
        if (text.length <= MAX_STUDY) return text
        text.take(MAX_STUDY + 1).substringBeforeLast(',', "").trim().takeIf { sense?.lemma != null && it.isNotEmpty() }?.let { return it }
        return text.take(MAX_STUDY).substringBeforeLast(' ').trimEnd(',', ';', ' ') + "…"
    }

    private fun whole(sense: DictSense?): String? = (sense?.lemma ?: sense?.definition)?.let(PeruSpanish::adaptLemma)

    /** ¿[text] es [sense] como se guarda en Estudio, o como se guardaba hasta D-29, cortado en la letra 80? */
    private fun savedFrom(text: String, sense: DictSense?): Boolean =
        text == studyMeaning(sense)?.trim() || text == whole(sense)?.take(MAX_STUDY)?.trim()

    /** [meaning] sin cortar a media palabra, si es uno del diccionario que se guardó así («…perplejidad, in»); si no, igual. */
    fun whole(dictionary: KoreanDictionary, form: String, meaning: String): String {
        if (meaning.length < MAX_STUDY - 1) return meaning
        val senses = dictionary.entries(form).filter { !it.grammar }.flatMap { dictionary.detail(it)?.senses.orEmpty() }
        return senses.firstOrNull { savedFrom(meaning.trim(), it) }?.let(::studyMeaning) ?: meaning
    }

    /**
     * ¿[meaning] es el que la app guardó por ti tomándolo de otra palabra de otro tipo que se escribe igual? Hasta D-22
     * iba siempre el de la más común: 싸다 (adjetivo, «barato») quedó con «envolver». Lo que escribiste tú no cuenta.
     */
    fun filledFromAnother(dictionary: KoreanDictionary, form: String, type: String?, meaning: String?): Boolean {
        val words = dictionary.entries(form).filter { !it.grammar }
        val first = words.firstOrNull() ?: return false
        if (type !in TYPES || first.wordType == type || words.none { it.wordType == type }) return false
        return !meaning.isNullOrBlank() && savedFrom(meaning.trim(), dictionary.detail(first)?.senses?.firstOrNull())
    }

    /** ¿[meaning] es el que la app guarda cuando nada le dice cuál es: el de la más común, o el de la más común de su [type]? */
    fun filledByDefault(dictionary: KoreanDictionary, form: String, type: String?, meaning: String?): Boolean {
        val text = meaning?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return listOf(null, type).any { savedFrom(text, of(dictionary, form, it)?.sense) }
    }

    /**
     * El significado corto de un sentido: la primera de sus traducciones («encontrarse») o, si no tiene, el comienzo de
     * su definición. Con [meaning], la traducción que más se le parece: 장점 con «ventaja» es «ventaja», no «mérito»; antes
     * que las demás, la que se parece a [first].
     */
    fun gloss(sense: DictSense?, meaning: String? = null, first: String? = null): String? {
        val lemma = sense?.lemma?.trim()?.takeIf { it.isNotEmpty() }
        if (lemma != null) {
            val options = lemma.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
            val best = listOfNotNull(first, meaning).firstNotNullOfOrNull { text ->
                val said = items(text)
                val words = words(text)
                options.firstOrNull { o -> items(o).any { it in said } || items(PeruSpanish.adaptLemma(o)).any { it in said } }
                    ?: options.firstOrNull { o -> words(o).any { w -> words.any { sameWord(it, w) } } }
            }
            return DictionaryExtrasOf.shortGloss(best ?: lemma)
        }
        return sense?.definition?.substringBefore('.')?.trim()?.let(::cut)?.takeIf { it.isNotEmpty() }
    }

    /** El sentido que dice lo mismo que [meaning]; null si ninguno se le parece. Con [first], solo entre los que dicen eso. */
    private fun byMeaning(
        dictionary: KoreanDictionary,
        words: List<DictEntry>,
        type: String?,
        meaning: String?,
        first: String? = null,
    ): Choice? {
        if (meaning.isNullOrBlank()) return null
        val said = items(meaning)
        val saidWords = words(meaning)
        if (said.isEmpty()) return null
        val must = first?.let { items(it) to words(it) }
        var best: Choice? = null
        var bestRank = Rank(0, false, 0)
        for (e in words.take(MAX_HOMONYMS)) {
            for (s in dictionary.detail(e)?.senses.orEmpty()) {
                if (must != null && rank(s, must.first, must.second, false).found == 0) continue
                val rank = rank(s, said, saidWords, e.wordType == type && type in TYPES)
                if (rank.found > 0 && rank > bestRank) {
                    bestRank = rank
                    best = Choice(e, s, gloss(s, meaning, first), decided = true)
                }
            }
        }
        return best
    }

    /**
     * Cuánto se parece un sentido a lo que se busca: cuántas palabras tiene ([found]), si es del mismo tipo y qué tan
     * exacto es (una traducción igual vale más que una palabra suelta de la definición).
     */
    private data class Rank(val found: Int, val sameType: Boolean, val exact: Int) : Comparable<Rank> {
        override fun compareTo(other: Rank): Int = compareValuesBy(this, other, { it.found }, { it.sameType }, { it.exact })
    }

    private fun rank(s: DictSense, said: Set<String>, saidWords: Set<String>, sameType: Boolean): Rank {
        val lemma = listOfNotNull(s.lemma?.let(PeruSpanish::adaptLemma), s.lemma).joinToString(", ")
        val lemmaWords = words(lemma)
        val definitionWords = words(s.definition.orEmpty())
        val same = items(lemma).let { lemmas -> said.filter { it in lemmas } }
        val (inLemmaWords, others) = saidWords.partition { w -> lemmaWords.any { sameWord(it, w) } }
        val inLemma = inLemmaWords.size
        val inDefinition = others.count { w -> definitionWords.any { sameWord(it, w) } }
        // «té», «ir», «yo»: muy cortas para buscarlas dentro de un texto; cuentan solo si son la traducción entera.
        val short = same.count { it.length < MIN_WORD }
        return Rank(inLemma + inDefinition + short, sameType, same.size * 20 + inLemma * 5 + inDefinition)
    }

    /**
     * La primera de [entries] que admite objeto, si la oración tiene uno justo antes de la palabra y la más común nunca
     * lo lleva. Null si no es el caso. En las frases del propio diccionario cambia 346 y acierta 286; la más común solo
     * acertaba en una.
     */
    internal fun byObject(dictionary: KoreanDictionary, entries: List<DictEntry>, sentence: String?, at: Int?): DictEntry? {
        if (sentence == null || at == null || entries.size < 2 || entries.first().pos != "동사") return null
        if (!objectBefore(sentence, at)) return null
        if (takesObject(dictionary, entries.first()) != false) return null
        return entries.drop(1).firstOrNull { it.pos == "동사" && takesObject(dictionary, it) == true }
    }

    /** ¿La palabra de antes de [at] es un objeto (책을, 비행기를)? 을 va tras consonante y 를 tras vocal: así 가을 no cuenta. */
    internal fun objectBefore(sentence: String, at: Int): Boolean {
        if (at !in 1..sentence.length) return false
        val before = sentence.substring(0, at).trimEnd().split(SPACES).last().trimEnd(',', '"', '\'', '”', '’', '»')
        if (before.length < 2) return false
        val noun = before[before.length - 2]
        if (!Hangul.isSyllable(noun)) return false
        val closed = (noun - '가') % 28 != 0
        return if (closed) before.last() == '을' else before.last() == '를'
    }

    /** ¿Admite objeto, según los patrones del diccionario («1이 2를 타다»)? Null si alguno de sus sentidos no lo dice. */
    private fun takesObject(dictionary: KoreanDictionary, entry: DictEntry): Boolean? {
        val senses = dictionary.detail(entry)?.senses.orEmpty()
        if (senses.any { s -> s.patterns.any { OBJECT_SLOT.containsMatchIn(it) } }) return true
        return if (senses.isNotEmpty() && senses.all { it.patterns.isNotEmpty() }) false else null
    }

    private fun plain(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(MARKS, "").trim()

    /** Las traducciones de un texto, sin artículo: «el barco; la nave» → barco, nave. */
    private fun items(s: String): Set<String> =
        plain(s).split(ITEM_BREAK).map { it.trim().replace(ARTICLE, "") }.filter { it.isNotEmpty() }.toSet()

    private fun words(s: String): Set<String> =
        plain(s).split(NOT_LETTERS).filter { it.length >= MIN_WORD && it !in STOPWORDS }.toSet()

    /** La misma palabra aunque una vaya en plural o con «se»: zapato y zapatos, sorprender y sorprenderse; no ver y verter. */
    private fun sameWord(a: String, b: String): Boolean {
        val (short, long) = if (a.length <= b.length) a to b else b to a
        return long.startsWith(short) && long.substring(short.length) in INFLECTIONS
    }

    /** Corta en un espacio, no en medio de una palabra. */
    private fun cut(text: String): String {
        if (text.length <= MAX_DEFINITION) return text
        return text.take(MAX_DEFINITION).substringBeforeLast(' ').trimEnd(',', ';', ' ') + "…"
    }

    // Las letras de la romanización coreana, en el orden de las sílabas de Unicode.
    private val INITIALS = "g kk n d tt r m b pp s ss - j jj ch k t p h".split(' ').map { it.trim('-') }
    private val VOWELS = "a ae ya yae eo e yeo ye o wa wae oe yo u wo we wi yu eu ui i".split(' ')
    private val FINALS = "- k k k n n n t l k m l l l p l m p p t t ng t t k t p t".split(' ').map { it.trim('-') }
    private const val MAX_HOMONYMS = 12
    private const val MAX_DEFINITION = 60
    private const val MAX_STUDY = 80
    private const val MIN_WORD = 3
    private val TYPES = setOf("sustantivo", "verbo", "adjetivo", "adverbio")
    private val SPACES = Regex("\\s+")
    private val MARKS = Regex("\\p{M}+")
    private val ITEM_BREAK = Regex("[,;/·()]")
    private val SYNONYM_BREAK = Regex("[,;/·](?![^(]*\\))") // fuera de un paréntesis: «usar (gorro/lentes), escribir»
    private val ARTICLE = Regex("^(?:el|la|los|las|un|una|unos|unas) ")
    private val NOT_LETTERS = Regex("[^a-z]+")
    private val PARENTHESES = Regex("[(\\[][^)\\]]*[)\\]]")
    private val NOT_ENGLISH = Regex("[^a-z' -]+")
    private val ENGLISH_START = Regex("^(?:to be|to|be|an?|the) ")
    private val PLURAL = Regex("(\\w{3,}[^su\\W])s$")
    private val OBJECT_SLOT = Regex("\\d(?:[가-힣/]*/)?[을를](?![가-힣])")
    private val INFLECTIONS = setOf("", "s", "es", "se")
    private val STOPWORDS = setOf(
        "para", "que", "con", "una", "uno", "los", "las", "del", "por", "como", "algo", "alguien", "cosa", "hacer", "estar", "ser", "muy", "mas",
    )
}
