package com.jorge.koreandiary.ai

import com.jorge.koreandiary.dictionary.DictionaryExtras
import com.jorge.koreandiary.scene.MoodReading
import com.jorge.koreandiary.scene.art.NewSceneThing

/** Respuesta de corrección: el contrato entre la app y cualquier proveedor. */
data class CorrectionResponse(
    val sentences: List<SentenceDto>,
    val corrections: List<CorrectionDto>,
    /** Todo lo usado: palabras en forma de diccionario y gramática en notación estándar. */
    val used: List<UsedItemDto>,
    /** Estructuras de su nivel que encajarían mejor donde escribió algo demasiado básico. */
    val improvements: List<ImprovementDto> = emptyList(),
    /** Escenas: donde lo escrito no dice lo que quiso decir (no son errores). */
    val notes: List<MeaningNoteDto> = emptyList(),
    /** Escenas: elementos de la escena viva en la página (ids de `SceneDictionary`). */
    val sceneElements: List<String> = emptyList(),
    /** Escenas: el sentimiento de la página (`SceneMoods`); null si es neutra o no vino. */
    val sceneMood: MoodReading? = null,
    /** Escenas: cómo se ve, en inglés, para pintarla; "" si no vino. */
    val sceneImagePrompt: String = "",
    /** Escenas: lo que se ve y todavía no tiene dibujo (como máximo 2). */
    val sceneNew: List<NewSceneThing> = emptyList(),
    /**
     * Oraciones correctas que un coreano diría de otra forma (el tercer nivel de la revisión: bien,
     * corregir y correcto pero más natural). No son errores: no se reescriben ni frenan la racha.
     */
    val naturals: List<NaturalDto> = emptyList(),
)

/**
 * Correcto pero más natural: [original] es la oración (o la parte) tal como la escribió o la dijo;
 * [suggestion], la oración entera como la diría un coreano.
 */
data class NaturalDto(val sentence: Int, val original: String, val suggestion: String, val explanation: String)

/** Nota de sentido: [original] dice otra cosa que la idea; [suggestion] es cómo se diría lo que quería. */
data class MeaningNoteDto(val sentence: Int, val original: String, val suggestion: String, val explanation: String)

data class SentenceDto(val number: Int, val text: String, val tense: String)

data class CorrectionDto(
    val sentence: Int,
    val original: String,
    val suggestion: String,
    val type: String,
    val explanation: String,
    /** "w42", "g3" o null. */
    val itemRef: String?,
    /**
     * Cuántas veces cometió este mismo error en las últimas dos semanas, contando esta (la IA lo
     * compara con sus correcciones recientes). 0 si no se repite o no se le pasaron.
     */
    val repeats: Int = 0,
)

data class UsedItemDto(
    /** "w12", "g3", "sv465", "sg12" si coincide con un ítem de la lista; si no, null. */
    val itemRef: String?,
    /** Forma de diccionario ("자다") o gramática estándar ("-어서", "이라도"). */
    val form: String,
    /** sustantivo, verbo, adjetivo, adverbio, gramatica u otro. */
    val kind: String,
    val correct: Boolean,
    val meaning: String? = null,
) {
    val isGrammar get() = kind == "gramatica"
}

data class ImprovementDto(val sentence: Int, val structure: String, val example: String, val explanation: String)

/** Resultado del prompt de importación. */
data class ImportPayload(val words: List<ImportWord>, val grammar: List<ImportGrammar>)

data class ImportWord(
    val baseForm: String,
    val type: String,
    val irregular: String?,
    val level: String,
    val meaning: String?,
)

data class ImportGrammar(
    val unit: Int?,
    val level: String,
    val pattern: String,
    val variants: List<String>,
    val appliesTo: String,
    val meaning: String?,
    val example: String?,
    val tags: List<String>,
)

/** Ítem que se manda en el prompt: "w12 | 먹다 | verbo". */
data class PromptItem(val ref: String, val label: String, val kind: String)

/** Explicación de una sugerencia del diario: qué significa y cómo la usaría un coreano. */
data class ItemExplanation(
    val form: String,
    /** Significado en español. */
    val meaning: String,
    /** Cuándo y cómo se usa de forma natural (matiz, registro, con qué suele ir). */
    val usage: String?,
    /** Gramática: cómo se une a verbos y adjetivos. Palabras: conjugación si es irregular. */
    val conjugation: String?,
    val examples: List<ExampleSentence>,
    /**
     * De qué partes se forma: una palabra compuesta o derivada (꿈꾸다 = 꿈 «sueño» + 꾸다 «soñar»)
     * o cómo se arma una gramática. Null si no tiene partes o si la explicación es anterior.
     */
    val structure: String? = null,
    /**
     * Viene del 한국어기초사전 (no de la IA): [structure] es el origen (은 銀 + medal) y los ejemplos no
     * traen traducción. Las de la IA se muestran marcadas «Según la IA».
     */
    val fromDictionary: Boolean = false,
    /** Del diccionario: pronunciación, sinónimos y contrarios, mismo hanja y modismos. */
    val extras: DictionaryExtras? = null,
    /**
     * Del diccionario por partes (pedido por Jorge el 2026-12-01): tu libro junta palabras y una terminación
     * que el diccionario tiene por separado (하도 A/V-아서/어서 = 하도 + -아서/-어서). La IA explica además la
     * gramática entera, en [ai].
     */
    val pieces: Boolean = false,
    /** En una gramática del diccionario, la explicación de la IA que va debajo (marcada «Según la IA»). */
    val ai: ItemExplanation? = null,
    /**
     * Del diccionario, la expresión de la que sale la gramática de tu libro (-다가 보다 para «V-다 보면», D-34). Lo que
     * se explica es esa; el matiz de la tuya lo da la IA, en [ai].
     */
    val variantOf: String? = null,
    /** «Ojo»: el error típico o con qué se confunde. Solo de «Buscar con IA» (D-35), como los dos que siguen. */
    val caution: String? = null,
    /** Otras formas de escribir la misma gramática (-ㄹ수록 de -(으)ㄹ수록). */
    val variants: List<String> = emptyList(),
    /** Las páginas de las que sale la explicación: las leyó la app, no las recuerda la IA. */
    val sources: List<WebSource> = emptyList(),
) {
    /** El diccionario solo tiene las partes, o la expresión de la que sale: falta que la IA explique la gramática entera. */
    val awaitsAi: Boolean get() = (pieces || variantOf != null) && ai == null
}

