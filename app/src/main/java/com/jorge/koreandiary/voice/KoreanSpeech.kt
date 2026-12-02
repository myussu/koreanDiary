package com.jorge.koreandiary.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Adaptador mínimo de TTS para probar el ciclo de vida (inicio asíncrono/síncrono y `release`) sin Android. */
internal interface TtsHandle {
    fun configureKorean()
    fun speak(text: String)
    fun stop()
    fun shutdown()
}

/**
 * Coordina el ciclo de vida del motor TTS bajo lock:
 * - si `release()` corre antes de que termine `OnInitListener`, el motor recién listo se apaga al instante
 *   y `pendingSay` se limpia en lugar de hablar después de cerrar la pantalla;
 * - soporta tanto `OnInitListener` asíncrono como síncrono dentro del constructor de `TextToSpeech`.
 */
internal class TtsCoordinator(
    private val createEngine: (onInit: (Boolean) -> Unit) -> TtsHandle,
) {
    private val lock = Any()
    private var engine: TtsHandle? = null
    private var initializing = false
    private var ready = false
    private var released = false
    private var pendingSay: String? = null

    fun say(text: String) {
        var readyEngine: TtsHandle? = null
        var shouldCreate = false
        synchronized(lock) {
            if (released) return
            if (ready && engine != null) {
                readyEngine = engine
            } else {
                pendingSay = text
                if (engine == null && !initializing) {
                    initializing = true
                    shouldCreate = true
                }
            }
        }
        readyEngine?.let {
            runCatching { it.speak(text) }
            return
        }
        if (!shouldCreate) return

        var syncInit = false
        var syncSuccess = false
        val created = try {
            createEngine { success ->
                val target: TtsHandle?
                synchronized(lock) {
                    if (engine == null) {
                        // Callback síncrono antes de volver del constructor: se resolverá abajo.
                        syncInit = true
                        syncSuccess = success
                        return@createEngine
                    }
                    target = engine
                }
                finishInit(target, success)
            }
        } catch (_: Throwable) {
            synchronized(lock) {
                initializing = false
                pendingSay = null
            }
            return
        }

        val runSync = synchronized(lock) {
            if (released) {
                initializing = false
                pendingSay = null
                runCatching { created.shutdown() }
                return
            }
            engine = created
            syncInit
        }
        if (runSync) finishInit(created, syncSuccess)
    }

    private fun finishInit(target: TtsHandle?, success: Boolean) {
        var toShutdown: TtsHandle? = null
        var toSpeak: Pair<TtsHandle, String>? = null
        synchronized(lock) {
            initializing = false
            if (released || target == null || target !== engine) {
                if (target != null) toShutdown = target
                ready = false
                pendingSay = null
            } else if (success) {
                ready = true
                val next = pendingSay
                pendingSay = null
                if (next != null) toSpeak = target to next
            } else {
                ready = false
                pendingSay = null
                engine = null
                toShutdown = target
            }
        }
        if (toShutdown != null) {
            runCatching { toShutdown.shutdown() }
            return
        }
        if (target != null && success) {
            runCatching { target.configureKorean() }
            toSpeak?.let { (eng, text) -> runCatching { eng.speak(text) } }
        }
    }

    fun stop() {
        val current = synchronized(lock) {
            pendingSay = null
            engine
        }
        current?.let { runCatching { it.stop() } }
    }

    fun release() {
        val current = synchronized(lock) {
            released = true
            ready = false
            initializing = false
            pendingSay = null
            engine.also { engine = null }
        }
        current?.let { runCatching { it.shutdown() } }
    }
}

/**
 * Reconocimiento de voz y lectura en coreano del propio Android: gratis y sin gastar cuota de
 * Gemini. Se usa para practicar las correcciones en voz alta. Llamar siempre desde el hilo principal.
 */
class KoreanSpeech(private val context: Context) {
    private var recognizer: SpeechRecognizer? = null
    @Volatile private var released = false
    private val tts = TtsCoordinator { onInit ->
        lateinit var androidTts: TextToSpeech
        androidTts = TextToSpeech(context) { status -> onInit(status == TextToSpeech.SUCCESS) }
        object : TtsHandle {
            override fun configureKorean() {
                androidTts.setLanguage(Locale.KOREAN)
                androidTts.setSpeechRate(0.85f)
            }
            override fun speak(text: String) {
                androidTts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "drill")
            }
            override fun stop() {
                androidTts.stop()
            }
            override fun shutdown() {
                androidTts.shutdown()
            }
        }
    }

    fun recognitionAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    /** Escucha una oración. [onResult] recibe las alternativas del reconocedor, la mejor primero. */
    fun listen(
        onPartial: (String) -> Unit,
        onResult: (List<String>) -> Unit,
        onError: (String) -> Unit,
        /** "ko-KR" para practicar; "es-PE" para dictar una pregunta en español. */
        language: String = "ko-KR",
    ) {
        if (released) return
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onError(error: Int) = onError(message(error))
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
            }
            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                if (list.isEmpty()) onError(message(SpeechRecognizer.ERROR_NO_MATCH)) else onResult(list)
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        r.startListening(intent)
    }

    fun stopListening() {
        recognizer?.stopListening()
    }

    /** Aborta el reconocimiento de inmediato y suelta el micrófono sin esperar resultados pendientes. */
    fun cancelListening() {
        recognizer?.cancel()
    }

    /** Lee la oración con la voz coreana del celular, para escucharla antes de repetirla. */
    fun say(text: String) = tts.say(text)

    fun stopSpeaking() = tts.stop()

    fun release() {
        released = true
        recognizer?.destroy()
        recognizer = null
        tts.release()
    }

    private fun message(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH -> "No te entendí. Intenta otra vez."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No escuché nada. Pulsa «Decir» y habla."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Falta el permiso de micrófono."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Sin conexión para reconocer la voz."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "El reconocimiento de voz está ocupado. Intenta en un momento."
        // ERROR_LANGUAGE_NOT_SUPPORTED (12) y ERROR_LANGUAGE_UNAVAILABLE (13), Android 12+.
        12, 13 -> "Tu reconocimiento de voz no tiene coreano: agrégalo en los ajustes de idioma del celular."
        else -> "Error del reconocimiento de voz ($code)."
    }
}
