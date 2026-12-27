package com.jorge.koreandiary

import com.jorge.koreandiary.ai.AudioAttachment
import com.jorge.koreandiary.ai.CorrectionProvider
import com.jorge.koreandiary.ai.CorrectionRequest
import com.jorge.koreandiary.ai.ImageAttachment
import com.jorge.koreandiary.ai.ProviderException
import com.jorge.koreandiary.anki.CardAudio
import com.jorge.koreandiary.anki.GrammarNote
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.listen.MonoWriter
import com.jorge.koreandiary.listen.NarrationAudio
import com.jorge.koreandiary.listen.PcmAudio
import com.jorge.koreandiary.listen.SpeechParts
import com.jorge.koreandiary.listen.WavFile
import com.jorge.koreandiary.mining.ClipRange
import com.jorge.koreandiary.mining.MinedCards
import com.jorge.koreandiary.mining.MinedSentence
import com.jorge.koreandiary.mining.MiningParser
import com.jorge.koreandiary.mining.MiningPrompts
import com.jorge.koreandiary.settings.ExplainOption
import com.jorge.koreandiary.settings.ProviderId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** Un archivo de audio elegido; [convert] lo deja como WAV mono de 16 bits en el archivo que recibe. */
class AudioSource(val name: String, val convert: suspend (File) -> Unit)

/**
 * «+ Agregar oración» (D-35): de un texto, una foto o un audio a tarjetas de oración para Anki. En el alcance de la app, así girar
 * el celular o salir de la pantalla no corta lo que lee la IA ni borra lo elegido (D-20). La IA propone; las tarjetas las
 * revisas y mandas tú. Sin IA también sirve: escribes la oración, su traducción y su gramática.
 *
 * [workDir]: la grabación convertida, que se puede borrar. [clipDir]: los trozos para Anki, donde ya van los demás audios.
 */
