package com.jorge.koreandiary.sync

import com.jorge.koreandiary.anki.AnkiSnapshot
import com.jorge.koreandiary.data.db.AppDatabase
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

interface DriveAuthorization {
    suspend fun token(): String
    suspend fun invalidate(token: String)
    fun accept(token: String) {}
    fun forget()
}

data class LinkStatus(val connected: Boolean = false, val email: String = "", val lastSync: Long = 0,
    val busy: Boolean = false, val message: String = "")

/** El vínculo y la identidad del equipo viven fuera de las copias portables de Room. */
class StudySync(
    db: AppDatabase, private val linkFile: File, platform: String,
    private val auth: DriveAuthorization, private val scope: CoroutineScope,
    levels: () -> StudyLevels, setLevels: (StudyLevels) -> Unit,
    lessons: suspend () -> List<String>? = { null },
    ankiStatus: suspend () -> String? = { null },
    private val pollIntervalMs: Long = 120_000L,
) {
    // Un drive-link.json truncado o corrupto no debe impedir abrir la app: arranca desconectado.
    private var link = if (linkFile.isFile) runCatching { JSONObject(linkFile.readText()) }.getOrElse { JSONObject() } else JSONObject()
    private val writer = link.optString("device").ifEmpty { platform + "-" + UUID.randomUUID() }
    private val exchange = StudyExchange(db, writer, levels, setLevels, lessons, ankiStatus)
    private val changes = db.syncDao()
    private val gate = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val forced = java.util.concurrent.atomic.AtomicBoolean(false)
    private val mutable = MutableStateFlow(LinkStatus(link.optBoolean("connected"), link.optString("email")))
    val state = mutable.asStateFlow()
    val pending = changes.pendingCount()
    /** Último estado de Anki (`Coreano` sin Evita) sincronizado desde la PC. */
    val ankiStatus: Flow<AnkiSnapshot?> = exchange.observeAnkiStatus()

    init {
        scope.launch(Dispatchers.IO) {
            if (state.value.connected) mutable.update { it.copy(lastSync = changes.checkpoint()?.lastSync ?: 0) }
            if (state.value.connected) request()
            for (signal in wake) {
                delay(1500)
                wake.tryReceive()
                runOnce(force = forced.getAndSet(false))
            }
        }
        scope.launch(Dispatchers.IO) {
            // Room sigue siendo el registro durable si se cierra el proceso antes del próximo envío.
            state.map { it.connected }.distinctUntilChanged().collectLatest { active ->
                if (active) db.invalidationTracker.createFlow("words", "grammar_points", "review_events", "pages", "pending_words", emitInitialState = false)
                    .collect { wake.trySend(Unit) }
            }
        }
        if (pollIntervalMs > 0L) {
            scope.launch {
                while (isActive) {
                    delay(pollIntervalMs)
                    request()
                }
            }
        }
    }

    fun request() {
        if (state.value.connected) { forced.set(true); wake.trySend(Unit) }
    }
    fun report(message: String) { mutable.update { it.copy(message = message) } }

    suspend fun connect(firstToken: String) = withContext(Dispatchers.IO) {
        gate.withLock {
            mutable.update { it.copy(busy = true, message = "") }
            try {
                val user = GoogleStudyDrive(firstToken).user()
                val pinned = changes.checkpoint()?.account ?: link.optString("account").ifEmpty { null }
                require(pinned == null || pinned == user.id) { "Elige la cuenta de Google que ya está vinculada a este diario." }
                auth.accept(firstToken)
                val next = JSONObject(link.toString())
                    .put("device", writer).put("account", user.id).put("email", user.email).put("connected", true)
                persist(next)
                link = next
                mutable.update { it.copy(connected = true, email = user.email) }
                request()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { report(e.message ?: "No se pudo conectar con Google.") }
            finally { mutable.update { it.copy(busy = false) } }
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        gate.withLock {
            val next = JSONObject(link.toString()).put("connected", false)
            persist(next)
            link = next
            auth.forget()
            mutable.value = LinkStatus()
        }
    }

    suspend fun runOnce(force: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        gate.withLock {
            if (!state.value.connected) return@withLock true
            mutable.update { it.copy(busy = true, message = "") }
            try {
                exchange.reconcile()
                if (!force && exchange.outgoing().isEmpty() && System.currentTimeMillis() - state.value.lastSync < 120_000) return@withLock true
                val account = link.optString("account").ifEmpty { null }
                val token = auth.token()
                val user = try {
                    synchronizeStudy(exchange, GoogleStudyDrive(token), account)
                } catch (e: DriveFailure) {
                    if (e.status != 401) throw e
                    auth.invalidate(token)
                    synchronizeStudy(exchange, GoogleStudyDrive(auth.token()), account)
                }
                mutable.update { it.copy(email = user.email, lastSync = changes.checkpoint()?.lastSync ?: 0) }
                true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                report(if (e is java.net.UnknownHostException || e is java.net.SocketTimeoutException)
                    "Sin conexión con Drive. Tus cambios siguen guardados en este equipo." else e.message ?: "No se pudo sincronizar.")
                false
            } finally { mutable.update { it.copy(busy = false) } }
        }
    }

    suspend fun selection(kind: String) = if (state.value.connected) exchange.dailySelection(kind) else null
    suspend fun lessonGrammar(local: List<String>) = if (state.value.connected) (local + exchange.sharedLessons()).distinct() else local
    suspend fun sharedAnkiStatus(): AnkiSnapshot? = exchange.sharedAnkiStatus()

    private fun persist(data: JSONObject) {
        linkFile.parentFile?.mkdirs()
        val temp = File(linkFile.parentFile, linkFile.name + ".tmp")
        try {
            temp.writeText(data.toString())
            try {
                Files.move(temp.toPath(), linkFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), linkFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
