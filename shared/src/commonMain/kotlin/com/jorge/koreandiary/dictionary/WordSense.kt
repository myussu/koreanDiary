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
        val sameType = ofType(dictionary, words, type)
        if (!inSentence) byMeaning(dictionary, if (typeFirst) sameType else words, type, meaning)?.let { return it }
        val byObject = byObject(dictionary, sameType, sentence, at)
        val entry = byObject ?: sameType.first()
        val sense = dictionary.detail(entry)?.usual
        val usual = Choice(entry, sense, gloss(sense), decided = byObject != null)
        if (!inSentence) return usual
        return counted(dictionary, form, words, type, meaning, sentence, at)
            ?: there(dictionary, form, words, type, meaning, usual)
            ?: usual
    }

    /**
     * Las de [words] que son de ese [type], o todas si ninguna lo es o no decide. «otro» solo pone por delante 새 «nuevo»,
     * 이 «este»… (D-31).
     */
    private fun ofType(dictionary: KoreanDictionary, words: List<DictEntry>, type: String?): List<DictEntry> =
        if (type == OTHER) words.sortedByDescending(dictionary::isUsualOther)
        else words.filter { it.wordType == type && type in TYPES }.ifEmpty { words }

    /**
     * Tras un número («세 돌», «두 정»), la palabra con la que se cuenta (의존 명사), si la hay: 돌 no es ahí «primer
     * cumpleaños» ni «piedra». Salvo que lo primero que dijo la IA sea justo otra («네 발», «pies»). Null si no es el caso.
     */
    private fun counted(
        dictionary: KoreanDictionary,
        form: String,
        words: List<DictEntry>,
        type: String?,
        meaning: String?,
        sentence: String?,
        at: Int?,
    ): Choice? {
        if (sentence == null || at == null || !NUMBER_BEFORE.containsMatchIn(sentence.take(at))) return null
        val units = words.filter { it.pos == "의존 명사" }.sortedWith(KoreanDictionary.COMMON_FIRST).ifEmpty { return null }
        val first = items(meaning.orEmpty().split(SYNONYM_BREAK).first())
        if (first.isEmpty() || (words - units.toSet()).any { e -> dictionary.detail(e)?.senses.orEmpty().any { s -> lemmaItems(s).any { l -> first.any { sameWord(it, l) } } } }) return null
        val sense = dictionary.detail(units.first())?.usual
        return there(dictionary, form, units, type, meaning, Choice(units.first(), sense, gloss(sense), decided = true), all = units)
    }

    /**
     * Qué significa [form] en su oración, según la IA ([meaning]), entre [words], las entradas que puede ser ahí (D-23).
     * Manda lo primero que dijo y lo demás desempata: con una página entera, detrás suele poner otros significados de la
     * palabra («té, carro» en 차가 식기 전에 드세요). Si ninguna traducción es algo de lo que dijo, va lo de la IA: parecerse a
     * la definición acierta poco («perder» está en la de «languidecer»), salvo que diga todo («llamar por teléfono» es
     * «telefonear»). [usual]: la entrada si nada la decide. [all]: todas las que se escriben así. Null si no se sabe, o si es
     * el significado de otra categoría.
     *
     * Desde D-30, también va lo de la IA si la palabra tiene un solo significado y dijo otra cosa, si el diccionario solo la
     * define (부모님, sin traducción) y si, en un pasivo o causativo, lo primero que dijo es de su verbo base: 덮이다 en «책이
     * 덮여 있어요» es «cerrarse», de 덮다 «cerrar», aunque el diccionario solo le ponga «cubrirse».
     */
    internal fun there(
        dictionary: KoreanDictionary,
        form: String,
        words: List<DictEntry>,
        type: String?,
        meaning: String?,
        usual: Choice,
        all: List<DictEntry> = dictionary.entries(form).filter { !it.grammar },
    ): Choice? {
        val said = own(meaning) ?: return null
        val parts = meaning.orEmpty().split(SYNONYM_BREAK)
        if (all.sumOf { dictionary.detail(it)?.senses?.size ?: 0 } == 1) {
            val same = parts.firstNotNullOfOrNull { byPassive(dictionary, all, it) } ?: byMeaning(dictionary, all, type, meaning)
            return if (same != null) readable(form, same, meaning)
            else Choice(usual.entry, usual.sense, said, usual.decided, byAi = true)
        }
        for ((i, part) in parts.withIndex()) {
            // Solo con lo primero que dijo: 수비가 뚫렸다 «ser vulnerado, ser superado» no es el «superarse» del diccionario.
            if (i == 0) byPassive(dictionary, words, part)?.let { return readable(form, it, meaning) }
            val found = byMeaning(dictionary, words, type, meaning, first = part)
            if (found == null) {
                val derived = if (i == 0) fromBase(dictionary, words, part) else null
                if (derived != null) return Choice(derived, null, said, decided = true, byAi = true)
                continue
            }
            if (type != "sustantivo") adverb(dictionary, words, found, part, parts)?.let { (entry, sense) ->
                return if (sense == null) Choice(entry, null, said, decided = true, byAi = true)
                else readable(form, Choice(entry, sense, gloss(sense, meaning), decided = true), meaning)
            }
            return if (says(found.sense, meaning.orEmpty(), part)) readable(form, found, meaning)
            else Choice(found.entry, found.sense, said, decided = true, byAi = true)
        }
        if (words.size < all.size && byMeaning(dictionary, all, null, meaning) != null) return null
        return Choice(usual.entry, null, said, usual.decided, byAi = true)
    }

    /** El sentido que dice [part] con la otra forma de la pasiva: «leerse» es «ser leído», no «hacer leer» (읽히다). */
    private fun byPassive(dictionary: KoreanDictionary, words: List<DictEntry>, part: String): Choice? {
        val said = items(part)
        val verbs = said.flatMap(::passiveOf).toSet()
        if (verbs.isEmpty()) return null
        val senses = words.filter { it.pos == "동사" }.flatMap { e -> dictionary.detail(e)?.senses.orEmpty().map { e to it } }
        // Dicho igual, lo decide lo de siempre, que mira también los sinónimos.
        if (senses.any { (_, s) -> lemmaItems(s).any { it in said } }) return null
        return senses.firstNotNullOfOrNull { (e, s) ->
            fun saysIt(text: String?) = text.orEmpty().split(',', ';')
                .firstOrNull { o -> items(PeruSpanish.adaptLemma(o)).any { l -> passiveOf(l).any { it in verbs } } }
            (saysIt(s.lemma) ?: s.lemma?.takeIf { saysIt(s.before?.lemma) != null })
                ?.let { Choice(e, s, DictionaryExtrasOf.shortGloss(it), decided = true) }
        }
    }

    /** El pasivo o causativo de [words] cuyo verbo base significa [part]; null si [part] no es de ninguno. */
    private fun fromBase(dictionary: KoreanDictionary, words: List<DictEntry>, part: String): DictEntry? {
        val said = items(part).flatMap { passiveOf(it) + it + it.removePrefix("hacer ") }.toSet()
        return words.firstOrNull { e ->
            val usage = dictionary.detail(e)?.let { VerbUsage.analyzeEntry(dictionary, e, it) }
            val base = dictionary.entries(usage?.baseForm ?: return@firstOrNull false).firstOrNull { !it.grammar && it.homonym == usage.baseHomonym }
            base?.let(dictionary::detail)?.senses.orEmpty().any { s -> lemmaItems(s).any { it in said } }
        }
    }

    /**
     * El adverbio, si [part] es una frase como «en realidad» y [found] un sustantivo que solo comparte una palabra con ella
     * (사실 «realidad»): con el sentido que dice algo de [parts] («de hecho») o, si ninguno, null. Null si no es el caso.
     */
    private fun adverb(
        dictionary: KoreanDictionary,
        words: List<DictEntry>,
        found: Choice,
        part: String,
        parts: List<String>,
    ): Pair<DictEntry, DictSense?>? {
        if (found.entry.wordType != "sustantivo" || !ADVERB_PHRASE.containsMatchIn(plain(part))) return null
        val adverbs = words.filter { it.wordType == "adverbio" }.ifEmpty { return null }
        val said = parts.flatMap(::items).toSet()
        for (e in adverbs) dictionary.detail(e)?.senses.orEmpty().firstOrNull { s -> lemmaItems(s).any { it in said } }?.let { return e to it }
        return adverbs.first() to null
    }

    private fun lemmaItems(sense: DictSense): Set<String> =
        sense.everySpanish?.let(::items).orEmpty()

    /** El verbo de una pasiva: «ser cortado», «quedar cortado» y «cortarse» → cortar. Vacío si [item] no es una. */
    private fun passiveOf(item: String): Set<String> {
        if (item.endsWith("rse") && ' ' !in item) return setOf(item.dropLast(2))
        val participle = PASSIVE.matchEntire(item)?.groupValues?.get(1) ?: return emptySet()
        IRREGULAR.entries.firstOrNull { participle.endsWith(it.key) }?.let { return setOf(participle.removeSuffix(it.key) + it.value) }
        return when {
            participle.endsWith("ado") -> setOf(participle.dropLast(3) + "ar")
            participle.endsWith("ido") -> setOf(participle.dropLast(3) + "er", participle.dropLast(3) + "ir")
            else -> emptySet()
        }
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
            val detail = dictionary.detail(e)
            detail?.senses.orEmpty().mapIndexed { i, s ->
                s to inEnglish.getOrNull(i).orEmpty().split(';').flatMap(::englishItems)
            }.sortedBy { (s, _) -> s !== detail?.usual }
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
        // Los que el diccionario traducía igual (동생, «hermano menor» y «persona menor») son aquí uno solo: el más usado.
        val all = found.ifEmpty {
            senses.map { (s, _) -> s }.distinctBy { clearSpanish(form, it.before ?: it) }
                .mapNotNull { clearSpanish(form, it) }.takeIf { it.size == 1 }.orEmpty()
        }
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
        val lemma = sense?.everySpanish.orEmpty()
        if (items(meaning).any { it in items(lemma) } || words(meaning).any { w -> words(lemma).any { sameWord(it, w) } }) return true
        val known = words(lemma) + words(sense?.definition.orEmpty())
        return words(part).let { said -> said.size > 1 && said.all { w -> known.any { sameWord(it, w) } } }
    }

    /**
     * [found] con un significado que se entienda: si su traducción es solo la palabra en nuestras letras ([spelledOut]), otra
     * de ese sentido («oehalmeoni, abuela materna» → «abuela materna») o, si no tiene, lo que dijo la IA ([meaning]). Un
     * sentido sin traducción, solo con su definición (부모님), también lleva lo de la IA.
     */
    private fun readable(form: String, found: Choice, meaning: String?): Choice {
        val gloss = found.gloss
        if (found.sense?.lemma.isNullOrBlank()) own(meaning)?.let { return Choice(found.entry, found.sense, it, found.decided, byAi = true) }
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

    /**
     * Lo mismo con el sentido elegido, sin la palabra escrita con nuestras letras si además dice qué significa: 외할머니 es
     * «abuela materna», no «oehalmeoni, abuela materna» (D-32). Se quedan los nombres propios (Goguryeo) y los préstamos,
     * donde esa es la traducción (로봇 «robot»).
     */
    fun studyMeaning(dictionary: KoreanDictionary, choice: Choice?): String? =
        choice?.let { studyMeaning(withoutSpelling(dictionary, it.entry, it.sense)) }

    private fun withoutSpelling(dictionary: KoreanDictionary, entry: DictEntry, sense: DictSense?): DictSense? {
        val all = sense?.lemma?.split(',') ?: return sense
        val origin = plain(dictionary.detail(entry)?.origin.orEmpty())
        val clear = all.filterNot { o ->
            val text = o.trim()
            text.isNotEmpty() && !text.first().isUpperCase() && spelledOut(entry.form, text) && plain(text) !in origin
        }
        return if (clear.size == all.size || clear.all { it.isBlank() }) sense else sense.copy(lemma = clear.joinToString(",").trim())
    }

    private fun whole(sense: DictSense?): String? = (sense?.lemma ?: sense?.definition)?.let(PeruSpanish::adaptLemma)

    /**
     * ¿[text] es [sense], de [entry], como se guarda en Estudio, con el español de ahora o con el que traía el diccionario
     * (hasta D-31), sin la palabra en nuestras letras o con ella (hasta D-32)?
     */
    private fun savedFrom(text: String, dictionary: KoreanDictionary, entry: DictEntry?, sense: DictSense?): Boolean =
        entry != null && sense != null && listOfNotNull(sense, sense.before).any { s ->
            savedAs(text, s) || text == studyMeaning(withoutSpelling(dictionary, entry, s))?.trim()
        }

    /** Como se guarda ahora, o como se guardaba hasta D-29, cortado en la letra 80. */
    private fun savedAs(text: String, sense: DictSense): Boolean =
        text == studyMeaning(sense)?.trim() || text == whole(sense)?.take(MAX_STUDY)?.trim()

    /** [meaning] sin cortar a media palabra, si es uno del diccionario que se guardó así («…perplejidad, in»); si no, igual. */
    fun whole(dictionary: KoreanDictionary, form: String, meaning: String): String {
        if (meaning.length < MAX_STUDY - 1) return meaning
        val senses = dictionary.entries(form).filter { !it.grammar }.flatMap { dictionary.detail(it)?.senses.orEmpty() }
        // El mismo que se guardó: lo que ya está en Estudio no pasa solo al español corregido (D-20).
        return senses.flatMap { listOfNotNull(it, it.before) }.firstOrNull { savedAs(meaning.trim(), it) }?.let(::studyMeaning) ?: meaning
    }

    /**
     * ¿[meaning] es el que la app guardó por ti tomándolo de otra palabra de otro tipo que se escribe igual? Hasta D-22
     * iba siempre el de la más común: 싸다 (adjetivo, «barato») quedó con «envolver». Lo que escribiste tú no cuenta.
     */
    fun filledFromAnother(dictionary: KoreanDictionary, form: String, type: String?, meaning: String?): Boolean {
        val words = dictionary.entriesAsListed(form).filter { !it.grammar }
        val first = words.firstOrNull() ?: return false
        if (type !in TYPES || first.wordType == type || words.none { it.wordType == type }) return false
        return !meaning.isNullOrBlank() && savedFrom(meaning.trim(), dictionary, first, dictionary.detail(first)?.senses?.firstOrNull())
    }

    /** ¿[meaning] es el que la app guarda cuando nada le dice cuál es: el de la más común, o el de la más común de su [type]? */
    fun filledByDefault(dictionary: KoreanDictionary, form: String, type: String?, meaning: String?): Boolean {
        val text = meaning?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        // Hasta D-31, el primero del diccionario; desde ahí, el que sale primero.
        val listed = dictionary.entriesAsListed(form).filter { !it.grammar }
        return listOf(null, type).any { t ->
            val now = of(dictionary, form, t)
            val before = ofType(dictionary, listed, t).firstOrNull()
            savedFrom(text, dictionary, now?.entry, now?.sense) ||
                savedFrom(text, dictionary, before, before?.let(dictionary::detail)?.senses?.firstOrNull())
        }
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
        return sense?.definition?.replace(REGISTER, "")?.substringBefore('.')?.trim()?.let(::cut)?.let(::lowered)?.takeIf { it.isNotEmpty() }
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
        val lemma = s.everySpanish.orEmpty()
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
        if (!objectBefore(sentence, at)) return withoutObject(dictionary, entries, sentence, at)
        if (takesObject(dictionary, entries.first()) != false) return null
        return entries.drop(1).firstOrNull { it.pos == "동사" && takesObject(dictionary, it) == true }
    }

    /**
     * 타다 «subir a» y 들다 «llevar en la mano» van antes que «arder» y «entrar» (D-31), que en el diccionario son las
     * primeras; pero no en «불이 타요» ni en «마음에 들어요». Si la partícula más cercana antes del verbo («나이가 많이 들다») no cabe
     * en los patrones de la que se puso delante y sí en los de la primera del diccionario, va esa. Null si no es el caso.
     */
    private fun withoutObject(dictionary: KoreanDictionary, entries: List<DictEntry>, sentence: String, at: Int): DictEntry? {
        val listed = entries.minWith(KoreanDictionary.COMMON_FIRST)
        if (listed == entries.first()) return null
        val before = sentence.take(at).trimEnd().split(SPACES).takeLast(MAX_BACK).asReversed()
        val slot = when (before.firstNotNullOfOrNull { word -> particle(word)?.takeIf { dictionary.entries(word).none { it.pos == "부사" } } }) {
            '이', '가' -> ONLY_SUBJECT
            '에', '로' -> PLACE_SLOT
            else -> return null
        }
        fun fits(e: DictEntry) = dictionary.detail(e)?.senses.orEmpty().any { s -> s.patterns.any(slot::containsMatchIn) }
        return listed.takeIf { fits(it) && !fits(entries.first()) }
    }

    /** ¿La palabra de antes de [at] es un objeto (책을, 비행기를)? 을 va tras consonante y 를 tras vocal: así 가을 no cuenta. */
    internal fun objectBefore(sentence: String, at: Int): Boolean =
        at in 1..sentence.length && particle(sentence.substring(0, at).trimEnd().split(SPACES).last()).let { it == '을' || it == '를' }

    /** La partícula con la que termina [word]: 이 o 가, 을 o 를 (la que toca tras esa sílaba), 에 o 로. Null si no es una de esas. */
    private fun particle(word: String): Char? {
        val clean = word.trimEnd(',', '"', '\'', '”', '’', '»')
        if (clean.length < 2) return null
        val noun = clean[clean.length - 2]
        if (!Hangul.isSyllable(noun)) return null
        val closed = (noun - '가') % 28 != 0
        return clean.last().takeIf { it in if (closed) "이을에로" else "가를에로" }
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

    /** Una definición de una o dos palabras se lee como una traducción: «Padres» → «padres». */
    private fun lowered(text: String): String =
        if (text.count { it == ' ' } > 1 || text.drop(1).any { it.isUpperCase() }) text else text.replaceFirstChar { it.lowercase() }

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
    private const val OTHER = "otro"
    private val SPACES = Regex("\\s+")
    private val MARKS = Regex("\\p{M}+")
    private val ITEM_BREAK = Regex("[,;/·()]")
    private val SYNONYM_BREAK = Regex("[,;/·](?![^(]*\\))") // fuera de un paréntesis: «usar (gorro/lentes), escribir»
    private val ARTICLE = Regex("^(?:el|la|los|las|un|una|unos|unas) ")
    /** «(EXPRESIÓN DE RESPETO) Padres»: la nota del diccionario no es parte del significado. */
    private val REGISTER = Regex("^\\([^a-záéíóúñ)]+\\)\\s*")
    private val PASSIVE = Regex("(?:ser|estar|quedar|quedarse|verse) (\\S+)")
    /** Participios que no terminan en -ado o -ido, sin tildes; también con prefijo: descubierto, devuelto. */
    private val IRREGULAR = mapOf(
        "abierto" to "abrir", "cubierto" to "cubrir", "escrito" to "escribir", "roto" to "romper", "puesto" to "poner",
        "visto" to "ver", "hecho" to "hacer", "dicho" to "decir", "vuelto" to "volver", "suelto" to "soltar", "muerto" to "morir",
        "resuelto" to "resolver", "impreso" to "imprimir", "frito" to "freir",
    )
    private val ADVERB_PHRASE = Regex("^(?:en|de|a|por|con|sin|al) ")
    /**
     * Un número justo antes: 세 돌, 스무 정, 3번, 몇 등. No cuentan solos los que casi siempre son otra cosa: 한 말 «lo que dijo»,
     * 네 말 «tus palabras», 이 돌 «esta piedra», 일 «trabajo».
     */
    private val NUMBER_BEFORE = Regex(
        "(?:\\d|(?<![가-힣])(?!(?:한|네|너|이|일)\\s*$)(?:몇|(?:열|스물|서른|마흔|쉰|예순|일흔|여든|아흔)?(?:한|두|세|석|서|네|넉|너|다섯|여섯|일곱|여덟|아홉)|열|스무|서른|마흔|쉰|예순|일흔|여든|아흔|[일이삼사오육칠팔구십백천만]+))\\s*$"
    )
    private val NOT_LETTERS = Regex("[^a-z]+")
    private val PARENTHESES = Regex("[(\\[][^)\\]]*[)\\]]")
    private val NOT_ENGLISH = Regex("[^a-z' -]+")
    private val ENGLISH_START = Regex("^(?:to be|to|be|an?|the) ")
    private val PLURAL = Regex("(\\w{3,}[^su\\W])s$")
    private val ONLY_SUBJECT = Regex("^1이 [가-힣]+$") // «1이 타다»
    private val PLACE_SLOT = Regex("2에(?![가-힣])") // «1이 2에/를 타다»; en «1이 2를 3에 들다» falta el objeto
    private const val MAX_BACK = 3 // palabras
    private val OBJECT_SLOT = Regex("\\d(?:[가-힣/]*/)?[을를](?![가-힣])")
    private val INFLECTIONS = setOf("", "s", "es", "se")
    private val STOPWORDS = setOf(
        "para", "que", "con", "una", "uno", "los", "las", "del", "por", "como", "algo", "alguien", "cosa", "hacer", "estar", "ser", "muy", "mas",
    )
}
