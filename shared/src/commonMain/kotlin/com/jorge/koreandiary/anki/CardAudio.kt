package com.jorge.koreandiary.anki

import com.jorge.koreandiary.listen.PcmAudio
import com.jorge.koreandiary.listen.SilenceSplitter
import com.jorge.koreandiary.listen.Wav
import com.jorge.koreandiary.listen.sample
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlin.math.sqrt

/**
 * El audio de las tarjetas (decidido con Jorge el 2026-11-30: la voz de Gemini, en el celular). Un solo pedido
 * con todos los textos separados por pausas largas, porque la capa gratuita da pocos pedidos al día, y el audio
 * se corta por los silencios como la narración de «Escuchar» ([SilenceSplitter.atPauses]). Cada parte va en
 * un WAV, como los de Maru, con un nombre que sale del texto y de la voz.
 */
object CardAudio {
    /** Entre texto y texto: la misma pausa larga que separa los segmentos de «Escuchar». */
    const val PAUSE = "\n<long pause> <long pause>\n"

    const val STYLE = "Read each line in clear, natural standard Korean, at a calm pace, like a teacher reading flashcards. " +
        "Say each line once. Leave a long silence between lines."

    /** Lo que hay que decir, sin repetir: cada palabra, su oración y cada oración. */
    fun texts(words: List<WordCard>, sentences: List<SentenceCard>): List<String> =
        (words.flatMap { listOf(it.word, it.sentence) } + sentences.map { it.sentence })
            .map(String::trim).filter { it.isNotEmpty() }.distinct()

    /** El texto que se le pide a la voz: los [texts] separados por pausas largas. */
    fun request(texts: List<String>): String = texts.joinToString(PAUSE)

    /** «diario_<md5>.wav», como los «maru_<md5>.wav» de Maru: el mismo texto con la misma voz es el mismo archivo. */
    fun fileName(text: String, voice: String): String {
        val digest = MessageDigest.getInstance("MD5").digest("$voice|${text.trim()}".toByteArray(Charsets.UTF_8))
        return "diario_" + digest.joinToString("") { "%02x".format(it) } + ".wav"
    }

    /**
     * Una parte por texto, sin el silencio de las puntas. null si no hay una pausa entre cada texto o si alguna parte no
     * puede ser su texto ([plausible]): es mejor una tarjeta sin audio que con el de otra palabra.
     */
    fun split(audio: PcmAudio, texts: List<String>): List<PcmAudio>? {
        if (texts.isEmpty()) return emptyList()
        // Cada texto dura algo fijo (respirar, arrancar) más algo por sílaba: con palabras sueltas pesa más lo fijo.
        val weights = texts.map { syllables(it) + 2 }
        val ranges = SilenceSplitter.atPauses(audio, weights) ?: return null
        if (ranges.size != texts.size) return null
        val parts = ranges.map { trim(audio.slice(it)) }
        return parts.takeIf { parts.indices.all { i -> plausible(parts[i], texts[i]) } }
    }

    /**
     * ¿[audio] (sin el silencio de las puntas) puede ser [text] dicho en voz alta? Con sonido y con una duración
     * razonable: dos palabras juntas o media palabra delatan un corte corrido, y la voz a veces devuelve silencio.
     */
    fun plausible(audio: PcmAudio, text: String): Boolean =
        hasSound(audio) && audio.durationMs.toDouble() / (syllables(text) + 2) in MS_PER_UNIT

    /** ¿Suena algo? El tramo más fuerte de una palabra grabada pasa de 1.000; el silencio no llega a [MIN_LOUDNESS]. */
    fun hasSound(audio: PcmAudio): Boolean = (loudness(audio).maxOrNull() ?: 0.0) >= MIN_LOUDNESS

    /** ¿Sirve el WAV ya guardado de [text]? La voz del sistema deja silencios en las puntas: de ella solo se pide que suene. */
    fun usable(wav: ByteArray, text: String, systemVoice: Boolean): Boolean {
        val audio = runCatching { Wav.parse(wav) }.getOrNull() ?: return false
        return if (systemVoice) hasSound(audio) else plausible(audio, text)
    }

    /** Duración razonable por sílaba (más dos de arranque), con el respiro que deja [trim]. */
    private val MS_PER_UNIT = 40.0..600.0

    /** El mismo mínimo con el que [SilenceSplitter] distingue la voz del silencio. */
    private const val MIN_LOUDNESS = 200.0

    /** Sílabas de hangul; un texto sin hangul cuenta por sus letras. */
    fun syllables(text: String): Int {
        val hangul = text.count { it in '가'..'힣' }
        return if (hangul > 0) hangul else text.count { it.isLetterOrDigit() }.coerceAtLeast(1)
    }

    /** Quita el silencio del principio y del final, dejando un respiro de 80 ms. */
    fun trim(audio: PcmAudio): PcmAudio {
        val frameBytes = frameBytes(audio)
        val rms = loudness(audio)
        val frames = rms.size
        if (frames < 3) return audio
        val loudest = rms.max()
        if (loudest <= 0.0) return audio
        val quiet = loudest * 0.04
        val first = rms.indexOfFirst { it > quiet }.takeIf { it >= 0 } ?: return audio
        val last = rms.indexOfLast { it > quiet }
        val pad = 4 // 4 × 20 ms
        val from = (first - pad).coerceAtLeast(0) * frameBytes
        val to = ((last + 1 + pad).coerceAtMost(frames) * frameBytes).coerceAtMost(audio.data.size)
        return if (to - from >= 2) audio.slice(from until to) else audio
    }

    /** Bytes de 20 ms. */
    private fun frameBytes(audio: PcmAudio): Int = (audio.rate * 20 / 1000) * 2

    /** El volumen (RMS) de cada tramo de 20 ms. */
    private fun loudness(audio: PcmAudio): DoubleArray {
        val length = frameBytes(audio)
        return if (length < 2) DoubleArray(0) else DoubleArray(audio.data.size / length) { f -> frameRms(audio.data, f * length, length) }
    }

    private fun frameRms(data: ByteArray, from: Int, length: Int): Double {
        var sum = 0.0
        var n = 0
        var i = from
        while (i + 1 < from + length && i + 1 < data.size) {
            val s = sample(data, i).toDouble()
            sum += s * s
            n++
            i += 2
        }
        return if (n == 0) 0.0 else sqrt(sum / n)
    }

    /** PCM de 16 bits mono a un WAV que Anki reproduce en el celular y en la PC. */
    fun wav(audio: PcmAudio): ByteArray {
        val data = audio.data
        val out = ByteArrayOutputStream(44 + data.size)
        fun int32(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
        fun int16(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte()))
        out.write("RIFF".toByteArray(Charsets.US_ASCII)); int32(36 + data.size)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII)); int32(16)
        int16(1) // PCM
        int16(1) // mono
        int32(audio.rate)
        int32(audio.rate * 2)
        int16(2)
        int16(16)
        out.write("data".toByteArray(Charsets.US_ASCII)); int32(data.size)
        out.write(data)
        return out.toByteArray()
    }
}
