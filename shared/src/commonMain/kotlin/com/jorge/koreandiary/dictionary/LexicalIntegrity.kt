package com.jorge.koreandiary.dictionary

import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.pronunciation.SoundAlike

/**
 * Verificación de integridad lingüística sin IA contra el 한국어기초사전 y el catálogo estándar
 * del 국립국어원: evita que errores tipográficos o lecturas malas entren a Estudio o Anki sin aviso
 * y contrasta localmente las correcciones devueltas por la IA.
 */
object LexicalIntegrity {

    /** Resultado de comprobar una palabra (forma base de diccionario). */
    data class WordCheck(
        val form: String,
        /** Existe en el catálogo estándar o como palabra (no gramática) en el 한국어기초사전. */
        val verified: Boolean,
        /** Si escribió una forma conjugada o con partícula (ej. 먹었어요), las formas base reales. */
        val baseFormSuggestions: List<String> = emptyList(),
        /** Si no existe, palabras reales del diccionario que suenan igual o casi igual. */
        val soundSuggestions: List<SoundAlike.Suggestion> = emptyList(),
    )

    /** Resultado de comprobar un punto de gramática. */
    data class GrammarCheck(
        val pattern: String,
        /** Coincide con el catálogo estándar o con el 한국어기초사전 (entero o por partes). */
        val verified: Boolean,
        /** Si no está, una gramática del diccionario que se escribe casi igual (-느라구 → -느라고). */
        val similar: String? = null,
    )

    /** Una palabra coreana dentro de una oración que no se pudo verificar en el diccionario local. */
    data class UnknownToken(
        val surface: String,
        val suggestions: List<SoundAlike.Suggestion> = emptyList(),
    )

    /** Resultado del contraste local de una oración corregida por la IA. */
    data class SentenceAudit(
        val sentence: String,
        val unknownTokens: List<UnknownToken>,
    ) {
        val hasWarnings: Boolean get() = unknownTokens.isNotEmpty()
    }

    /**
     * ¿Existe [form] como palabra real (forma base) en el estándar o en el 한국어기초사전?
     * Sin diccionario ni catálogo (tests mínimos) no puede descartar y devuelve true.
     */
    fun isKnownWord(form: String, dictionary: KoreanDictionary?, catalog: StandardCatalog?): Boolean {
        val clean = form.trim()
        if (clean.isEmpty()) return false
        if (dictionary == null && catalog == null) return true
        if (catalog != null && runCatching { catalog.word(clean) }.getOrNull() != null) return true
        if (dictionary != null && runCatching { dictionary.isWord(clean) }.getOrDefault(false)) return true
        return false
    }

