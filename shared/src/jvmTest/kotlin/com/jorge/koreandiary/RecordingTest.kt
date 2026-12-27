package com.jorge.koreandiary

import com.jorge.koreandiary.listen.MonoWriter
import com.jorge.koreandiary.listen.NarrationAudio
import com.jorge.koreandiary.listen.PcmAudio
import com.jorge.koreandiary.listen.SpeechParts
import com.jorge.koreandiary.listen.Wav
import com.jorge.koreandiary.listen.WavFile
import com.jorge.koreandiary.listen.WavWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Una grabación del libro: leerla del disco, encontrar dónde se habla y cortarla (D-35). */
class RecordingTest {
    @get:Rule val folder = TemporaryFolder()

    /** Voz (un tono) y silencio (un siseo muy bajo) alternados: [ms] empieza por silencio. */
    private fun recording(vararg ms: Int, rate: Int = 24_000): File {
        val file = folder.newFile()
        WavWriter(file, rate).use { w ->
            ms.forEachIndexed { i, length ->
                val pcm = ByteArray(rate * length / 1000 * 2)
                for (k in 0 until pcm.size / 2) {
                    val v = if (i % 2 == 1) (6000 * sin(2 * PI * 220 * k / rate)).toInt() else (k % 7) - 3
                    pcm[2 * k] = v.toByte()
                    pcm[2 * k + 1] = (v shr 8).toByte()
                }
                w.write(pcm)
            }
        }
        return file
    }

    private fun parts(file: File) = SpeechParts.find(WavFile(file).loudness())

    @Test
    fun `lee un WAV con otros bloques antes del audio, como los de Windows`() {
        val plain = recording(100, 300).readBytes()
        val junk = "JUNK".toByteArray() + byteArrayOf(28, 0, 0, 0) + ByteArray(28)
        val file = folder.newFile().apply { writeBytes(plain.copyOfRange(0, 12) + junk + plain.copyOfRange(12, plain.size)) }
        val wav = WavFile(file)
        assertEquals(24_000, wav.rate)
        assertEquals(400, wav.durationMs)
        assertArrayEquals(Wav.parse(plain).data, wav.slice(0, 400).data)
    }

    @Test
    fun `un trozo sale igual que en la grabación y no se pasa de las puntas`() {
        val file = recording(200, 500, 200)
        val all = Wav.parse(file.readBytes()).data
        val wav = WavFile(file)
        assertArrayEquals(all.copyOfRange(4_800 * 2, 7_200 * 2), wav.slice(200, 300).data)
        assertEquals(900, wav.slice(-500, 99_000).durationMs)
        assertEquals(0, wav.slice(5_000, 6_000).data.size)
    }

    @Test
    fun `lo que no es un WAV mono de 16 bits se rechaza`() {
        assertThrows(IOException::class.java) { WavFile(folder.newFile().apply { writeText("no soy audio, soy un texto cualquiera") }) }
        assertThrows(IOException::class.java) { WavFile(folder.newFile()) }
        val stereo = recording(100).readBytes().also { it[22] = 2 }
        assertThrows(IOException::class.java) { WavFile(folder.newFile().apply { writeBytes(stereo) }) }
    }

    @Test
    fun `cada tramo con voz sale entero, con un respiro y sin pisar al siguiente`() {
        val found = parts(recording(500, 900, 600, 1200, 400, 700, 500))
        assertEquals(3, found.size)
        val voices = listOf(500L to 1400L, 2000L to 3200L, 3600L to 4300L)
        found.zip(voices).forEach { (p, v) ->
            assertTrue("$p debe contener $v", p.fromMs <= v.first && p.toMs >= v.second)
            assertTrue("$p deja demasiado silencio", v.first - p.fromMs <= 200 && p.toMs - v.second <= 200)
        }
        found.zipWithNext().forEach { (a, b) -> assertTrue(a.toMs <= b.fromMs) }
    }

    @Test
    fun `una pausa dentro de la oración no la corta`() {
        assertEquals(1, parts(recording(400, 700, 200, 900, 400)).size)
    }

    @Test
    fun `un tramo muy largo se corta en sus pausas cortas`() {
        assertEquals(3, parts(recording(400, 6000, 200, 6000, 200, 6000, 400)).size)
    }

    @Test
    fun `un silencio entero no tiene tramos y un clic no cuenta`() {
        assertEquals(emptyList<SpeechParts.Part>(), parts(recording(3000)))
        assertEquals(1, parts(recording(800, 60, 800, 900, 800)).size)
        assertEquals(emptyList<SpeechParts.Part>(), SpeechParts.find(FloatArray(0)))
    }

    @Test
    fun `los pedidos no pasan del largo ni de la cantidad`() {
        val parts = (0 until 100).map { SpeechParts.Part(it * 10_000L, it * 10_000L + 5_000) }
        val byLength = SpeechParts.batches(parts)
        assertEquals(parts, byLength.flatten())
        assertTrue(byLength.all { b -> b.sumOf { it.lengthMs } <= 180_000 })
        assertTrue(SpeechParts.batches(parts, maxMs = Long.MAX_VALUE, maxParts = 30).all { it.size <= 30 })
        // Uno solo más largo que el límite va igual, en su propio pedido.
        assertEquals(1, SpeechParts.batches(listOf(SpeechParts.Part(0, 400_000))).size)
    }

    @Test
    fun `al decodificar se juntan los canales y se baja la frecuencia sin cambiar la duración`() {
        for (rate in listOf(8_000, 22_050, 24_000, 44_100, 48_000)) {
            val file = folder.newFile()
            val stereo = ShortArray(rate * 2) { i -> if (i % 2 == 0) 2000 else 4000 }
            MonoWriter(file, channels = 2, rate = rate).use { w ->
                // En pedazos de tamaño irregular, como los entrega Android.
                var at = 0
                for (n in generateSequence(0) { it + 1 }) {
                    val size = minOf(2 * (700 + n % 13), stereo.size - at)
                    if (size <= 0) break
                    w.write(stereo.copyOfRange(at, at + size))
                    at += size
                }
            }
            val wav = WavFile(file)
            assertEquals(minOf(rate, 24_000), wav.rate)
            assertTrue("$rate: ${wav.durationMs}", abs(wav.durationMs - 1000) <= 1)
            assertTrue(Wav.parse(file.readBytes()).data.toList().chunked(2).all { (lo, hi) -> (lo.toInt() and 0xFF) or (hi.toInt() shl 8) == 3000 })
        }
    }

    @Test
    fun `bajar la frecuencia conserva la duración y no sube la que ya es menor`() {
        val pcm = PcmAudio(ByteArray(24_000 * 2), 24_000)
        val low = NarrationAudio.downsample(pcm, 16_000)
        assertEquals(16_000, low.rate)
        assertEquals(1000, low.durationMs)
        assertTrue(NarrationAudio.downsample(low, 24_000) === low)
    }
}
