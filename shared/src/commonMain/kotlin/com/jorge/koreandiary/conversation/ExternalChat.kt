package com.jorge.koreandiary.conversation

import com.jorge.koreandiary.ai.CorrectionParser
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.PromptItem
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.extractJsonObject
import com.jorge.koreandiary.ai.invalidJson
import com.jorge.koreandiary.ai.optText
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Palabra o gramática que el estudiante produjo en una conversación externa (Gemini / ChatGPT). */
data class ExternalUsedItem(
    val form: String,
    /** sustantivo, verbo, adjetivo, adverbio, gramatica, otro. */
    val kind: String,
    val correct: Boolean,
    /** True si el estudiante preguntó cómo decirla o recibió pista antes de usarla (cuenta como HARD). */
    val helped: Boolean = false,
    /** Id del objetivo de repaso si coincidió con uno del prompt de inicio (w12, g3, sv4, sg2). */
    val itemRef: String? = null,
    val english: String = "",
    val meaningEs: String = "",
) {
    val isGrammar: Boolean get() = kind == "gramatica"
}

/**
 * Palabra o expresión que la IA dijo y el estudiante no entendió, o por la que preguntó sin llegar
 * a usarla en una oración propia.
 */
data class ExternalAskedItem(
    val form: String,
    val kind: String,
    val english: String = "",
    val meaningEs: String = "",
) {
    val isGrammar: Boolean get() = kind == "gramatica"
}

/** Por qué entra una oración de conversación externa como candidata para Anki. */
enum class ExternalSentenceReason(val code: String, val label: String, val defaultSelected: Boolean) {
    MISUNDERSTOOD("no_entendi", "Difícil de entender", true),
    CORRECTED("corregida", "Tu frase corregida", true),
    NATURAL("natural", "Más natural", false),
    ;

    companion object {
        fun fromCode(raw: String?): ExternalSentenceReason {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return when {
                clean == "corregida" || clean == "correccion" || clean == "corrección" || clean == "corrected" -> CORRECTED
                clean == "natural" || clean == "mas_natural" || clean == "más natural" -> NATURAL
                else -> MISUNDERSTOOD
            }
        }
    }
}

/** Punto gramatical destacado dentro de una oración de conversación externa. */
data class ExternalSentenceGrammar(val form: String, val note: String = "")

/** Palabra clave o desconocida dentro de una oración de conversación externa. */
data class ExternalSentenceWord(
    val form: String,
    val kind: String = "otro",
    val english: String = "",
    val meaningEs: String = "",
)

/** Una oración de la conversación externa propuesta para tarjeta `Maru Korean Sentence`. */
data class ExternalSentenceItem(
    val korean: String,
    val english: String = "",
    val reason: ExternalSentenceReason = ExternalSentenceReason.MISUNDERSTOOD,
    val note: String = "",
    val grammar: List<ExternalSentenceGrammar> = emptyList(),
    val words: List<ExternalSentenceWord> = emptyList(),
)

/** Resumen estructurado devuelto por un chat externo (Gemini, ChatGPT, Claude) al terminar una práctica. */
data class ExternalChatSummary(
    val topic: String = "",
    val durationMin: Int = 0,
    val comment: String = "",
    val used: List<ExternalUsedItem> = emptyList(),
    val asked: List<ExternalAskedItem> = emptyList(),
    val sentences: List<ExternalSentenceItem> = emptyList(),
) {
    val isEmpty: Boolean get() = used.isEmpty() && asked.isEmpty() && sentences.isEmpty()
}

/**
 * Prompts para practicar conversación en Gemini, ChatGPT o Claude (con tu suscripción) y luego
 * traer a KoreanDiary lo practicado, las dudas y las oraciones difíciles para Anki.
 */
object ExternalChatPrompts {

