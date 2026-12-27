package com.jorge.koreandiary.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Claude por la API de Anthropic (Messages API): dibuja lo nuevo de las escenas (JSON con un esquema,
 * salida estructurada) y, desde el 2026-11-30, también revisa el diario y el workbook como Gemini y Azure
 * ([ClaudeProvider], texto libre con el JSON que pide cada prompt).
 */
class ClaudeClient(private val apiKey: String, private val model: String) {

    /**
     * Un pedido con instrucciones fijas [system] y respuesta JSON según [schema]. [user] es texto o
     * una lista de bloques (`ClaudeProtocol.imageBlock`, `textBlock`). El límite deja lugar para que
     * piense antes de responder (el pensamiento cuenta como salida).
     */
    suspend fun json(
        system: String,
        user: Any,
        schema: JSONObject,
        maxTokens: Int = 32_000,
        effort: String? = null,
    ): ClaudeReply = withContext(Dispatchers.IO) {
        val res = postJson(ENDPOINT, ClaudeProtocol.headers(apiKey), ClaudeProtocol.request(model, system, user, schema, maxTokens, effort), "Claude", 240_000)
        ClaudeProtocol.reply(res)
    }

    /** «Probar conexión»: un pedido mínimo. Devuelve el modelo que respondió. */
    suspend fun ping(): String = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 16)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Responde solo: OK")))
        val res = postJson(ENDPOINT, ClaudeProtocol.headers(apiKey), body, "Claude", 30_000)
        res.optText("model") ?: model
    }

    /**
     * Un pedido de texto libre (cada prompt de corrección pide su propio JSON), con streaming: Claude puede
     * pensar un buen rato antes de escribir y el stream mantiene viva la conexión. [content]: los bloques
     * del mensaje (una foto con [ClaudeProtocol.imageBlock] y el texto). Con [fallbacks], si el filtro de
     * seguridad lo frena, la API sigue con el modelo que recomienda para ese caso.
     */
    suspend fun text(
        content: JSONArray,
        maxTokens: Int = 32_000,
        effort: String? = null,
        fallbacks: Boolean = ClaudeProtocol.supportsFallbacks(model),
    ): String = withContext(Dispatchers.IO) {
        val headers = ClaudeProtocol.headers(apiKey) + (if (fallbacks) mapOf("anthropic-beta" to ClaudeProtocol.FALLBACK_BETA) else emptyMap())
        val stream = ClaudeProtocol.Stream()
        val ctx = currentCoroutineContext()
        val job = ctx[Job]
        var activeConn: java.net.HttpURLConnection? = null
        val hook = job?.invokeOnCompletion { if (job.isCancelled) runCatching { activeConn?.disconnect() } }
        try {
            postStream(
                ENDPOINT,
                headers,
                ClaudeProtocol.textRequest(model, content, maxTokens, effort, fallbacks),
                "Claude",
                checkActive = { ctx.ensureActive() },
                onOpen = { activeConn = it },
                onLine = stream::feed,
            )
        } finally {
            hook?.dispose()
        }
        stream.text()
    }

    companion object {
        const val ENDPOINT = "https://api.anthropic.com/v1/messages"
        /** Para los dibujos (lo eligió Jorge para las escenas). */
        const val DEFAULT_MODEL = "claude-sonnet-5-5"
        /** Para revisar el diario y el workbook: el más capaz (Ajustes › IA › Claude lo cambia). */
        const val DEFAULT_TEXT_MODEL = "claude-opus-5-5"
    }
}

/**
 * Claude como proveedor de corrección (diario, workbook, explicaciones del workbook…): la foto, si hay, va
 * antes del texto, y la respuesta es el texto crudo que lee el parser de cada pantalla. [effort] (low,
 * medium, high) dice cuánto piensa; en Claude Opus 5.5 el pensamiento no se apaga.
 */
class ClaudeProvider(private val apiKey: String, private val model: String, private val effort: String?) : CorrectionProvider {
    override val id = "claude"

    override suspend fun complete(request: CorrectionRequest): String {
        request.refuseAudio("Claude")
        return ClaudeClient(apiKey, model).text(buildContent(request), effort = effort)
    }

    companion object {
        internal fun buildContent(request: CorrectionRequest): JSONArray {
            val content = JSONArray()
            for (img in request.allImages) content.put(ClaudeProtocol.imageBlock(img.bytes, img.mime))
            content.put(ClaudeProtocol.textBlock(request.prompt))
            return content
        }
    }
}

/** Lo que devolvió Claude: el objeto pedido y los tokens que gastó. */
class ClaudeReply(val json: JSONObject, val inputTokens: Int, val outputTokens: Int)

/**
 * Claude llegó al límite de tokens antes de terminar (casi siempre por pensar de más). Se cobra igual:
 * [inputTokens] y [outputTokens] dicen cuánto.
 */
class ClaudeCutOffException(val inputTokens: Int, val outputTokens: Int) :
    ProviderException("Claude se quedó sin espacio antes de terminar el dibujo (usó $outputTokens tokens de salida).")

/** El protocolo en funciones puras (con tests). */
object ClaudeProtocol {

    /** La versión de la API. La 2026-10-21 no acepta `temperature`, `top_p` ni `top_k`: no se mandan. */
    const val API_VERSION = "2026-10-21"

    fun headers(apiKey: String): Map<String, String> = mapOf("x-api-key" to apiKey, "anthropic-version" to API_VERSION)

