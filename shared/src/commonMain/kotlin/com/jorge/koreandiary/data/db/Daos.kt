package com.jorge.koreandiary.data.db

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Update
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

// Room 3: toda función de DAO es suspend o devuelve Flow.

/**
 * La página tiene algo escrito: al menos un trazo (tiene fila en `page_ink`; una página sin trazos
 * no la tiene, ver [PageInk]) o texto confirmado. No lee la tinta.
 */
private const val HAS_CONTENT =
    "(EXISTS (SELECT 1 FROM page_ink WHERE page_ink.pageId = pages.id) OR TRIM(COALESCE(pages.confirmedText, '')) != '')"

/**
 * Qué páginas cuentan para la racha, el calendario y el recordatorio: las del diario con algo escrito
 * (una página abierta por error no cuenta); una escena, solo si está revisada y no le queda ninguna
 * corrección pendiente de reescribir.
 */
private const val COUNTS_FOR_STREAK =
    "((pages.kind = '${PageKind.DIARY}' AND $HAS_CONTENT) OR (pages.status = '${PageStatus.REVIEWED}' AND NOT EXISTS " +
        "(SELECT 1 FROM corrections WHERE corrections.pageId = pages.id AND corrections.status = '${CorrectionStatus.PENDING}')))"

@Dao
interface StudyDao {
    @Insert
    suspend fun insertWord(word: Word): Long

    @Insert
    suspend fun insertGrammar(point: GrammarPoint): Long

    @Query("SELECT * FROM words WHERE baseForm = :baseForm LIMIT 1")
    suspend fun findWord(baseForm: String): Word?

    @Update
    suspend fun updateWord(word: Word)

    @Query("DELETE FROM words WHERE id = :id")
    suspend fun deleteWord(id: Long)

    @Query("SELECT * FROM grammar_points WHERE pattern = :pattern LIMIT 1")
    suspend fun findGrammar(pattern: String): GrammarPoint?

    @Query("SELECT * FROM words WHERE id IN (:ids)")
    suspend fun wordsByIds(ids: List<Long>): List<Word>

    @Query("SELECT * FROM grammar_points WHERE id IN (:ids)")
    suspend fun grammarByIds(ids: List<Long>): List<GrammarPoint>

    @Query("SELECT * FROM words ORDER BY baseForm")
    fun observeWords(): Flow<List<Word>>

    @Query("SELECT * FROM grammar_points ORDER BY level, unit, id")
    fun observeGrammar(): Flow<List<GrammarPoint>>

    /** ¿Hay algo en las listas de estudio? Para el inicio, que solo necesita saber eso y no las listas. */
    @Query("SELECT EXISTS (SELECT 1 FROM words) OR EXISTS (SELECT 1 FROM grammar_points)")
    fun observeHasItems(): Flow<Boolean>

    @Query("SELECT id FROM words ORDER BY baseForm")
    suspend fun allWordIds(): List<Long>

    @Query("SELECT baseForm FROM words")
    suspend fun allWordForms(): List<String>

    @Query("SELECT * FROM words")
    suspend fun allWords(): List<Word>

    @Query("SELECT * FROM grammar_points")
    suspend fun allGrammar(): List<GrammarPoint>

    /**
     * Gramática a sugerir: la de los niveles elegidos (p. ej. base y 3A) más toda la que
     * detectaste en tus diarios o conversaciones, y la que elegiste agregar desde el workbook,
     * desde «Para agregar» (estándar) o a mano.
     */
    @Query("SELECT id FROM grammar_points WHERE level IN (:levels) OR source IN ('diario', 'laguna', 'workbook', 'estandar', 'manual', 'conversacion') ORDER BY pattern")
    suspend fun grammarIdsForLevels(levels: List<String>): List<Long>

    @Insert
    suspend fun insertPendingWord(word: PendingWord): Long

    @Query("SELECT * FROM pending_words WHERE baseForm = :baseForm LIMIT 1")
    suspend fun findPendingWord(baseForm: String): PendingWord?

    @Query("SELECT * FROM pending_words ORDER BY createdAt DESC")
    fun observePendingWords(): Flow<List<PendingWord>>

    @Query("DELETE FROM pending_words WHERE id = :id")
    suspend fun deletePendingWord(id: Long)

    @Query("DELETE FROM pending_words WHERE pageId = :pageId")
    suspend fun deletePendingWordsForPage(pageId: Long)
}

