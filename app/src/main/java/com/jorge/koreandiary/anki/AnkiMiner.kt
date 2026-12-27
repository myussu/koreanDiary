package com.jorge.koreandiary.anki

import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.listen.ListenApi
import com.jorge.koreandiary.listen.PcmAudio
import com.jorge.koreandiary.listen.SystemVoice
import com.jorge.koreandiary.settings.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** No se pudo, y [message] ya dice por qué en español; cualquier otro error es de AnkiDroid, en inglés. */
class AnkiStop(message: String) : IllegalStateException(message)

private fun stop(why: String): Nothing = throw AnkiStop(why)

/**
 * Manda a AnkiDroid las tarjetas del workbook ([WorkbookCards]) con audio: lo que ya está en Anki no se repite,
 * el audio sale de un pedido a la voz de Gemini por página (cortado por las pausas, [CardAudio]) o, si no hay,
 * de la voz del celular, y las notas entran con los tipos de nota de Maru ([MaruCards]).
 */
class AnkiMiner(private val c: AppContainer) {
    val droid = AnkiDroid(c.app)

    sealed interface Outcome {
        /** AnkiDroid no tiene estos tipos de nota de Maru: se pregunta antes de crearlos. */
        data class MissingTypes(val names: List<String>) : Outcome

        data class Sent(val words: Int, val sentences: Int, val already: Int, val keys: Set<String>, val audioNote: String?) : Outcome {
            val message: String
                get() {
                    val added = listOfNotNull(
                        count(words, "palabra", "palabras"),
                        count(sentences, "oración", "oraciones"),
                    ).joinToString(" y ")
                    val before = when (already) {
                        0 -> ""
                        1 -> " 1 ya estaba en Anki."
                        else -> " $already ya estaban en Anki."
                    }
                    val head = if (added.isEmpty()) "No había nada nuevo para Anki." else "Listo: $added en AnkiDroid."
                    return head + before + (audioNote?.let { " $it" } ?: "")
                }

            private fun count(n: Int, one: String, many: String) = when (n) {
                0 -> null
                1 -> "1 $one"
                else -> "$n $many"
            }
        }
    }

    /** Las claves ([WorkbookCards.key]) de lo que ya tiene Anki, si AnkiDroid está y dio permiso. */
    suspend fun alreadyInAnki(words: List<WordCard>, sentences: List<SentenceCard>): Set<String> = withContext(Dispatchers.IO) {
        if (!droid.installed() || !droid.permitted()) return@withContext emptySet()
        runCatching {
            existing(droid.noteType(MaruCards.WORD_MODEL), words, droid.noteType(MaruCards.SENTENCE_MODEL), sentences)
        }.getOrDefault(emptySet())
    }

    private fun existing(
        wordType: AnkiDroid.NoteType?,
        words: List<WordCard>,
        sentenceType: AnkiDroid.NoteType?,
        sentences: List<SentenceCard>,
    ): Set<String> {
        val out = mutableSetOf<String>()
        if (wordType != null && words.isNotEmpty()) {
            // El primer campo tal como queda en la nota: así lo compara Anki.
            val byField = words.groupBy { MaruCards.wordFields(it)["Word"].orEmpty() }
            droid.existing(wordType, byField.keys).forEach { f -> byField[f]?.forEach { out += WorkbookCards.key(it) } }
        }
        if (sentenceType != null && sentences.isNotEmpty()) {
            val byCandidate = LinkedHashMap<String, MutableList<SentenceCard>>()
            for (s in sentences) {
                for (candidate in WorkbookCards.sentenceDuplicateCandidates(s.sentence)) {
                    byCandidate.getOrPut(candidate) { mutableListOf() }.add(s)
                }
            }
            droid.existing(sentenceType, byCandidate.keys).forEach { f ->
                byCandidate[f]?.forEach { out += WorkbookCards.key(it) }
            }
        }
        return out
    }

