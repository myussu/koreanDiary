package com.jorge.koreandiary.data.standard

/**
 * Catálogo estándar del 국립국어원 (어휘·문법 등급 목록, 2017/2020), niveles 1 a 6.
 * Va en assets y se consulta en memoria: el nivel de cada palabra o gramática se resuelve
 * aquí, sin gastar tokens de IA. Licencia 공공누리 제1유형; ver assets/standard/FUENTE.txt.
 */
data class StdWord(
    val id: Int,
    val level: Int,
    val word: String,
    val homonym: String,
    /** 명사, 동사, 형용사, 부사... */
    val pos: String,
    /** Ejemplo de uso corto, p. ej. "문을 열다". */
    val guide: String,
) {
    /** Tipo en el vocabulario de la app. */
    val type: String
        get() = when {
            pos.startsWith("동사") -> "verbo"
            pos.startsWith("형용사") -> "adjetivo"
            pos.startsWith("부사") -> "adverbio"
            pos.startsWith("명사") || pos.startsWith("의존명사") || pos.startsWith("대명사") -> "sustantivo"
            else -> "otro"
        }
}

data class StdGrammar(
    val id: Int,
    val level: Int,
    /** 조사, 연결어미, 종결어미, 전성어미, 선어말어미, 표현. */
    val category: String,
    /** Forma estándar, p. ej. "-으니까". */
    val form: String,
    /** Variantes, p. ej. ["-니까"]. */
    val related: List<String>,
    val meaning: String,
) {
    val primaryKeys: Set<String> by lazy { GrammarKeys.keys(form) }
    val relatedKeys: Set<String> by lazy { GrammarKeys.keys(related) }
}

/**
 * [loadLines] lee un archivo de `standard/` (vocab.tsv, grammar.tsv). Android lo saca de assets
 * (`androidStandardCatalog`), escritorio de los recursos y los tests del disco.
 */
class StandardCatalog(private val loadLines: (String) -> List<String>) {

    /** Se carga la primera vez que se usa. Llamar desde un hilo de fondo. */
    val words: List<StdWord> by lazy { parseVocab(loadLines("vocab.tsv")) }
    val grammar: List<StdGrammar> by lazy { parseGrammar(loadLines("grammar.tsv")) }

    private val wordsByForm by lazy { words.groupBy { it.word } }
    private val wordsById by lazy { words.associateBy { it.id } }
    private val grammarById by lazy { grammar.associateBy { it.id } }

    /** Clave → gramática de menor nivel. La forma principal tiene prioridad sobre las variantes. */
    private val byPrimaryKey by lazy { indexBy { it.primaryKeys } }
    private val byRelatedKey by lazy { indexBy { it.relatedKeys } }

    private fun indexBy(keysOf: (StdGrammar) -> Set<String>): Map<String, StdGrammar> {
        val map = HashMap<String, StdGrammar>()
        for (g in grammar.sortedBy { it.level }) for (k in keysOf(g)) map.putIfAbsent(k, g)
        return map
    }

    /** Si hay homónimos, se toma el de menor nivel (el más básico). */
    fun word(form: String): StdWord? = wordsByForm[form.trim()]?.minByOrNull { it.level }

    /** Los niveles de los sustantivos que se escriben [form], sin repetir (감사: 1 y 5). */
    fun levels(form: String): Set<Int> = wordsByForm[form.trim()].orEmpty().filter { it.type == "sustantivo" }.map { it.level }.toSet()

    fun wordById(id: Int): StdWord? = wordsById[id]

    fun grammarById(id: Int): StdGrammar? = grammarById[id]

    /** Busca una gramática por su patrón y variantes, tolerando A/V/N, (으), [..] y espacios. */
    fun grammar(patterns: List<String>): StdGrammar? {
        val keys = GrammarKeys.keys(patterns)
        return keys.mapNotNull { byPrimaryKey[it] }.minByOrNull { it.level }
            ?: keys.mapNotNull { byRelatedKey[it] }.minByOrNull { it.level }
    }

    companion object {
        private val SENSE_INDEX = Regex("""(?<=[가-힣])\d+(\(\d+\))?$""")

        /**
         * El estándar numera las acepciones de una misma forma («-다가1(1)», «-다가1(2)»). El número
         * no es parte de la forma: se veía en las sugerencias y no dejaba que tu «-다가» coincidiera
         * con la del estándar (pruebas del 2026-11-15). Cada acepción conserva su id y su nivel.
         */
        fun withoutSenseIndex(form: String): String = form.trim().replace(SENSE_INDEX, "")

        /** id \t nivel \t palabra \t homónimo \t categoría \t ejemplo */
        fun parseVocab(lines: List<String>): List<StdWord> = lines.mapNotNull { line ->
            val c = line.split('\t')
            if (c.size < 6) return@mapNotNull null
            StdWord(c[0].toIntOrNull() ?: return@mapNotNull null, c[1].toIntOrNull() ?: 0, c[2], c[3], c[4], c[5])
        }

        /** id \t nivel \t categoría \t forma \t variantes(|) \t significado */
        fun parseGrammar(lines: List<String>): List<StdGrammar> = lines.mapNotNull { line ->
            val c = line.split('\t')
            if (c.size < 6) return@mapNotNull null
            StdGrammar(
                id = c[0].toIntOrNull() ?: return@mapNotNull null,
                level = c[1].toIntOrNull() ?: 0,
                category = c[2],
                form = withoutSenseIndex(c[3]),
                related = c[4].split('|').map { it.trim() }.filter { it.isNotEmpty() },
                meaning = c[5],
            )
        }
    }
}

