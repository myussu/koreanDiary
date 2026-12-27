package com.jorge.koreandiary.ai

import com.jorge.koreandiary.scene.MoodReading
import com.jorge.koreandiary.scene.SceneDictionary
import com.jorge.koreandiary.scene.SceneMoods
import com.jorge.koreandiary.scene.art.CustomDrawing
import com.jorge.koreandiary.scene.art.NewSceneThing
import org.json.JSONArray
import org.json.JSONObject

class ParseException(message: String) : Exception(message)

/**
 * Saca el primer objeto JSON balanceado de un texto (tolera ```json, texto antes o después y las barras
 * de Markdown, ver [withoutMarkdownEscapes]).
 */
internal fun extractJsonObject(pasted: String): String {
    // El ejemplo de formato del prompt es un JSON que se entiende: pegarlo por error contaría como si lo hubieras hecho tú.
    if (Prompts.ONLY_JSON in pasted) throw ParseException("Eso es el prompt, no la respuesta. Copia lo que contestó el chat y pégalo aquí.")
    val raw = withoutMarkdownEscapes(pasted)
    val start = raw.indexOf('{')
    if (start < 0) throw ParseException("No se encontró ningún objeto JSON en la respuesta.")
    var depth = 0
    var inString = false
    var escaped = false
    for (i in start until raw.length) {
        val c = raw[i]
        if (inString) {
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> inString = false
            }
            continue
        }
        when (c) {
            '"' -> inString = true
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) return raw.substring(start, i + 1)
            }
        }
    }
    throw ParseException("El JSON está incompleto: falta cerrar llaves.")
}

/**
 * Un chat que muestra el JSON como texto con formato (Markdown) y no en un bloque de código lo copia con
 * una barra delante de algunos signos: `\[`, `\]`, `\_`, `\*`… JSON no las admite y no se podía leer
 * (pedido por Jorge el 2026-11-30: una lista de otra IA para «Importar» fallaba en el carácter 14, el
 * primer `\[`). Se quitan esas barras, dentro y fuera de los textos. Lo que JSON sí escapa (`\"`, `\\`,
 * `\/`, `\n`, `\u00e9`…) queda igual, así que un JSON válido sale idéntico.
 */
internal fun withoutMarkdownEscapes(text: String): String {
    if ('\\' !in text) return text
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val next = text.getOrNull(i + 1)
        if (c == '\\' && next != null) {
            when (next) {
                // Escapes de JSON (y \' que acepta org.json): van de a dos, así «\\[» sigue siendo una barra y un corchete.
                in JSON_ESCAPES -> {
                    out.append(c).append(next)
                    i += 2
                    continue
                }
                in MARKDOWN_ESCAPED -> {
                    out.append(next)
                    i += 2
                    continue
                }
            }
        }
        out.append(c)
        i++
    }
    return out.toString()
}

private const val JSON_ESCAPES = "\"\\/bfnrtu'"

/** Los signos que Markdown escapa con una barra (CommonMark), menos los que JSON también escapa. */
private const val MARKDOWN_ESCAPED = "!#$%&()*+,-.:;<=>?@[]^_`{|}~"

/**
 * «JSON inválido: …» con lo que dijo org.json, sin el texto entero que el de Android pega al final (en el
 * celular el aviso tapaba la pantalla) y con un trozo de dónde falló.
 */
internal fun invalidJson(e: Exception): ParseException {
    val message = e.message.orEmpty()
    val android = Regex("^(.*?) at character (\\d+) of (.*)$", RegexOption.DOT_MATCHES_ALL).find(message)
    val detail = if (android == null) message.take(160) else {
        val (what, at, text) = android.destructured
        val p = at.toInt().coerceIn(0, text.length)
        val near = text.substring((p - 12).coerceAtLeast(0), (p + 12).coerceAtMost(text.length)).replace(Regex("\\s+"), " ").trim()
        "$what (carácter $at, cerca de «$near»)"
    }
    return ParseException("JSON inválido: $detail")
}

private fun JSONObject.str(key: String): String? =
    optText(key)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

private inline fun <T> JSONArray?.mapObjects(block: (JSONObject) -> T?): List<T> {
    if (this == null) return emptyList()
    val out = ArrayList<T>(length())
    for (i in 0 until length()) {
        val obj = optJSONObject(i) ?: continue
        block(obj)?.let { out += it }
    }
    return out
}

