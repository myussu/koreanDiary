package com.jorge.koreandiary.dictionary

import java.text.Normalizer

/** Papel de un verbo según su voz y régimen de partículas en el 한국어기초사전. */
enum class VerbRole(val code: String) {
    CAUSATIVE("causative"),
    PASSIVE("passive"),
    TRANSITIVE("transitive"),
    INTRANSITIVE("intransitive"),
}

/**
 * Análisis offline de un verbo del 한국어기초사전: voz (causativo/pasivo o transitivo/intransitivo),
 * verbo/adjetivo base cuando deriva de otro (`줄이다 ← 줄다`, `닫히다 ← 닫다`, `준비되다 ← 준비하다`),
 * patrón de partículas normalizado (`N을/를 줄이다`, `N에게 N을/를 먹이다`, `N이/가 닫히다`) y, en el
 * verbo base, su pareja derivada principal (`줄다 → causativo: 줄이다`).
 *
 * El formato de [cardText] sigue exactamente el contrato `Maru Korean` v3 compartido con Maru.
 */
data class VerbUsageInfo(
    val entry: DictEntry,
    val role: VerbRole,
    val baseForm: String? = null,
    val baseHomonym: Int = 0,
    val baseEs: String? = null,
    val baseEn: String? = null,
    val pattern: String = "",
    val partnerRole: VerbRole? = null,
    val partnerForm: String? = null,
) {
    /** Etiqueta de Anki para voz verbal (`verb::causative` / `verb::passive`); null en verbos normales. */
    val ankiTag: String?
        get() = when (role) {
            VerbRole.CAUSATIVE -> "verb::causative"
            VerbRole.PASSIVE -> "verb::passive"
            else -> null
        }

    /** ¿Va con objeto y sin él (버스에 타다, 버스를 타다)? El papel es entonces [VerbRole.INTRANSITIVE] y el patrón dice los dos (D-32). */
    val withAndWithoutObject: Boolean get() = role == VerbRole.INTRANSITIVE && pattern.contains(VerbUsage.OR_OBJECT)

    /** Línea lista para el campo `Usage` de Anki (`Maru Korean` v3) y para Estudio / Diccionario. */
    val cardText: String get() = format()

    fun format(): String {
        val gloss = VerbUsage.formatBaseGloss(baseEs, baseEn)
        return when (role) {
            VerbRole.CAUSATIVE -> buildDerived("Causativo", baseForm, gloss, pattern)
            VerbRole.PASSIVE -> buildDerived("Pasivo", baseForm, gloss, pattern)
            VerbRole.TRANSITIVE -> buildRegular("Transitivo", pattern, partnerRole, partnerForm)
            VerbRole.INTRANSITIVE -> buildRegular(if (withAndWithoutObject) "Transitivo e intransitivo" else "Intransitivo", pattern, partnerRole, partnerForm)
        }
    }

    private fun buildDerived(label: String, base: String?, gloss: String?, pat: String): String {
        val head = if (!base.isNullOrBlank()) {
            if (!gloss.isNullOrBlank()) "$label de $base ($gloss)" else "$label de $base"
        } else {
            label
        }
        return if (pat.isNotBlank()) "$head · $pat" else head
    }

    private fun buildRegular(label: String, pat: String, pRole: VerbRole?, pForm: String?): String =
        listOfNotNull(
            label,
            pat.takeIf { it.isNotBlank() },
            if (!pForm.isNullOrBlank() && (pRole == VerbRole.CAUSATIVE || pRole == VerbRole.PASSIVE)) {
                val pLabel = if (pRole == VerbRole.CAUSATIVE) "causativo" else "pasivo"
                "$pLabel: $pForm"
            } else null,
        ).joinToString(" · ")
}

