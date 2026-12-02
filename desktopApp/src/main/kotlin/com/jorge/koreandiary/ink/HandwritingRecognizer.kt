package com.jorge.koreandiary.ink

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** WinRT recibe la tinta v2 del diario. Cada proceso posee su propio contexto de reconocimiento. */
class HandwritingRecognizer {
    suspend fun isModelDownloaded(): Boolean = !call(listOf("modelo"), null).isNull("coreano")

    suspend fun downloadModel() {
        if (!isModelDownloaded()) throw InkException(INSTALL)
    }

    suspend fun recognizeLines(strokes: List<InkStroke>, lineHeight: Float, width: Float,
                               fromLine: Int = 0, preContext: String = ""): List<RecognizedLine> {
        if (strokes.isEmpty() || width <= 0) return emptyList()
        val request = JSONObject().put("tinta", JSONObject(InkSerializer.toJson(strokes, width)))
            .put("altoLinea", (lineHeight / width).toDouble())
        val lines = call(emptyList(), request).getJSONArray("lineas")
        return (0 until lines.length()).map { i ->
            val line = lines.getJSONObject(i)
            val words = line.getJSONArray("palabras")
            val candidates = (0 until words.length()).map { j ->
                val cs = words.getJSONObject(j).getJSONArray("candidatas")
                (0 until cs.length()).map(cs::getString)
            }.filter { it.isNotEmpty() }
            val alternatives = candidates.flatMapIndexed { j, group ->
                group.drop(1).map { alternate -> candidates.mapIndexed { k, word -> if (j == k) alternate else word.first() }.joinToString(" ") }
            }.take(4)
            RecognizedLine(line.getInt("linea"), line.getString("texto"), alternatives)
        }.filter { it.line >= fromLine }
    }

    private suspend fun call(args: List<String>, payload: JSONObject?): JSONObject = runInterruptible(Dispatchers.IO) {
        val process = ProcessBuilder(listOf(helperFile().absolutePath, "--diario") + args)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val reply = CompletableFuture.supplyAsync {
                process.outputStream.bufferedWriter(Charsets.UTF_8).use { if (payload != null) it.write(payload.toString()) }
                process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.get(75, TimeUnit.SECONDS)
            if (reply.isBlank()) throw InkException("Windows cerró el reconocedor. Comprueba el idioma coreano y vuelve a probar.")
            JSONObject(reply).also { if (it.has("error")) throw InkException(it.getString("error")) }
        } catch (e: TimeoutException) {
            throw InkException("Windows tardó demasiado en leer la hoja. Vuelve a intentar.")
        } catch (e: ExecutionException) {
            val cause = e.cause ?: e
            if (cause is InkException) throw cause
            throw InkException(cause.message ?: "No se pudo leer la hoja con Windows.")
        } finally { process.destroyForcibly() }
    }

    private class InkException(message: String) : Exception(message)
    companion object {
        const val INSTALL = "Activa Escritura a mano en Configuración de Windows → Hora e idioma → Idioma y región → Coreano → Opciones de idioma."
        fun inkMessage(e: Throwable): String? = (e as? InkException)?.message
        private fun helperFile(): File = NativeAssets.extract(
            resourcePath = "/nativo/tinta-windows.exe",
            stem = "tinta-windows",
            extension = "exe",
            missingMessage = "Esta instalación no incluye el reconocedor de Windows.",
        )
    }
}
