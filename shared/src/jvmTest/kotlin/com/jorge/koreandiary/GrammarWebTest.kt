package com.jorge.koreandiary

import com.jorge.koreandiary.ai.ExplainParser
import com.jorge.koreandiary.ai.FixedResponses
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.WebSource
import com.jorge.koreandiary.dictionary.GrammarWeb
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Buscar con IA»: encontrar la página que explica una gramática y darle a la IA solo esa parte (D-35). */
class GrammarWebTest {
    private val htsk = "https://www.howtostudykorean.com"
    private val asked = java.util.Collections.synchronizedList(mutableListOf<String>())

    private fun web(vararg pages: Pair<String, String>) = GrammarWeb { url ->
        asked += url
        pages.firstOrNull { url.startsWith(it.first) }?.second
    }

    private val lesson = """
        <html><head><style>.x{}</style><script>var a = "다 보면";</script></head><body><nav>다 보면 menú</nav>
        <h1>Lesson 121: ~다 보면</h1><p>Vocabulary</p><p>백신을 맞다 보면</p><h2>Introduction</h2>
        <p>If one does something for a while&#8230; ~다 보면 &amp; a result.</p>${"<p>Relleno.</p>".repeat(30)}<p>자주 가다 보면 알게 돼요</p></body></html>
    """

    @Test
    fun `encuentra la lección por su título y se queda con la parte que la explica`() = runBlocking {
        val found = web(
            "$htsk/?s=" to """<h2 class="t"><a rel="b" href="$htsk/unit-8/lesson-200/">Lesson 200: 부리다</a></h2>
                <h2><a href="$htsk/unit-5/lesson-121/german/">Lektion 121: ~다 보면</a></h2>
                <h2><a href="$htsk/unit-5/lesson-121/" rel="bookmark">Lesson 121: ~다 보면</a></h2>""",
            "$htsk/unit-5/lesson-121/" to lesson,
        ).find("V-다 보면")
        val page = found.pages.single()
        assertEquals("$htsk/unit-5/lesson-121/", page.url)
        assertEquals("Lesson 121: ~다 보면", page.title)
        assertTrue(page.text, "If one does something for a while… ~다 보면 & a result." in page.text && "자주 가다 보면" in page.text)
        assertFalse(page.text, "백신" in page.text || "var a" in page.text || "menú" in page.text)
        assertTrue(page.text.lines().count { it == "Relleno." } < 12)
        assertFalse(found.offline)
        assertTrue(asked.any { it == "$htsk/?s=%EB%8B%A4+%EB%B3%B4%EB%A9%B4" })
    }

    @Test
    fun `una página que solo la nombra no cuenta como explicación`() = runBlocking {
        val list = "$htsk/?s=" to """<h2><a href="$htsk/unit-1/lesson-9/">Lesson 9: Adverbs</a></h2>"""
        assertTrue(web(list, "$htsk/unit-1/lesson-9/" to "<p>Hay otras: 느라고.</p>").find("-느라고").pages.isEmpty())
        val often = "<p>느라고 uno</p><p>자느라고 dos</p><p>먹느라고 tres</p>"
        assertEquals(1, web(list, "$htsk/unit-1/lesson-9/" to often).find("-느라고").pages.size)
    }

    @Test
    fun `el título no arrastra la categoría ni el resumen del enlace`() = runBlocking {
        val tammy = "https://learning-korean.com"
        val page = web(
            "$tammy/?s=" to """<a href="$tammy/intermediate/20240208-14771/"><p>Intermediate Korean</p><h2>[ Intermediate Korean 39 ] -는가 싶다, -느라고</h2><p>안녕하세요. Let's start</p></a>""",
            "$tammy/intermediate/20240208-14771/" to "<p>-느라고 “because of doing”</p>",
        ).find("V-느라고").pages.single()
        assertEquals("[ Intermediate Korean 39 ] -는가 싶다, -느라고", page.title)
    }

    @Test
    fun `sin internet se dice, y sin resultados no es lo mismo`() = runBlocking {
        assertTrue(web().find("-느라고").offline)
        web("$htsk/?s=" to "<p>Nothing found</p>").find("-느라고").let { assertTrue(it.pages.isEmpty() && !it.offline) }
        // Si no hay coreano no se pregunta nada.
        asked.clear()
        assertTrue(web().find("hola").pages.isEmpty())
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `reconoce la gramática como la escribe cada sitio`() {
        fun says(title: String, label: String) = GrammarWeb.mentions(title, GrammarWeb.cores(label)) > 0
        assertTrue(says("Lesson 132: ~ㄹ/을수록 – As One Situation Changes", "V-(으)ㄹ수록"))
        assertTrue(says("[ Intermediate Korean 46 ] -다가, -다(가) 보니(까), -다(가) 보면", "V-다가 보면"))
        assertTrue(says("Lesson 95: 뿐: Just, Only (~ㄹ/을 뿐이다, ~ㄹ/을 뿐만 아니라)", "A/V-(으)ㄹ 뿐만 아니라"))
        assertTrue(says("Lesson 84: As soon as (~자마자, ~는 대로, ~자)", "V-자"))
        assertFalse(says("혼자 사는 남자", "V-자"))
        assertFalse(says("Lesson 80: ~아/어서는 안 되다", "-느라고"))
    }

    @Test
    fun `los enlaces son de las páginas leídas, no de lo que escriba la IA`() {
        val pages = listOf(WebSource("Uno", "https://uno"), WebSource("Dos", "https://dos"))
        val raw = """{"items": [{"f": "-느라고", "s": "por estar haciendo", "o": "No es -아서.", "v": ["-느라", " "], "ej": [], "fuentes": [2, 7],
            "web": [{"t": "Inventada", "url": "https://inventada"}]}]}"""
        val e = ExplainParser.parseWeb(raw, pages)
        assertEquals(listOf(pages[1]), e.sources)
        assertEquals("No es -아서.", e.caution)
        assertEquals(listOf("-느라"), e.variants)
        assertTrue(ExplainParser.parse(raw).single().sources.isEmpty())
        // Guardada y leída otra vez queda igual, y las de antes, sin estos datos, también se leen.
        assertEquals(e, ExplainParser.fromJson(ExplainParser.toJson(e)))
        assertEquals(e.copy(sources = emptyList(), caution = null, variants = emptyList()), ExplainParser.fromJson(org.json.JSONObject("""{"f": "-느라고", "s": "por estar haciendo", "ej": []}""")))
    }

    @Test
    fun `el pedido lleva cada página con su número y sin páginas pide no inventar`() {
        val page = Triple("How to Study Korean", "Lesson 121", "texto")
        val prompt = Prompts.grammarFromWeb("", "3A", 3, "V-다 보면", "-다가 보다: …", listOf(page, page))
        assertTrue("[1] How to Study Korean · Lesson 121\ntexto" in prompt && "[2] " in prompt && "no copies" in prompt)
        assertTrue("Si no estás seguro" in Prompts.grammarFromWeb("", "3A", 3, "V-다 보면", null, emptyList()))
        val e = ExplainParser.parseWeb(FixedResponses.answer(prompt), listOf(WebSource("a", "https://a"), WebSource("b", "https://b")))
        assertEquals("V-다 보면", e.form)
        assertEquals(2, e.sources.size)
    }
}