object CorrectionParser {
    fun parse(raw: String): CorrectionResponse {
        val json = try {
            JSONObject(extractJsonObject(raw))
        } catch (e: org.json.JSONException) {
            throw invalidJson(e)
        }
        val sentences = json.optJSONArray("oraciones").mapObjects { o ->
            val text = o.str("texto") ?: return@mapObjects null
            SentenceDto(o.optInt("n", 0), text, normalizeTense(o.str("tiempo")))
        }
        val corrections = json.optJSONArray("correcciones").mapObjects { o ->
            val original = o.str("original") ?: return@mapObjects null
            val suggestion = o.str("sugerencia") ?: return@mapObjects null
            CorrectionDto(
                sentence = o.optInt("oracion", 0),
                original = original,
                suggestion = suggestion,
                type = o.str("tipo") ?: "gramatica",
                explanation = o.str("explicacion") ?: "",
                itemRef = o.str("item_id")?.takeIf { ITEM_REF.matches(it) },
                repeats = o.optInt("repite", 0).coerceIn(0, 99).let { if (it == 1) 0 else it },
            )
        }
        val used = parseUsedItems(json.optJSONArray("usados"))
        // Formato anterior: palabras nuevas aparte.
        val legacyNew = json.optJSONArray("nuevos").mapObjects { o ->
            val base = o.str("forma_base") ?: return@mapObjects null
            UsedItemDto(null, base, normalizeKind(o.str("tipo"), base), true, o.str("significado"))
        }
        val improvements = json.optJSONArray("mejoras").mapObjects { o ->
            val structure = o.str("estructura") ?: return@mapObjects null
            ImprovementDto(o.optInt("oracion", 0), structure, o.str("ejemplo") ?: "", o.str("explicacion") ?: "")
        }.take(2)
        val notes = json.optJSONArray("notas").mapObjects { o ->
            val original = o.str("original") ?: return@mapObjects null
            val suggestion = o.str("sugerencia") ?: return@mapObjects null
            MeaningNoteDto(o.optInt("oracion", 0), original, suggestion, o.str("explicacion") ?: "")
        }.take(3)
        // Correcto pero más natural: solo si de verdad cambia algo y no es una de las correcciones.
        val corrected = corrections.map { it.sentence }.toSet()
        val naturals = json.optJSONArray("natural").mapObjects { o ->
            val original = o.str("original") ?: return@mapObjects null
            val suggestion = o.str("sugerencia") ?: return@mapObjects null
            val n = o.optInt("oracion", 0)
            if (n in corrected || sameSentence(original, suggestion)) return@mapObjects null
            NaturalDto(n, original, suggestion, o.str("explicacion") ?: "")
        }.distinctBy { it.sentence }.take(3)
        val allUsed = mergeUsed(used + legacyNew)
        if (sentences.isEmpty() && corrections.isEmpty() && allUsed.isEmpty()) {
            throw ParseException("La respuesta no tiene oraciones, correcciones ni ítems usados.")
        }
        return CorrectionResponse(
            sentences, corrections, allUsed, improvements, notes,
            sceneElements(json.optJSONArray("escena")), sceneMood(json.opt("tono")),
            json.str("imagen")?.take(600).orEmpty(),
            sceneNew(json.optJSONArray("nuevos")),
            naturals = naturals,
        )
    }

    /** Sin espacios ni puntuación: «más natural» que solo cambia un punto no cuenta. */
    private fun sameSentence(a: String, b: String): Boolean =
        a.filter { it.isLetterOrDigit() } == b.filter { it.isLetterOrDigit() }

    /** Lista "usados" (formato compacto f/t/ok o el anterior forma_base/resultado). La comparte el workbook. */
    internal fun parseUsedItems(arr: JSONArray?): List<UsedItemDto> = arr.mapObjects { o ->
        val ref = o.str("id")?.takeIf { ITEM_REF.matches(it) }
        val form = o.str("f") ?: o.str("forma_base") ?: return@mapObjects null
        val ok = when {
            o.has("ok") -> o.optBoolean("ok", true)
            else -> o.str("resultado")?.lowercase() != "incorrecto"
        }
        UsedItemDto(ref, form, normalizeKind(o.str("t") ?: o.str("tipo"), form), ok, o.str("significado") ?: o.str("s"))
    }

