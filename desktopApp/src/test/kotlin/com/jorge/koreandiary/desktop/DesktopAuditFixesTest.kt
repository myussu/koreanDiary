package com.jorge.koreandiary.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import com.jorge.koreandiary.conversation.ExternalChatParser
import com.jorge.koreandiary.conversation.ExternalChatSession
import com.jorge.koreandiary.conversation.ExternalChatStore
import com.jorge.koreandiary.data.ItemSource
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.DiaryEntry
import com.jorge.koreandiary.data.db.DiaryPage
import com.jorge.koreandiary.data.db.EventKind
import com.jorge.koreandiary.data.db.GrammarPoint
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.PageStatus
import com.jorge.koreandiary.data.db.ReviewEvent
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.desktop.ui.DiaryApp
import com.jorge.koreandiary.desktop.ui.KoreanDiaryTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.time.Duration.Companion.minutes

/** Lo que encontró la revisión de diciembre de 2026, en la ventana de la PC con su base de prueba. */
@OptIn(ExperimentalTestApi::class)
class DesktopAuditFixesTest {

    private val text = "친구를 만났어요."

    @Before
    fun clean() {
        // Igual que en DesktopSmokeTest: nunca la carpeta de verdad (%APPDATA%\KoreanDiary).
        check(!System.getProperty("koreandiary.dataDir").isNullOrBlank()) {
            "Falta -Dkoreandiary.dataDir: este test borra su carpeta de datos y no debe tocar la de verdad. Córrelo con Gradle (:desktopApp:test)."
        }
        DesktopPaths.dataDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    /** «먹다» quedaba como sustantivo si no tocabas la ficha del diccionario. */
    @Test
    fun laPalabraAgregadaAManoTomaElTipoDelDiccionario() {
        uiTest {
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
            waitForText("Estudio")
            onNodeWithText("Estudio").performClick()
            waitForText("Vocabulario (0)")
            onNodeWithText("Vocabulario (0)").performClick()
            // Guardar enseguida, antes de que salga la ficha del diccionario.
            addWord("먹다") {}
            // Con la ficha a la vista, sin tocarla.
            addWord("빨리") {
                waitForText("Del diccionario: 빨리", substring = true)
                screenshot("palabra-a-mano")
            }
            // Un tipo elegido a mano manda sobre el diccionario.
            addWord("예쁘다") {
                onNodeWithText("Otro").performScrollTo().performClick()
                waitForText("Del diccionario: 예쁘다", substring = true)
            }
        }
        withDatabase { db ->
            val types = listOf("먹다", "빨리", "예쁘다").associateWith { db.studyDao().findWord(it)?.type }
            assertEquals(mapOf("먹다" to "verbo", "빨리" to "adverbio", "예쁘다" to "otro"), types)
        }
    }

    /**
     * Revisar otra vez con un chat: se elige «Reemplazar», el primer pegado sale mal, cierras el diálogo y
     * «Pegar» sigue ahí. Antes no aparecía (la página ya estaba revisada) y el reemplazo se olvidaba.
     */
    @Test
    fun revisarOtraVezConUnChatConservaPegarYElReemplazo() {
        val pageId = reviewedPage()
        uiTest {
            mainClock.autoAdvance = false
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
            openPage()
            assertTrue("Sin nada por pegar no se ofrece", onAllNodesWithText("Pegar").fetchSemanticsNodes().isEmpty())
            onNodeWithText("Revisar").performClick()
            waitForText("Compartir con un chat")
            onNodeWithTag("reemplazar_repaso").performClick()
            mainClock.advanceTimeBy(100)
            onNodeWithText("Compartir con un chat").performClick()
            waitForText("Continuar")
            onNodeWithText("Continuar").performClick()
            paste("Claro, aquí tienes la corrección")
            waitForText("No se pudo leer la respuesta", substring = true)
            onNodeWithText("Cerrar").performClick()
            waitGone("Pega la respuesta del chat")
            waitForText("Pegar")
            screenshot("pegar-otra-vez")

            // Salir de la página y volver tampoco lo olvida.
            onNodeWithText("‹ Diario").performClick()
            openPage()
            waitForText("Pegar")
            onNodeWithText("Pegar").performClick()
            paste("""{"oraciones":[{"n":1,"texto":"$text","tiempo":"pasado"}],"correcciones":[],"usados":[{"id":null,"f":"친구","t":"n","ok":true}],"mejoras":[]}""")
            waitGone("Pega la respuesta del chat")
            waitGone("Pegar")
        }
        withDatabase { db ->
            val rated = db.memoryDao().eventsForPage(pageId).filter { it.rating != null }
            assertEquals("El fallo de antes se reemplaza por el acierto", listOf(3), rated.map { it.rating })
        }
    }

    /** Un clic fuera del cuadro borraba la página que estabas escribiendo o corrigiendo. */
    @Test
    fun unClicFueraNoCierraLoQueEscribes() {
        reviewedPage()
        uiTest {
            mainClock.autoAdvance = false
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
            openPage()
            onNodeWithText("Teclado").performClick()
            waitForText("Escribir con el teclado")
            onNode(hasSetTextAction()).performTextInput("오늘은 ")
            clickOutside()
            onNodeWithText("Escribir con el teclado").assertExists()
            onNodeWithText("오늘은", substring = true).assertExists()
            onNodeWithText("Revisar texto").performClick()
            waitForText("¿Esto es lo que escribiste?")
            clickOutside()
            onNodeWithText("¿Esto es lo que escribiste?").assertExists()
            onNodeWithText("Cancelar").performClick()
            waitGone("¿Esto es lo que escribiste?")
        }
    }

    /** Registrar una conversación externa y salir enseguida: cuenta una vez y al volver ya figura registrada. */
    @Test
    fun elChatExternoSeRegistraUnaSolaVezAunqueSalgas() {
        val session = 1_796_000_000_000L
        val summary = ExternalChatParser.parse(
            """{"tema": "Planes", "usados": [{"f": "약속", "t": "n", "ok": true, "es": "cita"}], "consultadas": [{"f": "미루다", "t": "v", "es": "postergar"}]}""",
        )
        withDatabase { db -> db.studyDao().insertWord(Word(baseForm = "약속", type = "sustantivo", source = "import")) }
        runBlocking {
            ExternalChatStore(File(DesktopPaths.files, "conversation/external"))
                .save(ExternalChatSession(id = session, createdAt = session, rawJson = "{}", summary = summary))
        }
        uiTest {
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
            waitForText("Chat externo")
            onNodeWithText("Chat externo").performClick()
            waitForText("Planes", substring = true)
            openSession()
            waitForText("Registrar en Estudio (2)")
            onNodeWithText("Registrar en Estudio (2)").performScrollTo().performClick()
            onNodeWithText("‹ Sesiones").performScrollTo().performClick()
            waitForText("Planes", substring = true)
            openSession()
            waitForText("Registrado en Estudio", substring = true)
            assertTrue(onAllNodesWithText("Registrar en Estudio", substring = true).fetchSemanticsNodes().isEmpty())
            screenshot("chat-externo-registrado")
        }
        withDatabase { db ->
            val events = db.memoryDao().eventsForOrigin(StudyRepository.externalChatOrigin(session))
            assertEquals(listOf(EventKind.CORRECT_SPONTANEOUS to 3, EventKind.ASKED to null), events.map { it.kind to it.rating })
        }
    }

    /**
     * El camino de verdad: Estudio abriéndose, y la ventana que se cierra. El fallo de D-32 necesita más carga y aquí no salía
     * ni antes; quien lo repite es `CloseDatabaseTest`. Esta cuida que la app cierre a tiempo y suelte los archivos.
     */
    @Test
    fun cerrarLaVentanaEnMedioDeUnaConsultaSueltaLaBase() {
        for (pause in 0L..210L step 30) {
            DesktopPaths.dataDir.listFiles()?.forEach { it.deleteRecursively() }
            withDatabase { db -> repeat(300) { db.studyDao().insertWord(Word(baseForm = "말$it", type = "sustantivo", source = "import")) } }
            uiTest {
                var closing by mutableStateOf(false)
                var closed = false
                setContent { KoreanDiaryTheme(false) { DiaryApp(closing = closing, onClosed = { closed = true }) { null } } }
                waitForText("Estudio")
                onNodeWithText("Estudio").performClick()
                Thread.sleep(pause)
                closing = true
                waitUntil(timeoutMillis = 20_000) {
                    mainClock.advanceTimeBy(32)
                    closed
                }
            }
            val open = DesktopPaths.dataDir.listFiles().orEmpty().filter { it.name.startsWith(AppDatabase.FILE_NAME) && !it.delete() }
            assertEquals("a los $pause ms", emptyList<String>(), open.map { it.name })
        }
    }

    // ---------- Ayudas ----------

    /** D-26: la gramática que trajo la IA y no existe se marca en «Repasado» y en Estudio, y dice cuál se le parece. */
    @Test
    fun laGramaticaQueNoExisteSeMarca() {
        val page = reviewedPage()
        withDatabase { db ->
            val now = 1_790_000_000_000L
            val good = db.studyDao().insertGrammar(GrammarPoint(unit = null, level = "3급", pattern = "-(으)ㄹ 거예요", variants = "", appliesTo = "", meaning = "voy a; será", source = ItemSource.WORKBOOK))
            val bad = db.studyDao().insertGrammar(GrammarPoint(unit = null, level = "?", pattern = "-느라구", variants = "", appliesTo = "", meaning = "por estar haciendo", source = ItemSource.DIARY))
            for (id in listOf(good, bad)) {
                db.memoryDao().insertEvent(ReviewEvent(itemType = ItemType.GRAMMAR, itemId = id, at = now, kind = EventKind.DISCOVERED, rating = 3, pageId = page))
            }
        }
        uiTest {
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }

            openPage()
            waitForText("REPASADO · 3 · 1 fallo · 1 sin diccionario")
            onNodeWithText("Ver").performClick()
            waitForText("+ -느라구 · no en dicc.")
            waitForText("+ -(으)ㄹ 거예요")
            onNodeWithText("+ -느라구 · no en dicc.").performClick()
            waitForText("Se corrige en Estudio › Gramática", substring = true)
            screenshot("gramatica-repasado")
            onNodeWithText("‹ Diario").performClick()

            waitForText("Estudio")
            onNodeWithText("Estudio").performClick()
            waitForText("Gramática (2)")
            onNodeWithText("Gramática (2)").performClick()
            waitForText("Sin diccionario (1)")
            onAllNodesWithText("No en dicc.").assertCountEquals(1)
            screenshot("gramatica-lista")
            onNodeWithText("Sin diccionario (1)").performClick()
            waitForText("Mostrando 1 de 2")
            onNodeWithText("-느라구").performClick()
            waitForText("¿Quisiste decir «-느라고»? Si es esa, corrígela con «Editar».", substring = true)
            screenshot("gramatica-detalle")
        }
    }