    /**
     * Prompt opcional para arrancar la charla con tu perfil, nivel y objetivos de repaso del día.
     * Sirve tanto para chat escrito como para copiar antes de pasar a modo voz en la app de la IA.
     */
    fun startPrompt(
        profile: String,
        level: String,
        standardLevel: Int,
        topic: String,
        diaryText: String?,
        targets: List<PromptItem>,
    ): String = buildString {
        val lvl = standardLevel.coerceIn(1, 6)
        appendLine("Actúa como mi compañero de conversación en coreano. Soy hispanohablante, nivel $level (≈ nivel $lvl de 6 del 국제 통용 한국어 표준 교육과정).")
        if (profile.isNotBlank()) appendLine("Sobre mí: ${profile.trim()}")
        appendLine(Prompts.SPANISH)
        appendLine()
        appendLine(
            """
            REGLAS DE LA CONVERSACIÓN:
            1. Habla en coreano natural a mi nivel (registro -어요), con turnos cortos (1–2 oraciones) y terminando con una pregunta para mantener la charla viva.
            2. Si escribo o digo algo en español (incluso en medio de una frase en coreano), es un pedido de ayuda, NUNCA parte de la conversación:
               - Si pregunto «¿cómo se dice …?»: dame la frase natural en coreano a mi nivel, despacio, pídeme repetirla (따라 해 보세요) y luego sigue la charla.
               - Si digo «no entendí» o pregunto qué significa una palabra: respóndeme brevemente en español (nunca expliques significados en coreano), repite tu frase más simple y sigue la charla.
            3. Correcciones:
               - Errores pequeños: repite mi idea de forma natural dentro de tu respuesta (recast), sin cortar el ritmo.
               - Errores importantes (cambia el sentido o suena muy raro): dame la versión natural y pídeme repetirla, como máximo una vez cada 3 turnos.
            4. No completes mis frases si solo estoy pensando. Si pido traducciones seguido, usa vocabulario un poco más simple.
            5. Al final de la sesión te pediré un resumen en JSON con lo que usé, lo que pregunté y las oraciones difíciles para llevarlas a mi app de estudio y a Anki.
            """.trimIndent()
        )
        appendLine()
        appendLine("TEMA: ${topic.trim().ifEmpty { "vida diaria (mi día, comida, trabajo, planes)" }}")
        if (!diaryText.isNullOrBlank()) {
            appendLine()
            appendLine("Hoy escribí esto en mi diario en coreano. Conversa conmigo sobre ello haciéndome preguntas de seguimiento (no corrijas el diario en sí):")
            appendLine(diaryText.trim().take(1500))
        }
        if (targets.isNotEmpty()) {
            appendLine()
            appendLine("OBJETIVOS DE REPASO (vocabulario y gramática que quiero practicar hoy; haz preguntas cuya respuesta natural los necesite, uno a la vez, solo si encajan con el tema; no los nombres ni me hagas un examen):")
            targets.forEach { appendLine("- ${it.ref}: ${it.label} (${it.kind})") }
        }
        appendLine()
        append("Empieza saludándome en coreano y haciéndome la primera pregunta sobre el tema.")
    }

