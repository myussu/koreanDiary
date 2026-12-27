package com.jorge.koreandiary.anki

import java.io.File
import java.math.BigInteger
import java.security.MessageDigest

/** Una tarjeta de palabra del tipo de nota «Maru Korean». */
data class WordCard(
    /** Forma de diccionario. Es el primer campo: con él Anki sabe si la nota ya existe. */
    val word: String,
    /** Como aparece en la oración (의도는, 만났어요), para resaltarla. */
    val surface: String = word,
    /** En inglés, como en las tarjetas de Maru. */
    val meaningEn: String = "",
    /** En español, del diccionario. */
    val meaningEs: String = "",
    /** Cómo se pronuncia, solo si no suena como se escribe (학교 → 학꾜). */
    val pronunciation: String = "",
    /** La categoría en inglés, como la escribe Maru: noun, verb, adjective… */
    val pos: String = "",
    /** Voz verbal y patrón de partículas (`Causativo de 줄다 (disminuir) · N을/를 줄이다`), campo `Usage` de v3. */
    val usage: String = "",
    val level: String = "",
    val sentence: String = "",
    /** La traducción de la oración, en inglés. */
    val translation: String = "",
    val source: String = "",
    val tags: List<String> = emptyList(),
)

/** Una palabra de la oración, en el campo `Words` de la tarjeta de oración. */
data class SentenceWord(
    val word: String,
    /** Como está escrita en la oración (놨던): se muestra junto a la forma de diccionario si cambia. */
    val surface: String = word,
    /** Las piezas (놓다 + -았- (pasado) + -던): debajo de la palabra. */
    val formula: String = "",
    val meaning: String = "",
    val meaningEs: String = "",
)

/** Una línea de «Grammar & conjugations»: lo que va en negrita y su explicación. */
data class GrammarNote(val head: String, val body: String)

/** Una tarjeta del tipo de nota «Maru Korean Sentence». */
data class SentenceCard(
    val sentence: String,
    /** En inglés, como en las tarjetas de Maru. */
    val translation: String = "",
    val words: List<SentenceWord> = emptyList(),
    val grammar: List<GrammarNote> = emptyList(),
    val source: String = "",
    val tags: List<String> = emptyList(),
    /** El trozo del audio del libro, en WAV (D-35); null: la voz de Gemini. */
    val clip: File? = null,
)

/** Una plantilla de tarjeta: nombre, anverso y reverso (sintaxis de Anki). */
data class CardTemplate(val name: String, val front: String, val back: String)

/** Un tipo de nota completo, para crearlo si falta. */
data class NoteTypeSpec(val name: String, val fields: List<String>, val templates: List<CardTemplate>, val css: String)

/**
 * Las tarjetas de Anki en el formato de Maru (`koreanOCR`, el otro proyecto de Jorge; pedido el 2026-11-30):
 * sus dos tipos de nota, «Maru Korean» y «Maru Korean Sentence», con los mismos campos, el mismo HTML y
 * las mismas etiquetas (`pos::…`, `added::AAAA-MM`, `sentence`). Lo minado del workbook queda igual que lo
 * minado en la PC y Maru lo reconoce como suyo (por ejemplo, «Add missing sounds» busca por tipo de nota).
 * Sincronizado con `crates/maru-srs/src/anki.rs` (MODEL_VERSION 3) y `anki_sentence.rs` (SENTENCE_MODEL_VERSION 2).
 */
object MaruCards {
    const val WORD_MODEL = "Maru Korean"
    const val WORD_MODEL_VERSION = 3
    const val SENTENCE_MODEL = "Maru Korean Sentence"
    const val SENTENCE_MODEL_VERSION = 2

    val WORD_FIELDS = listOf(
        "Word", "Meaning", "Pronunciation", "POS", "Level", "Sentence", "Translation", "Examples",
        "WordAudio", "SentenceAudio", "Source", "Reverse", "MeaningEs", "Usage",
    )
    /** Campos agregados después de la v1 de Maru (v2: `MeaningEs`, v3: `Usage`): se pueden añadir in situ. */
    val WORD_ADDED_FIELDS = listOf("MeaningEs", "Usage")
    val SENTENCE_FIELDS = listOf("Sentence", "Translation", "SentenceAudio", "Words", "Source", "Grammar")

    /**
     * La versión que dejó escrita Maru o KoreanDiary en el estilo de un tipo de nota ([mark]: `maru-model-v`); null si no la
     * dice. Una más nueva que la de esta app no se toca: devolverla a la de antes borraría lo que agregó la otra (D-29).
     */
    fun layoutVersion(css: String, mark: String): Int? =
        css.substringAfter(mark, "").takeWhile(Char::isDigit).toIntOrNull()

    fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** La palabra resaltada en su oración, la primera vez que aparece (como Maru: una búsqueda simple). */
    fun highlight(sentence: String, surface: String): String {
        val s = esc(sentence)
        val w = esc(surface)
        return if (w.isNotEmpty() && s.contains(w)) s.replaceFirst(w, "<b>$w</b>") else s
    }

    /** Los campos de una nota de palabra. [wordAudio] y [sentenceAudio]: `[sound:…]` o vacío. */
    fun wordFields(card: WordCard, wordAudio: String = "", sentenceAudio: String = ""): Map<String, String> {
        val hasSentence = card.sentence.isNotBlank()
        return mapOf(
            "Word" to esc(card.word.trim()),
            "Meaning" to esc(card.meaningEn.trim()),
            "Pronunciation" to esc(card.pronunciation.trim()),
            "POS" to esc(card.pos.trim()),
            "Level" to esc(card.level.trim()),
            "Sentence" to if (hasSentence) highlight(card.sentence.trim(), card.surface.trim()) else "",
            "Translation" to if (hasSentence) esc(card.translation.trim()) else "",
            "Examples" to "",
            "WordAudio" to wordAudio,
            "SentenceAudio" to if (hasSentence) sentenceAudio else "",
            "Source" to esc(card.source.trim()),
            // Sin tarjeta inversa, como las notas de Maru que ya tiene Jorge.
            "Reverse" to "",
            "MeaningEs" to esc(card.meaningEs.trim()),
            "Usage" to esc(card.usage.trim()),
        )
    }

    /** Los campos de una nota de oración. [audio]: `[sound:…]` o vacío. */
    fun sentenceFields(card: SentenceCard, audio: String = ""): Map<String, String> = mapOf(
        "Sentence" to esc(card.sentence.trim()),
        "Translation" to esc(card.translation.trim()),
        "SentenceAudio" to audio,
        "Words" to wordsHtml(card.words),
        "Source" to esc(card.source.trim()),
        "Grammar" to grammarHtml(card.grammar),
    )

    /** Los valores en el orden de los campos de la nota en Anki; los que la nota no conoce se dejan fuera. */
    fun inOrder(fieldNames: List<String>, values: Map<String, String>): List<String> = fieldNames.map { values[it].orEmpty() }

    /**
     * La lista de palabras del reverso: `<div><b>놨던</b> <span class="base">(놓다)</span> — to put · poner<div
     * class="form">놓다 + -았- …</div></div>`, como `words_html` de Maru.
     */
    fun wordsHtml(words: List<SentenceWord>): String = words.filter { it.word.isNotBlank() }.joinToString("") { w ->
        val word = w.word.trim()
        val surface = cleanSurface(w.surface)
        val head = if (surface.isNotEmpty() && surface != word) "<b>${esc(surface)}</b> <span class=\"base\">(${esc(word)})</span>" else "<b>${esc(word)}</b>"
        val meanings = listOf(w.meaning.trim(), w.meaningEs.trim()).filter { it.isNotEmpty() }.map(::esc)
        val formula = w.formula.trim().let { if (it.isEmpty()) "" else "<div class=\"form\">${esc(it)}</div>" }
        if (meanings.isEmpty()) "<div>$head$formula</div>" else "<div>$head — ${meanings.joinToString(" · ")}$formula</div>"
    }

    /** El bloque «Grammar & conjugations»: `<div><b>-느라고</b>: …</div>` por línea, como `grammar_html` de Maru. */
    fun grammarHtml(notes: List<GrammarNote>): String = notes.filter { it.head.isNotBlank() || it.body.isNotBlank() }.joinToString("") { n ->
        val head = n.head.trim()
        val body = n.body.trim()
        when {
            head.isNotEmpty() && body.isNotEmpty() -> "<div><b>${esc(head)}</b>: ${esc(body)}</div>"
            else -> "<div>${esc(head.ifEmpty { body })}</div>"
        }
    }

    /** Una etiqueta de Anki: sin espacios (separan etiquetas) ni comillas; `::` arma la jerarquía (`tag_of` de Maru). */
    fun tag(raw: String): String = raw.trim()
        .map { c -> if (c.isWhitespace() || c == '"' || c == '\'' || c == ',') '_' else c }
        .joinToString("").trim('_', ':')

    /** Las etiquetas sin repetir y ya limpias. */
    fun tags(raw: List<String>): List<String> = raw.map(::tag).filter { it.isNotEmpty() }.distinct()