class SentenceMiner(
    private val scope: CoroutineScope,
    private val ai: DiaryAi,
    private val workDir: File,
    private val clipDir: File,
) {
    enum class Mode(val label: String) { TEXT("Texto"), PHOTO("Foto"), AUDIO("Audio") }

    /** [read]: cuántos de sus tramos ya se leyeron. */
    data class Recording(val name: String, val wav: WavFile, val parts: List<SpeechParts.Part>, val read: Int = 0) {
        val done: Boolean get() = read >= parts.size
    }

    data class Clip(val wav: WavFile, val range: ClipRange)

    data class Item(
        val id: Long,
        val sentence: String,
        val english: String = "",
        val grammar: List<GrammarNote> = emptyList(),
        val words: Map<String, String> = emptyMap(),
        val warning: String? = null,
        val clip: Clip? = null,
        /** Con el audio del libro; si no, con la voz de Gemini. */
        val original: Boolean = clip != null,
        val source: String = "",
        val checked: Boolean = true,
    ) {
        val key: String get() = "s:" + WorkbookCards.normalized(sentence)
        val incomplete: Boolean get() = sentence.isNotBlank() && english.isBlank()
    }

    data class State(
        val mode: Mode = Mode.TEXT,
        val text: String = "",
        val source: String = "",
        val photos: List<ImageAttachment> = emptyList(),
        val recording: Recording? = null,
        /** Con qué audio entran las oraciones nuevas de una grabación. */
        val original: Boolean = true,
        val items: List<Item> = emptyList(),
        val sent: Set<String> = emptySet(),
        val working: String? = null,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null
    private val nextId = AtomicLong()

    /** Al entrar desde una página del workbook, [source] es esa página; lo que ya estaba conserva la suya. */
    fun open(source: String?) = _state.update { if (source.isNullOrBlank()) it else it.copy(source = source) }

    fun setMode(mode: Mode) = _state.update { it.copy(mode = mode, error = null) }
    fun setText(text: String) = _state.update { it.copy(text = text, error = null) }
    fun setSource(source: String) = _state.update { it.copy(source = source) }
    fun fail(message: String) = _state.update { it.copy(error = message) }

    fun addPhotos(photos: List<ImageAttachment>) =
        _state.update { it.copy(photos = (it.photos + photos).take(MAX_PHOTOS), error = if (it.photos.size + photos.size > MAX_PHOTOS) "Van hasta $MAX_PHOTOS fotos a la vez." else null) }

    fun removePhoto(index: Int) = _state.update { s -> s.copy(photos = s.photos.filterIndexed { i, _ -> i != index }) }

    /** Con qué audio van las de la grabación: vale para las que ya están y para las que se lean después. */
    fun setOriginal(original: Boolean) =
        _state.update { s -> s.copy(original = original, items = s.items.map { if (it.clip != null) it.copy(original = original) else it }) }

    fun change(id: Long, edit: (Item) -> Item) = _state.update { s -> s.copy(items = s.items.map { if (it.id == id) edit(it) else it }) }

    fun remove(id: Long) = _state.update { s -> s.copy(items = s.items.filter { it.id != id }) }

    /** Mueve las puntas de su trozo. */
    fun trim(id: Long, from: Long = 0, to: Long = 0) = change(id) { item ->
        item.clip?.let { item.copy(clip = it.copy(range = it.range.moved(from, to, it.wav.durationMs))) } ?: item
    }

    /** Ya están en Anki. */
    fun markSent(keys: Set<String>) = _state.update { it.copy(sent = it.sent + keys) }

    /** Quita las que ya están en Anki, para seguir con otras. */
    fun clearSent() = _state.update { s -> s.copy(items = s.items.filter { it.key !in s.sent }) }

    // ─── Texto y foto ───

    fun readText() = work("Leyendo las oraciones…") {
        val text = state.value.text.trim()
        if (text.isEmpty()) return@work
        add(ask(MiningPrompts.text(level(), text)), "La IA no encontró oraciones en coreano en ese texto.")
        _state.update { it.copy(text = "") }
    }

    /** Lo escrito, tal cual: la traducción y la gramática las pones con «Editar» o después con la IA. */
    fun addText() {
        val found = MinedCards.split(state.value.text)
        if (found.isEmpty()) return fail("Escribe al menos una oración en coreano.")
        _state.update { s -> s.copy(text = "", error = null, items = s.items + found.map { Item(nextId.getAndIncrement(), it, source = s.source) }) }
    }

    fun readPhotos() = work("Leyendo la foto…") {
        val photos = state.value.photos
        if (photos.isEmpty()) return@work
        val request = CorrectionRequest(MiningPrompts.photo(level(), photos.size), photos[0].bytes, photos[0].mime, photos.drop(1))
        add(ask(request), "La IA no encontró oraciones completas en coreano en la foto.")
        _state.update { it.copy(photos = emptyList()) }
    }

    /** Traducción, gramática y palabras de las que escribiste tú. No cambia la oración ni lo que ya tenga. */
    fun complete() = work("Completando las oraciones…") {
        for (batch in state.value.items.filter { it.incomplete }.chunked(MAX_COMPLETE)) {
            val read = MiningParser.parse(ask(MiningPrompts.complete(level(), batch.map { it.sentence })))
            batch.forEachIndexed { i, item ->
                val found = read.firstOrNull { WorkbookCards.normalized(it.korean) == WorkbookCards.normalized(item.sentence) }
                    ?: read.getOrNull(i)?.takeIf { read.size == batch.size } ?: return@forEachIndexed
                change(item.id) {
                    // Si la cambiaste mientras contestaba, la respuesta ya no es de esa oración.
                    if (it.sentence != item.sentence) it
                    else it.copy(
                        english = it.english.ifBlank { found.english },
                        grammar = it.grammar.ifEmpty { found.grammar },
                        words = found.words,
                        warning = found.warning,
                    )
                }
            }
        }
        if (state.value.items.any { it.incomplete }) fail("La IA dejó alguna sin traducir: vuelve a intentarlo o escríbela con «Editar».")
    }

    // ─── Audio ───

    fun loadRecording(source: AudioSource) = work("Preparando el audio…") {
        val recording = withContext(Dispatchers.IO) {
            workDir.mkdirs()
            // La grabación de ahora también se queda: si la nueva no se puede leer, se sigue con ella.
            val kept = state.value.let { s -> s.items.mapNotNull { it.clip?.wav?.file } + listOfNotNull(s.recording?.wav?.file) }.toSet()
            workDir.listFiles().orEmpty().filter { it !in kept }.forEach { it.delete() }
            val file = File(workDir, "${System.currentTimeMillis()}.wav")
            try {
                source.convert(file)
                val wav = WavFile(file)
                if (wav.durationMs > MAX_MINUTES * 60_000L) throw IOException("El audio dura más de $MAX_MINUTES minutos: córtalo antes o elige otro.")
                Recording(source.name, wav, SpeechParts.find(wav.loudness()))
            } catch (e: Exception) {
                file.delete()
                throw e
            }
        }
        if (recording.parts.isEmpty()) throw IOException("En «${source.name}» no se oye ninguna voz.")
        _state.update { it.copy(recording = recording) }
    }

    /** Gemini escribe lo que oye. De a [MAX_REQUESTS] pedidos: el resto, con «Seguir leyendo». */
    fun readRecording() = work("Oyendo el audio…") {
        val start = state.value.recording ?: return@work
        val batches = SpeechParts.batches(start.parts.drop(start.read)).take(MAX_REQUESTS)
        var found = 0
        batches.forEachIndexed { i, parts ->
            if (batches.size > 1) step("Oyendo el audio (${i + 1} de ${batches.size})…")
            val audio = withContext(Dispatchers.IO) {
                parts.mapIndexed { k, p -> AudioAttachment("[${k + 1}]", CardAudio.wav(NarrationAudio.downsample(start.wav.slice(p.fromMs, p.toMs), HEARING_RATE))) }
            }
            val raw = ask(CorrectionRequest(MiningPrompts.audio(level(), parts.size), audio = audio), listener())
            val read = MiningParser.parse(raw, parts.size)
            val ranges = withContext(Dispatchers.IO) { MinedCards.ranges(read, parts, start.wav) }
            found += read.size
            // Se suma pedido a pedido: si el siguiente falla, lo ya oído queda.
            _state.update { s ->
                val new = read.mapIndexed { k, m -> item(m, s, ranges[k]?.let { Clip(start.wav, it) }) }
                val advanced = s.recording?.takeIf { it.wav === start.wav }?.let { it.copy(read = it.read + parts.size) } ?: s.recording
                s.copy(items = s.items + new, recording = advanced)
            }
        }
        if (found == 0) fail("Gemini no entendió ninguna oración en coreano.")
    }

    /** Los tramos sin leer, para oírlos y escribir tú la oración. */
    fun addParts() = _state.update { s ->
        val r = s.recording ?: return@update s
        val parts = r.parts.drop(r.read).take(MAX_PARTS)
        s.copy(
            error = null,
            recording = r.copy(read = r.read + parts.size),
            items = s.items + parts.map { Item(nextId.getAndIncrement(), "", clip = Clip(r.wav, ClipRange(it.fromMs, it.toMs)), original = s.original, source = s.source, checked = false) },
        )
    }

    fun audioOf(clip: Clip): PcmAudio = clip.wav.slice(clip.range.fromMs, clip.range.toMs)

    /** [card] con el trozo de [item] listo para Anki, si va con el audio del libro. */
    suspend fun withClip(item: Item, card: SentenceCard): SentenceCard {
        val clip = item.clip?.takeIf { item.original } ?: return card
        return withContext(Dispatchers.IO) {
            val audio = try {
                NarrationAudio.downsample(audioOf(clip), MonoWriter.MAX_RATE)
            } catch (_: IOException) {
                throw IOException("El audio de «${item.sentence}» ya no está en este dispositivo: vuelve a elegirlo o usa la voz de Gemini.")
            }
            val file = File(clipDir.apply { mkdirs() }, CardAudio.clipName(audio))
            if (!file.exists()) {
                val tmp = File(clipDir, "${file.name}.tmp")
                tmp.writeBytes(CardAudio.wav(audio))
                if (!tmp.renameTo(file)) throw IOException("No se pudo guardar el audio de la tarjeta.")
            }
            card.copy(clip = file)
        }
    }

    // ─── Lo común ───

    private fun level() = ai.settings.state.value.level

    private fun step(text: String) = _state.update { it.copy(working = text) }

    private fun item(m: MinedSentence, s: State, clip: Clip? = null) = Item(
        id = nextId.getAndIncrement(), sentence = m.korean, english = m.english, grammar = m.grammar, words = m.words, warning = m.warning,
        clip = clip, original = clip != null && s.original, source = s.source,
    )

    private fun add(raw: String, none: String) {
        val read = MiningParser.parse(raw)
        if (read.isEmpty()) throw ProviderException(none)
        _state.update { s -> s.copy(items = s.items + read.map { item(it, s) }) }
    }

    /** El único que oye audios es Gemini, con el modelo de las explicaciones. */
    private fun listener(): Pair<String, CorrectionProvider> =
        ai.providerFor(ExplainOption(ProviderId.GEMINI, ai.explainGeminiModel()))?.let { ProviderId.GEMINI to it }
            ?: throw ProviderException("Para oír el audio hace falta Gemini (Ajustes › IA). Sin él, usa «Elegir los trozos yo» y escribe la oración.")

    private suspend fun ask(prompt: String): String = ask(CorrectionRequest(prompt))

    private suspend fun ask(request: CorrectionRequest, chosen: Pair<String, CorrectionProvider>? = null): String {
        val (id, provider) = chosen ?: ai.explainProvider()
            ?: throw ProviderException("Configura Gemini, Claude o Azure en Ajustes › IA, o escribe la oración y usa «Agregar sin IA».")
        if (ai.settings.usageToday(id) >= ai.settings.state.value.dailyLimit(id)) throw ProviderException("Llegaste al límite diario de la IA.")
        val raw = try {
            provider.complete(request)
        } catch (e: ProviderException) {
            throw ProviderException(ai.explainError(e, id, modelName = if (chosen != null) ai.explainGeminiModel() else null))
        }
        ai.settings.registerUse(id)
        return raw
    }

    /** Una cosa a la vez. */
    private fun work(what: String, block: suspend () -> Unit) {
        if (job?.isActive == true) return
        _state.update { it.copy(working = what, error = null) }
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.message ?: "No se pudo terminar (${e.javaClass.simpleName}).")
            } finally {
                _state.update { it.copy(working = null) }
            }
        }
    }

    private companion object {
        const val MAX_PHOTOS = 4
        const val MAX_MINUTES = 60
        const val MAX_COMPLETE = 30
        const val MAX_PARTS = 60
        /** Cuatro pedidos de hasta tres minutos de voz: un audio de workbook entra en uno. */
        const val MAX_REQUESTS = 4
        /** Gemini baja el audio a 16 kHz: mandarlo así pesa menos y oye lo mismo. */
        const val HEARING_RATE = 16_000
    }
}
