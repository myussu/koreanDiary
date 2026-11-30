package com.jorge.koreandiary.anki

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

/**
 * AnkiDroid por su `ContentProvider`, el mismo que envuelve su librería `api`. Esa librería no está en Maven
 * Central (solo en JitPack): hablar directo con el proveedor evita sumar un repositorio y una dependencia.
 * Las URI y columnas son las de `FlashCardsContract` de AnkiDroid (revisado en su código el 2026-11-30):
 * `models`, `decks`, `notes` (con `?deckId=` para que cada tarjeta caiga en su mazo), `notes_v2` (para buscar
 * duplicados por `csum`) y `media`. Todo pide el permiso [PERMISSION], que se concede en pantalla.
 */
class AnkiDroid(private val context: Context) {

    /** Un tipo de nota: su id y sus campos, en el orden de la nota. */
    data class NoteType(val id: Long, val name: String, val fields: List<String>)

    /** AnkiDroid está instalado y su proveedor responde. */
    fun installed(): Boolean = context.packageManager.resolveContentProvider(AUTHORITY, 0) != null

    fun permitted(): Boolean = ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** El tipo de nota llamado [name], o null si no está (todavía no llegó por AnkiWeb). */
    fun noteType(name: String): NoteType? {
        context.contentResolver.query(MODELS, arrayOf(ID, NAME, FIELD_NAMES), null, null, null)?.use { c ->
            val id = c.getColumnIndexOrThrow(ID)
            val n = c.getColumnIndexOrThrow(NAME)
            val f = c.getColumnIndexOrThrow(FIELD_NAMES)
            while (c.moveToNext()) {
                if (c.getString(n) == name) return NoteType(c.getLong(id), name, c.getString(f).split(SEPARATOR))
            }
        }
        return null
    }

    /** Crea [spec] con sus plantillas y su estilo (como `addNewCustomModel` de la API). */
    fun createNoteType(spec: NoteTypeSpec): NoteType? {
        val values = ContentValues().apply {
            put(NAME, spec.name)
            put(FIELD_NAMES, spec.fields.joinToString(SEPARATOR))
            put("num_cards", spec.templates.size)
            put("css", spec.css)
            put("sort_field_index", 0)
        }
        val uri = context.contentResolver.insert(MODELS, values) ?: return null
        val templates = Uri.withAppendedPath(uri, "templates")
        spec.templates.forEachIndexed { i, t ->
            val template = ContentValues().apply {
                put("card_template_name", t.name)
                put("question_format", t.front)
                put("answer_format", t.back)
            }
            context.contentResolver.update(Uri.withAppendedPath(templates, i.toString()), template, null, null)
        }
        val id = uri.lastPathSegment?.toLongOrNull() ?: return null
        return NoteType(id, spec.name, spec.fields)
    }

    /** El id del mazo [name] (`Coreano::4A::Words`): lo crea, con sus mazos de arriba, si no existe. */
    fun deckId(name: String): Long? {
        context.contentResolver.query(DECKS, arrayOf(DECK_ID, DECK_NAME), null, null, null)?.use { c ->
            val id = c.getColumnIndexOrThrow(DECK_ID)
            val n = c.getColumnIndexOrThrow(DECK_NAME)
            while (c.moveToNext()) if (c.getString(n) == name) return c.getLong(id)
        }
        val uri = context.contentResolver.insert(DECKS, ContentValues().apply { put(DECK_NAME, name) }) ?: return null
        return uri.lastPathSegment?.toLongOrNull()
    }

    /**
     * De [keys] (primeros campos, como se escriben en la nota), los que ya tiene alguna nota de [type]: se busca
     * por la suma del primer campo, como `findDuplicateNotes` de la API, y se confirma el texto.
     */
    fun existing(type: NoteType, keys: Collection<String>): Set<String> {
        if (keys.isEmpty()) return emptySet()
        val sums = keys.map { MaruCards.checksum(it) }.distinct().joinToString(",")
        val found = mutableSetOf<String>()
        context.contentResolver.query(NOTES_V2, arrayOf(ID, FLDS), "mid=${type.id} and csum in ($sums)", null, null)?.use { c ->
            val f = c.getColumnIndexOrThrow(FLDS)
            while (c.moveToNext()) found += MaruCards.plain(c.getString(f).substringBefore(SEPARATOR)).trim()
        }
        return keys.filter { MaruCards.plain(it).trim() in found }.toSet()
    }

    /**
     * Pasa [file] (un WAV) a la colección de AnkiDroid y devuelve el `[sound:…]` para el campo, o null. AnkiDroid
     * copia el archivo en el momento: el permiso de lectura que se le da se quita enseguida.
     */
    fun addSound(file: File): String? {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        context.grantUriPermission(PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            val values = ContentValues().apply {
                put("file_uri", uri.toString())
                put("preferred_name", file.nameWithoutExtension)
            }
            val stored = context.contentResolver.insert(MEDIA, values)?.path ?: return null
            return "[sound:${File(stored).name}]"
        } finally {
            context.revokeUriPermission(PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Agrega notas de [type] al mazo [deckId], con todas sus tarjetas en él. Devuelve cuántas entraron. */
    fun addNotes(type: NoteType, deckId: Long, notes: List<Pair<List<String>, List<String>>>): Int {
        if (notes.isEmpty()) return 0
        val values = notes.map { (fields, tags) ->
            ContentValues().apply {
                put("mid", type.id)
                put(FLDS, fields.joinToString(SEPARATOR))
                put("tags", tags.joinToString(" "))
            }
        }.toTypedArray()
        val uri = NOTES.buildUpon().appendQueryParameter("deckId", deckId.toString()).build()
        return context.contentResolver.bulkInsert(uri, values)
    }

    companion object {
        const val PACKAGE = "com.ichi2.anki"
        const val AUTHORITY = "com.ichi2.anki.flashcards"
        const val PERMISSION = "com.ichi2.anki.permission.READ_WRITE_DATABASE"

        /** Pide a AnkiDroid que sincronice con AnkiWeb: abre AnkiDroid, que sincroniza si pasaron 2 minutos de la última vez. */
        fun syncIntent(): Intent = Intent("com.ichi2.anki.DO_SYNC").setPackage(PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        private const val SEPARATOR = "\u001f"
        private const val ID = "_id"
        private const val NAME = "name"
        private const val FIELD_NAMES = "field_names"
        private const val DECK_ID = "deck_id"
        private const val DECK_NAME = "deck_name"
        private const val FLDS = "flds"
        private val BASE: Uri = Uri.parse("content://$AUTHORITY")
        private val MODELS: Uri = Uri.withAppendedPath(BASE, "models")
        private val DECKS: Uri = Uri.withAppendedPath(BASE, "decks")
        private val NOTES: Uri = Uri.withAppendedPath(BASE, "notes")
        private val NOTES_V2: Uri = Uri.withAppendedPath(BASE, "notes_v2")
        private val MEDIA: Uri = Uri.withAppendedPath(BASE, "media")
    }
}
