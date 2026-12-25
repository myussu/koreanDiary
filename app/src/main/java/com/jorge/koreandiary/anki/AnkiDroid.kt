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

    /** Una nota: su id y lo que dice cada campo. */
    data class Note(val id: Long, val fields: Map<String, String>)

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

    /** El id del mazo [name] (`Coreano::4A::Words`), que Anki no distingue por mayúsculas: lo crea, con sus mazos de arriba, si no existe. */
    fun deckId(name: String): Long? {
        val decks = LinkedHashMap<String, Long>()
        context.contentResolver.query(DECKS, arrayOf(DECK_ID, DECK_NAME), null, null, null)?.use { c ->
            val id = c.getColumnIndexOrThrow(DECK_ID)
            val n = c.getColumnIndexOrThrow(DECK_NAME)
            while (c.moveToNext()) decks[c.getString(n).orEmpty()] = c.getLong(id)
        }
        val target = AnkiDecks.deckIn(decks.keys, name)
        decks[target]?.let { return it }
        val uri = context.contentResolver.insert(DECKS, ContentValues().apply { put(DECK_NAME, target) }) ?: return null
        return uri.lastPathSegment?.toLongOrNull()
    }

    /** Mazos propios bajo `Coreano` (sin Evita ni `::Sentences`): id → nombre completo. */
    fun ownKoreanVocabDecks(): Map<Long, String> {
        val out = LinkedHashMap<Long, String>()
        context.contentResolver.query(DECKS, arrayOf(DECK_ID, DECK_NAME), null, null, null)?.use { c ->
            val id = c.getColumnIndexOrThrow(DECK_ID)
            val n = c.getColumnIndexOrThrow(DECK_NAME)
            while (c.moveToNext()) {
                val name = c.getString(n).orEmpty()
                if (AnkiDecks.isOwnVocabDeck(name)) out[c.getLong(id)] = name
            }
        }
        return out
    }

    /**
     * Lee notas de `Maru Korean` cuyos mazos estén dentro de [ownDecks] (`Coreano::*` sin Evita).
     * AnkiDroid no expone intervalos por ContentProvider, así que estas notas entran con etapa `NEW`
     * y al combinarse con la foto sincronizada de PC prevalece la etapa real de AnkiConnect.
     */
    fun readOwnMaruWords(ownDecks: Map<Long, String>): Pair<Map<String, AnkiCardInfo>, List<AnkiImportWord>> {
        if (ownDecks.isEmpty()) return emptyMap<String, AnkiCardInfo>() to emptyList()
        val type = noteType(MaruCards.WORD_MODEL) ?: return emptyMap<String, AnkiCardInfo>() to emptyList()
        val wordIdx = type.fields.indexOf("Word").takeIf { it >= 0 } ?: 0
        val meaningEsIdx = type.fields.indexOf("MeaningEs")
        val meaningIdx = type.fields.indexOf("Meaning")
        val posIdx = type.fields.indexOf("POS")
        val levelIdx = type.fields.indexOf("Level")

        val cards = LinkedHashMap<String, AnkiCardInfo>()
        val imports = LinkedHashMap<String, AnkiImportWord>()
        context.contentResolver.query(NOTES_V2, arrayOf(ID, FLDS), "mid=${type.id}", null, null)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(ID)
            val fldsCol = c.getColumnIndexOrThrow(FLDS)
            while (c.moveToNext()) {
                val noteId = c.getLong(idCol)
                val deckName = firstCardDeck(noteId, ownDecks) ?: continue
                val fields = c.getString(fldsCol).orEmpty().split(SEPARATOR)
                val word = AnkiDecks.cleanWord(fields.getOrNull(wordIdx))
                if (word.isEmpty() || !word.any { it in '가'..'힣' }) continue
                val shortDeck = AnkiDecks.shortSubdeck(deckName)
                val meaning = AnkiDecks.cleanWord(fields.getOrNull(meaningEsIdx)).ifEmpty { null }
                val meaningEn = AnkiDecks.cleanWord(fields.getOrNull(meaningIdx)).ifEmpty { null }
                val pos = AnkiDecks.mapPos(if (posIdx >= 0) AnkiDecks.cleanWord(fields.getOrNull(posIdx)) else null)
                val level = AnkiDecks.mapLevel(if (levelIdx >= 0) fields.getOrNull(levelIdx) else null)
                cards.putIfAbsent(word, AnkiCardInfo(word, shortDeck, AnkiStage.NEW))
                imports.putIfAbsent(word, AnkiImportWord(word, pos, meaning, level, shortDeck, AnkiStage.NEW, meaningEn))
            }
        }
        return cards to imports.values.toList()
    }

    private fun firstCardDeck(noteId: Long, ownDecks: Map<Long, String>): String? {
        val uri = Uri.withAppendedPath(Uri.withAppendedPath(NOTES, noteId.toString()), "cards")
        return runCatching {
            context.contentResolver.query(uri, arrayOf(DECK_ID), null, null, null)?.use { c ->
                val col = c.getColumnIndexOrThrow(DECK_ID)
                while (c.moveToNext()) {
                    val name = ownDecks[c.getLong(col)]
                    if (name != null) return@use name
                }
                null
            }
        }.getOrNull()
    }

    /**
     * De [keys] (primeros campos, como se escriben en la nota), los que ya tiene alguna nota de [type]: se busca
     * por la suma del primer campo, como `findDuplicateNotes` de la API, y se confirma el texto.
     */
    fun existing(type: NoteType, keys: Collection<String>): Set<String> {
        val found = notes(type, keys).map { MaruCards.plain(it.fields[type.fields.first()].orEmpty()).trim() }.toSet()
        return keys.filter { MaruCards.plain(it).trim() in found }.toSet()
    }

    /** Las notas de [type] cuyo primer campo es alguno de [keys], con lo que dicen en este momento. */
    fun notes(type: NoteType, keys: Collection<String>): List<Note> {
        if (keys.isEmpty()) return emptyList()
        val wanted = keys.map { MaruCards.plain(it).trim() }.toSet()
        // También como quedan con un espacio detrás, que en la tarjeta no se ve.
        val sums = keys.flatMap { listOf(it, "$it ") }.map { MaruCards.checksum(it) }.distinct().joinToString(",")
        val found = mutableListOf<Note>()
        context.contentResolver.query(NOTES_V2, arrayOf(ID, FLDS), "mid=${type.id} and csum in ($sums)", null, null)?.use { c ->
            val id = c.getColumnIndexOrThrow(ID)
            val f = c.getColumnIndexOrThrow(FLDS)
            while (c.moveToNext()) {
                val values = c.getString(f).split(SEPARATOR)
                if (MaruCards.plain(values.first()).trim() in wanted) found += Note(c.getLong(id), type.fields.zip(values).toMap())
            }
        }
        return found
    }

    /** Cambia los campos [changes] de [note], recién leída con [notes]; AnkiDroid pide todos, así que los demás van como están. */
    fun update(type: NoteType, note: Note, changes: Map<String, String>): Boolean {
        val values = ContentValues().apply { put(FLDS, MaruCards.inOrder(type.fields, note.fields + changes).joinToString(SEPARATOR)) }
        return context.contentResolver.update(Uri.withAppendedPath(NOTES, note.id.toString()), values, null, null) > 0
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