    /**
     * Prompt para pegar al terminar CUALQUIER conversación (haya usado o no [startPrompt]).
     * Pide solo JSON limpio; KoreanDiary valida contra el diccionario y arma localmente las plantillas
     * de Maru (`Maru Korean Sentence` y `Maru Korean` v3).
     */
    fun summaryPrompt(
        level: String,
        standardLevel: Int,
        targets: List<PromptItem> = emptyList(),
    ): String = buildString {
        val lvl = standardLevel.coerceIn(1, 6)
        appendLine("Terminamos la práctica de conversación. Resume nuestra sesión para importarla a mi app de estudio (KoreanDiary) y a Anki.")
        appendLine("Nivel del estudiante: $level (≈ nivel $lvl de 6). Responde SOLO con un objeto JSON válido, sin texto extra ni bloques de código Markdown.")
        appendLine(Prompts.SPANISH)
        if (targets.isNotEmpty()) {
            appendLine()
            appendLine("OBJETIVOS DE LA SESIÓN (pon su \"id\" en \"usados\" solo si realmente coincide):")
            targets.forEach { appendLine("- ${it.ref} | ${it.label} | ${it.kind}") }
        }
        appendLine()
        appendLine(
            """
            INCLUYE EN EL JSON:
            1. "tema": título breve en español de lo que hablamos (máx. 6 palabras).
            2. "duracion_min": duración aproximada en minutos (número entero; 0 si no se sabe).
            3. "comentario": 2 o 3 frases en español sobre cómo me fue (fluidez, aciertos y qué practicar).
            4. "usados": palabras de contenido y estructuras gramaticales que YO produje en coreano (una vez cada una):
               - Palabras en forma de diccionario (먹었어요 → 먹다).
               - Gramática en notación estándar: terminaciones con guion (-어서, -느라고, -(으)ㄹ 것 같다); partículas sin guion (이라도, 처럼).
               - Omite lo básico: 이/가, 은/는, 을/를, 에, 의, 도, 와/과, -어요/아요, -습니다/ㅂ니다, -었-/았-.
               - "f": forma base o patrón.
               - "t": "n" (sustantivo), "v" (verbo), "a" (adjetivo), "adv" (adverbio), "g" (gramática) u "o" (otro).
               - "ok": true si la usé bien; false si me equivoqué o me la corregiste.
               - "ayuda": true si primero pregunté cómo decirla o me diste una pista antes de usarla; false si la produje solo.
               - "en": glosa corta en inglés (para tarjetas de Anki; "" si es gramática).
               - "es": glosa corta en español; de una palabra, lo que significa como la usé, con 2 o 3 sinónimos separados por comas (no sus otros significados).
               - "id": id de los objetivos si coincide; si no, null.
               - ${Prompts.USED_CORRECT_FORM}
            5. "consultadas": palabras o expresiones que TÚ dijiste y yo NO entendí / pregunté qué significaban, o que pregunté cómo decir pero NO llegué a usar en una oración propia. No repitas las que ya estén en "usados". Cada una: "f", "t", "en", "es" (lo que significa como salió en la conversación, igual que en "usados").
            6. "oraciones": hasta 12 oraciones clave de la conversación para tarjetas de Anki:
               - "no_entendi": oraciones que dijiste y me costó entender o tenían palabras/expresiones nuevas para mí.
               - "corregida": versiones ya corregidas de oraciones donde cometí un error importante.
               - "natural": versiones más naturales de algo que dije bien pero sonó forzado.
               Cada oración lleva:
               - "k": la oración completa en coreano natural (sin etiquetas ni prefijos).
               - "en": traducción natural al inglés (para Anki).
               - "motivo": "no_entendi", "corregida" o "natural".
               - "nota": 1 frase breve en español (qué palabra costó, qué había dicho originalmente o por qué suena más natural).
               - "gramatica": 0 a 3 puntos gramaticales clave de esa oración: [{"f": "-느라고", "nota": "por estar haciendo algo"}].
               - "palabras": palabras clave o desconocidas que aparecen en esa oración (forma de diccionario): [{"f": "미루다", "t": "v", "en": "to postpone", "es": "postergar, aplazar"}]. "es": ${Prompts.MEANING_THERE} "en": lo mismo en inglés, corto.

            FORMATO EXACTO:
            {
              "tema": "Planes de fin de semana",
              "duracion_min": 10,
              "comentario": "...",
              "usados": [
                {"f": "약속", "t": "n", "ok": true, "ayuda": false, "en": "appointment; plan", "es": "cita, compromiso", "id": null},
                {"f": "-느라고", "t": "g", "ok": false, "ayuda": false, "en": "", "es": "por estar haciendo", "id": null}
              ],
              "consultadas": [
                {"f": "미루다", "t": "v", "en": "to postpone", "es": "postergar, aplazar"}
              ],
              "oraciones": [
                {
                  "k": "일이 밀려서 약속을 다음 주로 미뤘어요.",
                  "en": "Work piled up, so I postponed my plans to next week.",
                  "motivo": "no_entendi",
                  "nota": "Preguntaste por 밀리다 (acumularse) y 미루다 (postergar).",
                  "gramatica": [{"f": "-아서/어서", "nota": "causa o motivo"}],
                  "palabras": [
                    {"f": "밀리다", "t": "v", "en": "to pile up", "es": "acumularse, amontonarse, atrasarse"},
                    {"f": "미루다", "t": "v", "en": "to postpone", "es": "postergar, aplazar"}
                  ]
                }
              ]
            }
            """.trimIndent()
        )
    }
}

/** Lee y serializa el JSON de resumen de una conversación externa. */
object ExternalChatParser {
    private val ITEM_REF = Regex("^(w|g|sv|sg)\\d+$")

    fun parse(raw: String): ExternalChatSummary {
        val json = try {
            JSONObject(extractJsonObject(raw))
        } catch (e: JSONException) {
            throw invalidJson(e)
        }
        val summary = decode(json)
        if (summary.isEmpty) {
            throw ParseException("El JSON no trae palabras usadas, consultadas ni oraciones.")
        }
        return summary
    }

