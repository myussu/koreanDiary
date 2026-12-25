package com.jorge.koreandiary.settings

import com.jorge.koreandiary.desktop.DesktopPaths
import com.sun.jna.platform.win32.Crypt32Util
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.util.Base64

internal fun saveJson(file: File, json: JSONObject) {
    file.parentFile?.mkdirs()
    val tmp = Files.createTempFile(file.parentFile.toPath(), file.name, ".tmp")
    try {
        Files.writeString(tmp, json.toString())
        try {
            Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(tmp)
    }
}

private fun loadJsonOrEmpty(file: File): JSONObject =
    if (!file.isFile) JSONObject()
    else runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }

class SettingsStore(root: File = DesktopPaths.dataDir) {
    private val file = File(root, "preferencias-pc.json")
    private var json = loadJsonOrEmpty(file)
    private val defaults = AppSettings(stylusOnly = false, fixedAi = false)
    /** La primera vez con esta versión, sin los modelos Flash que venían por defecto ([GeminiChoice.upgrade]). */
    private val _state = MutableStateFlow(GeminiChoice.upgrade(defaults.copy(
        profile = json.optString("profile", defaults.profile), level = json.optString("level", defaults.level),
        grammarLevels = json.optString("grammarLevels", defaults.grammarLevels), lineRatio = json.optDouble("lineRatio", 0.0).toFloat(),
        pageZoom = json.optDouble("pageZoom", 1.0).toFloat().coerceIn(0.75f, 2.5f),
        defaultProvider = json.optString("defaultProvider", defaults.defaultProvider), fixedAi = json.optBoolean("fixedAi", false),
        explainProvider = json.optString("explainProvider", defaults.explainProvider), azureEffort = json.optString("azureEffort", defaults.azureEffort),
        geminiDailyLimit = json.optInt("geminiDailyLimit", defaults.geminiDailyLimit), azureDailyLimit = json.optInt("azureDailyLimit", defaults.azureDailyLimit),
        geminiThinking = GeminiChoice.level(json.optString("geminiThinking")),
        geminiMeaningThinking = GeminiChoice.level(json.optString("geminiMeaningThinking")),
        geminiQuickThinking = GeminiChoice.level(json.optString("geminiQuickThinking")),
        geminiModel = json.optString("geminiModel", defaults.geminiModel), explainModel = json.optString("explainModel", defaults.explainModel),
        azureEndpoint = json.optString("azureEndpoint"), azureDeployment = json.optString("azureDeployment"),
        claudeModel = json.optString("claudeModel", defaults.claudeModel), sceneDrawAuto = json.optBoolean("sceneDrawAuto", true),
        claudeTextModel = json.optString("claudeTextModel", defaults.claudeTextModel), claudeEffort = json.optString("claudeEffort", defaults.claudeEffort),
        claudeDailyLimit = json.optInt("claudeDailyLimit", defaults.claudeDailyLimit),
        liveScene = json.optBoolean("liveScene", true), penWidth = json.optString("penWidth", defaults.penWidth),
        penPressure = json.optBoolean("penPressure", true), aiHandwritingRead = json.optBoolean("aiHandwritingRead", false),
        showMascot = json.optBoolean("showMascot", true),
        vocabTest = json.optString("vocabTest"),
        ankiWordDeck = json.optString("ankiWordDeck"), ankiSentenceDeck = json.optString("ankiSentenceDeck"),
        ankiConvWordDeck = json.optString("ankiConvWordDeck"), ankiConvSentenceDeck = json.optString("ankiConvSentenceDeck"),
    ), done = json.optBoolean(GeminiChoice.UPGRADED_KEY)))
    val state = _state.asStateFlow()

    @Synchronized fun update(change: (AppSettings) -> AppSettings) {
        val s = change(_state.value)
        // Escribir una copia antes de mutar en memoria: si el disco falla, el estado sigue consistente.
        val next = JSONObject(json.toString())
            .put("profile", s.profile).put("level", s.level).put("grammarLevels", s.grammarLevels).put("lineRatio", s.lineRatio.toDouble())
            .put("pageZoom", s.pageZoom.toDouble())
            .put("defaultProvider", s.defaultProvider).put("fixedAi", s.fixedAi).put("geminiModel", s.geminiModel)
            .put(GeminiChoice.UPGRADED_KEY, true).put("geminiThinking", s.geminiThinking)
            .put("geminiMeaningThinking", s.geminiMeaningThinking).put("geminiQuickThinking", s.geminiQuickThinking)
            .put("explainModel", s.explainModel).put("azureEndpoint", s.azureEndpoint).put("azureDeployment", s.azureDeployment)
            .put("explainProvider", s.explainProvider).put("azureEffort", s.azureEffort)
            .put("geminiDailyLimit", s.geminiDailyLimit).put("azureDailyLimit", s.azureDailyLimit)
            .put("claudeModel", s.claudeModel).put("sceneDrawAuto", s.sceneDrawAuto).put("liveScene", s.liveScene)
            .put("claudeTextModel", s.claudeTextModel).put("claudeEffort", s.claudeEffort).put("claudeDailyLimit", s.claudeDailyLimit)
            .put("penWidth", s.penWidth).put("penPressure", s.penPressure).put("aiHandwritingRead", s.aiHandwritingRead)
            .put("showMascot", s.showMascot)
            .put("vocabTest", s.vocabTest)
            .put("ankiWordDeck", s.ankiWordDeck).put("ankiSentenceDeck", s.ankiSentenceDeck)
            .put("ankiConvWordDeck", s.ankiConvWordDeck).put("ankiConvSentenceDeck", s.ankiConvSentenceDeck)
        saveJson(file, next)
        json = next
        _state.value = s
    }

    @Synchronized fun usageToday(provider: String): Int =
        if (json.optString("dia_$provider") == LocalDate.now().toString()) json.optInt("uso_$provider") else 0

    @Synchronized fun registerUse(provider: String) {
        val next = JSONObject(json.toString())
            .put("uso_$provider", usageToday(provider) + 1)
            .put("dia_$provider", LocalDate.now().toString())
        saveJson(file, next)
        json = next
    }
}

/** DPAPI cifra las claves para el usuario de Windows. No viajan en la copia del diario. */
class SecretStore(root: File = DesktopPaths.dataDir) {
    private val file = File(root, "credenciales-pc.json")
    private var data = loadJsonOrEmpty(file)
    private val decrypted = mutableMapOf<String, String?>()

    @Synchronized fun has(name: String): Boolean = get(name) != null

    @Synchronized fun get(name: String): String? {
        if (name in decrypted) return decrypted[name]
        val raw = data.optString(name).takeIf { it.isNotBlank() }
        val value = if (raw == null) null else runCatching {
            Crypt32Util.cryptUnprotectData(Base64.getDecoder().decode(raw)).decodeToString()
        }.getOrNull()
        decrypted[name] = value
        return value
    }

    @Synchronized fun put(name: String, value: String?) {
        val next = JSONObject(data.toString())
        val trimmed = value?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmed == null) next.remove(name)
        else next.put(name, Base64.getEncoder().encodeToString(Crypt32Util.cryptProtectData(trimmed.encodeToByteArray())))
        saveJson(file, next)
        data = next
        decrypted[name] = trimmed
    }

    companion object {
        const val GEMINI_KEY = "gemini"
        const val AZURE_KEY = "azure"
        const val CLAUDE_KEY = "claude"
    }
}
