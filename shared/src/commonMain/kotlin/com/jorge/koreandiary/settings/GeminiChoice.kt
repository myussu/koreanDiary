package com.jorge.koreandiary.settings

/** Para qué es un pedido a la IA: decide cuánto piensa Gemini y cuánto se espera la respuesta (D-30). */
enum class AiTask {
    /** Corregir, explicar, leer una foto o tu letra: un error te enseña algo equivocado. */
    REVIEW,
    /** Qué significa una palabra que agregas, en su oración. */
    MEANING,
    /** Lo que esperas mientras escribes o hablas: «¿Cómo digo?», «Actualizar», pistas y traducciones. */
    QUICK,
}

/** Los modelos de Gemini por defecto y cuánto piensan (D-30, pedido por Jorge el 2026-12-25). */
object GeminiChoice {
    /** Corregir el diario, «¿Cómo digo?», las sugerencias y la conversación. */
    const val MODEL = "gemini-helium"
    /** Explicar y leer fotos del workbook. */
    const val EXPLAIN_MODEL = "gemini-4-hydrogen"
    /** El guion de Escuchar. */
    const val SCRIPT_MODEL = "gemini-helium"

    const val LOW = "low"
    const val MEDIUM = "medium"
    const val HIGH = "high"

    /** Lo que muestran los Ajustes del celular y de la PC, con los nombres de «Cuánto piensa» de Claude. */
    val LEVELS = listOf(LOW to "Poco", MEDIUM to "Medio", HIGH to "Mucho")

    /** Un valor guardado que no es de [LEVELS] (de otra versión) vale como el de siempre. */
    fun level(saved: String?): String = saved?.takeIf { s -> LEVELS.any { it.first == s } } ?: HIGH

    /** Los que venían por defecto antes de D-30. */
    private const val OLD_MODEL = "gemini-3.5-flash-lite"
    private const val OLD_STRONG = "gemini-3.8-flash"

    /**
     * Los modelos guardados, al pasar a esta versión: Ajustes guarda todos los campos aunque no los toques, así que el
     * Flash de antes seguiría ahí. Se cambia solo el que era el de por defecto, y una sola vez ([done]): si después
     * escribes un Flash a mano, se queda.
     */
    fun upgrade(s: AppSettings, done: Boolean): AppSettings = if (done) s else s.copy(
        geminiModel = if (s.geminiModel.trim() == OLD_MODEL) MODEL else s.geminiModel,
        explainModel = if (s.explainModel.trim() == OLD_STRONG) EXPLAIN_MODEL else s.explainModel,
        listenScriptModel = if (s.listenScriptModel.trim() == OLD_STRONG) SCRIPT_MODEL else s.listenScriptModel,
    )

    /** La marca de que [upgrade] ya pasó, guardada junto a los ajustes. Una copia de antes no la trae y se actualiza al restaurarla. */
    const val UPGRADED_KEY = "modelosD30"
}
