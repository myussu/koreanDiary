package com.jorge.koreandiary

import com.jorge.koreandiary.ai.CorrectionRequest
import com.jorge.koreandiary.ai.GeminiProvider
import com.jorge.koreandiary.settings.AiTask
import com.jorge.koreandiary.settings.AppSettings
import com.jorge.koreandiary.settings.GeminiChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Los modelos de Gemini por defecto y cuánto piensan (D-30). */
class GeminiChoiceTest {

    @Test
    fun todoPiensaMuchoSiNoLoCambias() {
        val s = AppSettings()
        AiTask.entries.forEach { assertEquals("high", s.thinkingFor(it)) }
        listOf(s.geminiModel, s.explainModel, s.listenScriptModel).forEach { assertFalse(it, "flash" in it) }
    }

    @Test
    fun cadaTareaTieneSuNivel() {
        val s = AppSettings(geminiThinking = "medium", geminiMeaningThinking = "low")
        assertEquals("medium", s.thinkingFor(AiTask.REVIEW))
        assertEquals("low", s.thinkingFor(AiTask.MEANING))
        assertEquals("high", s.thinkingFor(AiTask.QUICK))
        // Un valor que no se conoce vale como el de siempre: Gemini lo rechazaría.
        assertEquals("high", s.copy(geminiThinking = "maximo").thinkingFor(AiTask.REVIEW))
        assertEquals("high", GeminiChoice.level(""))
        assertEquals("high", GeminiChoice.level(null))
    }

    @Test
    fun elPedidoLlevaElNivelYSinElEnElReintento() {
        val request = CorrectionRequest("hola", task = AiTask.QUICK)
        val body = GeminiProvider.body("gemini-helium", request, "low")
        assertEquals("low", body.getJSONObject("generation_config").getString("thinking_level"))
        assertEquals("gemini-helium", body.getString("model"))
        assertFalse(body.getBoolean("store"))
        assertFalse(GeminiProvider.body("otro", request, null).has("generation_config"))
    }

    @Test
    fun unaRevisionEsperaMasQueUnaAyudaRapida() {
        assertEquals(240_000, CorrectionRequest("foto").readTimeoutMs)
        assertEquals(120_000, CorrectionRequest("idea", task = AiTask.QUICK).readTimeoutMs)
        assertEquals(120_000, CorrectionRequest("palabra", task = AiTask.MEANING).readTimeoutMs)
    }

    @Test
    fun elFlashQueVeniaPorDefectoSeCambiaUnaSolaVez() {
        val before = AppSettings(geminiModel = "gemini-3.5-flash-lite", explainModel = "gemini-3.8-flash", listenScriptModel = "gemini-3.8-flash")
        val after = GeminiChoice.upgrade(before, done = false)
        assertEquals(AppSettings().geminiModel, after.geminiModel)
        assertEquals(AppSettings().explainModel, after.explainModel)
        assertEquals(AppSettings().listenScriptModel, after.listenScriptModel)
        // Escrito a mano después, se queda.
        assertEquals(before, GeminiChoice.upgrade(before, done = true))
        // Lo que elegiste tú no se toca nunca.
        val mine = AppSettings(geminiModel = "gemini-4-hydrogen", explainModel = "gemini-3.5-flash-lite")
        assertEquals(mine, GeminiChoice.upgrade(mine, done = false))
        assertTrue(GeminiChoice.LEVELS.map { it.first }.containsAll(listOf("low", "medium", "high")))
    }
}
