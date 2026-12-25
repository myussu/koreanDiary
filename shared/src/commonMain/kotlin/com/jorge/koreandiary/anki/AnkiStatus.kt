package com.jorge.koreandiary.anki

import org.json.JSONArray

/**
 * Etapa simple de una tarjeta en Anki (`Coreano::*`: mazos propios + solo maduras de Evita).
 * Solo 3 etapas: suficiente para cruzar conocimiento pasivo (Anki) con producción activa (Diario),
 * sin duplicar vencidas ni fallos dentro de KoreanDiary.
 */
enum class AnkiStage(val code: String, val label: String, val rank: Int) {
    /** Aún no la estudiaste en Anki (`type == 0`). */
    NEW("N", "Nueva", 1),
    /** Ya empezaste a repasarla, con intervalo menor a 21 días. */
    LEARNING("L", "En repaso", 2),
    /** Intervalo ≥ 21 días: ya la reconoces con soltura en Anki. */
    MATURE("M", "Madura", 3),
    ;

    companion object {
        fun fromCode(code: String?): AnkiStage? = entries.firstOrNull { it.code == code }
    }
}

/** Estado resumido de una palabra dentro de tus mazos propios de `Coreano`. */
data class AnkiCardInfo(
    val word: String,
    /** Submazo corto dentro de `Coreano` (p. ej. `"2 Media"`, `"4A"`). */
    val deck: String,
    val stage: AnkiStage,
)

/**
 * Foto ligera del estado de tus mazos propios de `Coreano` (sin Evita).
 * Se serializa siempre como un arreglo JSON `[updatedAt, [[word, deck, stageCode], ...]]` para
 * cumplir el contrato de compatibilidad de `StudySync` en Google Drive.
 */
data class AnkiSnapshot(
    val updatedAt: Long,
    val cards: Map<String, AnkiCardInfo>,
) {
    fun encode(): String {
        val list = JSONArray()
        for (word in cards.keys.sorted()) {
            val c = cards.getValue(word)
            list.put(JSONArray().put(c.word).put(c.deck).put(c.stage.code))
        }
        return JSONArray().put(updatedAt).put(list).toString()
    }

    /**
     * Combina esta foto (p. ej. la sincronizada desde PC con etapas completas) con tarjetas
     * detectadas en vivo (p. ej. recién mandadas a AnkiDroid en el celular). Si la palabra ya está
     * en esta foto, se conserva la etapa más avanzada.
     */
    fun merge(live: Map<String, AnkiCardInfo>, at: Long = updatedAt): AnkiSnapshot {
        if (live.isEmpty()) return this
        val out = LinkedHashMap(cards)
        for ((key, info) in live) {
            val prev = out[key]
            out[key] = when {
                prev == null -> info
                info.stage.rank > prev.stage.rank -> info
                info.stage.rank == prev.stage.rank && AnkiDecks.isEvitaShortDeck(prev.deck) && !AnkiDecks.isEvitaShortDeck(info.deck) -> info
                else -> prev
            }
        }
        return AnkiSnapshot(maxOf(updatedAt, at), out)
    }

    /** Cuántas palabras hay por submazo propio, ordenadas por nombre. */
    fun subdeckCounts(): List<Pair<String, Int>> =
        cards.values.groupingBy { it.deck }.eachCount().entries
            .sortedBy { it.key.lowercase() }
            .map { it.key to it.value }

    /** Las claves ([WorkbookCards.key]) de las palabras de [words] que ya están en esta foto (de las oraciones no guarda nada). */
    fun keysOf(words: List<WordCard>): Set<String> = words.filter { it.word.trim() in cards }.map(WorkbookCards::key).toSet()

    /** Mapa liviano `forma -> etapa` para el motor de sugerencias. */
    fun stageByWord(): Map<String, AnkiStage> = cards.mapValues { it.value.stage }

    companion object {
        fun stagesForSuggestions(local: AnkiSnapshot?, shared: AnkiSnapshot?): Map<String, AnkiStage> =
            (shared?.merge(local?.cards.orEmpty()) ?: local)?.stageByWord().orEmpty()

        fun decode(raw: String?): AnkiSnapshot? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val root = JSONArray(raw)
                val updatedAt = root.optLong(0, 0L)
                val arr = root.optJSONArray(1) ?: return null
                val map = LinkedHashMap<String, AnkiCardInfo>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONArray(i) ?: continue
                    val word = item.optString(0).trim()
                    val deck = item.optString(1).trim()
                    val stage = AnkiStage.fromCode(item.optString(2)) ?: continue
                    if (word.isNotEmpty() && deck.isNotEmpty()) {
                        val prev = map[word]
                        if (prev == null || stage.rank > prev.stage.rank) {
                            map[word] = AnkiCardInfo(word, deck, stage)
                        }
                    }
                }
                AnkiSnapshot(updatedAt, map)
            }.getOrNull()
        }
    }
}