/**
 * Clasificador determinista de voz y patrón de verbos coreanos a partir del 한국어기초사전 offline.
 * No usa IA ni requiere migración de Room: usa `DictDetail.related` (`가봐라`/`파생어`) y
 * `DictSense.patterns` (`1이 2를 줄이다`), ya empacados en el diccionario de la app.
 */
object VerbUsage {
    private val PAREN_SLOT = Regex("\\([^)]*\\)")
    private val SPACES = Regex("\\s+")
    private val STRICT_OBJ = Regex("\\d[을를](?:\\s|$|\\))")
    /** El objeto aunque no sea lo único que cabe ahí: «2에/를», «2를/로/에». */
    private val ANY_OBJ = Regex("\\d(?:[가-힣]+/)*[을를](?:/[가-힣]+)*(?:\\s|$|\\))")
    /** Lo que va con el verbo además del sujeto, también si es opcional: «2에/를», «(2와)». */
    private val COMPLEMENT = Regex("[2-9]([가-힣/]+)(?=\\s|$|\\))")
    internal const val OR_OBJECT = " o N을/를 "
    private val DAT = Regex("\\d[가-힣/]*에게(?:\\s|$|\\))")
    private val TARGET_HOMONYM = Regex("^(.+?)\\s*(\\d+)$")
    private val SENTENCE_OBJ_TOKEN = Regex("[가-힣]{2,}[을를](?![가-힣])")
    private val SENTENCE_DAT_TOKEN = Regex("[가-힣]+(?:에게|한테)(?![가-힣])")
    private val NOUNS_ENDING_IN_EUL = setOf("가을", "마을", "노을", "고을")

    private val CAUSATIVE_HINTS = listOf(
        "hacer ", "mostrar", "enseñar", "dar de ", "obligar", "forzar",
        "make ", "let ", "cause ", "show", "feed", "dress", "put on", "let someone",
    )
    private val PASSIVE_HINTS = listOf(
        "ser ", "verse", "oírse", "abrirse", "cerrarse",
        "be seen", "be heard", "be caught", "be opened", "be closed",
        "be ", "get ", "visible", "audible",
    )
    private val RETAINED_OBJECT_PASSIVE_GLOSSES = setOf("desplumarse", "chuparse")

    private val STOPWORDS = setOf(
        "de", "del", "la", "el", "los", "las", "un", "una", "en", "con", "por", "para", "que",
        "se", "su", "al", "lo", "como", "mas", "sin", "ser", "estar", "hacer", "algo", "alguien",
    )

