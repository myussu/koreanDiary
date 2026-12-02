package com.jorge.koreandiary.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class LiveSessionTest {

    private class FakeWebSocket(
        private val req: Request,
        val listener: WebSocketListener,
    ) : WebSocket {
        val sent = CopyOnWriteArrayList<String>()
        @Volatile var closed = false
        @Volatile var cancelled = false

        override fun request(): Request = req
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean {
            sent += text
            return !closed && !cancelled
        }
        override fun send(bytes: ByteString): Boolean = !closed && !cancelled
        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }
        override fun cancel() {
            cancelled = true
        }
    }

    private class FakeFactory : WebSocket.Factory {
        val created = CopyOnWriteArrayList<FakeWebSocket>()
        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            val ws = FakeWebSocket(request, listener)
            created += ws
            return ws
        }
    }

    private fun config(fallback: Int) = LiveConfig(
        model = "gemini-test",
        voice = "Aoede",
        systemInstruction = "hola",
        turnMode = TurnMode.PUSH_TO_TALK,
        silenceMs = 1_500,
        fallback = fallback,
    )

    @Test
    fun cierre1007SeguidoDeFalloTcpNoMataFallback() = runBlocking {
        val factory = FakeFactory()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val fallbacksSeen = mutableListOf<Int>()
        val session = LiveSession(
            apiKey = "clave",
            scope = scope,
            webSocketFactory = factory,
            retryDelayMs = { 0L },
        ) { _, fb ->
            fallbacksSeen += fb
            config(fb)
        }
        val signals = CopyOnWriteArrayList<SessionSignal>()
        val collector = launch(Dispatchers.Unconfined) { session.events.toList(signals) }

        session.start()
        assertEquals(1, factory.created.size)
        val first = factory.created[0]

        // El servidor rechaza la configuración con 1007 y enseguida OkHttp avisa que cayó el TCP.
        first.listener.onClosing(first, 1007, "invalid setup")
        first.listener.onFailure(first, IOException("socket closed"), null)

        // Debe haber bajado a nivel 1 y creado un segundo socket, sin cerrar la sesión por el onFailure tardío.
        assertEquals(listOf(0, 1), fallbacksSeen)
        assertEquals(2, factory.created.size)
        assertTrue(signals.any { it is SessionSignal.Fallback && it.level == 1 })
        assertFalse("onFailure del primer socket no debe cerrar la sesión", signals.any { it is SessionSignal.Closed })

        // El segundo socket acepta la sesión.
        val second = factory.created[1]
        second.listener.onMessage(second, """{"setupComplete":{}}""")
        assertTrue(signals.any { it is SessionSignal.Connected && !it.resumed })
        assertTrue(session.send("""{"ping":1}"""))

        session.close()
        collector.join()
        assertTrue(second.closed)
        assertFalse(session.send("""{"ping":2}"""))
        scope.cancel()
    }

    @Test
    fun closeDuranteReconexionNoAbreNuevoSocketNiFalla() = runBlocking {
        val factory = FakeFactory()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = LiveSession(
            apiKey = "clave",
            scope = scope,
            webSocketFactory = factory,
            retryDelayMs = { 50L },
        ) { _, fb -> config(fb) }
        val signals = CopyOnWriteArrayList<SessionSignal>()
        val collector = launch(Dispatchers.Unconfined) { session.events.toList(signals) }

        session.start()
        val first = factory.created[0]
        first.listener.onMessage(first, """{"setupComplete":{}}""")
        first.listener.onMessage(first, """{"sessionResumptionUpdate":{"resumable":true,"newHandle":"tok-1"}}""")

        // Cae el socket -> programa reconexión tras 50 ms.
        first.listener.onFailure(first, IOException("red caída"), null)
        // El usuario cierra mientras la reconexión espera.
        session.close()
        kotlinx.coroutines.delay(100L)
        collector.join()

        // No debe haberse abierto un segundo socket tras close().
        assertEquals(1, factory.created.size)
        val closed = signals.filterIsInstance<SessionSignal.Closed>()
        assertEquals(1, closed.size)
        assertFalse(closed.single().error)
        scope.cancel()
    }
}