    fun decode(json: JSONObject): ExternalChatSummary {
        val topic = json.clean("tema") ?: json.clean("topic").orEmpty()
        val durationMin = json.optInt("duracion_min", json.optInt("durationMin", 0)).coerceAtLeast(0)
        val comment = json.clean("comentario") ?: json.clean("comment").orEmpty()

        val usedRaw = parseUsed(json.optJSONArray("usados") ?: json.optJSONArray("used"))
        // Si la IA repite el mismo ítem en "usados", fusionamos conservando fallo > ayuda > bien y completando glosas.
        val mergedUsed = linkedMapOf<Pair<String, Boolean>, ExternalUsedItem>()
        for (item in usedRaw) {
            val key = item.form.trim() to item.isGrammar
            val prev = mergedUsed[key]
            mergedUsed[key] = if (prev == null) {
                item
            } else {
                prev.copy(
                    kind = if (prev.kind == "otro" && item.kind != "otro") item.kind else prev.kind,
                    correct = prev.correct && item.correct,
                    helped = prev.helped || item.helped,
                    itemRef = prev.itemRef ?: item.itemRef,
                    english = prev.english.ifEmpty { item.english },
                    meaningEs = prev.meaningEs.ifEmpty { item.meaningEs },
                )
            }
        }
        val used = mergedUsed.values.toList()
        val usedKeys = mergedUsed.keys.toSet()

        val askedArr = json.optJSONArray("consultadas")
            ?: json.optJSONArray("desconocidas")
            ?: json.optJSONArray("preguntas")
            ?: json.optJSONArray("asked")
        val asked = parseAsked(askedArr)
            .distinctBy { it.form.trim() to it.isGrammar }
            .filterNot { (it.form.trim() to it.isGrammar) in usedKeys }

        val sentences = parseSentences(json.optJSONArray("oraciones") ?: json.optJSONArray("sentences"))
            .distinctBy { it.korean.trim() }

        return ExternalChatSummary(
            topic = topic,
            durationMin = durationMin,
            comment = comment,
            used = used,
            asked = asked,
            sentences = sentences,
        )
    }

    fun encode(summary: ExternalChatSummary): JSONObject = JSONObject()
        .put("tema", summary.topic)
        .put("duracion_min", summary.durationMin)
        .put("comentario", summary.comment)
        .put(
            "usados",
            JSONArray().apply {
                summary.used.forEach { u ->
                    put(
                        JSONObject()
                            .put("f", u.form)
                            .put("t", u.kind)
                            .put("ok", u.correct)
                            .put("ayuda", u.helped)
                            .put("en", u.english)
                            .put("es", u.meaningEs)
                            .apply { if (u.itemRef != null) put("id", u.itemRef) }
                    )
                }
            },
        )
        .put(
            "consultadas",
            JSONArray().apply {
                summary.asked.forEach { a ->
                    put(
                        JSONObject()
                            .put("f", a.form)
                            .put("t", a.kind)
                            .put("en", a.english)
                            .put("es", a.meaningEs)
                    )
                }
            },
        )
        .put(
            "oraciones",
            JSONArray().apply {
                summary.sentences.forEach { s ->
                    put(
                        JSONObject()
                            .put("k", s.korean)
                            .put("en", s.english)
                            .put("motivo", s.reason.code)
                            .put("nota", s.note)
                            .put(
                                "gramatica",
                                JSONArray().apply {
                                    s.grammar.forEach { g ->
                                        put(JSONObject().put("f", g.form).put("nota", g.note))
                                    }
                                },
                            )
                            .put(
                                "palabras",
                                JSONArray().apply {
                                    s.words.forEach { w ->
                                        put(
                                            JSONObject()
                                                .put("f", w.form)
                                                .put("t", w.kind)
                                                .put("en", w.english)
                                                .put("es", w.meaningEs)
                                        )
                                    }
                                },
                            )
                    )
                }
            },
        )