    /**
     * Analiza [form] como verbo, desambiguando homónimos dobles (`보이다` pasivo vs causativo,
     * `들리다`, `잡히다`, `감기다`) con el homónimo preferido, significados y/o la oración de contexto.
     * Devuelve null si [form] no es un verbo (`동사`) en el diccionario o no aporta metadatos útiles.
     */
    fun analyze(
        dictionary: KoreanDictionary,
        form: String,
        sentence: String? = null,
        meaningEn: String? = null,
        meaningEs: String? = null,
        preferredHomonym: Int? = null,
    ): VerbUsageInfo? {
        val cleanForm = form.trim()
        if (cleanForm.isEmpty()) return null
        val entries = dictionary.entries(cleanForm).filter { !it.grammar && it.pos == "동사" }.take(8)
        if (entries.isEmpty()) return null

        val evaluated = entries.mapNotNull { e ->
            val detail = dictionary.detail(e) ?: return@mapNotNull null
            val info = analyzeEntry(dictionary, e, detail) ?: return@mapNotNull null
            Triple(e, detail, info)
        }
        if (evaluated.isEmpty()) return null
        if (evaluated.size == 1) return evaluated.first().third

        // 1. Homónimo explícito si vino de un sentido elegido del diccionario.
        if (preferredHomonym != null && preferredHomonym > 0) {
            evaluated.firstOrNull { it.first.homonym == preferredHomonym }?.let { return it.third }
        }

        // 2. Coincidencia directa con el significado en español del sentido (como DictionaryExplain.wordChoice).
        if (!meaningEs.isNullOrBlank()) {
            val senseScores = evaluated.map { (_, detail, _) ->
                detail.senses.maxOfOrNull { s -> meaningOverlap(meaningEs, s) } ?: 0
            }
            val bestScore = senseScores.max()
            if (bestScore > 0) {
                val winners = evaluated.indices.filter { senseScores[it] == bestScore }
                if (winners.size == 1) return evaluated[winners.single()].third
            }
        }

        // 3. Pistas de voz en los significados (español / inglés) y en las partículas de la oración.
        val hintText = listOfNotNull(meaningEs, meaningEn).joinToString(" ").lowercase()
        val hasCausativeHint = CAUSATIVE_HINTS.any { hintText.contains(it) }
        val hasPassiveHint = PASSIVE_HINTS.any { hintText.contains(it) }
        val hasSentenceObjOrDat = hasObjectOrDativeCue(sentence)
        val hasSentence = !sentence.isNullOrBlank()

        var bestIdx = 0
        var bestRank = Int.MIN_VALUE
        evaluated.forEachIndexed { i, (_, detail, info) ->
            var score = 0
            if (!meaningEs.isNullOrBlank()) {
                score += (detail.senses.maxOfOrNull { s -> meaningOverlap(meaningEs, s) } ?: 0) * 4
            }
            if (hasCausativeHint && !hasPassiveHint && info.role == VerbRole.CAUSATIVE) score += 3
            if (hasPassiveHint && !hasCausativeHint && info.role == VerbRole.PASSIVE) score += 3
            if (hasSentence) {
                if (hasSentenceObjOrDat) {
                    // De los que van con objeto y sin él, solo el que Jorge adelantó: 버스를 타요 es «subir a», no «mezclar».
                    // Con todos, 달걀을 깨다 «romper» pasaría a «despertar» (D-32).
                    if (info.role == VerbRole.CAUSATIVE || info.role == VerbRole.TRANSITIVE || info.withAndWithoutObject && dictionary.wasMovedFirst(info.entry)) score += 2
                } else {
                    if (info.role == VerbRole.PASSIVE || info.role == VerbRole.INTRANSITIVE) score += 1
                }
            }
            // Desempate determinista: respeta COMMON_FIRST (índice menor).
            if (score > bestRank) {
                bestRank = score
                bestIdx = i
            }
        }
        return evaluated[bestIdx].third
    }

    /** Analiza una entrada específica [entry] del diccionario (cuando ya se conoce el homónimo exacto). */
    fun analyzeEntry(dictionary: KoreanDictionary, entry: DictEntry, detail: DictDetail): VerbUsageInfo? {
        if (entry.grammar || entry.pos != "동사") return null
        // 1. Verbo derivado directo (`가봐라 → 동사/형용사`) o pasivo `X되다 ← X하다` transitivo.
        classifyDerived(dictionary, entry, detail)?.let { return it }

        // 2. Verbo normal (`Transitivo` / `Intransitivo`), buscando si tiene pareja derivada común.
        val rawPat = firstPattern(detail)
        if (rawPat.isBlank()) return null
        val role = if (hasStrictObject(rawPat)) VerbRole.TRANSITIVE else VerbRole.INTRANSITIVE
        val partner = findDerivedPartner(dictionary, entry, detail, role)
        return VerbUsageInfo(
            entry = entry,
            role = role,
            pattern = withAndWithoutObject(detail, entry.form).takeIf { role == VerbRole.INTRANSITIVE } ?: normalizePattern(rawPat, entry.form, role),
            partnerRole = partner?.first,
            partnerForm = partner?.second,
        )
    }

