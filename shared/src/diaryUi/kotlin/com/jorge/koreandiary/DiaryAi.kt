package com.jorge.koreandiary

import com.jorge.koreandiary.ai.*
import com.jorge.koreandiary.conversation.ConversationParser
import com.jorge.koreandiary.conversation.ConversationPrompts
import com.jorge.koreandiary.data.ExplanationStore
import com.jorge.koreandiary.dictionary.DictionaryExplain
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.dictionary.SentenceBreakdown
import com.jorge.koreandiary.dictionary.SentenceLemmas
import com.jorge.koreandiary.kiwi.KiwiService
import com.jorge.koreandiary.settings.*
import com.jorge.koreandiary.workbook.WorkbookPractice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** Misma selección de proveedores, límites y diccionario en los dos editores. */
interface DiaryAi {
    val settings: SettingsStore
    val secrets: SecretStore
    val dictionary: KoreanDictionary
    val explanations: ExplanationStore
    val kiwi: KiwiService
    val explainOverride: MutableStateFlow<ExplainOption?>
    val allowFixedResponses: Boolean

    /** Proveedor por API listo para usar, o null si le falta configuración. */
    fun apiProvider(id: String): CorrectionProvider? {
        val s = settings.state.value
        // Versión de prueba: Gemini y Azure contestan con respuestas fijas, sin red ni claves.
        if (fixedAi(id)) return FixedProvider()
        return when (id) {
            ProviderId.GEMINI -> secrets.get(SecretStore.GEMINI_KEY)?.let { GeminiProvider(it, s.geminiModel, s::thinkingFor) }
            ProviderId.AZURE -> {
                val key = secrets.get(SecretStore.AZURE_KEY)
                if (key == null || s.azureEndpoint.isBlank() || s.azureDeployment.isBlank()) null
                else AzureOpenAIProvider(s.azureEndpoint, s.azureDeployment, key, s.azureEffort)
            }
            ProviderId.CLAUDE -> secrets.get(SecretStore.CLAUDE_KEY)?.let {
                ClaudeProvider(it, s.claudeTextModel.trim().ifEmpty { ClaudeClient.DEFAULT_TEXT_MODEL }, s.claudeEffort)
            }
            else -> null
        }
    }

    /**
     * Proveedor de texto para el "coach" de la conversación (pistas, traducciones, revisión):
     * el de corrección por defecto si es una API; si no, la primera API configurada.
     */
    fun coachProvider(): Pair<String, CorrectionProvider>? {
        val s = settings.state.value
        val id = listOf(s.defaultProvider, ProviderId.GEMINI, ProviderId.AZURE)
            .firstOrNull { it != ProviderId.SHARE && isConfigured(it) } ?: return null
        return apiProvider(id)?.let { id to it }
    }

    /**
     * Proveedor para leer la letra manuscrita desde la imagen de la hoja: el elegido por defecto si es
     * una API (con el modelo de explicaciones en Gemini, porque leer trazos a mano es más difícil que
     * corregir texto); si el proveedor por defecto es «Compartir con un chat», la primera API configurada
     * (en el mismo orden que las explicaciones). Null si no hay ninguna API configurada.
     */
    fun handwritingReadOption(): ExplainOption? {
        val s = settings.state.value
        val chosen = if (s.defaultProvider == ProviderId.SHARE) s.explainProvider else s.defaultProvider
        return WorkbookPractice.models(
            chosen = chosen,
            geminiReady = isConfigured(ProviderId.GEMINI),
            azureReady = isConfigured(ProviderId.AZURE),
            explainModel = explainGeminiModel(),
            geminiModel = s.geminiModel,
            azureDeployment = s.azureDeployment,
            claudeReady = isConfigured(ProviderId.CLAUDE),
            claudeModel = claudeTextModel(),
        ).firstOrNull()
    }

    /** Proveedor listo para leer la hoja manuscrita como imagen, o null si falta configuración. */
    fun handwritingReadProvider(): Pair<ExplainOption, CorrectionProvider>? {
        val opt = handwritingReadOption() ?: return null
        return providerFor(opt)?.let { opt to it }
    }

    /**
     * Para explicar palabras y gramática (desgloses, «Más sobre esto», tocar una palabra, las tarjetas
     * de sugerencias): un modelo más fuerte que el de corregir, porque un desglose inventado desvía el
     * estudio (Ajustes › IA › Explicaciones). Azure o Claude si lo elegiste y está configurado; si no,
     * Gemini con el modelo de explicaciones; si Gemini tampoco está, Azure y luego Claude. Sin ninguno, null.
     */
    fun explainProvider(): Pair<String, CorrectionProvider>? {
        val o = currentExplainOption() ?: return null
        return providerFor(o)?.let { o.providerId to it }
    }