    /**
     * Cada cosa una sola vez. Si la IA la repite, una bien y otra mal, vale el fallo: antes ganaba la
     * primera y un error podía contar como acierto en el repaso. [key]: qué cuenta como repetido. Lo que
     * viene escrito de otra forma o con el id solo en una de las dos se junta al calificar, cuando ya se
     * sabe qué ítem es (`StudyRepository.registerUsage`).
     */
    internal fun mergeUsed(
        items: List<UsedItemDto>,
        key: (UsedItemDto) -> Any? = { Triple(it.itemRef, it.kind, it.form) },
    ): List<UsedItemDto> = items.groupBy(key).values.map { same ->
        same.first().copy(correct = same.all { it.correct }, meaning = same.firstNotNullOfOrNull { it.meaning })
    }

    private val ITEM_REF = Regex("^(w|g|sv|sg)\\d+$")

    /** Acepta las claves cortas (n, v, a, adv, g, o) y los nombres largos. */
    internal fun normalizeKind(t: String?, form: String): String = when (t?.lowercase()?.trim()) {
        "n", "sustantivo", "noun" -> "sustantivo"
        "v", "verbo", "verb" -> "verbo"
        "a", "adj", "adjetivo", "adjective" -> "adjetivo"
        "adv", "adverbio", "adverb" -> "adverbio"
        "g", "gramatica", "gramática", "grammar" -> "gramatica"
        "o", "otro", "other" -> "otro"
        // Sin tipo: si empieza con guion es una terminación.
        else -> if (form.trimStart().startsWith("-")) "gramatica" else "otro"
    }

    private fun normalizeTense(t: String?): String = when (t?.lowercase()) {
        "pasado", "past" -> "pasado"
        "futuro", "future" -> "futuro"
        else -> "presente"
    }
}

/** Explicaciones de sugerencias: la respuesta de la IA y la caché usan el mismo formato. */
object ExplainParser {
    fun parse(raw: String): List<ItemExplanation> {
        val json = try {
            JSONObject(extractJsonObject(raw))
        } catch (e: org.json.JSONException) {
            throw invalidJson(e)
        }
        // Los enlaces los pone la app: uno que escriba la IA puede no existir.
        val items = json.optJSONArray("items").mapObjects { fromJson(it)?.copy(sources = emptyList()) }
        if (items.isEmpty()) throw ParseException("La respuesta no trae explicaciones.")
        return items
    }

    /** La de «Buscar con IA»: con los enlaces de las [pages] que la IA dice que usó, por su número. */
    fun parseWeb(raw: String, pages: List<WebSource>): ItemExplanation {
        val item = parse(raw).first()
        val used = JSONObject(extractJsonObject(raw)).optJSONArray("items")?.optJSONObject(0)?.optJSONArray("fuentes")
        val numbers = (0 until (used?.length() ?: 0)).map { used!!.optInt(it) }.toSet()
        return item.copy(sources = pages.filterIndexed { i, _ -> i + 1 in numbers })
    }

    fun fromJson(o: JSONObject): ItemExplanation? {
        val form = o.str("f") ?: return null
        val meaning = o.str("s") ?: return null
        val examples = o.optJSONArray("ej").mapObjects { e ->
            e.str("ko")?.let { ExampleSentence(it, e.str("en")) }
        }
        val variants = o.optJSONArray("v")
        return ItemExplanation(
            form, meaning, o.str("u"), o.str("c"), examples,
            structure = o.str("p"),
            caution = o.str("o"),
            variants = (0 until (variants?.length() ?: 0)).mapNotNull { variants?.optText(it)?.trim()?.takeIf(String::isNotEmpty) }.distinct(),
            sources = o.optJSONArray("web").mapObjects { w ->
                w.str("url")?.takeIf { it.startsWith("https://") }?.let { WebSource(w.str("t") ?: it, it) }
            },
        )
    }

    fun toJson(item: ItemExplanation): JSONObject = JSONObject()
        .put("f", item.form)
        .put("s", item.meaning)
        .put("u", item.usage ?: JSONObject.NULL)
        .put("c", item.conjugation ?: JSONObject.NULL)
        .put("p", item.structure ?: JSONObject.NULL)
        .put("ej", JSONArray().apply {
            item.examples.forEach { put(JSONObject().put("ko", it.korean).put("en", it.english ?: JSONObject.NULL)) }
        })
        .apply {
            item.caution?.let { put("o", it) }
            if (item.variants.isNotEmpty()) put("v", JSONArray(item.variants))
            if (item.sources.isNotEmpty()) put("web", JSONArray(item.sources.map { JSONObject().put("t", it.title).put("url", it.url) }))
        }
}

