package com.jorge.koreandiary.dictionary

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Una página que explica una gramática: [text] es solo la parte que habla de ella. */
data class WebPage(val site: String, val title: String, val url: String, val text: String)

/** Lo encontrado. [offline]: ningún sitio contestó, así que no se sabe si la explican. */
data class WebPages(val pages: List<WebPage>, val offline: Boolean = false)

/**
 * Busca una gramática en páginas gratis de coreano (pedido por Jorge el 2026-12-27) para que la IA la explique con lo que
 * dicen y con sus enlaces. Lo hace la app y no la búsqueda de Google de Gemini: así sirve con cualquier IA, los enlaces son
 * de páginas leídas de verdad, y lo que devuelve la de Google no se puede guardar (D-35).
 *
 * Solo sitios que lo permiten en su robots.txt: TOPIK Guide y Korean Wiki Project no dejan buscar a un programa.
 */
class GrammarWeb(private val fetch: suspend (String) -> String? = { download(it) }) {

    suspend fun find(label: String): WebPages = coroutineScope {
        val cores = cores(label)
        val query = cores.firstOrNull() ?: return@coroutineScope WebPages(emptyList())
        val found = SITES.map { site -> async { inSite(site, query, cores) } }.awaitAll()
        WebPages(found.mapNotNull { it.second }, offline = found.none { it.first })
    }

    /** Si el sitio contestó y, si la explica, su página. */
    private suspend fun inSite(site: Site, query: String, cores: List<String>): Pair<Boolean, WebPage?> {
        val html = fetch(site.search + URLEncoder.encode(query, "UTF-8")) ?: return false to null
        val results = results(html, site, cores)
        // Con la gramática en el título basta una. Si no, tiene que hablar de ella varias veces, no solo nombrarla.
        val titled = results.firstOrNull { mentions(it.first, cores) > 0 }
        for ((title, url) in titled?.let(::listOf) ?: results.take(2)) {
            val text = fetch(url)?.let(::plainText) ?: continue
            if (titled == null && mentions(text, cores) < MIN_MENTIONS) continue
            val part = excerpt(text, cores).ifEmpty { continue }
            return true to WebPage(site.name, title, url, part)
        }
        return true to null
    }

    internal class Site(val name: String, val search: String, val article: Regex)

