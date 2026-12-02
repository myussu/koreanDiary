package com.jorge.koreandiary.listen

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Reproduce un segmento de la narración. Va en su propio AudioTrack (las respuestas de la IA y los
 * tonos usan otro), así se puede pausar a mitad de frase, hablar con la IA y seguir donde quedó.
 * La velocidad se cambia sin alterar el tono de la voz (PlaybackParams).
 */
class NarrationPlayer(private val scope: CoroutineScope) {
    /** Protege la referencia y cambios de estado de [track] (velocidad, pausa, reemplazo y liberación). */
    private val trackLock = Any()
    private var track: AudioTrack? = null
    private var trackRate = 0
    private var job: Job? = null
    @Volatile private var generation = 0
    @Volatile private var paused = false
    @Volatile private var released = false
    @Volatile var speed: Float = 1f
        private set

    val isPaused get() = paused

    /**
     * Reproduce desde el inicio, tras [delayMs] (para que no se pise con un tono). [onDone] se llama al
     * terminar de sonar (no si se detiene antes).
     */
    fun play(audio: PcmAudio, delayMs: Long = 0, onDone: () -> Unit) {
        if (released) return
        val old = stopAndGetJob()
        val gen = ++generation
        paused = false
        val started = scope.launch(Dispatchers.IO) {
            // El write anterior pudo quedar bloqueado: se espera a que salga y se vacía otra vez.
            old?.join()
            if (delayMs > 0) delay(delayMs)
            if (released || gen != generation) return@launch
            val t = trackFor(audio.rate) ?: return@launch
            synchronized(trackLock) {
                if (released || t !== track) return@launch
                runCatching {
                    t.pause()
                    t.flush()
                }
                applySpeed(t)
                if (!paused) runCatching { t.play() }
            }
            val data = audio.data
            val totalFrames = data.size / 2
            var offset = 0
            var refused = 0
            while (!released && offset < data.size && gen == generation && isActive) {
                val n = t.write(data, offset, minOf(CHUNK, data.size - offset))
                if (n < 0) break
                if (n == 0) {
                    // En pausa el AudioTrack deja de aceptar audio y `write` vuelve con 0. Se espera a
                    // que sigas y se continúa donde quedó: antes aquí se abandonaba el resto del segmento.
                    if (paused) {
                        refused = 0
                        delay(PAUSED_POLL_MS)
                        continue
                    }
                    // Sin estar en pausa y no acepta audio durante medio segundo: se da por perdido.
                    if (++refused > 25) break
                    delay(20)
                    continue
                }
                refused = 0
                offset += n
            }
            // Un poco de silencio al final empuja las últimas muestras fuera del búfer.
            if (!released && gen == generation && isActive) {
                t.write(ByteArray(audio.rate / 5 * 2), 0, audio.rate / 5 * 2)
            }
            // Espera a que suene todo. Si la posición no avanza sin estar en pausa, se da por terminado.
            var last = -1L
            var stalledSince = 0L
            while (!released && gen == generation && isActive) {
                val head = synchronized(trackLock) {
                    if (released || t !== track) return@launch
                    runCatching { t.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
                }
                if (head >= totalFrames) break
                val now = System.currentTimeMillis()
                if (!paused && head == last) {
                    if (stalledSince == 0L) stalledSince = now
                    if (now - stalledSince > 3_000) break
                } else {
                    stalledSince = 0L
                }
                last = head
                // En pausa no hay nada que mirar tan seguido.
                delay(if (paused) PAUSED_POLL_MS else 40)
            }
            if (!released && gen == generation && isActive) onDone()
        }
        synchronized(trackLock) {
            if (released) {
                started.cancel()
            } else {
                job = started
            }
        }
    }

    fun pause() {
        synchronized(trackLock) {
            if (released || job?.isActive != true) return
            paused = true
            runCatching { track?.pause() }
        }
    }

    fun resume() {
        synchronized(trackLock) {
            if (released || !paused) return
            // Primero suena y después deja de contar como pausa: quien escribe el audio espera mientras
            // `paused` sea cierto, y con el orden inverso podía ver el AudioTrack todavía detenido.
            runCatching { track?.play() }
            paused = false
        }
    }

    /** Corta lo que suena y descarta el resto del segmento. */
    fun stop() {
        stopAndGetJob()
    }

    private fun stopAndGetJob(): Job? {
        val previous: Job?
        synchronized(trackLock) {
            generation++
            previous = job
            job = null
            paused = false
            track?.let {
                runCatching {
                    it.pause()
                    it.flush()
                }
            }
        }
        previous?.cancel()
        return previous
    }

    val isPlaying: Boolean get() = synchronized(trackLock) { job?.isActive == true }

    fun setSpeed(value: Float) {
        val clamped = value.coerceIn(0.5f, 1.5f)
        synchronized(trackLock) {
            speed = clamped
            if (!released) track?.let { applySpeed(it) }
        }
    }

    private fun applySpeed(t: AudioTrack) {
        runCatching { t.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f) }
    }

    private fun trackFor(rate: Int): AudioTrack? = synchronized(trackLock) {
        if (released) return null
        track?.let { if (trackRate == rate) return it }
        // Se libera bajo `trackLock` (tras `old?.join()`): así `setSpeed()` en Main nunca toca un AudioTrack liberado.
        track?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate))
            .build()
        track = t
        trackRate = rate
        t
    }

    /**
     * Libera el AudioTrack solo cuando el ciclo de escritura en IO terminó (como `Speaker`):
     * evita el crash nativo por llamar `release()` desde Main mientras `write()` sigue bloqueado.
     */
    fun release() {
        val pending: Job?
        synchronized(trackLock) {
            released = true
            generation++
            paused = false
            pending = job
            job = null
            track?.let {
                runCatching {
                    it.pause()
                    it.flush()
                }
            }
        }
        pending?.cancel()
        if (pending == null || pending.isCompleted) {
            releaseTrackLocked()
        } else {
            pending.invokeOnCompletion { releaseTrackLocked() }
        }
    }

    private fun releaseTrackLocked() {
        synchronized(trackLock) {
            track?.let {
                runCatching { it.stop() }
                runCatching { it.release() }
            }
            track = null
            trackRate = 0
        }
    }

    private companion object {
        const val CHUNK = 9_600

        /** Cada cuánto se mira si terminó la pausa. */
        const val PAUSED_POLL_MS = 100L
    }
}
