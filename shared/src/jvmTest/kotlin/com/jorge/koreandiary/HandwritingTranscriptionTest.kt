package com.jorge.koreandiary

import com.jorge.koreandiary.ai.FixedResponses
import com.jorge.koreandiary.ai.HandwritingTranscriptionParser
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.Prompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Transcripción literal de hoja manuscrita por imagen (prompt, parser y respuesta fija). */
class HandwritingTranscriptionTest {

    @Test
    fun parseaJsonConLineasYConservaFaltasLiterales() {
        val raw = """
            {"lineas": [
                "오늘은 이상한 날이었어요",
                "가서 어버지만 일요일을",
                "점점심에 충국 식딩에 가고",
                "카드로만 주물해야 돼요"
            ]}
        """.trimIndent()
        val expected = listOf(
            "오늘은 이상한 날이었어요",
            "가서 어버지만 일요일을",
            "점점심에 충국 식딩에 가고",
            "카드로만 주물해야 돼요",
        ).joinToString("\n")
        assertEquals(expected, HandwritingTranscriptionParser.parse(raw))
    }

    @Test
    fun toleraBloqueMarkdownEscapesYEntradasNulas() {
        val raw = "Aquí está la transcripción:\n```json\n{\"lineas\": \\[\"어머니와 여동생은\", null, \"  \", \"여행을 갔어요.\"\\]}\n```"
        assertEquals("어머니와 여동생은\n여행을 갔어요.", HandwritingTranscriptionParser.parse(raw))
    }

    @Test
    fun aceptaFormatoAlternativoTextoYTextoPlanoSinJson() {
        assertEquals("첫째 줄\n둘째 줄", HandwritingTranscriptionParser.parse("""{"texto": "첫째 줄\n\n  둘째 줄  "}"""))
        assertEquals("오늘은 날씨가 좋아요.\n공원에 갔어요.", HandwritingTranscriptionParser.parse("```\n오늘은 날씨가 좋아요.\n\n공원에 갔어요.\n```"))
    }

    @Test(expected = ParseException::class)
    fun rechazaLineasVacias() {
        HandwritingTranscriptionParser.parse("""{"lineas": []}""")
    }

    @Test(expected = ParseException::class)
    fun rechazaJsonInvalido() {
        HandwritingTranscriptionParser.parse("""{"lineas": [sin cerrar""")
    }

    @Test(expected = ParseException::class)
    fun rechazaRespuestaVacia() {
        HandwritingTranscriptionParser.parse("   \n  ")
    }

    @Test
    fun promptProhibeCorregirYFuncionaConRespuestasFijas() {
        val prompt = Prompts.transcribeHandwriting()
        assertTrue("Debe pedir transcripción literal", "Transcribe literalmente" in prompt)
        assertTrue("Debe prohibir corregir faltas", "NO corrijas" in prompt)

        val fixed = FixedResponses.answer(prompt)
        val parsed = HandwritingTranscriptionParser.parse(fixed)
        assertEquals("어제 친구을 만나요.\n공원에 갔어요.", parsed)
    }
}
