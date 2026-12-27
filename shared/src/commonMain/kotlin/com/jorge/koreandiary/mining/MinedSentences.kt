package com.jorge.koreandiary.mining

import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.extractJsonObject
import com.jorge.koreandiary.ai.optText
import com.jorge.koreandiary.anki.GrammarNote
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.dictionary.Hangul
import com.jorge.koreandiary.dictionary.KoreanDictionary
import com.jorge.koreandiary.dictionary.SentenceAnalyzer
import com.jorge.koreandiary.listen.SilenceSplitter
import com.jorge.koreandiary.listen.SpeechParts
import com.jorge.koreandiary.listen.WavFile
import com.jorge.koreandiary.workbook.SentenceParts
import org.json.JSONArray
import org.json.JSONObject

/** Un trozo de la grabación. */
data class ClipRange(val fromMs: Long, val toMs: Long) {
    val lengthMs: Long get() = toMs - fromMs

    /** Mueve las puntas, sin salirse de la grabación ni dejar menos de [MIN_MS]. */
    fun moved(from: Long = 0, to: Long = 0, total: Long): ClipRange {
        val end = (toMs + to).coerceIn(minOf(MIN_MS, total), total)
        val start = (fromMs + from).coerceIn(0, (end - MIN_MS).coerceAtLeast(0))
        return ClipRange(start, end.coerceAtLeast(minOf(start + MIN_MS, total)))
    }

    companion object {
        const val MIN_MS = 300L
    }
}

/**
 * Una oración leída por la IA de un texto, una foto o un audio (D-35). [english]: la traducción, que en las tarjetas de Maru va
 * en inglés. [words]: qué significa ahí cada palabra, en español. [warning]: posible error de la oración; se avisa y la
 * corriges tú. [from] y [to]: en un audio, sus trozos (desde 1).
 */
data class MinedSentence(
    val korean: String,
    val english: String,
    val grammar: List<GrammarNote> = emptyList(),
    val words: Map<String, String> = emptyMap(),
    val warning: String? = null,
    val from: Int = 0,
    val to: Int = 0,
)

object MiningPrompts {
    /** Un texto pegado: puede traer varias oraciones, la numeración del libro, un diálogo… */
    fun text(level: String, text: String): String = prompt(
        level,
        "Abajo está el TEXTO que escribió o pegó.",
        "copiada tal como está en el texto, sin corregirla, sin el número del ejercicio ni el nombre de quien habla.",
        after = "TEXTO:\n${text.trim()}",
    )

    /** Oraciones que ya eligió y a las que les falta lo demás: una respuesta por cada una, en orden. */
    fun complete(level: String, sentences: List<String>): String = prompt(
        level,
        "Abajo están las ORACIONES que eligió, numeradas. Devuelve exactamente ${sentences.size}, en el mismo orden, sin unir ni separar ninguna.",
        "copiada tal como está, sin corregirla y sin su número.",
        after = "ORACIONES:\n" + sentences.mapIndexed { i, s -> "${i + 1}) ${s.trim().replace('\n', ' ')}" }.joinToString("\n"),
    )

    fun photo(level: String, count: Int): String = prompt(
        level,
        if (count > 1) "Las $count imágenes, en orden, son fotos de algo en coreano." else "La imagen es una foto de algo en coreano.",
        "copiada tal como está en la foto, sin corregirla, sin el número del ejercicio ni el nombre de quien habla. " +
            "Pon solo oraciones enteras y legibles: salta las que tienen un espacio por llenar, las cortadas y las indicaciones del libro. No completes ni inventes nada.",
    )

    /** [count] trozos, cada uno después de su número entre corchetes. */
    fun audio(level: String, count: Int): String = prompt(
        level,
        "Vas a oír una grabación en coreano cortada en $count ${if (count == 1) "trozo" else "trozos"}, en orden; antes de cada uno va su número: [1], [2]…",
        "escrita como se dice en el audio, con ortografía y puntuación correctas. Escribe solo lo que se oye: si no entiendes una parte, salta esa oración. " +
            "Salta también la música, los números de ejercicio y las indicaciones («듣고 맞는 것을 고르세요»), y no pongas quién habla.",
        extra = listOf("- \"a\" y \"b\": en qué trozo empieza y en cuál termina la oración. Si cabe en uno, el mismo número en los dos. Si un trozo tiene dos oraciones, van por separado con el mismo número."),
        sample = ", \"a\": 1, \"b\": 1",
    )

