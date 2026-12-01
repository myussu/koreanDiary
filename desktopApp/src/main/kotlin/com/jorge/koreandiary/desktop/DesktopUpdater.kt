package com.jorge.koreandiary.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Lo que publica GitHub Actions en version.json junto al ZIP del release "escritorio". */
data class DesktopRelease(val versionCode: Int, val versionName: String, val sha256: String, val zipUrl: String, val notes: String) {
    companion object {
        private val SHA_HEX = Regex("^[0-9a-f]{64}$")
        private val ZIP_FILE_NAME = Regex("^[A-Za-z0-9._-]+\\.zip$")

        /** [base]: la carpeta del release (donde están version.json y el ZIP). */
        fun parse(json: String, base: String): DesktopRelease {
            val o = JSONObject(json.trimStart('﻿'))
            val code = o.optInt("versionCode", 0)
            require(code > 0) { "version.json sin versionCode" }
            val sha = o.optString("sha256").trim().lowercase()
            require(SHA_HEX.matches(sha)) { "version.json sin sha256 válido" }
            val zip = o.optString("zip").trim().ifEmpty { ZIP_NAME }
            require(ZIP_FILE_NAME.matches(zip) && ".." !in zip) { "version.json con nombre de ZIP no válido" }
            return DesktopRelease(
                versionCode = code,
                versionName = o.optString("versionName").trim().ifEmpty { "1.0.$code" },
                sha256 = sha,
                zipUrl = base.trimEnd('/') + "/" + zip,
                notes = o.optString("notes").trim(),
            )
        }

        const val ZIP_NAME = "KoreanDiary-windows.zip"
    }
}

/** En qué va la actualización de la app de escritorio. */
sealed interface DesktopUpdate {
    data object Idle : DesktopUpdate
    data object Checking : DesktopUpdate
    data object UpToDate : DesktopUpdate
    /** No corre desde la carpeta del ZIP (por ejemplo, desde Gradle): no hay qué reemplazar. */
    data object NotInstalled : DesktopUpdate
    data class Available(val release: DesktopRelease) : DesktopUpdate
    data class Downloading(val release: DesktopRelease, val percent: Int) : DesktopUpdate
    /** Bajada y comprobada: se instala al cerrar la app. */
    data class Ready(val release: DesktopRelease, val zip: File) : DesktopUpdate
    data class Failed(val message: String, val release: DesktopRelease? = null) : DesktopUpdate
}

/**
 * Actualizaciones de la app de Windows sin volver a bajar el ZIP a mano (pedido por Jorge el 2026-12-01),
 * como el celular con el release "latest":
 * 1. Lee version.json del release "escritorio" y compara su versionCode (el número de compilación de
 *    Actions, que también va en el recurso `version.txt`) con el de esta app.
 * 2. Con «Actualizar y reiniciar» baja el ZIP a `%APPDATA%\KoreanDiary\update` y comprueba su SHA-256.
 * 3. La app se cierra guardando como siempre y, ya cerrada, `actualizar.ps1` reemplaza los archivos del
 *    programa y la vuelve a abrir. Los datos están en otra carpeta y no se tocan.
 * Los tests cambian el release con la propiedad `koreandiary.updateUrl` (también acepta `file:`; `off` no
 * busca) y `koreandiary.autoUpdate=true` actualiza sin esperar el botón.
 */
object DesktopUpdater {
    const val RELEASE_URL = "https://github.com/myussu/koreanDiary/releases/download/escritorio/version.json"

    private val versionUrl: String
        get() = System.getProperty("koreandiary.updateUrl")?.takeIf { it.isNotBlank() } ?: RELEASE_URL

    /** El número de compilación de esta app (0 en una compilación local). */
    val currentCode: Int by lazy {
        javaClass.getResource("/version.txt")?.readText()?.trim()?.toIntOrNull() ?: 0
    }
    val currentName: String get() = "1.0.$currentCode"

