package com.jorge.koreandiary.ai

import com.jorge.koreandiary.settings.AiTask
import com.jorge.koreandiary.settings.GeminiChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Una imagen adjunta a un pedido (PNG o JPEG). */
data class ImageAttachment(val bytes: ByteArray, val mime: String = "image/png")

/** Un trozo de audio adjunto (WAV) y el texto que va justo antes, para que la IA sepa cuál es: «[3]». */
class AudioAttachment(val label: String, val wav: ByteArray)

/**
 * [image]: PNG o JPEG; [imageMime] dice cuál.
 * [extraImages]: páginas adicionales en orden (p. ej. un ejercicio del workbook que sigue en la otra página).
 * [task]: para qué es; decide cuánto piensa Gemini y cuánto se espera (D-30).
 */
data class CorrectionRequest(
    val prompt: String,
    val image: ByteArray? = null,
    val imageMime: String = "image/png",
    val extraImages: List<ImageAttachment> = emptyList(),
    val task: AiTask = AiTask.REVIEW,
    /** Solo lo oye Gemini; los demás avisan ([refuseAudio]). */
    val audio: List<AudioAttachment> = emptyList(),
) {
    /**
     * Cuánto se espera la respuesta. Una revisión pensada a fondo tardó hasta un minuto con una página corta: con dos fotos
     * llenas, 2 minutos podían no alcanzar, y Google cobra igual lo que se corta.
     */
    val readTimeoutMs: Int get() = if (task == AiTask.REVIEW) 240_000 else 120_000

    /** Todas las imágenes del pedido en orden (principal primero, luego adicionales). */
    val allImages: List<ImageAttachment>
        get() = buildList {
            image?.let { add(ImageAttachment(it, imageMime)) }
            addAll(extraImages)
        }
}

/**
 * Capa intermedia: cada proveedor (Gemini, Azure, Claude, un servidor propio...) implementa esto
 * y devuelve el texto crudo de la respuesta. El parseo es común (CorrectionParser).
 */
interface CorrectionProvider {
    val id: String
    suspend fun complete(request: CorrectionRequest): String
}

open class ProviderException(message: String, val offline: Boolean = false) : Exception(message)

/** Para la IA que no oye audio: mejor avisar que contestar sin haberlo oído. */
internal fun CorrectionRequest.refuseAudio(provider: String) {
    if (audio.isNotEmpty()) throw ProviderException("$provider no puede oír audios: para eso hace falta Gemini (Ajustes › IA).")
}

private const val MAX_JSON_RESPONSE_BYTES = 16 * 1024 * 1024
private const val MAX_ERROR_RESPONSE_BYTES = 256 * 1024

private fun openHttp(url: String, readTimeoutMs: Int): HttpURLConnection {
    val raw = try {
        URL(url).openConnection()
    } catch (e: IOException) {
        throw ProviderException("No se pudo conectar: ${e.message}", offline = true)
    } catch (e: IllegalArgumentException) {
        throw ProviderException("Dirección inválida: ${e.message}")
    }
    val conn = raw as? HttpURLConnection
        ?: throw ProviderException("La dirección debe usar HTTP o HTTPS.")
    return conn.apply {
        requestMethod = "POST"
        connectTimeout = 15_000
        readTimeout = readTimeoutMs
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
    }
}

private fun readLimitedUtf8(stream: java.io.InputStream?, maxBytes: Int, providerName: String): String {
    if (stream == null) return ""
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    stream.use { input ->
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > maxBytes) throw ProviderException("$providerName devolvió una respuesta demasiado grande.")
            out.write(buf, 0, n)
        }
    }
    return out.toString(Charsets.UTF_8.name())
}

