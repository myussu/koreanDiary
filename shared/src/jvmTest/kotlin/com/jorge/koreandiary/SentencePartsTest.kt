package com.jorge.koreandiary

import com.jorge.koreandiary.ai.ReviewStatus
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.ai.WorkbookReview
import com.jorge.koreandiary.ai.WorkbookReviewItem
import com.jorge.koreandiary.anki.SentenceOrigin
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.workbook.SentenceParts
import com.jorge.koreandiary.workbook.WorkbookPractice
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Una tarjeta por oración (Jorge, 2026-11-30: las cuatro respuestas modelo de un ejercicio salían juntas en
 * una tarjeta de Anki, con los números ① … ④ y la flecha del ejemplo del libro).
 */
class SentencePartsTest {

    // Lo que devolvió la IA para su página (captura del celular).
    private val fourKo = "① 제 친구의 장점은 부지런하다는 점입니다. ② 제 친구의 장점은 책임감이 강하다는 점입니다. " +
        "③ 제 친구의 장점은 다른 사람을 잘 도와준다는 점입니다. ④ 제 친구의 장점은 약속 시간을 잘 지킨다는 점입니다."
    private val fourEn = "① One advantage of my friend is that they are diligent. ② One advantage of my friend is that they are very responsible. " +
        "③ One advantage of my friend is that they help others well. ④ One advantage of my friend is that they keep appointments well."

    @Test
    fun numberedPartsBecomeSentences() {
        val parts = SentenceParts.split(fourKo)
        assertEquals(listOf("1", "2", "3", "4"), parts.map { it.mark })
        assertEquals("제 친구의 장점은 부지런하다는 점입니다.", parts[0].text)
        assertEquals("제 친구의 장점은 약속 시간을 잘 지킨다는 점입니다.", parts[3].text)
        assertEquals("One advantage of my friend is that they keep appointments well.", SentenceParts.translations(parts, fourEn)[3])
    }

    @Test
    fun theBookArrowIsDropped() {
        val parts = SentenceParts.split("→ 이 책으로 공부할 때 어려운 점은 모르는 단어가 너무 많다는 것이다.")
        assertEquals(listOf("이 책으로 공부할 때 어려운 점은 모르는 단어가 너무 많다는 것이다."), parts.map { it.text })
        assertEquals(
            listOf("The difficult point when studying with this book is that there are too many unknown words."),
            SentenceParts.translations(parts, "→ The difficult point when studying with this book is that there are too many unknown words."),
        )
    }

    @Test
    fun dialoguesListsAndLinesAreSplitToo() {
        val dialogue = SentenceParts.split("가: 주말에 뭐 했어요? 나: 집에서 쉬었어요.")
        assertEquals(listOf("A", "B"), dialogue.map { it.mark })
        assertEquals(listOf("What did you do on the weekend?", "I rested at home."), SentenceParts.translations(dialogue, "A: What did you do on the weekend? B: I rested at home."))
        assertEquals(listOf("학교에 가요.", "친구를 만나요."), SentenceParts.sentences("1) 학교에 가요. 2) 친구를 만나요."))
        assertEquals(listOf("학교에 가요.", "친구를 만나요."), SentenceParts.sentences("학교에 가요.\n친구를 만나요."))
        // No son marcas: un decimal ni «나:» dentro de una palabra.
        assertEquals(1, SentenceParts.split("물 1.5리터를 마셨어요.").size)
        assertEquals(1, SentenceParts.split("사과 하나: 천 원이에요.").size)
        // Si no se sabe qué traducción va con qué oración, ninguna.
        assertEquals(listOf("", ""), SentenceParts.translations(SentenceParts.split("① 가요. ② 와요."), "They go and come."))
    }

