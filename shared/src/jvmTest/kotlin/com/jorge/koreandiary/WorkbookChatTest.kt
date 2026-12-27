package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.ReviewStatus
import com.jorge.koreandiary.ai.WorkbookExercise
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.conversation.ExternalChatParser
import com.jorge.koreandiary.conversation.ExternalChatPrompts
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.standard.StandardCatalog
import kotlinx.coroutines.runBlocking
import com.jorge.koreandiary.workbook.LessonContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hacer una página del workbook conversando con una IA externa y traer el resumen (D-33). */
class WorkbookChatTest {

    private val summary = """
        Aquí tienes el resumen:
        ```json
        {"rev": [
          {"n": "1", "e": "Completa con la causa", "w": "숙제를 하느라고 못 가요.", "s": "fix", "c": "숙제를 하느라고 못 갔어요.", "nat": null,
           "o": "숙제를 하느라고 못 갔어요.", "x": "Ya pasó: va en pasado.", "tr": "I couldn't go because I was doing homework."},
          {"n": "2", "e": "Responde la pregunta", "w": "친구를 만났어요.", "s": "ok", "c": null, "nat": null,
           "o": "친구를 만났어요.", "x": "Bien.", "tr": "I met a friend."}],
         "usados": [{"f": "숙제", "t": "n", "ok": true, "ayuda": true}, {"f": "", "t": "n", "ok": true, "ayuda": true},
                    {"f": "친구", "t": "n", "ok": true, "ayuda": false}, {"f": "만나다", "t": "v", "ok": true},
                    {"f": "가다", "t": "v", "ok": false, "ayuda": "sí"}],
         "vocab": [{"f": "미용실", "t": "n", "o": "미용실에 갔어요.", "ot": "I went to the hair salon.", "s": "peluquería", "en": "hair salon"}],
         "gram": [{"f": "-느라고", "s": "por estar haciendo", "foco": true, "d": "titulo"}], "unidad": 5}
        ```
    """.trimIndent()

    @Test
    fun elPromptParaEmpezarGuiaSinDarLaRespuestaNiPedirJson() {
        val prompt = Prompts.workbookChatStart("4A", 4, listOf("-느라고"), LessonContext.Studied(listOf("-는데", "-더라고요"), listOf("-자마자")))
        assertTrue("GRAMÁTICA DE LA LECCIÓN: -느라고" in prompt)
        assertTrue("GRAMÁTICAS QUE YA PRACTIQUÉ, de la última a la más antigua: -는데 · -더라고요\n" in prompt)
        // Lo que nunca usó va aparte: antes la IA lo daba por estudiado.
        assertTrue(prompt.lines().single { "-자마자" in it }.startsWith("EN MI LISTA, SIN PRACTICAR TODAVÍA"))
        assertTrue("NO me des la respuesta" in prompt)
        assertFalse("Se conversa: el JSON es del resumen", Prompts.ONLY_JSON in prompt)

        val open = Prompts.workbookChatStart("4A", 4, emptyList(), LessonContext.Studied())
        assertTrue("no la indiqué" in open)
        assertFalse("GRAMÁTICAS QUE YA PRACTIQUÉ" in open)
        assertFalse("SIN PRACTICAR" in open)
    }

    /** Pedido por Jorge el 2026-12-27: en un ejercicio combinado, callar la gramática de la lección escondía lo útil. */
    @Test
    fun enUnEjercicioCombinadoLasPistasSonLasGramaticasQueEncajan() {
        val studied = LessonContext.Studied(listOf("-는데"), listOf("-자마자"))
        for (prompt in listOf(Prompts.workbookChatStart("4A", 4, emptyList(), studied), Prompts.workbookHints("4A", 4, emptyList(), studied))) {
            val rules = prompt.lines().map { it.trim() }
            val lesson = rules.single { it.startsWith("- Practica la gramática de la lección:") }
            val mixed = rules.single { it.startsWith("- Combinado, de repaso o que no dice qué gramática usar:") }
            val printed = rules.single { it.startsWith("- Trae impresas las opciones para elegir:") }
            assertTrue("NO la des como pista" in lesson)
            assertFalse("NO la des como pista" in mixed + printed)
            assertTrue("también la de la lección y las últimas que practi" in mixed)
            assertTrue("si dudas, trátalo como combinado" in prompt)
            assertTrue("Una página de repaso puede tener varias o ninguna" in prompt)
            assertEquals("Una sola vez", 1, prompt.split("NO la des como pista").size - 1)
        }
        // Con la lección elegida no hay nada que deducir.
        assertFalse("Una página de repaso" in Prompts.workbookChatStart("4A", 4, listOf("-느라고"), studied))
    }

