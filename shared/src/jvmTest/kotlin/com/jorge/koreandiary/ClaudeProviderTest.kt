package com.jorge.koreandiary

import com.jorge.koreandiary.ai.ClaudeClient
import com.jorge.koreandiary.ai.ClaudeProtocol
import com.jorge.koreandiary.ai.HttpProviderException
import com.jorge.koreandiary.ai.ProviderException
import com.jorge.koreandiary.settings.AppSettings
import com.jorge.koreandiary.settings.ExplainOption
import com.jorge.koreandiary.settings.ProviderId
import com.jorge.koreandiary.workbook.WorkbookPractice
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Claude como proveedor para revisar el diario y el workbook (pedido por Jorge el 2026-11-30). */
class ClaudeProviderTest {

    @Test
    fun theRequestStreamsWithEffortAndFallbacks() {
        val content = JSONArray()
            .put(ClaudeProtocol.imageBlock(byteArrayOf(1, 2, 3), "image/jpeg"))
            .put(ClaudeProtocol.textBlock("Revisa la foto."))
        val body = ClaudeProtocol.textRequest(ClaudeClient.DEFAULT_TEXT_MODEL, content, 32_000, "high", fallbacks = true)
        assertEquals("claude-opus-5-5", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertEquals("high", body.getJSONObject("output_config").getString("effort"))
        assertEquals("default", body.getString("fallbacks"))
        // Sin pensamiento configurado (en Opus 5.5 no se apaga) ni temperatura (la API 2026-10-21 la rechaza).
        assertFalse(body.has("thinking"))
        assertFalse(body.has("temperature"))
        val blocks = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals("image/jpeg", blocks.getJSONObject(0).getJSONObject("source").getString("media_type"))
        assertEquals("AQID", blocks.getJSONObject(0).getJSONObject("source").getString("data"))
        assertEquals("Revisa la foto.", blocks.getJSONObject(1).getString("text"))
        // Haiku 5.5 no tiene respaldo en el servidor: ahí no se pide.
        assertTrue(ClaudeProtocol.supportsFallbacks("claude-opus-5-5"))
        assertFalse(ClaudeProtocol.supportsFallbacks("claude-haiku-5-5"))
        assertFalse(ClaudeProtocol.textRequest("claude-haiku-5-5", content, 32_000, null, fallbacks = false).has("fallbacks"))
    }

    private fun stream(vararg events: String): ClaudeProtocol.Stream {
        val s = ClaudeProtocol.Stream()
        events.forEach { e ->
            s.feed("event: ${JSONObject(e).getString("type")}")
            s.feed("data: $e")
            s.feed("")
        }
        return s
    }

    @Test
    fun theTextIsJoinedAndTheThinkingSkipped() {
        val s = stream(
            """{"type":"message_start","message":{"id":"msg_1","model":"claude-opus-5-5","usage":{"input_tokens":1200}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":""}}""",
            """{"type":"ping"}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"{\"ok\""}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":": true}"}}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":40}}""",
            """{"type":"message_stop"}""",
        )
        assertEquals("{\"ok\": true}", s.text())
    }

    @Test
    fun aFallbackMidStreamContinuesTheSameText() {
        // El filtro frenó al primer modelo a mitad de camino: el segundo sigue desde lo ya escrito.
        val s = stream(
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"{\"rev\": "}}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"fallback"}}""",
            """{"type":"content_block_start","index":2,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":2,"delta":{"type":"text_delta","text":"[]}"}}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":12}}""",
        )
        assertEquals("{\"rev\": []}", s.text())
    }

    @Test
    fun aRefusalACutAndAnOverloadSayWhatHappened() {
        val refused = stream("""{"type":"message_delta","delta":{"stop_reason":"refusal"},"usage":{"output_tokens":0}}""")
        assertTrue(assertThrows(ProviderException::class.java) { refused.text() }.message!!.contains("no quiso responder"))
        val cut = stream(
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"{\"rev\": ["}}""",
            """{"type":"message_delta","delta":{"stop_reason":"max_tokens"},"usage":{"output_tokens":32000}}""",
        )
        assertTrue(assertThrows(ProviderException::class.java) { cut.text() }.message!!.contains("32000"))
        val busy = stream("""{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""")
        assertEquals(529, assertThrows(HttpProviderException::class.java) { busy.text() }.code)
        assertThrows(ProviderException::class.java) { stream().text() }
    }

    @Test
    fun claudeIsAnotherModelForThePhoto() {
        val models = WorkbookPractice.models(
            ProviderId.CLAUDE, geminiReady = true, azureReady = false, explainModel = "gemini-3.8-flash",
            geminiModel = "gemini-3.5-flash-lite", azureDeployment = "", claudeReady = true, claudeModel = "claude-opus-5-5",
        )
        assertEquals(listOf("Claude", "gemini-3.8-flash", "gemini-3.5-flash-lite"), models.map { it.label })
        // Con Gemini elegido, Claude queda al final para «Probar con …».
        val gemini = WorkbookPractice.models(ProviderId.GEMINI, true, false, "gemini-3.8-flash", "gemini-3.5-flash-lite", "", claudeReady = true, claudeModel = "claude-opus-5-5")
        assertEquals(ExplainOption(ProviderId.CLAUDE, "claude-opus-5-5"), gemini.last())
        assertEquals(30, AppSettings().dailyLimit(ProviderId.CLAUDE))
        assertEquals("claude-opus-5-5", AppSettings().claudeTextModel)
        assertEquals("high", AppSettings().claudeEffort)
    }
}