    @Test
    fun eachSentenceIsItsOwnAnkiCard() {
        val hints = WorkbookParser.parseHints(
            """{"ejercicios": [
                 {"n": "1", "e": "x", "p": [], "r": ${org.json.JSONObject.quote(fourKo)}, "rt": ${org.json.JSONObject.quote(fourEn)}},
                 {"n": "2", "e": "x", "p": [], "r": "→ 이 책으로 공부할 때 어려운 점은 모르는 단어가 너무 많다는 것이다.", "rt": "→ The difficult point is that there are too many unknown words."}],
                "vocab": [{"f": "단어", "t": "n", "s": "palabra", "en": "word", "o": "① 책이 너무 어려워요. ② 모르는 단어가 너무 많아.", "ot": "① The book is too hard. ② There are too many words I do not know."}]}"""
        )
        val sentences = WorkbookCards.sentences(hints, review = null, lessons = emptyList(), dictionary = null, analyzer = null, source = "Workbook", month = "2026-11")
        assertEquals(5, sentences.size)
        assertEquals(List(5) { SentenceOrigin.MODEL }, sentences.map { it.origin })
        assertEquals("제 친구의 장점은 책임감이 강하다는 점입니다.", sentences[1].card.sentence)
        assertEquals("One advantage of my friend is that they are very responsible.", sentences[1].card.translation)
        assertEquals("이 책으로 공부할 때 어려운 점은 모르는 단어가 너무 많다는 것이다.", sentences[4].card.sentence)
        assertEquals("The difficult point is that there are too many unknown words.", sentences[4].card.translation)
        // La palabra va con la oración que la usa, no con las dos.
        val word = WorkbookCards.words(hints, dictionary = null, catalog = null, analyzer = null, source = "Workbook", month = "2026-11").single().card
        assertEquals("모르는 단어가 너무 많아.", word.sentence)
        assertEquals("There are too many words I do not know.", word.translation)
        assertEquals("단어가", word.surface)
    }

    @Test
    fun onlyTheSentencesThatChangedArePracticedAndNoted() {
        val item = WorkbookReviewItem(
            number = "1",
            written = "① 학교에 가요. ② 친구을 만났어요.",
            status = ReviewStatus.FIX,
            corrected = "① 학교에 가요. ② 친구를 만났어요.",
            natural = null,
            explanation = "Después de vocal, 를.",
            translation = "① I go to school. ② I met a friend.",
        )
        val review = WorkbookReview(listOf(item), emptyList())
        val drill = WorkbookPractice.drill(review)
        assertEquals(listOf("친구를 만났어요."), drill.map { it.target })
        assertEquals("친구를", drill.single().fix)
        assertEquals("친구을 만났어요.", drill.single().original)

        val hints = WorkbookParser.parseHints("""{"ejercicios": [{"n": "1", "e": "x", "p": [], "r": ""}], "vocab": []}""")
        val cards = WorkbookCards.sentences(hints, review, lessons = emptyList(), dictionary = null, analyzer = null, source = "Workbook", month = "2026-11")
        assertEquals(listOf("학교에 가요.", "친구를 만났어요."), cards.map { it.card.sentence })
        assertEquals(listOf("I go to school.", "I met a friend."), cards.map { it.card.translation })
        // La nota de la corrección va solo en la oración que cambió.
        assertEquals(emptyList<String>(), cards[0].card.grammar.map { it.body })
        assertEquals(listOf("Escribiste «친구을 만났어요.». Después de vocal, 를."), cards[1].card.grammar.map { it.body })
    }

    @Test
    fun multiTurnDialoguesMatchTranslationsAndCounterpartsByOccurrence() {
        val ko = "가: 안녕하세요? 나: 네, 안녕하세요. 가: 어디 가요? 나: 학교에 가요."
        val en = "A: Hello? B: Yes, hello. A: Where are you going? B: I'm going to school."
        val written = SentenceParts.split("가: 안녕하세요? 나: 네, 안녕하세요. 가: 어디에 가요? 나: 학교에 가요.")
        val corrected = SentenceParts.split(ko)

        assertEquals(listOf("A", "B", "A", "B"), corrected.map { it.mark })
        assertEquals(
            listOf("Hello?", "Yes, hello.", "Where are you going?", "I'm going to school."),
            SentenceParts.translations(corrected, en),
        )
        // El segundo turno de 가 debe emparejarse con el segundo turno de 가, no con el primero.
        assertEquals("어디에 가요?", SentenceParts.counterpart(written, corrected, 2))
        assertEquals("학교에 가요.", SentenceParts.counterpart(written, corrected, 3))
    }
}