    @Test
    fun elPromptDeResumenPasaLasCorreccionesSinCorregirOtraVez() {
        val prompt = Prompts.workbookChatSummary("4A", 4, listOf("-다는 것이다", " ", "-다는 점이다", "-다는 것이다"))
        assertTrue("usa las correcciones que ya me diste en este chat, sin corregir otra vez" in prompt)
        assertTrue("-다는 것이다 · -다는 점이다\n" in prompt)
        assertTrue("\"ayuda\"" in prompt)
        assertTrue("una vez cada cosa" in prompt)
    }

    @Test
    fun elResumenSeLeeComoUnaPaginaRevisadaYDiceQueTuvoAyuda() {
        val page = WorkbookParser.parseDirectReview(summary, fromChat = true)
        assertEquals(listOf(ReviewStatus.FIX, ReviewStatus.OK), page.review.items.map { it.status })
        assertEquals(listOf("미용실"), page.hints.vocab.map { it.form })
        assertEquals(5, page.hints.unit)
        // La entrada sin palabra se salta y no corre las posiciones.
        assertEquals(listOf("숙제", "가다"), page.helped.sorted().map { page.review.used[it].form })

        assertFalse(WorkbookCards.hintsLackCardData(page.hints))
        val sentences = WorkbookCards.sentences(page.hints, page.review, listOf("-느라고"), KiwiFixtures.dictionary, null, "Workbook 4A", "2026-12")
        assertEquals(setOf("숙제를 하느라고 못 갔어요.", "친구를 만났어요."), sentences.map { it.card.sentence }.toSet())
    }

    /** Lo que te dio el chat no es recuerdo libre: «difícil» (2); lo tuyo, «bien» (3); lo que fallaste, «otra vez» (1). */
    @Test
    fun loQueSalioConAyudaCuentaComoDificil() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val study = StudyRepository(db, StandardCatalog { emptyList() }, KiwiFixtures.dictionary)
            val page = WorkbookParser.parseDirectReview(summary, fromChat = true)
            suspend fun ratings() = db.syncDao().events().associate { e -> db.studyDao().wordsByIds(listOf(e.itemId)).single().baseForm to e.rating }

            study.applyWorkbookUsage(300L, page.review.used, suggested = emptySet(), now = 1_000_000L, helpedIndices = page.helped)
            val expected = mapOf("숙제" to 2, "친구" to 3, "만나다" to 3, "가다" to 1)
            assertEquals(expected, ratings())

            // Traer el mismo resumen otra vez no cuenta dos veces.
            val again = study.applyWorkbookUsage(300L, page.review.used, suggested = emptySet(), now = 2_000_000L, helpedIndices = page.helped)
            assertEquals(0, again.reviewed)
            assertEquals(expected.size, db.syncDao().events().size)
        } finally {
            db.close()
        }
    }

    /** El ejemplo de formato del prompt es un JSON válido: pegarlo por error registraba -느라고 como si la hubieras usado. */
    @Test
    fun pegarElPromptEnVezDeLaRespuestaNoCuenta() {
        val exercise = listOf(WorkbookExercise("1", "Completa", emptyList(), ""))
        val pasted = mapOf<String, () -> Any>(
            "resumen" to { WorkbookParser.parseDirectReview(Prompts.workbookChatSummary("4A", 4, emptyList()), fromChat = true) },
            "revisión directa" to { WorkbookParser.parseDirectReview(Prompts.workbookDirectReview("4A", 4)) },
            "pistas" to { WorkbookParser.parseHints(Prompts.workbookHints("4A", 4, emptyList(), LessonContext.Studied())) },
            "revisión" to { WorkbookParser.parseReview(Prompts.workbookReview("4A", 4, exercise)) },
            "chat externo" to { ExternalChatParser.parse(ExternalChatPrompts.summaryPrompt("4A", 4)) },
        )
        pasted.forEach { (name, parse) ->
            val e = assertThrows(name, ParseException::class.java) { parse() }
            assertTrue("$name: ${e.message}", e.message.orEmpty().startsWith("Eso es el prompt"))
        }
    }

    @Test
    fun unResumenSinEjerciciosLoDice() {
        val e = assertThrows(ParseException::class.java) {
            WorkbookParser.parseDirectReview("""{"tema": "comida", "usados": [], "oraciones": []}""", fromChat = true)
        }
        assertTrue(e.message.orEmpty(), "ningún ejercicio" in e.message.orEmpty())
    }
}
