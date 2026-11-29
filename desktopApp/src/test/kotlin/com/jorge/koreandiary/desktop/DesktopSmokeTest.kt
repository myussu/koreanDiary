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
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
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
    fun ajustesOfreceConectarDriveEnUnaPcNueva() = runComposeUiTest {
        setContent { KoreanDiaryTheme(false) { DiaryApp(chooseZip = { null }) } }
        onNodeWithText("Ajustes").performClick()
        onNodeWithText("Conectar con Google").assertExists()
        onNodeWithText("Sincronización con Google Drive").assertExists()
        screenshot("sincronizacion-drive")
    }

    @Test
    fun ventanaConUnaPagina() {
        seed(DesktopPaths.database)
        for (dark in listOf(false, true)) {
            runComposeUiTest {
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
            runComposeUiTest {
                setContent { KoreanDiaryTheme(dark = dark) { DiaryApp(chooseZip = { null }) } }
                onNodeWithContentDescription("Qué puede hacer la app").performClick()
                waitUntil(timeoutMillis = 15_000) { onAllNodesWithText("Qué puede hacer la app").fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText("En la PC funcionan ${Features.countOn(Platform.DESKTOP)} de ${Features.total}", substring = true).assertExists()
                waitForIdle()
                screenshot(if (dark) "funciones-oscuro" else "funciones-claro")
                if (dark) return@runComposeUiTest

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
        runComposeUiTest {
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
        runComposeUiTest {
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
        runComposeUiTest {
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

    private fun androidx.compose.ui.test.ComposeUiTest.waitForText(label: String) {
        waitUntil(timeoutMillis = 20_000) {
            mainClock.advanceTimeBy(32)
            onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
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