/**
 * El tono que devolvió la IA: `{"id": "love", "n": 2}` o solo el id. Null si es neutro (null), si el
 * id no está en `SceneMoods` o si no vino.
 */
internal fun sceneMood(value: Any?): MoodReading? = when (value) {
    is JSONObject -> value.str("id")?.let { SceneMoods.reading(it, value.optInt("n", 2)) }
    is String -> SceneMoods.reading(value, 2)
    else -> null
}

/**
 * Ids de la escena viva que devolvió la IA: los de la app y los de dibujos nuevos (la app ignora
 * después los que ya no existan), sin repetir.
 */
internal fun sceneElements(arr: JSONArray?): List<String> {
    if (arr == null) return emptyList()
    return (0 until arr.length()).mapNotNull { arr.optText(it)?.trim()?.lowercase() }
        .filter { SceneDictionary.element(it) != null || CustomDrawing.isCustomId(it) }
        .distinct()
}

/** Lo nuevo de la escena: sustantivo en hangul y nombre en español, como máximo 2, sin repetir. */
internal fun sceneNew(arr: JSONArray?): List<NewSceneThing> {
    if (arr == null) return emptyList()
    val hangul = Regex("^[\\p{IsHangul}]{1,8}$")
    return (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val ko = o.str("ko") ?: return@mapNotNull null
        val es = o.str("es")?.take(40).orEmpty()
        if (!hangul.matches(ko) || SceneDictionary.detect(ko).isNotEmpty()) null else NewSceneThing(ko, es.ifEmpty { ko })
    }.distinctBy { it.ko }.take(2)
}

object HowToSayParser {
    fun parse(raw: String): HowToSayResponse {
        val json = try {
            JSONObject(extractJsonObject(raw))
        } catch (e: org.json.JSONException) {
            throw invalidJson(e)
        }
        val mine = phrase(json.optJSONObject("tu")) ?: throw ParseException("La respuesta no trae la frase.")
        // Si "nat" es igual a "tu" (aunque la IA no haya puesto null), se muestra una sola.
        val natural = phrase(json.optJSONObject("nat"))?.takeUnless { same(it.text, mine.text) }
        val words = json.optJSONArray("w").mapObjects { o ->
            val f = o.str("f") ?: return@mapObjects null
            f to (o.str("s") ?: "")
        }
        return HowToSayResponse(mine, natural, json.str("nota") ?: "", words, hint = json.str("pista"), sceneElements = sceneElements(json.optJSONArray("esc")), sceneMood = sceneMood(json.opt("tono")))
    }

    private fun phrase(o: JSONObject?): HowToSayResponse.Phrase? {
        val text = o?.str("k") ?: return null
        val grammar = o.optJSONArray("g")?.let { arr -> (0 until arr.length()).mapNotNull { arr.optText(it)?.trim() } }
            ?.filter { it.isNotEmpty() && it != "null" } ?: emptyList()
        return HowToSayResponse.Phrase(text, grammar)
    }

    private fun same(a: String, b: String) =
        a.filter { it.isLetterOrDigit() } == b.filter { it.isLetterOrDigit() }
}

/** Respuesta de «Actualizar sugerencias»: solo códigos que estaban entre los candidatos, sin repetir. */
object SceneSuggestionsParser {
    fun parse(raw: String, allowed: Set<String>, max: Int = 8): List<String> {
        val json = try {
            JSONObject(extractJsonObject(raw))
        } catch (e: org.json.JSONException) {
            throw invalidJson(e)
        }
        val arr = json.optJSONArray("items") ?: return emptyList()
        return (0 until arr.length())
            .mapNotNull { arr.optText(it)?.trim() }
            .filter { it in allowed }
            .distinct()
            .take(max)
    }
}

/**
 * Respuesta de [Prompts.transcribeHandwriting]: líneas manuscritas transcritas literalmente.
 * Acepta `{"lineas": [...]}` (formato pedido), `{"texto": "..."}` o, si el modelo omitió el JSON
 * y respondió directamente con el texto coreano, las líneas tal cual (sin bloques de código).
 */
