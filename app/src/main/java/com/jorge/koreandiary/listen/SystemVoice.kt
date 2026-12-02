package com.jorge.koreandiary.listen

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Plan B del narrador: la voz coreana del celular (sin conexión y sin cuota). Se sintetiza a un
 * archivo WAV para poder repetir, pausar y cambiar la velocidad igual que con la voz de Gemini.
 */
class SystemVoice(private val context: Context) {
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var released = false
    private val ready = CompletableDeferred<Result<TextToSpeech>>()
    private val pending = ConcurrentHashMap<String, (String?) -> Unit>()

    private suspend fun engine(): TextToSpeech {
        val needsCreate = synchronized(lock) {
            if (released) throw IllegalStateException("La voz del celular ya se cerró.")
            tts == null && !ready.isCompleted
        }
        if (needsCreate) {
            withContext(Dispatchers.Main) {
                if (synchronized(lock) { released || tts != null || ready.isCompleted }) return@withContext
                var syncStatus: Int? = null
                val created = TextToSpeech(context.applicationContext) { status ->
                    val target = synchronized(lock) {
                        if (tts == null) {
                            // Callback síncrono durante el constructor: se resolverá al volver.
                            syncStatus = status
                            return@TextToSpeech
                        }
                        tts
                    }
                    finishInit(target, status)
                }
                val runSync = synchronized(lock) {
                    if (released) {
                        runCatching { created.shutdown() }
                        ready.complete(Result.failure(IllegalStateException("La voz del celular ya se cerró.")))
                        return@withContext
                    }
                    tts = created
                    syncStatus
                }
                if (runSync != null) finishInit(created, runSync)
            }
        }
        return orFail(10_000, "La voz del celular no respondió.") { ready.await() }.getOrThrow()
    }

    private fun finishInit(target: TextToSpeech?, status: Int) {
        val isReleased = synchronized(lock) { released }
        if (isReleased || target == null) {
            if (target != null) runCatching { target.shutdown() }
            ready.complete(Result.failure(IllegalStateException("La voz del celular no está disponible.")))
            return
        }
        val error = when {
            status != TextToSpeech.SUCCESS -> "La voz del celular no está disponible."
            target.setLanguage(Locale.KOREAN).let { it == TextToSpeech.LANG_MISSING_DATA || it == TextToSpeech.LANG_NOT_SUPPORTED } ->
                "Falta la voz coreana del celular: instálala en Ajustes › Texto a voz."
            else -> null
        }
        if (error != null) {
            ready.complete(Result.failure(IllegalStateException(error)))
            return
        }
        target.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                utteranceId?.let { pending.remove(it)?.invoke(null) }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                utteranceId?.let { pending.remove(it)?.invoke("La voz del celular falló.") }
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                utteranceId?.let { pending.remove(it)?.invoke("La voz del celular falló ($errorCode).") }
            }
        })
        ready.complete(Result.success(target))
    }

    /**
     * Un tiempo de espera vencido es un fallo de la voz, no una cancelación de quien llama. Si saliera
     * como cancelación (lo que lanza `withTimeout`), la escucha no se enteraba y quedaba esperando
     * una voz que ya no iba a llegar.
     */
    private suspend fun <T> orFail(ms: Long, problem: String, block: suspend () -> T): T = try {
        withTimeout(ms) { block() }
    } catch (e: TimeoutCancellationException) {
        throw IllegalStateException(problem)
    }

    suspend fun synth(text: String): PcmAudio {
        val engine = engine()
        val file = File(context.cacheDir, "voz_${System.nanoTime()}.wav")
        val id = file.name
        try {
            orFail(60_000, "La voz del celular tardó demasiado.") {
                suspendCancellableCoroutine { cont ->
                    pending[id] = { error ->
                        if (error == null) cont.resume(Unit) else cont.resumeWithException(IllegalStateException(error))
                    }
                    cont.invokeOnCancellation { pending.remove(id) }
                    val result = engine.synthesizeToFile(text, Bundle(), file, id)
                    if (result != TextToSpeech.SUCCESS) {
                        pending.remove(id)
                        cont.resumeWithException(IllegalStateException("La voz del celular no pudo leer el texto."))
                    }
                }
            }
            return withContext(Dispatchers.IO) { Wav.parse(file.readBytes(), defaultRate = 22_050) }
        } finally {
            file.delete()
        }
    }

    fun release() {
        val toClose = synchronized(lock) {
            released = true
            tts.also { tts = null }
        }
        ready.complete(Result.failure(IllegalStateException("La voz del celular ya se cerró.")))
        pending.keys.toList().forEach { id -> pending.remove(id)?.invoke("La voz del celular se cerró.") }
        runCatching { toClose?.shutdown() }
    }
}
