package com.jorge.koreandiary.dictionary

import com.jorge.koreandiary.ai.ExampleSentence
import com.jorge.koreandiary.ai.ItemExplanation
import java.text.Normalizer

/**
 * «Más sobre esto» y las tarjetas de sugerencias desde el 한국어기초사전 (decidido con Jorge el
 * 2026-11-22): significado, otros sentidos, origen, formas y ejemplos, sin IA. Si el diccionario
 * no tiene la palabra o la gramática, [explain] da null y la app le pregunta a la IA.
 */
object DictionaryExplain {

    /**
     * [meaning]: lo que dice tu lista, para elegir el homónimo y el sentido que estudias (장 «hoja»
     * y no 장 «mercado»). Llamar fuera del hilo principal: lee el diccionario.
     */
    fun explain(dictionary: KoreanDictionary, label: String, isGrammar: Boolean, meaning: String? = null, analyzer: SentenceAnalyzer? = null): ItemExplanation? =
        if (isGrammar) explainGrammar(dictionary, label) else explainWord(dictionary, label, meaning, analyzer)

    /**
     * ¿Lo tiene el diccionario entero? Barato: no lee el detalle. Una gramática que solo tiene por partes
     * (하도 + -아서) no cuenta: esa también se le pide a la IA, que explica la entera.
     */
    fun covers(dictionary: KoreanDictionary, label: String, isGrammar: Boolean): Boolean =
        if (isGrammar) grammarEntries(dictionary, label).isNotEmpty() else dictionary.isWord(label)

    // ---------------------------------------------------------------- palabras

    /**
     * La palabra que estudias en el diccionario: el homónimo y el sentido que más se parecen a lo que
     * dice tu lista ([meaning]); si empatan (o no hay lista), el homónimo más común y su sentido
     * más usado. [others]: los demás homónimos, para mencionarlos.
     */
    class WordChoice(val entry: DictEntry, val detail: DictDetail, val senses: List<DictSense>, val main: Int, val others: List<Pair<DictEntry, List<DictSense>>>) {
        /** Los sentidos con el elegido primero. */
        val ordered: List<DictSense> get() = listOf(senses[main]) + senses.filterIndexed { i, _ -> i != main }
    }

    fun wordChoice(dictionary: KoreanDictionary, label: String, meaning: String?): WordChoice? {
        val entries = dictionary.entries(label).filter { !it.grammar }
        if (entries.isEmpty()) return null
        val details = entries.take(MAX_HOMONYMS).mapNotNull { e -> dictionary.detail(e)?.let { e to it } }
            .map { (e, d) -> Triple(e, d, d.usualFirst.filter { it.lemma != null || it.definition != null }) }
            .filter { it.third.isNotEmpty() }
        if (details.isEmpty()) return null
        val spanish = BothMeanings.spanish(meaning)
        val pick = details.flatMap { (e, d, ss) -> ss.indices.map { Pick(e, d, ss, it) } }
            .maxWithOrNull(compareBy { score(spanish, it.senses[it.main]) })
            ?: return null
        return WordChoice(pick.entry, pick.detail, pick.senses, pick.main, details.filter { it.first != pick.entry }.map { it.first to it.third })
    }

    /** Lo que se muestra como significado de un sentido: su traducción o, si no tiene, su definición. */
    fun senseMeaning(s: DictSense): String =
        s.lemma?.let(::lemmaText) ?: s.definition?.let(::cleanDefinition)?.let { shorten(it, 90) }.orEmpty()

    private fun explainWord(dictionary: KoreanDictionary, label: String, meaning: String?, analyzer: SentenceAnalyzer? = null): ItemExplanation? {
        val choice = wordChoice(dictionary, label, meaning) ?: return null
        val entry = choice.entry
        val detail = choice.detail
        val senses = choice.senses
        val main = choice.main
        val first = senses[main]
        val lemma = first.lemma?.let(::lemmaText)
        val definition = first.definition?.let(::cleanDefinition)
        val others = senses.indices.filter { it != main }
        val usage = buildList {
            if (lemma != null && definition != null) add(definition)
            if (others.isNotEmpty()) {
                add("Otros sentidos: " + others.take(4).joinToString(" · ") { i -> senseShort(senses[i], avoid = lemma) })
            }
            val phrases = (listOf(first) + others.map { senses[it] }).flatMap { it.phrases }.distinct().take(3)
            if (phrases.isNotEmpty()) add("Va con: " + phrases.joinToString(" · ") { it.trim().trimEnd('.') })
            val homonyms = choice.others.take(3)
            if (homonyms.isNotEmpty()) add("También «${entry.form}»: " + homonyms.joinToString(" · ") { senseShort(it.second.first(), avoid = lemma) })
        }.joinToString("\n").ifBlank { null }
        val examples = (listOf(first) + others.map { senses[it] }).flatMap { it.examples }
            .map { it.trim() }.distinct()
            .filter { usesWord(dictionary, entry, it, analyzer) }
            .take(MAX_EXAMPLES)
            .map { ExampleSentence(it, null) }
        return ItemExplanation(
            form = entry.form,
            meaning = lemma ?: definition.orEmpty(),
            usage = usage,
            conjugation = entry.conjugations.takeIf { entry.isVerb && it.isNotEmpty() }?.let { "Formas: " + it.joinToString(" · ") },
            examples = examples,
            structure = detail.origin?.let { DictionaryLookup.originParts(entry.form, it) },
            fromDictionary = true,
            extras = DictionaryExtrasOf.of(dictionary, entry, detail, choice.ordered).takeIf { !it.isEmpty },
        )
    }