    /**
     * El proveedor de [o]: Azure, o Gemini con ese modelo (el workbook lee la foto con el más fuerte). En
     * la versión de prueba con respuestas fijas, el fijo. Null si falta configuración.
     */
    fun providerFor(o: ExplainOption): CorrectionProvider? = when (o.providerId) {
        ProviderId.AZURE -> apiProvider(ProviderId.AZURE)
        ProviderId.CLAUDE -> apiProvider(ProviderId.CLAUDE)
        ProviderId.GEMINI -> if (fixedAi(ProviderId.GEMINI)) FixedProvider() else secrets.get(SecretStore.GEMINI_KEY)?.let { GeminiProvider(it, o.model, settings.state.value::thinkingFor) }
        else -> null
    }

    /** Modelo de Gemini para explicaciones (con fallback al valor por defecto si quedó vacío). */
    fun explainGeminiModel(): String = settings.state.value.explainModel.trim().ifEmpty { AppSettings().explainModel }

    /** Lo elegido en Ajustes › IA › Explicaciones, o lo que haya configurado. */
    private fun preferredExplainOption(): ExplainOption? {
        val s = settings.state.value
        val azureReady = isConfigured(ProviderId.AZURE)
        val claudeReady = isConfigured(ProviderId.CLAUDE)
        val claude = ExplainOption(ProviderId.CLAUDE, claudeTextModel())
        return when {
            s.explainProvider == ProviderId.AZURE && azureReady -> ExplainOption(ProviderId.AZURE, s.azureDeployment.trim())
            s.explainProvider == ProviderId.CLAUDE && claudeReady -> claude
            isConfigured(ProviderId.GEMINI) -> ExplainOption(ProviderId.GEMINI, explainGeminiModel())
            azureReady -> ExplainOption(ProviderId.AZURE, s.azureDeployment.trim())
            claudeReady -> claude
            else -> null
        }
    }

    /** El modelo de Claude para revisar y explicar (Ajustes › IA › Claude). */
    fun claudeTextModel(): String = settings.state.value.claudeTextModel.trim().ifEmpty { ClaudeClient.DEFAULT_TEXT_MODEL }

    /** Los modelos registrados con los que se puede explicar, el elegido primero. */
    fun explainOptions(): List<ExplainOption> {
        val s = settings.state.value
        return ExplainChoice.options(
            preferred = preferredExplainOption(),
            azureDeployment = s.azureDeployment.takeIf { isConfigured(ProviderId.AZURE) },
            geminiModels = if (isConfigured(ProviderId.GEMINI)) listOf(explainGeminiModel(), s.geminiModel, s.listenScriptModel) else emptyList(),
            claudeModel = claudeTextModel().takeIf { isConfigured(ProviderId.CLAUDE) },
        )
    }

    /** Con qué se explica ahora: el reemplazo si lo pediste (y sigue registrado), si no el elegido. */
    fun currentExplainOption(): ExplainOption? =
        explainOverride.value?.takeIf { it in explainOptions() } ?: preferredExplainOption()

    /** El siguiente modelo registrado, para el botón «Probar con …». Null si no hay otro. */
    fun explainAlternative(): ExplainOption? = ExplainChoice.next(explainOptions(), currentExplainOption())

    /** Pasa al siguiente modelo registrado hasta cerrar la app; si da la vuelta, vuelve al elegido. */
    fun useExplainAlternative(): ExplainOption? {
        val alt = explainAlternative() ?: return null
        explainOverride.value = alt.takeIf { it != preferredExplainOption() }
        return alt
    }

    /**
     * «Más sobre esto» y las tarjetas de sugerencias: primero el 한국어기초사전, sin IA; si no lo
     * tiene, la explicación de la IA ya guardada. Null: hay que preguntarle a la IA. [meaning] (lo
     * que dice tu lista) elige el homónimo y el sentido que estudias. En una gramática van las dos (pedido
     * por Jorge el 2026-12-01): la del diccionario (entera o por partes) y, debajo, la de la IA si ya está.
     */
    suspend fun knownExplanation(label: String, isGrammar: Boolean, meaning: String? = null): ItemExplanation? {
        val dict = dictionaryExplanation(label, isGrammar, meaning)
        val stored = explanations.get(ExplanationStore.key(label, isGrammar))
        return if (dict != null && isGrammar && stored != null) dict.copy(ai = stored) else dict ?: stored
    }

    /** ¿Hay que pedirle a la IA? Si no hay nada, o si de la gramática el diccionario solo tiene las partes. */
    fun needsAi(known: ItemExplanation?): Boolean = known == null || known.awaitsAi

    /**
     * El pedido de explicaciones a la IA, con lo que dice el diccionario de cada gramática (entera o sus
     * partes) para que explique sobre eso y no desde cero.
     */
    suspend fun explainPrompt(items: List<Pair<String, Boolean>>): String {
        val s = settings.state.value
        val references = withContext(Dispatchers.Default) {
            items.filter { it.second }.mapNotNull { (form, _) ->
                runCatching { DictionaryExplain.references(dictionary, form) }.getOrNull()?.let { form to it }
            }.toMap()
        }
        return Prompts.explainItems(s.profile, s.level, s.standardLevel, items, references)
    }

    /** ¿El diccionario tiene esta palabra o gramática? Sin leer el detalle: para no pedírsela a la IA. */
    suspend fun dictionaryCovers(label: String, isGrammar: Boolean): Boolean =
        withContext(Dispatchers.Default) { runCatching { DictionaryExplain.covers(dictionary, label, isGrammar) }.getOrDefault(false) }

