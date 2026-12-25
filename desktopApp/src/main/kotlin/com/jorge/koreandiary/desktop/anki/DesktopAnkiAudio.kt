package com.jorge.koreandiary.desktop.anki

import com.jorge.koreandiary.anki.CardAudio
import com.jorge.koreandiary.listen.ListenApi
import com.jorge.koreandiary.listen.PcmAudio
import com.jorge.koreandiary.settings.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/**
 * Graba el audio WAV de las tarjetas enviadas desde Windows (Estudio y Conversación externa):
 * 1. Reutiliza los WAV ya guardados en caché (`cache/anki_audio`) para no gastar pedidos repetidos.
 * 2. Pide un solo lote a la voz de Gemini ([ListenApi.speech] + [CardAudio]) si hay clave y no está
 *    en modo de respuestas fijas.
 * 3. Si falta la clave de Gemini o falla, intenta la voz coreana instalada en Windows (SAPI vía
 *    PowerShell, pasando los textos en un JSON UTF-8 temporal sin interpolar comandos).
 * 4. Si tampoco hay voz coreana, devuelve lo que sí se pudo grabar con un aviso claro para que las
 *    tarjetas entren igual y Maru pueda completar el sonido con «Add missing sounds».
 */
class DesktopAnkiAudio(
    private val cacheDir: File,
    private val settings: () -> AppSettings,
    private val geminiKey: () -> String?,
    private val allowFixedResponses: Boolean = true,
    private val synthesizeGemini: suspend (texts: List<String>, model: String, voice: String, apiKey: String) -> PcmAudio = { chunk, model, voice, key ->
        ListenApi(key).speech(CardAudio.request(chunk), model, voice, CardAudio.STYLE)
    },
    private val isWindows: Boolean = System.getProperty("os.name").orEmpty().contains("win", ignoreCase = true),
) {
    data class Result(val files: Map<String, File>, val note: String?)

    suspend fun sounds(texts: List<String>, progress: (String) -> Unit = {}): Result = withContext(Dispatchers.IO) {
        val clean = texts.map(String::trim).filter { it.isNotEmpty() }.distinct()
        if (clean.isEmpty()) return@withContext Result(emptyMap(), null)
        val s = settings()
        val voice = s.voiceName.trim().ifEmpty { "Kore" }
        cacheDir.mkdirs()

        val files = LinkedHashMap<String, File>()
        val left = mutableListOf<String>()
        for (t in clean) {
            val cached = listOf(voice, WINDOWS_VOICE).firstNotNullOfOrNull { v ->
                File(cacheDir, CardAudio.fileName(t, v)).takeIf { isUsable(it, t, systemVoice = v == WINDOWS_VOICE) }
            }
            if (cached != null) files[t] = cached else left += t
        }
        if (left.isEmpty()) return@withContext Result(files, null)

        val notes = mutableListOf<String>()
        val key = geminiKey()?.trim()?.takeIf { it.isNotEmpty() }
        val fixed = allowFixedResponses && s.fixedAi
        var geminiFailed = false

        if (key != null && !fixed) {
            val model = s.listenTtsModel.trim().ifEmpty { AppSettings().listenTtsModel }
            for (chunk in left.toList().chunked(MAX_TEXTS)) {
                progress("Grabando el audio con la voz de Gemini (${chunk.size} ${if (chunk.size == 1) "texto" else "textos"})…")
                try {
                    val pcm = synthesizeGemini(chunk, model, voice, key)
                    val parts = withContext(Dispatchers.Default) { CardAudio.split(pcm, chunk) }
                    if (parts == null) {
                        geminiFailed = true
                        notes += if (chunk.size == 1) "La voz de Gemini no grabó bien «${chunk[0]}»."
                        else "La voz de Gemini no dejó pausas claras entre los textos."
                        continue
                    }
                    chunk.forEachIndexed { i, t ->
                        files[t] = writeWav(cacheDir, CardAudio.fileName(t, voice), parts[i])
                        left -= t
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    geminiFailed = true
                    notes += "La voz de Gemini falló (${e.message ?: e.javaClass.simpleName})."
                    break
                }
            }
        }

        if (left.isNotEmpty() && isWindows) {
            progress("Grabando el audio con la voz de Windows…")
            when (val win = synthesizeWindows(left.toList(), cacheDir)) {
                is WindowsResult.Ok -> {
                    win.files.forEach { (t, f) ->
                        files[t] = f
                        left -= t
                    }
                    if (left.isEmpty()) {
                        if (fixed) notes += "Modo de prueba: se usó la voz de Windows."
                        else if (key == null) notes += "Sin clave de Gemini: se usó la voz de Windows."
                        else if (geminiFailed) notes += "Se completó con la voz de Windows."
                    }
                }
                WindowsResult.NoKoreanVoice -> {
                    notes += if (key == null || fixed) {
                        "Sin clave de Gemini ni voz coreana en Windows: las tarjetas van sin sonido (puedes agregarlo en Maru)."
                    } else {
                        "Tampoco hay voz coreana instalada en Windows: las tarjetas restantes van sin sonido."
                    }
                }
                is WindowsResult.Error -> {
                    notes += "Sin audio en ${left.size} ${if (left.size == 1) "texto" else "textos"} (${win.reason})."
                }
            }
        } else if (left.isNotEmpty()) {
            if (fixed) notes += "Modo de prueba con respuestas fijas: las tarjetas van sin audio."
            else if (key == null) notes += "Sin clave de Gemini: las tarjetas van sin audio (puedes agregarlo en Maru)."
        }

        val ordered = LinkedHashMap<String, File>()
        clean.forEach { t -> files[t]?.let { ordered[t] = it } }
        Result(ordered, notes.distinct().joinToString(" ").ifEmpty { null })
    }

    private sealed interface WindowsResult {
        data class Ok(val files: Map<String, File>) : WindowsResult
        data object NoKoreanVoice : WindowsResult
        data class Error(val reason: String) : WindowsResult
    }

    /**
     * Invoca SAPI en Windows en un solo proceso PowerShell pasando textos y rutas en un JSON UTF-8
     * temporal (nunca interpolando texto en el comando). Solo usa una voz coreana (`ko*`).
     */
    private fun synthesizeWindows(texts: List<String>, dir: File): WindowsResult {
        val jobsFile = Files.createTempFile(dir.toPath(), "sapi_jobs_", ".json").toFile()
        val outFile = Files.createTempFile(dir.toPath(), "sapi_out_", ".txt").toFile()
        val pending = mutableListOf<Pair<String, Pair<File, File>>>()
        try {
            val jobs = JSONArray()
            for (t in texts) {
                val target = File(dir, CardAudio.fileName(t, WINDOWS_VOICE))
                val tmp = File(dir, "${target.name}.tmp")
                pending += t to (tmp to target)
                jobs.put(JSONObject().put("text", t).put("path", tmp.absolutePath))
            }
            jobsFile.writeText(jobs.toString(), Charsets.UTF_8)

            // Redirigir salida a archivo temporal evita bloqueos por buffer y permite que waitFor respete el timeout.
            val builder = ProcessBuilder(
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-Command",
                WINDOWS_SAPI_SCRIPT,
            )
                .redirectErrorStream(true)
                .redirectOutput(outFile)
            builder.environment()[JOBS_ENV] = jobsFile.absolutePath
            val process = builder.start()

            val finished = process.waitFor(WINDOWS_TIMEOUT_SEC, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return WindowsResult.Error("la voz de Windows tardó demasiado")
            }
            val output = runCatching { outFile.readText(Charsets.UTF_8) }.getOrDefault("")
            val code = process.exitValue()
            if (code == 2 || output.contains("NO_KO_VOICE")) return WindowsResult.NoKoreanVoice
            if (code != 0) return WindowsResult.Error("voz de Windows falló (código $code)")

            val ready = LinkedHashMap<String, File>()
            for ((text, pair) in pending) {
                val (tmp, target) = pair
                if (isUsable(tmp, text, systemVoice = true)) {
                    moveAtomically(tmp, target)
                    ready[text] = target
                }
            }
            return if (ready.isNotEmpty()) WindowsResult.Ok(ready) else WindowsResult.Error("no se generó audio")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return WindowsResult.Error(e.message ?: e.javaClass.simpleName)
        } finally {
            jobsFile.delete()
            outFile.delete()
            pending.forEach { (_, pair) -> pair.first.delete() }
        }
    }

    /** ¿Hay un WAV en [file] y suena a [text]? Uno en silencio guardado antes se vuelve a grabar. */
    private fun isUsable(file: File, text: String, systemVoice: Boolean): Boolean =
        file.isFile && file.length() > WAV_HEADER_BYTES && CardAudio.usable(file.readBytes(), text, systemVoice)

    private fun writeWav(dir: File, name: String, audio: PcmAudio): File {
        val file = File(dir, name)
        val tmp = File(dir, "$name.tmp")
        try {
            tmp.writeBytes(CardAudio.wav(audio))
            moveAtomically(tmp, file)
            return file
        } finally {
            tmp.delete()
        }
    }

    private fun moveAtomically(tmp: File, target: File) {
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                throw IOException("No se pudo guardar el audio ${target.name}.", e)
            }
        }
    }

    companion object {
        const val CACHE_SUBDIR = "cache/anki_audio"
        private const val MAX_TEXTS = 40
        private const val WAV_HEADER_BYTES = 44L
        private const val WINDOWS_VOICE = "windows"
        private const val WINDOWS_TIMEOUT_SEC = 45L
        private const val JOBS_ENV = "KOREANDIARY_SAPI_JOBS"

        private val WINDOWS_SAPI_SCRIPT = """
            ${'$'}ErrorActionPreference = 'Stop'
            Add-Type -AssemblyName System.Speech
            ${'$'}synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
            try {
                ${'$'}voice = ${'$'}synth.GetInstalledVoices() | Where-Object { ${'$'}_.Enabled -and ${'$'}_.VoiceInfo.Culture.Name -like 'ko*' } | Select-Object -First 1
                if (-not ${'$'}voice) {
                    Write-Output 'NO_KO_VOICE'
                    exit 2
                }
                ${'$'}synth.SelectVoice(${'$'}voice.VoiceInfo.Name)
                ${'$'}jobs = Get-Content -Raw -Encoding UTF8 ${'$'}env:$JOBS_ENV | ConvertFrom-Json
                foreach (${'$'}job in @(${'$'}jobs)) {
                    ${'$'}synth.SetOutputToWaveFile(${'$'}job.path)
                    ${'$'}synth.Speak(${'$'}job.text)
                    ${'$'}synth.SetOutputToNull()
                }
            } finally {
                ${'$'}synth.Dispose()
            }
        """.trimIndent()
    }
}