    /** D-34: «V-다 보면» sale de -다가 보다. Se rellena con sus datos, se guarda como la escribiste y la ficha dice de dónde sale. */
    @Test
    fun laVariacionDelLibroSeAgregaComoLaEscribiste() {
        uiTest {
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
            waitForText("Estudio")
            onNodeWithText("Estudio").performClick()
            waitForText("Gramática (0)")
            onNodeWithText("Gramática (0)").performClick()
            waitForText("+ Agregar")
            onNodeWithText("+ Agregar").performClick()
            waitForText("Agregar gramática")

            // Bien escrita, pero nadie trae su significado: antes no salía nada.
            onNodeWithTag("editor_gramatica_patron").performTextInput("V-기는 하지만")
            waitForText("el diccionario no trae su significado", substring = true)
            screenshot("gramatica-sin-significado")

            onNodeWithTag("editor_gramatica_patron").performTextReplacement("V-다 보면")
            waitForText("Forma de -다가 보다 · Diccionario")
            onAllNodesWithTag("editor_gramatica_sin_significado").assertCountEquals(0)
            screenshot("gramatica-variacion")
            onNodeWithTag("editor_gramatica_sugerencia_0").performClick()
            waitForText("다 보면 어떤 경지에", substring = true)
            onAllNodesWithTag("editor_gramatica_sin_significado").assertCountEquals(0)
            onNodeWithTag("editor_gramatica_guardar").performClick()

            waitForText("Gramática (1)")
            waitForText("V-다 보면")
            onAllNodesWithText("No en dicc.").assertCountEquals(0)
            onAllNodesWithText("V-다 보면")[0].performClick()
            waitForText("Diccionario / Explicar")
            onNodeWithText("Diccionario / Explicar").performScrollTo().performClick()
            waitForText("Es una forma de -다가 보다, que significa:")
            onNodeWithText("Es una forma de -다가 보다, que significa:").performScrollTo()
            waitForText("Explicar con IA")
            screenshot("gramatica-variacion-ficha")
        }
        withDatabase { db ->
            val saved = db.studyDao().allGrammar().single()
            assertEquals("V-다 보면", saved.pattern)
            assertTrue("Sin la base: con ella, -다 보니 contaría como esta: ${saved.variants}", "다가" !in saved.variants)
            assertTrue(saved.meaning.orEmpty().isNotBlank())
            assertTrue("다 보면" in saved.example.orEmpty())
        }
    }