    /**
     * Lo que da el diccionario, o null si no tiene la palabra o la gramática. Si Kiwi ya está cargado
     * (el repaso lo carga), los ejemplos son solo los que de verdad la usan; aquí no se carga a propósito.
     */
    suspend fun dictionaryExplanation(label: String, isGrammar: Boolean, meaning: String? = null): ItemExplanation? =
        withContext(Dispatchers.Default) { runCatching { DictionaryExplain.explain(dictionary, label, isGrammar, meaning, kiwi.loadedOrNull()) }.getOrNull() }

    /**
     * La forma de diccionario de [word] mirando la oración entera (들어요 en «음악을 들어요» → 듣다), con
     * Kiwi si está bajado (lo carga, ~1 s la primera vez). null sin Kiwi o si no lo sabe.
     */
    suspend fun contextLemma(word: String, sentence: String): String? {
        val analyzer = kiwi.analyzer() ?: return null
        return withContext(Dispatchers.Default) { runCatching { SentenceLemmas.lemmaOfWord(analyzer, dictionary, sentence, word) }.getOrNull() }
    }

    /**
     * «Desglosar» una oración, sin IA: cómo suena y cada palabra por partes con Kiwi si está bajado (lo
     * carga); sin él, cómo suena y la forma de diccionario de cada palabra. null si algo falla.
     */
    suspend fun breakdown(sentence: String): SentenceBreakdown.Result? {
        val analyzer = kiwi.analyzer()
        return withContext(Dispatchers.Default) { runCatching { SentenceBreakdown.of(dictionary, sentence, analyzer) }.getOrNull() }
    }

    /**
     * «¿De qué partes se forma?» de una palabra nativa (꿈꾸다, 일으키다), que el diccionario no
     * desglosa: la IA con el modelo de las explicaciones. Devuelve las partes, o null y por qué.
     */
    suspend fun askParts(word: String, sentence: String): Pair<String?, String?> {
        val provider = explainProvider() ?: return null to "Para pedir las partes, configura Gemini, Claude o Azure en Ajustes › IA."
        if (settings.usageToday(provider.first) >= settings.state.value.dailyLimit(provider.first)) return null to "Llegaste al límite diario de la IA."
        return try {
            val raw = provider.second.complete(CorrectionRequest(ConversationPrompts.word(word, sentence.ifBlank { word })))
            settings.registerUse(provider.first)
            (ConversationParser.word(raw, word).parts ?: "Es una palabra simple: no se forma de otras partes.") to null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ProviderException) {
            null to explainError(e, provider.first)
        } catch (e: Exception) {
            null to (e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Qué decir si falla el modelo de las explicaciones (o [modelName], el que se usó): sin cuota o sin
     * acceso, dónde cambiarlo.
     */
    fun explainError(e: ProviderException, providerId: String, modelName: String? = null): String {
        if (e.offline) return "Sin conexión."
        val code = (e as? HttpProviderException)?.code
        val name = modelName ?: currentExplainOption()?.label ?: settings.state.value.explainModel
        return when {
            providerId == ProviderId.GEMINI && code == 400 && e.message.orEmpty().contains("API key", ignoreCase = true) ->
                "Tu clave de Gemini no es válida: revísala en Ajustes › IA."
            providerId == ProviderId.CLAUDE && code == 401 -> "Tu clave de Claude no es válida: revísala en Ajustes."
            providerId == ProviderId.GEMINI && code == 429 ->
                "Se acabó por ahora la cuota gratis de $name. Reintenta más tarde o prueba con otro modelo."
            code == 429 -> "$name llegó a su límite por ahora. Reintenta más tarde o prueba con otro modelo."
            providerId == ProviderId.GEMINI && (code == 403 || code == 404) ->
                "Tu clave de Gemini no puede usar $name: prueba con otro modelo o cámbialo en Ajustes › IA › Explicaciones."
            code != null && code >= 500 -> "$name está saturado o falló (error $code). Suele pasar en un rato: reintenta o prueba con otro modelo."
            else -> e.message ?: "Error de la IA."
        }
    }

    /** ¿Este proveedor contesta con respuestas fijas? Solo en la versión de prueba y con el ajuste puesto. */
    private fun fixedAi(id: String): Boolean =
        allowFixedResponses && settings.state.value.fixedAi && (id == ProviderId.GEMINI || id == ProviderId.AZURE || id == ProviderId.CLAUDE)

    /** Chequeo barato para la UI (no descifra la clave). */
    fun isConfigured(id: String): Boolean {
        val s = settings.state.value
        if (fixedAi(id)) return true
        return when (id) {
            ProviderId.SHARE -> true
            ProviderId.GEMINI -> secrets.has(SecretStore.GEMINI_KEY)
            ProviderId.AZURE -> secrets.has(SecretStore.AZURE_KEY) && s.azureEndpoint.isNotBlank() && s.azureDeployment.isNotBlank()
            ProviderId.CLAUDE -> secrets.has(SecretStore.CLAUDE_KEY)
            else -> false
        }
    }
}
