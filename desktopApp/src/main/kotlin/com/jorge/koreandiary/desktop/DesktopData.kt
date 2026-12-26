package com.jorge.koreandiary.desktop

import androidx.room3.Room
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.backup.BackupException
import com.jorge.koreandiary.backup.BackupFormat
import com.jorge.koreandiary.backup.BackupManifest
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.settings.SettingsStore
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

/** Dónde guarda sus datos la versión de escritorio. */
object DesktopPaths {
    /**
     * %APPDATA%\KoreanDiary en Windows; ~/.local/share/KoreanDiary en otros sistemas.
     * Los tests la cambian con la propiedad `koreandiary.dataDir`.
     */
    val dataDir: File by lazy {
        val forced = System.getProperty("koreandiary.dataDir")?.takeIf { it.isNotBlank() }
        if (forced != null) return@lazy File(forced).apply { mkdirs() }
        val base = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }?.let(::File)
            ?: File(System.getProperty("user.home"), ".local/share")
        File(base, "KoreanDiary").apply { mkdirs() }
    }
    val database: File get() = File(dataDir, AppDatabase.FILE_NAME)
    /** Equivale a filesDir del celular: fotos del cuaderno, conversaciones, mascota… */
    val files: File get() = File(dataDir, "files")
    private val backups: File get() = File(dataDir, "backups")
    /** Lo que había antes de la última importación, por si hay que volver atrás. */
    val beforeImport: File get() = File(backups, "antes-de-importar")
    val staging: File get() = File(dataDir, "restore")
}

/** La misma base que en Android (definida en :shared); solo cambia dónde vive el archivo. */
fun openDatabase(file: File = DesktopPaths.database): AppDatabase {
    val driver = TrackedDriver(BundledSQLiteDriver())
    return Room.databaseBuilder<AppDatabase>(file.absolutePath)
        .setDriver(driver)
        .setMultipleConnectionPool(READERS, 1)
        .build()
        .also { driver.serves(it) }
}

/** Archivos que SQLite deja junto a la base (modo WAL). */
private val SIDE_FILES = listOf("-wal", "-shm", "-journal")

data class ImportResult(val manifest: BackupManifest, val pages: Int)

/**
 * Importa la copia `.zip` que exporta el celular (Ajustes › Copia y actualizaciones → Exportar copia).
 * Se usa el mismo formato y las mismas validaciones que en Android ([BackupFormat]). Los ajustes
 * de estudio y el tamaño del renglón también viajan. Las credenciales se guardan en cada dispositivo.
 */
object BackupImporter {
    private const val MAX_JSON_BYTES = 2 * 1024 * 1024

    private data class DbFacts(val version: Int, val identityHash: String, val pages: Int)

