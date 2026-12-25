package com.jorge.koreandiary.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import com.jorge.koreandiary.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import java.time.LocalDate
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val _state = MutableStateFlow(read())
    val state: StateFlow<AppSettings> = _state.asStateFlow()

    /** Lo guardado; la primera vez con esta versión, sin los modelos Flash que venían por defecto ([GeminiChoice.upgrade]). */
    private fun read() = GeminiChoice.upgrade(stored(), done = prefs.getBoolean(GeminiChoice.UPGRADED_KEY, false))

    private fun stored() = AppSettings(
        profile = prefs.getString("profile", "") ?: "",
        level = prefs.getString("level", "3A") ?: "3A",
        grammarLevels = prefs.getString("grammarLevels", "base,3A") ?: "base,3A",
        // En la versión de prueba arranca con Gemini (que ahí contesta con respuestas fijas).
        defaultProvider = prefs.getString("defaultProvider", null) ?: if (BuildConfig.PRUEBA) ProviderId.GEMINI else ProviderId.SHARE,
        geminiModel = prefs.getString("geminiModel", null) ?: GeminiChoice.MODEL,
        geminiThinking = GeminiChoice.level(prefs.getString("geminiThinking", null)),
        geminiMeaningThinking = GeminiChoice.level(prefs.getString("geminiMeaningThinking", null)),
        geminiQuickThinking = GeminiChoice.level(prefs.getString("geminiQuickThinking", null)),
        geminiDailyLimit = prefs.getInt("geminiDailyLimit", 30),
        stylusOnly = prefs.getBoolean("stylusOnly", true),
        themeMode = prefs.getString("themeMode", ThemeMode.SYSTEM) ?: ThemeMode.SYSTEM,
        darkPaper = prefs.getString("darkPaper", DarkPaper.CALLIGRAPHY) ?: DarkPaper.CALLIGRAPHY,
        azureEndpoint = prefs.getString("azureEndpoint", "") ?: "",
        azureDeployment = prefs.getString("azureDeployment", "") ?: "",
        azureEffort = prefs.getString("azureEffort", "low") ?: "low",
        azureDailyLimit = prefs.getInt("azureDailyLimit", 30),
        explainProvider = prefs.getString("explainProvider", ProviderId.AZURE) ?: ProviderId.AZURE,
        explainModel = prefs.getString("explainModel", null) ?: GeminiChoice.EXPLAIN_MODEL,
        showMascot = prefs.getBoolean("showMascot", true),
        penWidth = prefs.getString("penWidth", "medio") ?: "medio",
        penPressure = prefs.getBoolean("penPressure", true),
        aiHandwritingRead = prefs.getBoolean("aiHandwritingRead", false),
        lineRatio = prefs.getFloat("lineRatio", 0f),
        liveScene = prefs.getBoolean("liveScene", true),
        imageServer = prefs.getString("imageServer", "") ?: "",
        imageCheckpoint = prefs.getString("imageCheckpoint", "") ?: "",
        sceneImageAuto = prefs.getBoolean("sceneImageAuto", true),
        sceneImageBackground = prefs.getBoolean("sceneImageBackground", true),
        claudeModel = prefs.getString("claudeModel", "claude-sonnet-5-5") ?: "claude-sonnet-5-5",
        claudeTextModel = prefs.getString("claudeTextModel", "claude-opus-5-5") ?: "claude-opus-5-5",
        claudeEffort = prefs.getString("claudeEffort", "high") ?: "high",
        claudeDailyLimit = prefs.getInt("claudeDailyLimit", 30),
        sceneDrawAuto = prefs.getBoolean("sceneDrawAuto", true),
        hideOnboarding = prefs.getBoolean("hideOnboarding", false),
        vocabTest = prefs.getString("vocabTest", "") ?: "",
        fixedAi = prefs.getBoolean("fixedAi", true),
        reminderEnabled = prefs.getBoolean("reminderEnabled", false),
        reminderHour = prefs.getInt("reminderHour", 20),
        reminderMinute = prefs.getInt("reminderMinute", 0),
        lessonGrammar = prefs.getString("lessonGrammar", "") ?: "",
        ankiWordDeck = prefs.getString("ankiWordDeck", "") ?: "",
        ankiSentenceDeck = prefs.getString("ankiSentenceDeck", "") ?: "",
        ankiConvWordDeck = prefs.getString("ankiConvWordDeck", "") ?: "",
        ankiConvSentenceDeck = prefs.getString("ankiConvSentenceDeck", "") ?: "",
        voiceModel = prefs.getString("voiceModel", "gemini-3.8-live") ?: "gemini-3.8-live",
        voiceName = prefs.getString("voiceName", "Kore") ?: "Kore",
        voiceTurnMode = prefs.getString("voiceTurnMode", "ptt") ?: "ptt",
        voiceSilenceMs = prefs.getInt("voiceSilenceMs", 2000),
        voiceSessionMinutes = prefs.getInt("voiceSessionMinutes", 10),
        voiceDailyMinutes = prefs.getInt("voiceDailyMinutes", 30),
        voiceBlurText = prefs.getBoolean("voiceBlurText", true),
        voiceCorrection = prefs.getString("voiceCorrection", "repetir") ?: "repetir",
        voiceAutoHint = prefs.getBoolean("voiceAutoHint", false),
        voiceAutoHintSec = prefs.getInt("voiceAutoHintSec", 8),
        listenScriptModel = prefs.getString("listenScriptModel", null) ?: GeminiChoice.SCRIPT_MODEL,
        listenTtsModel = prefs.getString("listenTtsModel", "gemini-3.8-flash-tts") ?: "gemini-3.8-flash-tts",
        listenNarrator = prefs.getString("listenNarrator", "gemini") ?: "gemini",
        listenSpeed = prefs.getFloat("listenSpeed", 0.9f),
        listenGapSec = prefs.getInt("listenGapSec", 2),
        listenHeadsetMic = prefs.getBoolean("listenHeadsetMic", true),
        listenSearch = prefs.getBoolean("listenSearch", false),
        listenMinutes = prefs.getInt("listenMinutes", 10),
        listenRecentTopics = prefs.getString("listenRecentTopics", "") ?: "",
    )

    fun update(transform: (AppSettings) -> AppSettings) = synchronized(lock) {
        val s = transform(_state.value)
        prefs.edit()
            .putString("profile", s.profile)
            .putString("level", s.level)
            .putString("grammarLevels", s.grammarLevels)
            .putString("defaultProvider", s.defaultProvider)
            .putBoolean(GeminiChoice.UPGRADED_KEY, true)
            .putString("geminiModel", s.geminiModel)
            .putString("geminiThinking", s.geminiThinking)
            .putString("geminiMeaningThinking", s.geminiMeaningThinking)
            .putString("geminiQuickThinking", s.geminiQuickThinking)
            .putInt("geminiDailyLimit", s.geminiDailyLimit)
            .putBoolean("stylusOnly", s.stylusOnly)
            .putString("themeMode", s.themeMode)
            .putString("darkPaper", s.darkPaper)
            .putString("azureEndpoint", s.azureEndpoint)
            .putString("azureDeployment", s.azureDeployment)
            .putString("azureEffort", s.azureEffort)
            .putInt("azureDailyLimit", s.azureDailyLimit)
            .putString("explainProvider", s.explainProvider)
            .putString("explainModel", s.explainModel)
            .putBoolean("showMascot", s.showMascot)
            .putString("penWidth", s.penWidth)
            .putBoolean("penPressure", s.penPressure)
            .putBoolean("aiHandwritingRead", s.aiHandwritingRead)
            .putFloat("lineRatio", s.lineRatio)
            .putBoolean("liveScene", s.liveScene)
            .putString("imageServer", s.imageServer)
            .putString("imageCheckpoint", s.imageCheckpoint)
            .putBoolean("sceneImageAuto", s.sceneImageAuto)
            .putBoolean("sceneImageBackground", s.sceneImageBackground)
            .putString("claudeModel", s.claudeModel)
            .putString("claudeTextModel", s.claudeTextModel)
            .putString("claudeEffort", s.claudeEffort)
            .putInt("claudeDailyLimit", s.claudeDailyLimit)
            .putBoolean("sceneDrawAuto", s.sceneDrawAuto)
            .putBoolean("hideOnboarding", s.hideOnboarding)
            .putString("vocabTest", s.vocabTest)
            .putBoolean("fixedAi", s.fixedAi)
            .putBoolean("reminderEnabled", s.reminderEnabled)
            .putInt("reminderHour", s.reminderHour)
            .putInt("reminderMinute", s.reminderMinute)
            .putString("lessonGrammar", s.lessonGrammar)
            .putString("ankiWordDeck", s.ankiWordDeck)
            .putString("ankiSentenceDeck", s.ankiSentenceDeck)
            .putString("ankiConvWordDeck", s.ankiConvWordDeck)
            .putString("ankiConvSentenceDeck", s.ankiConvSentenceDeck)
            .putString("voiceModel", s.voiceModel)
            .putString("voiceName", s.voiceName)
            .putString("voiceTurnMode", s.voiceTurnMode)
            .putInt("voiceSilenceMs", s.voiceSilenceMs)
            .putInt("voiceSessionMinutes", s.voiceSessionMinutes)
            .putInt("voiceDailyMinutes", s.voiceDailyMinutes)
            .putBoolean("voiceBlurText", s.voiceBlurText)
            .putString("voiceCorrection", s.voiceCorrection)
            .putBoolean("voiceAutoHint", s.voiceAutoHint)
            .putInt("voiceAutoHintSec", s.voiceAutoHintSec)
            .putString("listenScriptModel", s.listenScriptModel)
            .putString("listenTtsModel", s.listenTtsModel)
            .putString("listenNarrator", s.listenNarrator)
            .putFloat("listenSpeed", s.listenSpeed)
            .putInt("listenGapSec", s.listenGapSec)
            .putBoolean("listenHeadsetMic", s.listenHeadsetMic)
            .putBoolean("listenSearch", s.listenSearch)
            .putInt("listenMinutes", s.listenMinutes)
            .putString("listenRecentTopics", s.listenRecentTopics)
            .apply()
        _state.value = s
    }

    /** Uso diario por proveedor, para no agotar créditos prestados sin darse cuenta. */
    fun usageToday(provider: String): Int = synchronized(lock) {
        val today = LocalDate.now().toString()
        if (prefs.getString("usage_date_$provider", null) == today) prefs.getInt("usage_count_$provider", 0) else 0
    }

    fun registerUse(provider: String) = synchronized(lock) {
        val today = LocalDate.now().toString()
        val count = if (prefs.getString("usage_date_$provider", null) == today) prefs.getInt("usage_count_$provider", 0) else 0
        prefs.edit()
            .putString("usage_date_$provider", today)
            .putInt("usage_count_$provider", count + 1)
            .apply()
    }

    companion object {
        /** La copia de seguridad (`backup/`) exporta y restaura este archivo entero. */
        const val PREFS_NAME = "settings"
    }
}

