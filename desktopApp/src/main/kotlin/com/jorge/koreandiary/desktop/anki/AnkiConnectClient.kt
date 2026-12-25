package com.jorge.koreandiary.desktop.anki

import com.jorge.koreandiary.anki.AnkiCardInfo
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiImportWord
import com.jorge.koreandiary.anki.AnkiNote
import com.jorge.koreandiary.anki.AnkiSendResult
import com.jorge.koreandiary.anki.AnkiSnapshot
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.CardMeanings
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.NoteTypeSpec
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WorkbookCards
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Base64

/** Anki contestó que no: [message] es lo que dijo, en inglés (ver `AnkiProblems`). */
class AnkiRefusal(message: String) : IOException(message)

/**
 * Cliente HTTP mínimo para AnkiConnect (`127.0.0.1:8765`, sin dependencias externas).
 * Lee tus mazos propios bajo `Coreano` (todas las etapas, excluyendo `::Sentences`) más únicamente
 * las tarjetas maduras (≥ 21 días, activas) de `Korean Vocabulary by Evita`, sube audio WAV con
 * `storeMediaFile` y permite agregar tarjetas `Maru Korean` y `Maru Korean Sentence`.
 */
class AnkiConnectClient(
    private val endpoint: String = DEFAULT_URL,
    private val connectTimeoutMs: Int = 1_500,
    private val readTimeoutMs: Int = 8_000,
) {
    /** El perfil abierto en Anki; null si este AnkiConnect es anterior a `getActiveProfile`. */
    suspend fun activeProfile(): String? = withContext(Dispatchers.IO) {
        try {
            (invoke("getActiveProfile") as? String)?.takeIf { it.isNotBlank() }
        } catch (e: IOException) {
            if (e.message.orEmpty().contains("unsupported action", ignoreCase = true)) null else throw e
        }
    }

    /** Lee el estado (`Nueva` / `En repaso` / `Madura`) y el vocabulario de `Coreano` (propios + maduras de Evita). */
    suspend fun readOwnVocab(now: Long = System.currentTimeMillis()): Pair<AnkiSnapshot, List<AnkiImportWord>> =
        withContext(Dispatchers.IO) {
            val allDecks = deckNames()
            val ownDecks = allDecks.filter(AnkiDecks::isOwnVocabDeck)
            val evitaDecks = allDecks.filter(AnkiDecks::isEvitaVocabDeck)
            if (ownDecks.isEmpty() && evitaDecks.isEmpty()) return@withContext AnkiSnapshot(now, emptyMap()) to emptyList()

            // Con el mazo de cada tarjeta: el que dice `cardsInfo` puede ser uno filtrado, donde está solo mientras repasas.
            val home = LinkedHashMap<Long, String>()
            for (deck in ownDecks) {
                // Sin sus submazos, que se leen aparte: `deck:"Coreano"` traía también las 9000 tarjetas de Evita.
                val name = escapeQuery(deck)
                val query = "deck:\"$name\" -deck:\"$name::*\""
                val ids = invoke("findCards", JSONObject().put("query", query)) as? JSONArray ?: continue
                for (i in 0 until ids.length()) home.putIfAbsent(ids.getLong(i), deck)
            }
            for (deck in evitaDecks) {
                // En Evita filtramos del lado de Anki para no descargar miles de tarjetas nuevas sin estudiar.
                val query = "deck:\"${escapeQuery(deck)}\" prop:ivl>=${AnkiDecks.MATURE_INTERVAL_DAYS} -is:suspended"
                val ids = invoke("findCards", JSONObject().put("query", query)) as? JSONArray ?: continue
                for (i in 0 until ids.length()) home.putIfAbsent(ids.getLong(i), deck)
            }
            if (home.isEmpty()) return@withContext AnkiSnapshot(now, emptyMap()) to emptyList()

            // Por cada nota guardamos el submazo y la etapa más avanzada (un mazo propio siempre gana a Evita en empate).
            data class NoteMeta(val deck: String, val stage: AnkiStage, val isOwn: Boolean)
            val noteMeta = LinkedHashMap<Long, NoteMeta>()
            for (chunk in home.keys.toList().chunked(BATCH_SIZE)) {
                val cards = invoke("cardsInfo", JSONObject().put("cards", JSONArray(chunk))) as? JSONArray ?: continue
                for (i in 0 until cards.length()) {
                    val c = cards.optJSONObject(i) ?: continue
                    val current = c.optString("deckName")
                    val deckName = if (AnkiDecks.isTrackedVocabDeck(current)) current else home[c.optLong("cardId")] ?: current
                    val stage = AnkiDecks.stageFor(c.optInt("type", 0), c.optInt("interval", 0))
                    val suspended = c.optInt("queue", 0) == -1
                    if (!AnkiDecks.acceptsCard(deckName, stage, suspended)) continue
                    val noteId = c.optLong("note", -1L)
                    if (noteId <= 0L) continue
                    val isOwn = AnkiDecks.isOwnVocabDeck(deckName)
                    val shortDeck = AnkiDecks.shortSubdeck(deckName)
                    val prev = noteMeta[noteId]
                    if (prev == null || stage.rank > prev.stage.rank || (stage.rank == prev.stage.rank && isOwn && !prev.isOwn)) {
                        noteMeta[noteId] = NoteMeta(shortDeck, stage, isOwn)
                    }
                }
            }
            if (noteMeta.isEmpty()) return@withContext AnkiSnapshot(now, emptyMap()) to emptyList()

            val cardsByWord = LinkedHashMap<String, AnkiCardInfo>()
            val ownWordSeen = HashSet<String>()
            val importsByWord = LinkedHashMap<String, AnkiImportWord>()
            for (chunk in noteMeta.keys.toList().chunked(BATCH_SIZE)) {
                val notes = invoke("notesInfo", JSONObject().put("notes", JSONArray(chunk))) as? JSONArray ?: continue
                for (i in 0 until notes.length()) {
                    val n = notes.optJSONObject(i) ?: continue
                    val noteId = n.optLong("noteId", -1L)
                    val meta = noteMeta[noteId] ?: continue
                    val wordField = AnkiDecks.wordField(n.optString("modelName")) ?: continue
                    val fields = n.optJSONObject("fields") ?: continue
                    val word = AnkiDecks.cleanWord(fieldValue(fields, wordField))
                    if (word.isEmpty() || !word.any { it in '가'..'힣' }) continue

                    val meaning = AnkiDecks.cleanWord(fieldValue(fields, "MeaningEs")).ifEmpty { null }
                    val meaningEn = AnkiDecks.cleanWord(fieldValue(fields, "Meaning") ?: fieldValue(fields, "English")).ifEmpty { null }
                    val pos = AnkiDecks.mapPos(AnkiDecks.cleanWord(fieldValue(fields, "POS")))
                    val level = AnkiDecks.mapLevel(fieldValue(fields, "Level"))

                    val prev = cardsByWord[word]
                    val prevOwn = word in ownWordSeen
                    if (prev == null || meta.stage.rank > prev.stage.rank || (meta.stage.rank == prev.stage.rank && meta.isOwn && !prevOwn)) {
                        cardsByWord[word] = AnkiCardInfo(word, meta.deck, meta.stage)
                        if (meta.isOwn) ownWordSeen += word
                    }
                    val chosen = cardsByWord.getValue(word)
                    val prevImport = importsByWord[word]
                    val preferNewMeta = prevImport == null ||
                        (meta.isOwn && AnkiDecks.isEvitaShortDeck(prevImport.deck)) ||
                        (prevImport.meaning == null && (meaning != null || prevImport.meaningEn == null))
                    if (preferNewMeta) {
                        importsByWord[word] = AnkiImportWord(
                            baseForm = word,
                            type = pos,
                            meaning = meaning,
                            level = level,
                            deck = chosen.deck,
                            stage = chosen.stage,
                            meaningEn = meaningEn,
                        )
                    } else {
                        importsByWord[word] = prevImport.copy(deck = chosen.deck, stage = chosen.stage)
                    }
                }
            }
            AnkiSnapshot(now, cardsByWord) to importsByWord.values.toList()
        }

    /** Sube un audio WAV a `collection.media` en Anki y devuelve la etiqueta `[sound:…]`. */
    suspend fun storeMediaFile(filename: String, bytes: ByteArray): String = withContext(Dispatchers.IO) {
        val stored = invoke(
            "storeMediaFile",
            JSONObject()
                .put("filename", filename)
                .put("data", Base64.getEncoder().encodeToString(bytes)),
        ) as? String
        val finalName = stored?.takeIf { it.isNotBlank() } ?: filename
        "[sound:$finalName]"
    }

    /**
     * Claves ([WorkbookCards.key]) de [words] y [sentences] que ya existen en Anki (por lote y comparación exacta). Las
     * palabras, en tus mazos de `Coreano` o en [wordDeck], a donde irían.
     */
    suspend fun existingKeys(
        words: List<WordCard>,
        sentences: List<SentenceCard>,
        wordDeck: String = "",
    ): Set<String> = withContext(Dispatchers.IO) {
        val found = LinkedHashSet<String>()
        val wordForms = words.map { it.word.trim() }.filter { it.isNotEmpty() }.distinct()
        if (wordForms.isNotEmpty()) {
            val existingWords = findWordsInOwnDecks(wordForms, wordDeck)
            for (w in words) {
                if (w.word.trim() in existingWords) found += WorkbookCards.key(w)
            }
        }
        val nonBlankSentences = sentences.filter { it.sentence.isNotBlank() }
        if (nonBlankSentences.isNotEmpty()) {
            val models = stringList(invoke("modelNames"))
            if (MaruCards.SENTENCE_MODEL in models) {
                val existingNorms = findExistingSentenceNorms(nonBlankSentences.map { it.sentence })
                for (s in nonBlankSentences) {
                    if (WorkbookCards.normalized(s.sentence) in existingNorms) {
                        found += WorkbookCards.key(s)
                    }
                }
            }
        }
        found
    }

    /** Las tarjetas `Maru Korean` de [forms] en tus mazos de Coreano, con lo que dice cada una. */
    suspend fun wordNotes(forms: Collection<String>): List<AnkiNote> = withContext(Dispatchers.IO) {
        wordFieldsOf(forms).map { (id, fields) -> AnkiNote(id, AnkiDecks.cleanWord(fields["Word"]), CardMeanings.meaningsOf(fields)) }
    }

    /**
     * Suma el significado de [card] a la nota [noteId] (D-24), sobre lo que la nota dice en este momento. False si ya lo
     * decía. Falla si la nota ya no está o es de otra palabra (otro perfil).
     */
    suspend fun addMeaning(card: WordCard, noteId: Long, sentenceAudio: String = ""): Boolean = withContext(Dispatchers.IO) {
        val fields = wordFieldsOf(listOf(card.word))[noteId]?.takeIf { "Examples" in it } ?: throw IOException(CardMeanings.goneMessage(card))
        val examples = CardMeanings.withMeaning(fields, card, sentenceAudio) ?: return@withContext false
        updateFields(noteId, mapOf("Examples" to examples))
        true
    }

    /** Las otras tarjetas de [word] pasan a mostrar su oración por delante; las que no tienen oración quedan igual. */
    suspend fun tellApart(word: String) = withContext(Dispatchers.IO) {
        for ((id, fields) in wordFieldsOf(listOf(word))) CardMeanings.withFront(fields)?.let { updateFields(id, mapOf("WordAudio" to it)) }
    }

    private fun updateFields(noteId: Long, changes: Map<String, String>) {
        invoke("updateNoteFields", JSONObject().put("note", JSONObject().put("id", noteId).put("fields", JSONObject(changes))))
    }

    /** Las notas `Maru Korean` de [forms] bajo `Coreano`, con sus campos, por el id de la nota. */
    private fun wordFieldsOf(forms: Collection<String>): Map<Long, Map<String, String>> {
        val targets = forms.map(String::trim).filter { it.isNotEmpty() }.toSet()
        val ids = LinkedHashSet<Long>()
        for (chunk in targets.toList().chunked(25)) {
            val q = "note:\"${MaruCards.WORD_MODEL}\" deck:\"${AnkiDecks.ROOT}\" -deck:\"*::Sentences\" ${fieldIs("Word", chunk)}"
            val found = invoke("findNotes", JSONObject().put("query", q)) as? JSONArray ?: continue
            for (i in 0 until found.length()) ids += found.getLong(i)
        }
        val out = LinkedHashMap<Long, Map<String, String>>()
        for (chunk in ids.toList().chunked(BATCH_SIZE)) {
            val notes = invoke("notesInfo", JSONObject().put("notes", JSONArray(chunk))) as? JSONArray ?: continue
            for (i in 0 until notes.length()) {
                val n = notes.optJSONObject(i) ?: continue
                val fields = n.optJSONObject("fields") ?: continue
                val values = fields.keySet().associateWith { fields.optJSONObject(it)?.optString("value").orEmpty() }
                if (AnkiDecks.cleanWord(values["Word"]) in targets) out[n.optLong("noteId")] = values
            }
        }
        return out
    }

    /**
     * A dónde van las tarjetas de un envío: el mazo, ya creado, y los campos que tiene el tipo de nota (vacío si no se saben).
     * Se prepara una vez por envío y solo si queda algo que agregar: preguntarlo por cada tarjeta era lo más lento, y dejaba
     * un mazo vacío cuando todas ya estaban (D-28). [warning]: lo que no se pudo dejar al día.
     */
    class Target(val deck: String, val fields: Set<String>, val warning: String? = null)

    /** Deja listos el tipo de nota `Maru Korean` y el mazo [deck]; los crea si faltan. */
    suspend fun prepareWords(deck: String): Target = withContext(Dispatchers.IO) {
        val (fields, warning) = ensureMaruWordModel(stringList(invoke("modelNames")))
        Target(readyDeck(deck), fields, warning)
    }

    /** Deja listos el tipo de nota `Maru Korean Sentence` y el mazo [deck]; los crea si faltan. */
    suspend fun prepareSentences(deck: String): Target = withContext(Dispatchers.IO) {
        val fields = ensureMaruSentenceModel(stringList(invoke("modelNames")))
        Target(readyDeck(deck), fields)
    }

    /** El mazo [deck] como está escrito en Anki; lo crea si no existe. */
    private fun readyDeck(deck: String): String {
        val decks = deckNames()
        val target = AnkiDecks.deckIn(decks, deck).ifEmpty { error("Indica un mazo de destino para Anki.") }
        if (target !in decks) invoke("createDeck", JSONObject().put("deck", target))
        return target
    }

    /** Agrega [card] sin mirar si ya estaba: eso se comprueba antes, para todas juntas. Falla si Anki no la acepta. */
    suspend fun addWord(
        card: WordCard,
        target: Target,
        wordAudio: String = "",
        sentenceAudio: String = "",
        apart: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        val fields = MaruCards.wordFields(card, wordAudio = wordAudio, sentenceAudio = sentenceAudio)
        addNote(MaruCards.WORD_MODEL, target, if (apart) CardMeanings.apart(fields) else fields, card.tags, repeated = apart)
    }

    /** Como [addWord], con una oración. */
    suspend fun addSentence(card: SentenceCard, target: Target, sentenceAudio: String = "") = withContext(Dispatchers.IO) {
        addNote(MaruCards.SENTENCE_MODEL, target, MaruCards.sentenceFields(card, audio = sentenceAudio), card.tags)
    }

    private fun addNote(model: String, target: Target, fields: Map<String, String>, tags: List<String>, repeated: Boolean = false) {
        val note = JSONObject()
            .put("deckName", target.deck)
            .put("modelName", model)
            .put("fields", JSONObject(fields.filterKeys { target.fields.isEmpty() || it in target.fields }))
            .put("tags", JSONArray(tags))
            .put(
                "options",
                JSONObject()
                    .put("allowDuplicate", repeated)
                    .put("duplicateScope", "deck")
                    .put("duplicateScopeOptions", JSONObject().put("deckName", target.deck).put("checkChildren", false)),
            )
        invoke("addNote", JSONObject().put("note", note))
    }

    /**
     * Manda una tarjeta `Maru Korean` al mazo [deck]; crea mazo o tipo de nota si faltan. [apart]: aunque ya haya una de esa
     * palabra, porque es otra que solo se escribe igual; lleva su oración por delante (D-24).
     */
    suspend fun sendWord(
        card: WordCard,
        deck: String,
        wordAudio: String = "",
        sentenceAudio: String = "",
        apart: Boolean = false,
    ): AnkiSendResult = withContext(Dispatchers.IO) {
        val word = card.word.trim()
        require(word.isNotEmpty()) { "La palabra está vacía." }

        // Comprobar si ya existe en alguno de tus mazos propios de Coreano, en el de destino o como madura en Evita.
        val existingDeck = if (apart) null else findWordsInOwnDecks(listOf(word), deck)[word]
        if (existingDeck != null) {
            return@withContext AnkiSendResult(
                sent = false,
                alreadyExists = true,
                deck = existingDeck,
                message = "«$word» ya está en Anki ($existingDeck).",
            )
        }

        val target = prepareWords(deck)
        addWord(card, target, wordAudio, sentenceAudio, apart)
        AnkiSendResult(
            sent = true,
            deck = AnkiDecks.shortSubdeck(target.deck),
            message = listOfNotNull("Agregada a «${target.deck}» en Anki.", target.warning).joinToString(" "),
        )
    }

    /** Manda una tarjeta `Maru Korean Sentence` al mazo [deck]; crea mazo o tipo de nota si faltan. */
    suspend fun sendSentence(
        card: SentenceCard,
        deck: String,
        sentenceAudio: String = "",
    ): AnkiSendResult = withContext(Dispatchers.IO) {
        val sentence = card.sentence.trim()
        require(sentence.isNotEmpty()) { "La oración está vacía." }

        if (findSentenceInAnki(sentence)) {
            return@withContext AnkiSendResult(
                sent = false,
                alreadyExists = true,
                deck = AnkiDecks.shortSubdeck(deck),
                message = "Esa oración ya está en Anki.",
            )
        }

        val target = prepareSentences(deck)
        addSentence(card, target, sentenceAudio)
        AnkiSendResult(
            sent = true,
            deck = AnkiDecks.shortSubdeck(target.deck),
            message = "Agregada a «${target.deck}» en Anki.",
        )
    }

    /**
     * El campo [field] es una de [words], aunque en la nota lleve negrita o un espacio de más. Con `Word:"…"` esas no
     * aparecían, y la palabra se agregaba otra vez (D-28).
     */
    private fun fieldIs(field: String, words: List<String>): String {
        val any = words.joinToString("|") { escapeQuotes(MaruCards.esc(it).replace(REGEX_SIGNS, "\\\\$0")) }
        return "$field:\"re:^$AROUND(?:$any)$AROUND$\""
    }

    /**
     * Busca por lote qué palabras de [forms] ya existen en mazos propios de `Coreano` (o maduras en Evita), o en
     * [targetDeck], a donde irían, aunque no esté en `Coreano`. Confirma el campo `Word`/`Korean` en `notesInfo`.
     */
    private fun findWordsInOwnDecks(forms: Collection<String>, targetDeck: String): Map<String, String> {
        val targets = forms.map(String::trim).filter { it.isNotEmpty() }.toSet()
        if (targets.isEmpty()) return emptyMap()
        val target = AnkiDecks.cleanDeck(targetDeck)
        val where = "deck:\"${AnkiDecks.ROOT}\" -deck:\"*::Sentences\"".let {
            val name = escapeQuery(target)
            if (target.isEmpty() || AnkiDecks.isOwnVocabDeck(target)) it else "(($it) OR (deck:\"$name\" -deck:\"$name::*\"))"
        }
        data class DeckHit(val deck: String, val isOwn: Boolean)
        val noteDecks = LinkedHashMap<Long, DeckHit>()
        for (chunk in targets.toList().chunked(25)) {
            val q = "$where (${fieldIs("Word", chunk)} OR ${fieldIs("Korean", chunk)})"
            val cids = invoke("findCards", JSONObject().put("query", q)) as? JSONArray ?: continue
            if (cids.length() == 0) continue
            val cidList = (0 until cids.length()).map { cids.getLong(it) }.distinct()
            for (cidChunk in cidList.chunked(BATCH_SIZE)) {
                val info = invoke("cardsInfo", JSONObject().put("cards", JSONArray(cidChunk))) as? JSONArray ?: continue
                val cards = (0 until info.length()).mapNotNull { info.optJSONObject(it) }
                fun isTarget(deck: String) = deck.equals(target, ignoreCase = true) && !AnkiDecks.isEvitaVocabDeck(deck)
                // Las que están en un mazo filtrado son tuyas, pero su nombre no lo dice: falta saber cuáles son de Evita.
                val away = cards.filter { it.optString("deckName").let { d -> d != AnkiDecks.ROOT && !d.startsWith("${AnkiDecks.ROOT}::") && !isTarget(d) } }
                val awayFromEvita = if (away.isEmpty()) emptySet() else evitaCards(away.map { it.optLong("cardId") })
                for (obj in cards) {
                    val deck = obj.optString("deckName").orEmpty()
                    val stage = AnkiDecks.stageFor(obj.optInt("type", 0), obj.optInt("interval", 0))
                    val suspended = obj.optInt("queue", 0) == -1
                    val isEvita = AnkiDecks.isEvitaVocabDeck(deck) || obj.optLong("cardId") in awayFromEvita
                    val isOwn = !isEvita && (AnkiDecks.isOwnVocabDeck(deck) || isTarget(deck) || obj in away)
                    // De Evita solo cuentan las que ya sabes (D-02).
                    if (!isOwn && !(isEvita && stage == AnkiStage.MATURE && !suspended)) continue
                    val noteId = obj.optLong("note", -1L)
                    if (noteId <= 0L) continue
                    val shortDeck = AnkiDecks.shortSubdeck(deck)
                    val prev = noteDecks[noteId]
                    if (prev == null || (isOwn && !prev.isOwn)) {
                        noteDecks[noteId] = DeckHit(shortDeck, isOwn)
                    }
                }
            }
        }
        if (noteDecks.isEmpty()) return emptyMap()
        val found = LinkedHashMap<String, DeckHit>()
        for (chunk in noteDecks.keys.toList().chunked(BATCH_SIZE)) {
            val notes = invoke("notesInfo", JSONObject().put("notes", JSONArray(chunk))) as? JSONArray ?: continue
            for (i in 0 until notes.length()) {
                val n = notes.optJSONObject(i) ?: continue
                val noteId = n.optLong("noteId", -1L)
                val hit = noteDecks[noteId] ?: continue
                val fields = n.optJSONObject("fields") ?: continue
                val raw = fieldValue(fields, "Word") ?: fieldValue(fields, "Korean") ?: continue
                val word = AnkiDecks.cleanWord(raw)
                if (word !in targets) continue
                val prev = found[word]
                if (prev == null || (hit.isOwn && !prev.isOwn)) {
                    found[word] = hit
                }
            }
        }
        return found.mapValues { it.value.deck }
    }

    /** Cuáles de [cardIds] son de un mazo de Evita, aunque ahora estén en uno filtrado. */
    private fun evitaCards(cardIds: List<Long>): Set<Long> {
        val q = "cid:${cardIds.joinToString(",")} deck:\"${AnkiDecks.ROOT}::*${AnkiDecks.EVITA_SHORT}*\""
        val ids = invoke("findCards", JSONObject().put("query", q)) as? JSONArray ?: return emptySet()
        return (0 until ids.length()).map { ids.getLong(it) }.toSet()
    }

    private fun findSentenceInAnki(sentence: String): Boolean {
        val norm = WorkbookCards.normalized(sentence)
        return norm.isNotEmpty() && norm in findExistingSentenceNorms(listOf(sentence))
    }

    /**
     * Comprueba qué oraciones de [sentences] existen ya en `Maru Korean Sentence` verificando el texto
     * normalizado exacto en `notesInfo` (las consultas `Sentence:"..."` de Anki buscan subcadenas).
     */
    private fun findExistingSentenceNorms(sentences: Collection<String>): Set<String> {
        val targetNorms = sentences.map(WorkbookCards::normalized).filter { it.isNotEmpty() }.toSet()
        if (targetNorms.isEmpty()) return emptySet()
        val noteIds = LinkedHashSet<Long>()
        for (chunk in sentences.map(String::trim).filter { it.isNotEmpty() }.distinct().chunked(15)) {
            val candidates = chunk.flatMap { s ->
                WorkbookCards.sentenceDuplicateCandidates(s).flatMap { listOf(it, MaruCards.plain(it)) }
            }.filter { it.isNotEmpty() }.distinct()
            if (candidates.isEmpty()) continue
            val clauses = candidates.joinToString(" OR ") { "Sentence:\"${escapeQuery(it)}\"" }
            val q = "note:\"${escapeQuery(MaruCards.SENTENCE_MODEL)}\" ($clauses)"
            val notes = invoke("findNotes", JSONObject().put("query", q)) as? JSONArray ?: continue
            for (i in 0 until notes.length()) noteIds += notes.getLong(i)
        }
        if (noteIds.isEmpty()) return emptySet()
        val found = LinkedHashSet<String>()
        for (chunk in noteIds.toList().chunked(BATCH_SIZE)) {
            val info = invoke("notesInfo", JSONObject().put("notes", JSONArray(chunk))) as? JSONArray ?: continue
            for (i in 0 until info.length()) {
                val n = info.optJSONObject(i) ?: continue
                val fields = n.optJSONObject("fields") ?: continue
                val raw = fieldValue(fields, "Sentence") ?: continue
                val norm = WorkbookCards.normalized(MaruCards.plain(raw))
                if (norm in targetNorms) found += norm
            }
        }
        return found
    }

    /**
     * Garantiza que `Maru Korean` existe y está en la versión actual ([MaruCards.WORD_MODEL_VERSION]):
     * si falta, lo crea; si es una versión anterior de Maru (v1/v2), agrega los campos nuevos de
     * [MaruCards.WORD_ADDED_FIELDS] (`MeaningEs`, `Usage`) y actualiza plantillas y CSS sin tocar notas.
     */
    private fun ensureMaruWordModel(existingModels: List<String>): Pair<Set<String>, String?> {
        val spec = MaruCards.WORD_NOTE_TYPE
        if (spec.name !in existingModels) {
            createModel(spec)
            return spec.fields.toSet() to null
        }
        val have = stringList(invoke("modelFieldNames", JSONObject().put("modelName", spec.name))).toMutableList()
        if (have.isEmpty()) return emptySet<String>() to null
        val missing = spec.fields.filter { it !in have }
        val (addable, unexpected) = missing.partition { it in MaruCards.WORD_ADDED_FIELDS }
        if (unexpected.isNotEmpty()) {
            // Tipo de nota personalizado con otros campos: no se sobrescribe.
            return have.toSet() to null
        }
        for (field in addable) {
            try {
                invoke(
                    "modelFieldAdd",
                    JSONObject()
                        .put("modelName", spec.name)
                        .put("fieldName", field)
                        .put("index", have.size),
                )
                have += field
            } catch (e: Exception) {
                val raw = e.message.orEmpty()
                val hint = if (raw.contains("close the affected editor", ignoreCase = true)) {
                    "No se pudo agregar el campo «$field» a «${spec.name}» porque el editor o explorador de Anki está abierto; ciérralo y vuelve a enviar una tarjeta."
                } else {
                    "No se pudo agregar el campo «$field» a «${spec.name}» (${raw.ifBlank { "error de AnkiConnect" }})."
                }
                return have.toSet() to hint
            }
        }
        val styling = invoke("modelStyling", JSONObject().put("modelName", spec.name)) as? JSONObject
        val css = styling?.optString("css").orEmpty()
        if ((MaruCards.layoutVersion(css, "maru-model-v") ?: 0) < MaruCards.WORD_MODEL_VERSION) {
            updateModelPresentation(spec)
        }
        return have.toSet() to null
    }

    /** Garantiza que `Maru Korean Sentence` (v2) existe; lo crea si falta y actualiza si es v1 de Maru. */
    private fun ensureMaruSentenceModel(existingModels: List<String>): Set<String> {
        val spec = MaruCards.SENTENCE_NOTE_TYPE
        if (spec.name !in existingModels) {
            createModel(spec)
            return spec.fields.toSet()
        }
        val have = stringList(invoke("modelFieldNames", JSONObject().put("modelName", spec.name)))
        if (have.isEmpty()) return emptySet()
        if (spec.fields.all { it in have }) {
            val styling = invoke("modelStyling", JSONObject().put("modelName", spec.name)) as? JSONObject
            val css = styling?.optString("css").orEmpty()
            val version = MaruCards.layoutVersion(css, "maru-sentence-v")
            if (version != null && version < MaruCards.SENTENCE_MODEL_VERSION) {
                updateModelPresentation(spec)
            }
        }
        return have.toSet()
    }

    private fun updateModelPresentation(spec: NoteTypeSpec) {
        val byName = JSONObject().apply {
            spec.templates.forEach { t ->
                put(t.name, JSONObject().put("Front", t.front).put("Back", t.back))
            }
        }
        invoke("updateModelTemplates", JSONObject().put("model", JSONObject().put("name", spec.name).put("templates", byName)))
        invoke("updateModelStyling", JSONObject().put("model", JSONObject().put("name", spec.name).put("css", spec.css)))
    }

    private fun createModel(spec: NoteTypeSpec) {
        val templates = JSONArray().apply {
            spec.templates.forEach { t ->
                put(JSONObject().put("Name", t.name).put("Front", t.front).put("Back", t.back))
            }
        }
        invoke(
            "createModel",
            JSONObject()
                .put("modelName", spec.name)
                .put("inOrderFields", JSONArray(spec.fields))
                .put("css", spec.css)
                .put("isCloze", false)
                .put("cardTemplates", templates),
        )
    }

    fun deckNames(): List<String> = stringList(invoke("deckNames"))

    private fun invoke(action: String, params: JSONObject? = null): Any? {
        val payload = JSONObject().put("action", action).put("version", 6)
        if (params != null) payload.put("params", params)
        val conn = URI(endpoint).toURL().openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use(::readBounded).orEmpty()
            if (code !in 200..299) throw IOException("AnkiConnect no aceptó el pedido (HTTP $code): revisa su configuración en Anki, en Herramientas › Complementos.")
            val json = try {
                JSONObject(body)
            } catch (_: JSONException) {
                throw IOException("En el puerto de AnkiConnect contesta otro programa: revisa el complemento en Anki, en Herramientas › Complementos.")
            }
            if (!json.isNull("error")) {
                throw AnkiRefusal(json.optString("error", "Error en AnkiConnect."))
            }
            return if (json.isNull("result")) null else json.get("result")
        } finally {
            conn.disconnect()
        }
    }

    private fun readBounded(stream: java.io.InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            if (out.size() + n > MAX_RESPONSE_BYTES) throw IOException("La respuesta de AnkiConnect supera el límite.")
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun fieldValue(fields: JSONObject, name: String): String? =
        fields.optJSONObject(name)?.optString("value")?.takeIf { it.isNotBlank() }

    private fun stringList(value: Any?): List<String> {
        val arr = value as? JSONArray ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotEmpty() } }
    }

    private fun escapeQuery(s: String): String = escapeQuotes(s.replace("\\", "\\\\"))

    private fun escapeQuotes(s: String): String = s.replace("\"", "\\\"")

    companion object {
        const val DEFAULT_URL = "http://127.0.0.1:8765"
        /** Lo que puede haber alrededor de una palabra en su campo sin que se vea: etiquetas y espacios. */
        private const val AROUND = "(?:\\s|&nbsp;|<[^>]*>)*"
        private val REGEX_SIGNS = Regex("[\\\\.+*?()|\\[\\]{}^$]")
        private const val BATCH_SIZE = 500
        private const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024
    }
}
