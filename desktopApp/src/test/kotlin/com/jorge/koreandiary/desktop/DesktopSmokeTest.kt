package com.jorge.koreandiary.desktop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.jorge.koreandiary.ink.HandwritingRecognizer
import com.jorge.koreandiary.settings.SettingsStore
import com.jorge.koreandiary.data.db.PageKind
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasTestTag
import com.jorge.koreandiary.data.db.EventKind
import com.jorge.koreandiary.data.db.PendingWord
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.progress.VocabTest
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.ComposeUiTest
import kotlin.time.Duration.Companion.minutes
import com.jorge.koreandiary.backup.BackupException
import com.jorge.koreandiary.backup.BackupFormat
import com.jorge.koreandiary.backup.BackupManifest
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.DiaryEntry
import com.jorge.koreandiary.data.db.DiaryPage
import com.jorge.koreandiary.data.db.PageInk
import com.jorge.koreandiary.data.db.PageStatus
import com.jorge.koreandiary.desktop.ui.DiaryApp
import com.jorge.koreandiary.desktop.ui.KoreanDiaryTheme
import com.jorge.koreandiary.features.Features
import com.jorge.koreandiary.features.Platform
import com.jorge.koreandiary.ink.InkPoint
import com.jorge.koreandiary.ink.InkSerializer
import com.jorge.koreandiary.ink.InkStroke
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.awt.EventQueue
import java.awt.Toolkit
import java.awt.AWTEvent
import java.awt.event.AWTEventListener
import java.awt.event.WindowEvent
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import javax.swing.JDialog
import javax.swing.JFileChooser
import kotlin.math.cos
import kotlin.math.sin

/**
 * Prueba de humo en la JVM de escritorio (en Actions corre en Windows): la base compartida abre
 * con el SQLite nativo, la copia del celular se importa y la ventana muestra la página. Deja
 * capturas en build/screens para revisarlas a ojo.
 */
@OptIn(ExperimentalTestApi::class)
class DesktopSmokeTest {

    private val text = "오늘은 친구를 만났어요"

