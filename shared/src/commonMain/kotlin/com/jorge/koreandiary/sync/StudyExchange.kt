package com.jorge.koreandiary.sync

import androidx.room3.withWriteTransaction
import com.jorge.koreandiary.anki.AnkiSnapshot
import com.jorge.koreandiary.data.db.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import java.time.LocalDate

/** Clave de la foto del estado de Anki (`Coreano` sin Evita) compartida por Google Drive. */
internal const val ANKI_STATUS_KEY = "anki/status"

/** Los lotes son inmutables. El orden de entrega, repetirlos o cerrar la app después de subirlos da el mismo resultado. */
data class StudyEdit(val key: String, val body: String?, val revision: Long, val writer: String) {
    fun encode() = array(key, body, revision, writer)

    companion object {
        fun decode(a: JSONArray) = StudyEdit(a.getString(0), a.textOrNull(1), a.getLong(2), a.getString(3))
    }
}

class StudyExchange(
    val db: AppDatabase,
    private val device: String,
    private val levels: () -> StudyLevels,
    private val setLevels: (StudyLevels) -> Unit,
    private val lessonForms: suspend () -> List<String>? = { null },
    private val ankiStatus: suspend () -> String? = { null },
) {
    private val dao = db.syncDao()

    suspend fun reconcile(incoming: List<StudyEdit> = emptyList(), checkpoint: DriveCheckpoint? = null) {
        val lessons = lessonForms()?.let { JSONArray(it).toString() }
        val anki = ankiStatus()
        var levelsToApply: Pair<StudyLevels, StudyLevels>? = null
        db.withWriteTransaction {
            val projection = StudyProjection(db)
            val prior = dao.all().associateBy { it.key }
            val currentLevels = levels()
            val local = projection.read(currentLevels).toMutableMap()
            if (lessons != null) local["lessons/phone"] = lessons
            if (anki != null) local[ANKI_STATUS_KEY] = anki
            if (prior.isEmpty()) local.putAll(projection.initialSeeds())
            val records = prior.toMutableMap()
            val changed = mutableSetOf<String>()
            val written = mutableSetOf<String>()
            val revision = if (prior.isEmpty()) 0L else maxOf(System.currentTimeMillis(), (prior.values.maxOf { it.revision }) + 1)
            // Un equipo recién instalado (sin checkpoint ni datos propios y con niveles de fábrica) no
            // debe emitir `levels/study` antes de recibir la copia de Drive: en empate de revisión (o
            // durante un fullScan de varias páginas) pisaría el nivel real del otro equipo.
            val skipFactoryLevels = dao.checkpoint() == null &&
                prior.values.none { it.writer == device } &&
                local.keys.all { it == STUDY_LEVELS_KEY || it in prior } &&
                currentLevels.isFactoryStudy()
            // Las semillas son permanentes; `lessons/` solo lo emite quien tiene workbook y `anki/`
            // solo quien tiene AnkiConnect (PC): otro equipo nunca debe emitir null ni borrar lo sincronizado.
            for (k in local.keys + prior.keys) {
                if ((k.startsWith("seed/") || k.startsWith("lessons/") || k.startsWith("anki/")) && k !in local) continue
                if (k == STUDY_LEVELS_KEY && skipFactoryLevels) continue
                if (k == VOCAB_TEST_KEY && k !in local) {
                    // Este equipo no tiene la prueba (p. ej. tras restaurar una copia): se toma la registrada.
                    if (vocabTestIn(prior[k]?.body) != null) changed += k
                    continue
                }
                val before = prior[k]
                val value = local[k]
                if (value == before?.observed) continue
                records[k] = StudyChange(k, value, revision, device, value, true)
                written += k
                if (k.startsWith("event/") || k.startsWith("seed/")) changed += k
            }
            for (edit in incoming) {
                val old = records[edit.key]
                if (old != null && (old.revision > edit.revision || old.revision == edit.revision && old.writer >= edit.writer)) continue
                records[edit.key] = StudyChange(edit.key, edit.body, edit.revision, edit.writer, old?.observed, false)
                written += edit.key
                if (old?.body != edit.body) changed += edit.key
            }
            if (changed.isNotEmpty()) {
                val updatedLevels = projection.apply(records, changed, currentLevels)
                if (updatedLevels != null) {
                    levelsToApply = currentLevels to updatedLevels
                }
                val after = projection.read(updatedLevels ?: currentLevels)
                for ((k, r) in records.toMap()) {
                    if (k.startsWith("seed/") || k.startsWith("lessons/") || k.startsWith("anki/")) continue
                    if (r.observed != after[k]) {
                        records[k] = r.copy(observed = after[k])
                        written += k
                    }
                }
            }
            if (written.isNotEmpty()) dao.save(written.map(records::getValue))
            if (checkpoint != null) dao.saveCheckpoint(checkpoint)
        }
        // Aplicar cambios de ajustes fuera de la transacción de Room: si SQLite hace rollback, los ajustes no quedan desfasados.
        levelsToApply?.let { (beforeLevels, updatedLevels) ->
            val now = levels()
            val sameLevels = now.level == beforeLevels.level && now.grammar == beforeLevels.grammar
            val merged = StudyLevels(
                level = if (sameLevels) updatedLevels.level else now.level,
                grammar = if (sameLevels) updatedLevels.grammar else now.grammar,
                vocabTest = if (now.vocabTest == beforeLevels.vocabTest) updatedLevels.vocabTest else now.vocabTest,
            )
            if (merged != now) setLevels(merged)
        }
    }

    suspend fun outgoing() = dao.outgoing().map { StudyEdit(it.key, it.body, it.revision, it.writer) }
    suspend fun acknowledge(batch: List<StudyEdit>) = db.withWriteTransaction {
        batch.forEach { dao.acknowledge(it.key, it.revision, it.writer) }
    }

    suspend fun dailySelection(kind: String, date: String = LocalDate.now().toString()): SharedSelection? {
        val saved = dao.dailySelection(date, kind)?.let(::JSONArray) ?: return null
        val projection = StudyProjection(db)
        projection.catalog()
        return projection.selection(saved).takeIf { it.items.isNotEmpty() }
    }

    suspend fun sharedLessons(): List<String> = dao.record("lessons/phone")?.body?.let { JSONArray(it).strings() }.orEmpty()

    fun observeAnkiStatus(): Flow<AnkiSnapshot?> = dao.observeRecord(ANKI_STATUS_KEY).map { AnkiSnapshot.decode(it) }

    suspend fun sharedAnkiStatus(): AnkiSnapshot? = AnkiSnapshot.decode(dao.record(ANKI_STATUS_KEY)?.body)
}