    private data class Pick(val entry: DictEntry, val detail: DictDetail, val senses: List<DictSense>, val main: Int)

    /**
     * «hoja» o el comienzo de su definición, para la lista de otros sentidos. Si su traducción es la
     * misma que la principal ([avoid]: 가다 «ir», «ir», «ir»), va la definición, que sí los distingue.
     */
    private fun senseShort(s: DictSense, avoid: String? = null, max: Int = 60): String {
        val avoided = avoid?.split(',')?.map { it.trim() }?.toSet().orEmpty()
        // También si solo repite parte de la principal: «mercado» junto a «mercado, feria».
        val lemma = s.lemma?.let(::lemmaText)?.takeIf { l -> !avoided.containsAll(l.split(',').map { it.trim() }) }
        return lemma ?: s.definition?.let(::cleanDefinition)?.let { shorten(it, max) } ?: s.lemma?.let(::lemmaText).orEmpty()
    }

    /** Corta en un espacio, no en medio de una palabra. */
    private fun shorten(text: String, max: Int): String {
        if (text.length <= max) return text
        val cut = text.take(max).substringBeforeLast(' ').trimEnd(',', ';', ' ')
        return (if (cut.length >= max / 2) cut else text.take(max)) + "…"
    }

    /** La traducción en español de Perú y en minúscula (el diccionario a veces pone «Ir»). */
    private fun lemmaText(lemma: String): String {
        val l = PeruSpanish.adaptLemma(lemma)
        return if (l.length > 1 && l[0].isUpperCase() && l[1].isLowerCase()) l.replaceFirstChar { it.lowercase() } else l
    }

    /** Cuántas palabras de [meaning] (tu lista) aparecen en el sentido: 0 si no hay nada que comparar. */
    private fun score(meaning: String?, s: DictSense): Int {
        if (meaning.isNullOrBlank()) return 0
        val words = plain(meaning).split(Regex("[^a-zñ]+")).filter { it.length >= 3 && it !in STOPWORDS }.toSet()
        if (words.isEmpty()) return 0
        val text = plain(listOfNotNull(s.everySpanish, s.definition).joinToString(" "))
        return words.count { w -> Regex("\\b${Regex.escape(w)}").containsMatchIn(text) }
    }