    /** Una categoría como etiqueta: `pos::noun`, `pos::bound-noun`. */
    fun posTag(pos: String): String = "pos::" + pos.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun cleanSurface(surface: String): String =
        surface.trim().trim('.', '!', '?', ',', '…', '"', '\'', '“', '”', '‘', '’', '「', '」', '(', ')', '[', ']')

    // ───────────────────────────── duplicados ─────────────────────────────

    private val STYLE = Regex("(?s)<style.*?>.*?</style>")
    private val SCRIPT = Regex("(?s)<script.*?>.*?</script>")
    private val TAG = Regex("<.*?>")
    private val IMG = Regex("<img src=[\"']?([^\"'>]+)[\"']? ?/?>")

    /** El primer campo como lo compara Anki: sin HTML, con las imágenes como su nombre y las entidades leídas. */
    fun plain(field: String): String {
        val withoutHtml = field.replace(IMG, " $1 ").replace(STYLE, "").replace(SCRIPT, "").replace(TAG, "")
        return withoutHtml.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
    }

    /**
     * La suma con que AnkiDroid encuentra notas con el mismo primer campo (`csum`): los 8 primeros dígitos
     * hexadecimales del SHA-1 del campo sin HTML (`Utils.fieldChecksum` de su API).
     */
    fun checksum(field: String): Long {
        val digest = MessageDigest.getInstance("SHA-1").digest(plain(field).toByteArray(Charsets.UTF_8))
        return BigInteger(1, digest).toString(16).padStart(40, '0').take(8).toLong(16)
    }

    // ───────────────────────────── los tipos de nota ─────────────────────────────

    private val WORD_CSS = listOf(
        "/* maru-model-v$WORD_MODEL_VERSION */",
        ".card { font-family: -apple-system, 'Segoe UI', 'Malgun Gothic', sans-serif; font-size: 20px; text-align: center; color: #1f2430; background: #fff; }",
        ".nightMode .card { color: #e6e8ee; background: #1d2026; }",
        ".ko { font-family: 'Malgun Gothic', 'Noto Sans KR', 'Apple SD Gothic Neo', sans-serif; }",
        ".big { font-size: 2.1em; font-weight: 600; margin: 0.3em 0; }",
        ".meaning { font-size: 1.4em; margin: 0.3em 0; }",
        ".meaning.es { font-size: 1.15em; opacity: 0.8; }",
        ".pron { color: #b45309; font-size: 0.85em; }",
        ".pos, .level { display: inline-block; font-size: 0.65em; padding: 0 0.6em; margin: 0 0.15em; border-radius: 1em; background: #e8ebf3; color: #50566a; }",
        ".nightMode .pos, .nightMode .level { background: #2c313c; color: #aab1c5; }",
        ".usage { margin-top: 0.45em; font-size: 0.8em; color: #3b4252; }",
        ".nightMode .usage { color: #c5cbe0; }",
        ".ctx { margin-top: 1em; font-size: 1.05em; }",
        ".tr { font-style: italic; opacity: 0.75; font-size: 0.85em; }",
        ".ex { margin-top: 0.8em; font-size: 0.85em; opacity: 0.9; }",
        ".ex div { margin: 0.4em 0; }",
        ".src { margin-top: 1em; font-size: 0.65em; opacity: 0.55; }",
        "b { color: #2563eb; }",
        ".nightMode b { color: #6ea0ff; }",
        "hr#answer { border: 0; border-top: 1px solid #c9cfdd; margin: 0.8em 0; }",
    ).joinToString("\n", postfix = "\n")

    private val WORD_TEMPLATES = listOf(
        CardTemplate(
            "Korean → English",
            "<div class=\"ko big\">{{Word}}</div>\n{{WordAudio}}\n{{#Level}}<div><span class=\"level\">{{Level}}</span></div>{{/Level}}",
            listOf(
                "<div class=\"ko big\">{{Word}}</div>",
                "<hr id=answer>",
                "<div class=\"meaning\">{{Meaning}}</div>",
                "{{#MeaningEs}}<div class=\"meaning es\">{{MeaningEs}}</div>{{/MeaningEs}}",
                "{{#Pronunciation}}<div class=\"pron\">[{{Pronunciation}}]</div>{{/Pronunciation}}",
                "{{#POS}}<span class=\"pos\">{{POS}}</span>{{/POS}}",
                "{{#Usage}}<div class=\"usage ko\">{{Usage}}</div>{{/Usage}}",
                "{{#Sentence}}<div class=\"ctx ko\">{{Sentence}}</div><div class=\"tr\">{{Translation}}</div>{{SentenceAudio}}{{/Sentence}}",
                "{{#Examples}}<div class=\"ex ko\">{{Examples}}</div>{{/Examples}}",
                "{{#Source}}<div class=\"src\">{{Source}}</div>{{/Source}}",
            ).joinToString("\n"),
        ),
        CardTemplate(
            "English → Korean",
            "{{#Reverse}}<div class=\"meaning big\">{{Meaning}}</div>\n{{#MeaningEs}}<div class=\"meaning es\">{{MeaningEs}}</div>{{/MeaningEs}}\n{{#POS}}<span class=\"pos\">{{POS}}</span>{{/POS}}{{/Reverse}}",
            listOf(
                "{{FrontSide}}",
                "<hr id=answer>",
                "<div class=\"ko big\">{{Word}}</div>{{WordAudio}}",
                "{{#Pronunciation}}<div class=\"pron\">[{{Pronunciation}}]</div>{{/Pronunciation}}",
                "{{#Usage}}<div class=\"usage ko\">{{Usage}}</div>{{/Usage}}",
                "{{#Sentence}}<div class=\"ctx ko\">{{Sentence}}</div><div class=\"tr\">{{Translation}}</div>{{SentenceAudio}}{{/Sentence}}",
                "{{#Examples}}<div class=\"ex ko\">{{Examples}}</div>{{/Examples}}",
                "{{#Source}}<div class=\"src\">{{Source}}</div>{{/Source}}",
            ).joinToString("\n"),
        ),
    )

