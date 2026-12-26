package com.jorge.koreandiary.dictionary

/** Regla de un prefijo productivo coreano (sino-coreano con hanja o nativo). */
data class PrefixRule(
    val hangul: String,
    /** Hanja del prefijo (`不`, `非`, `無`…); null para prefijos nativos (`되-`, `덧-`, `헛-`…). */
    val hanja: Char?,
    /** Significado corto del prefijo en español. */
    val glossEs: String,
    /** Categorías admitidas (especialmente relevante en prefijos nativos). */
    val allowedPos: Set<String> = setOf("명사", "동사", "형용사"),
    /** Permite raíces nominales comunes de una sílaba (`맨손`, `맨발`, `맨몸`, `맨눈`). */
    val allowOneSyllableNoun: Boolean = false,
)

/** Descomposición segura de una palabra con prefijo productivo (`불가능하다 = 불- (不, no) + 가능하다`). */
data class WordPrefixInfo(
    val prefix: String,
    val hanja: Char?,
    val prefixGloss: String,
    val baseForm: String,
    val baseEs: String?,
    val baseEn: String?,
) {
    /** Texto listo para Diccionario, Estudio y el campo `Usage` de Anki (`Maru Korean` v3). */
    val text: String get() = format()

    fun format(): String {
        val head = if (hanja != null) "$prefix- ($hanja, $prefixGloss)" else "$prefix- ($prefixGloss)"
        val gloss = VerbUsage.formatBaseGloss(baseEs, baseEn)
        val base = if (!gloss.isNullOrBlank()) "$baseForm ($gloss)" else baseForm
        return "$head + $base"
    }
}

/**
 * Detector offline de prefijos productivos coreanos (`불-`, `부-`, `비-`, `무-`, `미-`, `재-`, `과-`, `초-`,
 * `반-`, `신-`, `구-`, `다-`, `저-`, `고-`, y nativos `되-`, `덧-`, `빗-`, `헛-`, `맨-`, `풋-`, `맏-`).
 *
 * Para evitar falsos positivos (`불고기`, `반대하다`, `불과하다`, `빗기다`):
 * - En palabras sino-coreanas del diccionario exige que el primer carácter hanja de `origin` coincida
 *   con el prefijo, que la raíz exista con exactamente el resto del hanja y tenga ≥ 2 hanja (o sea un
 *   adjetivo de nivel 1 con `불-`/`부-`, como `불편하다 ← 편하다`).
 * - En palabras nativas del diccionario descarta verbos derivados cuyo `가봐라` no empiece por el prefijo
 *   (`빗기다 ← 빗다`).
 * - En palabras compuestas con prefijo que no figuran como entrada propia en el diccionario (p. ej.
 *   `불안전하다`), acepta `prefijo + raíz` si la raíz existe con ≥ 2 hanja (en hanja) o categoría válida (en nativos).
 */