data class DriveUser(val id: String, val email: String)
data class DrivePage(val files: List<String>, val next: String?, val cursor: String? = null)

interface StudyDrive {
    fun user(): DriveUser
    fun startCursor(): String
    fun files(page: String?): DrivePage
    fun changes(cursor: String): DrivePage
    fun read(id: String): List<StudyEdit>
    fun upload(edits: List<StudyEdit>)
}

class DriveFailure(val status: Int, message: String) : java.io.IOException(message)

/** El cursor solo avanza en la transacción que guarda todos sus cambios. */
suspend fun synchronizeStudy(exchange: StudyExchange, drive: StudyDrive, expectedAccount: String? = null): DriveUser {
    val user = drive.user()
    val dao = exchange.db.syncDao()
    val saved = dao.checkpoint()
    require((expectedAccount == null || expectedAccount == user.id) && (saved == null || saved.account == user.id)) {
        "Esta base está vinculada a otra cuenta. Conecta la misma cuenta de Google que usaste con este diario."
    }
    var cursor = saved?.cursor.orEmpty()
    suspend fun fullScan(): String {
        val mark = drive.startCursor()
        var page: String? = null
        do {
            val result = drive.files(page)
            exchange.reconcile(result.files.flatMap(drive::read))
            page = result.next
        } while (page != null)
        return mark
    }
    if (cursor.isEmpty()) cursor = fullScan()
    var rescanned = false
    while (true) {
        val result = try { drive.changes(cursor) } catch (e: DriveFailure) {
            // Drive Changes v3 devuelve 410 o 400 cuando el `pageToken` expiró o ya no es válido.
            if ((e.status != 410 && e.status != 400) || rescanned) throw e
            rescanned = true
            cursor = fullScan()
            continue
        }
        cursor = result.next ?: requireNotNull(result.cursor) { "Drive no devolvió el punto de continuación." }
        exchange.reconcile(result.files.flatMap(drive::read), DriveCheckpoint(account = user.id, cursor = cursor, lastSync = saved?.lastSync ?: 0))
        if (result.next == null) break
    }
    while (true) {
        val batch = exchange.outgoing()
        if (batch.isEmpty()) break
        drive.upload(batch)
        exchange.acknowledge(batch)
    }
    dao.saveCheckpoint(DriveCheckpoint(account = user.id, cursor = cursor, lastSync = System.currentTimeMillis()))
    return user
}