    companion object {
        internal val SITES = listOf(
            // Las lecciones traducidas llevan el idioma después (…/lesson-52/german/).
            Site("How to Study Korean", "https://www.howtostudykorean.com/?s=", Regex("""https://www\.howtostudykorean\.com/\S*/lesson-\d+[^/\s]*/""")),
            Site("Tammy Korean", "https://learning-korean.com/?s=", Regex("""https://learning-korean\.com/[a-z-]+/\d{8}-\d+/""")),
            Site("GO! Billy Korean", "https://gobillykorean.com/?s=", Regex("""https://gobillykorean\.com/[^/\s?#]+/""")),
        )

        private const val MIN_MENTIONS = 3
        private const val MAX_EXCERPT = 5_000
        private const val MAX_PAGE_BYTES = 3 * 1024 * 1024

        /** Cómo puede aparecer escrita, sin guion: «V-(으)ㄹ수록» → «을수록», «ㄹ수록». */
        internal fun cores(label: String): List<String> =
            DictionaryExplain.grammarCandidates(label).map { it.trim('-', ' ') }.filter { it.isNotEmpty() }.distinct()

        /** Los resultados de la búsqueda, con su título y sin repetir. */
        internal fun results(html: String, site: Site, cores: List<String>): List<Pair<String, String>> =
            LINK.findAll(html).mapNotNull { m ->
                val url = decode(m.groupValues[1])
                if (!site.article.matches(url)) return@mapNotNull null
                // En Tammy Korean el enlace trae también la categoría y un resumen: el título es la línea de la gramática.
                val lines = plainText(m.groupValues[2]).lines().filter { it.length > 3 }
                (lines.firstOrNull { mentions(it, cores) > 0 } ?: lines.firstOrNull())?.let { it.take(120) to url }
            }.distinctBy { it.second }.toList()

        /** Cuántas veces sale la gramática en [text], esté escrita con espacios, «~» o paréntesis. */
        internal fun mentions(text: String, cores: List<String>): Int {
            val flat = text.filterNot { it == ' ' || it == '(' || it == ')' }
            return cores.map { it.replace(" ", "") }.distinct().maxOfOrNull { core ->
                var count = 0
                var at = flat.indexOf(core)
                while (at >= 0) {
                    val before = flat.getOrNull(at - 1)
                    // «자» o «어서» están dentro de mil palabras: tienen que ir sueltas, como «~자».
                    if (core.length > 2 || before == null || !Hangul.isSyllable(before)) {
                        val after = flat.getOrNull(at + core.length)
                        if (core.length > 2 || after == null || !Hangul.isSyllable(after)) count++
                    }
                    at = flat.indexOf(core, at + core.length)
                }
                count
            } ?: 0
        }

        /** La parte de la página que habla de la gramática: sus líneas y las de alrededor. */
        internal fun excerpt(text: String, cores: List<String>): String {
            val all = text.lines()
            // Las lecciones de How to Study Korean empiezan con el vocabulario; la gramática va después de «Introduction».
            val lines = all.drop((all.indexOfLast { it.trim() == "Introduction" }).coerceAtLeast(0))
            val keep = sortedSetOf<Int>()
            lines.forEachIndexed { i, line -> if (mentions(line, cores) > 0) keep += (i - 3).coerceAtLeast(0)..(i + 4).coerceAtMost(lines.lastIndex) }
            val out = StringBuilder()
            for (i in keep) {
                if (out.length + lines[i].length > MAX_EXCERPT) break
                out.append(lines[i]).append('\n')
            }
            return out.toString().trim()
        }

        private val LINK = Regex("""<a\b[^>]*?href="([^"]+)"[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val HIDDEN = Regex("""<(script|style|nav|header|footer|form|svg|noscript)\b.*?</\1>|<!--.*?-->""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val BREAK = Regex("""<(?:br|/p|/tr|/h\d|/li|/div|/pre)\b[^>]*>""", RegexOption.IGNORE_CASE)
        private val TAG = Regex("""<[^>]+>""")
        private val BLANKS = Regex("""[ \t\u00A0\r]+""")
        private val LINES = Regex("""\s*\n\s*""")
        private val ENTITY = Regex("""&(#\d{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});""")
        private val NAMED = mapOf(
            "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
            "ndash" to "–", "mdash" to "—", "hellip" to "…", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”",
        )

        internal fun plainText(html: String): String =
            decode(html.replace(HIDDEN, " ").replace(BREAK, "\n").replace(TAG, ""))
                .replace(BLANKS, " ").replace(LINES, "\n").trim()

        private fun decode(text: String): String = ENTITY.replace(text) { m ->
            val e = m.groupValues[1]
            val code = when {
                e.startsWith("#x", ignoreCase = true) -> e.drop(2).toIntOrNull(16)
                e.startsWith("#") -> e.drop(1).toIntOrNull()
                else -> null
            }
            when {
                code != null && Character.isValidCodePoint(code) -> String(Character.toChars(code))
                else -> NAMED[e] ?: m.value
            }
        }

        /** El HTML de [url], o null si no contestó. */
        private suspend fun download(url: String): String? = withContext(Dispatchers.IO) {
            runCatching {
                val conn = URL(url).openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 15_000
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; KoreanStudyApp)")
                    if (conn.responseCode != 200) return@runCatching null
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    conn.inputStream.use { input ->
                        while (out.size() < MAX_PAGE_BYTES) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                        }
                    }
                    out.toString("UTF-8")
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }
    }
}