/** POST JSON con manejo uniforme de errores. Devuelve el cuerpo de la respuesta ya parseado. */
internal fun postJson(
    url: String,
    headers: Map<String, String>,
    body: JSONObject,
    providerName: String,
    readTimeoutMs: Int = 120_000,
): JSONObject {
    val conn = openHttp(url, readTimeoutMs).apply {
        headers.forEach { (k, v) -> setRequestProperty(k, v) }
    }
    try {
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val ok = code in 200..299
        val text = readLimitedUtf8(
            if (ok) conn.inputStream else conn.errorStream,
            if (ok) MAX_JSON_RESPONSE_BYTES else MAX_ERROR_RESPONSE_BYTES,
            providerName,
        )
        if (!ok) {
            val message = errorMessage(text)
            throw HttpProviderException(code, "$providerName respondió $code: ${message ?: text.take(300)}")
        }
        return JSONObject(text)
    } catch (e: org.json.JSONException) {
        throw ProviderException("$providerName devolvió una respuesta que no es JSON.")
    } catch (e: java.net.UnknownHostException) {
        throw ProviderException("Sin conexión o endpoint incorrecto (${e.message}).", offline = true)
    } catch (e: java.net.SocketTimeoutException) {
        // Con internet funcionando: la IA tardó más que el límite. No es «sin conexión».
        throw ProviderException("$providerName tardó demasiado en responder. Inténtalo otra vez.")
    } catch (e: IOException) {
        throw ProviderException("Sin conexión: ${e.message}", offline = true)
    } finally {
        conn.disconnect()
    }
}

class HttpProviderException(val code: Int, message: String) : ProviderException(message)

/**
 * Un POST que responde en streaming (eventos SSE, como Claude): cada línea va a [onLine] apenas llega. El
 * límite de lectura es entre línea y línea, no para toda la respuesta: un pensamiento largo no lo corta
 * porque el servidor manda `ping` mientras tanto. Los errores, como en [postJson].
 */