    /**
     * Valida y extrae la copia en una carpeta de preparación, sin tocar nada de lo actual.
     * Llamar fuera del hilo de la interfaz.
     */
    fun prepare(zip: File): ImportResult {
        val staging = DesktopPaths.staging
        staging.deleteRecursively()
        staging.mkdirs()
        val liveHash = liveIdentityHash()
        val manifest = ZipFile(zip).use { z ->
            val manifestText = z.getEntry(BackupFormat.MANIFEST)?.let { e ->
                z.getInputStream(e).use { readLimited(it, MAX_JSON_BYTES, "manifest.json").decodeToString() }
            }.orEmpty()
            // Sin manifiesto, parseManifest avisa que no es una copia de la app.
            val manifest = BackupFormat.parseManifest(manifestText)
            BackupFormat.importProblem(manifest, AppDatabase.VERSION, liveHash = liveHash)?.let { throw BackupException(it) }

            var total = 0L
            val root = staging.canonicalFile
            for (entry in z.entries()) {
                if (entry.isDirectory) continue
                val target = BackupFormat.entryTarget(entry.name) ?: continue
                val file = File(staging, target)
                // entryTarget ya descarta rutas raras; esto es una segunda red.
                if (!file.canonicalPath.startsWith(root.path + File.separator)) continue
                file.parentFile.mkdirs()
                z.getInputStream(entry).use { input ->
                    file.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > BackupFormat.MAX_BYTES) throw BackupException("La copia es demasiado grande.")
                            out.write(buffer, 0, read)
                        }
                    }
                }
            }
            manifest
        }
        val db = File(staging, BackupFormat.DATABASE)
        if (!db.isFile) throw BackupException("La copia no trae una base de datos válida.")
        readStudySettings(staging) // Validar antes de reemplazar la base.
        val facts = inspect(db)
        val verified = manifest.copy(dbVersion = facts.version, identityHash = facts.identityHash, pages = facts.pages)
        BackupFormat.importProblem(verified, AppDatabase.VERSION, liveHash = liveHash)?.let { throw BackupException(it) }
        return ImportResult(verified, facts.pages)
    }

    /**
     * Pone la copia preparada en su lugar. La base actual tiene que estar cerrada.
     * Lo que había queda en [DesktopPaths.beforeImport]; si algo falla a medias, se revierte desde ahí.
     */
    fun apply() {
        val staging = DesktopPaths.staging
        val stagedDb = File(staging, BackupFormat.DATABASE)
        check(stagedDb.isFile) { "No hay una copia preparada" }

        val before = DesktopPaths.beforeImport
        before.deleteRecursively()
        before.mkdirs()
        val live = DesktopPaths.database
        val settingsFile = File(DesktopPaths.dataDir, "preferencias-pc.json")
        for (suffix in listOf("") + SIDE_FILES) {
            val f = File(live.path + suffix)
            if (f.exists()) f.copyTo(File(before, f.name), overwrite = true)
        }
        if (DesktopPaths.files.exists()) DesktopPaths.files.copyRecursively(File(before, "files"), overwrite = true)
        if (settingsFile.isFile) settingsFile.copyTo(File(before, settingsFile.name), overwrite = true)

        try {
            // Verificar borrado real de laterales SQLite: si -wal queda bloqueado en Windows, SQLite aplicaría frames viejos.
            for (suffix in SIDE_FILES) {
                val side = File(live.path + suffix)
                if (side.exists() && !side.delete()) throw java.io.IOException("No se pudo quitar ${side.name} antes de importar.")
            }
            stagedDb.copyTo(live, overwrite = true)

            // Carpetas administradas: la copia manda (como en el celular). Las que no trae, se vacían.
            for (dir in BackupFormat.MANAGED_DIRS) {
                val to = File(DesktopPaths.files, dir)
                if (to.exists() && !to.deleteRecursively()) throw java.io.IOException("No se pudo reemplazar la carpeta $dir.")
                val from = File(staging, BackupFormat.FILES + dir)
                if (from.isDirectory) from.copyRecursively(to, overwrite = true)
            }
            val prefs = readStudySettings(staging)
            if (prefs.isNotEmpty()) SettingsStore().update { current ->
                current.copy(
                    level = prefs["level"] as? String ?: current.level,
                    grammarLevels = prefs["grammarLevels"] as? String ?: current.grammarLevels,
                    profile = prefs["profile"] as? String ?: current.profile,
                    lineRatio = (prefs["lineRatio"] as? Number)?.toFloat()?.takeIf { it > 0 && it <= 1 } ?: current.lineRatio,
                    // La prueba de vocabulario de Estudio › «Tu nivel» viaja con la copia.
                    vocabTest = (prefs["vocabTest"] as? String)?.takeIf { it.isNotBlank() } ?: current.vocabTest,
                )
            }
            staging.deleteRecursively()
        } catch (e: Exception) {
            runCatching { restoreBeforeImport(before, live, settingsFile) }
            throw e
        }
    }

    /** Revierte base, carpetas administradas y ajustes desde [before] si [apply] falló a mitad de camino. */
    private fun restoreBeforeImport(before: File, live: File, settingsFile: File) {
        for (suffix in SIDE_FILES) File(live.path + suffix).delete()
        val savedDb = File(before, live.name)
        if (savedDb.isFile) {
            savedDb.copyTo(live, overwrite = true)
            for (suffix in SIDE_FILES) {
                val savedSide = File(before, live.name + suffix)
                if (savedSide.isFile) savedSide.copyTo(File(live.path + suffix), overwrite = true)
            }
        }
        val savedFiles = File(before, "files")
        if (savedFiles.isDirectory) {
            for (dir in BackupFormat.MANAGED_DIRS) {
                val to = File(DesktopPaths.files, dir)
                to.deleteRecursively()
                val prev = File(savedFiles, dir)
                if (prev.isDirectory) prev.copyRecursively(to, overwrite = true)
            }
        }
        val savedSettings = File(before, settingsFile.name)
        if (savedSettings.isFile) savedSettings.copyTo(settingsFile, overwrite = true)
    }

    private fun readStudySettings(staging: File): Map<String, Any> {
        val file = File(staging, BackupFormat.SETTINGS)
        if (!file.isFile) return emptyMap()
        if (file.length() > MAX_JSON_BYTES) throw BackupException("settings.json supera el tamaño permitido.")
        return try {
            BackupFormat.decodeSettings(JSONObject(file.readText()))
        } catch (e: Exception) {
            throw BackupException("Los ajustes de la copia no se pueden leer.")
        }
    }

    private fun readLimited(input: java.io.InputStream, maxBytes: Int, name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > maxBytes) throw BackupException("$name supera el tamaño permitido.")
            out.write(buf, 0, n)
        }
    }

    fun discard() {
        DesktopPaths.staging.deleteRecursively()
    }

    /** Hash de esquema Room de la base viva actual, o "" si todavía no existe base creada. */
    private fun liveIdentityHash(): String {
        val live = DesktopPaths.database
        if (!live.isFile) return ""
        return runCatching {
            val connection = BundledSQLiteDriver().open(live.path)
            try {
                connection.text("SELECT identity_hash FROM room_master_table WHERE id = 42").orEmpty()
            } finally {
                connection.close()
            }
        }.getOrDefault("")
    }

    /** Revisa que la base no esté dañada y devuelve versión, hash de Room y cantidad de páginas. */
    private fun inspect(file: File): DbFacts {
        val connection = BundledSQLiteDriver().open(file.path)
        try {
            if (connection.text("PRAGMA quick_check") != "ok") {
                throw BackupException("La base de datos de la copia está dañada.")
            }
            val version = connection.long("PRAGMA user_version").toInt()
            if (version > AppDatabase.VERSION) {
                throw BackupException("Esta copia la hizo una versión más nueva de la app. Actualiza la versión de escritorio.")
            }
            val hash = connection.text("SELECT identity_hash FROM room_master_table WHERE id = 42").orEmpty()
            val pages = connection.long("SELECT COUNT(*) FROM pages").toInt()
            return DbFacts(version, hash, pages)
        } finally {
            connection.close()
            for (suffix in SIDE_FILES) File(file.path + suffix).delete()
        }
    }

    private fun SQLiteConnection.text(sql: String): String? =
        prepare(sql).use { if (it.step()) it.getText(0) else null }

    private fun SQLiteConnection.long(sql: String): Long =
        prepare(sql).use { if (it.step()) it.getLong(0) else 0L }
}
