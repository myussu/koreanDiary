package com.jorge.koreandiary.listen

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

/** Convierte un audio cualquiera (MP3, M4A, WAV, OGG…) a WAV mono, con los decodificadores de Android. */
object AudioDecoder {
    private const val WAIT_US = 10_000L

    suspend fun toWav(context: Context, source: Uri, out: File) {
        val extractor = MediaExtractor()
        try {
            try {
                extractor.setDataSource(context, source, null)
            } catch (e: Exception) {
                throw IOException("No se pudo abrir el audio. Si está en Drive, descárgalo primero al celular.", e)
            }
            val index = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
                ?: throw IOException("Ese archivo no tiene audio.")
            extractor.selectTrack(index)
            val format = extractor.getTrackFormat(index)
            val codec = try {
                MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            } catch (e: Exception) {
                throw IOException("Este celular no puede leer ese formato de audio: prueba con MP3 o M4A.", e)
            }
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                decode(extractor, codec, format, out)
            } catch (e: IllegalStateException) {
                // CodecException y los estados inválidos: el archivo está dañado o no es lo que dice ser.
                throw IOException("No se pudo leer el audio: el archivo puede estar dañado.", e)
            } finally {
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    private suspend fun decode(extractor: MediaExtractor, codec: MediaCodec, format: MediaFormat, out: File) {
        val info = MediaCodec.BufferInfo()
        var output = format
        var writer: MonoWriter? = null
        var ended = false
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!ended) {
                    val i = codec.dequeueInputBuffer(WAIT_US)
                    if (i >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            ended = true
                        } else {
                            codec.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, WAIT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    output = codec.outputFormat
                } else if (o >= 0) {
                    if (info.size > 0) {
                        val buffer = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                        buffer.position(info.offset).limit(info.offset + info.size)
                        val samples = when (output.int(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)) {
                            AudioFormat.ENCODING_PCM_16BIT -> buffer.asShortBuffer().let { b -> ShortArray(b.remaining()).also(b::get) }
                            AudioFormat.ENCODING_PCM_FLOAT -> buffer.asFloatBuffer().let { b ->
                                ShortArray(b.remaining()) { (b.get() * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort() }
                            }
                            else -> throw IOException("Este celular no puede leer ese formato de audio: prueba con MP3 o M4A.")
                        }
                        val target = writer ?: MonoWriter(out, output.int(MediaFormat.KEY_CHANNEL_COUNT, 1).coerceAtLeast(1), output.int(MediaFormat.KEY_SAMPLE_RATE, 44_100)).also { writer = it }
                        target.write(samples)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            if (writer == null) throw IOException("Ese archivo no tiene audio.")
        } finally {
            writer?.close()
        }
    }

    private fun MediaFormat.int(key: String, default: Int) = if (containsKey(key)) getInteger(key) else default
}
