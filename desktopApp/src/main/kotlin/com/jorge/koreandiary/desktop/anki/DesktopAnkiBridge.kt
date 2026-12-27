package com.jorge.koreandiary.desktop.anki

import com.jorge.koreandiary.anki.AnkiBatchOutcome
import com.jorge.koreandiary.anki.AnkiCardInfo
import com.jorge.koreandiary.anki.AnkiDecks
import com.jorge.koreandiary.anki.AnkiNote
import com.jorge.koreandiary.anki.AnkiProblems
import com.jorge.koreandiary.anki.AnkiRefreshResult
import com.jorge.koreandiary.anki.AnkiSendResult
import com.jorge.koreandiary.anki.AnkiSnapshot
import com.jorge.koreandiary.anki.AnkiStage
import com.jorge.koreandiary.anki.AnkiStudyBridge
import com.jorge.koreandiary.anki.CardAudio
import com.jorge.koreandiary.anki.CardMeanings
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.kiwi.KiwiService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.YearMonth

/**
 * Puente de Estudio y Conversación externa con Anki en Windows mediante AnkiConnect.
 * Persiste la foto ligera en `anki-status.json` para que exista sin Anki abierto y para que
 * `StudySync` la sincronice con Android por Google Drive (`anki/status`), y sube audio WAV con
 * `storeMediaFile` (Gemini TTS + respaldo SAPI de Windows).
 */
