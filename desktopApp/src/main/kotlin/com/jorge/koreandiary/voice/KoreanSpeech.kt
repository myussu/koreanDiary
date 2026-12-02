package com.jorge.koreandiary.voice

import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/** System.Speech usa el micrófono y las voces instaladas en el perfil de Windows. */
class KoreanSpeech {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "Voz del diario").apply { isDaemon = true } }
    @Volatile private var active: Process? = null
    @Volatile private var generation = 0
    @Volatile private var released = false
    fun recognitionAvailable() = System.getProperty("os.name").startsWith("Windows")

    fun listen(onPartial: (String) -> Unit, onResult: (List<String>) -> Unit, onError: (String) -> Unit, language: String) {
        run(RECOGNIZE, language, onError) { result ->
            if (result.isBlank()) onError("No se oyó la idea. Puedes dictarla otra vez.") else onResult(listOf(result))
        }
    }

    fun say(text: String) {
        run(SPEAK, text, { message ->
            javax.swing.JOptionPane.showMessageDialog(null, message, "Escuchar en coreano", javax.swing.JOptionPane.INFORMATION_MESSAGE)
        }) {}
    }

    @Synchronized private fun run(script: String, input: String, error: (String) -> Unit, done: (String) -> Unit) {
        if (released) return
        stopListening()
        val current = generation
        executor.execute {
            val result = runCatching {
                val encoded = Base64.getEncoder().encodeToString((HEADER + script).toByteArray(Charsets.UTF_16LE))
                val proc = ProcessBuilder(
                    "powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-EncodedCommand", encoded,
                ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
                synchronized(this) {
                    if (released || generation != current) { proc.destroyForcibly(); return@execute }
                    active = proc
                }
                try {
                    val output = CompletableFuture.supplyAsync {
                        proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
                    }
                    proc.outputStream.use { it.write(input.encodeToByteArray()) }
                    if (!proc.waitFor(PROCESS_TIMEOUT_SEC, TimeUnit.SECONDS)) {
                        proc.destroyForcibly()
                        error("Windows tardó demasiado en responder con la voz.")
                    }
                    val value = runCatching { output.get(5, TimeUnit.SECONDS) }.getOrDefault("")
                    check(proc.exitValue() == 0) { value.ifBlank { "Windows no pudo utilizar la voz o el micrófono." } }
                    value
                } finally {
                    proc.destroyForcibly()
                    synchronized(this) { if (active === proc) active = null }
                }
            }
            SwingUtilities.invokeLater {
                if (!released && generation == current) {
                    result.fold(done) { error(it.message ?: "No se pudo usar la voz de Windows.") }
                }
            }
        }
    }

    @Synchronized fun stopListening() { generation++; active?.destroyForcibly(); active = null }

    @Synchronized fun release() {
        released = true
        stopListening()
        executor.shutdownNow()
    }

    private companion object {
        const val PROCESS_TIMEOUT_SEC = 35L
        val HEADER = """
            [Console]::InputEncoding = [Console]::OutputEncoding = [Text.UTF8Encoding]::new(${'$'}false)
            ${'$'}ErrorActionPreference = 'Stop'
            Add-Type -AssemblyName System.Speech
            ${'$'}value = [Console]::In.ReadToEnd()
        """.trimIndent() + "\n"
        val RECOGNIZE = """
            try {
                ${'$'}installed = [Speech.Recognition.SpeechRecognitionEngine]::InstalledRecognizers()
                ${'$'}info = ${'$'}installed | Where-Object { ${'$'}_.Culture.Name -eq ${'$'}value } | Select-Object -First 1
                if (-not ${'$'}info) { ${'$'}info = ${'$'}installed | Where-Object { ${'$'}_.Culture.TwoLetterISOLanguageName -eq 'es' } | Select-Object -First 1 }
                if (-not ${'$'}info) { throw 'Instala el reconocimiento de voz en español desde las opciones de idioma de Windows, o escribe tu idea.' }
                ${'$'}engine = [Speech.Recognition.SpeechRecognitionEngine]::new(${'$'}info)
                ${'$'}engine.LoadGrammar([Speech.Recognition.DictationGrammar]::new())
                ${'$'}engine.SetInputToDefaultAudioDevice()
                ${'$'}result = ${'$'}engine.Recognize([TimeSpan]::FromSeconds(15))
                if (${'$'}result) { [Console]::Write(${'$'}result.Text) }
            } catch { [Console]::Write(${'$'}_.Exception.Message); exit 1 }
        """.trimIndent()
        val SPEAK = """
            try {
                ${'$'}voice = [Speech.Synthesis.SpeechSynthesizer]::new()
                ${'$'}ko = ${'$'}voice.GetInstalledVoices() | Where-Object { ${'$'}_.Enabled -and ${'$'}_.VoiceInfo.Culture.TwoLetterISOLanguageName -eq 'ko' } | Select-Object -First 1
                if (-not ${'$'}ko) { throw 'Activa la voz coreana en las opciones de idioma de Windows para escuchar esta palabra.' }
                ${'$'}voice.SelectVoice(${'$'}ko.VoiceInfo.Name)
                ${'$'}voice.Speak(${'$'}value)
            } catch { [Console]::Write(${'$'}_.Exception.Message); exit 1 }
        """.trimIndent()
    }
}
