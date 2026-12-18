package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.ImportedLessons
import com.jorge.koreandiary.desktop.ui.awaitSwingDialog
import com.jorge.koreandiary.ink.InkPoint
import com.jorge.koreandiary.ink.InkScrollState
import com.jorge.koreandiary.ink.InkStroke
import com.jorge.koreandiary.ink.inkContentHeight
import com.jorge.koreandiary.settings.SecretStore
import com.jorge.koreandiary.settings.SettingsStore
import com.jorge.koreandiary.ui.page.renderSheetPng
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.awt.Dialog
import java.awt.GraphicsEnvironment
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JDialog
import javax.swing.SwingUtilities

/** Endurecimiento de escritorio (bloque 4): ajustes/DPAPI (A7), OAuth loopback (A8) y focusList (M10). */
class DesktopHardeningTest {

    @Test
    fun settingsAndSecretsRecoverFromCorruptJsonAndBadCiphertext() {
        val dir = Files.createTempDirectory("kd-desktop-settings").toFile()
        try {
            File(dir, "preferencias-pc.json").writeText("{json roto")
            File(dir, "credenciales-pc.json").writeText("""{"gemini":"!!!no-es-dpapi!!!"}""")

            val settings = SettingsStore(dir)
            assertEquals("3A", settings.state.value.level)
            assertFalse(settings.state.value.aiHandwritingRead)
            assertEquals(1f, settings.state.value.pageZoom, 0.001f)
            settings.update { it.copy(level = "4B", aiHandwritingRead = true, pageZoom = 1.6f) }
            val reloaded = SettingsStore(dir).state.value
            assertEquals("4B", reloaded.level)
            assertTrue(reloaded.aiHandwritingRead)
            assertEquals(1.6f, reloaded.pageZoom, 0.001f)

            val secrets = SecretStore(dir)
            assertNull("Un secreto corrupto no debe crashear con Win32Exception", secrets.get(SecretStore.GEMINI_KEY))
            assertFalse("has() debe reflejar que el secreto no se puede descifrar", secrets.has(SecretStore.GEMINI_KEY))

            if (System.getProperty("os.name").startsWith("Windows")) {
                secrets.put(SecretStore.GEMINI_KEY, "clave-prueba-123")
                assertTrue(secrets.has(SecretStore.GEMINI_KEY))
                assertEquals("clave-prueba-123", SecretStore(dir).get(SecretStore.GEMINI_KEY))
                secrets.put(SecretStore.GEMINI_KEY, null)
                assertFalse(SecretStore(dir).has(SecretStore.GEMINI_KEY))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun importedLessonsReadsFocusListAndFallsBackToLegacyFocus() = runBlocking {
        val dir = Files.createTempDirectory("kd-lessons").toFile()
        try {
            val now = 1_000_000_000_000L
            File(dir, "1").apply {
                mkdirs()
                File(this, "session.json").writeText(
                    """{"createdAt":${now - 1000},"focus":"-다는 것이다","focusList":["-다는 것이다","-다는 점이다",null,"  "]}""",
                )
            }
            File(dir, "2").apply {
                mkdirs()
                File(this, "session.json").writeText(
                    """{"createdAt":${now - 2000},"focus":"-(으)ㄹ까 봐"}""",
                )
            }
            File(dir, "3").apply {
                mkdirs()
                File(this, "session.json").writeText(
                    """{"createdAt":${now - 3000},"directReview":true,"focusList":[],"detectedFocus":["-느라고"]}""",
                )
            }
            val result = ImportedLessons(dir).recentLessonGrammar(now)
            assertEquals(listOf("-다는 것이다", "-다는 점이다", "-(으)ㄹ까 봐", "-느라고"), result)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun oauthReceiveSurvivesPreconnectionsAndChecksInvalidateToken() = runBlocking {
        val dir = Files.createTempDirectory("kd-oauth").toFile()
        try {
            val secrets = SecretStore(dir)
            val auth = WindowsDriveAuthorization(secrets)
            ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
                val port = server.localPort
                val expectedState = "estado-seguro-42"
                val job = async(Dispatchers.IO) { auth.receive(server, expectedState, timeoutMs = 5_000) }
                delay(50)
                // 1) Pre-conexión vacía (Chrome/Edge) cerrada de golpe: no debe abortar el login.
                Socket("127.0.0.1", port).close()
                // 2) Solicitud ajena (p. ej. favicon): debe ignorarse.
                Socket("127.0.0.1", port).use { s ->
                    s.getOutputStream().write("GET /favicon.ico HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
                    s.getOutputStream().flush()
                }
                // 3) Callback real con varias cabeceras y estado válido.
                val response = Socket("127.0.0.1", port).use { s ->
                    s.soTimeout = 2_000
                    s.getOutputStream().write(
                        ("GET /?state=$expectedState&code=codigo-ok HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$port\r\nUser-Agent: Test\r\nAccept: */*\r\n\r\n").toByteArray(),
                    )
                    s.getOutputStream().flush()
                    s.getInputStream().bufferedReader().readText()
                }
                assertEquals("codigo-ok", job.await())
                assertTrue(response.startsWith("HTTP/1.1 200 OK"))
            }

            // Verificar que invalidate() solo limpia si el token coincide con el cacheado.
            val cachedField = WindowsDriveAuthorization::class.java.getDeclaredField("cached").apply { isAccessible = true }
            val expiresField = WindowsDriveAuthorization::class.java.getDeclaredField("expires").apply { isAccessible = true }
            cachedField.set(auth, "token-nuevo")
            expiresField.setLong(auth, System.currentTimeMillis() + 60_000)
            auth.invalidate("token-viejo")
            assertEquals("token-nuevo", auth.token())
            auth.invalidate("token-nuevo")
            assertNull(cachedField.get(auth))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun awaitSwingDialogEvitaReentradaEnFlushCoroutineDispatcher() = runBlocking {
        Assume.assumeFalse("Requiere entorno gráfico para abrir un diálogo modal", GraphicsEnvironment.isHeadless())
        val dispatcherClass = Class.forName("androidx.compose.ui.platform.FlushCoroutineDispatcher")
        val flushMethod = dispatcherClass.getMethod("flush")
        val swingScope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
        val flushDispatcher = dispatcherClass.getConstructor(CoroutineScope::class.java)
            .newInstance(swingScope) as CoroutineDispatcher
        val errors = CopyOnWriteArrayList<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + flushDispatcher + CoroutineExceptionHandler { _, e -> errors.add(e) },
        )
        try {
            val pressCount = AtomicInteger()
            val nestedCount = AtomicInteger()
            val picked = CompletableDeferred<String>()

            // Mismo patrón que un clic en Compose Desktop: primero la corrutina de liberación del clic
            // y en el mismo flush la corrutina que abre el selector de archivos.
            scope.launch { pressCount.incrementAndGet() }
            scope.launch {
                val value = awaitSwingDialog { parent ->
                    val dialog = JDialog(parent, "Prueba modal", Dialog.ModalityType.APPLICATION_MODAL)
                    try {
                        // Mientras el diálogo modal bombea el EDT, Compose encola otro trabajo y llama flush().
                        SwingUtilities.invokeLater {
                            scope.launch { nestedCount.incrementAndGet() }
                            flushMethod.invoke(flushDispatcher)
                            dialog.dispose()
                        }
                        dialog.setSize(120, 80)
                        dialog.isVisible = true
                        "elegido.json"
                    } finally {
                        dialog.dispose()
                    }
                }
                picked.complete(value)
            }

            // Ejecutar el flush inicial en el EDT, igual que ComposeScene antes de dibujar un cuadro.
            SwingUtilities.invokeAndWait { flushMethod.invoke(flushDispatcher) }

            assertEquals("elegido.json", withTimeout(10_000) { picked.await() })
            assertEquals("La continuación del clic solo debe ejecutarse una vez", 1, pressCount.get())
            assertEquals(1, nestedCount.get())
            assertTrue("No debe ocurrir CoroutinesInternalError en FlushCoroutineDispatcher: $errors", errors.isEmpty())

            // Un error dentro del selector debe propagarse al llamador para que finally libere el botón.
            val failure = runCatching {
                awaitSwingDialog<String> { error("selector no disponible") }
            }.exceptionOrNull()
            assertEquals("selector no disponible", failure?.message)
        } finally {
            scope.cancel()
            swingScope.cancel()
        }
    }

    @Test
    fun renderSheetPngGeneraImagenRecortadaConFirmaPng() = runBlocking {
        val strokes = listOf(
            InkStroke(listOf(InkPoint(12f, 24f, 1L), InkPoint(120f, 52f, 2L))),
            InkStroke(listOf(InkPoint(40f, 110f, 3L))),
        )
        val bytes = renderSheetPng(strokes, width = 820, height = 1600, lineHeight = 64f)
        // Cabecera estándar PNG (89 50 4E 47 0D 0A 1A 0A).
        assertTrue("PNG vacío", bytes.size > 64)
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals(0x50.toByte(), bytes[1])
        assertEquals(0x4E.toByte(), bytes[2])
        assertEquals(0x47.toByte(), bytes[3])
        val img = javax.imageio.ImageIO.read(bytes.inputStream())
        assertTrue("Debe incluir margen y ancho de hoja", img.width >= 820)
        assertTrue("Debe recortar renglones vacíos debajo de la tinta (altura=${img.height})", img.height < 400)
    }

    @Test
    fun scrollBeyondContentYAnclaDeZoomFuncionanEnMonitorAlto() {
        val strokes = listOf(InkStroke(listOf(InkPoint(20f, 700f, 1L), InkPoint(120f, 700f, 2L))))
        val lineHeight = 90f
        val viewport = 1300f
        // Con 8 líneas escritas en un monitor alto (1300 px): sin margen extra apenas no hay scroll;
        // con scrollBeyondContent (PC) sí hay recorrido cómodo para subir la línea activa.
        val compact = inkContentHeight(strokes, lineHeight, reviewedLines = 8, viewport = viewport, scrollBeyondContent = false)
        val desktop = inkContentHeight(strokes, lineHeight, reviewedLines = 8, viewport = viewport, scrollBeyondContent = true)
        assertEquals(viewport, compact, 0.01f)
        assertTrue("En PC debe sobrar altura para bajar la hoja (altura=$desktop)", desktop > viewport + lineHeight * 4)

        // Al cambiar de zoom 1.0 -> 1.5 con ancla en y=400, la línea lógica bajo el cursor queda fija.
        val scroll = InkScrollState()
        scroll.maxOffset = 2000f
        scroll.scrollTo(200f)
        val canonicalBefore = (scroll.offset + 400f) / 1.0f
        scroll.keepAnchorOnZoom(oldZoom = 1.0f, newZoom = 1.5f, anchorY = 400f)
        val canonicalAfter = (scroll.offset + 400f) / 1.5f
        assertEquals(canonicalBefore, canonicalAfter, 0.01f)
    }
}
