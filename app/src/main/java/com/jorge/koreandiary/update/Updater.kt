package com.jorge.koreandiary.update

import com.jorge.koreandiary.BuildConfig
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import com.jorge.koreandiary.KoreanDiaryApp
import com.jorge.koreandiary.ai.optText
import kotlinx.coroutines.CancellationException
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

/** Lo que publica GitHub Actions en version.json junto al APK del release "latest". */
data class ReleaseInfo(
    val versionCode: Long,
    val versionName: String,
    val commit: String,
    val notes: String,
    val sha256: String?,
    val size: Long,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val info: ReleaseInfo) : UpdateState
    /** Falta permitir "Instalar apps desconocidas" para esta app (una sola vez). */
    data class NeedsPermission(val info: ReleaseInfo) : UpdateState
    data class Downloading(val info: ReleaseInfo, val progress: Float) : UpdateState
    /** Guardando una copia de todo antes de instalar. */
    data class BackingUp(val info: ReleaseInfo) : UpdateState
    /** [backupNote]: dónde quedó la copia de antes de actualizar. */
    data class Installing(val info: ReleaseInfo, val backupNote: String? = null) : UpdateState
    /**
     * Android pidió confirmación explícita para instalar. Se muestra un botón en primer plano en vez
     * de llamar `startActivity` desde un BroadcastReceiver (bloqueado por BAL en Android 10+).
     */
    data class PendingConfirmation(val info: ReleaseInfo, val confirmIntent: Intent, val backupNote: String? = null) : UpdateState
    /** [backupFailed]: no se instaló porque no se pudo guardar la copia; se puede actualizar sin ella. */
    data class Error(val message: String, val info: ReleaseInfo? = null, val backupFailed: Boolean = false) : UpdateState
}

/**
 * Actualizaciones desde el release "latest" de GitHub, sin salir de la app:
 * 1. Lee version.json y compara su versionCode (número de compilación de Actions) con el instalado.
 * 2. Descarga el APK y verifica su SHA-256.
 * 3. Guarda una copia de todo ([beforeInstall]): si la versión nueva fallara, tus datos están a salvo.
 * 4. Lo instala con PackageInstaller. Desde Android 12, al actualizarse a sí misma con
 *    UPDATE_PACKAGES_WITHOUT_USER_ACTION, el sistema puede instalar sin pedir confirmación.
 * Android además exige que el APK esté firmado con la misma llave que la app instalada.
 */