/** Palabra encontrada en tus mazos propios de `Coreano` lista para importarse a Estudio. */
data class AnkiImportWord(
    val baseForm: String,
    val type: String,
    /** En español; null si la tarjeta no lo tiene. */
    val meaning: String?,
    val level: String,
    val deck: String,
    val stage: AnkiStage,
    /** En inglés; null si la tarjeta no lo tiene. Las de Evita solo están en inglés. */
    val meaningEn: String? = null,
)

/**
 * Reglas compartidas para filtrar mazos de vocabulario bajo `Coreano`:
 * - Mazos propios (`Coreano::2 Media::Words`, `Coreano::4A::Words`, etc.): cuentan todas las etapas.
 * - `Coreano::Korean Vocabulary by Evita`: cuentan únicamente tarjetas maduras (≥ 21 días) y activas.
 * - Submazos de oraciones (`::Sentences` y `Korean Grammar Sentences by Evita`): excluidos.
 */
object AnkiDecks {
    const val ROOT = "Coreano"
    const val EVITA_SHORT = "Evita"
    const val MATURE_INTERVAL_DAYS = 21

    /** Solo mazos propios bajo `Coreano` (`Coreano` o `Coreano::*`), excluyendo `Evita`. */
    fun isOwnKoreanDeck(deckName: String): Boolean {
        val trimmed = deckName.trim()
        if (trimmed != ROOT && !trimmed.startsWith("$ROOT::")) return false
        return !trimmed.contains("evita", ignoreCase = true)
    }

    /** Mazo de vocabulario de Evita bajo `Coreano` (excluye el de oraciones/gramática). */
    fun isEvitaVocabDeck(deckName: String): Boolean {
        val trimmed = deckName.trim()
        if (!trimmed.startsWith("$ROOT::")) return false
        if (!trimmed.contains("evita", ignoreCase = true)) return false
        if (trimmed.contains("sentence", ignoreCase = true) || trimmed.contains("grammar", ignoreCase = true)) return false
        return true
    }

    /** Los submazos de oraciones no entran como palabras de vocabulario. */
    fun isSentenceDeck(deckName: String): Boolean {
        val parts = deckName.trim().split("::")
        return parts.any { it.equals("Sentences", ignoreCase = true) }
    }

    /** True si el mazo propio puede contener notas de vocabulario. */
    fun isOwnVocabDeck(deckName: String): Boolean = isOwnKoreanDeck(deckName) && !isSentenceDeck(deckName)

    /** True si el mazo participa en la lectura de vocabulario (propio o vocabulario de Evita). */
    fun isTrackedVocabDeck(deckName: String): Boolean = isOwnVocabDeck(deckName) || isEvitaVocabDeck(deckName)

    /**
     * ¿Cuenta esta tarjeta para Estudio?
     * - En tus mazos propios: siempre (Nueva, En repaso y Madura).
     * - En Evita: solo si ya está Madura (≥ 21 días) y no está suspendida.
     */
    fun acceptsCard(deckName: String, stage: AnkiStage, suspended: Boolean = false): Boolean = when {
        isOwnVocabDeck(deckName) -> true
        isEvitaVocabDeck(deckName) -> stage == AnkiStage.MATURE && !suspended
        else -> false
    }

    /** ¿Este nombre corto corresponde al mazo de Evita? */
    fun isEvitaShortDeck(shortDeck: String): Boolean = shortDeck.trim().contains("evita", ignoreCase = true)

    /** Nombre corto del submazo para mostrar en pantalla (`Coreano::2 Media::Words` → `2 Media`, Evita → `Evita`). */
    fun shortSubdeck(deckName: String): String {
        val trimmed = deckName.trim()
        if (isEvitaVocabDeck(trimmed)) return EVITA_SHORT
        val withoutRoot = trimmed.removePrefix("$ROOT::")
        val withoutWords = withoutRoot
            .removeSuffix("::Words")
            .removeSuffix("::words")
            .removeSuffix("::Sentences")
            .removeSuffix("::sentences")
            .trim()
        return withoutWords.ifEmpty { trimmed.ifEmpty { ROOT } }
    }