    /** Comprueba una palabra antes de guardarla en Estudio o mandarla a Anki. */
    fun checkWord(
        raw: String,
        dictionary: KoreanDictionary?,
        catalog: StandardCatalog?,
        soundAlike: SoundAlike? = null,
        maxSuggestions: Int = 2,
    ): WordCheck {
        val form = raw.trim()
        if (form.isEmpty()) return WordCheck(form, verified = false)
        val verified = isKnownWord(form, dictionary, catalog)
        if (verified) return WordCheck(form, verified = true)
        val baseForms = if (dictionary != null) {
            runCatching { dictionary.baseForms(form) }.getOrDefault(emptyList())
                .filter { !it.grammar && it.form != form }
                .map { it.form }
                .distinct()
                .take(maxSuggestions)
        } else {
            emptyList()
        }
        val sound = if (soundAlike != null && baseForms.isEmpty()) {
            runCatching { soundAlike.suggestions(form, max = maxSuggestions) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        return WordCheck(form, verified = false, baseFormSuggestions = baseForms, soundSuggestions = sound)
    }

    /**
     * ¿Coincide [pattern] con el catálogo estándar o con el 한국어기초사전 (entrada entera o
     * construcción compuesta cuyas piezas existen todas en el diccionario: [GrammarPieces])?
     */
    fun isKnownGrammar(pattern: String, dictionary: KoreanDictionary?, catalog: StandardCatalog?): Boolean {
        val clean = pattern.trim()
        if (clean.isEmpty()) return false
        if (dictionary == null && catalog == null) return true
        if (catalog != null && runCatching { catalog.grammar(listOf(clean)) }.getOrNull() != null) return true
        if (dictionary != null) {
            if (runCatching { DictionaryExplain.covers(dictionary, clean, isGrammar = true) }.getOrDefault(false)) return true
            if (runCatching { DictionaryExplain.references(dictionary, clean) }.getOrNull() != null) return true
            if (runCatching { dictionary.grammarPieces.check(clean).known }.getOrDefault(false)) return true
        }
        return false
    }

    /** Comprueba un patrón de gramática antes de guardarlo en Estudio. */
    fun checkGrammar(raw: String, dictionary: KoreanDictionary?, catalog: StandardCatalog?): GrammarCheck {
        val pattern = raw.trim()
        if (isKnownGrammar(pattern, dictionary, catalog)) return GrammarCheck(pattern, verified = true)
        val similar = runCatching { dictionary?.grammarPieces?.check(pattern)?.similar }.getOrNull()
        return GrammarCheck(pattern, verified = false, similar = similar)
    }

    /**
     * Contrasta una oración (o fragmento corregido por la IA) contra el diccionario local sin IA.
     * Devuelve solo los tokens coreanos que no pudieron verificarse ni como palabra, ni conjugación,
     * ni compuesto válido, ni partícula/terminación del 한국어기초사전.
     */
    fun auditSentence(
        sentence: String,
        dictionary: KoreanDictionary?,
        catalog: StandardCatalog? = null,
        analyzer: SentenceAnalyzer? = null,
        soundAlike: SoundAlike? = null,
    ): SentenceAudit {
        if (dictionary == null || sentence.isBlank()) return SentenceAudit(sentence, emptyList())
        val morphs = analyzer?.let { runCatching { it.analyze(sentence) }.getOrNull() }
        val unknown = mutableListOf<UnknownToken>()
        val seen = HashSet<String>()

        for (match in WORD_RE.findAll(sentence)) {
            val raw = match.value
            if (looksLikeGrammarNotation(raw)) continue
            val lead = EDGE_RE.find(raw)?.takeIf { it.range.first == 0 }?.value?.length ?: 0
            val text = raw.replace(EDGE_RE, "")
            if (text.isEmpty() || !text.any(Hangul::isSyllable)) continue
            val start = match.range.first + lead
            val end = start + text.length

            if (isRecognizedToken(text, start, end, dictionary, catalog, analyzer, morphs)) continue
            if (!seen.add(text)) continue
            val suggestions = soundHintsForToken(text, soundAlike)
            unknown += UnknownToken(surface = text, suggestions = suggestions)
        }
        return SentenceAudit(sentence, unknown)
    }

    private fun looksLikeGrammarNotation(raw: String): Boolean {
        val trimmed = raw.trim('"', '\'', '“', '”', '‘', '’', '«', '»', ',', '.', '?', '!', ';', ':')
        if (trimmed.isEmpty()) return true
        if (trimmed.startsWith("-") || trimmed.endsWith("-")) return true
        if ('/' in trimmed || '~' in trimmed) return true
        if ("(으)" in trimmed || "(이)" in trimmed || "(느)" in trimmed || "(스)" in trimmed) return true
        if (GRAMMAR_TAG_RE.containsMatchIn(trimmed)) return true
        if (trimmed.any(Hangul::isJamo)) return true
        return false
    }

    private fun isRecognizedToken(
        text: String,
        start: Int,
        end: Int,
        dictionary: KoreanDictionary,
        catalog: StandardCatalog?,
        analyzer: SentenceAnalyzer?,
        morphs: List<Morph>?,
    ): Boolean {
        // Mezcla con cifras o letras latinas (ej. 3시에, 10분, 2026년에, Anki에서, TV를): verificar solo la cola coreana.
        if (!text.all(Hangul::isSyllable)) {
            val tail = text.takeLastWhile(Hangul::isSyllable)
            if (tail.isEmpty()) return true
            return isRecognizedHangul(tail, dictionary, catalog)
        }
        if (isRecognizedHangul(text, dictionary, catalog)) return true
        if (analyzer != null && morphs != null) {
            if (runCatching { SentenceLemmas.lemma(analyzer, dictionary, morphs, start, end, text) }.getOrNull() != null) {
                return true
            }
            val pieces = SentenceLemmas.pieces(morphs, start, end)
            if (piecesRecognizedByDictionary(pieces, dictionary)) return true
        }
        if (isCompoundNounOrPlural(text, dictionary)) return true
        if (isVerbWithExtraEndingOrAux(text, dictionary)) return true
        return false
    }

    private fun isRecognizedHangul(text: String, dictionary: KoreanDictionary, catalog: StandardCatalog?): Boolean {
        if (catalog != null && runCatching { catalog.word(text) }.getOrNull() != null) return true
        if (dictionary.exists(text)) return true
        if (dictionary.entries("-$text").any { it.grammar }) return true
        if (runCatching { dictionary.baseForms(text) }.getOrDefault(emptyList()).isNotEmpty()) return true
        return false
    }

    /** Todas las piezas léxicas detectadas por Kiwi existen en el diccionario (ej. compuestos sin espacio). */
    private fun piecesRecognizedByDictionary(pieces: List<Morph>, dictionary: KoreanDictionary): Boolean {
        if (pieces.isEmpty()) return false
        var lexicalCount = 0
        for (m in pieces) {
            val tag = m.tag
            when {
                tag.startsWith("J") || tag.startsWith("E") || tag.startsWith("S") || tag == "VCP" || tag == "XSN" || tag == "XSV" || tag == "XSA" -> continue
                tag in VERBAL_TAGS -> {
                    lexicalCount++
                    if (!dictionary.isWord(m.form + "다") && !dictionary.exists(m.form)) return false
                }
                tag in NOMINAL_OR_MOD_TAGS -> {
                    lexicalCount++
                    if (!dictionary.isWord(m.form) && !dictionary.exists(m.form)) return false
                }
                else -> return false
            }
        }
        return lexicalCount > 0
    }

    /** Sustantivos compuestos sin espacio (한국어공부를, 여름방학에) o con sufijos plurales/honoríficos (친구들하고). */
    private fun isCompoundNounOrPlural(text: String, dictionary: KoreanDictionary): Boolean {
        for (stem in particleStrippedForms(text)) {
            if (stem.length >= 2 && stem.last() in SUFFIX_CHARS && dictionary.isWord(stem.dropLast(1))) return true
            // Dos palabras reales de al menos 2 sílabas unidas sin espacio (evita falsos positivos con sílabas sueltas).
            if (stem.length >= 4) {
                for (i in 2..(stem.length - 2)) {
                    val left = stem.substring(0, i)
                    val right = stem.substring(i)
                    if (dictionary.isWord(left) && dictionary.isWord(right)) return true
                }
            }
        }
        return false
    }

    /**
     * Verbos con terminaciones largas no listadas en [Lemmatizer] (ej. 가자마자, 먹을수록, 더울텐데) o
     * verbos auxiliares pegados sin espacio (ej. 먹어봤어요, 도와주세요, 잊어버렸어요).
     */
    private fun isVerbWithExtraEndingOrAux(text: String, dictionary: KoreanDictionary): Boolean {
        for (ending in EXTRA_VERB_ENDINGS) {
            if (Hangul.isJamo(ending[0])) {
                val rest = ending.substring(1)
                if (text.length > rest.length && text.endsWith(rest)) {
                    val head = text.dropLast(rest.length)
                    if (Hangul.finalOf(head) == ending[0].toString()) {
                        val base = Hangul.dropFinal(head)
                        if (base.isNotEmpty() && (dictionary.isWord(base + "다") || dictionary.isWord(head + "다"))) return true
                        if (runCatching { dictionary.baseForms(head) }.getOrDefault(emptyList()).any { it.isVerb }) return true
                    }
                }
            } else if (text.length > ending.length && text.endsWith(ending)) {
                val stem = text.dropLast(ending.length)
                if (dictionary.isWord(stem + "다")) return true
                if (stem.endsWith("으") && stem.length > 1 && dictionary.isWord(stem.dropLast(1) + "다")) return true
                if (runCatching { dictionary.baseForms(stem) }.getOrDefault(emptyList()).any { it.isVerb }) return true
            }
        }
        // Verbo en -아/-어 + auxiliar pegado sin espacio (먹어봤어요 = 먹어 + 봤어요).
        if (text.length >= 3) {
            for (i in 1..(text.length - 2)) {
                val left = text.substring(0, i)
                val right = text.substring(i)
                val rightVerbs = runCatching { dictionary.baseForms(right) }.getOrDefault(emptyList())
                if (rightVerbs.none { it.form in AUX_VERBS }) continue
                val leftEntries = runCatching { dictionary.baseForms(left) }.getOrDefault(emptyList())
                if (leftEntries.any { it.isVerb || (rightVerbs.any { r -> r.form == "하다" || r.form == "되다" } && !it.grammar) }) {
                    return true
                }
            }
        }
        return false
    }

    private fun soundHintsForToken(text: String, soundAlike: SoundAlike?): List<SoundAlike.Suggestion> {
        if (soundAlike == null) return emptyList()
        val direct = runCatching { soundAlike.suggestions(text, max = 2) }.getOrDefault(emptyList())
        if (direct.isNotEmpty()) return direct
        // Si lleva partícula (설겆이를 → 설겆이), sugerir sobre el sustantivo sin partícula.
        for (stem in particleStrippedForms(text)) {
            if (stem == text || stem.length < 2) continue
            val hits = runCatching { soundAlike.suggestions(stem, max = 2) }.getOrDefault(emptyList())
            if (hits.isNotEmpty()) return hits
        }
        return emptyList()
    }

    private fun particleStrippedForms(text: String): List<String> {
        val out = LinkedHashSet<String>()
        out += text
        for (p in Lemmatizer.PARTICLES) {
            if (text.length > p.length && text.endsWith(p)) out += text.dropLast(p.length)
        }
        return out.toList()
    }

    private val WORD_RE = Regex("\\S+")
    private val EDGE_RE = Regex("^[^가-힣0-9A-Za-z]+|[^가-힣0-9A-Za-z]+$")
    private val GRAMMAR_TAG_RE = Regex("""^(?:A/V|V/A|A|V|N)[가-힣-]*-""")
    private val VERBAL_TAGS = setOf("VV", "VA", "VX", "VCN")
    private val NOMINAL_OR_MOD_TAGS = setOf("NNG", "NNB", "NR", "NP", "MAG", "MAJ", "MM", "IC", "XR")
    private val SUFFIX_CHARS = setOf('들', '님', '씨')

    /** Terminaciones frecuentes que el lematizador simple puede no recortar sin Kiwi. */
    private val EXTRA_VERB_ENDINGS = listOf(
        "자마자", "ㄹ까봐", "을까봐", "려다가", "으려다가", "ㄹ텐데", "을텐데", "ㄹ텐데요", "을텐데요",
        "ㄹ뿐만", "을뿐만", "ㄹ수록", "을수록", "ㄹ지도", "을지도", "ㄹ게요", "을게요", "ㄹ래요", "을래요",
        "ㄹ거예요", "을거예요", "ㄹ거야", "을거야", "ㄹ걸요", "을걸요", "거든요", "잖아요", "느라고", "느라",
        "기에는", "기보다", "기때문에", "던데요", "더라고요", "더라구요", "다면서요", "라면서요", "자고",
    )

    private val AUX_VERBS = setOf(
        "보다", "주다", "드리다", "버리다", "놓다", "두다", "오다", "가다", "지다", "내다", "대다", "말다",
        "있다", "없다", "싶다", "하다", "되다",
    )
}