data class ExampleSentence(val korean: String, val english: String?)

/** Una página de internet que se puede abrir. */
data class WebSource(val title: String, val url: String)

/** Respuesta de "¿Cómo digo esto?". */
data class HowToSayResponse(
    /** La frase con vocabulario y gramática hasta el nivel del estudiante. */
    val mine: Phrase,
    /** Cómo lo diría normalmente un coreano; null si coincide con [mine]. */
    val natural: Phrase?,
    val note: String,
    /** Palabras de contenido usadas (forma de diccionario → significado). */
    val words: List<Pair<String, String>>,
    /** Escenas: cómo unir las palabras sin dar la frase (la pista intermedia). */
    val hint: String? = null,
    /** Escenas: elementos de la escena viva en esta idea (ids de `SceneDictionary`). */
    val sceneElements: List<String> = emptyList(),
    /** Escenas: el sentimiento de esta idea (`SceneMoods`); null si es neutra o no vino. */
    val sceneMood: MoodReading? = null,
) {
    data class Phrase(val text: String, val grammar: List<String>)
}

/** Pistas para una página de workbook. */
data class WorkbookHints(
    val exercises: List<WorkbookExercise>,
    val vocab: List<UsedItemDto>,
    /** Todas las gramáticas impresas en la página; el estudiante elige cuáles van a su lista. */
    val grammar: List<WorkbookGrammar> = emptyList(),
    /** Número de unidad o lección si se ve en la página. */
    val unit: Int? = null,
    /** Para las tarjetas de Anki, por forma del vocabulario: su significado en inglés y una oración que la usa. */
    val vocabExtras: Map<String, WorkbookVocabExtra> = emptyMap(),
)

/**
 * Lo que una palabra impresa necesita para su tarjeta de Anki (formato de Maru): el significado en inglés y
 * la oración de la página donde aparece (si no aparece en ninguna, una corta de la IA), con su traducción al
 * inglés. El significado en español de esa oración va en [UsedItemDto.meaning] y elige el del diccionario (D-23).
 */
data class WorkbookVocabExtra(val english: String?, val sentence: String?, val sentenceEnglish: String?)

/** Gramática impresa en una página del workbook. */
data class WorkbookGrammar(
    val form: String,
    val meaning: String?,
    /** La IA cree que es la gramática que enseña la lección (resaltada arriba, en un recuadro…). */
    val focus: Boolean,
    /** Dónde aparece: título, recuadro, ejercicios, instrucciones o texto. */
    val where: String?,
)

data class WorkbookExercise(
    /** Como aparece en la página: "1", "2-3", "(4)". */
    val number: String,
    /** Qué pide, en una línea. */
    val ask: String,
    val hints: List<WorkbookHint>,
    /** Respuesta modelo: se muestra solo al pulsar "Ver respuesta". */
    val answer: String,
    /** Su traducción al inglés, para la tarjeta de Anki. */
    val answerEnglish: String = "",
)

data class WorkbookHint(
    val form: String,
    /** gramatica, conector, expresión, sustantivo, verbo, adjetivo, adverbio u otro. */
    val kind: String,
    /** Para qué sirve y en qué situación se usa. */
    val use: String,
    val example: String,
    val english: String,
) {
    val isGrammar get() = kind == "gramatica" || kind == "conector" || kind == "expresión"
}

enum class ReviewStatus { OK, FIX, NATURAL }

data class WorkbookReviewItem(
    val number: String,
    val written: String,
    val status: ReviewStatus,
    val corrected: String?,
    val natural: String?,
    val explanation: String,
    /** La versión buena (corregida, más natural o tal cual) traducida al inglés, para la tarjeta de Anki. */
    val translation: String = "",
    /** La oración coreana completa resuelta (texto impreso antes/después del hueco + versión buena). */
    val fullSentence: String = "",
) {
    /** La parte escrita ya corregida (corregida, más natural o tal cual). */
    val answerSentence: String
        get() = when (status) {
            ReviewStatus.FIX -> corrected ?: written
            ReviewStatus.NATURAL -> natural ?: written
            ReviewStatus.OK -> written
        }.trim()

    /** La oración que vale: la completa si vino de la revisión; si no, [answerSentence]. */
    val finalSentence: String
        get() = fullSentence.trim().ifEmpty { answerSentence }
}

data class WorkbookReview(val items: List<WorkbookReviewItem>, val used: List<UsedItemDto>)

/**
 * Resultado de «Ya la resolví: revisar directo» (una sola llamada sobre la página ya contestada) o del resumen de una
 * página hecha en un chat (D-33). [helped]: qué posiciones de `review.used` salieron con ayuda de ese chat.
 */
data class WorkbookDirectReview(val hints: WorkbookHints, val review: WorkbookReview, val helped: Set<Int> = emptySet())
