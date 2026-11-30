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
    file.parentFile.mkdirs()
    val tmp = Files.createTempFile(file.parentFile.toPath(), file.name, ".tmp")
    try {
        Files.writeString(tmp, json.toString())
        Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally { Files.deleteIfExists(tmp) }
}

class SettingsStore(root: File = DesktopPaths.dataDir) {
    private val file = File(root, "preferencias-pc.json")
    private val json = if (file.isFile) JSONObject(file.readText()) else JSONObject()
    private val defaults = AppSettings(stylusOnly = false, fixedAi = false)
    private val _state = MutableStateFlow(defaults.copy(
        profile = json.optString("profile", defaults.profile), level = json.optString("level", defaults.level),
        grammarLevels = json.optString("grammarLevels", defaults.grammarLevels), lineRatio = json.optDouble("lineRatio", 0.0).toFloat(),
        defaultProvider = json.optString("defaultProvider", defaults.defaultProvider), fixedAi = json.optBoolean("fixedAi", false),
        explainProvider = json.optString("explainProvider", defaults.explainProvider), azureEffort = json.optString("azureEffort", defaults.azureEffort),
        geminiDailyLimit = json.optInt("geminiDailyLimit", defaults.geminiDailyLimit), azureDailyLimit = json.optInt("azureDailyLimit", defaults.azureDailyLimit),
        geminiModel = json.optString("geminiModel", defaults.geminiModel), explainModel = json.optString("explainModel", defaults.explainModel),
        azureEndpoint = json.optString("azureEndpoint"), azureDeployment = json.optString("azureDeployment"),
        claudeModel = json.optString("claudeModel", defaults.claudeModel), sceneDrawAuto = json.optBoolean("sceneDrawAuto", true),
        claudeTextModel = json.optString("claudeTextModel", defaults.claudeTextModel), claudeEffort = json.optString("claudeEffort", defaults.claudeEffort),
        claudeDailyLimit = json.optInt("claudeDailyLimit", defaults.claudeDailyLimit),
        liveScene = json.optBoolean("liveScene", true), penWidth = json.optString("penWidth", defaults.penWidth),
        penPressure = json.optBoolean("penPressure", true), showMascot = json.optBoolean("showMascot", true),
        vocabTest = json.optString("vocabTest"),
    ))
    val state = _state.asStateFlow()

    @Synchronized fun update(change: (AppSettings) -> AppSettings) {
        val s = change(_state.value)
        json.put("profile", s.profile).put("level", s.level).put("grammarLevels", s.grammarLevels).put("lineRatio", s.lineRatio.toDouble())
            .put("defaultProvider", s.defaultProvider).put("fixedAi", s.fixedAi).put("geminiModel", s.geminiModel)
            .put("explainModel", s.explainModel).put("azureEndpoint", s.azureEndpoint).put("azureDeployment", s.azureDeployment)
            .put("explainProvider", s.explainProvider).put("azureEffort", s.azureEffort)
            .put("geminiDailyLimit", s.geminiDailyLimit).put("azureDailyLimit", s.azureDailyLimit)
            .put("claudeModel", s.claudeModel).put("sceneDrawAuto", s.sceneDrawAuto).put("liveScene", s.liveScene)
            .put("claudeTextModel", s.claudeTextModel).put("claudeEffort", s.claudeEffort).put("claudeDailyLimit", s.claudeDailyLimit)
            .put("penWidth", s.penWidth).put("penPressure", s.penPressure).put("showMascot", s.showMascot)
            .put("vocabTest", s.vocabTest)
        saveJson(file, json)
        _state.value = s
    }

    @Synchronized fun usageToday(provider: String): Int =
        if (json.optString("dia_$provider") == LocalDate.now().toString()) json.optInt("uso_$provider") else 0

    @Synchronized fun registerUse(provider: String) {
        json.put("uso_$provider", usageToday(provider) + 1).put("dia_$provider", LocalDate.now().toString())
        saveJson(file, json)
    }
}

/** DPAPI cifra las claves para el usuario de Windows. No viajan en la copia del diario. */
class SecretStore(root: File = DesktopPaths.dataDir) {
    private val file = File(root, "credenciales-pc.json")
    private val data = if (file.isFile) JSONObject(file.readText()) else JSONObject()
    @Synchronized fun has(name: String) = data.has(name)
    @Synchronized fun get(name: String): String? = data.optString(name).takeIf { it.isNotBlank() }?.let {
        Crypt32Util.cryptUnprotectData(Base64.getDecoder().decode(it)).decodeToString()
    }
    @Synchronized fun put(name: String, value: String?) {
        if (value.isNullOrBlank()) data.remove(name)
        else data.put(name, Base64.getEncoder().encodeToString(Crypt32Util.cryptProtectData(value.trim().encodeToByteArray())))
        saveJson(file, data)
    }
    companion object {
        const val GEMINI_KEY = "gemini"
        const val AZURE_KEY = "azure"
        const val CLAUDE_KEY = "claude"
    }
}