object WordPrefix {
    private val NON_CORE = Regex("[^가-힣\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF]")
    private val HANJA = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF]")
    private val BU_INITIALS = setOf('ㄷ', 'ㅈ')

    val HANJA_PREFIXES: List<PrefixRule> = listOf(
        PrefixRule("불", '不', "no"),
        PrefixRule("부", '不', "no"),
        PrefixRule("비", '非', "no"),
        PrefixRule("무", '無', "sin"),
        PrefixRule("미", '未', "aún no"),
        PrefixRule("재", '再', "re-"),
        PrefixRule("과", '過', "en exceso"),
        PrefixRule("초", '超', "súper"),
        PrefixRule("반", '反', "anti-"),
        PrefixRule("신", '新', "nuevo"),
        PrefixRule("구", '舊', "antiguo"),
        PrefixRule("다", '多', "multi-"),
        PrefixRule("저", '低', "bajo"),
        PrefixRule("고", '高', "alto"),
    )

    val NATIVE_PREFIXES: List<PrefixRule> = listOf(
        PrefixRule("되", null, "de vuelta", allowedPos = setOf("동사")),
        PrefixRule("덧", null, "encima", allowedPos = setOf("동사", "명사")),
        PrefixRule("빗", null, "desviado", allowedPos = setOf("동사")),
        PrefixRule("헛", null, "en vano", allowedPos = setOf("명사", "동사", "형용사")),
        PrefixRule("맨", null, "solo / desnudo", allowedPos = setOf("명사"), allowOneSyllableNoun = true),
        PrefixRule("풋", null, "inmaduro", allowedPos = setOf("명사")),
        PrefixRule("맏", null, "primogénito", allowedPos = setOf("명사")),
    )

    /** Analiza una palabra (esté o no listada en el diccionario, p. ej. `불가능하다` y `불안전하다`). */
    fun analyze(dictionary: KoreanDictionary, form: String): WordPrefixInfo? {
        val clean = form.trim()
        if (clean.length < 2) return null
        val entries = dictionary.entries(clean).filter { !it.grammar && it.pos in CONTENT_POS }
        if (entries.isNotEmpty()) {
            for (e in entries.take(4)) {
                val detail = dictionary.detail(e) ?: continue
                analyzeEntry(dictionary, e, detail)?.let { return it }
            }
            return null
        }
        return analyzeUnlisted(dictionary, clean)
    }

    /** Analiza una entrada específica ya resuelta del diccionario. */
    fun analyzeEntry(dictionary: KoreanDictionary, entry: DictEntry, detail: DictDetail): WordPrefixInfo? {
        if (entry.grammar || entry.pos !in CONTENT_POS || entry.form.length < 2) return null
        val origin = detail.origin?.trim().orEmpty()
        if (origin.isNotEmpty()) {
            val firstChar = origin.first()
            for (rule in HANJA_PREFIXES) {
                if (rule.hanja != firstChar || !entry.form.startsWith(rule.hangul)) continue
                val rest = entry.form.drop(rule.hangul.length)
                if (rest.length < 2) continue
                val remCore = NON_CORE.replace(origin.drop(1), "")
                if (remCore.isEmpty()) continue
                val rootHanjaCount = HANJA.findAll(remCore).count()
                val rootEntry = dictionary.entries(rest).firstOrNull { cand ->
                    if (cand.grammar || !compatiblePos(entry.pos, cand.pos)) return@firstOrNull false
                    val rootOrigin = dictionary.detail(cand)?.origin?.let { NON_CORE.replace(it, "") }.orEmpty()
                    if (rootOrigin != remCore) return@firstOrNull false
                    rootHanjaCount >= 2 || (entry.pos == "형용사" && cand.pos == "형용사" && cand.level == 1 && rule.hangul in setOf("불", "부"))
                } ?: continue
                return buildInfo(dictionary, rule, rootEntry)
            }
            return null
        }

        // Palabra nativa sin hanja: descartar verbos derivados cuya base `가봐라` no tenga a su vez el prefijo (빗기다 ← 빗다).
        val derivedTargets = detail.related.filter { it.first == "가봐라" }.map { it.second.trim() }
        for (rule in NATIVE_PREFIXES) {
            if (entry.pos !in rule.allowedPos || !entry.form.startsWith(rule.hangul)) continue
            if (derivedTargets.any { t ->
                    val targetForm = t.replace(Regex("\\s*\\d+$"), "")
                    val targetIsPredicate = dictionary.entries(targetForm).any { !it.grammar && (it.pos == "동사" || it.pos == "형용사") }
                    if (!targetIsPredicate) return@any false
                    val targetRest = if (targetForm.startsWith(rule.hangul)) targetForm.drop(rule.hangul.length) else ""
                    targetRest.length < 2 || dictionary.entries(targetRest).none { !it.grammar && (it.pos == "동사" || it.pos == "형용사") }
                }
            ) continue
            val rest = entry.form.drop(rule.hangul.length)
            if (rest.isEmpty()) continue
            if (rest.length == 1 && !rule.allowOneSyllableNoun) continue
            val rootEntry = dictionary.entries(rest).firstOrNull { cand ->
                !cand.grammar && compatiblePos(entry.pos, cand.pos) && (rest.length >= 2 || cand.level in 1..2)
            } ?: continue
            return buildInfo(dictionary, rule, rootEntry)
        }
        return null
    }

    /**
     * Combina [VerbUsage] y [WordPrefix] para el campo `Usage` de Anki (`Maru Korean` v3) y la ficha
     * de Estudio:
     * - Verbo causativo/pasivo: conserva la línea de [VerbUsage] (ya explica su verbo base).
     * - Verbo normal con prefijo (`되돌아가다`): «되- (de vuelta) + 돌아가다 (…) · Intransitivo · N이/가 되돌아가다».
     * - Adjetivo/sustantivo con prefijo (`불가능하다`, `불안전하다`, `헛수고`, `맨손`): «불- (不, no) + 가능하다 (…)».
     */
    fun combinedUsage(
        dictionary: KoreanDictionary,
        form: String,
        verbUsage: VerbUsageInfo? = null,
    ): String {
        val prefix = analyze(dictionary, form)
        if (verbUsage != null) {
            return if (prefix != null && verbUsage.role != VerbRole.CAUSATIVE && verbUsage.role != VerbRole.PASSIVE) {
                "${prefix.text} · ${verbUsage.cardText}"
            } else {
                verbUsage.cardText
            }
        }
        return prefix?.text.orEmpty()
    }

    private fun analyzeUnlisted(dictionary: KoreanDictionary, form: String): WordPrefixInfo? {
        if (form.length < 3 || !form.all(Hangul::isSyllable)) return null
        val secondInitial = Hangul.parts(form[1])?.initialJamo
        for (rule in HANJA_PREFIXES) {
            if (!form.startsWith(rule.hangul)) continue
            if (rule.hangul == "부" && secondInitial !in BU_INITIALS) continue
            if (rule.hangul == "불" && secondInitial in BU_INITIALS) continue
            val rest = form.drop(rule.hangul.length)
            if (rest.length < 2) continue
            val rootEntry = dictionary.entries(rest).firstOrNull { cand ->
                if (cand.grammar || cand.pos !in CONTENT_POS) return@firstOrNull false
                val orig = dictionary.detail(cand)?.origin.orEmpty()
                HANJA.findAll(orig).count() >= 2
            } ?: continue
            return buildInfo(dictionary, rule, rootEntry)
        }
        for (rule in NATIVE_PREFIXES) {
            if (!form.startsWith(rule.hangul)) continue
            val rest = form.drop(rule.hangul.length)
            if (rest.length < 2 && !(rule.allowOneSyllableNoun && rest.length == 1)) continue
            val rootEntry = dictionary.entries(rest).firstOrNull { cand ->
                !cand.grammar && cand.pos in rule.allowedPos && (rest.length >= 2 || cand.level in 1..2)
            } ?: continue
            return buildInfo(dictionary, rule, rootEntry)
        }
        return null
    }

    private fun buildInfo(dictionary: KoreanDictionary, rule: PrefixRule, rootEntry: DictEntry): WordPrefixInfo {
        val rootDetail = dictionary.detail(rootEntry)
        val rootEs = rootDetail?.usualFirst.orEmpty().firstNotNullOfOrNull { it.lemma?.trim()?.takeIf { l -> l.isNotEmpty() } }
        val rootEn = dictionary.englishGloss(rootEntry.form, rootEntry.homonym)
        return WordPrefixInfo(
            prefix = rule.hangul,
            hanja = rule.hanja,
            prefixGloss = rule.glossEs,
            baseForm = rootEntry.form,
            baseEs = rootEs,
            baseEn = rootEn,
        )
    }

    private fun compatiblePos(a: String, b: String): Boolean =
        a == b || (a in PREDICATE_POS && b in PREDICATE_POS)

    private val PREDICATE_POS = setOf("동사", "형용사")
    private val CONTENT_POS = setOf("명사", "동사", "형용사")
}
