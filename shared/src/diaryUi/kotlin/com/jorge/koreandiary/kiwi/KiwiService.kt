package com.jorge.koreandiary.kiwi

import com.jorge.koreandiary.dictionary.SentenceAnalyzer
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Kiwi en la app (decidido con Jorge el 2026-11-24): el modelo se baja una vez desde Ajustes al
 * almacenamiento que no entra en la copia (`noBackupFilesDir/kiwi/<versión>`: no es dato tuyo y se
 * puede volver a bajar) y se carga solo cuando una pantalla lo pide. Ocupa ~230 MB de memoria
 * mientras está cargado, así que se suelta solo tras [IDLE_MS] sin usarlo. Sin el modelo (o si este
 * celular no puede cargarlo), [analyzer] da null y todo sigue con el lematizador.
 */
class KiwiService(private val storage: File, private val scope: CoroutineScope) {

    /** En qué está el modelo, para Ajustes. */
    sealed interface Install {
        data object Missing : Install
        data class Downloading(val done: Long, val total: Long) : Install
        data object Unpacking : Install
        data class Ready(val bytes: Long) : Install
        data class Failed(val message: String) : Install
    }

    private val root get() = File(storage, "kiwi")
    private val dir get() = File(root, VERSION)

    private val _install = MutableStateFlow(if (isInstalled()) Install.Ready(size(dir)) else Install.Missing)
    val install: StateFlow<Install> = _install.asStateFlow()

