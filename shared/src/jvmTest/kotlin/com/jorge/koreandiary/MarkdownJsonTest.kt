package com.jorge.koreandiary

import com.jorge.koreandiary.ai.CorrectionParser
import com.jorge.koreandiary.ai.ImportParser
import com.jorge.koreandiary.ai.ParseException
import com.jorge.koreandiary.ai.invalidJson
import com.jorge.koreandiary.ai.withoutMarkdownEscapes
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * El JSON que se copia de un chat que lo mostró como texto con formato (Markdown) trae barras delante de
 * algunos signos (`\[`, `\]`, `\_`). Pedido por Jorge el 2026-11-30: una lista de otra IA no se podía
 * importar («Expected literal value at character 14», el primer `\[`).
 */
class MarkdownJsonTest {

    /** Un trozo de la lista que no se podía importar, tal como salió del chat (con `\[` también dentro de un texto). */
    private val pasted = """
        { "palabras": \[ { "forma_base": "설악산", "tipo": "sustantivo", "irregular": null, "nivel": "desconocido", "significado": "Monte Seorak, montaña de Corea del Sur" }, { "forma_base": "아름답다", "tipo": "adjetivo", "irregular": "ㅂ", "nivel": "inicial", "significado": "Ser hermoso, ser bello" } \], "gramatica": \[ { "unidad": null, "nivel": "base", "patron": "V-다 보면", "variantes": \[ { "aplica_a": "V", "forma": "-다 보면" } \], "significado": "Indica que, al continuar o repetir una acción, se produce un resultado.", "ejemplo": "열심히 일하다 보면 좋은 기회가 생길 거예요.", "etiquetas": \[ "condición", "continuidad" \] }, { "unidad": null, "nivel": "base", "patron": "N은/는 A-다는 것이다\[점이다\], N은/는 V-ㄴ/는다는 것이다\[점이다\]", "variantes": \[ { "aplica_a": "A", "forma": "N은/는 A-다는 것이다" }, { "aplica_a": "A|V", "forma": "-았/었다면서(요)?" } \], "significado": "Explica el contenido o una característica.", "ejemplo": "한국 음식의 특징은 반찬이 많다는 점이다.", "etiquetas": \[ "explicación" \] } \] }
    """.trimIndent()

    @Test
    fun importsAListCopiedWithMarkdownEscapes() {
        val payload = ImportParser.parse(pasted)
        assertEquals(listOf("설악산", "아름답다"), payload.words.map { it.baseForm })
        assertEquals("ㅂ", payload.words[1].irregular)
        assertEquals(listOf("V-다 보면", "N은/는 A-다는 것이다[점이다], N은/는 V-ㄴ/는다는 것이다[점이다]"), payload.grammar.map { it.pattern })
        assertEquals(listOf("condición", "continuidad"), payload.grammar[0].tags)
        assertEquals("AV", payload.grammar[1].appliesTo)
    }

    @Test
    fun escapedUnderscoresAndAsterisksToo() {
        val payload = ImportParser.parse("""{"palabras":[{"forma\_base":"가다","tipo":"verbo","significado":"ir \*a pie\*"}],"gramatica":[]}""")
        assertEquals("가다", payload.words.single().baseForm)
        assertEquals("ir *a pie*", payload.words.single().meaning)
    }

    @Test
    fun aValidJsonComesOutTheSame() {
        // Comillas, una barra (también seguida de un corchete), barra normal, salto, tab y un \u: todo eso es JSON.
        val valid = """{"a":"comillas \" barra \\ y \\[ corchete, \/ salto \n tab \t é é y 'simple' \'","b":[1,2]}"""
        assertEquals(valid, withoutMarkdownEscapes(valid))
    }

    @Test
    fun aCorrectionPastedFromAChatToo() {
        val response = CorrectionParser.parse("""{"oraciones":\[{"n":1,"texto":"오늘은 친구를 만났어요","tiempo":"pasado"}\],"correcciones":\[\],"usados":\[\],"mejoras":\[\]}""")
        assertEquals("오늘은 친구를 만났어요", response.sentences.single().text)
    }

    @Test
    fun theErrorNoLongerRepeatsTheWholeText() {
        // Así arma el mensaje el org.json de Android: el texto entero después de « of ».
        val text = """{ "palabras": \[ { "forma_base": "설악산" } ] }""" + " relleno".repeat(500)
        val android = invalidJson(JSONException("Expected literal value at character 14 of $text"))
        assertTrue(android.message!!, android.message!!.length < 120)
        assertTrue(android.message!!, android.message!!.contains("carácter 14") && android.message!!.contains("cerca de «"))
        // Y con el org.json de escritorio, un JSON roto de verdad sigue avisando, en corto.
        try {
            ImportParser.parse("""{ "palabras": [ { "forma_base": } ] }""")
            fail("Debió rechazar el JSON")
        } catch (e: ParseException) {
            assertTrue(e.message!!, e.message!!.startsWith("JSON inválido: ") && e.message!!.length < 200)
        }
    }
}
