package com.jorge.koreandiary.workbook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.anki.SentenceEdit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Una página (o varias páginas consecutivas) de un libro: fotos, pistas de la IA y revisión de lo que escribiste. */
data class WorkbookSession(
    val id: Long,
    val createdAt: Long,
    /** Fotos de la página en orden (1 o varias si la indicación y los ejercicios continúan en otra página). */
    val pagePhotos: List<String> = emptyList(),
    /** Fotos de tus respuestas manuscritas en orden. */
    val reviewPhotos: List<String> = emptyList(),
    /** Respuestas crudas de la IA; se vuelven a leer con WorkbookParser al abrir la sesión. */
    val hintsRaw: String? = null,
    val reviewRaw: String? = null,
    val vocabAdded: Int = 0,
    /** FSRS se actualiza solo en la primera revisión, como en el diario. */
    val fsrsApplied: Boolean = false,
    val reviewedItems: Int = 0,
    val exerciseCount: Int = 0,
    /** Gramáticas de la lección con las que se pidieron las pistas (una o varias); vacía = las detectó la IA. */
    val focus: List<String> = emptyList(),
    /** Lo que ya se mandó a Anki desde esta página (claves de [com.jorge.koreandiary.anki.WorkbookCards]). */
    val ankiSent: Set<String> = emptySet(),
    /** «Practicar correcciones»: el mejor resultado (cuántas dijiste bien de cuántas). */
    val drillPassed: Int = 0,
    val drillTotal: Int = 0,
    /** Palabras que agregaste a mano a las tarjetas para Anki porque la página no las trajo (강하다). */
    val ankiManual: List<ManualWord> = emptyList(),
    /** Oraciones editadas a mano antes de mandarlas a Anki (clave original → texto y traducción). */
    val ankiSentenceEdits: Map<String, SentenceEdit> = emptyMap(),
) {
    /** Primera foto de cada paso (compatibilidad con llamadas/sesiones de una sola foto). */
    val pagePhoto: String? get() = pagePhotos.firstOrNull()
    val reviewPhoto: String? get() = reviewPhotos.firstOrNull()
}

/** Una palabra agregada a mano: su forma y el significado en inglés que dio la IA (vacío si no hubo). */
data class ManualWord(val form: String, val english: String = "")

/**
 * Sesiones en archivos dentro del almacenamiento privado (filesDir/workbook/<id>/session.json), no
 * en Room: así esta función no necesita migrar la base de datos de los diarios.
 *
 * Las fotos van aparte, en filesDir/workbook_photos/<id>/: pesan mucho más que todo lo demás y la
 * copia automática de Google solo guarda 25 MB por app. Con carpetas separadas las reglas de copia
 * (res/xml) suben las sesiones sin las fotos; las fotos sí viajan al pasar de un celular a otro y
 * en la copia que exportas a un archivo.
 */
class WorkbookStore(private val context: Context) {
    private val root = File(context.filesDir, "workbook")
    private val photoRoot = File(context.filesDir, "workbook_photos")
    private val createLock = Any()
    private val writeMutex = Mutex()

