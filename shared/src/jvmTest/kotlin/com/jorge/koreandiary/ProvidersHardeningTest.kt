package com.jorge.koreandiary

import com.jorge.koreandiary.ai.AzureOpenAIProvider
import com.jorge.koreandiary.ai.ClaudeProvider
import com.jorge.koreandiary.ai.CorrectionRequest
import com.jorge.koreandiary.ai.FixedResponses
import com.jorge.koreandiary.ai.GeminiProvider
import com.jorge.koreandiary.ai.ImageAttachment
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.ProviderException
import com.jorge.koreandiary.ai.WorkbookExercise
import com.jorge.koreandiary.ai.WorkbookParser
import kotlinx.coroutines.runBlocking
import com.jorge.koreandiary.workbook.LessonContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Endurecimiento de proveedores HTTP (M17) y soporte multi-imagen para páginas consecutivas del workbook. */
class ProvidersHardeningTest {

    @Test
    fun nonHttpEndpointThrowsProviderExceptionInsteadOfClassCast() = runBlocking {
        val provider = AzureOpenAIProvider(
            endpoint = "file:///tmp/no-es-http",
            apiKey = "test-key",
            deployment = "gpt-test",
            effort = "low",
        )
        val error = runCatching { provider.complete(CorrectionRequest("hola")) }.exceptionOrNull()
        assertTrue("Debe fallar como ProviderException y no ClassCastException: $error", error is ProviderException)
    }

    @Test
    fun multiImageRequestsPreserveOrderAcrossGeminiAzureAndClaude() {
        val req = CorrectionRequest(
            prompt = "Lee ambas páginas.",
            image = byteArrayOf(1, 2, 3),
            imageMime = "image/jpeg",
            extraImages = listOf(
                ImageAttachment(byteArrayOf(4, 5, 6), "image/jpeg"),
                ImageAttachment(byteArrayOf(7, 8, 9), "image/png"),
            ),
        )
        assertEquals(3, req.allImages.size)

        // Gemini: texto + 3 bloques "image" en orden.
        val gemini = GeminiProvider.buildInput(req)
        assertEquals(4, gemini.length())
        assertEquals("text", gemini.getJSONObject(0).getString("type"))
        assertEquals("AQID", gemini.getJSONObject(1).getString("data"))
        assertEquals("BAUG", gemini.getJSONObject(2).getString("data"))
        assertEquals("image/png", gemini.getJSONObject(3).getString("mime_type"))
        assertEquals("BwgJ", gemini.getJSONObject(3).getString("data"))

        // Azure: input_text + 3 input_image en orden.
        val azure = AzureOpenAIProvider.buildContent(req)
        assertEquals(4, azure.length())
        assertEquals("input_text", azure.getJSONObject(0).getString("type"))
        assertEquals("data:image/jpeg;base64,AQID", azure.getJSONObject(1).getString("image_url"))
        assertEquals("data:image/jpeg;base64,BAUG", azure.getJSONObject(2).getString("image_url"))
        assertEquals("data:image/png;base64,BwgJ", azure.getJSONObject(3).getString("image_url"))

        // Claude: 3 bloques de imagen primero y texto al final.
        val claude = ClaudeProvider.buildContent(req)
        assertEquals(4, claude.length())
        assertEquals("AQID", claude.getJSONObject(0).getJSONObject("source").getString("data"))
        assertEquals("BAUG", claude.getJSONObject(1).getJSONObject("source").getString("data"))
        assertEquals("BwgJ", claude.getJSONObject(2).getJSONObject("source").getString("data"))
        assertEquals("Lee ambas páginas.", claude.getJSONObject(3).getString("text"))
    }

    @Test
    fun multiPageWorkbookPromptsWorkWithFixedResponsesAndParsers() {
        val hintsPrompt = Prompts.workbookHints("3A", 3, listOf("-느라고"), LessonContext.Studied(), pageCount = 2)
        assertTrue(hintsPrompt.contains("2 imágenes"))
        assertTrue(hintsPrompt.contains("páginas consecutivas"))
        val hints = WorkbookParser.parseHints(FixedResponses.answer(hintsPrompt))
        assertTrue(hints.exercises.isNotEmpty())

        val reviewPrompt = Prompts.workbookReview(
            level = "3A",
            standardLevel = 3,
            exercises = listOf(WorkbookExercise("1", "Completa", emptyList(), "답")),
            lesson = listOf("-느라고"),
            pageCount = 2,
        )
        assertTrue(reviewPrompt.contains("2 imágenes"))
        val review = WorkbookParser.parseReview(FixedResponses.answer(reviewPrompt))
        assertTrue(review.items.isNotEmpty())
    }
}