@Dao
interface MemoryDao {
    @Upsert
    suspend fun upsert(state: MemoryState)

    @Query("SELECT * FROM memory_states WHERE itemType = :itemType AND itemId = :itemId LIMIT 1")
    suspend fun get(itemType: String, itemId: Long): MemoryState?

    @Query("SELECT * FROM memory_states WHERE itemType = :itemType")
    suspend fun allOfType(itemType: String): List<MemoryState>

    @Query("DELETE FROM memory_states WHERE itemType = :itemType AND itemId = :itemId")
    suspend fun deleteState(itemType: String, itemId: Long)

    @Query("DELETE FROM review_events WHERE itemType = :itemType AND itemId = :itemId")
    suspend fun deleteEvents(itemType: String, itemId: Long)

    @Query("SELECT * FROM memory_states")
    fun observeAll(): Flow<List<MemoryState>>

    @Insert
    suspend fun insertEvent(event: ReviewEvent): Long

    /** Repasos que ya dejó una página: si hay alguno, su uso ya se contó en FSRS. */
    @Query("SELECT COUNT(*) FROM review_events WHERE pageId = :pageId")
    suspend fun eventCountForPage(pageId: Long): Int

    /** Lo que una página ya calificó en FSRS: al revisarla otra vez no se cuenta de nuevo. */
    @Query("SELECT DISTINCT itemType, itemId FROM review_events WHERE pageId = :pageId AND rating IS NOT NULL")
    suspend fun ratedOnPage(pageId: Long): List<RatedItem>

    /** Lo que fallaste al escribir/hablar (conocidos con `incorrecto` o nuevos con `descubierta` + rating = 1) desde [since]. */
    @Query(
        "SELECT itemType, itemId FROM review_events " +
            "WHERE (kind = '${EventKind.INCORRECT}' OR (kind = '${EventKind.DISCOVERED}' AND rating = 1)) AND at >= :since " +
            "GROUP BY itemType, itemId ORDER BY MAX(at) DESC LIMIT :limit"
    )
    suspend fun failedSince(since: Long, limit: Int): List<RatedItem>

    /** Eventos calificados de una página, en orden de registro, para mostrar qué se repasó en la hoja. */
    @Query("SELECT * FROM review_events WHERE pageId = :pageId AND rating IS NOT NULL ORDER BY id")
    fun observeEventsForPage(pageId: Long): Flow<List<ReviewEvent>>

    /** Todos los eventos de una página (incluidos los sugeridos sin usar), para reemplazar un repaso. */
    @Query("SELECT * FROM review_events WHERE pageId = :pageId")
    suspend fun eventsForPage(pageId: Long): List<ReviewEvent>

    /** Borra todos los eventos de una página antes de reemplazarlos y recalcular FSRS. */
    @Query("DELETE FROM review_events WHERE pageId = :pageId")
    suspend fun deleteEventsForPage(pageId: Long)

    /** Eventos calificados de un origen externo a `pages` (p. ej. `wb:<id>` del workbook). */
    @Query("SELECT * FROM review_events WHERE originPage = :origin AND rating IS NOT NULL ORDER BY id")
    fun observeEventsForOrigin(origin: String): Flow<List<ReviewEvent>>

    /** Todos los eventos registrados para un origen (`wb:<id>`), para reemplazar o auditar el repaso. */
    @Query("SELECT * FROM review_events WHERE originPage = :origin")
    suspend fun eventsForOrigin(origin: String): List<ReviewEvent>

    /** Lo que un origen (`wb:<id>`) ya calificó en FSRS: al agregar otra página no se cuenta dos veces. */
    @Query("SELECT DISTINCT itemType, itemId FROM review_events WHERE originPage = :origin AND rating IS NOT NULL")
    suspend fun ratedOnOrigin(origin: String): List<RatedItem>

    /** Borra todos los eventos de un origen (`wb:<id>`) antes de reemplazarlos y recalcular FSRS. */
    @Query("DELETE FROM review_events WHERE originPage = :origin")
    suspend fun deleteEventsForOrigin(origin: String)

    @Query("SELECT COUNT(*) FROM review_events WHERE itemType = :itemType AND itemId = :itemId")
    suspend fun eventCountForItem(itemType: String, itemId: Long): Int

    /** Historial calificado de un ítem en orden cronológico (mismo orden que StudyProjection). */
    @Query("SELECT * FROM review_events WHERE itemType = :itemType AND itemId = :itemId AND rating IS NOT NULL ORDER BY at, syncId")
    suspend fun ratedEventsForItem(itemType: String, itemId: Long): List<ReviewEvent>

