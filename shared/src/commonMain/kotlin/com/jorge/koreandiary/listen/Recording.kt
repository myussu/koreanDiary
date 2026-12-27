package com.jorge.koreandiary.listen

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.sqrt

/**
 * La grabación de un libro, ya convertida a WAV mono de 16 bits (la convierte Android o Windows). Se lee del disco por
 * tramos: diez minutos en memoria serían 50 MB.
 */
class WavFile(val file: File) {
    val rate: Int
    private val dataAt: Long
    private val dataSize: Long

    init {
        RandomAccessFile(file, "r").use { f ->
            fun id() = ByteArray(4).also(f::readFully).toString(Charsets.US_ASCII)
            fun int16() = f.read() or (f.read() shl 8)
            fun int32() = int16() or (int16() shl 16)
            if (f.length() < 12 || id() != "RIFF") throw IOException(UNREADABLE)
            f.skipBytes(4)
            if (id() != "WAVE") throw IOException(UNREADABLE)
            var foundRate = 0
            var at = -1L
            var size = 0L
            while (at < 0 && f.filePointer + 8 <= f.length()) {
                val chunk = id()
                val length = int32().toLong() and 0xFFFFFFFFL
                val body = f.filePointer
                when (chunk) {
                    "fmt " -> {
                        val format = int16()
                        val channels = int16()
                        foundRate = int32()
                        f.skipBytes(6)
                        // 0xFFFE: «extensible», que con 16 bits es el mismo PCM.
                        if ((format != 1 && format != 0xFFFE) || channels != 1 || int16() != 16) throw IOException(UNREADABLE)
                    }
                    "data" -> {
                        at = body
                        size = length.takeIf { it in 1..(f.length() - body) } ?: (f.length() - body)
                    }
                }
                f.seek(minOf(body + length + (length and 1), f.length()))
            }
            if (at < 0 || foundRate !in 4_000..192_000) throw IOException(UNREADABLE)
            rate = foundRate
            dataAt = at
            dataSize = size and 1L.inv()
        }
    }

    val durationMs: Long get() = dataSize / 2 * 1000 / rate

    /** El audio de [fromMs] a [toMs], sin pasarse de las puntas. */
    fun slice(fromMs: Long, toMs: Long): PcmAudio {
        val from = (fromMs.coerceIn(0, durationMs) * rate / 1000 * 2).coerceAtMost(dataSize)
        val to = (toMs.coerceIn(0, durationMs) * rate / 1000 * 2).coerceIn(from, dataSize)
        val out = ByteArray((to - from).toInt())
        RandomAccessFile(file, "r").use { f ->
            f.seek(dataAt + from)
            f.readFully(out)
        }
        return PcmAudio(out, rate)
    }

    /** El volumen (RMS) de cada tramo de [SpeechParts.FRAME_MS]. */
    fun loudness(): FloatArray {
        val frame = rate * SpeechParts.FRAME_MS / 1000 * 2
        val out = FloatArray((dataSize / frame).toInt())
        val buffer = ByteArray(frame)
        file.inputStream().buffered(1 shl 16).use { input ->
            var left = dataAt
            while (left > 0) left -= input.skip(left).also { if (it <= 0) throw IOException(UNREADABLE) }
            for (i in out.indices) {
                var read = 0
                while (read < frame) read += input.read(buffer, read, frame - read).also { if (it < 0) throw IOException(UNREADABLE) }
                var sum = 0.0
                for (k in 0 until frame step 2) sample(buffer, k).toDouble().let { sum += it * it }
                out[i] = sqrt(sum / (frame / 2)).toFloat()
            }
        }
        return out
    }

    private companion object {
        const val UNREADABLE = "No se pudo leer el audio."
    }
}

/** Escribe un WAV mono de 16 bits a medida que llega el audio; la cabecera se completa al cerrar. */
class WavWriter(private val file: File, private val rate: Int) : Closeable {
    private val out = file.outputStream().buffered(1 shl 16).apply { write(Wav.header(rate, 0)) }
    private var written = 0L

    fun write(pcm: ByteArray, length: Int = pcm.size) {
        out.write(pcm, 0, length)
        written += length
    }

