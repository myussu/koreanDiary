package com.jorge.koreandiary

import com.jorge.koreandiary.ai.PromptItem
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.conversation.TargetHelp
import com.jorge.koreandiary.review.ClozeKind
import com.jorge.koreandiary.review.DictionaryCloze
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Una oración solo vale para una palabra si la usa de verdad (D-14). Antes bastaba con que las letras
 * estuvieran en la oración: la tarjeta de 일 llevaba una con 내일 y la de 물, una con 선물; y en la
 * conversación, una ayuda con 내일 contaba como que te había mostrado 일.
 */
class WordInSentenceTest {

    private val dictionary = KiwiFixtures.dictionary

    private fun mentions(sentence: String, form: String, verb: Boolean = false) =
        WorkbookCards.mentions(sentence, form, verb, dictionary, null)

    @Test
    fun aWordInsideAnotherOneIsNotThatWord() {
        val foreign = listOf(
            "일" to "내일 만나요.", "일" to "생일 축하해요.", "일" to "일요일에 가요.",
            "물" to "친구에게 선물을 줬어요.", "물" to "눈물이 나요.",
            "배" to "어제 택배를 받았어요.", "배" to "배고파요.",
            "말" to "정말 좋아요.", "말" to "주말에 만나요.",
            "개" to "무지개가 떴어요.", "분" to "기분이 좋아요.", "차" to "차이가 있어요.", "차" to "물이 차가워요.",
            "때" to "비 때문에 늦었어요.", "번" to "번호가 뭐예요?", "안" to "안녕하세요.", "집" to "집중해요.",
            // Con dos sílabas también: 아이 no está en 아이스크림 ni 모자 en 모자라요.
            "아이" to "아이스크림을 먹었어요.", "모자" to "돈이 모자라요.", "학생" to "저는 대학생이에요.",
            // Un verbo que solo empieza igual que lo que sale de otra palabra: 원 (la moneda), 피 (la sangre).
            "원" to "저는 커피를 원해요.", "피" to "차를 피했어요.",
        )
        foreign.forEach { (form, sentence) ->
            assertFalse("$form no está en «$sentence»", mentions(sentence, form))
            assertEquals("Sin la palabra no se resalta otra: $form en «$sentence»", form, WorkbookCards.surfaceIn(sentence, form, false, dictionary, null))
        }
        // Con el verbo igual: 가지다 no está en «여러 가지».
        assertFalse(mentions("여러 가지 음식을 먹었어요.", "가지다", verb = true))
        assertFalse(mentions("가방을 샀어요.", "가다", verb = true))
    }

    @Test
    fun theWordItselfStillCountsHoweverItIsWritten() {
        val own = listOf(
            Triple("일", "일이 많아요.", "일이"), Triple("일", "매일 일해요.", "일해요"), Triple("물", "물 좀 주세요.", "물"),
            Triple("물", "차가운 물을 마셔요.", "물을"), Triple("말", "친구가 말했어요.", "말했어요"), Triple("잘", "아주 잘했어요.", "잘했어요"),
            // 배가 y 개가 también son palabras raras: aquí son 배 + 가 y 개 + 가.
            Triple("배", "배가 고파요.", "배가"), Triple("개", "개가 짖어요.", "개가"), Triple("개", "사과 3개를 샀어요.", "3개를"),
            Triple("공부", "어제 공부했어요.", "공부했어요"), Triple("준비", "다 준비됐어요.", "준비됐어요"), Triple("필요", "도움이 필요해요.", "필요해요"),
            Triple("친구", "친구들이랑 놀았어요.", "친구들이랑"), Triple("도서관", "도서관까지만 가요.", "도서관까지만"),
            Triple("사람", "저는 한국사람이에요.", "한국사람이에요"), Triple("시간", "3시간 동안 기다렸어요.", "3시간"),
        )
        own.forEach { (form, sentence, surface) ->
            assertTrue("$form está en «$sentence»", mentions(sentence, form))
            assertEquals(surface, WorkbookCards.surfaceIn(sentence, form, false, dictionary, null))
        }
        assertTrue(mentions("너무 긴장됐는데 잘했나 봐요.", "긴장되다", verb = true))
        assertEquals("만났어요", WorkbookCards.surfaceIn("어제 친구를 만났어요.", "만나다", true, dictionary, null))
    }

    @Test
    fun whatTheDictionaryLacksIsStillFoundAsWritten() {
        // Un nombre propio y una expresión de varias palabras: el diccionario no las tiene.
        assertTrue(mentions("뉴욕에서 살아요.", "뉴욕"))
        assertTrue(mentions("이 옷이 정말 마음에 들어요.", "마음에 들다", verb = true))
        assertFalse(mentions("학교에 갔어요.", "뉴욕"))
    }

    @Test
    fun theStudyCardDropsAForeignSentence() {
        val card = WorkbookCards.studyWordCard("배", "sustantivo", "pera", "1급", "어제 택배를 받았어요.", dictionary, null, null, "2026-12")
        assertEquals("", card.sentence)
        val good = WorkbookCards.studyWordCard("배", "sustantivo", "pera", "1급", "시장에서 배를 샀어요.", dictionary, null, null, "2026-12")
        assertEquals("시장에서 배를 샀어요.", good.sentence)
        assertEquals("배를", good.surface)
    }

    /** Con el analizador decide la oración: lo que devolvió Kiwi de verdad ([KiwiFixtures]). */
    @Test
    fun theAnalyzerDecidesWhenItIsThere() {
        fun found(sentence: String, form: String) =
            DictionaryCloze.mention(dictionary, sentence, form, ClozeKind.WORD, KiwiFixtures.analyzer) != null
        assertTrue(found("일반적으로 늦어지면 연락해요.", "일반"))
        assertTrue(found("일반적으로 늦어지면 연락해요.", "연락"))
        assertTrue(found("주말에 산에 갔어요.", "산"))
        assertFalse(found("일반적으로 늦어지면 연락해요.", "일"))
        assertFalse(found("닭고기를 먹어요.", "고기"))
        assertFalse(found("우리 나라도 겨울에는 추워요.", "나"))
        assertFalse(found("음악을 들어요.", "들"))
    }

    @Test
    fun aHintOnlyCountsAsHelpForTheWordItShows() {
        val targets = listOf(PromptItem("w1", "일", "sustantivo"), PromptItem("w2", "물", "sustantivo"), PromptItem("w3", "차", "sustantivo"))
        assertEquals(emptySet<String>(), TargetHelp.shown(targets, listOf("내일 선물을 살 거예요. 큰 차이는 없어요.")))
        assertEquals(setOf("w1", "w2"), TargetHelp.shown(targets, listOf("일이 끝나면 물을 마셔요.")))
        assertEquals(setOf("w3"), TargetHelp.shown(targets, listOf("차에서는 자요.")))
        assertTrue(TargetHelp.stemIn("개", "사과 3개만 주세요"))
        assertFalse(TargetHelp.stemIn("일", "일요일"))
    }
}