    private val _sessions = MutableStateFlow<List<WorkbookSession>>(emptyList())
    val sessions: StateFlow<List<WorkbookSession>> = _sessions.asStateFlow()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        _sessions.value = root.listFiles()?.mapNotNull { dir -> dir.name.toLongOrNull()?.let { read(it) } }
            ?.sortedByDescending { it.createdAt } ?: emptyList()
    }

    /**
     * La gramática de las lecciones de las últimas dos semanas: la que elegiste para las pistas o, si
     * la detectó la IA, la que marcó como de la lección. Tiene prioridad (sin forzarla) en
     * «Actualizar» y en los objetivos de la conversación.
     */
    suspend fun recentLessonGrammar(now: Long, days: Int = 14): List<String> {
        if (_sessions.value.isEmpty()) refresh()
        val since = now - days * 24L * 60 * 60 * 1000
        return _sessions.value.filter { it.createdAt >= since }.flatMap { s ->
            s.focus.takeIf { it.isNotEmpty() }
                ?: s.hintsRaw?.let { raw -> runCatching { WorkbookParser.parseHints(raw).grammar.filter { it.focus }.map { it.form } }.getOrNull() }
                ?: emptyList()
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    suspend fun create(): WorkbookSession = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            val session = synchronized(createLock) {
                var id = System.currentTimeMillis()
                while (dir(id).exists()) id++
                WorkbookSession(id = id, createdAt = id).also {
                    dir(it.id).mkdirs()
                    write(it)
                }
            }
            refresh()
            session
        }
    }

    suspend fun load(id: Long): WorkbookSession? = withContext(Dispatchers.IO) { read(id) }

    suspend fun save(session: WorkbookSession) = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            write(session)
            refresh()
        }
    }

    suspend fun delete(id: Long) = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            dir(id).deleteRecursively()
            photoDir(id).deleteRecursively()
            refresh()
        }
    }

    /** Archivo temporal donde la app de cámara guarda la foto (vía FileProvider). */
    fun captureFile(id: Long): File = File(photoDir(id).apply { mkdirs() }, "captura.jpg")

    /**
     * Foto de una sesión. Puede no existir: tras restaurar la copia de Google las sesiones vuelven
     * sin sus fotos. Las de versiones anteriores siguen junto a session.json hasta que se mudan.
     */
    fun file(id: Long, name: String): File {
        val current = File(photoDir(id), name)
        if (current.exists()) return current
        return File(dir(id), name).takeIf { it.exists() } ?: current
    }

    /**
     * Muda a su carpeta las fotos que versiones anteriores guardaron junto a session.json.
     * Se llama al abrir la app; cuando no hay nada que mudar solo lista las carpetas.
     */
    suspend fun movePhotosOutOfSessions() {
        withContext(Dispatchers.IO) {
            root.listFiles()?.forEach { session ->
                session.listFiles { f -> f.isFile && f.extension.equals("jpg", ignoreCase = true) }?.forEach { photo ->
                    val target = File(File(photoRoot, session.name).apply { mkdirs() }, photo.name)
                    // Si ya hay una foto nueva con ese nombre, la vieja sobra. Si no se pudo mover, queda para la próxima.
                    if (target.exists() || photo.renameTo(target)) photo.delete()
                }
            }
        }
    }

    /**
     * Copia la foto (cámara o galería) a la sesión: la endereza según EXIF, la reduce a 1600 px
     * como máximo y la guarda en JPEG. Una foto más chica gasta menos tokens y la IA la lee igual.
     */
    suspend fun importPhoto(id: Long, source: Uri, name: String): File = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) throw IOException("No se pudo leer la imagen.")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = resolver.openInputStream(source)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IOException("No se pudo leer la imagen.")
        val rotation = resolver.openInputStream(source)?.use { stream ->
            when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        val k = minOf(1f, MAX_SIDE.toFloat() / maxOf(decoded.width, decoded.height))
        val targetW = (decoded.width * k).toInt().coerceAtLeast(1)
        val targetH = (decoded.height * k).toInt().coerceAtLeast(1)
        val scaled = if (targetW != decoded.width || targetH != decoded.height) {
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
        } else decoded
        val finalBitmap = if (rotation != 0f) {
            val matrix = Matrix().apply { postRotate(rotation) }
            Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height, matrix, true)
        } else scaled
        val out = File(photoDir(id).apply { mkdirs() }, name)
        try {
            out.outputStream().use { finalBitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        } finally {
            if (finalBitmap !== scaled) finalBitmap.recycle()
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
        // Una foto con ese nombre de antes de separar las carpetas ya no hace falta.
        File(dir(id), name).delete()
        out
    }

    /** Borra una foto guardada de la sesión (tanto en la carpeta actual como en la heredada). */
    suspend fun removePhoto(id: Long, name: String) = withContext(Dispatchers.IO) {
        File(photoDir(id), name).delete()
        File(dir(id), name).delete()
    }

    private fun dir(id: Long) = File(root, id.toString())

    private fun photoDir(id: Long) = File(photoRoot, id.toString())

    private fun read(id: Long): WorkbookSession? {
        val f = File(dir(id), "session.json")
        if (!f.exists()) return null
        return try {
            val o = JSONObject(f.readText())
            val pagePhotos = readPhotoList(o, "pagePhotos", "pagePhoto")
            val reviewPhotos = readPhotoList(o, "reviewPhotos", "reviewPhoto")
            WorkbookSession(
                id = o.getLong("id"),
                createdAt = o.optLong("createdAt", id),
                pagePhotos = pagePhotos,
                reviewPhotos = reviewPhotos,
                hintsRaw = o.optString("hintsRaw").ifBlank { null },
                reviewRaw = o.optString("reviewRaw").ifBlank { null },
                vocabAdded = o.optInt("vocabAdded"),
                fsrsApplied = o.optBoolean("fsrsApplied"),
                reviewedItems = o.optInt("reviewedItems"),
                exerciseCount = o.optInt("exerciseCount"),
                focus = o.optJSONArray("focusList")?.let { a -> (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() } }
                    ?: o.optString("focus").trim().takeIf { it.isNotEmpty() }?.let { listOf(it) }.orEmpty(),
                ankiSent = o.optJSONArray("ankiSent")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.toSet() }.orEmpty(),
                drillPassed = o.optInt("drillPassed", 0),
                drillTotal = o.optInt("drillTotal", 0),
                ankiManual = o.optJSONArray("ankiManual")?.let { a ->
                    (0 until a.length()).mapNotNull { i ->
                        a.optJSONObject(i)?.let { m -> m.optString("f").trim().takeIf { it.isNotEmpty() }?.let { ManualWord(it, m.optString("en").trim()) } }
                    }
                }.orEmpty(),
                ankiSentenceEdits = readSentenceEdits(o),
            )
        } catch (e: org.json.JSONException) {
            null
        }
    }

    private fun write(s: WorkbookSession) {
        val o = JSONObject()
            .put("id", s.id)
            .put("createdAt", s.createdAt)
            // Las versiones anteriores leen una sola foto por paso; las actuales leen la lista en orden.
            .put("pagePhoto", s.pagePhotos.firstOrNull() ?: "")
            .put("pagePhotos", org.json.JSONArray(s.pagePhotos))
            .put("reviewPhoto", s.reviewPhotos.firstOrNull() ?: "")
            .put("reviewPhotos", org.json.JSONArray(s.reviewPhotos))
            .put("hintsRaw", s.hintsRaw ?: "")
            .put("reviewRaw", s.reviewRaw ?: "")
            .put("vocabAdded", s.vocabAdded)
            .put("fsrsApplied", s.fsrsApplied)
            .put("reviewedItems", s.reviewedItems)
            .put("exerciseCount", s.exerciseCount)
            // Las versiones anteriores leen una sola gramática.
            .put("focus", s.focus.firstOrNull() ?: "")
            .put("focusList", org.json.JSONArray(s.focus))
            .put("ankiSent", org.json.JSONArray(s.ankiSent.sorted()))
            .put("drillPassed", s.drillPassed)
            .put("drillTotal", s.drillTotal)
            .put("ankiManual", org.json.JSONArray(s.ankiManual.map { org.json.JSONObject().put("f", it.form).put("en", it.english) }))
            .put("ankiSentenceEdits", writeSentenceEdits(s.ankiSentenceEdits))
        val folder = dir(s.id).apply { mkdirs() }
        val target = File(folder, "session.json")
        val tmp = File(folder, "session.json.tmp")
        try {
            tmp.writeText(o.toString())
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) throw IOException("No se pudo guardar la sesión del workbook.")
            }
        } finally {
            tmp.delete()
        }
    }

    companion object {
        private const val MAX_SIDE = 1600
        /** Hasta 4 páginas consecutivas por paso (p. ej. indicación + ejercicios en la página siguiente). */
        const val MAX_PHOTOS_PER_STAGE = 4

        /** Nombre único para una foto nueva del paso sin colisionar con fotos ya guardadas. */
        internal fun nextPhotoName(prefix: String, existing: Collection<String>): String {
            var n = existing.size + 1
            var candidate = if (n == 1) "$prefix.jpg" else "${prefix}_$n.jpg"
            while (candidate in existing) {
                n++
                candidate = "${prefix}_$n.jpg"
            }
            return candidate
        }

        /** Lee las ediciones manuales de oraciones para Anki desde el JSON de la sesión. */
        internal fun readSentenceEdits(o: JSONObject): Map<String, SentenceEdit> {
            val arr = o.optJSONArray("ankiSentenceEdits") ?: return emptyMap()
            val out = LinkedHashMap<String, SentenceEdit>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val key = if (item.isNull("k")) "" else item.optString("k").trim()
                val sentence = if (item.isNull("s")) "" else item.optString("s").trim()
                val translation = if (item.isNull("tr")) "" else item.optString("tr").trim()
                if (key.isNotEmpty() && sentence.isNotEmpty()) out[key] = SentenceEdit(sentence, translation)
            }
            return out
        }

        /** Serializa las ediciones manuales de oraciones para guardarlas en `session.json`. */
        internal fun writeSentenceEdits(edits: Map<String, SentenceEdit>): org.json.JSONArray =
            org.json.JSONArray().apply {
                edits.entries.sortedBy { it.key }.forEach { (key, edit) ->
                    put(JSONObject().put("k", key).put("s", edit.sentence).put("tr", edit.translation))
                }
            }

        /** Lee la lista de fotos o cae al campo escalar de sesiones guardadas antes de multi-foto. */
        internal fun readPhotoList(o: JSONObject, arrayKey: String, legacyKey: String): List<String> {
            val fromArray = o.optJSONArray(arrayKey)?.let { a ->
                (0 until a.length()).mapNotNull { i ->
                    if (a.isNull(i)) null else a.optString(i).trim().takeIf { it.isNotEmpty() }
                }
            }
            if (fromArray != null) return fromArray
            val legacy = if (o.isNull(legacyKey)) "" else o.optString(legacyKey).trim()
            return if (legacy.isEmpty()) emptyList() else listOf(legacy)
        }
    }
}