    /** Últimos eventos calificados en toda la app, para «Practicado recientemente» en Estudio. */
    @Query("SELECT * FROM review_events WHERE rating IS NOT NULL ORDER BY at DESC, id DESC LIMIT :limit")
    fun observeRecentRated(limit: Int = 60): Flow<List<ReviewEvent>>

    /** Las páginas donde usaste un ítem, la más reciente primero (para mostrar tus oraciones con él). */
    @Query(
        "SELECT pageId FROM review_events WHERE itemType = :itemType AND itemId = :itemId AND pageId IS NOT NULL " +
            "AND rating IS NOT NULL GROUP BY pageId ORDER BY MAX(at) DESC LIMIT :limit"
    )
    suspend fun pagesUsing(itemType: String, itemId: Long, limit: Int): List<Long>
}

/** Un ítem que una página ya calificó (ver [MemoryDao.ratedOnPage]). */
data class RatedItem(val itemType: String, val itemId: Long)

@Dao
interface DiaryDao {

    @Query("SELECT EXISTS(SELECT 1 FROM pages JOIN entries ON pages.entryId = entries.id WHERE entries.date = :date AND pages.kind = :kind)")
    suspend fun hasPageForDateAndKind(date: String, kind: String): Boolean
    @Insert
    suspend fun insertEntry(entry: DiaryEntry): Long

    @Query("SELECT * FROM entries WHERE date = :date LIMIT 1")
    suspend fun entryForDate(date: String): DiaryEntry?

    @Insert
    suspend fun insertPage(page: DiaryPage): Long

    @Update
    suspend fun updatePage(page: DiaryPage)

    /** La tinta de una página; null si no tiene trazos (ver [PageInk]). */
    @Query("SELECT inkJson FROM page_ink WHERE pageId = :pageId")
    suspend fun ink(pageId: Long): String?

    @Upsert
    suspend fun upsertInk(ink: PageInk)

    @Query("DELETE FROM page_ink WHERE pageId = :pageId")
    suspend fun deleteInk(pageId: Long)

    @Query("SELECT EXISTS (SELECT 1 FROM page_ink WHERE pageId = :pageId)")
    suspend fun hasInk(pageId: Long): Boolean