    /**
     * Manda [words] y [sentences] a los mazos [wordDeck] y [sentenceDeck]. Si falta un tipo de nota de Maru y no
     * se pidió [createMissing], no manda nada y devuelve cuáles faltan. [progress] dice en qué va.
     */
    suspend fun send(
        words: List<WordCard>,
        sentences: List<SentenceCard>,
        wordDeck: String,
        sentenceDeck: String,
        createMissing: Boolean,
        progress: (String) -> Unit,
    ): Outcome = withContext(Dispatchers.IO) {
        if (!droid.installed()) stop("AnkiDroid no está instalado.")
        if (!droid.permitted()) stop("Falta el permiso para usar AnkiDroid.")
        progress("Buscando los tipos de nota de Maru…")
        var wordType = if (words.isEmpty()) null else droid.noteType(MaruCards.WORD_MODEL)
        var sentenceType = if (sentences.isEmpty()) null else droid.noteType(MaruCards.SENTENCE_MODEL)
        val missing = buildList {
            if (words.isNotEmpty() && wordType == null) add(MaruCards.WORD_NOTE_TYPE)
            if (sentences.isNotEmpty() && sentenceType == null) add(MaruCards.SENTENCE_NOTE_TYPE)
        }
        if (missing.isNotEmpty()) {
            if (!createMissing) return@withContext Outcome.MissingTypes(missing.map { it.name })
            for (spec in missing) {
                val created = droid.createNoteType(spec) ?: stop("AnkiDroid no pudo crear «${spec.name}».")
                if (spec == MaruCards.WORD_NOTE_TYPE) wordType = created else sentenceType = created
            }
        }

        // Lo que ya está (de Maru, de otra página o de un envío cortado a medias) no se repite.
        val already = existing(wordType, words, sentenceType, sentences)
        val newWords = words.filter { WorkbookCards.key(it) !in already }
        val newSentences = sentences.filter { WorkbookCards.key(it) !in already }
        val alreadyKeys = (words.map { WorkbookCards.key(it) } + sentences.map { WorkbookCards.key(it) }).filter { it in already }.toSet()
        if (newWords.isEmpty() && newSentences.isEmpty()) return@withContext Outcome.Sent(0, 0, alreadyKeys.size, alreadyKeys, null)

        val wordDeckId = if (newWords.isEmpty()) null else droid.deckId(wordDeck) ?: stop("AnkiDroid no pudo abrir el mazo «$wordDeck».")
        val sentenceDeckId = if (newSentences.isEmpty()) null else droid.deckId(sentenceDeck) ?: stop("AnkiDroid no pudo abrir el mazo «$sentenceDeck».")

        val audio = sounds(CardAudio.texts(newWords, newSentences), progress)
        progress("Pasando el audio a AnkiDroid…")
        val sound = stored(audio)
        // Las que traen el audio del libro no pasan por ninguna voz.
        val clips = newSentences.mapNotNull { it.clip }.distinct()
        val clipSound = clips.mapNotNull { f -> runCatching { droid.addSound(f) }.getOrNull()?.let { f to it } }.toMap()
        val lostAudio = audio.files.size - sound.size + clips.size - clipSound.size

        progress("Agregando las tarjetas…")
        var addedWords = 0
        val wt = wordType
        if (wt != null && wordDeckId != null) {
            addedWords = droid.addNotes(wt, wordDeckId, newWords.map { w ->
                val fields = MaruCards.wordFields(w, sound[w.word.trim()].orEmpty(), sound[w.sentence.trim()].orEmpty())
                MaruCards.inOrder(wt.fields, fields) to w.tags
            })
        }
        var addedSentences = 0
        val st = sentenceType
        if (st != null && sentenceDeckId != null) {
            addedSentences = droid.addNotes(st, sentenceDeckId, newSentences.map { s ->
                MaruCards.inOrder(st.fields, MaruCards.sentenceFields(s, (s.clip?.let(clipSound::get) ?: sound[s.sentence.trim()]).orEmpty())) to s.tags
            })
        }
        val sentKeys = buildSet {
            addAll(alreadyKeys)
            if (addedWords == newWords.size) newWords.forEach { add(WorkbookCards.key(it)) }
            if (addedSentences == newSentences.size) newSentences.forEach { add(WorkbookCards.key(it)) }
        }
        val missingUsageField = wt != null && "Usage" !in wt.fields && newWords.any { it.usage.isNotBlank() }
        val note = listOfNotNull(
            audio.note,
            lostNote(lostAudio),
            if (missingUsageField) "AnkiDroid aún tiene el formato anterior de «Maru Korean»: sincroniza Anki en tu PC para activar el campo Usage." else null,
        ).joinToString(" ").ifEmpty { null }
        Outcome.Sent(addedWords, addedSentences, alreadyKeys.size, sentKeys, note)
    }

    /** Las tarjetas «Maru Korean» que AnkiDroid tiene de [forms], con lo que dice cada una. */
    suspend fun wordNotes(forms: Collection<String>): List<AnkiNote> = withContext(Dispatchers.IO) {
        if (!droid.installed() || !droid.permitted()) return@withContext emptyList()
        runCatching {
            droid.noteType(MaruCards.WORD_MODEL)?.let { notesOf(it, forms) }.orEmpty().map { it.toAnkiNote() }
        }.getOrDefault(emptyList())
    }