    private val SENTENCE_CSS = listOf(
        "/* maru-sentence-v2 */",
        ".card { font-family: -apple-system, 'Segoe UI', 'Malgun Gothic', sans-serif; font-size: 20px; text-align: center; color: #1f2430; background: #fff; }",
        ".nightMode .card { color: #e6e8ee; background: #1d2026; }",
        ".ko { font-family: 'Malgun Gothic', 'Noto Sans KR', 'Apple SD Gothic Neo', sans-serif; }",
        ".line { font-size: 1.5em; font-weight: 600; line-height: 1.45; margin: 0.4em 0.5em; }",
        ".meaning { font-size: 1.15em; margin: 0.4em 0.5em; }",
        ".grammar { display: inline-block; text-align: left; margin-top: 0.8em; padding: 0.55em 0.85em; border-radius: 0.5em; background: #f2f5fb; font-size: 0.84em; line-height: 1.45; max-width: 34em; }",
        ".nightMode .grammar { background: #262b36; }",
        ".grammar .label { font-size: 0.78em; text-transform: uppercase; letter-spacing: 0.04em; opacity: 0.65; margin-bottom: 0.3em; }",
        ".grammar div + div { margin-top: 0.35em; }",
        ".grammar b { color: #2563eb; font-weight: 600; }",
        ".nightMode .grammar b { color: #6ea0ff; }",
        ".words { display: inline-block; text-align: left; margin-top: 0.9em; font-size: 0.9em; max-width: 34em; }",
        ".words > div { margin: 0.3em 0; }",
        ".words b { color: #2563eb; font-weight: 600; }",
        ".nightMode .words b { color: #6ea0ff; }",
        ".words .base { opacity: 0.72; font-size: 0.92em; }",
        ".words .form { font-size: 0.78em; opacity: 0.72; margin: 0.12em 0 0.2em 0.6em; }",
        ".src { margin-top: 1em; font-size: 0.65em; opacity: 0.55; }",
        "hr#answer { border: 0; border-top: 1px solid #c9cfdd; margin: 0.8em 0; }",
    ).joinToString("\n", postfix = "\n")

    private val SENTENCE_TEMPLATE = CardTemplate(
        "Sentence",
        "<div class=\"ko line\">{{Sentence}}</div>\n{{SentenceAudio}}",
        listOf(
            "{{FrontSide}}",
            "<hr id=answer>",
            "<div class=\"meaning\">{{Translation}}</div>",
            "{{#Grammar}}<div class=\"grammar ko\"><div class=\"label\">Grammar &amp; conjugations</div>{{Grammar}}</div>{{/Grammar}}",
            "{{#Words}}<div class=\"words ko\">{{Words}}</div>{{/Words}}",
            "{{#Source}}<div class=\"src\">{{Source}}</div>{{/Source}}",
        ).joinToString("\n"),
    )

    /** «Maru Korean» tal como lo crea Maru, para crearlo en AnkiDroid si todavía no llegó por AnkiWeb. */
    val WORD_NOTE_TYPE = NoteTypeSpec(WORD_MODEL, WORD_FIELDS, WORD_TEMPLATES, WORD_CSS)

    /** «Maru Korean Sentence» tal como lo crea Maru. */
    val SENTENCE_NOTE_TYPE = NoteTypeSpec(SENTENCE_MODEL, SENTENCE_FIELDS, listOf(SENTENCE_TEMPLATE), SENTENCE_CSS)
}