    /**
     * [user]: texto o un `JSONArray` de bloques. [effort] (low, medium, high…) controla cuánto piensa
     * antes de responder; null deja el del modelo (high en Sonnet 5.5).
     */
    fun request(model: String, system: String, user: Any, schema: JSONObject, maxTokens: Int, effort: String? = null): JSONObject {
        val config = JSONObject().put("format", JSONObject().put("type", "json_schema").put("schema", schema))
        if (effort != null) config.put("effort", effort)
        return JSONObject()
            .put("model", model)
            .put("max_tokens", maxTokens)
            .put("system", system)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
            .put("output_config", config)
    }

    fun textBlock(text: String): JSONObject = JSONObject().put("type", "text").put("text", text)

    /** Una imagen para que Claude la mire (va antes del texto que habla de ella): PNG o la foto JPEG del libro. */
    fun imageBlock(bytes: ByteArray, mediaType: String = "image/png"): JSONObject = JSONObject()
        .put("type", "image")
        .put(
            "source",
            JSONObject().put("type", "base64").put("media_type", mediaType)
                .put("data", java.util.Base64.getEncoder().encodeToString(bytes)),
        )

    /** El encabezado beta del respaldo automático cuando el filtro de seguridad frena un pedido. */
    const val FALLBACK_BETA = "server-side-fallback-2026-07-01"

    /** Los modelos que aceptan `fallbacks: "default"` (Haiku 5.5 no tiene respaldo en el servidor). */
    private val WITH_FALLBACKS = setOf("claude-fable-5-2", "claude-fable-5-1", "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5")

    fun supportsFallbacks(model: String): Boolean = model.trim() in WITH_FALLBACKS

    /**
     * Un pedido de texto en streaming. Sin `thinking`: los modelos actuales piensan solos (en Opus 5.5 no
     * se apaga) y [effort] dice cuánto. Sin `temperature` ni parecidos (la versión 2026-10-21 los rechaza).
     */
    fun textRequest(model: String, content: JSONArray, maxTokens: Int, effort: String?, fallbacks: Boolean): JSONObject = JSONObject()
        .put("model", model)
        .put("max_tokens", maxTokens)
        .put("stream", true)
        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        .apply {
            if (!effort.isNullOrBlank()) put("output_config", JSONObject().put("effort", effort))
            if (fallbacks) put("fallbacks", "default")
        }

    /**
     * Lee el streaming (eventos SSE) de [ClaudeClient.text]: junta el texto y recuerda cómo terminó. Si el
     * filtro frenó a un modelo a mitad de camino y siguió otro (respaldo), el texto ya recibido sigue valiendo:
     * el segundo continúa desde ahí, así que se junta todo.
     */
    class Stream {
        private val out = StringBuilder()
        private var stopReason: String? = null
        private var errorType: String? = null
        private var errorMessage: String? = null
        private var outputTokens = 0

        fun feed(line: String) {
            if (!line.startsWith("data:")) return
            val o = runCatching { JSONObject(line.removePrefix("data:").trim()) }.getOrNull() ?: return
            when (o.optText("type")) {
                "content_block_delta" -> o.optJSONObject("delta")
                    ?.takeIf { it.optText("type") == "text_delta" }
                    ?.optText("text")
                    ?.let { out.append(it) }
                "message_delta" -> {
                    o.optJSONObject("delta")?.optText("stop_reason")?.takeIf { it != "null" }?.let { stopReason = it }
                    o.optJSONObject("usage")?.let { outputTokens = it.optInt("output_tokens", outputTokens) }
                }
                "error" -> o.optJSONObject("error").let {
                    errorType = it?.optText("type")
                    errorMessage = it?.optText("message")?.takeIf { m -> m.isNotBlank() }
                }
            }
        }

        /** El texto completo, o lanza con un motivo claro (saturado, frenado, cortado). */
        fun text(): String {
            errorType?.let { type ->
                val detail = errorMessage ?: type
                throw if (type == "overloaded_error") HttpProviderException(529, "Claude está saturado ahora ($detail).")
                else ProviderException("Claude falló a mitad de la respuesta: $detail")
            }
            when (stopReason) {
                "refusal" -> throw ProviderException("Claude no quiso responder esta vez (lo frenó su filtro de seguridad). Prueba con otro proveedor.")
                "max_tokens" -> throw ProviderException(
                    "Claude se quedó sin espacio antes de terminar (usó $outputTokens tokens de salida). Prueba con menos esfuerzo en Ajustes › IA › Claude."
                )
            }
            if (out.isBlank()) throw ProviderException("Claude no devolvió texto.")
            return out.toString()
        }
    }

    /** El JSON del bloque de texto. Lanza con un mensaje claro si se cortó, se negó o no es JSON. */
    fun reply(res: JSONObject): ClaudeReply {
        val usage = res.optJSONObject("usage")
        when (res.optText("stop_reason")) {
            "max_tokens" -> throw ClaudeCutOffException(usage?.optInt("input_tokens") ?: 0, usage?.optInt("output_tokens") ?: 0)
            "refusal" -> throw ProviderException("Claude no quiso dibujarlo.")
        }
        val content = res.optJSONArray("content") ?: JSONArray()
        val text = buildString {
            for (i in 0 until content.length()) {
                val block = content.optJSONObject(i) ?: continue
                if (block.optText("type") == "text") block.optText("text")?.let(::append)
            }
        }
        if (text.isBlank()) throw ProviderException("Claude no devolvió texto.")
        val json = try {
            JSONObject(extractJsonObject(text))
        } catch (e: JSONException) {
            throw ProviderException("Claude devolvió algo que no es JSON.")
        }
        return ClaudeReply(json, usage?.optInt("input_tokens") ?: 0, usage?.optInt("output_tokens") ?: 0)
    }
}