object HandwritingTranscriptionParser {
    fun parse(raw: String): String {
        val clean = withoutMarkdownEscapes(raw).trim()
        if (clean.isEmpty()) throw ParseException("La IA no devolvió texto.")
        if ('{' in clean) {
            val json = try {
                JSONObject(extractJsonObject(raw))
            } catch (e: org.json.JSONException) {
                throw invalidJson(e)
            }
            val lines = json.optJSONArray("lineas")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    arr.optText(i)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
                }
            }.orEmpty()
            if (lines.isNotEmpty()) return lines.joinToString("\n")
            val text = json.str("texto")?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.joinToString("\n")
            if (!text.isNullOrEmpty()) return text
            throw ParseException("No se encontró texto manuscrito en la imagen.")
        }
        val plain = clean
            .lines()
            .map { it.trim() }
            .filterNot { it.startsWith("```") }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        if (plain.isEmpty()) throw ParseException("No se encontró texto manuscrito en la imagen.")
        return plain
    }
}

object WorkbookParser {
    fun parseHints(raw: String): WorkbookHints {
        val json = parseObject(raw)
        val exercises = json.optJSONArray("ejercicios").mapObjects { o ->
            val n = o.str("n") ?: return@mapObjects null
            WorkbookExercise(
                number = n,
                ask = o.str("e") ?: "",
                hints = o.optJSONArray("p").mapObjects { h ->
                    val form = h.str("f") ?: return@mapObjects null
                    WorkbookHint(
                        form = form,
                        kind = hintKind(h.str("t"), form),
                        use = h.str("u") ?: "",
                        example = h.str("k") ?: "",
                        english = h.str("en") ?: "",
                    )
                },
                answer = o.str("r") ?: "",
                answerEnglish = o.str("rt") ?: "",
            )
        }
        val (vocab, extras) = parseVocab(json)
        val grammar = parseGrammar(json)
        // Una página de explicación (student book) puede no tener ejercicios: basta con su gramática o vocabulario.
        if (exercises.isEmpty() && grammar.isEmpty() && vocab.isEmpty()) throw ParseException("No se encontraron ejercicios ni gramática en la respuesta.")
        return WorkbookHints(exercises, vocab, grammar, unit(json.opt("unidad")), extras)
    }

    /** Los significados de [Prompts.wordMeaning], en inglés y en español; vacío el que no vino. */
    fun wordMeaning(raw: String): Pair<String, String> =
        runCatching { JSONObject(extractJsonObject(raw)).let { it.str("en").orEmpty() to it.str("es").orEmpty() } }.getOrDefault("" to "")

    fun parseReview(raw: String): WorkbookReview {
        val json = parseObject(raw)
        val items = parseReviewItems(json).map { it.first }
        val used = CorrectionParser.parseUsedItems(json.optJSONArray("usados"))
        if (items.isEmpty()) throw ParseException("No se encontraron respuestas para revisar en la foto.")
        return WorkbookReview(items, used)
    }

    /**
     * Lee la respuesta de [Prompts.workbookDirectReview] (página ya resuelta en 1 sola llamada):
     * construye [WorkbookReview] y un [WorkbookHints] sin pistas ni respuestas modelo, con el
     * vocabulario, la gramática impresa, la unidad y los encabezados de cada ejercicio revisado.
     * También lee la de [Prompts.workbookChatSummary] ([fromChat]), que además dice qué salió con ayuda.
     */
    fun parseDirectReview(raw: String, fromChat: Boolean = false): WorkbookDirectReview {
        val json = parseObject(raw)
        val parsedItems = parseReviewItems(json)
        val items = parsedItems.map { it.first }
        if (items.isEmpty()) {
            throw ParseException(
                if (fromChat) "El resumen no trae ningún ejercicio respondido. Pega lo que el chat contestó al prompt de resumen."
                else "No se encontraron respuestas para revisar en la foto."
            )
        }
        val exercises = parsedItems.map { (item, ask) ->
            WorkbookExercise(number = item.number, ask = ask, hints = emptyList(), answer = "")
        }
        val (vocab, extras) = parseVocab(json)
        val grammar = parseGrammar(json)
        val used = CorrectionParser.parseUsedItems(json.optJSONArray("usados"))
        val helpedForms = json.optJSONArray("usados").mapObjects { o -> o.str("f")?.takeIf { isTrue(o.opt("ayuda")) } }.toSet()
        return WorkbookDirectReview(
            hints = WorkbookHints(exercises, vocab, grammar, unit(json.opt("unidad")), extras),
            review = WorkbookReview(items, used),
            helped = used.indices.filter { used[it].form in helpedForms }.toSet(),
        )
    }

