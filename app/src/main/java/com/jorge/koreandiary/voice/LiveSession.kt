package com.jorge.koreandiary.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Lo que la sesión le cuenta a la pantalla. */
sealed interface SessionSignal {
    /** Conexión lista. [resumed] = true si es una reconexión de la misma conversación. */
    data class Connected(val resumed: Boolean) : SessionSignal
    data class Event(val event: LiveEvent) : SessionSignal
    data object Reconnecting : SessionSignal
    /** El servidor rechazó la configuración y se bajó un nivel (ver [LiveConfig.fallback]). */
    data class Fallback(val level: Int, val reason: String) : SessionSignal
    /** Fin definitivo. [reason] trae el código y motivo del cierre para poder diagnosticarlo. */
    data class Closed(val reason: String, val error: Boolean) : SessionSignal
}

/**
 * Una conversación con la Live API de Gemini por WebSocket.
 *
 * - Cada conexión dura ~10 minutos: con el aviso `goAway` (o si se cae) se reconecta sola con el token
 *   de reanudación, sin perder el contexto. Es lo que el playground de AI Studio no hace.
 * - Si el servidor rechaza la configuración antes de empezar, reintenta una vez con la mínima.
 */
class LiveSession(
    private val apiKey: String,
    private val scope: CoroutineScope,
    /** Cliente compartido para los WebSockets; compartirlo evita fugas de hilos y cierres del ejecutor en uso. */
    private val webSocketFactory: WebSocket.Factory = sharedClient,
    private val retryDelayMs: (attempt: Int) -> Long = { 800L * it },
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** Configuración para cada conexión: (token de reanudación, nivel de plan B). */
    private val configFor: (resumeHandle: String?, fallback: Int) -> LiveConfig,
) {
    private val signals = Channel<SessionSignal>(Channel.UNLIMITED)
    val events: Flow<SessionSignal> = signals.receiveAsFlow()

    private val lock = Any()
    @Volatile private var current: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var closedByUser = false
    @Volatile private var finished = false
    @Volatile private var handle: String? = null
    @Volatile private var fallback = 0
    @Volatile private var everConnected = false
    @Volatile private var attempts = 0
    /** Cuándo aceptó el servidor la conexión actual (0 = todavía no). */
    @Volatile private var setupAt = 0L
    /** goAway recibido: se reconecta al terminar el turno de la IA (o antes del corte). */
    @Volatile private var swapPending = false

    fun start() = connect()

    private fun connect() {
        val (resumeHandle, level) = synchronized(lock) {
            if (closedByUser || finished) return
            handle to fallback
        }
        val config = configFor(resumeHandle, level)
        val url = LiveProtocol.ENDPOINT + "?key=" + URLEncoder.encode(apiKey, "UTF-8")
        val request = Request.Builder().url(url).build()
        val setupMessage = LiveProtocol.setup(config)
        synchronized(lock) {
            // Re-verificar bajo lock impide abrir un socket nuevo después de close()/finish().
            if (closedByUser || finished) return
            ready = false
            current = webSocketFactory.newWebSocket(request, Listener(setupMessage))
        }
    }

    /** Envía solo con la conexión lista; mientras reconecta, el audio se descarta. */
    fun send(message: String): Boolean {
        val ws = synchronized(lock) {
            if (!ready || closedByUser || finished) return false
            current
        } ?: return false
        return ws.send(message)
    }

    fun close() {
        val wsToClose: WebSocket?
        val shouldEmit: Boolean
        synchronized(lock) {
            closedByUser = true
            ready = false
            swapPending = false
            wsToClose = current
            current = null
            shouldEmit = !finished
            finished = true
        }
        // Nunca se apaga el ejecutor del cliente compartido: otras reconexiones en vuelo no lanzan RejectedExecutionException.
        wsToClose?.close(1000, "fin")
        if (shouldEmit) emitClosed("Terminaste la sesión.", error = false)
    }

    private fun finish(reason: String, error: Boolean) {
        val wsToCancel: WebSocket?
        synchronized(lock) {
            if (finished) return
            finished = true
            ready = false
            swapPending = false
            wsToCancel = current
            current = null
        }
        wsToCancel?.cancel()
        emitClosed(reason, error)
    }

    private fun emitClosed(reason: String, error: Boolean) {
        signals.trySend(SessionSignal.Closed(reason, error))
        signals.close()
    }

    private fun reconnect(oldSocket: WebSocket?, reason: String, rejected: Boolean = false) {
        var fallbackSignal: SessionSignal.Fallback? = null
        var waitMs: Long? = null
        var shouldFinish = false
        synchronized(lock) {
            if (closedByUser || finished) return
            // El servidor cerró antes de aceptar la sesión: rechazó algo de la configuración. Se baja un nivel.
            if (!everConnected) {
                if (rejected && fallback < 2) {
                    fallback++
                    fallbackSignal = SessionSignal.Fallback(fallback, reason)
                } else {
                    shouldFinish = true
                }
            } else {
                // Los intentos vuelven a cero solo si la conexión que se cayó llegó a durar: si el servidor
                // acepta y corta enseguida una y otra vez (p. ej. sin cuota), se termina en vez de reconectar
                // cada segundo hasta el final de la sesión.
                val connectedAt = setupAt
                if (connectedAt > 0 && nowMs() - connectedAt >= STABLE_MS) attempts = 0
                setupAt = 0
                if (handle == null || attempts >= MAX_ATTEMPTS) {
                    shouldFinish = true
                } else {
                    attempts++
                    waitMs = retryDelayMs(attempts)
                }
            }
        }
        if (shouldFinish) {
            finish(reason, error = true)
            return
        }
        fallbackSignal?.let { signal ->
            signals.trySend(signal)
            scope.launch { connect() }
            return
        }
        val delayMs = waitMs ?: return
        signals.trySend(SessionSignal.Reconnecting)
        scope.launch {
            delay(delayMs)
            if (!closedByUser && !finished) {
                oldSocket?.cancel()
                connect()
            }
        }
    }

    /** Cambia a una conexión nueva (con el token) y cierra la vieja sin que cuente como caída. */
    private fun swap(old: WebSocket) {
        val canSwap = synchronized(lock) {
            if (old !== current || !swapPending || handle == null || closedByUser || finished) false
            else {
                swapPending = false
                true
            }
        }
        if (!canSwap) return
        signals.trySend(SessionSignal.Reconnecting)
        connect()
        old.close(1000, "reconexión")
    }

    private inner class Listener(private val setupMessage: String) : WebSocketListener() {
        private fun isCurrent(ws: WebSocket) = synchronized(lock) { ws === current }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (isCurrent(webSocket)) webSocket.send(setupMessage)
        }

        override fun onMessage(webSocket: WebSocket, text: String) = handle(webSocket, text)

        // La Live API suele mandar el JSON en frames binarios.
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(webSocket, bytes.utf8())

        private fun handle(webSocket: WebSocket, raw: String) {
            if (!isCurrent(webSocket)) return
            for (event in LiveProtocol.parse(raw)) {
                when (event) {
                    LiveEvent.SetupComplete -> {
                        val resumed = synchronized(lock) {
                            if (webSocket !== current || closedByUser || finished) return
                            val wasConnected = everConnected
                            ready = true
                            everConnected = true
                            setupAt = nowMs()
                            wasConnected
                        }
                        signals.trySend(SessionSignal.Connected(resumed))
                    }
                    is LiveEvent.ResumeHandle -> synchronized(lock) {
                        if (webSocket === current) this@LiveSession.handle = event.handle
                    }
                    // Aviso de corte: se reconecta cuando la IA termine de hablar, para no cortarla a media frase,
                    // o 3 s antes del corte si no termina. connect() reemplaza `current` al instante.
                    is LiveEvent.GoAway -> {
                        signals.trySend(SessionSignal.Event(event))
                        val shouldSchedule = synchronized(lock) {
                            if (webSocket !== current || this@LiveSession.handle == null || swapPending || closedByUser || finished) false
                            else {
                                swapPending = true
                                true
                            }
                        }
                        if (shouldSchedule) {
                            val wait = ((event.timeLeftMs ?: 10_000L) - 3_000L).coerceAtLeast(0L)
                            scope.launch {
                                delay(wait)
                                swap(webSocket)
                            }
                        }
                    }
                    LiveEvent.TurnComplete -> {
                        signals.trySend(SessionSignal.Event(event))
                        if (swapPending) swap(webSocket)
                    }
                    else -> signals.trySend(SessionSignal.Event(event))
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            // Se responde con un cierre normal y no con el mismo código: si el servidor cierra sin
            // código llega 1005, que no se puede enviar (OkHttp lanza) y el cierre se veía como
            // «Sin conexión» en vez de como un rechazo.
            runCatching { webSocket.close(1000, null) }
            // Un cierre del servidor antes de aceptar la sesión es un rechazo de la configuración (p. ej. 1007).
            onDrop(webSocket, "Cierre $code${if (reason.isNotBlank()) ": $reason" else ""}", rejected = true)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val detail = when {
                // Respuesta HTTP al conectar: casi siempre la clave o el nombre del modelo.
                response != null -> "El servidor rechazó la conexión (HTTP ${response.code}). Revisa tu clave de Gemini y el modelo de voz."
                else -> "Sin conexión: ${t.message ?: t.javaClass.simpleName}"
            }
            onDrop(webSocket, detail, rejected = false)
        }

        private fun onDrop(webSocket: WebSocket, reason: String, rejected: Boolean) {
            val shouldReconnect = synchronized(lock) {
                if (webSocket !== current) return
                // Soltar `current` al instante garantiza que un segundo callback del mismo socket
                // (p. ej. onClosing 1007 seguido de onFailure por corte TCP) se ignore y no mate el fallback.
                current = null
                ready = false
                swapPending = false
                !closedByUser && !finished
            }
            if (shouldReconnect) reconnect(webSocket, reason, rejected)
        }
    }

    companion object {
        private const val MAX_ATTEMPTS = 3

        /** Una conexión que duró al menos esto cuenta como buena: los intentos vuelven a cero. */
        private const val STABLE_MS = 10_000L

        /** Crea el cliente OkHttp configurado para sesiones de voz en vivo (sin timeout de lectura, ping cada 20 s). */
        fun newHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        private val sharedClient: OkHttpClient by lazy { newHttpClient() }
    }
}
