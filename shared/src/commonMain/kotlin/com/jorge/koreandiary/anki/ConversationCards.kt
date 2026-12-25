package com.jorge.koreandiary.anki

import com.jorge.koreandiary.conversation.ExternalChatSummary
import com.jorge.koreandiary.conversation.ExternalSentenceReason
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.dictionary.LexicalIntegrity
import com.jorge.koreandiary.dictionary.SentenceAnalyzer
import com.jorge.koreandiary.dictionary.VerbUsage
import com.jorge.koreandiary.dictionary.WordPrefix

/** De dónde sale una palabra propuesta para Anki desde una conversación externa. */
enum class ConversationWordOrigin(
    val label: String,
    val defaultSelected: Boolean,
    val secondary: Boolean,
) {
    /** La IA la dijo y no la entendiste, preguntaste por ella o era palabra clave de una oración difícil. */
    ASKED("Consultada", defaultSelected = true, secondary = false),
    /** La intentaste usar en la conversación y tuvo error. */
    FAILED("Con error", defaultSelected = false, secondary = false),
    /** Preguntaste cómo decirla o recibiste pista antes de usarla. */
    HELPED("Con ayuda", defaultSelected = false, secondary = false),
    /** La usaste bien de forma espontánea (disponible en el bloque desplegable por si quieres tarjeta). */
    PRACTICED("Practicada", defaultSelected = false, secondary = true),
}

/** Una palabra de una conversación externa propuesta para `Maru Korean` v3. [meaningByAi] y [hint]: como en [WordProposal]. */
data class ConversationWordProposal(
    val card: WordCard,
    val origin: ConversationWordOrigin,
    val preselected: Boolean,
    val verified: Boolean = true,
    val meaningByAi: Boolean = false,
    val hint: MeaningHint = MeaningHint(),
)

/** Una oración de una conversación externa propuesta para `Maru Korean Sentence` v2. */
data class ConversationSentenceProposal(
    val card: SentenceCard,
    val reason: ExternalSentenceReason,
    val preselected: Boolean,
    val rawKey: String = WorkbookCards.key(card),
    val edited: Boolean = false,
)

/**
 * Construye localmente tarjetas de Maru (`Maru Korean` v3 y `Maru Korean Sentence` v2) a partir del
 * JSON estructurado de una conversación externa. Como en [WorkbookCards], el diccionario aporta
 * categoría, pronunciación, nivel, uso del verbo, glosa en español y desglose de oraciones sin IA.
 */
object ConversationCards {
    const val CONVERSATION_TAG = "diario::conversacion"

    /** «Conversación · Planes de fin de semana». */
    fun source(topic: String): String =
        topic.trim().let { if (it.isEmpty()) "Conversación externa" else "Conversación · $it" }

    /**
     * Oraciones propuestas para `Maru Korean Sentence`. Vienen premarcadas las que no entendiste o
     * fueron corregidas; las «Más natural» quedan desmarcadas por defecto.
     */
    fun sentences(
        summary: ExternalChatSummary,
        dictionary: KoreanDictionary?,
        analyzer: SentenceAnalyzer?,
        source: String,
        month: String,
        edits: Map<String, SentenceEdit> = emptyMap(),
    ): List<ConversationSentenceProposal> {
        val tags = MaruCards.tags(listOf(WorkbookCards.TAG, "sentence", CONVERSATION_TAG, "added::$month"))
        val out = mutableListOf<ConversationSentenceProposal>()
        for (item in summary.sentences) {
            val rawKorean = item.korean.trim()
            if (rawKorean.isEmpty()) continue
            val rawKey = "s:" + WorkbookCards.normalized(rawKorean)
            val edit = edits[rawKey]
            val finalText = edit?.sentence?.trim()?.takeIf { it.isNotEmpty() } ?: rawKorean
            val finalTranslation = edit?.translation?.trim() ?: item.english.trim()
            val grammarNotes = buildList {
                item.grammar.forEach { g ->
                    val form = g.form.trim()
                    if (form.isNotEmpty()) add(GrammarNote(form, g.note.trim()))
                }
                val note = item.note.trim()
                if (note.isNotEmpty()) add(GrammarNote("", note))
            }.distinctBy { it.head.ifEmpty { it.body } }
            val card = SentenceCard(
                sentence = finalText,
                translation = finalTranslation,
                // El chat ya dijo qué significan ahí sus palabras clave: en la oración, lo mismo que en su tarjeta.
                words = dictionary?.let { d ->
                    WorkbookCards.wordsOf(d, finalText, analyzer, item.words.associate { it.form.trim() to it.meaningEs })
                }.orEmpty(),
                grammar = grammarNotes,
                source = source,
                tags = tags,
            )
            out += ConversationSentenceProposal(
                card = card,
                reason = item.reason,
                preselected = item.reason.defaultSelected,
                rawKey = rawKey,
                edited = edit != null,
            )
        }
        return out.distinctBy { WorkbookCards.normalized(it.card.sentence) }
    }