    private fun parseVocab(json: JSONObject): Pair<List<UsedItemDto>, Map<String, WorkbookVocabExtra>> {
        val vocabObjects = json.optJSONArray("vocab").mapObjects { o -> o.str("f")?.let { f -> f to o } }
        val vocab = vocabObjects.map { (f, o) -> UsedItemDto(null, f, CorrectionParser.normalizeKind(o.str("t"), f), true, o.str("s")) }
            .filterNot { it.isGrammar }
        // Para Anki: significado en inglés y la oración de la página. Las respuestas de antes no los traen.
        val extras = vocabObjects.associate { (f, o) -> f to WorkbookVocabExtra(o.str("en"), o.str("o"), o.str("ot")) }
            .filterValues { it.english != null || it.sentence != null }
        return vocab to extras
    }

    private fun parseGrammar(json: JSONObject): List<WorkbookGrammar> =
        json.optJSONArray("gram").mapObjects { o ->
            val f = o.str("f") ?: return@mapObjects null
            WorkbookGrammar(form = f, meaning = o.str("s"), focus = isTrue(o.opt("foco")), where = o.str("d"))
        }.distinctBy { it.form }

    private fun parseReviewItems(json: JSONObject): List<Pair<WorkbookReviewItem, String>> =
        json.optJSONArray("rev").mapObjects { o ->
            val n = o.str("n") ?: return@mapObjects null
            WorkbookReviewItem(
                number = n,
                written = o.str("w") ?: "",
                status = when (o.str("s")?.lowercase()) {
                    "ok" -> ReviewStatus.OK
                    "nat" -> ReviewStatus.NATURAL
                    else -> ReviewStatus.FIX
                },
                corrected = o.str("c"),
                natural = o.str("nat"),
                explanation = o.str("x") ?: "",
                translation = o.str("tr") ?: "",
                fullSentence = o.str("o") ?: "",
            ) to (o.str("e") ?: "")
        }

    private fun parseObject(raw: String): JSONObject = try {
        JSONObject(extractJsonObject(raw))
    } catch (e: org.json.JSONException) {
        throw invalidJson(e)
    }

    /** true, "true", "sí" o 1. */
    private fun isTrue(v: Any?): Boolean = when (v) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> v.trim().lowercase() in setOf("true", "si", "sí", "1")
        else -> false
    }

    /** 5, "5", "5과" o "Unit 5" → 5. */
    private fun unit(v: Any?): Int? = when (v) {
        is Number -> v.toInt()
        is String -> Regex("\\d+").find(v)?.value?.toIntOrNull()
        else -> null
    }?.takeIf { it in 1..99 }

    private fun hintKind(t: String?, form: String): String = when (t?.lowercase()?.trim()) {
        "c", "conector" -> "conector"
        "x", "expresion", "expresión" -> "expresión"
        else -> CorrectionParser.normalizeKind(t, form)
    }
}

object ImportParser {
    fun parse(raw: String): ImportPayload {
        val json = try {
            JSONObject(extractJsonObject(raw))
        } catch (e: org.json.JSONException) {
            throw invalidJson(e)
        }
        val words = json.optJSONArray("palabras").mapObjects { o ->
            val base = o.str("forma_base") ?: return@mapObjects null
            ImportWord(
                baseForm = base,
                type = o.str("tipo") ?: "otro",
                irregular = o.str("irregular"),
                level = o.str("nivel") ?: "desconocido",
                meaning = o.str("significado"),
            )
        }
        val grammar = json.optJSONArray("gramatica").mapObjects { o ->
            val pattern = o.str("patron") ?: return@mapObjects null
            val variants = o.optJSONArray("variantes").mapObjects { v -> v.str("forma") }
            val appliesTo = o.optJSONArray("variantes").mapObjects { v -> v.str("aplica_a") }
                .flatMap { it.split('|', '/', ',') }.map { it.trim().uppercase() }
                .filter { it in setOf("A", "V", "N") }.distinct().joinToString("")
            ImportGrammar(
                unit = if (o.isNull("unidad")) null else o.optInt("unidad").takeIf { it > 0 },
                level = o.str("nivel") ?: "base",
                pattern = pattern,
                variants = variants.ifEmpty { listOf(pattern) },
                appliesTo = appliesTo.ifEmpty { GrammarTxtParser.appliesTo(pattern) },
                meaning = o.str("significado"),
                example = o.str("ejemplo"),
                tags = o.optJSONArray("etiquetas")?.let { arr -> (0 until arr.length()).mapNotNull { arr.optText(it)?.trim() } }
                    ?.filter { it.isNotEmpty() && it != "null" } ?: emptyList(),
            )
        }
        if (words.isEmpty() && grammar.isEmpty()) throw ParseException("No se encontraron palabras ni gramática.")
        return ImportPayload(words, grammar)
    }
}

