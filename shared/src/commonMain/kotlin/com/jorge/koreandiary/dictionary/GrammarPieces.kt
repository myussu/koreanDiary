package com.jorge.koreandiary.dictionary

import kotlin.math.abs

/**
 * Las gramáticas que ni el estándar ni el 한국어기초사전 traen enteras, pieza por pieza: «-(으)ㄹ 거예요» es
 * -을 + 거 + 예요 y «A-다고 하다» es -다고 + 하다 (decidido con Jorge el 2026-12-24, D-26). Los libros escriben
 * muchas así, y sin esto la mitad de las que marcaba el verificador estaban bien escritas.
 *
 * No dice si la gramática es buena, solo si cada pieza existe. Una mal leída casi siempre tiene una que no
 * (-느라구, -는 바람애). Si todas existen pero una es una palabra cualquiera, y cambiando una sola letra sale
 * una gramática del diccionario, también se duda: «-지 안다» es -지 + 안다 «abrazar», y se parece a «-지 않다».
 */
internal class GrammarPieces(private val dictionary: KoreanDictionary) {

    /** [similar]: si no está, la gramática del diccionario que se le parece (una letra de diferencia). */
    class Result(val known: Boolean, val similar: String? = null)

    private val entries = dictionary.allEntries().filter { it.grammar }
    private val forms: Set<String> = entries.map { it.form }.toSet()
    private val particles: Set<String> = forms.filter { !it.startsWith("-") && ' ' !in it }.toSet()
    /** Las palabras que siguen a una terminación en las expresiones del diccionario: 수, 적이, 텐데, 있다… */
    private val tails: Set<String> = forms.filter { ' ' in it }.flatMap { it.split(' ').drop(1) }.toSet()
    /** Las que van en medio: -았-, -겠-, -으시-. */
    private val middles: List<String> = forms.filter { it.length > 2 && it.startsWith("-") && it.endsWith("-") }.map { it.trim('-') }
    private val spelled: Map<String, String> = forms.associateBy(::letters).filterKeys { it.length >= MIN_LETTERS }

    fun check(label: String): Result {
        val alternatives = alternatives(label)
        if (alternatives.isEmpty()) return Result(known = false)
        for (alternative in alternatives) {
            val found = alternative.split(SPACES).filter { t -> t.any(::isKorean) }.map(::token)
            val doubt = found.any { it == Found.NO } || (found.any { it == Found.WORD } && '-' in alternative && similar(alternative) != null)
            if (doubt) return Result(known = false, similar = similar(alternative))
        }
        return Result(known = true)
    }

    /** NO: no existe. WORD: existe, pero es una palabra cualquiera. PIECE: es de las que forman gramática. */
    private enum class Found { NO, WORD, PIECE }

    /** Tienen que existir todas las formas que abrevia: de «(으)ㄴ/는», 은, ㄴ y 는. */
    private fun token(token: String): Found = expand(token.trim('-')).minOfOrNull { form ->
        when {
            token.startsWith("-") || token.endsWith("-") -> if (isEnding(form) || isCopula(form)) Found.PIECE else Found.NO
            // N(이)냐고: con 이 es 이다 conjugado; sin él queda la terminación sola.
            "(이)" in token && (isEnding(form) || isCopula(form)) -> Found.PIECE
            // La segunda terminación, sin su guion: «-(으)면 (으)ㄹ수록».
            token.startsWith("(으)") && isEnding(form) -> Found.PIECE
            else -> word(form)
        }
    } ?: Found.PIECE

    private fun isEnding(body: String): Boolean {
        if (hasForm("-$body") || dictionary.exists("-$body-")) return true
        // -았을, -겠어요: una que va en medio y otra terminación.
        if (middles.any { body.length > it.length && body.startsWith(it) && isEnding(body.substring(it.length)) }) return true
        // -을지도, -기는커녕, -어하다: una terminación y lo que se le pega.
        return (1 until body.length).any { i ->
            val head = body.substring(0, i)
            val tail = body.substring(i)
            val fits = tail in AFTER_ANY || ((tail in AFTER_NOUN || tail in particles) && NOUN_ENDINGS.any(head::endsWith)) ||
                (tail.length > 1 && tail.endsWith("다") && tail in tails)
            fits && hasForm("-$head")
        }
    }

    /** También con su otra forma (-을 y -ㄹ), menos -읍니다, que es como se escribía antes de 1988. */
    private fun hasForm(form: String): Boolean =
        form in forms || (!form.startsWith("-읍니") && DictionaryExplain.counterparts(form).any { it in forms })

    private fun word(word: String): Found {
        val bases = dictionary.baseForms(word)
        return when {
            word in tails || word in forms || word.removeSuffix("요") in tails || bases.any { it.form in tails } -> Found.PIECE
            bases.isNotEmpty() || word == "아니에요" || isCompound(word) -> Found.WORD
            else -> Found.NO
        }
    }

    /** Una palabra con su partícula o con 이다 (무엇입니까), o dos juntas (간접화법). */
    private fun isCompound(word: String): Boolean = (1 until word.length).any { i ->
        val head = word.substring(0, i)
        val tail = word.substring(i)
        (head in tails || dictionary.isWord(head)) &&
            (tail in particles || isCopula(tail) || (head.length > 1 && (tail in TERMS || (tail.length > 1 && dictionary.isWord(tail)))))
    }

