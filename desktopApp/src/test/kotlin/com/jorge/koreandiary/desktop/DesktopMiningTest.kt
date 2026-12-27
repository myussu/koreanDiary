package com.jorge.koreandiary.desktop

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.AudioSource
import com.jorge.koreandiary.desktop.ui.DiaryApp
import com.jorge.koreandiary.desktop.ui.KoreanDiaryTheme
import com.jorge.koreandiary.listen.WavFile
import com.jorge.koreandiary.ui.AddSentencesScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO
import kotlin.time.Duration.Companion.minutes

/**
 * D-35: «Buscar con IA» y «Agregar oraciones», con la IA de respuestas fijas. Nunca se pulsa «Enviar»: esta app habla con el
 * Anki de la PC, y si está abierto sería el de verdad (el envío se prueba en [AnkiConnectClientTest] con uno de mentira).
 */
@OptIn(ExperimentalTestApi::class)
class DesktopMiningTest {

    /** Los Windows de servidor (como el de GitHub Actions) pueden venir sin los códecs. */
    private val converts = File(System.getenv("SystemRoot").orEmpty(), "System32/mfplat.dll").isFile

    @Before
    fun clean() {
        check(!System.getProperty("koreandiary.dataDir").isNullOrBlank()) {
            "Falta -Dkoreandiary.dataDir: este test borra su carpeta de datos y no debe tocar la de verdad. Córrelo con Gradle (:desktopApp:test)."
        }
        DesktopPaths.dataDir.listFiles()?.forEach { it.deleteRecursively() }
        DesktopPaths.dataDir.mkdirs()
        // Sin red: respuestas fijas.
        File(DesktopPaths.dataDir, "preferencias-pc.json").writeText("""{"fixedAi":true}""")
    }

    /** La gramática que el diccionario no explica se busca, se rellena y se guarda con sus páginas. */
    @Test
    fun buscarConIaRellenaLaGramaticaYNoPisaLoEscrito() = uiTest {
        setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
        waitForText("Estudio")
        onNodeWithText("Estudio").performClick()
        waitForText("Gramática (0)")
        onNodeWithText("Gramática (0)").performClick()
        waitForText("+ Agregar")
        onNodeWithText("+ Agregar").performClick()
        waitForText("Agregar gramática")
        onAllNodesWithTag("editor_gramatica_buscar").assertCountEquals(0)
        onNodeWithTag("editor_gramatica_patron").performTextInput("V-기는 하지만")
        waitForTag("editor_gramatica_buscar")
        onNodeWithTag("editor_gramatica_buscar").performScrollTo().performClick()
        waitForTag("editor_gramatica_encontrado")
        waitForText("Ojo: Aviso fijo de la versión de prueba.")
        waitForTag("explicacion_fuentes")
        onNodeWithTag("editor_gramatica_encontrado").performScrollTo()
        screenshot("gramatica-buscar-con-ia")
        // Lo vacío se llenó: ya no hay otro significado que ofrecer.
        onAllNodesWithText("Usar este significado").assertCountEquals(0)

        // Con un significado tuyo, el de la IA solo se ofrece.
        onNode(hasSetTextAction() and hasText("significado de prueba")).performScrollTo().performTextReplacement("aunque sí")
        waitForText("Usar este significado")
        onNodeWithText("aunque sí").assertExists()
        onNodeWithTag("editor_gramatica_guardar").performClick()
        waitForText("Gramática (1)")
        waitForText("V-기는 하지만")
        onAllNodesWithText("V-기는 하지만")[0].performClick()
        waitForText("Diccionario / Explicar")
        onNodeWithText("Diccionario / Explicar").performScrollTo().performClick()
        waitForTag("explicacion_fuentes")
        onAllNodesWithText("Buscar con IA").assertCountEquals(0)
        screenshot("gramatica-ficha-con-fuentes")
    }

