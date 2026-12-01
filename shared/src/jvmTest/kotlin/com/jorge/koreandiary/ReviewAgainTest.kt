package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.ai.CorrectionResponse
import com.jorge.koreandiary.ai.UsedItemDto
import com.jorge.koreandiary.data.DiaryRepository
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.DiaryEntry
import com.jorge.koreandiary.data.db.DiaryPage
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.db.PageKind
import com.jorge.koreandiary.data.standard.StandardCatalog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Revisar otra vez una página (sigues escribiendo después de revisar): solo cuenta lo nuevo. Así una
 * gramática nueva de la escena que usas en las líneas de después también entra a tu lista.
 */
class ReviewAgainTest {

    @Test
    fun aSecondReviewCountsOnlyWhatIsNew() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val catalog = StandardCatalog { name ->
                if (name == "grammar.tsv") listOf("1\t3\t표현\t-아서/어서\t\tporque", "2\t4\t표현\t-느라고\t\tpor estar") else emptyList()
            }
            val study = StudyRepository(db, catalog)
            val dao = db.diaryDao()
            val day = dao.insertEntry(DiaryEntry(date = "2026-11-14", createdAt = 0))
            // Las dos gramáticas nuevas de la escena van en las sugeridas.
            val suggested = "${ItemType.STD_GRAMMAR}:1,${ItemType.STD_GRAMMAR}:2"
            val id = dao.insertPage(DiaryPage(entryId = day, createdAt = 0, updatedAt = 0, kind = PageKind.SCENE, suggestedItems = suggested))
            fun response(vararg refs: String) = CorrectionResponse(
                sentences = emptyList(),
                corrections = emptyList(),
                used = refs.map { UsedItemDto(itemRef = it, form = "", kind = "gramatica", correct = true) },
            )

            val first = study.applyCorrection(dao.page(id)!!, response("sg1"), now = 1_000)
            assertEquals(1, first.newGrammar)
            assertEquals(1, first.reviewed)

            // La primera ya contó; la segunda gramática nueva, escrita después, sí cuenta.
            val second = study.applyCorrection(dao.page(id)!!, response("sg1", "sg2"), now = 2_000)
            assertEquals(1, second.newGrammar)
            assertEquals(1, second.reviewed)

            // Otra revisión sin nada nuevo no califica nada.
            val third = study.applyCorrection(dao.page(id)!!, response("sg1", "sg2"), now = 3_000)
            assertEquals(0, third.reviewed)
            assertEquals(2, db.studyDao().allGrammar().size)
        } finally {
            db.close()
        }
    }

    /**
     * La revisión sigue aunque salgas de la página; si mientras tanto la borras, la respuesta de la IA
     * no deja nada de una página que ya no existe (ni correcciones, ni repaso, ni tinta).
     */
    @Test
    fun aReviewOfADeletedPageLeavesNothing() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val catalog = StandardCatalog { name ->
                if (name == "grammar.tsv") listOf("1\t3\t표현\t-아서/어서\t\tporque") else emptyList()
            }
            val study = StudyRepository(db, catalog)
            val diary = DiaryRepository(db)
            val dao = db.diaryDao()
            val day = dao.insertEntry(DiaryEntry(date = "2026-11-14", createdAt = 0))
            val id = dao.insertPage(DiaryPage(entryId = day, createdAt = 0, updatedAt = 0, suggestedItems = "${ItemType.STD_GRAMMAR}:1"))
            val page = dao.page(id)!!
            diary.deletePage(id)

            val response = CorrectionResponse(
                sentences = emptyList(),
                corrections = emptyList(),
                used = listOf(UsedItemDto(itemRef = "sg1", form = "", kind = "gramatica", correct = true)),
            )
            val summary = study.applyCorrection(page, response, now = 1_000)
            assertEquals(0, summary.reviewed)
            assertEquals(0, summary.newGrammar)
            assertEquals(0, db.studyDao().allGrammar().size)
            assertEquals(0, db.memoryDao().eventCountForPage(id))

            // Un guardado atrasado tampoco deja la tinta suelta.
            diary.save(page, "[[0.1,0.1,0,0.5,0.2,0.2,1,0.5]]")
            diary.saveInk(id, "[[0.1,0.1,0,0.5,0.2,0.2,1,0.5]]", 1000, 2_000)
            assertNull(diary.ink(id))
        } finally {
            db.close()
        }
    }

    /** C2 + C11: saveFromEditor no revierte REVIEWED a PENDING; saveInk guarda reviewedLineCount; applyReviewScene no toca la tinta ni confirmedText. */
    @Test
    fun editorSavePreservesReviewedAndBackgroundReviewPreservesInk() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            val diary = DiaryRepository(db)
            val dao = db.diaryDao()
            val day = dao.insertEntry(DiaryEntry(date = "2026-12-01", createdAt = 0))
            val id = dao.insertPage(DiaryPage(entryId = day, createdAt = 0, updatedAt = 0, kind = PageKind.SCENE, confirmedText = "바다"))
            val before = dao.page(id)!!
            // La página pasó a REVIEWED en segundo plano.
            dao.setPageStatus(id, com.jorge.koreandiary.data.db.PageStatus.REVIEWED)
            val staleEdit = before.copy(status = com.jorge.koreandiary.data.db.PageStatus.PENDING, updatedAt = 100)
            val merged = diary.saveFromEditor(before, staleEdit, inkChanged = true, ink = "[[0.1,0.1,0,0.5]]")!!
            assertEquals(com.jorge.koreandiary.data.db.PageStatus.REVIEWED, merged.status)
            assertEquals(com.jorge.koreandiary.data.db.PageStatus.REVIEWED, dao.page(id)!!.status)

            // Al salir rápido tras «+ Línea», saveInk persiste también reviewedLineCount.
            diary.saveInk(id, "[[0.2,0.2,0,0.5]]", 800, 200, reviewedLineCount = 4)
            assertEquals(4, dao.page(id)!!.reviewedLineCount)
            assertEquals("[[0.2,0.2,0,0.5]]", diary.ink(id))

            // Una revisión en segundo plano que termina tras cerrar el ViewModel actualiza escena/estado sin pisar tinta ni reviewedLineCount.
            val updated = diary.applyReviewScene(id, listOf("sea"), null, null)!!
            assertEquals(4, updated.reviewedLineCount)
            assertEquals("바다", updated.confirmedText)
            assertEquals("[[0.2,0.2,0,0.5]]", diary.ink(id))
            assertTrue(com.jorge.koreandiary.scene.SceneData.parse(updated.sceneJson).elements.contains("sea"))
        } finally {
            db.close()
        }
    }
}