    /** El KoreanDiary.exe desde el que corre la app, o null si no corre desde la carpeta del ZIP. */
    val launcher: File? by lazy {
        listOfNotNull(System.getProperty("jpackage.app-path"), ProcessHandle.current().info().command().orElse(null))
            .map(::File)
            .firstOrNull { it.isFile && it.name.equals("KoreanDiary.exe", ignoreCase = true) && File(it.parentFile, "app").isDirectory }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobLock = Any()
    private var job: Job? = null
    private val _state = MutableStateFlow<DesktopUpdate>(DesktopUpdate.Idle)
    val state: StateFlow<DesktopUpdate> = _state.asStateFlow()

    private const val MAX_MANIFEST_BYTES = 1024 * 1024
    private const val MAX_ZIP_BYTES = 512L * 1024 * 1024

    /** El SHA-256 bajado no coincide con version.json (p. ej. hubo otro push mientras se bajaba). */
    internal class HashMismatchException(message: String) : IOException(message)

    private val folder: File get() = File(DesktopPaths.dataDir, "update")
    val log: File get() = File(folder, "actualizar.log")

    /** Busca una versión nueva. [silent]: al abrir la app, sin avisar si falla la red. */
    fun check(silent: Boolean = false) {
        // Las pruebas de la ventana no salen a internet (`koreandiary.updateUrl=off`).
        if (versionUrl == "off") return
        val started = synchronized(jobLock) {
            if (_state.value is DesktopUpdate.Downloading || _state.value is DesktopUpdate.Ready || job?.isActive == true) return
            scope.launch {
                if (!silent) _state.value = DesktopUpdate.Checking
                _state.value = try {
                    val release = fetchRelease()
                    when {
                        release.versionCode <= currentCode -> DesktopUpdate.UpToDate
                        launcher == null -> DesktopUpdate.NotInstalled
                        else -> DesktopUpdate.Available(release)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (silent) DesktopUpdate.Idle else DesktopUpdate.Failed("No se pudo buscar la actualización: ${e.message ?: e.javaClass.simpleName}")
                }
            }.also { job = it }
        }
        // Para probar el camino entero sin tocar la ventana (docs/PRUEBAS.md): actualiza sin esperar el botón.
        if (System.getProperty("koreandiary.autoUpdate") == "true") {
            started.invokeOnCompletion { if (_state.value is DesktopUpdate.Available) download() }
        }
    }

    /** «Actualizar y reiniciar»: relee version.json, baja y comprueba el ZIP; al estar listo, la app se cierra e instala. */
    fun download() {
        val initial = when (val s = _state.value) {
            is DesktopUpdate.Available -> s.release
            is DesktopUpdate.Failed -> s.release ?: return
            else -> return
        }
        synchronized(jobLock) {
            if (job?.isActive == true) return
            job = scope.launch {
                var current = initial
                _state.value = DesktopUpdate.Downloading(current, 0)
                _state.value = try {
                    // Como en Android (Updater.kt): releer version.json antes de bajar evita fallar contra un SHA-256 viejo
                    // si hubo otro push a main después de check(). Si aun así cambia durante la descarga, reintenta una vez.
                    current = fetchRelease()
                    if (current.versionCode <= currentCode) {
                        DesktopUpdate.UpToDate
                    } else {
                        val zip = try {
                            downloadVerified(current, folder) { percent -> _state.value = DesktopUpdate.Downloading(current, percent) }
                        } catch (_: HashMismatchException) {
                            current = fetchRelease()
                            if (current.versionCode <= currentCode) return@launch Unit.also { _state.value = DesktopUpdate.UpToDate }
                            _state.value = DesktopUpdate.Downloading(current, 0)
                            downloadVerified(current, folder) { percent -> _state.value = DesktopUpdate.Downloading(current, percent) }
                        }
                        DesktopUpdate.Ready(current, zip)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    DesktopUpdate.Failed(e.message ?: e.javaClass.simpleName, current)
                }
            }
        }
    }

    suspend fun fetchRelease(url: String = versionUrl): DesktopRelease = withContext(Dispatchers.IO) {
        DesktopRelease.parse(read(url).decodeToString(), url.substringBeforeLast('/'))
    }

    /**
     * Baja el ZIP de [release] a [dir] (primero como .part) y lo deja solo si su SHA-256 coincide: un ZIP
     * cortado o cambiado no se instala.
     */
    suspend fun downloadVerified(release: DesktopRelease, dir: File, progress: (Int) -> Unit = {}): File = withContext(Dispatchers.IO) {
        dir.mkdirs()
        dir.listFiles { f -> f.name.endsWith(".zip") || f.name.endsWith(".part") }?.forEach { it.delete() }
        val part = File(dir, "KoreanDiary-${release.versionCode}.zip.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val conn = URL(release.zipUrl).openConnection().apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            (this as? HttpURLConnection)?.instanceFollowRedirects = true
        }
        try {
            (conn as? HttpURLConnection)?.responseCode?.let { if (it !in 200..299) throw IOException("GitHub respondió $it al bajar la versión nueva.") }
            val total = conn.contentLengthLong
            if (total > MAX_ZIP_BYTES) throw IOException("La descarga supera el tamaño permitido.")
            var done = 0L
            var shown = -1
            conn.getInputStream().use { input ->
                part.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > MAX_ZIP_BYTES) throw IOException("La descarga supera el tamaño permitido.")
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                        if (percent != shown) {
                            shown = percent
                            progress(percent)
                        }
                    }
                }
            }
            if (total > 0 && done != total) {
                part.delete()
                throw IOException("La descarga quedó incompleta ($done de $total bytes).")
            }
        } catch (e: Exception) {
            part.delete()
            throw e
        } finally {
            (conn as? HttpURLConnection)?.disconnect()
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        if (sha != release.sha256) {
            part.delete()
            throw HashMismatchException("La versión nueva llegó dañada (no coincide su SHA-256). Prueba otra vez.")
        }
        File(dir, "KoreanDiary-${release.versionCode}.zip").also { zip ->
            zip.delete()
            if (!part.renameTo(zip)) throw IOException("No se pudo guardar la versión nueva.")
        }
    }

    /**
     * Lanza `actualizar.ps1` para que, cuando esta app termine de cerrarse, reemplace el programa por [zip]
     * y lo vuelva a abrir. Devuelve false si no corre desde la carpeta del ZIP.
     */
    fun launchInstaller(zip: File): Boolean {
        val exe = launcher ?: return false
        val script = File(folder.apply { mkdirs() }, "actualizar.ps1")
        val text = requireNotNull(javaClass.getResourceAsStream("/actualizar.ps1")) { "Falta actualizar.ps1" }.use { it.readBytes() }
        script.writeBytes(text)
        installerCommand(script, ProcessHandle.current().pid(), zip, exe, log).let { command ->
            ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        }
        return true
    }

    /** El comando que corre el script: PowerShell oculto, solo para este script, sin el perfil del usuario. */
    fun installerCommand(script: File, pid: Long, zip: File, exe: File, log: File, restart: Boolean = true): List<String> =
        listOf(
            "powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden",
            "-File", script.absolutePath,
            "-AppPid", pid.toString(),
            "-Zip", zip.absolutePath,
            "-Target", exe.absoluteFile.parentFile.absolutePath,
            "-Exe", exe.absolutePath,
            "-Log", log.absolutePath,
        ) + if (restart) emptyList() else listOf("-NoRestart")

    /**
     * Qué pasó en la última actualización, si fue hace poco (la app recién abierta lo muestra una vez):
     * «Actualizada a 1.0.N» o el error del script.
     */
    fun lastResult(maxAgeMs: Long = 15 * 60_000L): String? = runCatching {
        val file = log.takeIf { it.isFile && System.currentTimeMillis() - it.lastModified() < maxAgeMs } ?: return@runCatching null
        val last = file.readLines().lastOrNull { it.isNotBlank() }?.substringAfter(' ')?.substringAfter(' ') ?: return@runCatching null
        file.setLastModified(0)
        when {
            last.startsWith("Error") -> "La actualización no se pudo instalar: ${last.removePrefix("Error:").trim()} Sigues con la versión $currentName."
            last.startsWith("Actualizada") -> "Listo: la app se actualizó a la versión $currentName."
            else -> null
        }
    }.getOrNull()

    private fun read(url: String): ByteArray {
        val conn = URL(url).openConnection().apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            (conn as? HttpURLConnection)?.responseCode?.let { if (it !in 200..299) throw IOException("GitHub respondió $it.") }
            return conn.getInputStream().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > MAX_MANIFEST_BYTES) throw IOException("version.json supera el tamaño permitido.")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } finally {
            (conn as? HttpURLConnection)?.disconnect()
        }
    }
}
