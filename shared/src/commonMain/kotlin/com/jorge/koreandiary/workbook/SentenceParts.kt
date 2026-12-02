package com.jorge.koreandiary.workbook

/**
 * Un texto de la IA con varias oraciones, separado en oraciones sueltas: las partes numeradas de un ejercicio
 * (① … ④, 1) … 4)), un diálogo (가: … 나: …, A: … B: …) o una por línea. Sin el número, la marca de quien
 * habla ni la flecha del ejemplo del libro (→). Para Anki y la práctica: una tarjeta por oración (pedido por
 * Jorge el 2026-11-30, cuando las cuatro respuestas modelo de un ejercicio salían juntas en una tarjeta).
 */
object SentenceParts {

    /** Una oración y su marca normalizada («1» para ①, 1) o (1); «A» para 가: o A:), si la tenía. */
    data class Part(val mark: String?, val text: String)

    private const val CIRCLED = "[\\u2460-\\u2473\\u2776-\\u277F\\u2780-\\u2793]"
    private const val NUMBERED = "\\(?\\d{1,2}[).](?=\\s)"
    private const val SPEAKER = "(?:[가나다라마바]|[A-F])\\s*[:：]"

    /** Una marca al principio o después de un espacio (no dentro de una palabra: «하나:» no es «나:»). */
    private val MARK = Regex("(?:^|(?<=\\s))(?:$CIRCLED|$NUMBERED|$SPEAKER)")

    /** Lo que se quita del principio de cada oración: espacios, flechas y viñetas. */
    private val LEAD = Regex("^[\\s→⇒➔➜➝▶►•·*\\-–—]+")

    private const val SPEAKERS = "가나다라마바"

    fun split(text: String): List<Part> {
        val out = mutableListOf<Part>()
        for (line in text.split('\n')) {
            val marks = MARK.findAll(line).toList()
            if (marks.isEmpty()) {
                clean(line)?.let { out += Part(null, it) }
                continue
            }
            clean(line.substring(0, marks.first().range.first))?.let { out += Part(null, it) }
            marks.forEachIndexed { i, m ->
                val end = if (i + 1 < marks.size) marks[i + 1].range.first else line.length
                clean(line.substring(m.range.last + 1, end))?.let { out += Part(key(m.value), it) }
            }
        }
        return out
    }

    /** Solo las oraciones. */
    fun sentences(text: String): List<String> = split(text).map { it.text }

    /**
     * Lo que escribiste para la oración [index] de [parts] (la versión buena): la parte de [mine] con la misma
     * marca y mismo número de turno (en diálogos de 3+ turnos como 가/나/가/나) o, si son tantas como las
     * oraciones, la del mismo orden. Null si no se puede saber.
     */
    fun counterpart(mine: List<Part>, parts: List<Part>, index: Int): String? {
        val partKeys = occurrenceKeys(parts)
        val key = partKeys.getOrNull(index)
        if (key != null) {
            val mineKeys = occurrenceKeys(mine)
            val match = mineKeys.indexOfFirst { it == key }
            if (match >= 0) return mine[match].text
        }
        return if (mine.size == parts.size && index in mine.indices) mine[index].text else null
    }

    /**
     * La traducción de cada parte de [parts]: por su marca y turno (① con ①, 1.º 가 con 1.º A, 2.º 가 con 2.º A)
     * o, sin marcas, por orden si son tantas como las oraciones. Si no se puede saber cuál va con cuál, vacía:
     * mejor sin traducción que con la de otra oración.
     */
    fun translations(parts: List<Part>, translation: String): List<String> {
        val t = split(translation)
        if (parts.size <= 1) return listOf(t.joinToString(" ") { it.text })
        val partKeys = occurrenceKeys(parts)
        val tKeys = occurrenceKeys(t)
        val byOccurrence = tKeys.zip(t).mapNotNull { (k, p) -> k?.let { it to p.text } }.toMap()
        if (partKeys.all { it != null && it in byOccurrence }) return partKeys.map { byOccurrence.getValue(it!!) }
        if (t.size == parts.size) return t.map { it.text }
        return parts.map { "" }
    }

    /** Empareja cada marca con su índice de aparición: `[A, B, A, B]` → `[(A,0), (B,0), (A,1), (B,1)]`. */
    private fun occurrenceKeys(parts: List<Part>): List<Pair<String, Int>?> {
        val seen = HashMap<String, Int>()
        return parts.map { p ->
            val m = p.mark ?: return@map null
            val n = seen.getOrDefault(m, 0)
            seen[m] = n + 1
            m to n
        }
    }

    private fun clean(s: String): String? = s.replace(LEAD, "").trim().takeIf { t -> t.any { it.isLetterOrDigit() } }

    /** ①, ❶, ➀, ➊, 1), (1) y 1. son «1»; 가: y A: son «A». */
    private fun key(mark: String): String {
        val m = mark.trim().trimEnd(':', '：').trim()
        val c = m.firstOrNull() ?: return m
        return when (c) {
            in '①'..'⑳' -> (c - '①' + 1).toString()
            in '❶'..'❿' -> (c - '❶' + 1).toString()
            in '➀'..'➉' -> (c - '➀' + 1).toString()
            in '➊'..'➓' -> (c - '➊' + 1).toString()
            in SPEAKERS -> ('A' + SPEAKERS.indexOf(c)).toString()
            else -> m.filter { it.isLetterOrDigit() }
        }
    }
}