    @Before
    fun clean() {
        // Solo la carpeta de prueba que pone Gradle (desktopApp/build.gradle.kts). Sin esa propiedad,
        // `dataDir` es la carpeta de verdad (%APPDATA%\KoreanDiary): correr el test desde el IDE la borraba.
        check(!System.getProperty("koreandiary.dataDir").isNullOrBlank()) {
            "Falta -Dkoreandiary.dataDir: este test borra su carpeta de datos y no debe tocar la de verdad. Córrelo con Gradle (:desktopApp:test)."
        }
        DesktopPaths.dataDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    @Test
    fun importaLaCopiaDelCelular() {
        val phoneDb = File(DesktopPaths.dataDir, "celular/${AppDatabase.FILE_NAME}").apply { parentFile.mkdirs() }
        seed(phoneDb)
        val zip = File(DesktopPaths.dataDir, "copia.zip")
        val settings = BackupFormat.encodeSettings(mapOf("level" to "2B", "profile" to "Lima", "lineRatio" to 0.14f, "grammarLevels" to "base,2B"))
        writeBackup(zip, phoneDb, mapOf("files/workbook/s1/session.json" to "{}", BackupFormat.SETTINGS to settings.toString()))

        val result = BackupImporter.prepare(zip)
        assertEquals(1, result.pages)
        BackupImporter.apply()

        val db = openDatabase()
        try {
            runBlocking {
                assertEquals(1, db.diaryDao().pageCount())
                assertEquals(text, db.diaryDao().page(1)?.confirmedText)
            }
        } finally {
            db.close()
        }
        val prefs = SettingsStore().state.value
        assertEquals("2B", prefs.level)
        assertEquals("base,2B", prefs.grammarLevels)
        assertEquals(0.14f, prefs.lineRatio, 0.0001f)
        assertTrue(File(DesktopPaths.files, "workbook/s1/session.json").isFile)
        assertTrue("La carpeta de preparación queda limpia", !DesktopPaths.staging.exists())
    }

    @Test
    fun rechazaUnZipQueNoEsCopia() {
        val zip = File(DesktopPaths.dataDir, "otro.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("hola.txt"))
            z.write("hola".toByteArray())
            z.closeEntry()
        }
        try {
            BackupImporter.prepare(zip)
            fail("Debió rechazar el archivo")
        } catch (e: BackupException) {
            assertTrue(e.message!!.contains("no es una copia"))
        }
    }

    @Test
    fun ajustesOfreceConectarDriveEnUnaPcNueva() = uiTest {
        setContent { KoreanDiaryTheme(false) { DiaryApp(chooseZip = { null }) } }
        onNodeWithText("Ajustes").performClick()
        onNodeWithText("Conectar con Google").assertExists()
        onNodeWithText("Sincronización con Google Drive").assertExists()
        screenshot("sincronizacion-drive")
    }

    @Test
    fun conectarDrivePermiteCancelarYVolverAElegirUnArchivo() {
        val invalid = File(DesktopPaths.dataDir, "cliente-web.json").apply { writeText("""{"web":{}}""") }
        val opened = AtomicInteger()
        // Solo responde al selector abierto por esta prueba, dentro de su propio proceso.
        val listener = AWTEventListener { event ->
            if (event.id != WindowEvent.WINDOW_OPENED) return@AWTEventListener
            val dialog = (event as WindowEvent).window as? JDialog ?: return@AWTEventListener
            if (dialog.title != "Elige el cliente OAuth de escritorio de Google") return@AWTEventListener
            val chooser = dialog.contentPane.components.filterIsInstance<JFileChooser>().single()
            val attempt = opened.incrementAndGet()
            EventQueue.invokeLater {
                if (attempt == 1) chooser.cancelSelection() else {
                    chooser.selectedFile = invalid
                    chooser.approveSelection()
                }
            }
        }
        val toolkit = Toolkit.getDefaultToolkit()
        toolkit.addAWTEventListener(listener, AWTEvent.WINDOW_EVENT_MASK)
        try {
            uiTest {
                setContent { KoreanDiaryTheme(false) { DiaryApp(chooseZip = { null }) } }
                onNodeWithText("Ajustes").performClick()
                repeat(2) { before ->
                    waitForText("Conectar con Google")
                    onNodeWithText("Conectar con Google").performMouseInput { click() }
                    waitUntil(timeoutMillis = 15_000) { opened.get() > before }
                }
                waitForText("Ese JSON debe ser de tipo «Aplicación de escritorio».")
                onNodeWithText("‹ Volver").performClick()
                waitForText("Nueva página")
            }
        } finally {
            toolkit.removeAWTEventListener(listener)
        }
    }

    @Test
    fun ventanaConUnaPagina() {
        seed(DesktopPaths.database)
        for (dark in listOf(false, true)) {
            uiTest {
                setContent { KoreanDiaryTheme(dark = dark) { DiaryApp(chooseZip = { null }) } }
                waitUntil(timeoutMillis = 15_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
                onAllNodesWithText(text)[0].performClick()
                // Al abrirla, el texto aparece también en el detalle.
                waitUntil(timeoutMillis = 15_000) { onAllNodesWithText(text).fetchSemanticsNodes().size >= 2 }
                waitForIdle()
                screenshot(if (dark) "diario-oscuro" else "diario-claro")
            }
        }
    }

    /** «?» abre la lista compartida con el celular; el buscador filtra y lo que es solo celular sale marcado. */
    @Test
    fun listaDeFunciones() {
        for (dark in listOf(false, true)) {
            uiTest {
                setContent { KoreanDiaryTheme(dark = dark) { DiaryApp(chooseZip = { null }) } }
                onNodeWithContentDescription("Qué puede hacer la app").performClick()
                waitUntil(timeoutMillis = 15_000) { onAllNodesWithText("Qué puede hacer la app").fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText("En la PC funcionan ${Features.countOn(Platform.DESKTOP)} de ${Features.total}", substring = true).assertExists()
                waitForIdle()
                screenshot(if (dark) "funciones-oscuro" else "funciones-claro")
                if (dark) return@uiTest

                onNode(hasSetTextAction()).performTextInput("escenas racha")
                waitUntil(timeoutMillis = 15_000) { onAllNodesWithText("ESCENAS").fetchSemanticsNodes().isNotEmpty() }
                waitUntil(timeoutMillis = 15_000) { onAllNodesWithText("DIARIO").fetchSemanticsNodes().isEmpty() }
                // El campo también contiene «racha»: se busca la línea por su texto propio.
                onNodeWithText("Cuenta para la racha", substring = true).assertExists()
                assertTrue(onAllNodesWithText("solo en celular").fetchSemanticsNodes().isEmpty())
                waitForIdle()
                screenshot("funciones-busqueda")

                onNode(hasSetTextAction()).performTextClearance()
                onNode(hasSetTextAction()).performTextInput("teletransportar")
                waitUntil(timeoutMillis = 15_000) {
                    onAllNodesWithText("todavía no existe", substring = true).fetchSemanticsNodes().isNotEmpty()
                }
            }
        }
    }

    @Test
    fun escribeUnaPaginaYReabreLaTinta() {
        uiTest {
            mainClock.autoAdvance = false
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
            onNodeWithText("Nueva página").performClick()
            waitForText("Teclado")
            onNodeWithTag("hoja").performTouchInput { swipe(Offset(30f, 35f), Offset(140f, 60f), 200) }
            onNodeWithText("Deshacer").performClick()
            onNodeWithText("Rehacer").performClick()
            mainClock.advanceTimeBy(600)
            onNodeWithText("‹ Diario").performClick()
            waitForText("Sin texto todavía")
            onNodeWithText("Sin texto todavía").performClick()
            waitForText("Abrir página")
            onNodeWithText("Abrir página").performClick()
            waitForText("Teclado")
            onNodeWithText("Teclado").performClick()
            waitForText("Escribir con el teclado")
            onNode(hasSetTextAction()).performTextInput(text)
            waitForText("Guardar borrador")
            onNodeWithText("Guardar borrador").performClick()
            waitUntil(timeoutMillis = 15_000) {
                mainClock.advanceTimeBy(32)
                onAllNodesWithText("Escribir con el teclado").fetchSemanticsNodes().isEmpty()
            }
            mainClock.advanceTimeBy(600)
            onNodeWithText("‹ Diario").performClick()
            waitForText(text)
        }
        val db = openDatabase()
        try {
            runBlocking {
                assertEquals(text, db.diaryDao().page(1)?.confirmedText)
                assertTrue(InkSerializer.fromJson(db.diaryDao().ink(1), 1000f).isNotEmpty())
            }
        } finally { db.close() }
    }

    @Test
    fun creaUnaEscenaLaRevisaYAbreElCatalogo() {
        SettingsStore().update { it.copy(fixedAi = true) }
        uiTest {
            mainClock.autoAdvance = false
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
            onNodeWithText("Escenas").performClick()
            waitForText("Nueva escena")
            onNodeWithText("Nueva escena").performClick()
            waitForText("Teclado")
            onNodeWithText("Teclado").performClick()
            waitForText("Escribir con el teclado")
            onNode(hasSetTextAction()).performTextInput("어제 친구을 만나요. 공원에 갔어요.")
            waitForText("Revisar texto")
            onNodeWithText("Revisar texto").performClick()
            waitForText("Gemini")
            onNodeWithText("Gemini").performClick()
            waitForText("Revisada ✓")
            mainClock.advanceTimeBy(600)
            screenshot("escena-revisada")
            onNodeWithText("‹ Escenas").performClick()
            waitForText("Dibujos")
            onNodeWithText("Dibujos").performClick()
            waitForText("Dibujos de la escena")
            screenshot("escena-dibujos")
        }
        val db = openDatabase()
        try {
            runBlocking {
                val page = db.diaryDao().page(1)!!
                assertEquals(PageKind.SCENE, page.kind)
                assertEquals(PageStatus.REVIEWED, page.status)
                assertTrue(page.suggestedItems.isNotBlank())
            }
        } finally { db.close() }
    }

    @Test
    fun revisaSinClavePegandoLaRespuestaDeUnChat() {
        uiTest {
            mainClock.autoAdvance = false
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
            onNodeWithText("Nueva página").performClick()
            waitForText("Teclado")
            onNodeWithText("Teclado").performClick()
            waitForText("Escribir con el teclado")
            onNode(hasSetTextAction()).performTextInput(text)
            mainClock.advanceTimeBy(100)
            onNodeWithText("Revisar texto").performClick()
            waitForText("Compartir con un chat")
            onNodeWithText("Compartir con un chat").performClick()
            waitForText("Continuar")
            onNodeWithText("Abrir Claude").assertExists()
            onNodeWithText("Continuar").performClick()
            waitForText("Pega la respuesta del chat")
            mainClock.advanceTimeBy(600)
            val response = """{"oraciones":[{"n":1,"texto":"오늘은 친구를 만났어요","tiempo":"pasado"}],"correcciones":[],"usados":[],"mejoras":[]}"""
            onNode(hasSetTextAction()).performTextInput(response)
            mainClock.advanceTimeBy(100)
            onNodeWithText("Procesar").performClick()
            waitForText("Revisada ✓")
        }
    }

    /**
     * Estudio entero en la ventana de la PC: importar la lista (TXT pegado y la respuesta de un chat),
     * «Por revisar» con la palabra que suena igual, la prueba de vocabulario, «Para agregar» y una
     * tarjeta del repaso rápido respondida con el teclado. Lo repasado queda en la base y la prueba, en
     * los ajustes de la PC (es lo que después viaja por Drive).
     */
    @Test
    fun estudioImportaRepasaYGuardaLaPruebaDeVocabulario() {
        SettingsStore().update { it.copy(fixedAi = true, level = "2A", grammarLevels = "base,2A") }
        openDatabase().let { db ->
            try {
                runBlocking {
                    db.studyDao().insertPendingWord(PendingWord(baseForm = "설겆이", type = "sustantivo", meaning = null, pageId = null, createdAt = 1))
                }
            } finally { db.close() }
        }
        uiTest {
            // Con el reloj automático (no como en las pruebas de la hoja): performScrollTo() desplaza con una
            // animación y, con el reloj detenido, no termina nunca.
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
            waitForText("Estudio")
            onNodeWithText("Estudio").performClick()
            waitForText("Importar")
            waitForText("Vocabulario (0)")

            // Importar: la gramática en TXT, pegada, y dos palabras con la respuesta de un chat.
            onNodeWithText("Importar").performClick()
            waitForText("Leer texto pegado")
            onNodeWithText("Texto de la lista de gramática").performScrollTo()
                .performTextInput("Unit 1: A/V-(으)면서 | V-고 싶다\nUnit 2: N-(이)라서")
            mainClock.advanceTimeBy(100)
            onNodeWithText("Leer texto pegado").performScrollTo().performClick()
            waitForText("3 puntos de gramática", substring = true)
            onNodeWithText("Guardar").performScrollTo().performClick()
            waitForText("Guardado: 0 palabras y 3 puntos de gramática", substring = true)
            val chat = "{\"palabras\":[{\"forma_base\":\"먹다\",\"tipo\":\"verbo\",\"significado\":\"comer\"}," +
                "{\"forma_base\":\"학교\",\"tipo\":\"sustantivo\",\"significado\":\"escuela\"}],\"gramatica\":[]}"
            onNodeWithText("Respuesta JSON del chat").performScrollTo().performTextInput(chat)
            mainClock.advanceTimeBy(100)
            onNodeWithText("Leer respuesta").performScrollTo().performClick()
            waitForText("2 palabras", substring = true)
            onNodeWithText("Guardar").performScrollTo().performClick()
            waitForText("Guardado: 2 palabras", substring = true)
            onNodeWithText("‹ Estudio").performScrollTo().performClick()
            waitForText("Vocabulario (2)")
            waitForText("Gramática (3)")
            // «Tu nivel» ya calculó (mientras calcula no muestra el botón de la prueba).
            waitForText("Prueba de vocabulario")
            screenshot("estudio-resumen")

            // Vocabulario: al tocar una palabra, su memoria y «Corregir» / «Quitar de mi lista».
            onNodeWithText("Vocabulario (2)").performClick()
            waitForText("학교")
            onNodeWithText("학교").performClick()
            waitForText("Quitar de mi lista")
            screenshot("estudio-vocabulario")

            // Por revisar: la palabra escrita como suena trae la del diccionario.
            onNodeWithText("Por revisar (1)").performClick()
            waitForText("Usar «설거지»")
            onNodeWithText("Usar «설거지»").performClick()
            waitForText("Vocabulario (3)")
            waitForText("Por revisar (0)")

            // Resumen: la prueba corta de vocabulario, seis niveles.
            onNodeWithText("Resumen").performClick()
            waitForText("Prueba de vocabulario")
            onNodeWithText("Prueba de vocabulario").performScrollTo().performClick()
            for (level in 1..5) {
                waitForText("Nivel $level de 6: toca las que conoces")
                waitUntil(timeoutMillis = 20_000) {
                    mainClock.advanceTimeBy(32)
                    onAllNodesWithText("Preparando…").fetchSemanticsNodes().isEmpty()
                }
                onNodeWithText("Siguiente nivel").performClick()
            }
            waitForText("Nivel 6 de 6: toca las que conoces")
            onNodeWithText("Listo").performClick()
            waitForText("Repetir la prueba")

            // Para agregar: la gramática del estándar que falta; «Ya lo sé» la suma como conocida.
            onNodeWithText("Para agregar").performClick()
            waitForText("Ya lo sé")
            onAllNodesWithText("Ya lo sé")[0].performClick()
            waitForText("Gramática (4)")

            // Repaso rápido: con el teclado. Una respuesta mal, la respuesta, y lo que trae la tarjeta cerrada.
            onNodeWithText("Resumen").performClick()
            waitForText("Repaso rápido")
            onNodeWithText("Repaso rápido").performScrollTo().performClick()
            waitForText("Comprobar")
            onNodeWithText("Teclado").performClick()
            waitForText("A mano")
            onNode(hasSetTextAction()).performTextInput("x")
            mainClock.advanceTimeBy(100)
            onNodeWithText("Comprobar").performClick()
            waitForText("La mía también vale")
            onNodeWithText("Ver respuesta").performClick()
            waitForText("Desglosar")
            onNodeWithText("Desglosar").performClick()
            waitForText("CÓMO SUENA")
            onNodeWithText("Más sobre esto").performClick()
            waitUntil(timeoutMillis = 20_000) {
                mainClock.advanceTimeBy(32)
                onAllNodes(hasTestTag("repaso_mas")).fetchSemanticsNodes().isNotEmpty() &&
                    onAllNodesWithText("Buscando la explicación…").fetchSemanticsNodes().isEmpty()
            }
            mainClock.advanceTimeBy(300)
            screenshot("estudio-repaso")
            onNodeWithText("‹ Estudio").performClick()
            waitForText("Importar")
        }
        // La prueba quedó en los ajustes de la PC y la tarjeta vista, en el repaso (vuelve pronto).
        val test = VocabTest.decode(SettingsStore().state.value.vocabTest)
        assertEquals((1..6).toSet(), test?.known?.keys)
        val db = openDatabase()
        try {
            runBlocking {
                val events = db.syncDao().events()
                assertEquals(1, events.count { it.kind == EventKind.QUICK_REVIEW && it.rating == 1 })
                assertEquals(1, events.count { it.kind == EventKind.DECLARED })
                assertEquals(listOf("먹다", "설거지", "학교"), db.studyDao().allWords().map { it.baseForm }.sorted())
                assertEquals(4, db.studyDao().allGrammar().size)
            }
        } finally { db.close() }
    }

    /**
     * En la PC la respuesta del repaso rápido se escribe a mano en el recuadro y la lee Windows (solo
     * si tiene la escritura a mano coreana, como en esta PC; en Actions se salta). Lo leído sale en «LEÍ».
     */
    @Test
    fun repasoRapidoLeeLaRespuestaEscritaAMano() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        org.junit.Assume.assumeTrue(runBlocking { HandwritingRecognizer().isModelDownloaded() })
        SettingsStore().update { it.copy(fixedAi = true) }
        openDatabase().let { db ->
            try {
                runBlocking { db.studyDao().insertWord(Word(baseForm = "우유", type = "sustantivo", meaning = "leche", source = "import")) }
            } finally { db.close() }
        }
        uiTest {
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
            waitForText("Estudio")
            onNodeWithText("Estudio").performClick()
            waitForText("Repaso rápido")
            onNodeWithText("Repaso rápido").performScrollTo().performClick()
            waitForText("Comprobar")
            // «우»: un círculo, una raya y un palito, como en la prueba del reconocedor.
            onNodeWithTag("repaso_recuadro").performTouchInput {
                fun stroke(points: List<Offset>) {
                    down(points.first())
                    points.drop(1).forEach { moveTo(it) }
                    up()
                }
                val h = height.toFloat()
                stroke((0..24).map { k -> val a = k * Math.PI * 2 / 24; Offset((80 + h * 0.14 * cos(a)).toFloat(), (h * 0.3 + h * 0.14 * sin(a)).toFloat()) })
                stroke((0..8).map { k -> Offset(80 - h * 0.25f + h * 0.5f * k / 8, h * 0.6f) })
                stroke((0..8).map { k -> Offset(80f, h * 0.6f + h * 0.3f * k / 8) })
            }
            onNodeWithText("Comprobar").performClick()
            waitUntil(timeoutMillis = 40_000) { onAllNodesWithText("LEÍ").fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            screenshot("estudio-repaso-a-mano")
        }
    }

    @Test
    fun conectaElLapizAlLienzoDeEstaVentana() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        var attached = false
        java.awt.EventQueue.invokeAndWait {
            val frame = java.awt.Frame()
            try {
                frame.add(java.awt.Canvas())
                frame.pack()
                attached = com.jorge.koreandiary.ink.WindowsPen.attach(frame)
            } finally { frame.dispose() }
        }
        assertTrue("El puente de presión debe conectarse al lienzo de Windows", attached)
    }

    @Test
    fun reconoceTintaConWindowsCuandoElIdiomaEstaInstalado() = runBlocking {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val recognizer = HandwritingRecognizer()
        org.junit.Assume.assumeTrue(recognizer.isModelDownloaded())
        val strokes = listOf(circle(75f, 42f, 18f, 0), line(50f, 85f, 100f, 85f, 550), line(75f, 85f, 75f, 106f, 700))
        val result = recognizer.recognizeLines(strokes, 155f, 1000f)
        assertTrue(result.any { it.line == 0 && it.text.any { c -> c in '가'..'힣' } })
    }

    /**
     * Una prueba de la ventana, con más tiempo que el minuto de fábrica de [runComposeUiTest]. La de
     * Escenas dibuja la escena viva cuadro por cuadro en software (unos 44 s en una PC de escritorio) y
     * en Actions la primera paga además el arranque en frío: el 2026-11-30 pasó el minuto en un ejecutor
     * lento con el mismo código que antes había pasado en 25 s.
     */
    private fun uiTest(block: suspend ComposeUiTest.() -> Unit) = runComposeUiTest(testTimeout = 5.minutes, block = block)

    private fun androidx.compose.ui.test.ComposeUiTest.waitForText(label: String, substring: Boolean = false) {
        waitUntil(timeoutMillis = 20_000) {
            mainClock.advanceTimeBy(32)
            onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    // ---------- Ayudas ----------

    private fun androidx.compose.ui.test.ComposeUiTest.screenshot(name: String) {
        val dir = File(System.getProperty("koreandiary.screens") ?: "build/screens").apply { mkdirs() }
        val image = onAllNodes(isRoot())[0].captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(dir, "$name.png"))
    }

    /** Una página con tinta parecida a la del celular: círculos (ㅇ) y trazos rectos. */
    private fun seed(file: File) {
        val width = 1000f
        val strokes = buildList {
            var x = 60f
            repeat(6) { i ->
                add(circle(x, 80f, 26f, t0 = i * 1000L))
                add(line(x - 34f, 130f, x + 34f, 130f, t0 = i * 1000L + 300))
                add(line(x, 130f, x, 175f, t0 = i * 1000L + 500))
                x += 110f
            }
            add(line(40f, 250f, 700f, 262f, t0 = 9000))
        }
        val db = openDatabase(file)
        try {
            runBlocking {
                val now = System.currentTimeMillis()
                val entryId = db.diaryDao().insertEntry(DiaryEntry(date = "2026-11-11", createdAt = now))
                val pageId = db.diaryDao().insertPage(
                    DiaryPage(
                        entryId = entryId,
                        canvasWidth = width.toInt(),
                        recognizedText = text,
                        confirmedText = text,
                        status = PageStatus.REVIEWED,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                db.diaryDao().upsertInk(PageInk(pageId, InkSerializer.toJson(strokes, width)))
            }
        } finally {
            db.close()
        }
    }

    private fun circle(cx: Float, cy: Float, r: Float, t0: Long) = InkStroke(
        (0..36).map { k ->
            val a = k * Math.PI * 2 / 36
            InkPoint((cx + r * cos(a)).toFloat(), (cy + r * sin(a)).toFloat(), t0 + k * 10, 0.4f + 0.3f * (k % 6) / 6f)
        },
    )

    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, t0: Long) = InkStroke(
        (0..12).map { k ->
            val f = k / 12f
            InkPoint(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, t0 + k * 10, 0.3f + 0.5f * f)
        },
    )

    private fun writeBackup(zip: File, db: File, extra: Map<String, String>) {
        val manifest = BackupManifest(
            exportedAt = System.currentTimeMillis(),
            appVersionCode = 1,
            appVersionName = "0.1.1",
            dbVersion = AppDatabase.VERSION,
            identityHash = "",
            pages = 1,
        )
        ZipOutputStream(zip.outputStream()).use { z ->
            z.putNextEntry(ZipEntry(BackupFormat.MANIFEST))
            z.write(BackupFormat.manifestToJson(manifest).toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry(BackupFormat.DATABASE))
            db.inputStream().use { it.copyTo(z) }
            z.closeEntry()
            for ((name, content) in extra) {
                z.putNextEntry(ZipEntry(name))
                z.write(content.toByteArray())
                z.closeEntry()
            }
        }
    }
}
