package com.jorge.koreandiary

import com.jorge.koreandiary.anki.SentenceEdit
import com.jorge.koreandiary.ui.readLimitedTextFile
import com.jorge.koreandiary.update.Updater
import com.jorge.koreandiary.workbook.WorkbookStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

/** Pruebas del bloque 4 para validación estricta del actualizador (A4), TXT (M18) y multi-foto del workbook. */
class UpdateAndImportHardeningTest {

    @Test
    fun parseReleaseInfoValidatesStrictHex64Sha256AndNullFields() {
        val validHex = "a1b2c3d4".repeat(8)
        val valid = Updater.parseReleaseInfo(
            """{"versionCode":120,"versionName":"0.1.120","commit":"abc1234","notes":"mejoras","sha256":"  $validHex  ","size":12345}""",
        )
        assertEquals(120L, valid.versionCode)
        assertEquals(validHex, valid.sha256)
        assertEquals("0.1.120", valid.versionName)
        assertEquals(12345L, valid.size)

        val nonHex64 = Updater.parseReleaseInfo(
            """{"versionCode":121,"versionName":null,"commit":null,"notes":null,"sha256":"${"z".repeat(64)}"}""",
        )
        assertNull("Un sha256 de 64 caracteres no hex debe rechazarse", nonHex64.sha256)
        assertEquals("?", nonHex64.versionName)
        assertEquals("", nonHex64.commit)
        assertEquals("", nonHex64.notes)

        val shortSha = Updater.parseReleaseInfo("""{"versionCode":122,"sha256":"abcd"}""")
        assertNull(shortSha.sha256)
    }

    @Test
    fun readLimitedTextFileHandlesBomUtf16AndRejectsOversizedFiles() {
        val utf8WithBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "한국어\n문법".toByteArray(Charsets.UTF_8)
        assertEquals("한국어\n문법", readLimitedTextFile(ByteArrayInputStream(utf8WithBom)))

        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "가다\r\n먹다".toByteArray(Charsets.UTF_16LE)
        assertEquals("가다\r\n먹다", readLimitedTextFile(ByteArrayInputStream(utf16Le)))

        val utf16Be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "학교".toByteArray(Charsets.UTF_16BE)
        assertEquals("학교", readLimitedTextFile(ByteArrayInputStream(utf16Be)))

        val oversized = ByteArray(5 * 1024 * 1024 + 1024) { 'a'.code.toByte() }
        val error = runCatching { readLimitedTextFile(ByteArrayInputStream(oversized)) }.exceptionOrNull()
        assertTrue("Debe rechazar archivos mayores a 5 MB con IOException: $error", error is IOException)
    }

    @Test
    fun workbookPhotoListSupportsMultiplePagesAndLegacySingleField() {
        val multi = JSONObject("""{"pagePhoto":"pagina.jpg","pagePhotos":["pagina.jpg","pagina_2.jpg",null,"  "]}""")
        assertEquals(listOf("pagina.jpg", "pagina_2.jpg"), WorkbookStore.readPhotoList(multi, "pagePhotos", "pagePhoto"))

        val legacy = JSONObject("""{"pagePhoto":"pagina.jpg"}""")
        assertEquals(listOf("pagina.jpg"), WorkbookStore.readPhotoList(legacy, "pagePhotos", "pagePhoto"))

        val empty = JSONObject("""{"pagePhoto":null}""")
        assertEquals(emptyList<String>(), WorkbookStore.readPhotoList(empty, "pagePhotos", "pagePhoto"))

        assertEquals("pagina.jpg", WorkbookStore.nextPhotoName("pagina", emptyList()))
        assertEquals("pagina_2.jpg", WorkbookStore.nextPhotoName("pagina", listOf("pagina.jpg")))
        // Si se quitó la primera foto y quedó pagina_2.jpg, avanza a pagina_3.jpg sin colisionar ni reusar nombres viejos.
        assertEquals("pagina_3.jpg", WorkbookStore.nextPhotoName("pagina", listOf("pagina_2.jpg")))
        assertEquals("pagina_3.jpg", WorkbookStore.nextPhotoName("pagina", listOf("pagina.jpg", "pagina_2.jpg")))
        assertEquals("pagina_3.jpg", WorkbookStore.nextPhotoName("pagina", listOf("pagina_2.jpg", "pagina.jpg")))
    }

    @Test
    fun workbookSentenceEditsRoundTripThroughJson() {
        val original = mapOf(
            "s:못 갔어요" to SentenceEdit("숙제를 하느라고 못 갔어요.", "I couldn't go because I was doing homework."),
            "s:먹었어요" to SentenceEdit("아침을 먹었어요.", ""),
        )
        val payload = JSONObject().put("ankiSentenceEdits", WorkbookStore.writeSentenceEdits(original))
        assertEquals(original, WorkbookStore.readSentenceEdits(payload))
        assertEquals(emptyMap<String, SentenceEdit>(), WorkbookStore.readSentenceEdits(JSONObject()))
        assertEquals(emptyMap<String, SentenceEdit>(), WorkbookStore.readSentenceEdits(JSONObject().put("ankiSentenceEdits", JSONObject.NULL)))
    }
}
