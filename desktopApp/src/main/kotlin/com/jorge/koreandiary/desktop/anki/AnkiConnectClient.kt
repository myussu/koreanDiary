package com.jorge.koreandiary.desktop.anki

import com.jorge.koreandiary.anki.AnkiCardInfo
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiImportWord
import com.jorge.koreandiary.anki.AnkiSendResult
import com.jorge.koreandiary.anki.AnkiSnapshot
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.NoteTypeSpec
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WorkbookCards
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Base64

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
    /** Lee el estado (`Nueva` / `En repaso` / `Madura`) y el vocabulario de `Coreano` (propios + maduras de Evita). */
    suspend fun readOwnVocab(now: Long = System.currentTimeMillis()): Pair<AnkiSnapshot, List<AnkiImportWord>> =
        withContext(Dispatchers.IO) {
            val allDecks = deckNames()
            val ownDecks = allDecks.filter(AnkiDecks::isOwnVocabDeck)
            val evitaDecks = allDecks.filter(AnkiDecks::isEvitaVocabDeck)
            if (ownDecks.isEmpty() && evitaDecks.isEmpty()) return@withContext AnkiSnapshot(now, emptyMap()) to emptyList()

            val cardIds = LinkedHashSet<Long>()
            for (deck in ownDecks) {
                val query = "deck:\"${escapeQuery(deck)}\""
                val ids = invoke("findCards", JSONObject().put("query", query)) as? JSONArray ?: continue
                for (i in 0 until ids.length()) cardIds += ids.getLong(i)
            }
            for (deck in evitaDecks) {
                // En Evita filtramos del lado de Anki para no descargar miles de tarjetas nuevas sin estudiar.
                val query = "deck:\"${escapeQuery(deck)}\" prop:ivl>=${AnkiDecks.MATURE_INTERVAL_DAYS} -is:suspended"
                val ids = invoke("findCards", JSONObject().put("query", query)) as? JSONArray ?: continue
                for (i in 0 until ids.length()) cardIds += ids.getLong(i)
            }
            if (cardIds.isEmpty()) return@withContext AnkiSnapshot(now, emptyMap()) to emptyList()

            // Por cada nota guardamos el submazo y la etapa más avanzada (un mazo propio siempre gana a Evita en empate).
            data class NoteMeta(val deck: String, val stage: AnkiStage, val isOwn: Boolean)
            val noteMeta = LinkedHashMap<Long, NoteMeta>()
            for (chunk in cardIds.toList().chunked(BATCH_SIZE)) {
                val cards = invoke("cardsInfo", JSONObject().put("cards", JSONArray(chunk))) as? JSONArray ?: continue
                for (i in 0 until cards.length()) {
                    val c = cards.optJSONObject(i) ?: continue
                    val deckName = c.optString("deckName")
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
                    val model = n.optString("modelName")
                    if (model.equals(MaruCards.SENTENCE_MODEL, ignoreCase = true) ||
                        model.contains("Sentence", ignoreCase = true)
                    ) continue
                    val fields = n.optJSONObject("fields") ?: continue
                    val rawWord = fieldValue(fields, "Word")
                        ?: fieldValue(fields, "Korean")
                        ?: firstFieldValue(fields)
                    val word = AnkiDecks.cleanWord(rawWord)
                    if (word.isEmpty() || !word.any { it in '가'..'힣' }) continue

                    val meaningEs = AnkiDecks.cleanWord(fieldValue(fields, "MeaningEs"))
                    val meaningEn = AnkiDecks.cleanWord(fieldValue(fields, "Meaning") ?: fieldValue(fields, "English"))
                    val meaning = meaningEs.ifEmpty { meaningEn }.takeIf { it.isNotEmpty() }
                    val pos = AnkiDecks.mapPos(AnkiDecks.cleanWord(fieldValue(fields, "POS")))
                    val level = AnkiDecks.cleanWord(fieldValue(fields, "Level")).ifEmpty { "desconocido" }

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
                        (prevImport.meaning.isNullOrBlank() && !meaning.isNullOrBlank())
                    if (preferNewMeta) {
                        importsByWord[word] = AnkiImportWord(
                            baseForm = word,
                            type = pos,
                            meaning = meaning,
                            level = level,
                            deck = chosen.deck,
                            stage = chosen.stage,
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

    /** Claves ([WorkbookCards.key]) de [words] y [sentences] que ya existen en Anki. */
    suspend fun existingKeys(words: List<WordCard>, sentences: List<SentenceCard>): Set<String> = withContext(Dispatchers.IO) {
        val found = LinkedHashSet<String>()
        for (w in words) {
            val form = w.word.trim()
            if (form.isNotEmpty() && findWordInOwnDecks(form) != null) {
                found += WorkbookCards.key(w)
            }
        }
        if (sentences.isNotEmpty()) {
            val models = stringList(invoke("modelNames"))
            if (MaruCards.SENTENCE_MODEL in models) {
                for (s in sentences) {
                    if (s.sentence.isNotBlank() && findSentenceInAnki(s.sentence)) {
                        found += WorkbookCards.key(s)
                    }
                }
            }
        }
        found
    }

    /** Manda una tarjeta `Maru Korean` al mazo [deck]; crea mazo o tipo de nota si faltan. */
    suspend fun sendWord(
        card: WordCard,
        deck: String,
        wordAudio: String = "",
        sentenceAudio: String = "",
    ): AnkiSendResult = withContext(Dispatchers.IO) {
        val targetDeck = deck.trim().ifEmpty { error("Indica un mazo de destino para Anki.") }
        val word = card.word.trim()
        require(word.isNotEmpty()) { "La palabra está vacía." }

        val decks = deckNames()
        if (targetDeck !in decks) {
            invoke("createDeck", JSONObject().put("deck", targetDeck))
        }
        val models = stringList(invoke("modelNames"))
        val (availableFields, modelWarning) = ensureMaruWordModel(models)

        // Comprobar si ya existe en alguno de tus mazos propios de Coreano o como madura en Evita.
        val existingDeck = findWordInOwnDecks(word)
        if (existingDeck != null) {
            return@withContext AnkiSendResult(
                sent = false,
                alreadyExists = true,
                deck = existingDeck,
                message = "«$word» ya está en Anki ($existingDeck).",
            )
        }

        val fields = JSONObject().apply {
            MaruCards.wordFields(card, wordAudio = wordAudio, sentenceAudio = sentenceAudio).forEach { (k, v) ->
                if (availableFields.isEmpty() || k in availableFields) put(k, v)
            }
        }
        val note = JSONObject()
            .put("deckName", targetDeck)
            .put("modelName", MaruCards.WORD_MODEL)
            .put("fields", fields)
            .put("tags", JSONArray(card.tags))
            .put(
                "options",
                JSONObject()
                    .put("allowDuplicate", false)
                    .put("duplicateScope", "deck")
                    .put("duplicateScopeOptions", JSONObject().put("deckName", targetDeck).put("checkChildren", false)),
            )
        invoke("addNote", JSONObject().put("note", note))
        val msg = listOfNotNull("Agregada a «$targetDeck» en Anki.", modelWarning).joinToString(" ")
        AnkiSendResult(
            sent = true,
            deck = AnkiDecks.shortSubdeck(targetDeck),
            message = msg,
        )
    }

    /** Manda una tarjeta `Maru Korean Sentence` al mazo [deck]; crea mazo o tipo de nota si faltan. */
    suspend fun sendSentence(
        card: SentenceCard,
        deck: String,
        sentenceAudio: String = "",
    ): AnkiSendResult = withContext(Dispatchers.IO) {
        val targetDeck = deck.trim().ifEmpty { error("Indica un mazo de destino para Anki.") }
        val sentence = card.sentence.trim()
        require(sentence.isNotEmpty()) { "La oración está vacía." }

        val decks = deckNames()
        if (targetDeck !in decks) {
            invoke("createDeck", JSONObject().put("deck", targetDeck))
        }
        val models = stringList(invoke("modelNames"))
        val availableFields = ensureMaruSentenceModel(models)

        if (findSentenceInAnki(sentence)) {
            return@withContext AnkiSendResult(
                sent = false,
                alreadyExists = true,
                deck = AnkiDecks.shortSubdeck(targetDeck),
                message = "Esa oración ya está en Anki.",
            )
        }

        val fields = JSONObject().apply {
            MaruCards.sentenceFields(card, audio = sentenceAudio).forEach { (k, v) ->
                if (availableFields.isEmpty() || k in availableFields) put(k, v)
            }
        }
        val note = JSONObject()
            .put("deckName", targetDeck)
            .put("modelName", MaruCards.SENTENCE_MODEL)
            .put("fields", fields)
            .put("tags", JSONArray(card.tags))
            .put(
                "options",
                JSONObject()
                    .put("allowDuplicate", false)
                    .put("duplicateScope", "deck")
                    .put("duplicateScopeOptions", JSONObject().put("deckName", targetDeck).put("checkChildren", false)),
            )
        invoke("addNote", JSONObject().put("note", note))
        AnkiSendResult(
            sent = true,
            deck = AnkiDecks.shortSubdeck(targetDeck),
            message = "Agregada a «$targetDeck» en Anki.",
        )
    }

    private fun findWordInOwnDecks(word: String): String? {
        val esc = escapeQuery(word)
        val q = "deck:\"${AnkiDecks.ROOT}\" (Word:\"$esc\" OR Korean:\"$esc\")"
        val cids = invoke("findCards", JSONObject().put("query", q)) as? JSONArray ?: return null
        if (cids.length() == 0) return null
        val info = invoke("cardsInfo", JSONObject().put("cards", cids)) as? JSONArray ?: return null
        var evitaDeck: String? = null
        for (i in 0 until info.length()) {
            val obj = info.optJSONObject(i) ?: continue
            val deck = obj.optString("deckName").orEmpty()
            val stage = AnkiDecks.stageFor(obj.optInt("type", 0), obj.optInt("interval", 0))
            val suspended = obj.optInt("queue", 0) == -1
            if (AnkiDecks.isOwnVocabDeck(deck)) return AnkiDecks.shortSubdeck(deck)
            if (AnkiDecks.acceptsCard(deck, stage, suspended)) evitaDeck = AnkiDecks.shortSubdeck(deck)
        }
        return evitaDeck
    }

    private fun findSentenceInAnki(sentence: String): Boolean {
        val candidates = WorkbookCards.sentenceDuplicateCandidates(sentence)
            .flatMap { listOf(it, MaruCards.plain(it)) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (candidates.isEmpty()) return false
        val clauses = candidates.joinToString(" OR ") { "Sentence:\"${escapeQuery(it)}\"" }
        val q = "note:\"${escapeQuery(MaruCards.SENTENCE_MODEL)}\" ($clauses)"
        val notes = invoke("findNotes", JSONObject().put("query", q)) as? JSONArray ?: return false
        return notes.length() > 0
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
        val stamp = "maru-model-v${MaruCards.WORD_MODEL_VERSION} "
        if (!css.contains(stamp)) {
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
            if (css.contains("maru-sentence-v") && !css.contains("maru-sentence-v2")) {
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
            if (code !in 200..299) throw IOException("AnkiConnect devolvió HTTP $code.")
            val json = JSONObject(body)
            if (!json.isNull("error")) {
                throw IOException(json.optString("error", "Error en AnkiConnect."))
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

    private fun firstFieldValue(fields: JSONObject): String? {
        var bestOrder = Int.MAX_VALUE
        var best: String? = null
        val keys = fields.keys()
        while (keys.hasNext()) {
            val obj = fields.optJSONObject(keys.next()) ?: continue
            val order = obj.optInt("order", Int.MAX_VALUE)
            if (order < bestOrder) {
                bestOrder = order
                best = obj.optString("value")
            }
        }
        return best
    }

    private fun stringList(value: Any?): List<String> {
        val arr = value as? JSONArray ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotEmpty() } }
    }

    private fun escapeQuery(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")

    companion object {
        const val DEFAULT_URL = "http://127.0.0.1:8765"
        private const val BATCH_SIZE = 500
        private const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024
    }
}