    /** 이다 conjugado: 입니까, 인데, 이에요. */
    private fun isCopula(text: String): Boolean {
        if (text == "이" || text == "예요" || text == "이에요") return true
        val first = text.firstOrNull()?.let(Hangul::parts) ?: return false
        return first.initialJamo == 'ㅇ' && first.vowelJamo == 'ㅣ' && isEnding(first.finalJamo + text.drop(1))
    }

    private fun similar(alternative: String): String? = expand(alternative.replace("-", " ").trim()).firstNotNullOfOrNull { form ->
        val written = letters(form)
        if (written.length < MIN_LETTERS || written in spelled) null
        else spelled.entries.firstOrNull { (known, _) -> oneLetterApart(written, known) }?.value
    }

    private companion object {
        /** Con menos letras, casi cualquier cosa se parece a otra. */
        const val MIN_LETTERS = 4
        const val MAX_FORMS = 64
        val AFTER_ANY = setOf("도", "은", "는", "만", "요", "까지", "야")
        val AFTER_NOUN = setOf("에", "에는", "로", "를", "을", "이", "가", "의", "부터", "나", "이다")
        /** Las que hacen de sustantivo (-기, -음) y las de duda (-는지, -을지). */
        val NOUN_ENDINGS = listOf("기", "음", "ㅁ", "지")
        /** 피동사, 관형사형, 간접화법: los nombres de la gramática que el diccionario no trae. */
        val TERMS = setOf("사", "형", "법")
        val SPACES = Regex("""\s+""")
        val PARENS = Regex("""\(([^()]*)\)""")
        val BRACKETS = Regex("""\[[^\]]*]""")
        val LATIN_NOTES = Regex("""\([^)]*[A-Za-z][^)]*\)""")
        val SLASH_PARENS = Regex("""\(([가-힣ㄱ-ㅎ]+(?:/[가-힣ㄱ-ㅎ]+)+)\)""")
        /** 'ㅂ' 불규칙, ‘르’ 불규칙: el nombre de una letra. */
        val QUOTED_LETTER = Regex("""['‘"“「].['’"”」]""")
        val SYMBOLS = Regex("""[0-9&+?!.…'‘’"“”「」]""")
        val TAGS = Regex("""(?:A/V|V/A|A|V|N)(?=\s*[-(가-힣ㄱ-ㅎ]|\s|$)""")
        val NEXT_TAGGED = Regex("""/(?=(?:A/V|V/A|A|V|N)\s*-?)""")

        fun isKorean(c: Char) = Hangul.isSyllable(c) || Hangul.isJamo(c)

        /** «A-다고 하다, V-ㄴ/는다고 하다» son dos; sin notas, cifras ni las marcas A, V y N. */
        fun alternatives(label: String): List<String> =
            label.replace(BRACKETS, "").replace(LATIN_NOTES, "").replace(QUOTED_LETTER, " ").replace(SYMBOLS, "").replace('~', '-').replace(SLASH_PARENS, "$1")
                .split(',', '|', ';').flatMap { it.split(NEXT_TAGGED) }
                .map { it.replace(TAGS, " ").replace(Regex("""-\s+"""), "-").trim() }
                .filter { it.any(::isKorean) }

        /** Todas las formas que abrevia: con y sin lo que va entre paréntesis, y cada una de las separadas con «/». */
        fun expand(text: String): List<String> {
            var out = listOf(text)
            while (true) {
                val parens = out.firstNotNullOfOrNull { PARENS.find(it) } ?: break
                out = out.flatMap { listOf(it.replace(parens.value, parens.groupValues[1]), it.replace(parens.value, "")) }.distinct().take(MAX_FORMS)
            }
            return out.flatMap { form ->
                form.split(' ').fold(listOf("")) { before, token -> before.flatMap { b -> slashes(token).map { "$b $it" } }.take(MAX_FORMS) }
            }.map { joined(it.trim()) }.filter { it.isNotEmpty() }.distinct()
        }

        /** «아/어서»: 아서 y 어서; «은/는»: 은 y 는. */
        fun slashes(token: String): List<String> {
            val options = token.split('/').filter { it.isNotEmpty() }
            if (options.size < 2) return listOf(token.replace("/", ""))
            val last = options.last()
            val shared = options.dropLast(1).all { it.length == 1 } && last.length > 1 && !last.startsWith(options.first())
            return if (shared) options.dropLast(1).map { it + last.drop(1) } + last else options
        }

        /** Las letras sueltas, con la sílaba de antes: 으ㄹ → 을. */
        fun joined(text: String): String = text.fold("") { before, c -> (if (Hangul.isJamo(c)) Hangul.addFinal(before, c) else null) ?: (before + c) }

        /** Letra por letra, sin espacios ni guiones: -은 적 → ㅇㅡㄴㅈㅓㄱ. */
        fun letters(text: String): String = buildString {
            for (c in text) {
                val p = Hangul.parts(c)
                if (p != null) append(p.initialJamo).append(p.vowelJamo).append(p.finalJamo) else if (Hangul.isJamo(c)) append(c)
            }
        }

        /** Una letra cambiada, de más o de menos. */
        fun oneLetterApart(a: String, b: String): Boolean {
            if (a == b || abs(a.length - b.length) > 1) return false
            val same = a.commonPrefixWith(b).length
            val restA = a.substring(same)
            val restB = b.substring(same)
            return when {
                restA.length == restB.length -> restA.drop(1) == restB.drop(1)
                restA.length > restB.length -> restA.drop(1) == restB
                else -> restA == restB.drop(1)
            }
        }
    }
}