    private fun parseUsed(arr: JSONArray?): List<ExternalUsedItem> {
        if (arr == null) return emptyList()
        val out = ArrayList<ExternalUsedItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val form = o.clean("f") ?: o.clean("forma_base") ?: o.clean("word") ?: continue
            val ref = o.clean("id")?.takeIf { ITEM_REF.matches(it) }
            val ok = when {
                o.has("ok") -> o.optBoolean("ok", true)
                else -> o.clean("resultado")?.lowercase() != "incorrecto"
            }
            val helped = o.optBoolean("ayuda", o.optBoolean("helped", o.optBoolean("pista", false)))
            val kind = CorrectionParser.normalizeKind(o.clean("t") ?: o.clean("tipo"), form)
            val en = o.clean("en") ?: o.clean("english").orEmpty()
            val es = o.clean("es") ?: o.clean("s") ?: o.clean("significado").orEmpty()
            out += ExternalUsedItem(
                form = form,
                kind = kind,
                correct = ok,
                helped = helped,
                itemRef = ref,
                english = en,
                meaningEs = es,
            )
        }
        return out
    }

    private fun parseAsked(arr: JSONArray?): List<ExternalAskedItem> {
        if (arr == null) return emptyList()
        val out = ArrayList<ExternalAskedItem>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) ?: continue
            when (item) {
                is String -> {
                    val form = item.trim()
                    if (form.isNotEmpty()) {
                        out += ExternalAskedItem(form = form, kind = CorrectionParser.normalizeKind(null, form))
                    }
                }
                is JSONObject -> {
                    val form = item.clean("f") ?: item.clean("forma_base") ?: item.clean("word") ?: continue
                    val kind = CorrectionParser.normalizeKind(item.clean("t") ?: item.clean("tipo"), form)
                    val en = item.clean("en") ?: item.clean("english").orEmpty()
                    val es = item.clean("es") ?: item.clean("s") ?: item.clean("significado").orEmpty()
                    out += ExternalAskedItem(form = form, kind = kind, english = en, meaningEs = es)
                }
            }
        }
        return out
    }

    private fun parseSentences(arr: JSONArray?): List<ExternalSentenceItem> {
        if (arr == null) return emptyList()
        val out = ArrayList<ExternalSentenceItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val korean = o.clean("k") ?: o.clean("oracion") ?: o.clean("sentence") ?: continue
            val english = o.clean("en") ?: o.clean("tr") ?: o.clean("translation").orEmpty()
            val reason = ExternalSentenceReason.fromCode(o.clean("motivo") ?: o.clean("tipo") ?: o.clean("reason"))
            val note = o.clean("nota") ?: o.clean("explicacion") ?: o.clean("note").orEmpty()
            val grammar = parseSentenceGrammar(o.optJSONArray("gramatica") ?: o.optJSONArray("grammar"))
            val words = parseSentenceWords(o.optJSONArray("palabras") ?: o.optJSONArray("words"))
            out += ExternalSentenceItem(
                korean = korean,
                english = english,
                reason = reason,
                note = note,
                grammar = grammar,
                words = words,
            )
        }
        return out
    }

    private fun parseSentenceGrammar(arr: JSONArray?): List<ExternalSentenceGrammar> {
        if (arr == null) return emptyList()
        val out = ArrayList<ExternalSentenceGrammar>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) ?: continue
            when (item) {
                is String -> item.trim().takeIf { it.isNotEmpty() }?.let { out += ExternalSentenceGrammar(it) }
                is JSONObject -> {
                    val form = item.clean("f") ?: item.clean("g") ?: item.clean("patron") ?: item.clean("form") ?: continue
                    val note = item.clean("nota") ?: item.clean("es") ?: item.clean("s") ?: item.clean("uso").orEmpty()
                    out += ExternalSentenceGrammar(form, note)
                }
            }
        }
        return out.distinctBy { it.form }
    }

    private fun parseSentenceWords(arr: JSONArray?): List<ExternalSentenceWord> {
        if (arr == null) return emptyList()
        val out = ArrayList<ExternalSentenceWord>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) ?: continue
            when (item) {
                is String -> item.trim().takeIf { it.isNotEmpty() }?.let {
                    out += ExternalSentenceWord(form = it, kind = CorrectionParser.normalizeKind(null, it))
                }
                is JSONObject -> {
                    val form = item.clean("f") ?: item.clean("word") ?: item.clean("forma_base") ?: continue
                    val kind = CorrectionParser.normalizeKind(item.clean("t") ?: item.clean("tipo"), form)
                    val en = item.clean("en") ?: item.clean("english").orEmpty()
                    val es = item.clean("es") ?: item.clean("s") ?: item.clean("significado").orEmpty()
                    out += ExternalSentenceWord(form = form, kind = kind, english = en, meaningEs = es)
                }
            }
        }
        return out.distinctBy { it.form }
    }

    private fun JSONObject.clean(key: String): String? =
        optText(key)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
}
