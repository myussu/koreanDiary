package com.jorge.koreandiary

import com.jorge.koreandiary.anki.SentenceEdit
import com.jorge.koreandiary.anki.WordEdit
import com.jorge.koreandiary.workbook.WorkbookSession
import com.jorge.koreandiary.workbook.WorkbookStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkbookStoreTest {

    @Test
    fun wordEditsAndSentenceEditsRoundTrip() {
        val wordEdits = mapOf(
            "w:강하다" to WordEdit("to be strong", "책임감이 강해요.", "Very responsible."),
            "w:줄이다" to WordEdit("to reduce", "", ""),
        )
        val sentenceEdits = mapOf(
            "s:학교에 가요" to SentenceEdit("오늘 학교에 가요.", "I go to school today."),
        )
        val json = JSONObject()
            .put("ankiWordEdits", WorkbookStore.writeWordEdits(wordEdits))
            .put("ankiSentenceEdits", WorkbookStore.writeSentenceEdits(sentenceEdits))

        assertEquals(wordEdits, WorkbookStore.readWordEdits(json))
        assertEquals(sentenceEdits, WorkbookStore.readSentenceEdits(json))
    }

    @Test
    fun emptyDraftAndDisplayGrammarHelpersWork() {
        val draft = WorkbookSession(id = 1L, createdAt = 1L)
        assertTrue(draft.isEmptyDraft)
        assertTrue(draft.displayGrammar.isEmpty())

        assertFalse(draft.copy(title = "4A pág. 84").isEmptyDraft)
        assertFalse(draft.copy(pagePhotos = listOf("pagina.jpg")).isEmptyDraft)

        val detected = draft.copy(detectedFocus = listOf("-느라고"))
        assertEquals(listOf("-느라고"), detected.displayGrammar)
        val chosen = detected.copy(focus = listOf("-다는 것이다", "-다는 점이다"))
        assertEquals(listOf("-다는 것이다", "-다는 점이다"), chosen.displayGrammar)
    }

    @Test
    fun nextPhotoNameAvoidsCollisions() {
        assertEquals("pagina.jpg", WorkbookStore.nextPhotoName("pagina", emptyList()))
        assertEquals("pagina_2.jpg", WorkbookStore.nextPhotoName("pagina", listOf("pagina.jpg")))
        assertEquals("pagina_3.jpg", WorkbookStore.nextPhotoName("pagina", listOf("pagina.jpg", "pagina_2.jpg")))
        assertEquals("pagina_3.jpg", WorkbookStore.nextPhotoName("pagina", listOf("pagina_2.jpg")))
    }
}
