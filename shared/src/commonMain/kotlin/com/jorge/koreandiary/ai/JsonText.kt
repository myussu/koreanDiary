package com.jorge.koreandiary.ai

import org.json.JSONArray
import org.json.JSONObject

/**
 * Lee un texto del JSON devolviendo null si la clave falta, vale `null` en JSON o está vacía.
 * Evita el defecto de `org.json` en Android, donde `optString(key)` convierte `JSONObject.NULL` en `"null"`.
 * No recorta espacios para no alterar fragmentos de streaming o transcripciones parciales.
 */
fun JSONObject.optText(key: String): String? {
    if (isNull(key)) return null
    return optString(key, "").takeIf { it.isNotEmpty() }
}

/** Versión de [optText] para elementos de un [JSONArray]. */
fun JSONArray.optText(index: Int): String? {
    if (isNull(index)) return null
    return optString(index, "").takeIf { it.isNotEmpty() }
}