    @Test
    fun desdeEstudioSeAgreganOracionesAMano() = uiTest {
        setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
        waitForText("Estudio")
        onNodeWithText("Estudio").performClick()
        waitForText("+ Agregar")
        onNodeWithText("+ Agregar").performClick()
        waitForText("¿Qué quieres agregar?")
        screenshot("agregar-que")
        onNodeWithTag("estudio_agregar_oracion").performClick()
        waitForText("Agregar oraciones")

        // A mano: la oración entra tal cual y lo demás se escribe con «Editar».
        onNodeWithTag("oraciones_texto").performTextInput("여행을 준비하다 보면 시간이 금방 가요.")
        onNodeWithTag("oraciones_sin_ia").performClick()
        waitForText("Oraciones (1)")
        waitForText("Sin traducción todavía.")
        onNodeWithText("Editar").performScrollTo().performClick()
        waitForText("Editar oración")
        onNodeWithTag("oracion_editar_ingles").performTextInput("Time flies when you prepare a trip.")
        screenshot("oraciones-editar")
        onNodeWithTag("oracion_editar_guardar").performClick()
        waitForText("Time flies when you prepare a trip.")
        onAllNodesWithTag("oraciones_completar").assertCountEquals(0)

        // Con IA: traducida, con su gramática y con el aviso de un posible error.
        onNodeWithTag("oraciones_texto").performScrollTo().performTextInput("어제 친구을 만났어요.")
        onNodeWithTag("oraciones_leer").performClick()
        waitForText("Oraciones (2)")
        waitForText("Posible error: Sería «친구를».")
        waitForText("-아/어요: gramática de prueba")
        screenshot("oraciones-texto")

        // Salir y volver no borra lo preparado.
        onNodeWithText("‹ Volver").performScrollTo().performClick()
        waitForText("+ Agregar")
        onNodeWithText("+ Agregar").performClick()
        waitForText("¿Qué quieres agregar?")
        onNodeWithTag("estudio_agregar_oracion").performClick()
        waitForText("Oraciones (2)")
    }

    /** Un MP3 de verdad (cuatro turnos, seis oraciones): Windows lo convierte, se parte por las pausas y cada oración lleva su trozo. */
    @Test
    fun deUnAudioSalenLasOracionesConSuTrozo() {
        assumeTrue("Usa el convertidor de Windows", converts)
        val mp3 = File(DesktopPaths.dataDir, "대화 1.mp3").apply { writeBytes(audio()) }
        val container = AppContainer(openDatabase())
        val miner = container.miner
        try {
            uiTest {
                setContent {
                    KoreanDiaryTheme(true) { Box(Modifier.width(900.dp).height(1500.dp)) { AddSentencesScreen(container, "Workbook 4A · unidad 5") {} } }
                }
                waitForText("Agregar oraciones")
                onNodeWithTag("oraciones_modo_AUDIO").performClick()
                waitForText("Elegir audio")
                miner.loadRecording(AudioSource(mp3.name) { WindowsAudioDecoder.toWav(mp3, it) })
                waitForText("대화 1.mp3", substring = true)
                assertEquals(6, miner.state.value.recording?.parts?.size)
                screenshot("oraciones-audio")

                onNodeWithTag("oraciones_leer").performClick()
                waitForText("Oraciones (6)")
                waitForText("이것은 6 번 문장이에요.")
                onNodeWithText("leído completo", substring = true).assertExists()
                onAllNodesWithTag("oraciones_leer").assertCountEquals(0)
                assertTrue(miner.state.value.items.all { it.original && it.source == "Workbook 4A · unidad 5" })
                screenshot("oraciones-audio-leidas")

                // Una con la voz de Gemini y las demás con el audio original.
                onAllNodesWithText("Con el audio original")[0].performScrollTo().performClick()
                waitForText("Con la voz de Gemini")
                assertEquals(listOf(false, true, true, true, true, true), miner.state.value.items.map { it.original })
                // Mover el inicio cambia solo ese trozo.
                val before = miner.state.value.items[1].clip!!.range
                onAllNodesWithText("+")[0].performScrollTo().performClick()
                waitUntil(timeoutMillis = 5_000) { miner.state.value.items[1].clip!!.range.fromMs == before.fromMs + 200 }
                assertEquals(before.toMs, miner.state.value.items[1].clip!!.range.toMs)
            }

            // Si el siguiente audio no se puede leer, se sigue con este.
            val recording = miner.state.value.recording!!
            miner.loadRecording(AudioSource("falso.mp3") { WindowsAudioDecoder.toWav(File(DesktopPaths.dataDir, "falso.mp3").apply { writeText("no es audio") }, it) })
            waitIdle(container)
            assertTrue(miner.state.value.error, miner.state.value.error!!.contains("Windows no pudo leer «falso.mp3»"))
            assertEquals(recording, miner.state.value.recording)
            assertTrue(recording.wav.file.isFile)

            // El trozo queda en un WAV corto, listo para la tarjeta.
            val item = miner.state.value.items[1]
            val card = runBlocking { miner.withClip(item, com.jorge.koreandiary.anki.SentenceCard(item.sentence)) }
            val clip = WavFile(card.clip!!)
            assertTrue("${clip.durationMs} ms", kotlin.math.abs(clip.durationMs - item.clip!!.range.lengthMs) < 50)
            assertNull(runBlocking { miner.withClip(miner.state.value.items[0], com.jorge.koreandiary.anki.SentenceCard("x")) }.clip)
        } finally {
            runBlocking { container.close() }
        }
    }