/**
 * Claves para comparar gramáticas escritas de formas distintas:
 * "A/V-(으)니까" (libro), "-으니까" / "-니까" (estándar) y "-니까" (IA) comparten la clave "E:니까".
 * El prefijo separa terminaciones (E, llevan guion o A/V-) de partículas y expresiones (P),
 * para no confundir la terminación "-다가" con la partícula "다가" ni "-라도" con "이라도".
 */
object GrammarKeys {
    private val BRACKETS = Regex("""\[[^\]]*]""")
    /** Alternancias coreanas entre paréntesis: «-(아/어)서» → «-아/어서». */
    private val HANGUL_SLASH_PARENS = Regex("""\(([가-힣ㄱ-ㅎ]+(?:/[가-힣ㄱ-ㅎ]+)+)\)""")
    /** Notas entre paréntesis con letras latinas: "(피동 / Passive)". No borra «(아/어)». */
    private val NOTES = Regex("""\([^)]*[A-Za-z][^)]*\)""")
    private val DIGITS = Regex("""[0-9]""")
    /** Tema delante de la terminación («N은/는 A/V-다는 것이다»): no es parte de la clave gramatical. */
    private val NOUN_PHRASE = Regex("""^\s*N\s*[가-힣]{1,2}(?:/[가-힣]{1,2})?\s+(?=(?:A/V|V/A|A|V)?\s*-)""")
    private val MARKERS = Regex("""(?<![A-Za-z])(A/V|V/A|A|V|N)(?![A-Za-z])""")
    private val ENDING = Regex("""(^\s*-)|((?<![A-Za-z])(A/V|V/A|A|V)\s*-)|(\s-[가-힣ㄱ-ㅎ(])""")
    private val OPTIONAL = Regex("""\(([^)]*)\)""")
    private val VARIANT_SEP = Regex("""[,|]|\s+/\s+""")
    private val SPACES = Regex("""\s+""")
    private val HANGUL_SYLLABLE = Regex("""[가-힣]""")
    private val HANGUL_ONLY = Regex("""^[가-힣ㄱ-ㅎ]+$""")

    fun keys(patterns: List<String>): Set<String> = patterns.flatMap { keys(it) }.toSet()

    fun keys(raw: String): Set<String> {
        val s = raw.replace(BRACKETS, "")
            .replace(HANGUL_SLASH_PARENS, "$1")
            .replace(NOTES, "")
            .replace(DIGITS, "")
        val out = linkedSetOf<String>()
        // Comas, "|" y " / " (con espacios) separan variantes completas; "/" dentro de un token expande
        // solo ese token ("하도 -아서/어서" → "하도 -아서", "하도 -어서", sin colisionar con "-어서").
        for (variant in s.split(VARIANT_SEP)) {
            val trimmed = variant.trim()
            if (trimmed.isEmpty()) continue
            val kind = if (ENDING.containsMatchIn(trimmed)) "E" else "P"
            val clean = trimmed.replace(NOUN_PHRASE, "").replace(MARKERS, " ").trim()
            // Primero (으), (이), (요): una versión sin lo opcional y otra con ello; luego expansión local de "/".
            val optionalExpanded = listOf(clean.replace(OPTIONAL, ""), clean.replace(OPTIONAL, "$1")).distinct()
            for (form in optionalExpanded.flatMap(::expandTokenSlashes)) {
                val key = joinBatchim(form.filterNot { it.isWhitespace() || it == '-' || it == '~' || it == '?' || it == '.' })
                if (key.isNotEmpty() && HANGUL_SYLLABLE.containsMatchIn(key)) out += "$kind:$key"
            }
        }
        return out
    }

    /**
     * Expande barras dentro de cada token sin partir la frase entera:
     * - «하도 -아서/어서» → «하도 -아서», «하도 -어서»
     * - «-아/어서» → «-아서», «-어서»
     * - «-ㄴ/은/는 것 같다» → «-ㄴ 것 같다», «-은 것 같다», «-는 것 같다»
     * - «-으니까/니까» → «-으니까», «-니까»
     */
    private fun expandTokenSlashes(text: String): List<String> {
        val tokens = text.split(SPACES).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        var forms = listOf("")
        for (token in tokens) {
            val choices = expandSlashToken(token)
            forms = forms.flatMap { prefix ->
                choices.map { c -> if (prefix.isEmpty()) c else "$prefix $c" }
            }.distinct().take(16)
        }
        return forms
    }

    private fun expandSlashToken(token: String): List<String> {
        if ('/' !in token) return listOf(token)
        val dash = token.startsWith("-") || token.startsWith("~")
        val body = token.trimStart('-', '~')
        val alts = body.split('/').filter { it.isNotEmpty() }
        if (alts.size < 2 || alts.any { !HANGUL_ONLY.matches(it) }) return listOf(token)
        val last = alts.last()
        val expanded = if (alts.dropLast(1).all { it.length == 1 } && last.length > 1 && !last.startsWith(alts.first())) {
            val tail = last.drop(1)
            alts.dropLast(1).map { it + tail } + last
        } else {
            alts
        }
        return expanded.map { if (dash) "-$it" else it }.distinct()
    }

    /** "(으)ㄹ" del libro queda como "으ㄹ": se une en la sílaba "을" como en el estándar (-을, -은, -음, -읍). */
    private fun joinBatchim(s: String): String =
        s.replace("으ㄹ", "을").replace("으ㄴ", "은").replace("으ㅁ", "음").replace("으ㅂ", "읍")

    fun matches(a: List<String>, b: List<String>): Boolean {
        val ka = keys(a)
        return keys(b).any { it in ka }
    }
}