    /**
     * Lo que acompaña a un guardado de solo tinta. No toca el estado: el guardado al salir de la
     * página no debe pisar uno que cambió mientras tanto.
     */
    @Query("UPDATE pages SET canvasWidth = :canvasWidth, updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchPage(id: Long, canvasWidth: Int, updatedAt: Long)

    /** Guardado de tinta junto con `reviewedLineCount` (p. ej. al salir tras «+ Línea» o Deshacer). */
    @Query("UPDATE pages SET canvasWidth = :canvasWidth, reviewedLineCount = :reviewedLineCount, updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchPageWithReviewed(id: Long, canvasWidth: Int, reviewedLineCount: Int, updatedAt: Long)

    /** Actualiza solo `reviewedLineCount` al salir si cambió sin reescribir la tinta. */
    @Query("UPDATE pages SET reviewedLineCount = :reviewedLineCount, updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchReviewedLineCount(id: Long, reviewedLineCount: Int, updatedAt: Long)

    @Query("UPDATE pages SET status = :status WHERE id = :id")
    suspend fun setPageStatus(id: Long, status: String)

    @Query("SELECT * FROM pages WHERE id = :id LIMIT 1")
    suspend fun page(id: Long): DiaryPage?

    @Query(
        """
        SELECT pages.id AS pageId, entries.date AS date, pages.status AS status,
               pages.confirmedText AS preview, pages.updatedAt AS updatedAt, pages.kind AS kind
        FROM pages JOIN entries ON pages.entryId = entries.id
        ORDER BY entries.date DESC, pages.createdAt DESC
        """
    )
    fun observePageSummaries(): Flow<List<PageSummary>>

    /** Páginas de ese día que cuentan para la racha (ver [COUNTS_FOR_STREAK]). */
    @Query("SELECT COUNT(pages.id) FROM pages JOIN entries ON pages.entryId = entries.id WHERE entries.date = :date AND $COUNTS_FOR_STREAK")
    suspend fun pageCountForDate(date: String): Int

    /** Total de páginas. También sirve para comprobar que la base abre (tras importar una copia). */
    @Query("SELECT COUNT(*) FROM pages")
    suspend fun pageCount(): Int

    /**
     * Páginas que cuentan por día (solo días con al menos una): racha, calendario y recordatorio.
     * Mira también `corrections`, así que se actualiza al verificar la última corrección de una escena.
     */
    @Query("SELECT entries.date AS date, COUNT(pages.id) AS total FROM pages JOIN entries ON pages.entryId = entries.id WHERE $COUNTS_FOR_STREAK GROUP BY entries.date")
    fun observePagesPerDay(): Flow<List<DayCount>>

    @Query("SELECT entries.date AS date, COUNT(pages.id) AS total FROM pages JOIN entries ON pages.entryId = entries.id WHERE $COUNTS_FOR_STREAK GROUP BY entries.date")
    suspend fun pagesPerDay(): List<DayCount>

    @Query("DELETE FROM pages WHERE id = :id")
    suspend fun deletePage(id: Long)

    @Query("SELECT * FROM pages WHERE status = :status")
    suspend fun pagesWithStatus(status: String): List<DiaryPage>

    @Insert
    suspend fun insertCorrection(correction: Correction): Long

    @Update
    suspend fun updateCorrection(correction: Correction)

    @Query("SELECT * FROM corrections WHERE pageId = :pageId ORDER BY sentence, id")
    fun observeCorrections(pageId: Long): Flow<List<Correction>>

    @Query("SELECT * FROM corrections WHERE pageId = :pageId ORDER BY sentence, id")
    suspend fun corrections(pageId: Long): List<Correction>

    /** Errores de otras páginas desde [since] (para avisar si uno se repite). Sin mejoras, notas ni «más natural». */
    @Query(
        "SELECT corrections.* FROM corrections JOIN pages ON pages.id = corrections.pageId " +
            "WHERE pages.createdAt >= :since AND corrections.pageId != :exceptPage " +
            "AND corrections.status IN ('${CorrectionStatus.PENDING}', '${CorrectionStatus.REWRITTEN}') " +
            "ORDER BY pages.createdAt DESC, corrections.id DESC LIMIT :limit"
    )
    suspend fun recentErrors(since: Long, exceptPage: Long, limit: Int): List<Correction>

    @Query("SELECT * FROM sentences WHERE pageId IN (:pageIds) ORDER BY pageId DESC, number")
    suspend fun sentencesOf(pageIds: List<Long>): List<Sentence>

    /** Correcciones atadas a un ítem de tu lista (la IA puso su id), las más recientes primero. */
    @Query("SELECT * FROM corrections WHERE itemType = :itemType AND itemId = :itemId AND status IN ('${CorrectionStatus.PENDING}', '${CorrectionStatus.REWRITTEN}') ORDER BY id DESC LIMIT :limit")
    suspend fun correctionsForItem(itemType: String, itemId: Long, limit: Int): List<Correction>

    /** Los números de las oraciones de una página (para el resumen bien / corregir / más natural). */
    @Query("SELECT number FROM sentences WHERE pageId = :pageId")
    fun observeSentenceNumbers(pageId: Long): Flow<List<Int>>

    /** Al quitar un ítem de la lista, sus correcciones quedan sin enlace. */
    @Query("UPDATE corrections SET itemType = NULL, itemId = NULL WHERE itemType = :itemType AND itemId = :itemId")
    suspend fun unlinkCorrections(itemType: String, itemId: Long)

    @Query("DELETE FROM corrections WHERE id = :id")
    suspend fun deleteCorrection(id: Long)

    @Query("DELETE FROM corrections WHERE pageId = :pageId")
    suspend fun deleteCorrections(pageId: Long)

    @Insert
    suspend fun insertSentence(sentence: Sentence): Long

    @Query("DELETE FROM sentences WHERE pageId = :pageId")
    suspend fun deleteSentences(pageId: Long)

    /** Cuántas oraciones hay de cada tiempo verbal, para ver qué se practica poco. */
    @Query("SELECT tense, COUNT(*) AS total FROM sentences GROUP BY tense")
    fun observeTenseCounts(): Flow<List<TenseCount>>
}

data class PageSummary(
    val pageId: Long,
    val date: String,
    val status: String,
    val preview: String?,
    val updatedAt: Long,
    /** [PageKind]. */
    val kind: String,
)

data class TenseCount(val tense: String, val total: Int)

data class DayCount(val date: String, val total: Int)
