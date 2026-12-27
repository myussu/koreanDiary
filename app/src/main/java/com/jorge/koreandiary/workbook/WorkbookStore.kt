package com.jorge.koreandiary.workbook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.jorge.koreandiary.ai.ReviewStatus
import com.jorge.koreandiary.ai.WorkbookHints
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.anki.CardMeaning
import com.jorge.koreandiary.anki.SavedPage
import com.jorge.koreandiary.anki.SentenceEdit
import com.jorge.koreandiary.anki.WordEdit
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
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Una página (o varias páginas consecutivas) de un libro: fotos, pistas de la IA y revisión de lo que escribiste. */
data class WorkbookSession(
    val id: Long,
    val createdAt: Long,
    /** Etiqueta corta opcional para ubicar la página en la lista (p. ej. «4A pág. 84»). */
    val title: String = "",
    /** Fotos de la página en orden (1 o varias si la indicación y los ejercicios continúan en otra página). */
    val pagePhotos: List<String> = emptyList(),
    /** Fotos de tus respuestas manuscritas en orden. */
    val reviewPhotos: List<String> = emptyList(),
    /** Respuestas crudas de la IA; se vuelven a leer con WorkbookParser al abrir la sesión. */
    val hintsRaw: String? = null,
    val reviewRaw: String? = null,
    /** True si se revisó directo desde fotos ya resueltas (1 sola llamada, sin Paso 1 de pistas). */
    val directReview: Boolean = false,
    /** True si la hiciste en un chat (D-33): [reviewRaw] es el resumen que trajiste, y las fotos son opcionales. Va con [directReview]. */
    val fromChat: Boolean = false,
    val vocabAdded: Int = 0,
    /** FSRS se aplicó al menos una vez en esta sesión (con `originPage = wb:<id>` desde esta versión). */
    val fsrsApplied: Boolean = false,
    val reviewedItems: Int = 0,
    val exerciseCount: Int = 0,
    /** Resumen ligero para la lista de sesiones (unidad, gramática ★ detectada y puntaje). */
    val unit: Int? = null,
    val detectedFocus: List<String> = emptyList(),
    val reviewOk: Int = 0,
    val reviewTotal: Int = 0,
    /**
     * Paso pendiente de pegar tras «Compartir con un chat» (`HINTS` / `REVIEW` / `DIRECT`) o el resumen de una página que
     * estás haciendo en un chat (`CHAT`), persistido ante reinicios.
     */
    val awaitingPaste: String? = null,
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
    /** Tarjetas de palabra editadas a mano antes de mandarlas a Anki (`w:<forma>` → inglés/español/oración/traducción). */
    val ankiWordEdits: Map<String, WordEdit> = emptyMap(),
) {
    /** Primera foto de cada paso (compatibilidad con llamadas/sesiones de una sola foto). */
    val pagePhoto: String? get() = pagePhotos.firstOrNull()
    val reviewPhoto: String? get() = reviewPhotos.firstOrNull()

    /** Gramática visible de la lección: la elegida por ti o la marcada ★ al leer la página. */
    val displayGrammar: List<String> get() = focus.ifEmpty { detectedFocus }

    /** True si se abrió «Nueva página» y se salió sin agregar fotos, título ni respuestas, ni llevarla a un chat. */
    val isEmptyDraft: Boolean
        get() = title.isBlank() && pagePhotos.isEmpty() && reviewPhotos.isEmpty() &&
            hintsRaw == null && reviewRaw == null && awaitingPaste == null && ankiSent.isEmpty() && ankiManual.isEmpty()

    /** ¿Puede estar [form] en esta página? Para no leer entera cada respuesta de la IA. Con letras escritas como «\uAC00», no se sabe. */
    fun mayHave(form: String): Boolean =
        ankiManual.any { it.form == form } || listOfNotNull(hintsRaw, reviewRaw).any { form in it || "\\u" in it }

    /** La página, leída otra vez de lo que respondió la IA, para la tarjeta de una palabra de Estudio. Null si no se puede leer. */
    fun savedPage(): SavedPage? {
        val direct = reviewRaw?.takeIf { directReview }?.let { runCatching { WorkbookParser.parseDirectReview(it) }.getOrNull() }
        val hints = direct?.hints ?: hintsRaw?.let { runCatching { WorkbookParser.parseHints(it) }.getOrNull() }
        val review = direct?.review ?: reviewRaw?.takeUnless { directReview }?.let { runCatching { WorkbookParser.parseReview(it) }.getOrNull() }
        if (hints == null && review == null) return null
        return SavedPage(
            hints ?: WorkbookHints(emptyList(), emptyList()), review, ankiSentenceEdits, ankiWordEdits,
            ankiManual.associate { it.form to CardMeaning(it.english, it.spanish) },
        )
    }
}