    private fun notesOf(type: AnkiDroid.NoteType, forms: Collection<String>) = droid.notes(type, forms.map { MaruCards.esc(it.trim()) })

    private fun AnkiDroid.Note.toAnkiNote() = AnkiNote(id, MaruCards.plain(fields["Word"].orEmpty()).trim(), CardMeanings.meaningsOf(fields))

    /** Suma el significado de [card] a la tarjeta [noteId] (D-24). Falla si AnkiDroid ya no la tiene. */
    suspend fun addMeaning(card: WordCard, noteId: Long, progress: (String) -> Unit): AnkiSendResult = withContext(Dispatchers.IO) {
        progress("Buscando tu tarjeta en AnkiDroid…")
        val type = wordType()
        fun now() = notesOf(type, listOf(card.word)).firstOrNull { it.id == noteId } ?: stop(CardMeanings.goneMessage(card))
        // Antes de grabar el sonido, para no gastar cuota si la tarjeta ya no está o ya lo dice.
        if (now().toAnkiNote().says(card)) return@withContext CardMeanings.meaningResult(card, added = false, note = null)
        val audio = sounds(listOf(card.sentence.trim()).filter { it.isNotEmpty() }, progress)
        val sound = stored(audio)
        progress("Agregando el significado…")
        // Grabar tarda: se escribe sobre lo que la nota dice ahora.
        val note = now()
        val examples = CardMeanings.withMeaning(note.fields, card, sound[card.sentence.trim()].orEmpty())
        if (examples != null && !droid.update(type, note, mapOf("Examples" to examples))) stop("AnkiDroid no cambió la tarjeta.")
        CardMeanings.meaningResult(card, added = examples != null, note = noteOf(audio, sound))
    }

    /** Otra tarjeta para [card], una palabra distinta que se escribe igual que una que ya tienes (D-24). */
    suspend fun sendApart(card: WordCard, deck: String, progress: (String) -> Unit): AnkiSendResult = withContext(Dispatchers.IO) {
        progress("Buscando tus tarjetas en AnkiDroid…")
        val type = wordType()
        if (notesOf(type, listOf(card.word)).any { it.toAnkiNote().says(card) }) {
            return@withContext CardMeanings.meaningResult(card, added = false, note = null)
        }
        val deckId = droid.deckId(deck) ?: stop("AnkiDroid no pudo abrir el mazo «$deck».")
        val audio = sounds(CardAudio.texts(listOf(card), emptyList()), progress)
        val sound = stored(audio)
        progress("Agregando la tarjeta…")
        val fields = CardMeanings.apart(MaruCards.wordFields(card, sound[card.word.trim()].orEmpty(), sound[card.sentence.trim()].orEmpty()))
        if (droid.addNotes(type, deckId, listOf(MaruCards.inOrder(type.fields, fields) to card.tags)) != 1) stop("AnkiDroid no agregó la tarjeta.")
        // La tarjeta nueva ya está: que la otra no se pueda cambiar no la deshace, se avisa.
        val other = runCatching {
            for (note in notesOf(type, listOf(card.word))) {
                CardMeanings.withFront(note.fields)?.let { check(droid.update(type, note, mapOf("WordAudio" to it))) { "AnkiDroid no la cambió." } }
            }
        }.exceptionOrNull()?.let { "La otra no se pudo cambiar: ${it.message ?: it.javaClass.simpleName}" }
        CardMeanings.apartResult(card, deck, listOfNotNull(noteOf(audio, sound), other).joinToString(" ").ifEmpty { null })
    }

    private fun wordType(): AnkiDroid.NoteType {
        if (!droid.installed()) stop("AnkiDroid no está instalado.")
        if (!droid.permitted()) stop("Falta el permiso para usar AnkiDroid.")
        return droid.noteType(MaruCards.WORD_MODEL) ?: stop("Falta el tipo de nota «${MaruCards.WORD_MODEL}» en AnkiDroid.")
    }

    private class Audio(val files: Map<String, File>, val note: String?)

    /** Pasa los audios a AnkiDroid: el `[sound:…]` de cada texto que aceptó. */
    private fun stored(audio: Audio): Map<String, String> = buildMap {
        for ((text, file) in audio.files) runCatching { droid.addSound(file) }.getOrNull()?.let { put(text, it) }
    }

    private fun lostNote(lost: Int): String? =
        if (lost > 0) "AnkiDroid no aceptó $lost audios: esas tarjetas van sin sonido." else null

    private fun noteOf(audio: Audio, stored: Map<String, String>): String? =
        listOfNotNull(audio.note, lostNote(audio.files.size - stored.size)).joinToString(" ").ifEmpty { null }