    /**
     * «N에 o N을/를 타다», si en el significado que sale primero el verbo admite objeto pero no siempre lo lleva; null si no.
     * Con mirar solo el primer patrón, 타다, 만나다 o 가다 decían «N이/가», como si 버스를 타요 estuviera mal (D-32).
     */
    private fun withAndWithoutObject(detail: DictDetail, form: String): String? {
        val patterns = detail.usualFirst.firstNotNullOfOrNull { s -> s.patterns.map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { null } }.orEmpty()
        if (patterns.none { ANY_OBJ.containsMatchIn(stripParens(it)) }) return null
        val without = patterns.firstOrNull { !hasStrictObject(it) } ?: return null
        val particle = COMPLEMENT.find(without)?.groupValues?.get(1)?.split('/')?.firstOrNull { it != "을" && it != "를" }
        return "N${PARTICLES[particle] ?: particle ?: "이/가"}$OR_OBJECT$form"
    }

    private val PARTICLES = mapOf("이" to "이/가", "가" to "이/가", "와" to "와/과", "로" to "(으)로")

    /**
     * Formatea la glosa del verbo base priorizando español y sumando inglés si ambos existen:
     * `("disminuir, achicar", "to decrease; lessen")` → `"disminuir · to decrease"`.
     */
    fun formatBaseGloss(es: String?, en: String?): String? {
        val cleanEs = es?.let(::shortSpanish)?.takeIf { it.isNotEmpty() }
        val cleanEn = en?.let(::shortEnglish)?.takeIf { it.isNotEmpty() }
        return when {
            cleanEs != null && cleanEn != null -> "$cleanEs · $cleanEn"
            cleanEs != null -> cleanEs
            cleanEn != null -> cleanEn
            else -> null
        }
    }

    /** Normaliza un patrón de KRDICT (`1이 2를 줄이다`, `1이 2에게 3을 먹이다`) a notación limpia de estudiante. */
    fun normalizePattern(rawPattern: String, verbForm: String, role: VerbRole): String {
        val clean = rawPattern.trim()
        if (clean.isEmpty()) return ""
        val required = stripParens(clean)
        val objMatch = STRICT_OBJ.find(required)
        val datMatch = DAT.find(required)
        val hasObj = objMatch != null
        val datBeforeObj = datMatch != null && objMatch != null && datMatch.range.first < objMatch.range.first
        val pureAgentDat = datMatch != null && (!verbForm.endsWith("되다") || !datMatch.value.contains("에/"))
        return when {
            role == VerbRole.PASSIVE && datBeforeObj -> "N이/가 N에게 N을/를 $verbForm"
            role == VerbRole.PASSIVE && !hasObj && pureAgentDat -> "N이/가 N에게 $verbForm"
            role == VerbRole.PASSIVE -> "N이/가 $verbForm"
            datBeforeObj -> "N에게 N을/를 $verbForm"
            hasObj -> "N을/를 $verbForm"
            else -> "N이/가 $verbForm"
        }
    }