    private fun plain(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace('ñ', 'n')

    /**
     * ¿El ejemplo usa la palabra? Las oraciones del diccionario sí; algunas son la otra línea de un
     * diálogo y no la tienen. Un verbo puede ir conjugado (먹다 → 먹었어요, 듣다 → 들어요).
     */
    fun usesWord(dictionary: KoreanDictionary, entry: DictEntry, sentence: String, analyzer: SentenceAnalyzer? = null): Boolean {
        // De dos sílabas o más basta con encontrarla; una sola (장, 가다) también está dentro de otras
        // palabras (시장, 가방): ahí se mira palabra por palabra.
        val key = if (entry.isVerb) entry.form.dropLast(1) else entry.form
        if (key.length >= 2 && sentence.contains(key)) return true
        // Con el analizador decide la oración: en «음악을 들어요» está 듣다 y no 들다.
        analyzer?.let { a -> runCatching { SentenceLemmas.words(a, dictionary, sentence) }.getOrNull() }
            ?.let { words -> return words.any { it.lemma == entry.form } }
        return sentence.split(Regex("\\s+")).any { raw ->
            val token = raw.trim { !Hangul.isSyllable(it) }
            token.isNotEmpty() && dictionary.baseForms(token).any { it.id == entry.id }
        }
    }

    // ---------------------------------------------------------------- gramática

    /**
     * La gramática y sus otras formas, aunque tu lista diga una sola: -습니다 y -ㅂ니다, -어요 y -아요,
     * 이랑 y 랑. La principal primero; vacío si el diccionario no la tiene.
     */
    fun grammarFamily(dictionary: KoreanDictionary, label: String): List<DictEntry> {
        val found = grammarEntries(dictionary, label)
        return (found + found.flatMap { e ->
            counterparts(e.form).flatMap { c -> dictionary.entries(c).filter { it.grammar == e.grammar && it.pos == e.pos } }
        }).distinctBy { it.id }
    }

    private fun explainGrammar(dictionary: KoreanDictionary, label: String): ItemExplanation? {
        val own = grammarFamily(dictionary, label)
        val variation = if (own.isEmpty()) dictionary.grammarVariations.find(label) else null
        val entries = variation?.entries ?: own
        val main = entries.firstOrNull() ?: return explainParts(dictionary, label)
        val details = entries.mapNotNull { e -> dictionary.detail(e)?.let { e to it } }
        val mainSenses = details.firstOrNull { it.first == main }?.second?.senses.orEmpty().filter { it.definition != null || it.lemma != null }
        val first = mainSenses.firstOrNull() ?: return null
        val definition = first.definition?.let(::cleanDefinition) ?: first.lemma.orEmpty()
        val usage = buildList {
            if (mainSenses.size > 1) add("Otros usos: " + mainSenses.drop(1).take(3).mapIndexed { i, s -> "${i + 2}) " + senseShort(s, max = 90) }.joinToString(" · "))
            val patterns = mainSenses.flatMap { it.patterns }.distinct().take(2)
            if (patterns.isNotEmpty()) add("Se usa con: " + patterns.joinToString(" · "))
        }.joinToString("\n").ifBlank { null }
        // Ejemplos de todas sus formas (-을 수 있다 y -ㄹ 수 있다), solo los que de verdad la usan, de cada
        // sentido por turno: si tu libro la usa en el segundo (-(으)ㄹ까 봐: por miedo a que…), también sale.
        val bySense = details.flatMap { (e, d) ->
            val expression = e.pos == "품사 없음"
            d.senses.map { sense ->
                sense.examples.map { it.trim() }.filter { ex ->
                    when {
                        variation != null -> usesVariation(ex, variation)
                        !e.grammar -> ex.contains(e.form) // 때문: va suelto, después de un espacio
                        !GrammarMatch.locatable(e.form) -> true
                        else -> GrammarMatch.find(ex, e.form, expression) != null
                    }
                }.sortedBy { if (POLITE.containsMatchIn(it)) 0 else 1 }
            }
        }
        val examples = roundRobin(bySense, MAX_EXAMPLES).sortedBy { if (POLITE.containsMatchIn(it)) 0 else 1 }.map { ExampleSentence(it, null) }
        return ItemExplanation(
            form = main.form,
            meaning = definition,
            usage = usage,
            conjugation = attachNote(entries.map { it.form }.distinct()),
            examples = examples,
            structure = null,
            fromDictionary = true,
            variantOf = main.form.takeIf { variation != null },
        )
    }

    /** Solo las oraciones con la forma del libro: en -다 보면 no sirven las de -다 보니, que dicen otra cosa. */
    private fun usesVariation(sentence: String, variation: GrammarVariations.Variation): Boolean =
        variation.written.any { w -> runCatching { GrammarMatch.find(sentence, w) != null }.getOrDefault(false) }

    /**
     * Las entradas de gramática del diccionario para una notación de la app, la principal primero.
     * Todas del mismo tipo que la primera que exista: «은/는» son las partículas, no las terminaciones
     * «-은» y «-는». Si no hay gramática, un sustantivo dependiente («N 때문에» → 때문).
     */
    fun grammarEntries(dictionary: KoreanDictionary, label: String): List<DictEntry> {
        val candidates = grammarCandidates(label)
        val found = candidates.mapNotNull { c -> dictionary.entries(c).filter { it.grammar }.takeIf { it.isNotEmpty() }?.let { c to it } }
        val dash = found.firstOrNull()?.first?.startsWith("-")
            ?: return candidates.filter { !it.startsWith("-") }.flatMap { c -> dictionary.entries(c).filter { it.pos == "의존 명사" } }.distinctBy { it.id }.take(1)
        return found.filter { it.first.startsWith("-") == dash }.flatMap { it.second }.distinctBy { it.id }
    }

    /**
     * Las otras formas posibles de una gramática según lo que va antes, para buscarlas en el
     * diccionario: -습니다 ↔ -ㅂ니다, -으면 ↔ -면, -을까요 ↔ -ㄹ까요, -아요 ↔ -어요, 이랑 ↔ 랑, 은 ↔ 는.
     * Solo cuentan las que el diccionario tiene.
     */
    fun counterparts(form: String): List<String> {
        val dash = form.startsWith("-")
        val body = form.removePrefix("-")
        val first = body.firstOrNull() ?: return emptyList()
        val p = Hangul.parts(first)
        val out = mutableListOf<String>()
        withoutConnector(body)?.let { out += it }
        // -는다고 ↔ -ㄴ다고 (먹는다고, 간다고).
        if (dash && body.startsWith("는다")) out += "ㄴ" + body.drop(1)
        if (dash && body.startsWith("ㄴ다")) out += "는" + body.drop(1)
        if (Hangul.isJamo(first)) {
            if (body.startsWith("ㅂ니")) out += "습" + body.drop(1)
            val f = Hangul.finalIndex(first)
            if (f > 0) out += Hangul.syllable(Hangul.INITIALS.indexOf('ㅇ'), Hangul.VOWELS.indexOf('ㅡ'), f) + body.drop(1)
        } else if (dash && p != null && !(p.initialJamo == 'ㅇ' && p.vowelJamo == 'ㅡ') && !body.startsWith("습")) {
            out += "으$body"
        }
        if (dash && p != null && p.initialJamo == 'ㅇ' && (p.vowelJamo == 'ㅏ' || p.vowelJamo == 'ㅓ')) {
            val other = Hangul.VOWELS.indexOf(if (p.vowelJamo == 'ㅏ') 'ㅓ' else 'ㅏ')
            out += Hangul.syllable(p.initial, other, p.final) + body.drop(1)
        }
        if (!dash) {
            if (body.startsWith("이") && body.length > 1) out += body.drop(1) else out += "이$body"
            PARTICLE_PAIRS.forEach { (a, b) -> if (body == a) out += b; if (body == b) out += a }
        }
        return out.filter { it.isNotEmpty() && it != body }.map { if (dash) "-$it" else it }.distinct()
    }

    /**
     * Las formas en que el diccionario puede escribir una gramática de la app: «V-느라고» → «-느라고»;
     * «-(으)ㄹ 수 있다» → «-을 수 있다», «-ㄹ 수 있다»; «-아/어서» → «-어서», «-아서»; «N이랑» → «이랑».
     */
    fun grammarCandidates(label: String): List<String> {
        val clean = normalized(label)
        var forms = clean.split(',', '|').map { it.trim() }.filter { it.isNotEmpty() }.map { v ->
            v.replace(LEADING_TAG, "-").replace(LEADING_NOUN, "").replace(INNER_TAG, " ").replace(Regex("\\s+"), " ").trim()
        }
        // (으) pegado a una letra suelta se une con ella: (으)ㄹ → 을 o ㄹ.
        for ((pattern, options) in COMBOS) forms = forms.flatMap { f -> if (pattern in f) options.map { f.replace(pattern, it) } else listOf(f) }
        for ((pattern, options) in OPTIONAL) forms = forms.flatMap { f -> if (pattern in f) options.map { f.replace(pattern, it) } else listOf(f) }
        // Alternancias con «/» por token: maneja igual longitud (-아/어서, -아서/어서), distinta longitud
        // (-으니까/니까, -으려고/려고, -으면서/면서) y múltiples barras (-ㄴ/은/는 것 같다, -ㄴ/은/는데).
        forms = forms.flatMap(::expandTokenSlashes)
        // Lo que el libro escribe conjugado y el diccionario en su forma: -(으)ㄹ까 봐 → -을까 보다,
        // -고 나서 → -고 나다, 에 비해서 → 에 비하여, -았/었으면 좋겠다 → -으면 좋겠다.
        forms = forms.flatMap { f -> listOf(f) + dictionaryForms(f) }
        // «-기 때문에» está como «-기 때문» (y «N 때문에», como el sustantivo 때문); «-은 대신에», con el 에.
        forms = forms.flatMap { f -> if (f.removePrefix("-").length >= 3 && f.endsWith("에")) listOf(f, f.dropLast(1)) else listOf(f) }
        // Con y sin guion: las terminaciones lo llevan (-느라고), las partículas no (이랑).
        forms = forms.flatMap { f -> listOf(f, if (f.startsWith("-")) f.removePrefix("-") else "-$f") }
        return forms.map { it.trim() }.filter { f -> f.any { Hangul.isSyllable(it) } }.distinct().take(24)
    }

    /** Sin corchetes, notas latinas, números ni puntuación; «-(아/어)서» → «-아/어서»; sin el «N은/는» de delante. */
    private fun normalized(label: String): String =
        label.replace(BRACKETS, "")
            .replace(HANGUL_SLASH_PARENS, "$1")
            .replace(NOTES, "")
            .replace(DIGITS, "")
            .replace(PUNCTUATION, "")
            .replace('~', '-')
            .trim()
            .replace(NOUN_PHRASE, "")
            .trim()

    /**
     * Expande todas las barras «/» dentro de cada token de [f], sin corromper formas de distinta
     * longitud (-으니까/니까) ni truncar formas con dos o más barras (-ㄴ/은/는 것 같다, -ㄴ/은/는데).
     */
    private fun expandTokenSlashes(f: String): List<String> {
        val tokens = f.split(SPACES).filter { it.isNotEmpty() }
        if (tokens.isEmpty() || tokens.none { '/' in it }) return listOf(f)
        var out = listOf("")
        for (token in tokens) {
            val choices = expandSlashToken(token)
            out = out.flatMap { prefix ->
                choices.map { c -> if (prefix.isEmpty()) c else "$prefix $c" }
            }.distinct().take(16)
        }
        return out
    }

    private fun expandSlashToken(token: String): List<String> {
        if ('/' !in token) return listOf(token)
        val dash = token.startsWith("-")
        val body = token.removePrefix("-")
        val alts = body.split('/').filter { it.isNotEmpty() }
        if (alts.size < 2 || alts.any { !HANGUL_ONLY.matches(it) }) return listOf(token)
        val last = alts.last()
        val expanded = if (alts.dropLast(1).all { it.length == 1 } && last.length > 1 && !last.startsWith(alts.first())) {
            val tail = last.drop(1)
            (alts.dropLast(1).map { it + tail } + last).reversed()
        } else if (alts.size == 2 && alts[0] == "으" + alts[1]) {
            // -으니까/니까, -으려고/려고, -으면서/면서: la forma con «으» va primero (forma principal del diccionario).
            alts
        } else {
            // En alternancias vocálicas o múltiples (-아서/어서, -ㄴ/은/는), la de la derecha suele ser la general.
            alts.reversed()
        }
        return expanded.map { if (dash) "-$it" else it }.distinct()
    }

    /** Las formas de diccionario de una forma conjugada al final, y -었으면 sin el pasado (-으면 좋겠다). */
    private fun dictionaryForms(f: String): List<String> {
        val out = mutableListOf<String>()
        val words = f.split(' ')
        if (words.size > 1) {
            val head = words.dropLast(1).joinToString(" ")
            val last = words.last()
            AUXILIARY[last]?.let { out += "$head $it" }
            for (suffix in listOf("해서", "해")) {
                if (last.endsWith(suffix) && last.length > suffix.length) {
                    out += "$head ${last.removeSuffix(suffix)}하여"
                    out += "$head ${last.removeSuffix(suffix)}하다"
                    break
                }
            }
        }
        if (PAST.containsMatchIn(f)) out += f.replaceFirst(PAST, "-으")
        return out
    }

    // ---------------------------------------------------------------- por partes

    /**
     * Una gramática que el libro escribe junto con palabras y el diccionario tiene por separado (pedido por
     * Jorge el 2026-12-01, con «하도 A/V-아서/어서»): las palabras de delante (하도), la terminación (-아서) y
     * las de después (것이다, 모르다). Solo si cada palabra tiene una sola entrada posible: con varias
     * (점: punto, lunar…) el diccionario no sabe cuál es y explica la IA. Después de una terminación que
     * modifica (-은 후, -다는 것) va un sustantivo: 후 «después» y no 후 «¡fu!»; si no, una palabra que se lee
     * de dos formas (위해: 危害 o 위하다) tampoco sirve.
     */
    private class Parts(val words: List<DictEntry>, val core: List<DictEntry>, val rest: List<DictEntry>)

    private fun parts(dictionary: KoreanDictionary, label: String): Parts? {
        val clean = normalized(label)
        // Aceptar tanto «A/V-» / «V-» / «A-» como guion simple («하도 -아서/어서», «-다는 것이다», «-은 후»).
        val marker = MARKER.find(clean) ?: DASH_MARKER.find(clean) ?: return null
        val before = clean.substring(0, marker.range.first).trim().split(SPACES).filter { w -> w.any { Hangul.isSyllable(it) } }
        val tokens = clean.substring(marker.range.last + 1).trim().split(SPACES).filter { it.isNotEmpty() }
        if (tokens.isEmpty() || (before.isEmpty() && tokens.size == 1)) return null
        val core = grammarFamily(dictionary, "-" + tokens.first().removePrefix("-")).takeIf { it.isNotEmpty() } ?: return null
        val words = before.map { w -> leadingWord(dictionary, w) ?: return null }
        val noun = core.all { modifies(it.form) }
        val rest = tokens.drop(1).map { t -> trailingWord(dictionary, t.removeSuffix("이다").ifEmpty { t }, noun) ?: return null }
        return Parts(words, core, rest)
    }

    /**
     * Terminaciones adnominales (관형사형: -은, -는, -을, -ㄹ, -ㄴ, -던, -다는, -라는…) que modifican
     * a un sustantivo siguiente. Excluye conectivas terminadas en ㄴ/ㄹ como -으면, -지만, -다면, -곤.
     */
    private fun modifies(form: String): Boolean =
        form in ADNOMINAL_EXACT || ADNOMINAL_SUFFIX.containsMatchIn(form)

    /** Después de la terminación: un sustantivo si ella modifica ([noun]); si no, la única lectura posible. */
    private fun trailingWord(dictionary: KoreanDictionary, written: String, noun: Boolean): DictEntry? {
        val direct = dictionary.entries(written).filter { !it.grammar }
        if (noun) return direct.filter { it.pos.endsWith("명사") }.distinctBy { it.id }.singleOrNull()
        val base = runCatching { dictionary.baseForms(written) }.getOrDefault(emptyList()).filter { !it.grammar }
        return (direct + base).distinctBy { it.id }.singleOrNull()
    }

    /** La palabra si el diccionario tiene una sola que encaje (delante de una terminación, el adverbio si hay varias). */
    private fun leadingWord(dictionary: KoreanDictionary, written: String): DictEntry? {
        val direct = dictionary.entries(written).filter { !it.grammar }
        val found = direct.ifEmpty { runCatching { dictionary.baseForms(written) }.getOrDefault(emptyList()).filter { !it.grammar } }
        val adverbs = found.filter { it.pos == "부사" }
        return (if (found.size > 1 && adverbs.size == 1) adverbs else found).distinctBy { it.id }.singleOrNull()
    }

    private fun explainParts(dictionary: KoreanDictionary, label: String): ItemExplanation? {
        val p = parts(dictionary, label) ?: return null
        val coreForms = p.core.map { it.form }.distinct()
        val coreDetails = p.core.mapNotNull { e -> dictionary.detail(e)?.let { e to it } }
        val coreSenses = coreDetails.firstOrNull()?.second?.senses.orEmpty().filter { it.definition != null || it.lemma != null }
        if (coreSenses.isEmpty()) return null
        fun line(e: DictEntry): String? = wordSenses(dictionary, e)?.let { "${e.form}: $it" }
        val coreName = coreForms.joinToString("/")
        val coreLine = "$coreName: " + coreSenses.take(3).mapIndexed { i, s ->
            (if (coreSenses.size > 1) "${i + 1}) " else "") + (s.definition?.let(::cleanDefinition) ?: s.lemma?.let(::lemmaText).orEmpty())
        }.joinToString(" ")
        val usage = (listOf("Tu libro la escribe junta; el diccionario la tiene por partes:") +
            p.words.mapNotNull(::line) + coreLine + p.rest.mapNotNull(::line)).joinToString("\n")
        // Solo ejemplos con la gramática entera (하도 바빠서): de la palabra que traen la terminación o de la
        // terminación que traen la palabra. Si no hay, ninguno: los de la IA, que va debajo, sí la usan.
        fun coreMatch(ex: String): IntRange? = coreForms.firstNotNullOfOrNull { f ->
            runCatching { GrammarMatch.find(ex, f)?.let { it.start until it.end } }.getOrNull()
        }
        // Adverbios y sustantivos van tal cual (하도, 것); verbos/adjetivos (모르다 → 몰라요, 시작하다 → 시작해요)
        // se verifican por lema con usesWord para no colar ejemplos sin el verbo de la construcción.
        val before = p.words.filter { it.pos == "부사" || it.pos.endsWith("명사") }.map { it.form }
        val beforeVerbs = p.words.filter { it.isVerb }
        // El sustantivo de después, justo después de la terminación: «씻은 후», no «십분 후에». La palabra de antes
        // es un verbo conjugado: ni una del diccionario ni un sustantivo con su partícula (드라마는 뒤에).
        val after = p.rest.filter { it.pos.endsWith("명사") }.map { it.form }
        val afterVerbs = p.rest.filter { it.isVerb }
        val afterOther = p.rest.filterNot { it.pos.endsWith("명사") || it.isVerb }.map { it.form }
        fun nounWithParticle(word: String) = PARTICLES.any { particle ->
            val stem = word.removeSuffix(particle)
            // 먹은: 먹 también es un sustantivo (tinta china), pero 먹다 es un verbo.
            stem.isNotEmpty() && stem != word && dictionary.entries(stem).any { it.pos.endsWith("명사") } &&
                dictionary.entries(stem + "다").none { it.pos == "동사" || it.pos == "형용사" }
        }
        fun rightAfter(ex: String, noun: String) = Regex("""(\S+)\s+""" + Regex.escape(noun)).findAll(ex).any { m ->
            val word = m.groupValues[1]
            dictionary.entries(word).none { !it.grammar } && !nounWithParticle(word) && coreForms.any { f ->
                // Al final de la palabra (씻은, 그친), no en medio (그런지: la ㄴ de 런).
                val tail = f.trimStart('-')
                if (tail.length == 1 && Hangul.isJamo(tail[0])) Hangul.finalOf(word)?.let(Hangul::compat) == Hangul.compat(tail)
                else word.endsWith(tail)
            }
        }
        fun usesAll(ex: String): Boolean {
            val hit = coreMatch(ex) ?: return false
            val tail = ex.substring(hit.first)
            return before.all { ex.contains(it) } &&
                beforeVerbs.all { usesWord(dictionary, it, ex) } &&
                after.all { rightAfter(ex, it) } &&
                afterVerbs.all { usesWord(dictionary, it, tail) } &&
                afterOther.all { tail.contains(it) }
        }
        val examples = (p.words + p.core + p.rest).flatMap { e -> dictionary.detail(e)?.senses.orEmpty().flatMap { it.examples } }
            .map { it.trim() }.filter(::usesAll).distinct()
            .sortedBy { if (POLITE.containsMatchIn(it)) 0 else 1 }
            .take(MAX_EXAMPLES).map { ExampleSentence(it, null) }
        return ItemExplanation(
            form = (p.words.map { it.form } + coreForms.first() + p.rest.map { it.form }).joinToString(" "),
            meaning = (p.words.map { w -> gloss(dictionary, w)?.let { "${w.form} ($it)" } ?: w.form } + coreName +
                p.rest.map { w -> gloss(dictionary, w)?.let { "${w.form} ($it)" } ?: w.form }).joinToString(" + "),
            usage = usage,
            conjugation = attachNote(coreForms),
            examples = examples,
            structure = null,
            fromDictionary = true,
            pieces = true,
        )
    }

    /**
     * Lo que dice el diccionario de una gramática que se le pide a la IA, para que explique sobre eso y no
     * desde cero (pedido por Jorge el 2026-12-01): la entrada entera si la tiene; si no, sus partes, solo si
     * son seguras ([parts]: 하도 «extremadamente…» + -아서 «causa o fundamento…»). Con partes dudosas, nada:
     * la IA explica sola, como antes (en -ㄴ/는다고 하다, el -는다고 del diccionario es el de «para…», no el
     * de «dice que»). Null si no hay nada seguro.
     */
    fun references(dictionary: KoreanDictionary, label: String): String? {
        grammarLine(dictionary, grammarFamily(dictionary, label))?.let { return it }
        dictionary.grammarVariations.find(label)?.let { v ->
            grammarLine(dictionary, v.entries)?.let { return "es una forma de $it" }
        }
        val p = parts(dictionary, label) ?: return null
        val lines = p.words.mapNotNull { wordLine(dictionary, it) } + listOfNotNull(grammarLine(dictionary, p.core)) +
            p.rest.mapNotNull { wordLine(dictionary, it) }
        return lines.joinToString(" · ").ifEmpty { null }
    }

    private fun wordLine(dictionary: KoreanDictionary, e: DictEntry): String? = wordSenses(dictionary, e)?.let { "${e.form}: $it" }

    /**
     * Los dos primeros sentidos de una palabra, con su traducción y su definición: «1) atrás. Lugar… 2) después,
     * luego. Tiempo…» (en -은 뒤 importa el segundo). Null si no tiene.
     */
    private fun wordSenses(dictionary: KoreanDictionary, e: DictEntry): String? {
        val senses = dictionary.detail(e)?.usualFirst.orEmpty().filter { it.lemma != null || it.definition != null }.take(2)
        if (senses.isEmpty()) return null
        return senses.mapIndexed { i, s ->
            (if (senses.size > 1) "${i + 1}) " else "") +
                listOfNotNull(s.lemma?.let(::lemmaText), s.definition?.let(::cleanDefinition)).distinct().joinToString(". ")
        }.joinToString(" ")
    }

    /** Lo que significa una palabra en pocas: las traducciones de sus dos primeros sentidos (뒤: atrás, después, luego). */
    private fun gloss(dictionary: KoreanDictionary, e: DictEntry): String? {
        val senses = dictionary.detail(e)?.usualFirst.orEmpty().filter { it.lemma != null || it.definition != null }
        val words = senses.take(2).mapNotNull { it.lemma?.let(::lemmaText) }
            .flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return words.take(4).joinToString(", ").ifEmpty { senses.firstOrNull()?.definition?.let(::cleanDefinition)?.let { shorten(it, 40) } }
    }

    /** De cada lista por turno, sin repetir, hasta [max]. */
    private fun roundRobin(lists: List<List<String>>, max: Int): List<String> {
        val out = LinkedHashSet<String>()
        var i = 0
        while (out.size < max && lists.any { it.size > i }) {
            for (l in lists) if (out.size < max) l.getOrNull(i)?.let { out += it }
            i++
        }
        return out.toList()
    }

    /** «-어서/-아서: 1) … 2) …»: las definiciones de una gramática del diccionario, o null si no hay. */
    private fun grammarLine(dictionary: KoreanDictionary, family: List<DictEntry>): String? {
        val senses = family.firstOrNull()?.let { dictionary.detail(it) }?.senses.orEmpty().filter { it.definition != null }
        if (senses.isEmpty()) return null
        return family.map { it.form }.distinct().joinToString("/") + ": " +
            senses.take(3).mapIndexed { i, s -> (if (senses.size > 1) "${i + 1}) " else "") + cleanDefinition(s.definition!!) }.joinToString(" ")
    }

    /**
     * Cómo se une, cuando el diccionario trae sus formas: «-을 수 de consonante, -ㄹ 수 tras vocal»,
     * «-아서 si la última vocal es ㅏ u ㅗ», «이랑 tras consonante». Null con una sola forma.
     */
    fun attachNote(forms: List<String>): String? {
        if (forms.size < 2) return null
        for (a in forms) for (b in forms) {
            if (a == b) continue
            val ba = a.removePrefix("-")
            val bb = b.removePrefix("-")
            val particle = !a.startsWith("-") && !b.startsWith("-")
            if (withoutConnector(ba) == bb || (ba.startsWith("는") && bb == "ㄴ" + ba.drop(1))) {
                // 으 o 습 delante: tras consonante; sin ellos, tras vocal (y tras ㄹ, que se cae: 갈 수, 만들면).
                val rest = if (particle && !ba.startsWith("으")) "tras vocal" else "tras vocal o ㄹ"
                return "Tras consonante: $a · $rest: $b"
            }
            if (particle && (ba == "이$bb" || (ba to bb) in PARTICLE_PAIRS)) return "Tras consonante: $a · tras vocal: $b"
            val pa = ba.firstOrNull()?.let(Hangul::parts)
            val pb = bb.firstOrNull()?.let(Hangul::parts)
            if (!particle && pa != null && pb != null && ba.drop(1) == bb.drop(1) && pa.initialJamo == 'ㅇ' && pb.initialJamo == 'ㅇ' &&
                pa.vowelJamo == 'ㅏ' && pb.vowelJamo == 'ㅓ' && pa.final == pb.final
            ) {
                val ha = Hangul.syllable(Hangul.INITIALS.indexOf('ㅎ'), Hangul.VOWELS.indexOf('ㅐ'), pa.final) + ba.drop(1)
                return "Si la última vocal es ㅏ u ㅗ: $a · con las demás: $b · con 하다: $ha"
            }
        }
        return null
    }

    /** Sin el 으 (o 습) del comienzo, como queda tras vocal: 을 수 있다 → ㄹ 수 있다, 으면 → 면, 습니다 → ㅂ니다. */
    private fun withoutConnector(body: String): String? {
        val p = body.firstOrNull()?.let(Hangul::parts) ?: return null
        return when {
            body.startsWith("습") -> "ㅂ" + body.drop(1)
            p.initialJamo == 'ㅇ' && p.vowelJamo == 'ㅡ' && p.final == 0 && body.length > 1 -> body.drop(1)
            p.initialJamo == 'ㅇ' && p.vowelJamo == 'ㅡ' && p.final != 0 -> p.finalJamo + body.drop(1)
            else -> null
        }
    }

    /**
     * Qué expresa una gramática, corto, desde su definición del diccionario, para la línea «Usa:» del
     * repaso cuando no hay IA: «Expresión que indica el tiempo que dura un acto o estado que representa
     * el comentario anterior.» → «el tiempo que dura un acto o estado».
     */
    fun grammarGloss(definition: String): String {
        var g = cleanDefinition(definition).replace(Regex("""^\([^)]*\)\s*"""), "")
        g = g.replace(GLOSS_LEAD, "").replace(GLOSS_TRAIL, "").trim().trimEnd('.', ' ', ',')
        return shorten(g.ifBlank { cleanDefinition(definition) }, 70)
    }

    /**
     * La definición sin la etiqueta en mayúsculas del diccionario, en palabras de la app:
     * «(TRATAMIENTO HONORÍFICO GENERAL) Desinencia…» → «(cortés, 해요체) Desinencia…».
     */
    fun cleanDefinition(definition: String): String {
        val d = PeruSpanish.adapt(definition.trim())
        val m = Regex("""^\(([A-ZÁÉÍÓÚÑ ]+)\)\s*""").find(d) ?: return d
        val label = m.groupValues[1].trim()
        return "(" + (REGISTERS[label] ?: label.lowercase()) + ") " + d.substring(m.range.last + 1)
    }

    /** «Expresión que (se usa para) indica(r)…», «Desinencia conectora que se usa cuando…», «Posposición que…». */
    private val GLOSS_LEAD = Regex(
        """^(Expresión|Desinencia( conectora| de terminación| final)?|Posposición|Sufijo)( que)?( usa el hablante)?( se)?( usa| utiliza| emplea)?( para| cuando| al)?( indicar| mostrar| expresar| señalar| manifestar| indica| muestra| expresa)?( que)?\s+""",
    )
    /** «…lo que dice el comentario anterior», «…que representa la palabra anterior de la cláusula». */
    private val GLOSS_TRAIL = Regex(
        """\s*(\b(de )?lo que |\bque |\bel acto que )?(representa|dice|indica|expresa|se dice en) (el comentario|la palabra|el contenido|la parte)( anterior| precedente)?( de la cláusula)?\.?$""",
    )

    private const val MAX_EXAMPLES = 3
    private const val MAX_HOMONYMS = 8
    private val POLITE = Regex("""요[.?!]?\s*$|니다[.?!]?\s*$|니까[.?!]?\s*$""")
    private val STOPWORDS = setOf("para", "que", "con", "una", "uno", "los", "las", "del", "por", "como", "algo", "alguien", "cosa", "hacer", "estar", "ser", "muy", "mas")
    private val REGISTERS = mapOf(
        "TRATAMIENTO HONORÍFICO GENERAL" to "cortés, 해요체",
        "TRATAMIENTO DE MODESTIA GENERAL" to "informal, 반말",
        "TRATAMIENTO DE MODESTIA MÁXIMA" to "informal o escrito, 해라체",
        "TRATAMIENTO HONORÍFICO MÁXIMO" to "muy formal, 합쇼체",
        "TRATAMIENTO DE MODESTIA ORDINARIA" to "a un inferior, poco usado, 하게체",
        "TRATAMIENTO HONORÍFICO ORDINARIO" to "anticuado, 하오체",
        "TRATAMIENTO HONORÍFICO" to "honorífico",
    )
    private val PARTICLE_PAIRS = setOf("은" to "는", "을" to "를", "과" to "와", "이" to "가")
    private val BRACKETS = Regex("""\[[^\]]*]""")
    /** Alternancias coreanas entre paréntesis: «-(아/어)서» → «-아/어서». */
    private val HANGUL_SLASH_PARENS = Regex("""\(([가-힣ㄱ-ㅎ]+(?:/[가-힣ㄱ-ㅎ]+)+)\)""")
    /** Notas entre paréntesis con letras latinas: «(피동 / Passive)». No borra «-(아/어)서». */
    private val NOTES = Regex("""\([^)]*[A-Za-z][^)]*\)""")
    private val DIGITS = Regex("""[0-9]""")
    private val LEADING_TAG = Regex("""^\s*(A/V|V/A|A|V)\s*-""")
    private val LEADING_NOUN = Regex("""^\s*N\s*(?=[가-힣(])""")
    /** «-고 V-» o «A/V-고 싶다» con marcas en medio: se quitan. */
    private val INNER_TAG = Regex("""\s(A/V|V/A|A|V|N)\s*-?\s""")
    private val COMBOS = listOf(
        "(으)ㄹ" to listOf("을", "ㄹ"), "(으)ㄴ" to listOf("은", "ㄴ"), "(으)ㅁ" to listOf("음", "ㅁ"), "(으)ㅂ" to listOf("읍", "ㅂ"),
        "(스)ㅂ" to listOf("습", "ㅂ"),
    )
    private val OPTIONAL = listOf("(으)" to listOf("으", ""), "(이)" to listOf("이", ""), "(느)" to listOf("느", ""), "(스)" to listOf("스", ""), "(아)" to listOf("아", ""))
    private val HANGUL_ONLY = Regex("""^[가-힣ㄱ-ㅎ]+$""")
    /** «N은/는 » delante de la terminación (con o sin marca A/V): el tema de la oración, no la gramática. */
    private val NOUN_PHRASE = Regex("""^\s*N\s*[가-힣]{1,2}(?:/[가-힣]{1,2})?\s+(?=(?:A/V|V/A|A|V)?\s*-)""")
    /** Donde empieza la terminación: «A/V-», «V-», «A-» o guion simple al inicio de un token. */
    private val MARKER = Regex("""(?:A/V|V/A|A|V)\s*-""")
    private val DASH_MARKER = Regex("""(?:^|\s)-""")
    private val ADNOMINAL_EXACT = setOf("-ㄴ", "-은", "-는", "-ㄹ", "-을")
    private val ADNOMINAL_SUFFIX = Regex("""(?:다는|라는|자는|냐는|려는|던|았을|었을|였을|ㄴ단|는단|으란|더란|느냔|으냔|ㄴ달|는달|으랄)$""")
    private val SPACES = Regex("""\s+""")
    /** -았으면, -었으면, -였으면: el diccionario las trae sin el pasado (-으면 좋겠다). */
    private val PAST = Regex("""^-[았었였]으""")
    /** Partículas que se pegan a un sustantivo: «드라마는» no es un verbo con -는. */
    private val PARTICLES = listOf("은", "는", "이", "가", "을", "를", "의", "도", "만", "에", "와", "과", "로", "으로", "에서", "부터", "까지")
    /** Verbos auxiliares que el libro escribe conjugados. */
    private val AUXILIARY = mapOf("봐" to "보다", "봐요" to "보다", "나서" to "나다", "나면" to "나다")
    private val PUNCTUATION = Regex("""[?!.…]""")
}