    override fun close() {
        out.close()
        RandomAccessFile(file, "rw").use { it.write(Wav.header(rate, written.toInt())) }
    }
}

/**
 * Dónde se habla en una grabación. El corte sale de los silencios y no de lo que diga la IA, que da los tiempos por
 * segundos y se corre: así una tarjeta nunca empieza a media palabra.
 */
object SpeechParts {
    const val FRAME_MS = 20

    /** Un tramo en el que se habla, con un respiro en las puntas. */
    data class Part(val fromMs: Long, val toMs: Long) {
        val lengthMs: Long get() = toMs - fromMs
    }

    /** Un silencio de este largo separa dos tramos. Entre oraciones suele haber más; dentro de una, menos. */
    private const val PAUSE_MS = 350
    /** Un tramo más largo se corta también en una pausa más corta. */
    private const val LONG_MS = 12_000
    private const val SHORT_PAUSE_MS = 140
    /** Más corto que esto es un clic, no una palabra. */
    private const val MIN_SPEECH_MS = 140
    private const val BREATH_MS = 160
    /** Por debajo de este volumen no hay voz (como [com.jorge.koreandiary.anki.CardAudio.hasSound], algo más sensible). */
    private const val MIN_LOUDNESS = 100f

    fun find(loudness: FloatArray): List<Part> {
        if (loudness.isEmpty()) return emptyList()
        val sorted = loudness.sortedArray()
        val floor = sorted[(sorted.size * 0.02).toInt()]
        val loud = sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.lastIndex)]
        if (loud < MIN_LOUDNESS) return emptyList()
        // Sin contraste (música de fondo pareja) no hay silencios: va todo junto y se ajusta a mano.
        val threshold = if (loud <= floor * 1.5f) 0f else floor + (loud - floor) * 0.08f
        val voiced = BooleanArray(loudness.size) { loudness[it] > threshold }

        val runs = split(voiced, 0, voiced.size, PAUSE_MS / FRAME_MS).flatMap { shorten(voiced, it) }
            .filter { (it.last - it.first + 1) * FRAME_MS >= MIN_SPEECH_MS }
        val total = loudness.size.toLong() * FRAME_MS
        return runs.mapIndexed { i, r ->
            // El respiro no llega a la mitad del silencio: no se oye el principio del siguiente.
            val before = if (i == 0) r.first else (r.first - runs[i - 1].last - 1) / 2
            val after = if (i == runs.lastIndex) voiced.size - 1 - r.last else (runs[i + 1].first - r.last - 1) / 2
            Part(
                (r.first.toLong() * FRAME_MS - minOf(BREATH_MS, before * FRAME_MS)).coerceAtLeast(0),
                ((r.last + 1L) * FRAME_MS + minOf(BREATH_MS, after * FRAME_MS)).coerceAtMost(total),
            )
        }
    }

    /** Los tramos con voz de [from] a [to], separados por silencios de al menos [pause] cuadros. */
    private fun split(voiced: BooleanArray, from: Int, to: Int, pause: Int): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var start = -1
        var last = -1
        for (i in from until to) {
            if (!voiced[i]) continue
            if (start < 0) {
                start = i
            } else if (i - last - 1 >= pause) {
                out += start..last
                start = i
            }
            last = i
        }
        if (start >= 0) out += start..last
        return out
    }

    private fun shorten(voiced: BooleanArray, run: IntRange): List<IntRange> =
        if ((run.last - run.first + 1) * FRAME_MS <= LONG_MS) listOf(run)
        else split(voiced, run.first, run.last + 1, SHORT_PAUSE_MS / FRAME_MS)

    /** Los tramos en pedidos de hasta [maxMs] de voz: el audio va dentro del pedido, que admite 20 MB. */
    fun batches(parts: List<Part>, maxMs: Long = 180_000, maxParts: Int = 60): List<List<Part>> {
        val out = mutableListOf<MutableList<Part>>()
        var length = 0L
        for (p in parts) {
            if (out.isEmpty() || length + p.lengthMs > maxMs || out.last().size >= maxParts) {
                out += mutableListOf<Part>()
                length = 0
            }
            out.last() += p
            length += p.lengthMs
        }
        return out
    }
}
