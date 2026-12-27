package com.jorge.koreandiary

import android.accessibilityservice.AccessibilityService
import android.app.UiAutomation
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jorge.koreandiary.ai.FixedProvider
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.data.db.EventKind
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.PageStatus
import com.jorge.koreandiary.data.db.ReviewEvent
import com.jorge.koreandiary.data.db.Word
import com.jorge.koreandiary.dictionary.GrammarWeb
import com.jorge.koreandiary.listen.AudioDecoder
import com.jorge.koreandiary.listen.WavFile
import com.jorge.koreandiary.settings.ProviderId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * La app entera en el emulador, con la IA de respuestas fijas: lo que solo pasa en Android, como girar el
 * celular, tocar fuera de un diálogo o salir de la pantalla a mitad de un pedido a la IA. Cómo correrlas
 * (solo en el emulador): docs/PRUEBAS.md.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorFlowsTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val c: AppContainer get() = (instrumentation.targetContext.applicationContext as KoreanDiaryApp).container

    @Before
    fun onlyTheTestApp() {
        // Escriben páginas y palabras: nunca en tu diario de verdad.
        check(BuildConfig.PRUEBA && instrumentation.targetContext.packageName != "com.jorge.koreandiary") {
            "Estas pruebas son solo para la versión de prueba."
        }
    }

    @After
    fun leaveAsFound() {
        FixedProvider.gate?.complete(Unit)
        FixedProvider.gate = null
        rotate(UiAutomation.ROTATION_FREEZE_0)
    }

    // ---------- Workbook: salir mientras la IA lee la página ----------

    /** Al volver atrás se cortaba el pedido: la respuesta se perdía y la cuota ya estaba gastada. */
    @Test
    fun salirDelWorkbookMientrasLaIaLeeGuardaLaRespuesta() {
        val id = workbookPage("Salir a mitad")
        openWorkbook("Salir a mitad")
        val gate = askForHints()
        back()
        textNode("Salir a mitad")
        assertNull("Todavía no contestó", runBlocking { c.workbook.load(id) }?.hintsRaw)
        gate.complete(Unit)
        waitUntil("las pistas guardadas") { runBlocking { c.workbook.load(id) }?.hintsRaw != null }

        // Al volver están las pistas y se cuenta cómo terminó.
        textNode("Salir a mitad").performClick()
        waitForText("ejercicios con pistas", substring = true)
        screenshot("workbook-al-volver")
    }

    /** Si vuelves antes de que conteste, la pantalla lo sigue esperando y no deja pedirlo dos veces. */
    @Test
    fun volverAlWorkbookMientrasLaIaLeeLaEspera() {
        workbookPage("Volver a mitad")
        val before = c.settings.usageToday(ProviderId.GEMINI)
        openWorkbook("Volver a mitad")
        val gate = askForHints()
        back()
        waitGone("‹ Workbook")
        textNode("Volver a mitad").performClick()
        waitForText("Leyendo la página", substring = true)
        compose.onNodeWithText("Pedir pistas", substring = true).assertIsNotEnabled()
        screenshot("workbook-siguiendo-el-pedido")
        gate.complete(Unit)
        waitForText("ejercicios con pistas", substring = true)
        assertEquals("Un solo pedido", before + 1, c.settings.usageToday(ProviderId.GEMINI))
    }

    /** Borrar la página corta el pedido aunque lo haya empezado una pantalla que ya cerraste: no vuelve a aparecer. */
    @Test
    fun borrarElWorkbookMientrasLaIaLeeNoLoTraeDeVuelta() {
        val id = workbookPage("Borrar a mitad")
        val words = runBlocking { c.database.studyDao().allWords().size }
        openWorkbook("Borrar a mitad")
        val gate = askForHints()
        back()
        waitGone("‹ Workbook")
        textNode("Borrar a mitad").performClick()
        waitForText("Leyendo la página", substring = true)
        compose.onNodeWithText("Borrar").performClick()
        waitForText("¿Borrar esta página del workbook?")
        inDialog("Borrar").performClick()
        waitGone("‹ Workbook")
        waitUntil("la lista sin la página") { compose.onAllNodesWithText("Borrar a mitad", substring = true).fetchSemanticsNodes().isEmpty() }
        gate.complete(Unit)
        Thread.sleep(1_500)
        assertNull(runBlocking { c.workbook.load(id) })
        assertEquals("El vocabulario impreso no entra", words, runBlocking { c.database.studyDao().allWords().size })
    }

    // ---------- Workbook: hacer la página en un chat ----------

    /** Sin foto: el prompt para empezar, salir y volver, y traer el resumen. Antes, una página sin foto se borraba al salir. */
    @Test
    fun hacerLaPaginaEnUnChatYTraerElResumen() {
        val before = runBlocking { c.workbook.refresh(); c.workbook.sessions.value.map { it.id }.toSet() }
        compose.onNodeWithTag("inicio_workbook").performClick()
        waitForText("Nueva página")
        compose.onNodeWithText("Nueva página").performClick()
        waitForText("Copiar prompt para empezar")
        compose.onNodeWithText("Copiar prompt para empezar").performScrollTo()
        screenshot("workbook-en-un-chat")
        compose.onNodeWithText("Copiar prompt para empezar").performClick()
        waitForText("Prompt copiado", substring = true)
        val id = runBlocking { c.workbook.refresh(); c.workbook.sessions.value.single { it.id !in before }.id }
        back()
        textNode("falta traer el resumen")
        screenshot("workbook-falta-el-resumen")
        textNode("falta traer el resumen").performClick()

        // Con el prompt todavía en el portapapeles, pegar no cuenta su ejemplo como tuyo.
        waitForText("Copiar prompt de resumen")
        compose.onNodeWithText("Copiar prompt de resumen").performScrollTo().performClick()
        waitForText("Prompt de resumen copiado", substring = true)
        compose.onNodeWithText("Pegar del portapapeles").performScrollTo().performClick()
        waitForText("Eso es el prompt", substring = true)
        assertNull(runBlocking { c.workbook.load(id) }?.reviewRaw)

        compose.onNodeWithText("Pegar en caja").performScrollTo().performClick()
        waitForText("Pegar el resumen del chat")
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(CHAT_SUMMARY)
        inDialog("Aplicar").performClick()
        waitForText("Hecha en un chat")
        waitForText("1 de 2 respuestas bien", substring = true)
        compose.onNodeWithText("Hecha en un chat").performScrollTo()
        screenshot("workbook-hecha-en-un-chat")
        val saved = checkNotNull(runBlocking { c.workbook.load(id) })
        assertTrue(saved.fromChat && saved.directReview && saved.pagePhotos.isEmpty())
        assertNull(saved.awaitingPaste)
        val rated = runBlocking { c.database.syncDao().events() }.filter { it.originPage == "wb:$id" }
            .associate { e -> runBlocking { c.database.studyDao().wordsByIds(listOf(e.itemId)) }.firstOrNull()?.baseForm to e.rating }
        assertEquals("Con ayuda es «difícil»; por tu cuenta, «bien»", listOf(2, 3), listOf(rated["숙제"], rated["친구"]))

        // Al volver a abrirla está todo, con las tarjetas y sin pedir la foto.
        back()
        textNode("revisada · 1/2 bien").performClick()
        waitForText("Hecha en un chat")
        waitForText("TARJETAS PARA ANKI")
        compose.onNodeWithText("TARJETAS PARA ANKI").performScrollTo()
        screenshot("workbook-chat-tarjetas")
        runBlocking { c.workbook.delete(id) }
    }

    // ---------- Girar el celular y tocar fuera ----------

    @Test
    fun girarNoBorraLoPegadoEnImportar() {
        compose.onNodeWithTag("inicio_estudio").performClick()
        waitForText("Importar")
        compose.onNodeWithText("Importar").performClick()
        waitForTag("importar_txt")
        compose.onNodeWithTag("importar_txt").performScrollTo().performTextInput("Unit 1: A/V-(으)면서")
        compose.onNodeWithTag("importar_json").performScrollTo().performTextInput("""{"palabras":[]}""")
        turned {
            waitForTag("importar_txt")
            compose.onNodeWithTag("importar_txt").assertTextContains("Unit 1: A/V-(으)면서")
            compose.onNodeWithTag("importar_json").assertTextContains("""{"palabras":[]}""")
            screenshot("importar-girado")
        }
        compose.onNodeWithTag("importar_txt").assertTextContains("Unit 1: A/V-(으)면서")
    }

    @Test
    fun girarOTocarFueraNoBorraLoCorregidoEnRevisar() {
        openReviewedPage("도서관에서 책을 읽었어요.")
        compose.onNodeWithText("Revisar").performClick()
        waitForTag("confirmar_texto")
        compose.onNodeWithTag("confirmar_texto").performTextReplacement("도서관에서 만화책을 읽었어요.")
        compose.onNodeWithTag("reemplazar_repaso").performScrollTo().performClick()
        tapOutside()
        compose.onNodeWithTag("confirmar_texto").assertTextContains("도서관에서 만화책을 읽었어요.")
        turned {
            waitForTag("confirmar_texto")
            compose.onNodeWithTag("confirmar_texto").assertTextContains("도서관에서 만화책을 읽었어요.")
            compose.onNodeWithTag("reemplazar_repaso").assertIsOn()
            screenshot("revisar-girado")
        }
        // El botón atrás sigue cerrándolo.
        back()
        waitUntil("el diálogo cerrado") { compose.onAllNodesWithTag("confirmar_texto").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun girarNoBorraLaPreguntaDeComoDigo() {
        openReviewedPage("오늘은 비가 왔어요.")
        compose.onNodeWithText("¿Cómo digo?").performClick()
        waitForText("¿CÓMO DIGO ESTO?")
        compose.onNode(hasSetTextAction()).performTextInput("me quedé dormido en el bus")
        turned {
            waitForText("¿CÓMO DIGO ESTO?")
            compose.onNode(hasSetTextAction()).assertTextContains("me quedé dormido en el bus")
            screenshot("como-digo-girado")
        }
    }

    @Test
    fun girarNoBorraLaRespuestaDelRepasoRapido() {
        runBlocking {
            if (c.database.studyDao().findWord("우유") == null) {
                c.database.studyDao().insertWord(Word(baseForm = "우유", type = "sustantivo", meaning = "leche", source = "import"))
            }
        }
        compose.onNodeWithTag("inicio_estudio").performClick()
        waitForText("Repaso rápido")
        compose.onNodeWithText("Repaso rápido").performScrollTo().performClick()
        waitForText("Comprobar")
        compose.onNodeWithText("Teclado").performClick()
        waitForText("A mano")
        compose.onNode(hasSetTextAction()).performTextInput("우")
        turned {
            waitForText("A mano")
            compose.onNode(hasSetTextAction()).assertTextContains("우")
            screenshot("repaso-girado")
        }
    }

    // ---------- Revisar otra vez con un chat ----------

    /** «Pegar» no aparecía al revisar otra vez, y «Reemplazar» se olvidaba si el primer pegado salía mal. */
    @Test
    fun revisarOtraVezConUnChatConservaPegarYElReemplazo() {
        val text = "시장에서 사과를 샀어요."
        val pageId = openReviewedPage(text)
        val word = runBlocking {
            val dao = c.database.studyDao()
            val id = dao.findWord("사과")?.id ?: dao.insertWord(Word(baseForm = "사과", type = "sustantivo", source = "import"))
            val at = System.currentTimeMillis() - 60_000
            c.database.memoryDao().insertEvent(ReviewEvent(itemType = ItemType.WORD, itemId = id, at = at, kind = EventKind.INCORRECT, rating = 1, pageId = pageId))
            id
        }
        // La hoja de compartir de Android es otra app: se detiene ahí y se cuenta que se pidió.
        val share = instrumentation.addMonitor(IntentFilter(Intent.ACTION_CHOOSER), null, true)
        try {
            compose.onNodeWithText("Revisar").performClick()
            waitForTag("confirmar_texto")
            compose.onNodeWithTag("reemplazar_repaso").performScrollTo().performClick()
            compose.onNodeWithText("Compartir con un chat").performScrollTo().performClick()
            waitForText("Pega la respuesta del chat")
            waitUntil("la hoja de compartir") { share.hits == 1 }
        } finally {
            instrumentation.removeMonitor(share)
        }
        paste("Claro, aquí tienes la corrección")
        waitForText("No se pudo leer la respuesta", substring = true)
        tapOutside()
        compose.onNodeWithText("Pega la respuesta del chat").assertExists()
        inDialog("Cerrar").performClick()
        waitGone("Pega la respuesta del chat")
        waitForText("Pegar")
        screenshot("pegar-otra-vez")

        // Ni girar ni salir y volver lo olvidan.
        turned { waitForText("Pegar") }
        back()
        waitForTag("inicio_nueva_pagina")
        textNode(text).performClick()
        waitForText("Pegar")
        compose.onNodeWithText("Pegar").performClick()
        paste("""{"oraciones":[{"n":1,"texto":"$text","tiempo":"pasado"}],"correcciones":[],"usados":[{"id":null,"f":"사과","t":"n","ok":true}],"mejoras":[]}""")
        waitGone("Pega la respuesta del chat")
        waitGone("Pegar")
        val rated = runBlocking { c.database.memoryDao().eventsForPage(pageId) }.filter { it.itemId == word && it.rating != null }
        assertEquals("El fallo de antes se reemplaza por el acierto", listOf(3), rated.map { it.rating })
    }

    // ---------- Estudio ----------

    /** «먹다» quedaba como sustantivo si no tocabas la ficha del diccionario. */
    @Test
    fun laPalabraAgregadaAManoTomaElTipoDelDiccionario() {
        runBlocking { c.database.studyDao().findWord("먹다")?.let { c.study.removeWord(it.id) } }
        compose.onNodeWithTag("inicio_estudio").performClick()
        waitForText("Vocabulario (", substring = true)
        compose.onNodeWithText("Vocabulario (", substring = true).performClick()
        waitForTag("estudio_agregar")
        compose.onNodeWithTag("estudio_agregar").performClick()
        waitForTag("editor_palabra_forma")
        compose.onNodeWithTag("editor_palabra_forma").performTextInput("먹다")
        waitForText("Del diccionario: 먹다", substring = true)
        screenshot("palabra-a-mano")
        compose.onNodeWithTag("editor_palabra_guardar").performClick()
        waitUntil("la palabra guardada") { runBlocking { c.database.studyDao().findWord("먹다") } != null }
        assertEquals("verbo", runBlocking { c.database.studyDao().findWord("먹다") }?.type)
    }

    // ---------- Agregar oraciones (D-35) ----------

    /** Del workbook al audio del libro: Android lo convierte, se parte por las pausas y girar no pierde nada. */
    @Test
    fun deUnAudioSalenLasOracionesYGirarNoLasPierde() {
        c.miner.state.value.items.forEach { c.miner.remove(it.id) }
        compose.onNodeWithTag("inicio_workbook").performClick()
        waitForTag("workbook_agregar_oracion")
        compose.onNodeWithTag("workbook_agregar_oracion").performClick()
        waitForText("Agregar oraciones")
        assertTrue(c.miner.state.value.source, c.miner.state.value.source.startsWith("Workbook "))
        compose.onNodeWithTag("oraciones_modo_AUDIO").performClick()
        // El selector de archivos es de Android: aquí entra directo lo que él entregaría. El mismo diálogo en tres formatos.
        for (name in listOf("dialogo.ogg", "dialogo.m4a", "dialogo.mp3")) {
            val file = File(c.app.cacheDir, name)
            instrumentation.context.assets.open("audio/$name").use { from -> file.outputStream().use { from.copyTo(it) } }
            c.miner.loadRecording(AudioSource(name) { AudioDecoder.toWav(c.app, Uri.fromFile(file), it) })
            waitForText(name, substring = true)
            val recording = checkNotNull(c.miner.state.value.recording)
            assertTrue("$name dura ${recording.wav.durationMs} ms", recording.wav.durationMs in 16_800..17_800)
            assertEquals(name, 6, recording.parts.size)
        }
        compose.onNodeWithTag("oraciones_leer").performScrollTo().performClick()
        waitForText("Oraciones (6)")
        screenshot("oraciones-audio")
        turned { waitForText("Oraciones (6)") }
        waitForText("Oraciones (6)")
        compose.onAllNodesWithText("▶ Oír", substring = true)[0].performScrollTo().performClick()
        waitForText("■ Parar")
        waitGone("■ Parar")
        assertNull(c.miner.state.value.error)

        val item = c.miner.state.value.items[1]
        val clip = runBlocking { c.miner.withClip(item, SentenceCard(item.sentence)) }.clip
        assertEquals(checkNotNull(item.clip).range.lengthMs.toDouble(), WavFile(checkNotNull(clip)).durationMs.toDouble(), 50.0)

        c.miner.loadRecording(AudioSource("falso.mp3") { out -> AudioDecoder.toWav(c.app, Uri.fromFile(File(c.app.cacheDir, "falso.mp3").apply { writeText("no es audio") }), out) })
        waitForTag("oraciones_error")
        assertEquals("Sigue con el anterior", "dialogo.mp3", c.miner.state.value.recording?.name)
        c.miner.state.value.items.forEach { c.miner.remove(it.id) }
    }

    /** «Buscar con IA» sigue aunque gires, y llena solo lo que estaba vacío. */
    @Test
    fun buscarConIaRellenaLaGramatica() {
        runBlocking { c.database.studyDao().allGrammar().filter { it.pattern == "V-기는 하지만" }.forEach { c.study.removeGrammar(it.id) } }
        compose.onNodeWithTag("inicio_estudio").performClick()
        waitForText("Gramática (", substring = true)
        compose.onNodeWithText("Gramática (", substring = true).performClick()
        compose.onNodeWithTag("estudio_agregar").performClick()
        waitForTag("editor_gramatica_patron")
        compose.onNodeWithTag("editor_gramatica_patron").performTextInput("V-기는 하지만")
        waitForTag("editor_gramatica_buscar")
        compose.onNodeWithTag("editor_gramatica_buscar").performScrollTo().performClick()
        waitForTag("explicacion_fuentes")
        screenshot("gramatica-buscar-con-ia")
        turned { waitForTag("explicacion_fuentes") }
        compose.onNodeWithTag("editor_gramatica_guardar").performClick()
        waitUntil("la gramática guardada") { runBlocking { c.database.studyDao().allGrammar() }.any { it.pattern == "V-기는 하지만" } }
        assertEquals("significado de prueba", runBlocking { c.database.studyDao().allGrammar() }.first { it.pattern == "V-기는 하지만" }.meaning)
    }

    /**
     * Las webs de verdad, leídas desde Android (sus expresiones regulares no son las de la PC). Si falla con internet, una de esas
     * webs cambió: ver `GrammarWeb`.
     */
    @Test
    fun lasPaginasDeGramaticaSeLeenDeVerdad() {
        // Una página pesada, con un script de 1 MB antes del texto.
        val url = "https://www.howtostudykorean.com/unit-5/lesson-121/"
        val heavy = "<script>" + "x<y;".repeat(250_000) + "</script><p>~다 보면 is used when one keeps doing something</p>"
        val fixed = runBlocking {
            GrammarWeb { if ("howtostudykorean.com/?s=" in it) "<h2><a href=\"$url\">Lesson 121: ~다 보면</a></h2>" else heavy.takeIf { _ -> it == url } }.find("V-다 보면")
        }
        assertEquals(listOf("~다 보면 is used when one keeps doing something"), fixed.pages.map { it.text })

        val found = runBlocking { GrammarWeb().find("V-느라고") }
        assumeTrue("Sin internet", !found.offline)
        println("GrammarWeb: " + found.pages.joinToString { "${it.site} · ${it.title} · ${it.text.length}" })
        assertTrue("${found.pages.map { it.url }}", found.pages.size >= 2 && found.pages.all { "느라고" in it.text })
    }

    // ---------- Ayudas ----------

    private fun waitUntil(what: String, condition: () -> Boolean) = compose.waitUntil("No llegó: $what", TIMEOUT_MS, condition)

    private fun waitForText(label: String, substring: Boolean = false) =
        waitUntil("«$label»") { compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForTag(tag: String) = waitUntil(tag) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    private fun waitGone(label: String) =
        waitUntil("que se fuera «$label»") { compose.onAllNodesWithText(label).fetchSemanticsNodes().isEmpty() }

    private fun textNode(label: String): SemanticsNodeInteraction {
        waitForText(label, substring = true)
        return compose.onAllNodesWithText(label, substring = true)[0]
    }

    private fun inDialog(label: String) = compose.onNode(hasText(label) and hasAnyAncestor(isDialog()))

    /** El botón o gesto «atrás» del celular. */
    private fun back() {
        compose.waitForIdle()
        assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
    }

    private fun rotate(rotation: Int) {
        assertTrue(instrumentation.uiAutomation.setRotation(rotation))
    }

    /** Con el celular girado de verdad (Android recrea la pantalla), y de vuelta. */
    private fun turned(block: () -> Unit) {
        val upright = compose.activity
        rotate(UiAutomation.ROTATION_FREEZE_90)
        waitUntil("la pantalla girada") { compose.activity !== upright }
        block()
        val sideways = compose.activity
        rotate(UiAutomation.ROTATION_FREEZE_0)
        waitUntil("la pantalla derecha") { compose.activity !== sideways }
        compose.waitForIdle()
    }

    /** Un toque de verdad en el borde de la pantalla, fuera del cuadro de cualquier diálogo. */
    private fun tapOutside() {
        compose.waitForIdle()
        // Leer la salida hasta el final: ahí el comando ya terminó.
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("input tap 12 1300")).use { it.readBytes() }
        Thread.sleep(500)
        compose.waitForIdle()
    }

    private fun paste(answer: String) {
        waitForText("Pega la respuesta del chat")
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(answer)
        inDialog("Procesar").performClick()
    }

    /** Una página del workbook con su foto (en blanco: la IA es de respuestas fijas). */
    private fun workbookPage(title: String): Long = runBlocking {
        val session = c.workbook.create()
        val photo = c.workbook.file(session.id, "p1.jpg").also { it.parentFile?.mkdirs() }
        val bitmap = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(240, 238, 225)) }
        photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        c.workbook.save(session.copy(title = title, pagePhotos = listOf("p1.jpg")))
        session.id
    }

    private fun openWorkbook(title: String) {
        compose.onNodeWithTag("inicio_workbook").performClick()
        textNode(title).performClick()
        waitForText("Pedir pistas", substring = true)
    }

    /** Pide las pistas y deja a la IA esperando: contesta cuando se abre la puerta que devuelve. */
    private fun askForHints(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        FixedProvider.gate = gate
        compose.onNodeWithText("Pedir pistas", substring = true).performScrollTo().performClick()
        waitForText("Leyendo la página", substring = true)
        return gate
    }

    /** Una página ya revisada, escrita con teclado (sin tinta no hace falta el reconocedor), abierta desde el inicio. */
    private fun openReviewedPage(text: String): Long {
        val id = runBlocking {
            val id = c.diary.newPage(System.currentTimeMillis(), "")
            c.diary.save(checkNotNull(c.diary.page(id)).copy(recognizedText = text, confirmedText = text, status = PageStatus.REVIEWED))
            id
        }
        textNode(text).performClick()
        waitForText("Revisar")
        return id
    }

    /** Al correr con Gradle quedan en app/build/outputs/connected_android_test_additional_output. */
    private fun screenshot(name: String) {
        compose.waitForIdle()
        // Las animaciones de girar y de abrir o cerrar un diálogo son de Android: el reloj de la prueba no las espera.
        Thread.sleep(900)
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
            ?: File(instrumentation.targetContext.getExternalFilesDir(null), "pantallas")
        dir.mkdirs()
        val image = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L

        val CHAT_SUMMARY = """
            {"rev": [{"n": "1", "e": "Completa con la causa", "w": "숙제를 하느라고 못 가요.", "s": "fix", "c": "숙제를 하느라고 못 갔어요.", "nat": null,
              "o": "숙제를 하느라고 못 갔어요.", "x": "Ya pasó: va en pasado.", "tr": "I couldn't go because I was doing homework."},
              {"n": "2", "e": "Responde la pregunta", "w": "주말에 친구를 만났어요.", "s": "ok", "c": null, "nat": null,
              "o": "주말에 친구를 만났어요.", "x": "Bien.", "tr": "I met a friend on the weekend."}],
             "usados": [{"f": "숙제", "t": "n", "ok": true, "ayuda": true}, {"f": "친구", "t": "n", "ok": true, "ayuda": false}],
             "vocab": [{"f": "미용실", "t": "n", "o": "미용실에 갔어요.", "ot": "I went to the hair salon.", "s": "peluquería", "en": "hair salon"}],
             "gram": [{"f": "-느라고", "s": "por estar haciendo", "foco": true, "d": "titulo"}], "unidad": 5}
        """.trimIndent()
    }
}