    /**
     * Un WAV por texto. Los ya grabados (en `cache/anki_audio`) no se piden de nuevo: reenviar después de un
     * fallo no gasta otro pedido. Sin la voz de Gemini (sin clave, con las respuestas fijas de la versión de
     * prueba o si falla), la voz del celular; si tampoco, las tarjetas van sin audio.
     */
    private suspend fun sounds(texts: List<String>, progress: (String) -> Unit): Audio {
        val s = c.settings.state.value
        val voice = s.voiceName
        val dir = File(c.app.cacheDir, AUDIO_DIR).apply { mkdirs() }
        val files = LinkedHashMap<String, File>()
        val left = mutableListOf<String>()
        for (t in texts) {
            // Un audio en silencio o de otra cosa guardado antes se vuelve a grabar.
            val cached = listOf(voice, SYSTEM_VOICE).firstNotNullOfOrNull { v ->
                File(dir, CardAudio.fileName(t, v)).takeIf { it.length() > 44 && CardAudio.usable(it.readBytes(), t, v == SYSTEM_VOICE) }
            }
            if (cached != null) files[t] = cached else left += t
        }
        if (left.isEmpty()) return Audio(files, null)

        val notes = mutableListOf<String>()
        val key = c.secrets.get(SecretStore.GEMINI_KEY)
        val fixed = c.allowFixedResponses && s.fixedAi
        if (key != null && !fixed) {
            val api = ListenApi(key)
            for (chunk in left.toList().chunked(MAX_TEXTS)) {
                progress("Grabando el audio con la voz de Gemini (${chunk.size} textos)…")
                try {
                    val pcm = api.speech(CardAudio.request(chunk), s.listenTtsModel, voice, CardAudio.STYLE)
                    val parts = withContext(Dispatchers.Default) { CardAudio.split(pcm, chunk) }
                    if (parts == null) {
                        notes += (if (chunk.size == 1) "La voz de Gemini no grabó bien «${chunk[0]}»" else "La voz de Gemini no dejó pausas claras entre los textos") +
                            ": se usó la voz del celular."
                        continue
                    }
                    chunk.forEachIndexed { i, t ->
                        files[t] = write(dir, CardAudio.fileName(t, voice), parts[i])
                        left -= t
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    notes += "La voz de Gemini falló (${e.message ?: e.javaClass.simpleName}): se usó la voz del celular."
                    break
                }
            }
        }
        if (left.isNotEmpty()) {
            progress("Grabando el audio con la voz del celular…")
            val system = SystemVoice(c.app)
            var lastError: String? = null
            try {
                for (t in left.toList()) {
                    // Aislar el error por texto: si falla uno, el resto igual obtiene su audio.
                    try {
                        val audio = CardAudio.trim(system.synth(t))
                        if (!CardAudio.hasSound(audio)) throw java.io.IOException("la voz del celular no dijo nada.")
                        files[t] = write(dir, CardAudio.fileName(t, SYSTEM_VOICE), audio)
                        left -= t
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastError = e.message ?: "la voz del celular falló."
                    }
                }
            } finally {
                system.release()
            }
            if (left.isNotEmpty() && lastError != null) {
                notes += "Sin audio en ${left.size} textos: $lastError"
            }
            if (left.isEmpty()) {
                if (fixed) notes += "Versión de prueba con respuestas fijas: el audio es de la voz del celular."
                else if (key == null) notes += "Sin clave de Gemini, el audio es de la voz del celular."
            }
        }
        // Las tarjetas siguen el orden de los textos; la voz del celular pudo llenar huecos al final.
        val ordered = LinkedHashMap<String, File>()
        texts.forEach { t -> files[t]?.let { ordered[t] = it } }
        return Audio(ordered, notes.distinct().joinToString(" ").ifEmpty { null })
    }

    private fun write(dir: File, name: String, audio: PcmAudio): File {
        val file = File(dir, name)
        val tmp = File(dir, "$name.tmp")
        try {
            tmp.writeBytes(CardAudio.wav(audio))
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) throw java.io.IOException("No se pudo guardar el audio $name.")
            }
            return file
        } finally {
            tmp.delete()
        }
    }

    companion object {
        /** En `cacheDir`: se puede borrar; se comparte con AnkiDroid por el FileProvider (`res/xml/file_paths.xml`). */
        const val AUDIO_DIR = "anki_audio"
        /** Textos por pedido a la voz de Gemini: una página suele entrar en uno. */
        private const val MAX_TEXTS = 40
        private const val SYSTEM_VOICE = "sistema"
    }
}