    private fun prompt(
        level: String,
        what: String,
        korean: String,
        after: String = "",
        extra: List<String> = emptyList(),
        sample: String = "",
    ): String = buildString {
        appendLine("Un estudiante hispanohablante de coreano, de nivel $level, va a hacer tarjetas de Anki con oraciones sueltas. $what Responde SOLO con un objeto JSON válido, sin texto extra ni bloques de código.")
        appendLine(Prompts.SPANISH)
        appendLine()
        appendLine("En \"oraciones\", una por cada oración coreana, en orden:")
        appendLine("- \"ko\": la oración completa, $korean")
        extra.forEach(::appendLine)
        appendLine("- \"en\": su traducción al inglés, natural y fiel.")
        appendLine("- \"gramatica\": las gramáticas que vale la pena estudiar en esa oración, máximo 3; [] si no hay. \"f\": como en los libros (-(으)ㄹ수록, -느라고); \"s\": qué expresa ahí, en español, máximo 12 palabras.")
        appendLine("- \"palabras\": sus palabras con significado propio. \"f\": en forma de diccionario; \"s\": qué significa en esa oración, en español, de 1 a 4 palabras.")
        appendLine("- \"ojo\": si la oración parece tener un error, cuál y cómo sería, en español, 1 frase; si está bien, null. No la cambies en \"ko\".")
        appendLine()
        appendLine("Si no hay ninguna oración en coreano: {\"oraciones\": []}")
        appendLine()
        appendLine("FORMATO:")
        appendLine("{\"oraciones\": [{\"ko\": \"...\"$sample, \"en\": \"...\", \"gramatica\": [{\"f\": \"-느라고\", \"s\": \"...\"}], \"palabras\": [{\"f\": \"...\", \"s\": \"...\"}], \"ojo\": null}]}")
        if (after.isNotEmpty()) {
            appendLine()
            append(after)
        }
    }
}

object MiningParser {
    /** Las oraciones de la respuesta. [parts]: cuántos trozos de audio se mandaron; una sin trozo válido queda sin su audio. */
    fun parse(raw: String, parts: Int = 0): List<MinedSentence> {
        val json = try {
            JSONObject(extractJsonObject(raw))
        } catch (e: org.json.JSONException) {
            throw ParseException("La IA devolvió un JSON que no se entiende: ${e.message}")
        }
        val list = json.optJSONArray("oraciones") ?: throw ParseException("La respuesta no trae oraciones.")
        return objects(list).mapNotNull { o ->
            val korean = o.text("ko")?.replace(Regex("\\s+"), " ")?.takeIf { it.any(Hangul::isSyllable) } ?: return@mapNotNull null
            val from = o.optInt("a", 0)
            val to = o.optInt("b", from)
            val valid = from in 1..parts && to in from..parts
            MinedSentence(
                korean = korean,
                english = o.text("en").orEmpty(),
                grammar = objects(o.optJSONArray("gramatica")).mapNotNull { g -> g.text("f")?.let { GrammarNote(it, g.text("s").orEmpty()) } }.distinctBy { it.head },
                words = objects(o.optJSONArray("palabras")).mapNotNull { w -> w.text("f")?.let { f -> w.text("s")?.let { f to it } } }.toMap(),
                warning = o.text("ojo"),
                from = if (valid) from else 0,
                to = if (valid) to else 0,
            )
        }
    }

    private fun objects(list: JSONArray?): List<JSONObject> = (0 until (list?.length() ?: 0)).mapNotNull { list?.optJSONObject(it) }

    private fun JSONObject.text(key: String): String? = optText(key)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
}

object MinedCards {
    const val TAG = "diario::oracion"

    /** Las oraciones de un texto, sin IA: una por línea, parte numerada o turno de un diálogo, y cortadas en el punto. */
    fun split(text: String): List<String> =
        SentenceParts.sentences(text).flatMap { it.split(SENTENCE_END) }.map { it.trim() }.filter { s -> s.any(Hangul::isSyllable) }.distinct()

    private val SENTENCE_END = Regex("""(?<=[.!?…。])\s+(?=[가-힣"“‘'])""")

    fun card(
        sentence: String,
        english: String,
        grammar: List<GrammarNote>,
        words: Map<String, String>,
        source: String,
        month: String,
        dictionary: KoreanDictionary?,
        analyzer: SentenceAnalyzer?,
    ) = SentenceCard(
        sentence = sentence.trim(),
        translation = english.trim(),
        words = dictionary?.let { WorkbookCards.wordsOf(it, sentence.trim(), analyzer, words) }.orEmpty(),
        grammar = grammar,
        source = source.trim().ifEmpty { "KoreanDiary" },
        tags = MaruCards.tags(listOf(WorkbookCards.TAG, "sentence", TAG, "added::$month")),
    )

    /**
     * El trozo de cada oración. [parts]: los que se mandaron. Si varias comparten uno, se separan por sus pausas; si no se
     * distinguen, llevan todas el trozo entero y lo ajustas con «Inicio» y «Fin».
     */
    fun ranges(sentences: List<MinedSentence>, parts: List<SpeechParts.Part>, wav: WavFile): List<ClipRange?> {
        val out = arrayOfNulls<ClipRange>(sentences.size)
        var i = 0
        while (i < sentences.size) {
            val s = sentences[i]
            var end = i + 1
            while (end < sentences.size && sentences[end].from == s.from && sentences[end].to == s.to) end++
            if (s.from > 0) {
                val whole = ClipRange(parts[s.from - 1].fromMs, parts[s.to - 1].toMs)
                val group = sentences.subList(i, end)
                val cuts = if (group.size == 1) null else {
                    val audio = wav.slice(whole.fromMs, whole.toMs)
                    SilenceSplitter.atPauses(audio, group.map { g -> g.korean.count(Hangul::isSyllable).coerceAtLeast(1) })
                        ?.map { ClipRange(whole.fromMs + it.first / 2 * 1000L / audio.rate, whole.fromMs + (it.last + 1) / 2 * 1000L / audio.rate) }
                }
                for (k in i until end) out[k] = cuts?.get(k - i) ?: whole
            }
            i = end
        }
        return out.toList()
    }
}
