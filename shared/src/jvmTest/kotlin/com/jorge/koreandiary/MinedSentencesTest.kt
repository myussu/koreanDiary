package com.jorge.koreandiary

import com.jorge.koreandiary.ai.AudioAttachment
import com.jorge.koreandiary.ai.AzureOpenAIProvider
import com.jorge.koreandiary.ai.ClaudeProvider
import com.jorge.koreandiary.ai.CorrectionRequest
import com.jorge.koreandiary.ai.FixedResponses
import com.jorge.koreandiary.ai.GeminiProvider
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.ProviderException
import com.jorge.koreandiary.anki.CardAudio
import com.jorge.koreandiary.anki.GrammarNote
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.listen.SpeechParts
import com.jorge.koreandiary.listen.WavFile
import com.jorge.koreandiary.listen.WavWriter
import com.jorge.koreandiary.mining.ClipRange
import com.jorge.koreandiary.mining.MinedCards
import com.jorge.koreandiary.mining.MinedSentence
import com.jorge.koreandiary.mining.MiningParser
import com.jorge.koreandiary.mining.MiningPrompts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/** «+ Agregar oración»: de un texto, una foto o un audio a tarjetas de Anki (D-35). */
class MinedSentencesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `lee las oraciones con su gramática, sus palabras y su aviso`() {
        val raw = """
            Aquí tienes: {"oraciones": [
              {"ko": "한국어는  배우면 배울수록 재미있어요.", "en": "The more you learn Korean, the more fun it is.",
               "gramatica": [{"f": "-(으)ㄹ수록", "s": "cuanto más… más…"}, {"f": "", "s": "nada"}],
               "palabras": [{"f": "배우다", "s": "aprender"}, {"f": "재미있다", "s": null}], "ojo": null},
              {"ko": "친구을 만났어요.", "en": null, "ojo": "Sería «친구를»."},
              {"ko": "Hello", "en": "Hello"}
            ]}
        """.trimIndent()
        val (first, second) = MiningParser.parse(raw).also { assertEquals(2, it.size) }
        assertEquals("한국어는 배우면 배울수록 재미있어요.", first.korean)
        assertEquals(listOf(GrammarNote("-(으)ㄹ수록", "cuanto más… más…")), first.grammar)
        assertEquals(mapOf("배우다" to "aprender"), first.words)
        assertNull(first.warning)
        assertEquals("친구을 만났어요.", second.korean)
        assertEquals("", second.english)
        assertEquals("Sería «친구를».", second.warning)
    }

    @Test
    fun `sin oraciones es una lista vacía y sin la lista es un error`() {
        assertEquals(emptyList<MinedSentence>(), MiningParser.parse("""{"oraciones": []}"""))
        assertThrows(ParseException::class.java) { MiningParser.parse("""{"items": []}""") }
        assertThrows(ParseException::class.java) { MiningParser.parse("No puedo oír el audio.") }
    }

    @Test
    fun `un trozo de audio que no existe deja la oración sin su audio`() {
        val raw = """{"oraciones": [{"ko": "하나", "a": 1, "b": 2}, {"ko": "둘", "a": 3, "b": 9}, {"ko": "셋", "a": 2, "b": 1}, {"ko": "넷", "a": 3}]}"""
        assertEquals(listOf(1 to 2, 0 to 0, 0 to 0, 3 to 3), MiningParser.parse(raw, parts = 3).map { it.from to it.to })
        assertTrue(MiningParser.parse(raw).all { it.from == 0 })
    }

    @Test
    fun `cada oración recibe su trozo y dos en el mismo se separan por la pausa`() {
        val file = voice(300, 1000, 260, 1000, 600, 800, 300)
        val wav = WavFile(file)
        val parts = SpeechParts.find(wav.loudness())
        assertEquals(2, parts.size)
        val sentences = listOf(
            MinedSentence("가나다라마", "", from = 1, to = 1),
            MinedSentence("바사아자차", "", from = 1, to = 1),
            MinedSentence("카타파하", "", from = 2, to = 2),
            MinedSentence("모름", ""),
        )
        val (a, b, c, none) = MinedCards.ranges(sentences, parts, wav)
        assertEquals(a!!.toMs.toDouble(), b!!.fromMs.toDouble(), 25.0)
        assertTrue("$a", a.toMs in 1300..1560)
        assertEquals(ClipRange(parts[1].fromMs, parts[1].toMs), c)
        assertNull(none)
    }

    @Test
    fun `si no se distinguen, las dos llevan el trozo entero`() {
        val wav = WavFile(voice(300, 2000, 300))
        val parts = SpeechParts.find(wav.loudness())
        val whole = ClipRange(parts[0].fromMs, parts[0].toMs)
        val two = List(2) { MinedSentence("가나다", "", from = 1, to = 1) }
        assertEquals(listOf(whole, whole), MinedCards.ranges(two, parts, wav))
    }

    @Test
    fun `Inicio y Fin no se salen de la grabación ni se cruzan`() {
        val r = ClipRange(1000, 2000)
        assertEquals(ClipRange(800, 2000), r.moved(from = -200, total = 5000))
        assertEquals(ClipRange(1000, 2200), r.moved(to = 200, total = 5000))
        assertEquals(ClipRange(0, 2000), r.moved(from = -9000, total = 5000))
        assertEquals(ClipRange(1000, 5000), r.moved(to = 9000, total = 5000))
        assertEquals(ClipRange(1700, 2000), r.moved(from = 9000, total = 5000))
        r.moved(to = -9000, total = 5000).let { assertTrue("$it", it.fromMs >= 0 && it.lengthMs >= ClipRange.MIN_MS) }
    }

    @Test
    fun `sin IA el texto se separa en oraciones`() {
        assertEquals(
            listOf("오늘은 날씨가 좋아요.", "그래서 공원에 갔어요!", "뭐 해요?", "밥 먹어요."),
            MinedCards.split("1) 오늘은 날씨가 좋아요. 그래서 공원에 갔어요!\n가: 뭐 해요?\n나: 밥 먹어요.\n(repite)\n가: 뭐 해요?"),
        )
        assertEquals(emptyList<String>(), MinedCards.split("solo español"))
    }

    @Test
    fun `la tarjeta lleva la fuente, la etiqueta y su gramática`() {
        val card = MinedCards.card(" 공원에 갔어요. ", "I went to the park.", listOf(GrammarNote("-았/었어요", "pasado")), emptyMap(), "", "2026-12", null, null)
        assertEquals("공원에 갔어요.", card.sentence)
        assertEquals("KoreanDiary", card.source)
        assertTrue(MinedCards.TAG in card.tags && "added::2026-12" in card.tags)
        assertTrue(MaruCards.sentenceFields(card, "[sound:x.wav]").values.any { "[sound:x.wav]" in it })
    }

    @Test
    fun `la que trae su audio no se le pide a la voz de Gemini`() {
        val base = MinedCards.card("하나예요.", "", emptyList(), emptyMap(), "", "2026-12", null, null)
        val other = base.copy(sentence = "둘이에요.")
        assertEquals(listOf("둘이에요."), CardAudio.texts(emptyList(), listOf(base.copy(clip = File("a.wav")), other)))
        val wav = WavFile(voice(100, 900))
        assertEquals(CardAudio.clipName(wav.slice(0, 500)), CardAudio.clipName(wav.slice(0, 500)))
        assertTrue(CardAudio.clipName(wav.slice(0, 500)) != CardAudio.clipName(wav.slice(0, 700)))
    }

    @Test
    fun `a Gemini cada trozo le llega después de su número`() {
        val request = CorrectionRequest("p", audio = listOf(AudioAttachment("[1]", byteArrayOf(1)), AudioAttachment("[2]", byteArrayOf(2))))
        val input = GeminiProvider.buildInput(request)
        assertEquals(listOf("text", "text", "audio", "text", "audio"), (0 until input.length()).map { input.getJSONObject(it).getString("type") })
        assertEquals("[2]", input.getJSONObject(3).getString("text"))
        assertEquals("audio/wav", input.getJSONObject(4).getString("mime_type"))
        assertEquals("Ag==", input.getJSONObject(4).getString("data"))
    }

    @Test
    fun `Azure y Claude dicen que no oyen audios en vez de contestar`() = runBlocking {
        val request = CorrectionRequest("p", audio = listOf(AudioAttachment("[1]", byteArrayOf(1))))
        for (p in listOf(AzureOpenAIProvider("x.openai.azure.com", "d", "k", "low"), ClaudeProvider("k", "claude-opus-5-6", "low"))) {
            val e = runCatching { p.complete(request) }.exceptionOrNull()
            assertTrue("$e", e is ProviderException && "Gemini" in e.message.orEmpty())
        }
    }

    @Test
    fun `las respuestas fijas siguen a cada pedido`() {
        fun fixed(prompt: String, parts: Int = 0) = MiningParser.parse(FixedResponses.answer(prompt), parts)
        assertEquals(listOf("공원에 갔어요.", "친구을 만났어요."), fixed(MiningPrompts.text("3A", "공원에 갔어요.\n친구을 만났어요.")).map { it.korean })
        assertEquals(listOf("하나예요.", "둘이에요."), fixed(MiningPrompts.complete("3A", listOf("하나예요.", "둘이에요."))).map { it.korean })
        assertEquals(2, fixed(MiningPrompts.photo("3A", 1)).size)
        assertEquals(listOf(1, 2, 3), fixed(MiningPrompts.audio("3A", 3), parts = 3).map { it.from })
        assertEquals(1, fixed(MiningPrompts.audio("3A", 1), parts = 1).size)
    }

    private fun voice(vararg ms: Int): File {
        val rate = 24_000
        val file = folder.newFile()
        WavWriter(file, rate).use { w ->
            ms.forEachIndexed { i, length ->
                val pcm = ByteArray(rate * length / 1000 * 2)
                for (k in 0 until pcm.size / 2) {
                    val v = if (i % 2 == 1) (6000 * sin(2 * PI * 220 * k / rate)).toInt() else 0
                    pcm[2 * k] = v.toByte()
                    pcm[2 * k + 1] = (v shr 8).toByte()
                }
                w.write(pcm)
            }
        }
        return file
    }
}
