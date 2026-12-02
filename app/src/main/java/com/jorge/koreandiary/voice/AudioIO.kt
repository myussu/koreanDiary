package com.jorge.koreandiary.voice

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Micrófono a 16 kHz, mono, PCM de 16 bits (lo que pide la Live API), en trozos de 40 ms.
 * Usa la fuente de "comunicación por voz", que activa la cancelación de eco del celular.
 */
class Microphone(
    /** El micrófono dejó de responder (se llama desde el hilo de lectura). */
    private val onLost: () -> Unit = {},
    private val onChunk: (ByteArray, Int) -> Unit,
) {
    private val lock = Any()
    private var record: AudioRecord? = null
    private var job: Job? = null
    @Volatile private var stopped = false

    /** Llamar solo con el permiso RECORD_AUDIO concedido. */
    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope) {
        synchronized(lock) {
            if (job != null) return
            stopped = false
            val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val r = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, CHUNK_BYTES * 4),
            )
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                r.release()
                throw IllegalStateException("No se pudo abrir el micrófono.")
            }
            val effects = mutableListOf<AudioEffect>()
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.let { it.setEnabled(true); effects += it }
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.let { it.setEnabled(true); effects += it }
            record = r
            r.startRecording()
            job = scope.launch(Dispatchers.IO) {
                val buffer = ByteArray(CHUNK_BYTES)
                while (!stopped && isActive) {
                    val n = r.read(buffer, 0, buffer.size)
                    when {
                        n > 0 -> onChunk(buffer, n)
                        // Un error (p. ej. el sistema reinició el audio) vuelve al instante una y otra vez:
                        // sin cortar aquí, este ciclo dejaba un núcleo del procesador al máximo hasta el
                        // final de la sesión.
                        n < 0 -> {
                            if (!stopped && isActive) onLost()
                            break
                        }
                        else -> delay(10)
                    }
                }
            }.also { reader ->
                // AudioRecord y los AudioEffect se liberan cuando el ciclo de lectura ya terminó (como Speaker):
                // liberarlos desde Main mientras IO sigue dentro de `r.read(...)` podía provocar un crash nativo.
                reader.invokeOnCompletion {
                    runCatching { r.stop() }
                    runCatching { r.release() }
                    effects.forEach { runCatching { it.release() } }
                }
            }
        }
    }

    fun stop() {
        val currentRecord: AudioRecord?
        val currentJob: Job?
        synchronized(lock) {
            stopped = true
            currentRecord = record
            record = null
            currentJob = job
            job = null
        }
        // `stop()` desbloquea un `read()` en curso; `invokeOnCompletion` hace `release()` al salir del ciclo.
        runCatching { currentRecord?.stop() }
        currentJob?.cancel()
    }

    companion object {
        const val RATE = 16_000
        /** 40 ms de audio: 16 000 muestras/s × 2 bytes × 0,04 s. */
        const val CHUNK_BYTES = 1_280
    }
}

/** Parlante a 24 kHz (lo que devuelve la Live API). Se puede vaciar al instante si interrumpes a la IA. */
class Speaker(scope: CoroutineScope) {
    private sealed interface Op {
        class Chunk(val gen: Int, val pcm: ByteArray) : Op
        class Flush(val gen: Int) : Op
    }

    private val track: AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setSampleRate(RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
        )
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE))
        .build()

    private val queue = Channel<Op>(Channel.UNLIMITED)
    /** Protege estado de [track] y [framesWritten] sin mantenerse tomado durante el `track.write(...)` bloqueante. */
    private val trackLock = Any()
    private var framesWritten = 0L
    private val generation = AtomicInteger(0)
    @Volatile private var released = false

    private val job = scope.launch(Dispatchers.IO) {
        synchronized(trackLock) { if (!released) runCatching { track.play() } }
        for (op in queue) {
            if (released) break
            when (op) {
                is Op.Flush -> {
                    // Se reanuda y resetea el contador solo cuando ya salió cualquier `write` de la generación previa,
                    // manteniendo `framesWritten` alineado con `playbackHeadPosition`.
                    synchronized(trackLock) {
                        if (!released && op.gen == generation.get()) {
                            runCatching {
                                track.pause()
                                track.flush()
                                framesWritten = 0L
                                track.play()
                            }
                        }
                    }
                }
                is Op.Chunk -> {
                    val gen = op.gen
                    if (gen != generation.get()) continue
                    var offset = 0
                    while (!released && offset < op.pcm.size && gen == generation.get()) {
                        val n = track.write(op.pcm, offset, op.pcm.size - offset)
                        if (n <= 0) break
                        offset += n
                    }
                    if (offset > 0) {
                        synchronized(trackLock) {
                            if (!released && gen == generation.get()) framesWritten += offset / 2
                        }
                    }
                }
            }
        }
    }.also { writer ->
        // El AudioTrack se libera cuando este ciclo ya terminó, nunca mientras escribe: liberarlo desde
        // otro hilo a mitad de un `write` podía cerrar la app al pulsar «Terminar» con la IA hablando.
        // Corre también si el ciclo se cancela antes de empezar o si se cancela su alcance.
        writer.invokeOnCompletion {
            synchronized(trackLock) {
                released = true
                runCatching { track.stop() }
                runCatching { track.release() }
            }
        }
    }

    fun play(pcm: ByteArray) {
        if (released) return
        queue.trySend(Op.Chunk(generation.get(), pcm))
    }

    /** Corta lo que la IA estaba diciendo (la interrumpiste o empezaste a hablar). */
    fun flush() {
        if (released) return
        val gen = generation.incrementAndGet()
        while (queue.tryReceive().isSuccess) {}
        // Pausa y vacía de inmediato para desbloquear un `write` en curso; el escritor reanuda y resetea `framesWritten`.
        synchronized(trackLock) {
            if (!released) {
                runCatching {
                    track.pause()
                    track.flush()
                    framesWritten = 0L
                }
            }
        }
        queue.trySend(Op.Flush(gen))
    }

    /** Milisegundos de audio que faltan por sonar: > 0 mientras la IA habla. */
    fun pendingMs(): Long = synchronized(trackLock) {
        if (released) return 0L
        val played = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
        val queued = (framesWritten - played).coerceAtLeast(0)
        queued * 1000 / RATE
    }

    fun release() {
        val wasReleased = synchronized(trackLock) {
            val prev = released
            released = true
            generation.incrementAndGet()
            // Corta lo que suena y saca al ciclo de un `write` que esté esperando sitio; el ciclo termina
            // solo y entonces se libera el AudioTrack (ver `job`).
            if (!prev) {
                runCatching {
                    track.pause()
                    track.flush()
                }
            }
            prev
        }
        if (wasReleased) return
        while (queue.tryReceive().isSuccess) {}
        queue.close()
        job.cancel()
    }

    companion object {
        const val RATE = 24_000
    }
}