    /** Sin IA: los trozos se eligen a mano y no se puede mandar ninguno sin su oración. */
    @Test
    fun losTrozosTambienSeEligenSinIa() {
        assumeTrue("Usa el convertidor de Windows", converts)
        val mp3 = File(DesktopPaths.dataDir, "dialogo.mp3").apply { writeBytes(audio()) }
        val container = AppContainer(openDatabase())
        try {
            uiTest {
                setContent { KoreanDiaryTheme(false) { AddSentencesScreen(container, "") {} } }
                onNodeWithTag("oraciones_modo_AUDIO").performClick()
                container.miner.loadRecording(AudioSource(mp3.name) { WindowsAudioDecoder.toWav(mp3, it) })
                waitForTag("oraciones_trozos")
                onNodeWithTag("oraciones_trozos").performClick()
                waitForText("Oraciones (6)")
                onAllNodesWithText("Escucha el trozo y escribe la oración con «Editar».").assertCountEquals(6)
                onNodeWithTag("oraciones_enviar").assertIsNotEnabled()
                onAllNodesWithText("Editar")[0].performScrollTo().performClick()
                waitForTag("oracion_editar_coreano")
                onNodeWithTag("oracion_editar_guardar").assertIsNotEnabled()
                onNodeWithTag("oracion_editar_coreano").performTextInput("여행을 준비하다 보면 시간이 금방 가요.")
                onNodeWithTag("oracion_editar_guardar").performClick()
                waitForText("Completar con IA (1)")
                assertTrue(container.miner.state.value.items[0].checked)
                screenshot("oraciones-trozos")
                onNodeWithTag("oraciones_completar").performScrollTo().performClick()
                waitForText("Test translation 1.")
                onNodeWithTag("oraciones_enviar").assertTextContains("Enviar", substring = true)
            }
        } finally {
            runBlocking { container.close() }
        }
    }

    @Test
    fun unArchivoQueNoEsAudioSeDiceConClaridad() {
        assumeTrue("Usa el convertidor de Windows", converts)
        val fake = File(DesktopPaths.dataDir, "falso.mp3").apply { writeText("no es audio") }
        val e = assertThrows(IOException::class.java) { runBlocking { WindowsAudioDecoder.toWav(fake, File(DesktopPaths.dataDir, "sale.wav")) } }
        assertTrue(e.message, e.message!!.contains("MP3, M4A o WAV"))
    }

    /** La foto de un celular viene acostada, con el giro en su EXIF. */
    @Test
    fun laFotoSeEnderezaYSeAchica() {
        val image = BufferedImage(3200, 1600, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply { color = Color.RED; fillRect(0, 0, 1600, 1600); dispose() }
        val jpeg = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
        // EXIF con orientación 6: un cuarto de vuelta a la derecha.
        val exif = byteArrayOf(
            0xFF.toByte(), 0xE1.toByte(), 0, 34, 'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0,
            'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0,
        )
        val file = File(DesktopPaths.dataDir, "foto.jpg").apply { writeBytes(jpeg.copyOfRange(0, 2) + exif + jpeg.copyOfRange(2, jpeg.size)) }
        val read = PhotoFile.read(file)
        val out = ImageIO.read(read.bytes.inputStream())
        assertEquals("image/jpeg", read.mime)
        assertEquals(800 to 1600, out.width to out.height)
        // El rojo estaba a la izquierda: girada, queda arriba.
        fun red(y: Int) = Color(out.getRGB(400, y)).let { it.red > 200 && it.green < 80 }
        assertTrue(red(200))
        assertFalse(red(1400))
        assertEquals(0, PhotoFile.quarterTurns(jpeg))
        assertThrows(IOException::class.java) { PhotoFile.read(File(DesktopPaths.dataDir, "no.jpg").apply { writeText("no es foto") }) }
    }

    // ─── Ayudas ───

    private fun audio(): ByteArray = javaClass.getResourceAsStream("/audio/dialogo.mp3")!!.use { it.readBytes() }

    private fun waitIdle(container: AppContainer) {
        repeat(200) {
            if (container.miner.state.value.working == null) return
            Thread.sleep(100)
        }
        error("Sigue trabajando")
    }

    private fun uiTest(block: suspend ComposeUiTest.() -> Unit) = runComposeUiTest(testTimeout = 4.minutes) { block() }

    private fun ComposeUiTest.waitForText(label: String, substring: Boolean = false) = waitUntil(timeoutMillis = 20_000) {
        mainClock.advanceTimeBy(32)
        onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }

    private fun ComposeUiTest.waitForTag(tag: String) = waitUntil(timeoutMillis = 20_000) {
        mainClock.advanceTimeBy(32)
        onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun ComposeUiTest.screenshot(name: String) {
        val dir = File(System.getProperty("koreandiary.screens") ?: "build/screens").apply { mkdirs() }
        onAllNodes(isRoot()).let { roots ->
            val count = roots.fetchSemanticsNodes().size
            ImageIO.write(roots[count - 1].captureToImage().toAwtImage(), "png", File(dir, "$name.png"))
        }
    }
}
