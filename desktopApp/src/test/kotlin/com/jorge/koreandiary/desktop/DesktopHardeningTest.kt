package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.ImportedLessons
import com.jorge.koreandiary.settings.SecretStore
import com.jorge.koreandiary.settings.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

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
            settings.update { it.copy(level = "4B") }
            assertEquals("4B", SettingsStore(dir).state.value.level)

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
            val result = ImportedLessons(dir).recentLessonGrammar(now)
            assertEquals(listOf("-다는 것이다", "-다는 점이다", "-(으)ㄹ까 봐"), result)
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
}
