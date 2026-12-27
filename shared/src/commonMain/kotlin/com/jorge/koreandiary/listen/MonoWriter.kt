package com.jorge.koreandiary.listen

import java.io.Closeable
import java.io.File

/**
 * Guarda como WAV mono el audio que va saliendo de un decodificador, de a pedazos: junta los canales y baja la frecuencia a
 * [MAX_RATE], que para una voz sobra. Un audio de diez minutos ocupa 29 MB en vez de 100.
 */
class MonoWriter(file: File, private val channels: Int, private val rate: Int) : Closeable {
    private val outRate = minOf(rate, MAX_RATE)
    private val out = WavWriter(file, outRate)
    private var read = 0L
    private var written = 0L
    private var sum = 0L
    private var count = 0

    /** [samples]: muestras de 16 bits con los canales intercalados; [length], cuántas valen (cuadros completos). */
    fun write(samples: ShortArray, length: Int = samples.size) {
        val bytes = java.io.ByteArrayOutputStream(length * 2 / channels)
        for (i in 0 until length / channels) {
            var frame = 0
            for (c in 0 until channels) frame += samples[i * channels + c]
            sum += frame / channels
            count++
            read++
            // Lista cuando ya entró todo el audio que le toca a esa muestra de salida.
            if (read * outRate >= (written + 1) * rate) {
                val v = (sum / count).toInt()
                bytes.write(v)
                bytes.write(v shr 8)
                written++
                sum = 0
                count = 0
            }
        }
        out.write(bytes.toByteArray())
    }

    override fun close() = out.close()

    companion object {
        const val MAX_RATE = 24_000
    }
}