/** Una palabra agregada a mano: su forma y lo que dio la IA, el inglés y qué significa en su oración en español (vacío si no hubo). */
data class ManualWord(val form: String, val english: String = "", val spanish: String = "")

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
            s.displayGrammar.ifEmpty {
                s.hintsRaw?.let { raw -> runCatching { WorkbookParser.parseHints(raw).grammar.filter { it.focus }.map { it.form } }.getOrNull() }
                    ?: emptyList()
            }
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

    /**
     * Actualización atómica sobre la última versión en disco (evita que dos corrutinas simultáneas —p. ej.
     * editar una oración y agregar una palabra o mandar a Anki— se pisen cambios entre sí).
     * Devuelve la sesión actualizada, o null si ya fue borrada.
     */
    suspend fun update(id: Long, transform: (WorkbookSession) -> WorkbookSession): WorkbookSession? = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            val current = read(id) ?: return@withContext null
            val updated = transform(current)
            write(updated)
            refresh()
            updated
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
    fun captureFile(id: Long, ensureDir: Boolean = false): File {
        val dir = photoDir(id)
        if (ensureDir) dir.mkdirs()
        return File(dir, "captura.jpg")
    }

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
        // Capturas PNG/WebP/HEIC sin cabecera EXIF válida no deben romper la importación: rotación 0°.
        val rotation = runCatching {
            resolver.openInputStream(source)?.use { stream ->
                when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        }.getOrNull() ?: 0f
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
        val tmp = File(out.parentFile, "$name.tmp")
        try {
            tmp.outputStream().use { finalBitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            atomicMove(tmp, out)
        } finally {
            tmp.delete()
            if (finalBitmap !== scaled) finalBitmap.recycle()
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
        // Una foto con ese nombre de antes de separar las carpetas ya no hace falta.
        File(dir(id), name).delete()
        out
    }

    /** Rota una foto guardada en sentido horario (p. ej. 90°) y la reemplaza de forma atómica. */
    suspend fun rotatePhoto(id: Long, name: String, degrees: Float = 90f): File = withContext(Dispatchers.IO) {
        val current = file(id, name)
        if (!current.exists()) throw IOException("La foto ya no existe en este dispositivo.")
        val decoded = BitmapFactory.decodeFile(current.path) ?: throw IOException("No se pudo abrir la foto.")
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        val target = File(photoDir(id).apply { mkdirs() }, name)
        val tmp = File(target.parentFile, "$name.tmp")
        try {
            tmp.outputStream().use { rotated.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            atomicMove(tmp, target)
            if (current != target) current.delete()
        } finally {
            tmp.delete()
            if (rotated !== decoded) rotated.recycle()
            decoded.recycle()
        }
        target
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
            val hintsRaw = o.optString("hintsRaw").ifBlank { null }
            val reviewRaw = o.optString("reviewRaw").ifBlank { null }
            val directReview = o.optBoolean("directReview", false)
            var unit = if (o.has("unit") && !o.isNull("unit")) o.optInt("unit").takeIf { it in 1..99 } else null
            var detectedFocus = o.optJSONArray("detectedFocus")?.let { a ->
                (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() }
            }
            var reviewOk = o.optInt("reviewOk", 0)
            var reviewTotal = o.optInt("reviewTotal", 0)
            if (directReview && reviewRaw != null && (!o.has("reviewTotal") || detectedFocus == null)) {
                val parsed = runCatching { WorkbookParser.parseDirectReview(reviewRaw) }.getOrNull()
                if (parsed != null) {
                    if (unit == null) unit = parsed.hints.unit
                    if (detectedFocus == null) detectedFocus = parsed.hints.grammar.filter { it.focus }.map { it.form }
                    if (!o.has("reviewTotal")) {
                        reviewTotal = parsed.review.items.size
                        reviewOk = parsed.review.items.count { it.status == ReviewStatus.OK }
                    }
                }
            } else {
                if (hintsRaw != null && (unit == null && !o.has("unit") || detectedFocus == null)) {
                    val parsed = runCatching { WorkbookParser.parseHints(hintsRaw) }.getOrNull()
                    if (unit == null) unit = parsed?.unit
                    if (detectedFocus == null) detectedFocus = parsed?.grammar?.filter { it.focus }?.map { it.form }.orEmpty()
                }
                if (reviewRaw != null && !o.has("reviewTotal")) {
                    val parsed = runCatching { WorkbookParser.parseReview(reviewRaw) }.getOrNull()
                    if (parsed != null) {
                        reviewTotal = parsed.items.size
                        reviewOk = parsed.items.count { it.status == ReviewStatus.OK }
                    }
                }
            }
            WorkbookSession(
                id = o.getLong("id"),
                createdAt = o.optLong("createdAt", id),
                title = o.optString("title").trim(),
                pagePhotos = pagePhotos,
                reviewPhotos = reviewPhotos,
                hintsRaw = hintsRaw,
                reviewRaw = reviewRaw,
                directReview = directReview,
                fromChat = o.optBoolean("fromChat", false),
                vocabAdded = o.optInt("vocabAdded"),
                fsrsApplied = o.optBoolean("fsrsApplied"),
                reviewedItems = o.optInt("reviewedItems"),
                exerciseCount = o.optInt("exerciseCount"),
                unit = unit,
                detectedFocus = detectedFocus.orEmpty(),
                reviewOk = reviewOk,
                reviewTotal = reviewTotal,
                awaitingPaste = o.optString("awaitingPaste").trim().ifEmpty { null },
                focus = o.optJSONArray("focusList")?.let { a -> (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() } }
                    ?: o.optString("focus").trim().takeIf { it.isNotEmpty() }?.let { listOf(it) }.orEmpty(),
                ankiSent = o.optJSONArray("ankiSent")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.toSet() }.orEmpty(),
                drillPassed = o.optInt("drillPassed", 0),
                drillTotal = o.optInt("drillTotal", 0),
                ankiManual = o.optJSONArray("ankiManual")?.let { a ->
                    (0 until a.length()).mapNotNull { i ->
                        a.optJSONObject(i)?.let { m -> m.optString("f").trim().takeIf { it.isNotEmpty() }?.let { ManualWord(it, m.optString("en").trim(), m.optString("es").trim()) } }
                    }
                }.orEmpty(),
                ankiSentenceEdits = readSentenceEdits(o),
                ankiWordEdits = readWordEdits(o),
            )
        } catch (e: org.json.JSONException) {
            null
        }
    }

    private fun write(s: WorkbookSession) {
        val o = JSONObject()
            .put("id", s.id)
            .put("createdAt", s.createdAt)
            .put("title", s.title)
            // Las versiones anteriores leen una sola foto por paso; las actuales leen la lista en orden.
            .put("pagePhoto", s.pagePhotos.firstOrNull() ?: "")
            .put("pagePhotos", org.json.JSONArray(s.pagePhotos))
            .put("reviewPhoto", s.reviewPhotos.firstOrNull() ?: "")
            .put("reviewPhotos", org.json.JSONArray(s.reviewPhotos))
            .put("hintsRaw", s.hintsRaw ?: "")
            .put("reviewRaw", s.reviewRaw ?: "")
            .put("directReview", s.directReview)
            .put("fromChat", s.fromChat)
            .put("vocabAdded", s.vocabAdded)
            .put("fsrsApplied", s.fsrsApplied)
            .put("reviewedItems", s.reviewedItems)
            .put("exerciseCount", s.exerciseCount)
            .put("unit", s.unit ?: JSONObject.NULL)
            .put("detectedFocus", org.json.JSONArray(s.detectedFocus))
            .put("reviewOk", s.reviewOk)
            .put("reviewTotal", s.reviewTotal)
            .put("awaitingPaste", s.awaitingPaste ?: "")
            // Las versiones anteriores leen una sola gramática.
            .put("focus", s.focus.firstOrNull() ?: "")
            .put("focusList", org.json.JSONArray(s.focus))
            .put("ankiSent", org.json.JSONArray(s.ankiSent.sorted()))
            .put("drillPassed", s.drillPassed)
            .put("drillTotal", s.drillTotal)
            .put("ankiManual", org.json.JSONArray(s.ankiManual.map { org.json.JSONObject().put("f", it.form).put("en", it.english).put("es", it.spanish) }))
            .put("ankiSentenceEdits", writeSentenceEdits(s.ankiSentenceEdits))
            .put("ankiWordEdits", writeWordEdits(s.ankiWordEdits))
        val folder = dir(s.id).apply { mkdirs() }
        val target = File(folder, "session.json")
        val tmp = File(folder, "session.json.tmp")
        try {
            tmp.writeText(o.toString())
            atomicMove(tmp, target)
        } finally {
            tmp.delete()
        }
    }

    private fun atomicMove(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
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

        /** Lee las ediciones manuales de tarjetas de palabra desde el JSON de la sesión. */
        internal fun readWordEdits(o: JSONObject): Map<String, WordEdit> {
            val arr = o.optJSONArray("ankiWordEdits") ?: return emptyMap()
            val out = LinkedHashMap<String, WordEdit>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val key = if (item.isNull("k")) "" else item.optString("k").trim()
                val en = if (item.isNull("en")) "" else item.optString("en").trim()
                val sentence = if (item.isNull("s")) "" else item.optString("s").trim()
                val translation = if (item.isNull("tr")) "" else item.optString("tr").trim()
                val es = if (item.isNull("es")) null else item.optString("es").trim().takeIf { it.isNotEmpty() }
                if (key.isNotEmpty()) out[key] = WordEdit(en, sentence, translation, es)
            }
            return out
        }

        /** Serializa las ediciones manuales de tarjetas de palabra para `session.json`. */
        internal fun writeWordEdits(edits: Map<String, WordEdit>): org.json.JSONArray =
            org.json.JSONArray().apply {
                edits.entries.sortedBy { it.key }.forEach { (key, edit) ->
                    put(JSONObject().put("k", key).put("en", edit.english).put("s", edit.sentence).put("tr", edit.translation).apply { edit.spanish?.let { put("es", it) } })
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