/**
 * Claves de API cifradas con AES-GCM. La clave AES vive en el Android Keystore
 * y nunca sale del hardware seguro; en SharedPreferences solo queda el texto cifrado.
 */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val lock = Any()

    /**
     * Claves ya descifradas en esta sesión de la app. Cada pedido a la IA pide la clave, y descifrarla
     * es una ida al Keystore (lenta, a veces en el hilo principal): con esto se hace una vez por clave.
     * Solo vive en memoria.
     */
    private val decrypted = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun key(): SecretKey = synchronized(lock) {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        generator.generateKey()
    }

    fun put(name: String, value: String?) = synchronized(lock) {
        decrypted.remove(name)
        if (value.isNullOrBlank()) {
            prefs.edit().remove(name).apply()
            return
        }
        val blob = try {
            encrypt(value)
        } catch (e: Exception) {
            if (!isKeyInvalidation(e)) throw e
            // La clave del Keystore quedó inservible (pasa tras algunas actualizaciones del sistema o al
            // restaurar el celular). Lo cifrado con ella ya no se puede leer: se crea una nueva y las
            // otras claves hay que pegarlas otra vez.
            resetKey()
            encrypt(value)
        }
        prefs.edit().putString(name, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
        decrypted[name] = value
    }

    private fun isKeyInvalidation(e: Throwable): Boolean {
        var cur: Throwable? = e
        while (cur != null) {
            if (cur is KeyPermanentlyInvalidatedException || cur is UnrecoverableKeyException ||
                cur is InvalidKeyException || cur is KeyStoreException || cur is AEADBadTagException
            ) return true
            cur = cur.cause
        }
        return false
    }

    /** El IV (12 bytes) y, a continuación, lo cifrado. */
    private fun encrypt(value: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return cipher.iv + encrypted
    }

    private fun resetKey() {
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
        // Así Ajustes no dice «Clave guardada» de una que ya no se puede descifrar.
        prefs.edit().clear().apply()
        decrypted.clear()
    }

    fun get(name: String): String? {
        decrypted[name]?.let { return it }
        return synchronized(lock) {
            decrypted[name]?.let { return it }
            val stored = prefs.getString(name, null) ?: return null
            try {
                val blob = Base64.decode(stored, Base64.NO_WRAP)
                if (blob.size <= IV_SIZE) return null
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, IV_SIZE))
                String(cipher.doFinal(blob, IV_SIZE, blob.size - IV_SIZE), Charsets.UTF_8).also { decrypted[name] = it }
            } catch (_: Exception) {
                null
            }
        }
    }

    fun has(name: String): Boolean = get(name) != null

    companion object {
        const val GEMINI_KEY = "gemini_api_key"
        const val AZURE_KEY = "azure_openai_api_key"
        const val CLAUDE_KEY = "claude_api_key"
        private const val ALIAS = "korean_diary_secrets"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SIZE = 12
    }
}