    /** En el chat externo se marca antes de registrar, con su casilla puesta: no se bloquea. */
    @Test
    fun elChatExternoMarcaLaGramaticaQueNoExiste() {
        val session = 1_796_000_200_000L
        val summary = ExternalChatParser.parse(
            """{"tema": "Planes", "usados": [{"f": "-느라구", "t": "g", "ok": true, "es": "por estar haciendo"}, """ +
                """{"f": "-(으)ㄹ 거예요", "t": "g", "ok": true, "es": "voy a"}], "consultadas": [{"f": "-는 바람애", "t": "g", "es": "por culpa de"}]}""",
        )
        runBlocking {
            ExternalChatStore(File(DesktopPaths.files, "conversation/external"))
                .save(ExternalChatSession(id = session, createdAt = session, rawJson = "{}", summary = summary))
        }
        uiTest {
            setContent { KoreanDiaryTheme(false) { DiaryApp { null } } }
            waitForText("Chat externo")
            onNodeWithText("Chat externo").performClick()
            waitForText("Planes", substring = true)
            openSession()
            waitForText("Registrar en Estudio (3)")
            waitForText("No en dicc.")
            onAllNodesWithText("No en dicc.").assertCountEquals(2)
            screenshot("gramatica-chat")
        }
    }

    private fun uiTest(block: suspend ComposeUiTest.() -> Unit) = runComposeUiTest(testTimeout = 5.minutes, block = block)

