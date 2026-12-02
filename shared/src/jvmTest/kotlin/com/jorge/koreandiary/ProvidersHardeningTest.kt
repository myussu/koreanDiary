package com.jorge.koreandiary

import com.jorge.koreandiary.ai.AzureOpenAIProvider
import com.jorge.koreandiary.ai.CorrectionRequest
import com.jorge.koreandiary.ai.ProviderException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/** Endurecimiento de proveedores HTTP (M17): rechaza esquemas no HTTP sin ClassCastException. */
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
}
