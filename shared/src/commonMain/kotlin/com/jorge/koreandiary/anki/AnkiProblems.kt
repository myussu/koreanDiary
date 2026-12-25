package com.jorge.koreandiary.anki

/**
 * Lo que contesta Anki cuando algo falla, dicho en español y con qué hacer (D-28). Lo que no se reconoce va entre comillas
 * tal como lo dijo: así se puede buscar.
 */
object AnkiProblems {
    /** Empieza en minúscula: va detrás de otra cosa («No entró 1: «약속» (ya hay una igual en ese mazo)»). */
    fun say(said: String?): String {
        val text = said?.trim()?.trimEnd('.').orEmpty()
        for ((pattern, spanish) in KNOWN) {
            val match = pattern.find(text) ?: continue
            return spanish.replace("%", match.groupValues.getOrNull(1).orEmpty().trim())
        }
        return if (text.isEmpty()) "Anki no dijo por qué" else "Anki dijo: «$text»"
    }

    /** Anki contesta, pero sin tu colección: se está cerrando, o muestra la ventana para elegir el perfil. */
    fun withoutCollection(said: String?): Boolean = said.orEmpty().contains("collection is not available", ignoreCase = true)

    private fun known(pattern: String, spanish: String) = Regex(pattern, RegexOption.IGNORE_CASE) to spanish

    private val KNOWN = listOf(
        known("because it is a duplicate", "ya hay una igual en ese mazo"),
        known("because it is empty", "Anki la ve vacía: a su tipo de nota le falta el primer campo de Maru"),
        known("model was not found: (.*)", "Anki no tiene el tipo de nota «%»"),
        known("deck was not found: (.*)", "Anki no tiene el mazo «%»"),
        known("valid api key must be provided", "AnkiConnect pide una clave: quita «apiKey» en Anki, en Herramientas › Complementos › AnkiConnect › Configuración"),
        known("unsupported action", "tu AnkiConnect es antiguo: actualízalo en Anki, en Herramientas › Complementos"),
    )
}