class DesktopAnkiBridge(
    private val statusFile: File,
    private val dictionary: KoreanDictionary,
    private val catalog: StandardCatalog,
    private val kiwi: KiwiService,
    private val onSnapshotChanged: () -> Unit,
    private val client: AnkiConnectClient = AnkiConnectClient(),
    private val audio: DesktopAnkiAudio? = null,
    /** De qué perfil de Anki es la foto; es de esta PC, no se sincroniza. */
    private val profileFile: File = File(statusFile.absoluteFile.parentFile, "anki-perfil.json"),
) : AnkiStudyBridge {

    private val _status = MutableStateFlow(loadDisk())
    override val status: StateFlow<AnkiSnapshot?> = _status.asStateFlow()
    override val sourceLabel: String = "AnkiConnect"

    /** Cuerpo JSONArray listo para emitir a Google Drive (`anki/status`). */
    fun encodedForSync(): String? = _status.value?.encode()

    /** Adopta un snapshot más reciente llegado por Drive si todavía no hay uno local más nuevo. */
    fun absorbSynced(synced: AnkiSnapshot?) {
        if (synced == null) return
        val current = _status.value
        if (current == null || synced.updatedAt > current.updatedAt) {
            _status.value = synced
        }
    }

    /** El perfil de Anki de donde salió la foto; null si todavía no se sabe. */
    @Volatile private var yourProfile: String? = loadProfile()

    override suspend fun refresh(existingForms: Set<String>, acceptOther: Boolean): AnkiRefreshResult {
        return try {
            val open = client.activeProfile()
            val (snapshot, allWords) = client.readOwnVocab()
            val known = _status.value?.cards?.keys.orEmpty()
            val still = known.count { it in snapshot.cards }
            if (!acceptOther && !sameCollection(known.size, still, sameName = open == null || open == yourProfile)) {
                return AnkiRefreshResult(
                    available = false,
                    snapshot = _status.value,
                    note = otherCollectionNote(open, known.size, still),
                    otherCollection = true,
                )
            }
            rememberProfile(open)
            persist(snapshot)
            _status.value = snapshot
            onSnapshotChanged()
            val newWords = allWords.filter { it.baseForm !in existingForms }
            AnkiRefreshResult(available = true, snapshot = snapshot, newWords = newWords, words = allWords)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AnkiRefreshResult(available = false, snapshot = _status.value, note = problem(e, "para actualizar el estado"))
        }
    }

    /**
     * ¿Lo que se acaba de leer es de tu colección de siempre? De [known] palabras que había, [still] siguen ahí. Con otro
     * nombre de perfil tienen que estar casi todas (se renombró); con el mismo basta la mitad, porque pudiste borrar un
     * mazo. Sin esto, abrir Anki en un perfil de prueba cambiaba tu lista y la mandaba al celular.
     */
    private fun sameCollection(known: Int, still: Int, sameName: Boolean): Boolean =
        known < MIN_TO_COMPARE || still * 10 >= known * (if (sameName) 5 else 9)

    private fun otherCollectionNote(open: String?, known: Int, still: Int): String {
        val yours = yourProfile
        val there = when (still) {
            0 -> "no está ninguna de tus $known palabras"
            1 -> "solo está 1 de tus $known palabras"
            else -> "solo están $still de tus $known palabras"
        }
        return if (open == null || open == yours) {
            "Ahora en Anki $there: no cambié nada. Si borraste o moviste esos mazos, pulsa «Usar lo que hay en Anki»."
        } else {
            "Anki tiene abierto el perfil «$open» y ahí $there: no cambié nada. " +
                "Abre ${yours?.let { "«$it»" } ?: "tu perfil de siempre"} en Anki y pulsa «Actualizar Anki»."
        }
    }

    /**
     * Por qué no mandar nada: Anki tiene abierto un perfil que no es el tuyo. Null si es el tuyo o no se puede saber. La
     * primera vez todavía no se sabe cuál es: lo dice una lectura.
     */
    private suspend fun wrongProfile(): String? {
        val open = client.activeProfile() ?: return null
        if (yourProfile == null) refresh(emptySet()).let { if (it.otherCollection) return it.note }
        val yours = yourProfile
        if (yours == null || yours == open) return null
        return "Anki tiene abierto el perfil «$open», no «$yours»: no mandé nada. Cambia de perfil en Anki y vuelve a " +
            "mandar; si ahora usas «$open», pulsa «Actualizar Anki» en Estudio."
    }

    override suspend fun existingKeys(words: List<WordCard>, sentences: List<SentenceCard>, wordDeck: String): Set<String> {
        return try {
            if (wrongProfile() != null) knownKeys(words) else client.existingKeys(words, sentences, wordDeck)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            knownKeys(words)
        }
    }

    /** Las que ya estaban en la última foto: con Anki cerrado o en otro perfil. */
    private fun knownKeys(words: List<WordCard>): Set<String> = _status.value?.keysOf(words).orEmpty()

    /** En la PC el formato de Maru se crea sin preguntar: tu Anki es el que manda y ya lo tiene. [createMissing] es del celular. */
    override suspend fun sendWord(word: Word, deck: String, exampleSentence: String?, createMissing: Boolean): AnkiSendResult {
        return try {
            wrongProfile()?.let { return AnkiSendResult(sent = false, message = it) }
            val card = withContext(Dispatchers.Default) {
                WorkbookCards.studyWordCard(
                    form = word.baseForm,
                    kind = word.type,
                    meaningEs = word.meaning,
                    level = word.level,
                    sentence = exampleSentence,
                    dictionary = dictionary,
                    catalog = catalog,
                    analyzer = kiwi.loadedOrNull(),
                    month = YearMonth.now().toString(),
                )
            }
            // Comprobar antes de sintetizar audio para no gastar cuota en una palabra que ya existe.
            val existing = client.existingKeys(listOf(card), emptyList(), deck)
            val sounds = if (WorkbookCards.key(card) in existing || audio == null) {
                UploadedAudio(emptyMap(), null)
            } else {
                uploadSounds(CardAudio.texts(listOf(card), emptyList()), progress = {})
            }
            val result = client.sendWord(
                card = card,
                deck = deck,
                wordAudio = sounds.tags[card.word.trim()].orEmpty(),
                sentenceAudio = sounds.tags[card.sentence.trim()].orEmpty(),
            )
            if (result.sent || result.alreadyExists) {
                val now = System.currentTimeMillis()
                val info = AnkiCardInfo(word.baseForm, result.deck.ifEmpty { AnkiDecks.shortSubdeck(deck) }, AnkiStage.NEW)
                val next = (_status.value ?: AnkiSnapshot(now, emptyMap())).merge(mapOf(word.baseForm to info), at = now)
                persist(next)
                _status.value = next
                onSnapshotChanged()
            }
            val msg = listOfNotNull(result.message.takeIf { it.isNotBlank() }, if (result.sent) sounds.note else null).joinToString(" ")
            result.copy(message = msg)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AnkiSendResult(sent = false, message = problem(e, "para mandar tarjetas"))
        }
    }

    override suspend fun sendBatch(
        words: List<WordCard>,
        sentences: List<SentenceCard>,
        wordDeck: String,
        sentenceDeck: String,
        createMissing: Boolean,
        progress: (String) -> Unit,
    ): AnkiBatchOutcome {
        var addedWords = 0
        var addedSentences = 0
        var extraAlready = 0
        val alreadyKeys = LinkedHashSet<String>()
        val sentKeys = LinkedHashSet<String>()
        val newSnapshotCards = LinkedHashMap<String, AnkiCardInfo>()
        val refused = mutableListOf<Refused>()
        var audioNote: String? = null
        /** False si Anki no lo aceptó: se anota en [cards] y se sigue con lo demás. Si Anki ya no responde, no tiene caso seguir. */
        suspend fun accepted(cards: List<String>, ask: suspend () -> Unit): Boolean = try {
            ask()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (ankiGone(e)) throw e
            cards.forEach { refused += Refused(it, reason(e)) }
            false
        }
        /** Agrega [cards], preparando una sola vez el mazo y el tipo de nota. */
        suspend fun <C> addAll(
            cards: List<C>,
            text: (C) -> String,
            prepare: suspend () -> AnkiConnectClient.Target,
            add: suspend (C, AnkiConnectClient.Target) -> Unit,
            added: (C) -> Unit,
        ) {
            if (cards.isEmpty()) return
            var target: AnkiConnectClient.Target? = null
            accepted(cards.map(text)) { target = prepare() }
            val ready = target ?: return
            audioNote = listOfNotNull(audioNote, ready.warning).joinToString(" ").ifEmpty { null }
            for (c in cards) if (accepted(listOf(text(c))) { add(c, ready) }) added(c)
        }
        suspend fun flushSnapshot() {
            if (newSnapshotCards.isEmpty()) return
            withContext(NonCancellable) {
                val now = System.currentTimeMillis()
                val next = (_status.value ?: AnkiSnapshot(now, emptyMap())).merge(newSnapshotCards, at = now)
                persist(next)
                _status.value = next
                onSnapshotChanged()
            }
        }
        return try {
            wrongProfile()?.let { return AnkiBatchOutcome.Sent(words = 0, sentences = 0, already = 0, keys = emptySet(), message = it) }
            progress("Comprobando duplicados en Anki…")
            val already = client.existingKeys(words, sentences, wordDeck)
            val newWords = words.filter { WorkbookCards.key(it) !in already }.distinctBy { WorkbookCards.key(it) }
            val newSentences = sentences.filter { WorkbookCards.key(it) !in already }.distinctBy { WorkbookCards.key(it) }
            (words.map(WorkbookCards::key) + sentences.map(WorkbookCards::key)).filter { it in already }.forEach {
                alreadyKeys += it
                sentKeys += it
            }
            if (newWords.isEmpty() && newSentences.isEmpty()) {
                return AnkiBatchOutcome.Sent(
                    words = 0,
                    sentences = 0,
                    already = alreadyKeys.size,
                    keys = alreadyKeys,
                    message = batchMessage(0, 0, alreadyKeys.size, null, refused),
                )
            }

            val sounds = if (audio == null) {
                UploadedAudio(emptyMap(), null)
            } else {
                uploadSounds(CardAudio.texts(newWords, newSentences), progress, newSentences.mapNotNull { it.clip }.distinct())
            }
            audioNote = sounds.note

            progress("Agregando las tarjetas en Anki…")
            val wordShortDeck = AnkiDecks.shortSubdeck(AnkiDecks.cleanDeck(wordDeck))
            fun remember(w: WordCard) {
                sentKeys += WorkbookCards.key(w)
                val form = w.word.trim()
                newSnapshotCards[form] = AnkiCardInfo(form, wordShortDeck, AnkiStage.NEW)
            }
            // Grabar el audio tarda: alguna pudo entrar mientras tanto, desde Maru o a mano.
            val meanwhile = client.existingKeys(newWords, newSentences, wordDeck)
            val (lateWords, leftWords) = newWords.partition { WorkbookCards.key(it) in meanwhile }
            val (lateSentences, leftSentences) = newSentences.partition { WorkbookCards.key(it) in meanwhile }
            extraAlready = lateWords.size + lateSentences.size
            lateWords.forEach(::remember)
            lateSentences.forEach { sentKeys += WorkbookCards.key(it) }

            addAll(
                leftWords,
                text = { it.word },
                prepare = { client.prepareWords(wordDeck) },
                add = { w, target -> client.addWord(w, target, sounds.tags[w.word.trim()].orEmpty(), sounds.tags[w.sentence.trim()].orEmpty()) },
                added = {
                    addedWords++
                    remember(it)
                },
            )
            addAll(
                leftSentences,
                text = { it.sentence },
                prepare = { client.prepareSentences(sentenceDeck) },
                add = { s, target -> client.addSentence(s, target, (s.clip?.let { sounds.clips[it] } ?: sounds.tags[s.sentence.trim()]).orEmpty()) },
                added = {
                    addedSentences++
                    sentKeys += WorkbookCards.key(it)
                },
            )

            flushSnapshot()

            val totalAlready = alreadyKeys.size + extraAlready
            AnkiBatchOutcome.Sent(
                words = addedWords,
                sentences = addedSentences,
                already = totalAlready,
                keys = sentKeys,
                audioNote = audioNote,
                message = batchMessage(addedWords, addedSentences, totalAlready, audioNote, refused),
            )
        } catch (e: CancellationException) {
            flushSnapshot()
            throw e
        } catch (e: Exception) {
            flushSnapshot()
            val err = problem(e, "para mandar tarjetas")
            val totalAlready = alreadyKeys.size + extraAlready
            val msg = if (addedWords > 0 || addedSentences > 0 || refused.isNotEmpty()) {
                "${batchMessage(addedWords, addedSentences, totalAlready, audioNote, refused)} Se interrumpió el resto: $err"
            } else {
                err
            }
            AnkiBatchOutcome.Sent(
                words = addedWords,
                sentences = addedSentences,
                already = totalAlready,
                keys = sentKeys,
                audioNote = audioNote,
                message = msg,
            )
        }
    }

    override suspend fun wordNotes(forms: Collection<String>): List<AnkiNote> = try {
        if (forms.isEmpty() || wrongProfile() != null) emptyList() else client.wordNotes(forms)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    override suspend fun addMeaning(card: WordCard, note: AnkiNote, progress: (String) -> Unit): AnkiSendResult = attempt {
        // Antes de grabar el sonido, para no gastar cuota si la tarjeta ya no está o ya lo dice.
        progress("Buscando tu tarjeta en Anki…")
        val now = client.wordNotes(listOf(card.word)).firstOrNull { it.id == note.id } ?: error(CardMeanings.goneMessage(card))
        if (now.says(card)) return@attempt CardMeanings.meaningResult(card, added = false, note = null)
        val sounds = uploadSounds(listOf(card.sentence.trim()).filter { it.isNotEmpty() }, progress)
        progress("Agregando el significado en Anki…")
        val added = client.addMeaning(card, note.id, sounds.tags[card.sentence.trim()].orEmpty())
        CardMeanings.meaningResult(card, added, sounds.note)
    }

    override suspend fun sendApart(card: WordCard, deck: String, progress: (String) -> Unit): AnkiSendResult = attempt {
        progress("Buscando tus tarjetas en Anki…")
        if (client.wordNotes(listOf(card.word)).any { it.says(card) }) return@attempt CardMeanings.meaningResult(card, added = false, note = null)
        val sounds = uploadSounds(CardAudio.texts(listOf(card), emptyList()), progress)
        progress("Agregando la tarjeta en Anki…")
        // Las dos cosas o ninguna, aunque cierres la pantalla a la mitad.
        withContext(NonCancellable) {
            client.sendWord(
                card = card,
                deck = deck,
                wordAudio = sounds.tags[card.word.trim()].orEmpty(),
                sentenceAudio = sounds.tags[card.sentence.trim()].orEmpty(),
                apart = true,
            )
            val other = otherCardNote { client.tellApart(card.word) }
            CardMeanings.apartResult(card, deck, listOfNotNull(sounds.note, other).joinToString(" ").ifEmpty { null })
        }
    }

    /** La tarjeta nueva ya está: que la otra no se pueda cambiar no la deshace, se avisa. */
    private suspend fun otherCardNote(change: suspend () -> Unit): String? = try {
        change()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "La otra no se pudo cambiar: ${reason(e)}."
    }

    /** Escribe en Anki solo con tu perfil abierto y dice en palabras simples lo que falle. */
    private suspend fun attempt(write: suspend () -> AnkiSendResult): AnkiSendResult = try {
        wrongProfile()?.let { AnkiSendResult(sent = false, message = it) } ?: write()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AnkiSendResult(sent = false, message = problem(e, "para cambiar tus tarjetas"))
    }

    /** [clips]: los trozos del audio del libro, que no pasan por ninguna voz. */
    private data class UploadedAudio(val tags: Map<String, String>, val note: String?, val clips: Map<File, String> = emptyMap())

    private suspend fun uploadSounds(texts: List<String>, progress: (String) -> Unit, clips: List<File> = emptyList()): UploadedAudio {
        val synth = audio ?: return UploadedAudio(emptyMap(), null)
        val generated = synth.sounds(texts, progress)
        if (generated.files.isEmpty() && clips.isEmpty()) return UploadedAudio(emptyMap(), generated.note)
        progress("Subiendo el audio a Anki…")
        var lost = 0
        suspend fun upload(file: File): String? = runCatching {
            val bytes = withContext(Dispatchers.IO) { file.readBytes() }
            client.storeMediaFile(file.name, bytes)
        }.getOrNull().also { if (it == null) lost++ }
        val tags = LinkedHashMap<String, String>()
        for ((text, file) in generated.files) upload(file)?.let { tags[text] = it }
        val clipTags = LinkedHashMap<File, String>()
        for (file in clips) upload(file)?.let { clipTags[file] = it }
        val note = listOfNotNull(
            generated.note,
            if (lost > 0) "AnkiConnect no pudo guardar $lost ${if (lost == 1) "audio" else "audios"}: esas tarjetas van sin sonido." else null,
        ).joinToString(" ").ifEmpty { null }
        return UploadedAudio(tags, note, clipTags)
    }

    /** Qué pasó y qué hacer. [purpose]: para qué se necesitaba Anki. */
    private fun problem(e: Exception, purpose: String): String = when {
        // Un Anki abierto acepta la conexión aunque esté ocupado: si ni eso, está cerrado.
        e is SocketTimeoutException && !e.message.orEmpty().contains("connect", ignoreCase = true) ->
            "Anki está abierto, pero ocupado (sincronizando o con una ventana abierta): espera a que termine y vuelve a intentarlo."
        e is SocketException || e is SocketTimeoutException -> "Abre Anki en esta PC (con AnkiConnect activo) $purpose."
        AnkiProblems.withoutCollection(e.message) -> "Anki no tiene abierta tu colección: abre tu perfil en Anki y vuelve a intentarlo."
        e is AnkiRefusal -> AnkiProblems.say(e.message).replaceFirstChar { it.uppercase() } + "."
        else -> e.message ?: "Algo falló con Anki (${e.javaClass.simpleName})."
    }

    /** Lo mismo, corto y para seguir una oración. */
    private fun reason(e: Exception): String =
        if (e is AnkiRefusal) AnkiProblems.say(e.message) else (e.message ?: e.javaClass.simpleName).trim().trimEnd('.')

    /** Una tarjeta que Anki no aceptó y por qué. */
    private class Refused(val text: String, val reason: String)

    /** Anki se cerró, se está cerrando o no contesta: a diferencia de una tarjeta rechazada, las siguientes tampoco van a entrar. */
    private fun ankiGone(e: Exception): Boolean =
        e is SocketException || e is SocketTimeoutException || AnkiProblems.withoutCollection(e.message)

    /** Cuáles no entraron y por qué, juntando las que tienen el mismo motivo. */
    private fun refusedNote(refused: List<Refused>): String {
        val why = refused.groupBy { it.reason }.entries.joinToString("; ") { (reason, cards) ->
            val names = cards.take(MAX_NAMES).joinToString(", ") { c -> "«${c.text.trim().let { if (it.length > MAX_NAME) it.take(MAX_NAME).trim() + "…" else it }}»" }
            val more = if (cards.size > MAX_NAMES) " y ${cards.size - MAX_NAMES} más" else ""
            "$names$more ($reason)"
        }
        return if (refused.size == 1) "No entró 1: $why. Sigue marcada, por si quieres volver a enviarla."
        else "No entraron ${refused.size}: $why. Siguen marcadas, por si quieres volver a enviarlas."
    }

    private fun batchMessage(words: Int, sentences: Int, already: Int, audioNote: String?, refused: List<Refused>): String {
        fun count(n: Int, one: String, many: String) = when (n) {
            0 -> null
            1 -> "1 $one"
            else -> "$n $many"
        }
        val added = listOfNotNull(
            count(words, "palabra", "palabras"),
            count(sentences, "oración", "oraciones"),
        ).joinToString(" y ")
        val before = when (already) {
            0 -> ""
            1 -> " 1 ya estaba en Anki."
            else -> " $already ya estaban en Anki."
        }
        val head = when {
            added.isNotEmpty() -> "Listo: $added en Anki."
            refused.isNotEmpty() -> "No entró ninguna tarjeta nueva en Anki."
            else -> "No había nada nuevo para Anki."
        }
        return listOfNotNull(head + before, refused.takeIf { it.isNotEmpty() }?.let(::refusedNote), audioNote).joinToString(" ")
    }

    private fun loadDisk(): AnkiSnapshot? =
        if (!statusFile.isFile) null else runCatching { AnkiSnapshot.decode(statusFile.readText()) }.getOrNull()

    private fun loadProfile(): String? =
        if (!profileFile.isFile) null
        else runCatching { JSONObject(profileFile.readText()).optString("perfil").takeIf { it.isNotBlank() } }.getOrNull()

    private suspend fun rememberProfile(name: String?) {
        if (name == null || name == yourProfile) return
        write(profileFile, JSONObject().put("perfil", name).toString())
        yourProfile = name
    }

    private suspend fun persist(snapshot: AnkiSnapshot) = write(statusFile, snapshot.encode())

    private suspend fun write(file: File, text: String) = withContext(Dispatchers.IO) {
        file.parentFile?.mkdirs()
        val tmp = Files.createTempFile(file.absoluteFile.parentFile.toPath(), file.name, ".tmp")
        try {
            Files.writeString(tmp, text)
            try {
                Files.move(tmp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    private companion object {
        /** Con menos palabras que estas no se puede decir si es otra colección. */
        const val MIN_TO_COMPARE = 10

        /** Cuántas tarjetas rechazadas se nombran por motivo, y hasta qué largo. */
        const val MAX_NAMES = 5
        const val MAX_NAME = 24
    }
}
