package com.jorge.koreandiary.settings

import com.jorge.koreandiary.anki.AnkiDecks

object ThemeMode {
    const val SYSTEM = "sistema"
    const val LIGHT = "claro"
    const val DARK = "oscuro"
}

/** Fondo del lienzo en modo oscuro. */
object DarkPaper {
    /** Papel negro de caligrafía: negro cálido con fibras y líneas ocres. */
    const val CALLIGRAPHY = "caligrafia"
    /** Negro puro (#000), ideal para pantallas AMOLED. */
    const val PURE_BLACK = "negro"
}

object ProviderId {
    const val GEMINI = "gemini"
    const val AZURE = "azure"
    /** La API de Anthropic, con la misma clave de los dibujos de las escenas (desde el 2026-11-30). */
    const val CLAUDE = "claude"
    const val SHARE = "share"
}

data class AppSettings(
    val profile: String = "",
    val level: String = "3A",
    /** Niveles de gramática a sugerir, separados por coma. */
    val grammarLevels: String = "base,3A",
    val defaultProvider: String = ProviderId.SHARE,
    val geminiModel: String = GeminiChoice.MODEL,
    val geminiDailyLimit: Int = 30,
    /** Cuánto piensa Gemini al corregir, explicar, leer fotos y escribir el guion de Escuchar: low, medium o high (D-30). */
    val geminiThinking: String = GeminiChoice.HIGH,
    /** Lo mismo para el significado de una palabra que agregas. */
    val geminiMeaningThinking: String = GeminiChoice.HIGH,
    /** Lo mismo para lo que esperas mientras escribes o hablas: «¿Cómo digo?», «Actualizar», pistas y traducciones. */
    val geminiQuickThinking: String = GeminiChoice.HIGH,
    val stylusOnly: Boolean = true,
    val themeMode: String = ThemeMode.SYSTEM,
    val darkPaper: String = DarkPaper.CALLIGRAPHY,
    /** Endpoint del recurso, p. ej. https://mi-recurso.openai.azure.com */
    val azureEndpoint: String = "",
    /** Nombre del despliegue (no del modelo), p. ej. "luna". */
    val azureDeployment: String = "",
    /** Esfuerzo de razonamiento: low, medium o high. */
    val azureEffort: String = "low",
    val azureDailyLimit: Int = 30,
    /**
     * Quién explica palabras y gramática (desgloses, «Más sobre esto», tocar una palabra): Azure,
     * Gemini con [explainModel] o Claude (con [claudeTextModel], desde el 2026-12-01), más fuertes que
     * el modelo de corregir porque un desglose inventado desvía el estudio (pedido por Jorge el
     * 2026-11-20). Si el elegido no está configurado, Gemini.
     */
    val explainProvider: String = ProviderId.AZURE,
    /** Modelo de Gemini para las explicaciones. */
    val explainModel: String = GeminiChoice.EXPLAIN_MODEL,
    val showMascot: Boolean = true,
    /** Grosor del lápiz: fino, medio o grueso. */
    val penWidth: String = "medio",
    /** El trazo cambia de grosor según la presión del S Pen, como un pincel. */
    val penPressure: Boolean = true,
    /**
     * Leer la letra manuscrita con la IA (desde una imagen PNG de la hoja) al pulsar «Revisar»,
     * en lugar de usar primero el reconocedor local (Windows Ink en PC / ML Kit en celular).
     * Si no hay API o falla, vuelve al reconocedor local. «Verificar» y la escena viva siguen locales.
     */
    val aiHandwritingRead: Boolean = false,
    /**
     * Alto del renglón como parte del ancho de la hoja; 0 = todavía sin fijar. La tinta se guarda
     * relativa al ancho, así que el renglón también: si fuera fijo en dp, en otro celular (o con otro
     * «zoom de pantalla») la letra ya escrita dejaría de caer sobre los renglones. Se fija la primera
     * vez que abres una página con el renglón de siempre (64 dp) y viaja con la copia de los ajustes.
     */
    val lineRatio: Float = 0f,
    /** Zoom visual de la hoja en PC (0,75–2,5; solo presentación, no cambia las coordenadas de la tinta). */
    val pageZoom: Float = 1f,
    /** Escenas: los bordes de la página reaccionan a lo que escribes (mar, pasto, viento…). */
    val liveScene: Boolean = true,
    /** Escenas: tu servidor de ComfyUI por Tailscale, p. ej. http://truenas:8188 ("" = sin servidor). */
    val imageServer: String = "",
    /** El modelo (checkpoint) que usa el servidor para pintar. */
    val imageCheckpoint: String = "",
    /** Pintar la escena sola al terminarla (revisada y sin correcciones pendientes). */
    val sceneImageAuto: Boolean = true,
    /** Mostrar la imagen de la escena de fondo, muy suave, detrás de la tinta. */
    val sceneImageBackground: Boolean = true,
    /** Claude: el modelo que dibuja lo nuevo de las escenas. */
    val claudeModel: String = "claude-sonnet-5-5",
    /** Claude para revisar (diario, workbook): el más capaz por defecto. [claudeModel] es el de los dibujos. */
    val claudeTextModel: String = "claude-opus-5-5",
    /** Cuánto piensa Claude al revisar: low, medium o high. */
    val claudeEffort: String = "high",
    val claudeDailyLimit: Int = 30,
    /** Al revisar una escena, Claude dibuja lo que se ve y la escena viva no sabía pintar. */
    val sceneDrawAuto: Boolean = true,
    /** Ocultar la tarjeta "Primeros pasos" del inicio. */
    val hideOnboarding: Boolean = false,
    /** La prueba corta de vocabulario de Estudio (JSON de `progress.VocabTest`); "" si no la hiciste. */
    val vocabTest: String = "",
    /** Solo en la versión de prueba: la IA contesta con respuestas fijas (`ai.FixedResponses`), sin red ni claves. */
    val fixedAi: Boolean = true,
    /** Recordatorio diario para escribir, solo si ese día aún no hay página. */
    val reminderEnabled: Boolean = false,
    val reminderHour: Int = 20,
    val reminderMinute: Int = 0,
    /** Última gramática de la lección elegida en el workbook ("" = que la IA la detecte). */
    val lessonGrammar: String = "",
    /** Mazo de Anki para las palabras del workbook; "" = `Coreano::<nivel>::Words`, como los mazos de Jorge. */
    val ankiWordDeck: String = "",
    /** Mazo de Anki para las oraciones; "" = `Coreano::<nivel>::Sentences`. */
    val ankiSentenceDeck: String = "",
    /** Mazo de Anki para palabras de conversaciones externas; "" = usa [ankiDeck]. */
    val ankiConvWordDeck: String = "",
    /** Mazo de Anki para oraciones de conversaciones externas; "" = usa [ankiDeck]. */
    val ankiConvSentenceDeck: String = "",
    /** Conversación: modelo de la Live API de Gemini (usa la misma clave que Gemini). */
    val voiceModel: String = "gemini-3.8-live",
    /** Voz prediseñada de Gemini (Kore, Puck, Charon...). */
    val voiceName: String = "Kore",
    /** "ptt" (pulsas para hablar) o "auto" (la IA detecta cuándo terminaste). */
    val voiceTurnMode: String = "ptt",
    /** Modo automático: silencio que espera antes de responder. Alto para poder pensar. */
    val voiceSilenceMs: Int = 2000,
    /** Duración por defecto de una sesión, en minutos. */
    val voiceSessionMinutes: Int = 10,
    /** Minutos de conversación por día como máximo (cuida la capa gratuita). */
    val voiceDailyMinutes: Int = 30,
    /** El texto de la IA aparece borroso hasta tocarlo: así practicas escuchar, no leer. */
    val voiceBlurText: Boolean = true,
    /** "suave" (repite tu idea bien dicha) o "repetir" (en errores importantes te pide repetir). */
    val voiceCorrection: String = "repetir",
    /** Pista automática si la IA terminó y no respondes en [voiceAutoHintSec] segundos. */
    val voiceAutoHint: Boolean = false,
    val voiceAutoHintSec: Int = 8,
    /** Escuchar: modelo que escribe el guion (si se acaba su cuota se usa [geminiModel]). */
    val listenScriptModel: String = GeminiChoice.SCRIPT_MODEL,
    /** Escuchar: modelo de voz del narrador. */
    val listenTtsModel: String = "gemini-3.8-flash-tts",
    /** Escuchar: "gemini" (voz de estudio, cuota diaria baja) o "sistema" (voz del celular). */
    val listenNarrator: String = "gemini",
    /** Escuchar: velocidad de la narración (0.7–1.0). */
    val listenSpeed: Float = 0.9f,
    /** Escuchar: segundos de pausa entre segmentos sin pregunta (0 = seguido). */
    val listenGapSec: Int = 2,
    /** En las pausas de Escuchar, usar el micrófono de los audífonos Bluetooth si están conectados. */
    val listenHeadsetMic: Boolean = true,
    /** Escuchar: buscar en Google para temas actuales (último valor elegido). */
    val listenSearch: Boolean = false,
    val listenMinutes: Int = 10,
    /** Escuchar: últimos temas, uno por línea. */
    val listenRecentTopics: String = "",
) {
    val recentTopics get() = listenRecentTopics.lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** Grosor del trazo en dp (independiente de la densidad de la pantalla). */
    val penWidthDp: Float get() = when (penWidth) {
        "fino" -> 1.6f
        "grueso" -> 3.4f
        else -> 2.4f
    }

    val grammarLevelList get() = grammarLevels.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /** El mazo de Anki de las palabras ([words]) o de las oraciones: el elegido o el de tu nivel. */
    fun ankiDeck(words: Boolean): String =
        AnkiDecks.cleanDeck(if (words) ankiWordDeck else ankiSentenceDeck).ifEmpty {
            "Coreano::" + level.trim().ifEmpty { "3A" } + if (words) "::Words" else "::Sentences"
        }

    /** Mazo de Anki para conversaciones externas: el elegido aquí o el de [ankiDeck]. */
    fun ankiConversationDeck(words: Boolean): String =
        AnkiDecks.cleanDeck(if (words) ankiConvWordDeck else ankiConvSentenceDeck).ifEmpty { ankiDeck(words) }

    /** Nivel 1–6 del estándar del 국립국어원 a partir del nivel del libro ("3A" → 3). */
    val standardLevel: Int get() = level.firstOrNull { it.isDigit() }?.digitToInt()?.coerceIn(1, 6) ?: 3

    /** Cuánto piensa Gemini en [task]. */
    fun thinkingFor(task: AiTask): String = GeminiChoice.level(
        when (task) {
            AiTask.REVIEW -> geminiThinking
            AiTask.MEANING -> geminiMeaningThinking
            AiTask.QUICK -> geminiQuickThinking
        }
    )

    fun dailyLimit(provider: String): Int = when (provider) {
        ProviderId.GEMINI -> geminiDailyLimit
        ProviderId.AZURE -> azureDailyLimit
        ProviderId.CLAUDE -> claudeDailyLimit
        else -> Int.MAX_VALUE
    }
}
