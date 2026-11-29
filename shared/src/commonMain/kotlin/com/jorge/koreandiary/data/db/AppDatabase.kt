package com.jorge.koreandiary.data.db

import androidx.room3.AutoMigration
import androidx.room3.ConstructedBy
import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import androidx.room3.migration.AutoMigrationSpec
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * La base es la misma en Android y en escritorio. Cada plataforma solo decide dónde vive el
 * archivo y la abre con `Room.databaseBuilder` (Android: `create(context)` en la app; escritorio:
 * `DesktopDatabase`). Siempre con `BundledSQLiteDriver`: el mismo SQLite en todas partes.
 */
@Database(
    entities = [
        GrammarPoint::class,
        Word::class,
        MemoryState::class,
        ReviewEvent::class,
        DiaryEntry::class,
        DiaryPage::class,
        PageInk::class,
        Correction::class,
        Sentence::class,
        PendingWord::class,
        StudyChange::class,
        DriveCheckpoint::class,
    ],
    // Al cambiar una entidad (tabla, columna, índice): subir VERSION y agregar
    // AutoMigration(from = N, to = N + 1) en autoMigrations. Sin eso, la app instalada no abre su base.
    // Borrar o renombrar una columna o tabla necesita además un AutoMigrationSpec.
    version = AppDatabase.VERSION,
    autoMigrations = [
        // 2: pages.kind (diario o escena).
        AutoMigration(from = 1, to = 2),
        // 3: pages.sceneJson (lo propio de cada escena).
        AutoMigration(from = 2, to = 3),
        // 4: page_ink (la tinta sale de pages a su propia tabla).
        AutoMigration(from = 3, to = 4, spec = InkToItsOwnTable::class),
        AutoMigration(from = 4, to = 5, spec = StudyIdentities::class),
    ],
    // El esquema de cada versión queda en shared/schemas (ver room3 { } en shared/build.gradle.kts) y va al repo.
    exportSchema = true,
)
// Room genera el constructor de cada plataforma: en escritorio no hay reflexión que lo encuentre sola.
@ConstructedBy(AppDatabaseConstructor::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun studyDao(): StudyDao
    abstract fun memoryDao(): MemoryDao
    abstract fun diaryDao(): DiaryDao
    abstract fun syncDao(): StudySyncDao

    companion object {
        /** Versión del esquema (`PRAGMA user_version`). Una copia más nueva no se puede importar. */
        const val VERSION = 5

        /** Archivo de la base. La copia de seguridad (`backup/`) lo copia y lo reemplaza con este nombre. */
        const val FILE_NAME = "korean_diary.db"
    }
}

/** Dos copias de la misma base anterior a Drive obtienen las mismas identidades. */
class StudyIdentities : AutoMigrationSpec {
    override suspend fun onPostMigrate(connection: SQLiteConnection) {
        connection.execSQL("UPDATE pages SET syncId = 'p-' || createdAt || '-' || id || '-' || kind")
        connection.execSQL("""UPDATE review_events SET syncId = 'r-' || at || '-' || id || '-' || itemType || '-' || itemId ||
            '-' || kind || '-' || ifnull(rating, 0) || '-' || ifnull(pageId, 0)""")
    }
}

/**
 * Versión 3 → 4: Room crea `page_ink` y esto pasa ahí la tinta de cada página que tiene trazos (en el
 * JSON de la tinta, un trazo es un arreglo dentro del arreglo: `[[`; vacía es `[]` o `{"v":2,"s":[]}`).
 * Después deja `pages.inkJson` en `[]`: es lo que achica las filas de `pages`.
 *
 * Corre dentro de la transacción de la migración: si algo falla no queda nada a medias y la base
 * sigue en la versión 3 con su tinta donde estaba. Test en `PageKindDatabaseTest`.
 */
class InkToItsOwnTable : AutoMigrationSpec {
    override suspend fun onPostMigrate(connection: SQLiteConnection) {
        connection.execSQL(
            "INSERT OR REPLACE INTO page_ink (pageId, inkJson) SELECT id, inkJson FROM pages WHERE inkJson LIKE '%[[%'"
        )
        connection.execSQL("UPDATE pages SET inkJson = '[]'")
    }
}

// El compilador de Room genera los `actual` de cada plataforma.
@Suppress("KotlinNoActualForExpect")
expect object AppDatabaseConstructor : RoomDatabaseConstructor<AppDatabase> {
    override fun initialize(): AppDatabase
}