    private fun classifyDerived(dictionary: KoreanDictionary, entry: DictEntry, detail: DictDetail): VerbUsageInfo? {
        val rawPat = firstPattern(detail)
        // A. Vínculo directo `가봐라` hacia un verbo o adjetivo.
        for ((relType, relTarget) in detail.related) {
            if (relType != "가봐라") continue
            val baseEntry = lookupBase(dictionary, entry.form, relTarget) ?: continue
            if (baseEntry.form == entry.form) continue
            val reqPat = stripParens(rawPat)
            val hasObj = STRICT_OBJ.containsMatchIn(reqPat)
            val hasDat = DAT.containsMatchIn(reqPat)
            // Con el español que trae el diccionario: RETAINED_OBJECT_PASSIVE_GLOSSES está escrito para ese.
            val firstGloss = detail.senses.firstOrNull()?.let { it.before ?: it }?.lemma
                ?.let(PeruSpanish::adaptLemma)?.trim()?.lowercase().orEmpty()
            val retainedObjectPassive = hasObj && hasDat && isPassiveSpanishGloss(firstGloss)
            val role = when {
                baseEntry.pos == "형용사" -> VerbRole.CAUSATIVE
                retainedObjectPassive -> VerbRole.PASSIVE
                hasObj -> VerbRole.CAUSATIVE
                else -> VerbRole.PASSIVE
            }
            val baseDetail = dictionary.detail(baseEntry)
            return VerbUsageInfo(
                entry = entry,
                role = role,
                baseForm = baseEntry.form,
                baseHomonym = baseEntry.homonym,
                baseEs = firstGloss(baseDetail),
                baseEn = dictionary.englishGloss(baseEntry.form, baseEntry.homonym),
                pattern = normalizePattern(rawPat, entry.form, role),
            )
        }

        // B. Par productivo `X되다` (intransitivo) ← `X하다` (transitivo con objeto estricto `을/를`).
        if (entry.form.endsWith("되다") && entry.form.length > 2 && rawPat.isNotBlank() && !hasStrictObject(rawPat)) {
            val hadaForm = entry.form.dropLast(2) + "하다"
            val hadaEntry = dictionary.entries(hadaForm).firstOrNull { !it.grammar && it.pos == "동사" }
            val hadaDetail = hadaEntry?.let(dictionary::detail)
            val hadaPat = firstPattern(hadaDetail)
            if (hadaEntry != null && hasStrictObject(hadaPat)) {
                return VerbUsageInfo(
                    entry = entry,
                    role = VerbRole.PASSIVE,
                    baseForm = hadaEntry.form,
                    baseHomonym = hadaEntry.homonym,
                    baseEs = firstGloss(hadaDetail),
                    baseEn = dictionary.englishGloss(hadaEntry.form, hadaEntry.homonym),
                    pattern = normalizePattern(rawPat, entry.form, VerbRole.PASSIVE),
                )
            }
        }
        return null
    }

    /** Busca el derivado principal (`causativo: 줄이다`, `pasivo: 닫히다` / `준비되다`) para un verbo base. */
    private fun findDerivedPartner(
        dictionary: KoreanDictionary,
        entry: DictEntry,
        detail: DictDetail,
        baseRole: VerbRole,
    ): Pair<VerbRole, String>? {
        val candidates = mutableListOf<Triple<DictEntry, VerbRole, String>>()
        for ((relType, relTarget) in detail.related) {
            if (relType != "파생어") continue
            val (targetForm, targetHom) = parseTarget(relTarget)
            if (targetForm == entry.form) continue
            val entries = dictionary.entries(targetForm).filter { !it.grammar && it.pos == "동사" }
            val chosen = if (targetHom != null) {
                entries.firstOrNull { it.homonym == targetHom } ?: entries.firstOrNull()
            } else {
                entries.firstOrNull()
            } ?: continue
            val derivedDetail = dictionary.detail(chosen) ?: continue
            val derived = classifyDerived(dictionary, chosen, derivedDetail) ?: continue
            if (derived.baseForm == entry.form && (derived.role == VerbRole.CAUSATIVE || derived.role == VerbRole.PASSIVE)) {
                candidates += Triple(chosen, derived.role, chosen.form)
            }
        }
        if (candidates.isNotEmpty()) {
            val best = candidates.minWith(compareBy<Triple<DictEntry, VerbRole, String>> { if (it.first.level == 0) 9 else it.first.level }.thenBy { it.first.homonym })
            return best.second to best.third
        }

        // Par `X하다` (transitivo) → `X되다` intransitivo en el diccionario.
        if (baseRole == VerbRole.TRANSITIVE && entry.form.endsWith("하다") && entry.form.length > 2) {
            val doedaForm = entry.form.dropLast(2) + "되다"
            val doedaEntry = dictionary.entries(doedaForm).firstOrNull { !it.grammar && it.pos == "동사" }
            val doedaPat = firstPattern(doedaEntry?.let(dictionary::detail))
            if (doedaEntry != null && doedaPat.isNotBlank() && !hasStrictObject(doedaPat)) {
                return VerbRole.PASSIVE to doedaEntry.form
            }
        }
        return null
    }