    /**
     * Abre la sesión «Planes» de la lista. Las sugerencias de arriba llegan un poco después y la corren hacia abajo: si es justo
     * entre acercarla y el clic, el clic cae en otro lado y hay que repetirlo (el 2026-12-25 frenó la versión de la PC en Actions).
     */
    private fun ComposeUiTest.openSession() = waitUntil(timeoutMillis = 20_000) {
        mainClock.advanceTimeBy(32)
        val open = onAllNodesWithText("‹ Sesiones").fetchSemanticsNodes().isNotEmpty()
        if (!open) onAllNodesWithText("Planes", substring = true)[0].performScrollTo().performClick()
        open
    }

    private fun ComposeUiTest.waitForText(label: String, substring: Boolean = false) = waitUntil(timeoutMillis = 20_000) {
        mainClock.advanceTimeBy(32)
        onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }

    /** Espera a que se vaya, con su animación: un diálogo que se está cerrando todavía recibe los clics de la ventana. */
    private fun ComposeUiTest.waitGone(label: String) {
        waitUntil(timeoutMillis = 20_000) {
            mainClock.advanceTimeBy(32)
            onAllNodesWithText(label).fetchSemanticsNodes().isEmpty()
        }
        mainClock.advanceTimeBy(600)
    }

    private fun ComposeUiTest.openPage() {
        // Primero el inicio: la hoja de la página muestra el mismo texto que la lista.
        waitForText("Nueva página")
        waitForText(text)
        // Al volver de la página, el diario la deja abierta en el detalle: tocarla de nuevo la cerraría.
        if (onAllNodesWithText("Abrir página").fetchSemanticsNodes().isEmpty()) onAllNodesWithText(text)[0].performClick()
        waitForText("Abrir página")
        onNodeWithText("Abrir página").performClick()
        waitForText("Teclado")
    }

