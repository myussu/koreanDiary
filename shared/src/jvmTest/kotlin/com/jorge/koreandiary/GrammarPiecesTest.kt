package com.jorge.koreandiary

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.jorge.koreandiary.conversation.ExternalAskedItem
import com.jorge.koreandiary.conversation.ExternalUsedItem
import com.jorge.koreandiary.data.ExternalStudyAction
import com.jorge.koreandiary.data.ItemRef
import com.jorge.koreandiary.data.RecordedReview
import com.jorge.koreandiary.data.StudyRepository
import com.jorge.koreandiary.data.db.AppDatabase
import com.jorge.koreandiary.data.db.EventKind
import com.jorge.koreandiary.data.db.ItemType
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.dictionary.LexicalIntegrity
import com.jorge.koreandiary.srs.Fsrs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-26: la gramática que trae la IA se marca si no existe, sin marcar las que los libros escriben por partes. */
class GrammarPiecesTest {

    private val dictionary = KiwiFixtures.dictionary
    private val empty = StandardCatalog { emptyList() }

    private fun check(pattern: String) = LexicalIntegrity.checkGrammar(pattern, dictionary, empty)

    @Test
    fun theFormsThatBooksWriteAreNotMarked() {
        val books = listOf(
            // Una terminación y palabras que el diccionario tiene por separado.
            "-(으)ㄹ 거예요", "-을 거야", "-(으)ㄴ 점", "-다는 점", "-(으)ㄹ 줄 알다", "-(으)ㄴ/는 덕분에", "-(으)ㄹ 정도로", "-다 보면", "V-지 마세요",
            "V-는 게 어때요?", "N(이)라고 (해서) 다 A-(으)ㄴ/V-는 아니다", "V-(으)ㄹ 줄 알다[모르다]", "A/V-아야/어야 할 텐데(요)",
            // Terminaciones que se juntan: el pasado, -겠-, una partícula.
            "-겠어요", "V-았다가/었다가", "A/V-았을/었을 때", "A/V-기는커녕", "A/V-(으)ㄹ지도 몰라요", "A-아/어하다", "-(으)ㄴ가요?",
            // Varias en una, con las marcas y las notas del libro.
            "A-다고 하다, V-ㄴ/는다고 하다, N(이)라고 하다", "A-(으)냐고 하다[묻다], V-느냐고 하다[묻다], N(이)냐고 하다[묻다]",
            "V-이/히/리/기/우- (사동 / Causative)", "N은/는 A-다는 점이다", "N만 하다", "N에서 N까지", "N(이)나 1 & 2",
            // Conectores, preguntas y títulos de lección.
            "그래서", "못 V", "무엇입니까?", "무엇이든(지), 무슨 N(이)든(지)", "간접화법", "'ㅂ' 불규칙", "피동사", "N이/가 아니에요",
        )
        assertEquals(emptyList<String>(), books.filterNot { check(it).verified })
    }

    @Test
    fun aMisreadGrammarIsMarkedAndSaysWhichOneItLooksLike() {
        val expected = mapOf(
            "-느라구" to "-느라고",
            "-기 위헤서" to "-기 위해서",
            "-거등요" to "-거든요",
            "-(으)ㄹ 번하다" to "-을 뻔하다",
            "-(으)ㄴ 체로" to "-은 채로",
            // Cada pieza existe (안다 es «abrazar»), pero cambiando una letra es -지 않다.
            "-지 안다" to "-지 않다",
        )
        assertEquals(expected, expected.keys.associateWith { check(it).takeUnless { c -> c.verified }?.similar })
    }

    @Test
    fun aGrammarThatLooksLikeNoneIsOnlyMarked() {
        for (pattern in listOf("-다는 졈", "에 데해서", "-갥뷁", "-다시피가")) {
            assertEquals(pattern, false, check(pattern).verified)
            assertNull(pattern, check(pattern).similar)
        }
        // Como se escribía antes de 1988: hoy es -습니다.
        assertEquals(false, check("-읍니다").verified)
        assertEquals(true, check("-습니다").verified)
    }

    @Test
    fun theOneYouAlreadyHadNoDoubtAboutHasNoSuggestion() {
        assertNull(check("-(으)ㄹ 거예요").similar)
        assertNull(check("-느라고").similar)
    }

    @Test
    fun theExternalChatMarksItButStillAddsIt() = runBlocking {
        withRepository { repo, db ->
            val used = listOf(
                ExternalUsedItem("-느라구", "gramatica", correct = true),
                ExternalUsedItem("-(으)ㄹ 거예요", "gramatica", correct = true),
                ExternalUsedItem("꽐뢀", "sustantivo", correct = true),
            )
            val asked = listOf(ExternalAskedItem("-는 바람애", "gramatica"))

            val preview = repo.previewExternalChat(used, asked)
            assertEquals(ExternalStudyAction.ADD_NEW, preview.usedActions["-느라구" to true])
            assertEquals(ExternalStudyAction.ADD_NEW, preview.askedActions["-는 바람애" to true])
            assertEquals("solo gramática: una palabra va a «Por revisar»", setOf("-느라구", "-는 바람애"), preview.unverifiedGrammar)

            repo.applyExternalChat(sessionId = 1L, used = used, asked = asked, now = 1_000L)
            assertNotNull(db.studyDao().findGrammar("-느라구"))
            assertNotNull(db.studyDao().findGrammar("-는 바람애"))
            // Ya está en tu lista: la vista previa no la vuelve a marcar, pero Estudio sí.
            assertTrue(repo.previewExternalChat(used, asked).unverifiedGrammar.isEmpty())
            assertEquals(setOf("-느라구", "-는 바람애"), repo.unverifiedGrammar(db.studyDao().allGrammar().map { it.pattern }))
        }
    }

    @Test
    fun theReviewPanelMarksOnlyTheGrammarThatCameInWithThatReview() = runBlocking {
        withRepository { repo, _ ->
            fun review(id: Long, type: String, label: String, kind: String) =
                RecordedReview(ItemRef(type, id), label, null, kind, Fsrs.Rating.GOOD.value, at = 0, pageId = 1)
            val reviews = listOf(
                review(1, ItemType.GRAMMAR, "-느라구", EventKind.DISCOVERED),
                review(2, ItemType.GRAMMAR, "-는데", EventKind.DISCOVERED),
                // La que ya tenías y la palabra no son cosa de este aviso.
                review(3, ItemType.GRAMMAR, "-갥뷁", EventKind.INCORRECT),
                review(4, ItemType.WORD, "꽐뢀", EventKind.DISCOVERED),
            )
            assertEquals(setOf("-느라구"), repo.unverifiedNewGrammar(reviews))
        }
    }

    private suspend fun withRepository(block: suspend (StudyRepository, AppDatabase) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).build()
        try {
            block(StudyRepository(db, empty, dictionary), db)
        } finally {
            db.close()
        }
    }
}
