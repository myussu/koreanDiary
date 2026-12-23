package com.jorge.koreandiary.dictionary

/**
 * ¿Una palabra de la oración es este sustantivo con sus partículas? Sin diccionario ni analizador, para no
 * ver 일 en 내일 ni 물 en 선물. La partícula tiene que encajar con lo que va antes (차가, 물이): por eso
 * 차이 no es 차 + 이.
 */
internal object NounParticles {

    // Las del lematizador y otras que van tras un sustantivo y ahí no están.
    private val ALL = (Lemmatizer.PARTICLES + "한테서 에게서 조차 마저 대로 커녕 이든지 든지".split(" ")).sortedByDescending { it.length }

    private val TOKEN = Regex("[가-힣0-9A-Za-z]+")

    /** ¿[tail], lo que va pegado a [noun], son solo partículas, una o varias (에서는, 까지만)? Vacío también vale. */
    fun follow(noun: String, tail: String): Boolean =
        tail.isEmpty() || ALL.any { p -> tail.startsWith(p) && fits(noun, p) && follow(p, tail.substring(p.length)) }

    /**
     * Dónde empieza [form] como palabra entera en [text] (일이, 물은), también pegada a su número (3개를);
     * -1 si no está o si solo está dentro de otra palabra.
     */
    fun wholeWord(text: String, form: String): Int {
        if (form.isEmpty()) return -1
        for (m in TOKEN.findAll(text)) {
            val at = m.value.indexOf(form)
            if (at < 0 || !m.value.take(at).all(Char::isDigit)) continue
            if (follow(form, m.value.substring(at + form.length))) return m.range.first + at
        }
        return -1
    }

    /** Tras consonante van 이, 은, 을, 과 y 으로; tras vocal, 가, 는, 를, 와 y 로 (로 también tras ㄹ). */
    private fun fits(before: String, particle: String): Boolean = when (particle.first()) {
        '이', '은', '을', '과', '으' -> Hangul.hasFinal(before)
        '가', '는', '를', '와', '랑', '나', '예', '야', '라', '였' -> !Hangul.hasFinal(before)
        '로' -> !Hangul.hasFinal(before) || Hangul.finalOf(before) == "ㄹ"
        else -> true
    }
}