    /**
     * El nombre de un mazo como lo guarda Anki: sin espacios alrededor de cada parte ni `::` de más («Coreano :: 4A::» →
     * `Coreano::4A`). Vacío si no queda nada.
     */
    fun cleanDeck(raw: String): String {
        val parts = raw.split("::").map { it.trim(' ', ':', '\t', '\u00a0') }.filter { it.isNotEmpty() }
        return parts.mapIndexed { i, p -> if (i == 0 && p.equals(ROOT, ignoreCase = true)) ROOT else p }.joinToString("::")
    }

    /** Qué guardar cuando eliges un mazo: vacío si no escribiste nada o es [default], el que ya iba (sigue a tu nivel si lo cambias). */
    fun chosenDeck(raw: String, default: String): String = cleanDeck(raw).takeUnless { it.equals(default, ignoreCase = true) }.orEmpty()

    /**
     * El mazo [name] como está escrito en Anki, que no distingue mayúsculas: si ya tiene «Coreano::4A::Words», «coreano::4a::words»
     * es ese. Si no existe, sus mazos de arriba van como están escritos ahí.
     */
    fun deckIn(existing: Collection<String>, name: String): String {
        val clean = cleanDeck(name)
        if (clean in existing) return clean
        val parts = clean.split("::")
        for (n in parts.size downTo 1) {
            val top = parts.take(n).joinToString("::")
            val there = existing.firstOrNull { it.equals(top, ignoreCase = true) } ?: continue
            return (listOf(there) + parts.drop(n)).joinToString("::")
        }
        return clean
    }

    /**
     * El campo con la palabra en una nota del tipo [model]: `Word` en «Maru Korean» y `Korean` en «Korean Vocab» (D-02),
     * también si Anki les agregó algo al nombre al sincronizar («Maru Korean-1a2b3»). Null en cualquier otro tipo: su primer
     * campo puede ser una oración entera o lo que sea (D-29).
     */
    fun wordField(model: String): String? = when {
        model.contains("Sentence", ignoreCase = true) -> null
        model.startsWith(MaruCards.WORD_MODEL, ignoreCase = true) -> "Word"
        model.startsWith("Korean Vocab", ignoreCase = true) -> "Korean"
        else -> null
    }

    /** Etapa simple a partir del `type` y el `interval` de una tarjeta de Anki. */
    fun stageFor(cardType: Int, intervalDays: Int): AnkiStage = when {
        cardType == 0 -> AnkiStage.NEW
        intervalDays >= MATURE_INTERVAL_DAYS -> AnkiStage.MATURE
        else -> AnkiStage.LEARNING
    }

    /** Categoría de Maru / diccionario al tipo de palabra de KoreanDiary. */
    fun mapPos(pos: String?): String {
        val p = pos?.trim()?.lowercase().orEmpty()
        return when {
            // El adverbio va antes que el verbo: «adverb» y «adverbio» llevan «verb» dentro, y todos los
            // adverbios de Anki entraban a Estudio como verbos.
            p.contains("adv") || p.startsWith("부사") -> "adverbio"
            p.contains("verb") || p.startsWith("동사") -> "verbo"
            p.contains("adj") || p.startsWith("형용사") -> "adjetivo"
            p.contains("noun") || p.contains("pronoun") || p.contains("numeral") ||
                p.startsWith("sustantivo") || p.startsWith("명사") || p.startsWith("대명사") -> "sustantivo"
            else -> "otro"
        }
    }

    /** Los niveles del diccionario (한국어기초사전), menos precisos que los del estándar (`1급`–`6급`). */
    val DICTIONARY_LEVELS = setOf("초급", "중급", "고급")

    private val TOPIK_LEVEL = Regex("TOPIK ([1-6])", RegexOption.IGNORE_CASE)

    /** El nivel de una tarjeta como lo escribe KoreanDiary: Maru lo pone en inglés («TOPIK 1», «Beginner»). */
    fun mapLevel(raw: String?): String {
        val level = cleanWord(raw)
        TOPIK_LEVEL.matchEntire(level)?.let { return "${it.groupValues[1]}급" }
        return when (level.lowercase()) {
            "" -> "desconocido"
            "beginner" -> "초급"
            "intermediate" -> "중급"
            "advanced" -> "고급"
            else -> level
        }
    }

    /** Limpia HTML y entidades básicas de un campo de Anki para extraer la forma base. */
    fun cleanWord(raw: String?): String = MaruCards.plain(raw.orEmpty())
        .replace(Regex("\\s+"), " ")
        .trim()
}
