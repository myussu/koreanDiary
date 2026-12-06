package com.jorge.koreandiary.data.db

import androidx.room3.*
import kotlinx.coroutines.flow.Flow

/** Estado convergente de un dato. observed conserva la última proyección en las tablas locales. */
@Entity(tableName = "study_changes")
data class StudyChange(@PrimaryKey val key: String, val body: String?, val revision: Long, val writer: String,
    val observed: String?, val pending: Boolean)

@Entity(tableName = "drive_checkpoint")
data class DriveCheckpoint(@PrimaryKey val slot: Int = 1, val account: String, val cursor: String, val lastSync: Long)

data class PageSelection(val id: Long, val syncId: String, val date: String, val kind: String,
    val createdAt: Long, val suggestedItems: String, val newGrammar: String?)

@Dao
interface StudySyncDao {
    @Query("SELECT * FROM study_changes") suspend fun all(): List<StudyChange>
    @Query("SELECT * FROM study_changes WHERE `key` = :key") suspend fun record(key: String): StudyChange?
    @Query("SELECT body FROM study_changes WHERE `key` = :key") fun observeRecord(key: String): Flow<String?>
    @Upsert suspend fun save(changes: List<StudyChange>)
    @Query("SELECT * FROM study_changes WHERE pending = 1 ORDER BY `key` LIMIT 250") suspend fun outgoing(): List<StudyChange>
    @Query("UPDATE study_changes SET pending = 0 WHERE `key` = :key AND revision = :revision AND writer = :writer")
    suspend fun acknowledge(key: String, revision: Long, writer: String)
    @Query("SELECT COUNT(*) FROM study_changes WHERE pending = 1") fun pendingCount(): Flow<Int>
    @Query("SELECT * FROM drive_checkpoint WHERE slot = 1") suspend fun checkpoint(): DriveCheckpoint?
    @Upsert suspend fun saveCheckpoint(checkpoint: DriveCheckpoint)
    @Query("""SELECT body FROM study_changes WHERE `key` LIKE 'page/%' AND body IS NOT NULL
        AND json_extract(body, '$[0]') = :date AND json_extract(body, '$[1]') = :kind
        AND json_array_length(body, '$[3]') > 0 ORDER BY json_extract(body, '$[2]') DESC, `key` LIMIT 1""")
    suspend fun dailySelection(date: String, kind: String): String?
    @Query("SELECT * FROM review_events") suspend fun events(): List<ReviewEvent>
    @Query("DELETE FROM review_events WHERE id = :id") suspend fun deleteEvent(id: Long)
    @Update suspend fun updateEvent(event: ReviewEvent)
    @Update suspend fun updateGrammar(point: GrammarPoint)
    @Query("DELETE FROM grammar_points WHERE id = :id") suspend fun deleteGrammar(id: Long)
    @Query("SELECT * FROM memory_states") suspend fun memories(): List<MemoryState>
    @Query("SELECT * FROM pending_words") suspend fun pendingWords(): List<PendingWord>
    @Update suspend fun updatePending(word: PendingWord)
    @Query("""SELECT p.id, p.syncId, e.date, p.kind, p.createdAt, p.suggestedItems,
        CASE WHEN json_valid(p.sceneJson) THEN json_extract(p.sceneJson, '$.ng') END AS newGrammar
        FROM pages p JOIN entries e ON p.entryId = e.id""") suspend fun selections(): List<PageSelection>
    @Query("UPDATE pages SET suggestedItems = :items, sceneJson = :scene WHERE id = :id")
    suspend fun updateSelection(id: Long, items: String, scene: String?)
    @Query("SELECT suggestedItems FROM pages WHERE id = :id")
    fun observeSelection(id: Long): Flow<String?>
}