    /**
     * Palabras propuestas para `Maru Korean` v3: primero las consultadas y las usadas con error o
     * ayuda; después las demás palabras practicadas (marcadas con [ConversationWordOrigin.secondary]
     * para mostrarlas en un desplegable). Nunca premarca una palabra sin verificar en el diccionario
     * ni en el estándar, ni adjunta una oración que no contenga realmente la palabra.
     */
    fun words(
        summary: ExternalChatSummary,
        dictionary: KoreanDictionary?,
        catalog: StandardCatalog?,
        analyzer: SentenceAnalyzer?,
        source: String,
        month: String,
        edits: Map<String, SentenceEdit> = emptyMap(),
    ): List<ConversationWordProposal> {
        fun resolveSentence(item: com.jorge.koreandiary.conversation.ExternalSentenceItem): Pair<String, String>? {
            val rawKorean = item.korean.trim()
            if (rawKorean.isEmpty()) return null
            val edit = edits["s:" + WorkbookCards.normalized(rawKorean)]
            val finalText = edit?.sentence?.trim()?.takeIf { it.isNotEmpty() } ?: rawKorean
            val finalTranslation = edit?.translation?.trim() ?: item.english.trim()
            return finalText to finalTranslation
        }

        val resolvedSentences: List<Pair<String, String>> = summary.sentences.mapNotNull(::resolveSentence)

        data class Candidate(
            val form: String,
            val kind: String,
            val english: String,
            val meaningEs: String,
            val origin: ConversationWordOrigin,
            val preferredSentence: Pair<String, String>? = null,
            /** Qué significa en [preferredSentence], en inglés y en español. */
            val there: Pair<String, String>? = null,
        )

        val candidates = linkedMapOf<String, Candidate>()
        fun register(
            formRaw: String,
            kind: String,
            english: String,
            meaningEs: String,
            origin: ConversationWordOrigin,
            preferredSentence: Pair<String, String>? = null,
            preserveExistingOrigin: Boolean = false,
        ) {
            val form = formRaw.trim()
            if (form.isEmpty() || kind == "gramatica") return
            val existing = candidates[form]
            if (existing == null) {
                candidates[form] = Candidate(
                    form, kind, english.trim(), meaningEs.trim(), origin, preferredSentence, preferredSentence?.let { english.trim() to meaningEs.trim() },
                )
            } else {
                // Conservar el origen más relevante (sin promover FAILED/HELPED desde oraciones) y completar metadatos.
                val bestOrigin = if (preserveExistingOrigin) existing.origin
                else if (origin.ordinal < existing.origin.ordinal) origin else existing.origin
                candidates[form] = existing.copy(
                    kind = if (existing.kind == "otro" && kind != "otro") kind else existing.kind,
                    english = existing.english.ifEmpty { english.trim() },
                    meaningEs = existing.meaningEs.ifEmpty { meaningEs.trim() },
                    origin = bestOrigin,
                    preferredSentence = existing.preferredSentence ?: preferredSentence,
                    there = if (existing.preferredSentence != null) existing.there else preferredSentence?.let { english.trim() to meaningEs.trim() },
                )
            }
        }

        // 1. Consultadas (dudas explícitas): entran premarcadas si están verificadas.
        summary.asked.filterNot { it.isGrammar }.forEach { a ->
            register(a.form, a.kind, a.english, a.meaningEs, ConversationWordOrigin.ASKED)
        }

        // 2. Palabras usadas con error o con ayuda.
        summary.used.filterNot { it.isGrammar }.forEach { u ->
            if (!u.correct) {
                register(u.form, u.kind, u.english, u.meaningEs, ConversationWordOrigin.FAILED)
            } else if (u.helped) {
                register(u.form, u.kind, u.english, u.meaningEs, ConversationWordOrigin.HELPED)
            }
        }

        // 3. Palabras clave de las oraciones: las de oraciones difíciles/corregidas entran como ASKED solo
        // si no fueron usadas espontáneamente; si ya estaban clasificadas (FAILED/HELPED) conservan su
        // origen, y las de oraciones «Más natural» no se premarcan como ASKED por su cuenta.
        val spontaneousForms = summary.used
            .filter { !it.isGrammar && it.correct && !it.helped }
            .map { it.form.trim() }
            .toSet()

        summary.sentences.forEach { s ->
            val pair = resolveSentence(s)
            s.words.filter { it.kind != "gramatica" }.forEach { w ->
                val form = w.form.trim()
                val origin = when {
                    form in spontaneousForms -> ConversationWordOrigin.PRACTICED
                    s.reason == ExternalSentenceReason.NATURAL -> ConversationWordOrigin.PRACTICED
                    else -> ConversationWordOrigin.ASKED
                }
                register(
                    form, w.kind, w.english, w.meaningEs, origin,
                    preferredSentence = pair,
                    preserveExistingOrigin = true,
                )
            }
        }

        // 4. Resto de palabras practicadas bien de forma espontánea (bloque desplegable).
        summary.used.filter { !it.isGrammar && it.correct && !it.helped }.forEach { u ->
            register(u.form, u.kind, u.english, u.meaningEs, ConversationWordOrigin.PRACTICED)
        }

        return candidates.values
            .sortedBy { it.origin.ordinal }
            .map { c ->
                val verb = WorkbookCards.isVerb(c.form, c.kind, dictionary)
                // Nunca adjuntar una oración que no mencione realmente la palabra (D-14).
                val sentencePool = buildList {
                    c.preferredSentence?.let { add(it) }
                    resolvedSentences.forEach { if (it != c.preferredSentence) add(it) }
                }
                val (sentence, translation) = sentencePool.firstOrNull { (text, _) ->
                    WorkbookCards.mentions(text, c.form, verb, dictionary, analyzer)
                } ?: ("" to "")
                val at = if (sentence.isEmpty()) null else WorkbookCards.startOf(sentence, c.form, verb, dictionary, analyzer)
                // Con la oración de la que el chat dijo qué significa ahí, ese significado y no el de la lista (D-23).
                val there = c.there.takeIf { c.preferredSentence?.first == sentence }
                val saidEs = there?.second.orEmpty().ifEmpty { c.meaningEs }
                // Lo que dijo el chat elige entre las que se escriben igual (눈 «nieve», no «ojo»; D-22).
                val choice = WorkbookCards.senseOf(dictionary, c.form, c.kind, saidEs, sentence, at, inSentence = true)
                val entry = choice?.entry
                val pos = WorkbookCards.englishPos(entry?.pos) ?: WorkbookCards.englishKind(c.kind)
                val glossEs = choice?.gloss ?: saidEs
                val meaningEn = there?.first.orEmpty().ifEmpty { c.english }.ifEmpty {
                    entry?.let { e -> runCatching { dictionary?.englishGloss(c.form, e.homonym) }.getOrNull() }.orEmpty()
                }
                val verbUsage = if (pos == "verb" || entry?.pos == "동사") {
                    dictionary?.let {
                        runCatching {
                            VerbUsage.analyze(
                                it, c.form, sentence = sentence, meaningEn = meaningEn, meaningEs = glossEs, preferredHomonym = choice?.homonym,
                            )
                        }.getOrNull()
                    }
                } else null
                val cardUsage = dictionary?.let { runCatching { WordPrefix.combinedUsage(it, c.form, verbUsage) }.getOrNull() }
                    ?: verbUsage?.cardText.orEmpty()
                val card = WordCard(
                    word = c.form,
                    surface = if (sentence.isEmpty()) c.form else WorkbookCards.surfaceIn(sentence, c.form, verb, dictionary, analyzer),
                    meaningEn = meaningEn,
                    meaningEs = glossEs,
                    pronunciation = entry?.let { e -> runCatching { dictionary?.detail(e)?.pronunciation }.getOrNull() }.orEmpty(),
                    pos = pos.orEmpty(),
                    usage = cardUsage,
                    level = catalog?.let { runCatching { it.word(c.form) }.getOrNull() }?.let { "${it.level}급" }
                        ?: entry?.level?.let(WorkbookCards::dictionaryLevel).orEmpty(),
                    sentence = sentence,
                    translation = if (sentence.isEmpty()) "" else translation,
                    source = source,
                    tags = MaruCards.tags(listOfNotNull(WorkbookCards.TAG, CONVERSATION_TAG, pos?.let(MaruCards::posTag), verbUsage?.ankiTag, "added::$month")),
                )
                val verified = LexicalIntegrity.isKnownWord(c.form, dictionary, catalog)
                ConversationWordProposal(
                    card = card,
                    origin = c.origin,
                    preselected = c.origin.defaultSelected && verified,
                    verified = verified,
                    meaningByAi = glossEs.isNotEmpty() && (choice?.gloss == null || choice.byAi),
                    hint = WorkbookCards.hintOf(choice, saidEs),
                )
            }
    }
}
