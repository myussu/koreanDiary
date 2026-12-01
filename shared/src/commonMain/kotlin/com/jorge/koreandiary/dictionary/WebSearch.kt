package com.jorge.koreandiary.dictionary

/**
 * «Buscar en internet» en una gramática (pedido por Jorge el 2026-12-01): muchas gramáticas de los libros,
 * como «하도 A/V-아서/어서», ya están explicadas con ejemplos en páginas que siguen el mismo libro, aunque
 * ningún diccionario las tenga juntas. Abre Google con la gramática tal como la escribe el libro y «문법».
 */
object WebSearch {
    fun grammarUrl(label: String): String =
        "https://www.google.com/search?q=" + encode(label.trim().replace(Regex("""\s+"""), " ") + " 문법")

    /** Como un formulario: los espacios como «+» y lo demás que no sea letra o número latino en UTF-8. */
    private fun encode(text: String): String = buildString {
        for (b in text.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            when {
                c == ' '.code -> append('+')
                c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in "-_.~") -> append(c.toChar())
                else -> append('%').append(HEX[c shr 4]).append(HEX[c and 0xF])
            }
        }
    }

    private const val HEX = "0123456789ABCDEF"
}