    private fun lookupBase(dictionary: KoreanDictionary, srcForm: String, rawTarget: String): DictEntry? {
        val (baseForm, explicitHomonym) = parseTarget(rawTarget)
        val cands = dictionary.entries(baseForm).filter { !it.grammar && (it.pos == "동사" || it.pos == "형용사") }
        if (cands.isEmpty()) return null
        val reciprocal = cands.filter { cand ->
            dictionary.detail(cand)?.related.orEmpty().any { (rt, rv) -> rt == "파생어" && parseTarget(rv).first == srcForm }
        }
        val pool = reciprocal.ifEmpty { cands }
        if (explicitHomonym != null) {
            pool.firstOrNull { it.homonym == explicitHomonym }?.let { return it }
            if (reciprocal.isEmpty()) {
                cands.firstOrNull { it.homonym == explicitHomonym }?.let { return it }
            }
        }
        return pool.minWithOrNull(
            compareBy<DictEntry> { if (it.pos == "동사") 0 else 1 }
                .thenBy { if (it.level == 0) 9 else it.level }
                .thenBy { it.homonym },
        )
    }

    private fun parseTarget(raw: String): Pair<String, Int?> {
        val trimmed = raw.trim()
        val match = TARGET_HOMONYM.matchEntire(trimmed)
        return if (match != null) {
            match.groupValues[1].trim() to match.groupValues[2].toIntOrNull()
        } else {
            trimmed to null
        }
    }

    private fun firstPattern(detail: DictDetail?): String =
        detail?.senses.orEmpty().asSequence()
            .flatMap { it.patterns.asSequence() }
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()

    private fun firstGloss(detail: DictDetail?): String? =
        detail?.usualFirst.orEmpty().firstNotNullOfOrNull { it.lemma?.trim()?.takeIf { l -> l.isNotEmpty() } }

    private fun stripParens(pat: String): String = pat.replace(PAREN_SLOT, " ").replace(SPACES, " ").trim()

    private fun hasStrictObject(pat: String): Boolean = STRICT_OBJ.containsMatchIn(stripParens(pat))

    private fun isPassiveSpanishGloss(firstGlossLower: String): Boolean {
        if (firstGlossLower.isEmpty()) return false
        val firstTerm = firstGlossLower.split(',', ';').first().trim()
        return firstTerm.startsWith("ser ") || firstTerm in RETAINED_OBJECT_PASSIVE_GLOSSES
    }

    private fun hasObjectOrDativeCue(sentence: String?): Boolean {
        if (sentence.isNullOrBlank()) return false
        if (SENTENCE_DAT_TOKEN.containsMatchIn(sentence)) return true
        return SENTENCE_OBJ_TOKEN.findAll(sentence).any { it.value !in NOUNS_ENDING_IN_EUL }
    }

    private fun shortSpanish(gloss: String): String = DictionaryExtrasOf.shortGloss(gloss)

    private fun shortEnglish(gloss: String): String {
        val first = gloss.split(';', ',').first().trim()
        return if (first.length > 40) first.take(40).substringBeforeLast(' ', first.take(40)).trimEnd(',', ';', ' ') else first
    }

    private fun meaningOverlap(meaning: String, sense: DictSense): Int {
        val words = plainAscii(meaning).split(Regex("[^a-z]+")).filter { it.length >= 3 && it !in STOPWORDS }.toSet()
        if (words.isEmpty()) return 0
        val text = plainAscii(listOfNotNull(sense.everySpanish, sense.definition).joinToString(" "))
        return words.count { w -> Regex("\\b${Regex.escape(w)}").containsMatchIn(text) }
    }

    private fun plainAscii(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace('ñ', 'n')
}