/**
 * Lee la lista de gramática en TXT sin IA, con el formato del libro:
 *   - **Unit 1:** A-다고 하다, V-ㄴ/는다고 하다 | V-아/어야겠다 | ...
 * La viñeta y las negritas son opcionales: `Unit 1: V-고 싶다 | A/V-(으)니까` (como lo describe la
 * pantalla de Importar) y `**Unit 1:** …` también valen. «Unidad» en vez de «Unit», igual.
 * Las viñetas del apéndice ("- N 대신") se importan con nivel "base".
 * La sección de irregulares se omite: son reglas para el corrector, no patrones para sugerir.
 */
object GrammarTxtParser {
    private val UNIT_LINE = Regex("""^\s*(?:[-*•]\s*)?\**\s*(?:Unit|Unidad)\s+(\d+)\s*:?\s*\**\s*:?\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val BULLET = Regex("""^\s*-\s+(.+)$""")

    fun parse(text: String, level: String): ImportPayload {
        val grammar = mutableListOf<ImportGrammar>()
        var inAppendix = false
        var inRules = false
        // El Bloc de notas guarda «UTF-8 con BOM»: esa marca invisible al inicio no es un espacio y
        // hacía que la primera línea («Unit 1: …») no se reconociera.
        for (line in text.removePrefix("\uFEFF").lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val lower = trimmed.lowercase()
            // Antes que los títulos: «**Unit 1:** …» empieza con ** y no es un título.
            val unitMatch = UNIT_LINE.find(trimmed)
            val unit = unitMatch?.groupValues?.get(1)?.toIntOrNull()
            if (unitMatch != null && unit != null) {
                // Un patrón siempre trae coreano: una línea «Unit 5:» sin nada no deja un «:» suelto.
                unitMatch.groupValues[2].split(" | ", "|").map { it.trim().trim('*').trim() }
                    .filter { piece -> piece.any { it in '\uAC00'..'\uD7A3' || it in '\u3131'..'\u3163' } }
                    .forEach { grammar += point(it, unit, level) }
                continue
            }
            if (trimmed.startsWith("#") || trimmed.startsWith("**")) {
                if ("appendix" in lower || "extension" in lower || "apéndice" in lower) inAppendix = true
                inRules = "irregular" in lower
                continue
            }
            if (inAppendix && !inRules) {
                BULLET.find(trimmed)?.let { grammar += point(it.groupValues[1].trim(), null, "base") }
            }
        }
        if (grammar.isEmpty()) throw ParseException("No se reconoció ninguna línea \"Unit N:\" ni viñetas del apéndice.")
        return ImportPayload(emptyList(), grammar.distinctBy { it.pattern })
    }

    private fun point(raw: String, unit: Int?, level: String): ImportGrammar {
        val variants = splitOutsideBrackets(raw)
        return ImportGrammar(
            unit = unit,
            level = level,
            pattern = raw,
            variants = variants,
            appliesTo = appliesTo(raw),
            meaning = null,
            example = null,
            tags = emptyList(),
        )
    }

    /** Divide por comas que no estén dentro de [] o (). "생각[계획, 예정]이다" queda entero. */
    fun splitOutsideBrackets(s: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        val current = StringBuilder()
        for (c in s) {
            when (c) {
                '[', '(' -> depth++
                ']', ')' -> depth = maxOf(0, depth - 1)
            }
            if (c == ',' && depth == 0) {
                out += current.toString().trim()
                current.clear()
            } else {
                current.append(c)
            }
        }
        if (current.isNotBlank()) out += current.toString().trim()
        return out.filter { it.isNotEmpty() }
    }

    fun appliesTo(pattern: String): String {
        val tags = linkedSetOf<Char>()
        Regex("""(?<![A-Za-z])(A/V|A|V|N)(?![A-Za-z/])""").findAll(pattern).forEach { m ->
            m.value.split('/').forEach { tags += it.first() }
        }
        return tags.joinToString("")
    }
}
