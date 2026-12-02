package com.jorge.koreandiary

import com.jorge.koreandiary.ai.AzureOpenAIProvider
import com.jorge.koreandiary.ai.ClaudeProtocol
import com.jorge.koreandiary.ai.CorrectionParser
import com.jorge.koreandiary.ai.GeminiProvider
import com.jorge.koreandiary.ai.optText
import com.jorge.koreandiary.listen.ListenJson
import com.jorge.koreandiary.listen.ListenScriptParser
import com.jorge.koreandiary.listen.PcmAudio
import com.jorge.koreandiary.listen.SilenceSplitter
import com.jorge.koreandiary.listen.Wav
import com.jorge.koreandiary.voice.LiveEvent
import com.jorge.koreandiary.voice.LiveProtocol
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class JsonNullAndPcmTest {

    /** Simula el comportamiento de `org.json` en Android, donde `optString` devuelve `"null"` para `JSONObject.NULL`. */
    private class AndroidLikeJsonObject(raw: String) : JSONObject(raw) {
        override fun optString(key: String, defaultValue: String): String {
            if (has(key) && isNull(key)) return "null"
            return super.optString(key, defaultValue)
        }
    }

    @Test
    fun optTextIgnoraNullDeJsonYConservaEspaciosDeStreaming() {
        val o = AndroidLikeJsonObject("""{"nulo":null,"vacio":"","espacio":" ","ok":"hola"}""")
        assertNull(o.optText("nulo"))
        assertNull(o.optText("falta"))
        assertNull(o.optText("vacio"))
        assertEquals(" ", o.optText("espacio"))
        assertEquals("hola", o.optText("ok"))

        val arr = JSONArray("""[null,""," ","x"]""")
        assertNull(arr.optText(0))
        assertNull(arr.optText(1))
        assertEquals(" ", arr.optText(2))
        assertEquals("x", arr.optText(3))
    }

    @Test
    fun providersNoDevuelvenNullLiteralCuandoOutputTextEsNull() {
        val gemini = AndroidLikeJsonObject(
            """{"output_text":null,"steps":[{"content":[{"type":"text","text":"respuesta real"}]}]}"""
        )
        assertEquals("respuesta real", GeminiProvider.extractText(gemini))

        val azure = AndroidLikeJsonObject(
            """{"output_text":null,"output":[{"type":"message","content":[{"type":"output_text","text":"respuesta azure"}]}]}"""
        )
        assertEquals("respuesta azure", AzureOpenAIProvider.extractText(azure))
    }

    @Test
    fun listenYProtocolosIgnoranCamposNullEnJson() {
        val scriptJson = AndroidLikeJsonObject(
            """{"titulo":"제목","titulo_es":null,"segmentos":[{"texto":"안녕하세요.","es":null,"objetivos":[null],"pregunta":{"texto":"잘 지냈어요?","es":null,"objetivo":null}}]}"""
        )
        val script = ListenScriptParser.decode(scriptJson)
        assertEquals("제목", script.title)
        assertEquals("", script.titleEs)
        assertEquals(1, script.segments.size)
        assertEquals("", script.segments[0].es)
        assertTrue(script.segments[0].targets.isEmpty())

        val liveRaw = """{"serverContent":{"inputTranscription":{"text":null},"outputTranscription":{"text":null},"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm","data":null}}]}},"sessionResumptionUpdate":{"resumable":true,"newHandle":null}}"""
        assertTrue(LiveProtocol.parse(liveRaw).isEmpty())

        val audioJson = AndroidLikeJsonObject("""{"steps":[{"content":[{"type":"audio","data":null}]}]}""")
        assertNull(ListenJson.audio(audioJson))

        val corr = CorrectionParser.parse(
            """{"oraciones":[{"n":1,"texto":"오늘 빙수를 먹었어요.","tiempo":"pasado"}],"imagen":null,"nuevos":[{"ko":"빙수","es":null}]}"""
        )
        assertEquals("", corr.sceneImagePrompt)
        assertEquals("빙수", corr.sceneNew.single().es)

        val stream = ClaudeProtocol.Stream()
        stream.feed("""data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"hola"}}""")
        stream.feed("""data: {"type":"content_block_delta","delta":{"type":"text_delta","text":" "}}""")
        stream.feed("""data: {"type":"content_block_delta","delta":{"type":"text_delta","text":null}}""")
        stream.feed("""data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"mundo"}}""")
        assertEquals("hola mundo", stream.text())
    }

    @Test
    fun silenceSplitterConAudioCortoORateBajoSiempreDevuelveTodosLosRangos() {
        val tiny = PcmAudio(ByteArray(2), rate = 24_000)
        assertNull(SilenceSplitter.atPauses(tiny, listOf(10, 10, 10)))
        val splitTiny = SilenceSplitter.split(tiny, listOf(10, 10, 10))
        assertEquals(3, splitTiny.size)
        splitTiny.forEach { range -> tiny.slice(range) }

        val empty = PcmAudio(ByteArray(0), rate = 24_000)
        assertNull(SilenceSplitter.atPauses(empty, listOf(5, 5)))
        assertEquals(2, SilenceSplitter.split(empty, listOf(5, 5)).size)

        val lowRate = PcmAudio(ByteArray(100), rate = 10)
        assertNull(SilenceSplitter.atPauses(lowRate, listOf(5, 5)))
        assertEquals(2, SilenceSplitter.split(lowRate, listOf(5, 5)).size)

        assertEquals(listOf(0 until 2), SilenceSplitter.atPauses(tiny, listOf(10)))
    }

    @Test
    fun wavParseRechazaChunkConDesbordamientoDeEnteroSinExplotar() {
        val buf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt(16)
        buf.put("WAVE".toByteArray())
        buf.put("JUNK".toByteArray())
        buf.putInt(Int.MAX_VALUE - 4)
        buf.putInt(0)
        var failed = false
        try {
            Wav.parse(buf.array())
        } catch (e: IllegalArgumentException) {
            failed = true
        }
        assertTrue("Debe rechazar el WAV corrupto con IllegalArgumentException", failed)
    }
}