    private fun ComposeUiTest.paste(answer: String) {
        waitForText("Pega la respuesta del chat")
        mainClock.advanceTimeBy(600)
        onNode(hasSetTextAction()).performTextInput(answer)
        mainClock.advanceTimeBy(100)
        onNodeWithText("Procesar").performClick()
    }

    /** En la esquina de la ventana, lejos del cuadro del diálogo. */
    private fun ComposeUiTest.clickOutside() {
        mainClock.advanceTimeBy(600)
        onAllNodes(isRoot())[0].performMouseInput { click(Offset(4f, 4f)) }
        mainClock.advanceTimeBy(600)
    }

    private fun ComposeUiTest.addWord(form: String, before: () -> Unit) {
        waitForText("+ Agregar")
        onNodeWithText("+ Agregar").performClick()
        waitForText("Agregar palabra")
        onNodeWithTag("editor_palabra_forma").performTextInput(form)
        before()
        onNodeWithTag("editor_palabra_guardar").performClick()
        waitUntil(timeoutMillis = 20_000) {
            mainClock.advanceTimeBy(32)
            onAllNodesWithTag("editor_palabra_guardar").fetchSemanticsNodes().isEmpty()
        }
    }

    private fun ComposeUiTest.screenshot(name: String) {
        val dir = File(System.getProperty("koreandiary.screens") ?: "build/screens").apply { mkdirs() }
        onAllNodes(isRoot()).let { roots ->
            // Con un diálogo abierto hay dos raíces: la última es la de encima.
            val count = roots.fetchSemanticsNodes().size
            ImageIO.write(roots[count - 1].captureToImage().toAwtImage(), "png", File(dir, "$name.png"))
        }
    }

    /** Una página ya revisada que dejó un fallo en 친구. */
    private fun reviewedPage(): Long = withDatabase { db ->
        val now = 1_790_000_000_000L
        val word = db.studyDao().insertWord(Word(baseForm = "친구", type = "sustantivo", source = "import"))
        val entry = db.diaryDao().insertEntry(DiaryEntry(date = "2026-09-21", createdAt = now))
        val page = db.diaryDao().insertPage(
            DiaryPage(entryId = entry, canvasWidth = 1000, recognizedText = text, confirmedText = text, status = PageStatus.REVIEWED, createdAt = now, updatedAt = now),
        )
        db.memoryDao().insertEvent(ReviewEvent(itemType = ItemType.WORD, itemId = word, at = now, kind = EventKind.INCORRECT, rating = 1, pageId = page))
        page
    }

    private fun <T> withDatabase(block: suspend (AppDatabase) -> T): T {
        val db = openDatabase()
        return try {
            runBlocking { block(db) }
        } finally {
            db.close()
        }
    }
}