fun postStream(
    url: String,
    headers: Map<String, String>,
    body: JSONObject,
    providerName: String,
    readTimeoutMs: Int = 120_000,
    checkActive: () -> Unit = {},
    onOpen: (HttpURLConnection) -> Unit = {},
    onLine: (String) -> Unit,
) {
    val conn = openHttp(url, readTimeoutMs).apply {
        setRequestProperty("Accept", "text/event-stream")
        headers.forEach { (k, v) -> setRequestProperty(k, v) }
    }
    onOpen(conn)
    try {
        checkActive()
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        if (code !in 200..299) {
            val text = readLimitedUtf8(conn.errorStream, MAX_ERROR_RESPONSE_BYTES, providerName)
            throw HttpProviderException(code, "$providerName respondió $code: ${errorMessage(text) ?: text.take(300)}")
        }
        var totalChars = 0
        conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            while (true) {
                checkActive()
                val line = reader.readLine() ?: break
                totalChars += line.length + 1
                if (totalChars > MAX_JSON_RESPONSE_BYTES) {
                    throw ProviderException("$providerName devolvió una respuesta demasiado grande.")
                }
                onLine(line)
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: java.net.UnknownHostException) {
        throw ProviderException("Sin conexión o endpoint incorrecto (${e.message}).", offline = true)
    } catch (e: java.net.SocketTimeoutException) {
        throw ProviderException("$providerName tardó demasiado en responder. Inténtalo otra vez.")
    } catch (e: IOException) {
        checkActive()
        throw ProviderException("Sin conexión: ${e.message}", offline = true)
    } finally {
        conn.disconnect()
    }
}

/**
 * El `error.message` de una respuesta de error, o null. Gemini lo manda dentro de una lista
 * (`[{"error": {…}}]`): antes solo se buscaba en un objeto y la pantalla mostraba el JSON entero.
 */
fun errorMessage(text: String): String? = runCatching {
    val t = text.trim()
    val o = if (t.startsWith("[")) JSONArray(t).optJSONObject(0) else JSONObject(t)
    o?.optJSONObject("error")?.optText("message")?.trim()?.takeIf { it.isNotEmpty() }
}.getOrNull()

/**
 * Gemini por la Interactions API (v1beta). La capa gratuita de Google AI Studio basta para un diario.
 * [thinking]: cuánto piensa en cada tipo de pedido (low, medium o high; Ajustes › IA).
 */
class GeminiProvider(
    private val apiKey: String,
    private val model: String,
    private val thinking: (AiTask) -> String = { GeminiChoice.HIGH },
) : CorrectionProvider {
    override val id = "gemini"

    override suspend fun complete(request: CorrectionRequest): String = withContext(Dispatchers.IO) {
        val headers = mapOf("x-goog-api-key" to apiKey, "Api-Revision" to API_REVISION)
        val json = try {
            postJson(ENDPOINT, headers, body(model, request, thinking(request.task)), "Gemini", request.readTimeoutMs)
        } catch (e: HttpProviderException) {
            // Un modelo que no admite ese nivel (o ninguno) contesta 400: se le deja el suyo.
            if (e.code == 400 && e.message?.contains("thinking", ignoreCase = true) == true) {
                postJson(ENDPOINT, headers, body(model, request, null), "Gemini", request.readTimeoutMs)
            } else {
                throw e
            }
        }
        extractText(json) ?: throw ProviderException("Gemini no devolvió texto.")
    }

    companion object {
        internal const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/interactions"
        internal const val API_REVISION = "2026-05-20"

        /** [thinking] en null: el nivel que traiga el modelo. */
        internal fun body(model: String, request: CorrectionRequest, thinking: String?): JSONObject = JSONObject()
            .put("model", model)
            .put("input", buildInput(request))
            // No guardar la conversación en los servidores de Google.
            .put("store", false)
            .apply { if (thinking != null) put("generation_config", JSONObject().put("thinking_level", thinking)) }

        internal fun buildInput(request: CorrectionRequest): JSONArray {
            val input = JSONArray().put(JSONObject().put("type", "text").put("text", request.prompt))
            for (img in request.allImages) {
                input.put(
                    JSONObject().put("type", "image").put("mime_type", img.mime)
                        .put("data", java.util.Base64.getEncoder().encodeToString(img.bytes))
                )
            }
            for (a in request.audio) {
                input.put(JSONObject().put("type", "text").put("text", a.label))
                input.put(
                    JSONObject().put("type", "audio").put("mime_type", "audio/wav")
                        .put("data", java.util.Base64.getEncoder().encodeToString(a.wav))
                )
            }
            return input
        }

        /** Interactions API: steps[].content[] con type "text". Acepta también el formato de generateContent. */
        internal fun extractText(json: JSONObject): String? {
            json.optText("output_text")?.takeIf { it.isNotBlank() }?.let { return it }
            val steps = json.optJSONArray("steps")
            if (steps != null) {
                for (i in steps.length() - 1 downTo 0) {
                    val content = steps.optJSONObject(i)?.optJSONArray("content") ?: continue
                    val text = buildString {
                        for (j in 0 until content.length()) {
                            val block = content.optJSONObject(j) ?: continue
                            if (block.optText("type") == "text") block.optText("text")?.let(::append)
                        }
                    }
                    if (text.isNotBlank()) return text
                }
            }
            val parts = json.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            if (parts != null) {
                val text = buildString {
                    for (j in 0 until parts.length()) parts.optJSONObject(j)?.optText("text")?.let(::append)
                }
                if (text.isNotBlank()) return text
            }
            return null
        }
    }
}

/**
 * Azure OpenAI con la API v1 (sin api-version) y la Responses API, que Microsoft recomienda
 * para sus modelos. "model" es el nombre del despliegue. Azure no usa estos datos para entrenar.
 */
class AzureOpenAIProvider(
    private val endpoint: String,
    private val deployment: String,
    private val apiKey: String,
    /** low, medium o high. Bajo = más rápido y barato; la corrección no necesita razonar mucho. */
    private val effort: String,
) : CorrectionProvider {
    override val id = "azure"

    override suspend fun complete(request: CorrectionRequest): String = withContext(Dispatchers.IO) {
        request.refuseAudio("Azure")
        // Se arma aquí y no al crear el proveedor: un endpoint mal escrito (un espacio, un guion bajo)
        // cerraba la app al pulsar «Probar conexión» o «Revisar»; ahora sale como un error más.
        val url = try {
            "${AzureEndpoint.baseUrl(endpoint)}/responses"
        } catch (e: IllegalArgumentException) {
            throw ProviderException("El endpoint de Azure no es válido. Revísalo en Ajustes › IA (por ejemplo: mi-recurso.openai.azure.com).")
        }
        val content = buildContent(request)
        fun body(withReasoning: Boolean) = JSONObject()
            .put("model", deployment)
            .put("input", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            // Incluye razonamiento y salida: margen amplio para que el JSON no quede cortado.
            .put("max_output_tokens", 16_000)
            .put("store", false)
            .apply { if (withReasoning) put("reasoning", JSONObject().put("effort", effort)) }

        val headers = mapOf("api-key" to apiKey)
        val json = try {
            postJson(url, headers, body(withReasoning = true), "Azure", request.readTimeoutMs)
        } catch (e: HttpProviderException) {
            // Los valores de esfuerzo varían por modelo: si el despliegue no acepta "reasoning", se reintenta sin él.
            if (e.code == 400 && e.message?.contains("reasoning", ignoreCase = true) == true) {
                postJson(url, headers, body(withReasoning = false), "Azure", request.readTimeoutMs)
            } else {
                throw e
            }
        }
        if (json.optText("status") == "incomplete") {
            val reason = json.optJSONObject("incomplete_details")?.optText("reason") ?: "desconocido"
            throw ProviderException("Azure cortó la respuesta antes de terminar ($reason).")
        }
        extractText(json) ?: throw ProviderException("Azure no devolvió texto.")
    }

    companion object {
        internal fun buildContent(request: CorrectionRequest): JSONArray {
            val content = JSONArray().put(JSONObject().put("type", "input_text").put("text", request.prompt))
            for (img in request.allImages) {
                val b64 = java.util.Base64.getEncoder().encodeToString(img.bytes)
                content.put(JSONObject().put("type", "input_image").put("image_url", "data:${img.mime};base64,$b64"))
            }
            return content
        }

        /** Responses API: output[] con items "message" cuyo content[] trae "output_text". */
        internal fun extractText(json: JSONObject): String? {
            json.optText("output_text")?.takeIf { it.isNotBlank() }?.let { return it }
            val output = json.optJSONArray("output") ?: return null
            val text = buildString {
                for (i in 0 until output.length()) {
                    val item = output.optJSONObject(i) ?: continue
                    if (item.optText("type") != "message") continue
                    val parts = item.optJSONArray("content") ?: continue
                    for (j in 0 until parts.length()) {
                        val part = parts.optJSONObject(j) ?: continue
                        if (part.optText("type") == "output_text") part.optText("text")?.let(::append)
                    }
                }
            }
            return text.takeIf { it.isNotBlank() }
        }
    }
}

/** Lógica pura (con tests): normaliza lo que el usuario pega como endpoint. */
object AzureEndpoint {
    /**
     * Acepta "mi-recurso.openai.azure.com", "https://mi-recurso.openai.azure.com/",
     * la URL completa de Foundry o la de un proyecto, y devuelve "https://host/openai/v1".
     */
    fun baseUrl(raw: String): String {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Falta el endpoint de Azure" }
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val host = try {
            java.net.URI(withScheme).host
        } catch (e: java.net.URISyntaxException) {
            // Un espacio u otro carácter que una dirección no admite.
            null
        }
        if (host.isNullOrBlank()) throw IllegalArgumentException("Endpoint de Azure inválido: $raw")
        return "https://$host/openai/v1"
    }
}
