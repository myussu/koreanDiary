package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.listen.MonoWriter
import com.jorge.koreandiary.listen.WavFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Convierte un audio (MP3, M4A, WMA, WAV, FLAC…) a WAV mono con el convertidor que ya trae Windows, sin sumar dependencias.
 * Las rutas van por variables de entorno, nunca dentro del comando.
 */
object WindowsAudioDecoder {
    private const val TIMEOUT_MIN = 5L

    suspend fun toWav(source: File, out: File) = withContext(Dispatchers.IO) {
        if (!source.isFile) throw IOException("No se encontró «${source.name}».")
        // Un WAV que ya está como hace falta no necesita a Windows.
        if (runCatching { WavFile(source) }.isSuccess) {
            source.copyTo(out, overwrite = true)
            return@withContext
        }
        val log = Files.createTempFile("koreandiary_audio_", ".txt").toFile()
        try {
            val process = try {
                ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", SCRIPT)
                    .redirectErrorStream(true)
                    .redirectOutput(log)
                    .apply {
                        environment()["KOREANDIARY_AUDIO_IN"] = source.absolutePath
                        environment()["KOREANDIARY_AUDIO_OUT"] = out.absolutePath
                    }
                    .start()
            } catch (e: IOException) {
                throw IOException("No se pudo convertir el audio: Windows no abrió su convertidor.", e)
            }
            if (!process.waitFor(TIMEOUT_MIN, TimeUnit.MINUTES)) {
                process.destroyForcibly()
                throw IOException("Windows tardó demasiado en convertir «${source.name}».")
            }
            if (process.exitValue() != 0 || runCatching { WavFile(out) }.isFailure) {
                throw IOException("Windows no pudo leer «${source.name}»: prueba con MP3, M4A o WAV.")
            }
        } finally {
            log.delete()
        }
    }

    private val SCRIPT = """
        ${'$'}ErrorActionPreference = 'Stop'
        try {
            Add-Type -AssemblyName System.Runtime.WindowsRuntime
            [void][Windows.Storage.StorageFile, Windows.Storage, ContentType = WindowsRuntime]
            [void][Windows.Storage.StorageFolder, Windows.Storage, ContentType = WindowsRuntime]
            [void][Windows.Media.Transcoding.MediaTranscoder, Windows.Media.Transcoding, ContentType = WindowsRuntime]
            [void][Windows.Media.Transcoding.PrepareTranscodeResult, Windows.Media.Transcoding, ContentType = WindowsRuntime]
            [void][Windows.Media.MediaProperties.MediaEncodingProfile, Windows.Media.MediaProperties, ContentType = WindowsRuntime]
            ${'$'}tasks = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { ${'$'}_.Name -eq 'AsTask' -and ${'$'}_.GetParameters().Count -eq 1 }
            ${'$'}operation = ${'$'}tasks | Where-Object { ${'$'}_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' } | Select-Object -First 1
            ${'$'}action = ${'$'}tasks | Where-Object { ${'$'}_.GetParameters()[0].ParameterType.Name -eq 'IAsyncActionWithProgress`1' } | Select-Object -First 1
            function Wait-Result(${'$'}pending, ${'$'}type) {
                ${'$'}task = ${'$'}operation.MakeGenericMethod(${'$'}type).Invoke(${'$'}null, @(${'$'}pending))
                ${'$'}task.Wait()
                ${'$'}task.Result
            }
            ${'$'}source = Wait-Result ([Windows.Storage.StorageFile]::GetFileFromPathAsync(${'$'}env:KOREANDIARY_AUDIO_IN)) ([Windows.Storage.StorageFile])
            ${'$'}folder = Wait-Result ([Windows.Storage.StorageFolder]::GetFolderFromPathAsync([IO.Path]::GetDirectoryName(${'$'}env:KOREANDIARY_AUDIO_OUT))) ([Windows.Storage.StorageFolder])
            ${'$'}target = Wait-Result (${'$'}folder.CreateFileAsync([IO.Path]::GetFileName(${'$'}env:KOREANDIARY_AUDIO_OUT), [Windows.Storage.CreationCollisionOption]::ReplaceExisting)) ([Windows.Storage.StorageFile])
            ${'$'}wav = [Windows.Media.MediaProperties.MediaEncodingProfile]::CreateWav([Windows.Media.MediaProperties.AudioEncodingQuality]::High)
            ${'$'}wav.Audio = [Windows.Media.MediaProperties.AudioEncodingProperties]::CreatePcm(${MonoWriter.MAX_RATE}, 1, 16)
            ${'$'}ready = Wait-Result ((New-Object Windows.Media.Transcoding.MediaTranscoder).PrepareFileTranscodeAsync(${'$'}source, ${'$'}target, ${'$'}wav)) ([Windows.Media.Transcoding.PrepareTranscodeResult])
            if (-not ${'$'}ready.CanTranscode) { exit 3 }
            ${'$'}action.MakeGenericMethod([double]).Invoke(${'$'}null, @(${'$'}ready.TranscodeAsync())).Wait()
        } catch {
            Write-Output ${'$'}_.Exception.Message
            exit 1
        }
    """.trimIndent()
}