class Updater(private val app: Application) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    val currentVersionCode: Long
    val currentVersionName: String

    init {
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        currentVersionCode = PackageInfoCompat.getLongVersionCode(info)
        currentVersionName = info.versionName ?: "?"
    }

    /**
     * Copia de seguridad antes de instalar; devuelve qué mostrar. La conecta el `AppContainer`
     * (el actualizador se crea antes que la copia, que necesita su número de versión).
     */
    var beforeInstall: (suspend (ReleaseInfo) -> String)? = null

    /**
     * Lo último antes de que Android reemplace la app (y la cierre sin avisar a la pantalla): guardar
     * lo que estés escribiendo. También lo conecta el `AppContainer`.
     */
    var beforeCommit: (suspend () -> Unit)? = null

    /** Descargar, copiar e instalar no dependen de la pantalla: siguen aunque salgas de donde empezaste. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var installJob: Job? = null

    /** Empieza a descargar e instalar [info], si no hay ya una instalación en curso. */
    fun startInstall(info: ReleaseInfo, skipBackup: Boolean = false) {
        val current = _state.value
        if (installJob?.isActive == true || current is UpdateState.Installing || current is UpdateState.PendingConfirmation) return
        installJob = scope.launch { downloadAndInstall(info, skipBackup) }
    }

    /** Cuándo respondió el último chequeo (reloj del sistema desde el arranque); 0 = todavía ninguno. */
    private var lastCheckAt = 0L

    /**
     * Con [silent], los errores de red no se muestran (chequeo automático al abrir la app). El
     * automático corre cada vez que se crea la pantalla, también al girar el celular o cambiar de
     * tema: no vuelve a consultar si ya respondió uno hace menos de una hora. El botón siempre consulta.
     */
    suspend fun check(silent: Boolean = false) {
        // La versión de prueba es otra app (otro applicationId): el APK publicado no la actualiza.
        if (BuildConfig.PRUEBA) {
            _state.value = if (silent) UpdateState.Idle else UpdateState.Error("La versión de prueba no se actualiza sola: se compila e instala de nuevo (docs/PRUEBAS.md).")
            return
        }
        val busy = _state.value
        if (busy is UpdateState.Checking || busy is UpdateState.Downloading || busy is UpdateState.BackingUp ||
            busy is UpdateState.Installing || busy is UpdateState.PendingConfirmation
        ) return
        if (silent && lastCheckAt != 0L && android.os.SystemClock.elapsedRealtime() - lastCheckAt < AUTO_CHECK_EVERY_MS) return
        _state.value = UpdateState.Checking
        _state.value = try {
            val info = fetchReleaseInfo()
            lastCheckAt = android.os.SystemClock.elapsedRealtime()
            if (info.versionCode > currentVersionCode) UpdateState.Available(info) else UpdateState.UpToDate
        } catch (e: CancellationException) {
            // Se canceló (giraste el celular, saliste de Ajustes): no es un error ni un chequeo hecho.
            // Queda como estaba, para que el siguiente chequeo sí consulte.
            _state.value = busy
            throw e
        } catch (e: Exception) {
            if (silent) UpdateState.Idle else UpdateState.Error("No se pudo buscar actualizaciones: ${e.message}")
        }
    }

    /** El APK bajado no coincide con el SHA-256 de version.json. */
    private class HashMismatch : IOException("el archivo descargado está dañado (SHA-256 distinto)")

    /** Lo que dice version.json ahora mismo; si no se puede leer, lo que ya se sabía. */
    private suspend fun latestOr(known: ReleaseInfo): ReleaseInfo = try {
        fetchReleaseInfo().takeIf { it.versionCode >= known.versionCode } ?: known
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        known
    }

    /** Con [skipBackup] instala sin guardar la copia antes (si la copia falló y decides seguir). */
    private suspend fun downloadAndInstall(requested: ReleaseInfo, skipBackup: Boolean = false) {
        if (!app.packageManager.canRequestPackageInstalls()) {
            _state.value = UpdateState.NeedsPermission(requested)
            return
        }
        var info = requested
        try {
            _state.value = UpdateState.Downloading(info, 0f)
            // El APK del release es siempre el último. Si se publicó otra versión desde que salió el
            // aviso, el SHA-256 que se tenía era el de la anterior: la descarga «estaba dañada» y
            // «Reintentar» fallaba igual. Se relee version.json justo antes de bajar.
            info = latestOr(info)
            val apk = try {
                download(info)
            } catch (e: HashMismatch) {
                // Se publicó justo entre leer la versión y bajar el APK: una vez más, con lo último.
                info = latestOr(info)
                _state.value = UpdateState.Downloading(info, 0f)
                download(info)
            }
            var note: String? = null
            val backup = beforeInstall
            if (!skipBackup && backup != null) {
                _state.value = UpdateState.BackingUp(info)
                note = try {
                    backup(info)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.value = UpdateState.Error(
                        "No se pudo guardar la copia antes de actualizar (${e.message ?: e.javaClass.simpleName}). No se instaló nada.",
                        info,
                        backupFailed = true,
                    )
                    return
                }
            }
            _state.value = UpdateState.Installing(info, note)
            install(apk)
        } catch (e: CancellationException) {
            _state.value = UpdateState.Available(info)
            throw e
        } catch (e: Exception) {
            _state.value = UpdateState.Error("La actualización falló: ${e.message}", info)
        }
    }

    /** Abre el ajuste del sistema para permitir que esta app instale actualizaciones. */
    fun permissionSettingsIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun dismiss() {
        val s = _state.value
        when (s) {
            is UpdateState.Error, is UpdateState.UpToDate -> _state.value = UpdateState.Idle
            is UpdateState.PendingConfirmation -> _state.value = UpdateState.Available(s.info)
            else -> Unit
        }
    }

    internal fun onPendingUserAction(confirm: Intent) {
        val cur = _state.value as? UpdateState.Installing ?: return
        _state.value = UpdateState.PendingConfirmation(cur.info, confirm, cur.backupNote)
    }

    internal fun onInstallFailed(message: String?) {
        val info = when (val s = _state.value) {
            is UpdateState.Installing -> s.info
            is UpdateState.PendingConfirmation -> s.info
            else -> null
        }
        _state.value = UpdateState.Error("Android no instaló la actualización: ${message ?: "motivo desconocido"}", info)
    }

    private suspend fun fetchReleaseInfo(): ReleaseInfo = withContext(Dispatchers.IO) {
        val conn = (URL(VERSION_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            useCaches = false
            instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            val text = readLimitedText(conn.inputStream, MAX_MANIFEST_BYTES)
            parseReleaseInfo(text)
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun download(info: ReleaseInfo): File = withContext(Dispatchers.IO) {
        val expectedSha = info.sha256 ?: throw IOException("version.json no trae un SHA-256 válido.")
        val dir = File(app.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "koreandiary-${info.versionCode}.apk")
        val conn = (URL(APK_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            useCaches = false
            instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.size
            if (total > MAX_APK_BYTES) throw IOException("el APK supera el tamaño permitido")
            val digest = MessageDigest.getInstance("SHA-256")
            var read = 0L
            var lastReported = 0f
            conn.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        read += n
                        if (read > MAX_APK_BYTES) {
                            file.delete()
                            throw IOException("el APK supera el tamaño permitido")
                        }
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        if (total > 0) {
                            val p = read.toFloat() / total
                            if (p - lastReported >= 0.01f) {
                                lastReported = p
                                _state.value = UpdateState.Downloading(info, p.coerceAtMost(1f))
                            }
                        }
                    }
                }
            }
            if (total > 0 && read != total) {
                file.delete()
                throw IOException("la descarga se cortó antes de terminar")
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (!hash.equals(expectedSha, ignoreCase = true)) {
                file.delete()
                throw HashMismatch()
            }
            file
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun install(apk: File) = withContext(Dispatchers.IO) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("koreandiary.apk", 0, apk.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val callback = PendingIntent.getBroadcast(
                    app, sessionId, Intent(app, InstallResultReceiver::class.java), flags,
                )
                // Lo último: al aceptar la instalación, Android cierra la app sin pasar por la pantalla.
                saveBeforeCommit()
                session.commit(callback.intentSender)
            }
        } catch (e: Exception) {
            // Una instalación que no llegó a pedirse no queda ocupando espacio.
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }

    /** Guarda lo que estés escribiendo; si falla, la instalación sigue (la copia ya está hecha). */
    private suspend fun saveBeforeCommit() {
        val save = beforeCommit ?: return
        try {
            withContext(Dispatchers.Main) { save() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nada: se guardó lo que se pudo.
        }
    }

    companion object {
        private const val BASE = "https://github.com/myussu/koreanDiary/releases/download/latest"
        private const val VERSION_URL = "$BASE/version.json"
        private const val APK_URL = "$BASE/koreandiary.apk"
        private const val MAX_MANIFEST_BYTES = 1024 * 1024
        private const val MAX_APK_BYTES = 250L * 1024 * 1024
        private val HEX64 = Regex("^[0-9a-fA-F]{64}$")

        /** El chequeo automático no consulta más seguido que esto. */
        private const val AUTO_CHECK_EVERY_MS = 60 * 60_000L

        internal fun parseReleaseInfo(raw: String): ReleaseInfo {
            val json = JSONObject(raw)
            val sha = json.optText("sha256")?.trim()?.takeIf { HEX64.matches(it) }
            return ReleaseInfo(
                versionCode = json.getLong("versionCode"),
                versionName = json.optText("versionName")?.trim() ?: "?",
                commit = json.optText("commit")?.trim().orEmpty(),
                notes = json.optText("notes")?.trim().orEmpty(),
                sha256 = sha,
                size = json.optLong("size", -1),
            )
        }

        private fun readLimitedText(stream: java.io.InputStream, maxBytes: Int): String {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            stream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > maxBytes) throw IOException("version.json supera el tamaño permitido")
                    out.write(buf, 0, n)
                }
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }
}

/**
 * Resultado de PackageInstaller. Si el sistema pide confirmación, expone [UpdateState.PendingConfirmation]
 * para que la pantalla en primer plano abra el diálogo sin chocar con BAL (Android 10+).
 * Si la instalación funciona, Android cierra la app para reemplazarla; al abrirla ya es la nueva versión.
 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val updater = (context.applicationContext as KoreanDiaryApp).container.updater
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm != null) updater.onPendingUserAction(confirm)
                else updater.onInstallFailed("no llegó el diálogo de confirmación")
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> updater.onInstallFailed(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