    private val loadLock = Mutex()
    // Kiwi se carga en su propio hilo: tarda ~1 s y no debe frenar ni la interfaz ni Default.
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "kiwi") }.asCoroutineDispatcher()
    @Volatile private var loaded: KiwiAnalyzer? = null
    /** Si cargar falló (librería que este celular no puede usar), no se reintenta hasta reabrir la app. */
    @Volatile private var unusable: String? = null
    @Volatile private var closed = false
    private val idle = AtomicReference<Job?>(null)
    private val download = AtomicReference<Job?>(null)

    fun isInstalled(): Boolean = File(dir, READY).isFile

    /** ¿Ya está cargado? Para usarlo sin cargarlo (en el diario, donde 230 MB más no valen la pena). */
    fun loadedOrNull(): SentenceAnalyzer? = loaded?.also { touch() }

    /**
     * El analizador, cargándolo si hace falta (la primera vez ~1 s). null si el modelo no está bajado
     * o no se pudo cargar.
     */
    suspend fun analyzer(): SentenceAnalyzer? {
        if (closed) return null
        loaded?.let {
            touch()
            return it
        }
        if (!isInstalled() || unusable != null) return null
        return loadLock.withLock {
            // Re-verificar bajo lock: remove() o close() pudo borrar el modelo mientras esperábamos.
            if (closed || !isInstalled() || unusable != null) return@withLock null
            loaded ?: withContext(loader) {
                try {
                    KiwiAnalyzer.load(dir)
                } catch (e: Throwable) {
                    // UnsatisfiedLinkError (un celular de 32 bits) o el modelo roto: se avisa en Ajustes.
                    java.util.logging.Logger.getLogger(TAG).log(java.util.logging.Level.WARNING, "No se pudo cargar Kiwi", e)
                    unusable = e.message ?: e.javaClass.simpleName
                    _install.value = Install.Failed("No se pudo cargar el analizador en este dispositivo: ${unusable}. Prueba «Quitar» y descargarlo otra vez.")
                    null
                }
            }?.also {
                loaded = it
                touch()
            }
        }
    }

    /** Un rato sin usarlo y se suelta (la memoria vuelve); se vuelve a cargar cuando se pida. */
    private fun touch() {
        if (closed) return
        val next = scope.launch {
            delay(IDLE_MS)
            loadLock.withLock {
                if (!isActive) return@withLock
                loaded?.close()
                loaded = null
            }
        }
        idle.getAndSet(next)?.cancel()
        if (closed) idle.getAndSet(null)?.cancel()
    }

    /** Baja el modelo del release oficial, comprueba que es el archivo esperado y lo deja listo. */
    fun download() {
        if (closed || isInstalled()) return
        val existing = download.get()
        if (existing?.isActive == true) return
        lateinit var job: Job
        job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val tmp = File(root, "descarga.tgz")
            val staging = File(root, "$VERSION.nuevo")
            try {
                root.mkdirs()
                _install.value = Install.Downloading(0, KiwiModel.SIZE)
                fetch(KiwiModel.url(VERSION), tmp)
                currentCoroutineContext().ensureActive()
                _install.value = Install.Unpacking
                staging.deleteRecursively()
                val ctx = currentCoroutineContext()
                tmp.inputStream().use { KiwiModel.extract(it, staging) { ctx.ensureActive() } }
                File(staging, READY).writeText(VERSION)
                loadLock.withLock {
                    ctx.ensureActive()
                    dir.deleteRecursively()
                    if (!staging.renameTo(dir)) throw IOException("No pude dejar el modelo en su carpeta")
                    // Las versiones anteriores ya no sirven.
                    root.listFiles().orEmpty().filter { it.isDirectory && it.name != VERSION }.forEach { it.deleteRecursively() }
                    unusable = null
                    _install.value = Install.Ready(size(dir))
                }
            } catch (e: Throwable) {
                if (e is CancellationException || !currentCoroutineContext().isActive) {
                    staging.deleteRecursively()
                    throw if (e is CancellationException) e else CancellationException("Descarga cancelada", e)
                }
                java.util.logging.Logger.getLogger(TAG).log(java.util.logging.Level.WARNING, "Falló la descarga de Kiwi", e)
                staging.deleteRecursively()
                _install.value = Install.Failed(message(e))
            } finally {
                tmp.delete()
                download.compareAndSet(job, null)
            }
        }
        if (!download.compareAndSet(existing, job)) {
            job.cancel()
            return
        }
        job.start()
    }

    /**
     * «Reintentar» después de un fallo. Si el modelo no está, se baja otra vez. Si está y lo que falló
     * fue cargarlo, se prueba a cargarlo de nuevo: antes el botón llamaba a [download], que con el
     * modelo en su carpeta no hace nada, y quedaba sin efecto. Si vuelve a fallar, sale el aviso otra vez.
     */
    fun retry() {
        if (closed) return
        if (!isInstalled()) {
            download()
            return
        }
        unusable = null
        _install.value = Install.Ready(size(dir))
        scope.launch { analyzer() }
    }

    /** Cierra los recursos nativos al cerrar o reemplazar el diario de Windows. */
    suspend fun close() {
        closed = true
        idle.getAndSet(null)?.cancel()
        download.getAndSet(null)?.cancelAndJoin()
        loadLock.withLock {
            loaded?.close()
            loaded = null
        }
        loader.close()
    }

    /** «Quitar»: suelta el analizador y borra el modelo (se puede volver a bajar). */
    fun remove() {
        idle.getAndSet(null)?.cancel()
        val running = download.getAndSet(null)
        running?.cancel()
        scope.launch(Dispatchers.IO) {
            running?.join()
            loadLock.withLock {
                loaded?.close()
                loaded = null
                root.deleteRecursively()
                unusable = null
                _install.value = Install.Missing
            }
        }
    }

    private suspend fun fetch(url: String, to: File) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            // GitHub manda a objects.githubusercontent.com: https a https se sigue solo.
            instanceFollowRedirects = true
        }
        val job = currentCoroutineContext()[Job]
        // Cortar el socket al cancelar evita esperar al readTimeout de 60 s cuando se pulsa «Quitar».
        val cancelHook = job?.invokeOnCompletion { if (job.isCancelled) runCatching { connection.disconnect() } }
        try {
            currentCoroutineContext().ensureActive()
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("el servidor respondió $code")
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: KiwiModel.SIZE
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var shown = 0L
            connection.inputStream.use { input ->
                to.outputStream().buffered().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        done += n
                        if (done - shown > 512 * 1024) {
                            shown = done
                            _install.value = Install.Downloading(done, total)
                        }
                    }
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            if (sha != KiwiModel.SHA256) throw IOException("el archivo bajado no es el esperado (¿se cortó?)")
        } finally {
            cancelHook?.dispose()
            connection.disconnect()
        }
    }

    private fun message(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> "Sin conexión: conéctate a internet y vuelve a intentar."
        is java.net.SocketTimeoutException -> "La descarga se cortó por tiempo. Vuelve a intentar, mejor con Wi-Fi."
        else -> "No se pudo bajar el analizador: ${e.message ?: e.javaClass.simpleName}"
    }

    companion object {
        private const val TAG = "Kiwi"
        private const val READY = ".listo"
        const val IDLE_MS = 3 * 60_000L
        val VERSION: String = KiwiModel.VERSION

        fun size(dir: File): Long = dir.listFiles().orEmpty().sumOf { it.length() }
    }
}
