package com.jorge.koreandiary

import com.jorge.koreandiary.ai.FixedResponses
import com.jorge.koreandiary.ai.Prompts
import com.jorge.koreandiary.ai.WorkbookParser
import com.jorge.koreandiary.anki.CardAudio
import com.jorge.koreandiary.anki.GrammarNote
import com.jorge.koreandiary.anki.MaruCards
import com.jorge.koreandiary.anki.SentenceCard
import com.jorge.koreandiary.anki.SentenceEdit
import com.jorge.koreandiary.anki.SentenceOrigin
import com.jorge.koreandiary.anki.SentenceWord
import com.jorge.koreandiary.anki.WordCard
import com.jorge.koreandiary.anki.WordEdit
import com.jorge.koreandiary.anki.WorkbookCards
import com.jorge.koreandiary.data.standard.StandardCatalog
import com.jorge.koreandiary.listen.PcmAudio
import com.jorge.koreandiary.listen.Wav
import com.jorge.koreandiary.workbook.LessonContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * Las tarjetas que el workbook manda a AnkiDroid, en el formato de Maru (pedido por Jorge el 2026-11-30):
 * mismos campos y mismo HTML que las notas «Maru Korean» y «Maru Korean Sentence» que ya tiene en Anki.
 */
class AnkiCardsTest {

    @Test
    fun aWordNoteLooksLikeMaruOnes() {
        // Como una nota real de su mazo «Coreano::2 Media::Words», hecha por Maru.
        val fields = MaruCards.wordFields(
            WordCard(word = "의도", surface = "의도는", meaningEn = "intention; purpose; aim", meaningEs = "intención",
                pos = "noun", sentence = "헬레틱으로 만드려는 의도는 맞을 거야.", translation = "The intention is probably right.", source = "Brave"),
            wordAudio = "[sound:diario_a.wav]", sentenceAudio = "[sound:diario_b.wav]",
        )
        assertEquals(MaruCards.WORD_FIELDS.toSet(), fields.keys)
        assertEquals("의도", fields["Word"])
        assertEquals("헬레틱으로 만드려는 <b>의도는</b> 맞을 거야.", fields["Sentence"])
        assertEquals("intention; purpose; aim", fields["Meaning"])
        assertEquals("intención", fields["MeaningEs"])
        assertEquals("[sound:diario_a.wav]", fields["WordAudio"])
        assertEquals("[sound:diario_b.wav]", fields["SentenceAudio"])
        // Sin tarjeta inversa, como sus notas de Maru.
        assertEquals("", fields["Reverse"])
        // El orden de los campos lo da la nota en Anki.
        assertEquals(listOf("의도", "intención", ""), MaruCards.inOrder(listOf("Word", "MeaningEs", "Inexistente"), fields))
    }

    @Test
    fun withoutASentenceItsAudioAndTranslationStayEmpty() {
        val fields = MaruCards.wordFields(WordCard(word = "장점", translation = "x"), sentenceAudio = "[sound:s.wav]")
        assertEquals("", fields["Sentence"])
        assertEquals("", fields["Translation"])
        assertEquals("", fields["SentenceAudio"])
    }

    @Test
    fun textIsEscapedLikeMaru() {
        val fields = MaruCards.wordFields(WordCard(word = "a<b>", meaningEn = "to study <hard> & more"))
        assertEquals("a&lt;b&gt;", fields["Word"])
        assertEquals("to study &lt;hard&gt; &amp; more", fields["Meaning"])
    }

    @Test
    fun theSentenceNoteHasMarusWordsAndGrammarBlocks() {
        val fields = MaruCards.sentenceFields(
            SentenceCard(
                sentence = "뇌가 망가지는 것에는 변함이 없다",
                translation = "The brain breaking down doesn't change.",
                words = listOf(SentenceWord("뇌", "뇌가", "뇌 + 가 (sujeto)", "brain", "cerebro"), SentenceWord("변함", meaningEs = "cambio")),
                grammar = listOf(GrammarNote("-는 것", "convierte el verbo en sustantivo"), GrammarNote("", "una nota sin forma")),
            ),
            audio = "[sound:x.wav]",
        )
        assertEquals(MaruCards.SENTENCE_FIELDS.toSet(), fields.keys)
        assertEquals(
            "<div><b>뇌가</b> <span class=\"base\">(뇌)</span> — brain · cerebro<div class=\"form\">뇌 + 가 (sujeto)</div></div>" +
                "<div><b>변함</b> — cambio</div>",
            fields["Words"],
        )
        assertEquals("<div><b>-는 것</b>: convierte el verbo en sustantivo</div><div>una nota sin forma</div>", fields["Grammar"])
        assertEquals("[sound:x.wav]", fields["SentenceAudio"])
    }

    @Test
    fun tagsFollowMaru() {
        assertEquals("game::Elden_Ring", MaruCards.tag(" game::Elden Ring "))
        assertEquals("pos::bound-noun", MaruCards.posTag("bound noun"))
        assertEquals(listOf("diario", "added::2026-11"), MaruCards.tags(listOf("diario", " diario", "", "added::2026-11")))
    }

    @Test
    fun theDuplicateKeyIsAnkiDroidsChecksum() {
        // Anki: int(sha1("hello")[:8], 16); el HTML no cuenta.
        assertEquals(0xaaf4c61dL, MaruCards.checksum("hello"))
        assertEquals(MaruCards.checksum("hello"), MaruCards.checksum("<b>hello</b>"))
        assertEquals("a & b", MaruCards.plain("a &amp; b"))
    }

    @Test
    fun theNoteTypesAreMarusVersionThree() {
        assertEquals(3, MaruCards.WORD_MODEL_VERSION)
        assertEquals(14, MaruCards.WORD_FIELDS.size)
        assertEquals("Usage", MaruCards.WORD_FIELDS.last())
        assertEquals(listOf("MeaningEs", "Usage"), MaruCards.WORD_ADDED_FIELDS)
        assertTrue(MaruCards.WORD_NOTE_TYPE.css.startsWith("/* maru-model-v3 */\n"))
        assertTrue(MaruCards.WORD_NOTE_TYPE.css.contains(".usage {"))
        assertTrue(MaruCards.SENTENCE_NOTE_TYPE.css.contains("maru-sentence-v2 "))
        assertEquals(listOf("Korean → English", "English → Korean"), MaruCards.WORD_NOTE_TYPE.templates.map { it.name })
        assertTrue(MaruCards.WORD_NOTE_TYPE.templates[0].back.contains("{{#Usage}}<div class=\"usage ko\">{{Usage}}</div>{{/Usage}}"))
        assertFalse(MaruCards.WORD_NOTE_TYPE.templates[0].front.contains("Usage"))
        assertTrue(MaruCards.WORD_NOTE_TYPE.templates[1].front.startsWith("{{#Reverse}}"))
        assertFalse("Usage no debe ir en el anverso de la tarjeta inversa", MaruCards.WORD_NOTE_TYPE.templates[1].front.contains("Usage"))
        assertTrue(MaruCards.WORD_NOTE_TYPE.templates[1].back.contains("{{#Usage}}<div class=\"usage ko\">{{Usage}}</div>{{/Usage}}"))
        assertEquals(listOf("Sentence"), MaruCards.SENTENCE_NOTE_TYPE.templates.map { it.name })
    }

    // ───────────────────────────── las tarjetas de una página ─────────────────────────────

    private val hints = WorkbookParser.parseHints(
        """{"ejercicios": [{"n": "1", "e": "Completa", "p": [{"f": "-는데", "t": "c", "u": "Para dar contexto.", "k": "숙제를 하는데 친구가 왔어요.", "en": "While I was doing homework, a friend came."}],
             "r": "숙제를 하느라고 못 갔어요.", "rt": "I couldn't go because I was doing homework."}],
            "vocab": [{"f": "학교", "t": "n", "s": "colegio", "en": "school", "o": "학교에 가느라고 바빴어요.", "ot": "I was busy going to school."},
                      {"f": "만나다", "t": "v", "s": "ver", "en": "to meet", "o": "친구를 만났어요.", "ot": "I met a friend."},
                      {"f": "숙제", "t": "n", "s": "tarea"}],
            "gram": [{"f": "-느라고", "s": "por estar haciendo", "foco": true, "d": "titulo"}], "unidad": 5}"""
    )

    @Test
    fun theWordsComeWithTheDictionaryAndThePageSentence() {
        val catalog = StandardCatalog { name -> if (name == "vocab.tsv") listOf("1\t1\t학교\t명사\t\t") else emptyList() }
        val words = WorkbookCards.words(hints, KiwiFixtures.dictionary, catalog, analyzer = null, source = "Workbook 4A · unidad 5", month = "2026-11")
        assertEquals(listOf("학교", "만나다", "숙제"), words.map { it.card.word })
        val school = words[0].card
        assertEquals("school", school.meaningEn)
        assertEquals("noun", school.pos)
        assertEquals("학꾜", school.pronunciation)
        assertEquals("1급", school.level)
        // Del diccionario («escuela, colegio»), y de ahí la traducción que dijo la IA (D-22).
        assertEquals("colegio", school.meaningEs)
        assertEquals("학교에", school.surface)
        assertEquals("I was busy going to school.", school.translation)
        assertEquals(listOf("diario", "diario::workbook", "pos::noun", "added::2026-11"), school.tags)
        // El verbo se resalta conjugado.
        assertEquals("만났어요", words[1].card.surface)
        assertEquals("verb", words[1].card.pos)
        // La IA dijo «ver»: el significado del diccionario que lo dice es «encontrarse con alguien, verse» (D-31).
        assertEquals("verse" to false, words[1].card.meaningEs to words[1].meaningByAi)
        assertEquals("tarea" to false, words[2].card.meaningEs to words[2].meaningByAi)
        // Sin oración de la página, la tarjeta va sin oración.
        assertEquals("", words[2].card.sentence)
        assertTrue(words.all { it.preselected })
    }

    @Test
    fun aWordWithSeveralMeaningsGetsTheOneOfThePage() {
        val page = WorkbookParser.parseHints(
            """{"ejercicios": [], "vocab": [
                {"f": "눈", "t": "n", "s": "nieve", "en": "snow", "o": "눈이 많이 왔어요.", "ot": "It snowed a lot."},
                {"f": "타다", "t": "v", "s": "", "en": null, "o": "버스를 탔어요.", "ot": "I took the bus."}
            ]}"""
        )
        val (snow, ride) = WorkbookCards.words(page, KiwiFixtures.dictionary, catalog = null, analyzer = null, source = "Workbook", month = "2026-12").map { it.card }
        assertEquals("nieve", snow.meaningEs)
        // Sin significado de la IA decide el objeto, y el inglés es el de esa misma palabra.
        assertEquals("subir a (un vehículo)", ride.meaningEs)
        assertEquals(KiwiFixtures.dictionary.englishGloss("타다", 2), ride.meaningEn)
        // La tarjeta de la oración dice lo mismo que la de la palabra.
        val sentences = WorkbookCards.wordsOf(KiwiFixtures.dictionary, "눈이 많이 왔어요.", null, mapOf("눈" to "nieve"))
        assertEquals("nieve", sentences.first { it.word == "눈" }.meaningEs)
    }

    @Test
    fun aStudyCardKeepsTheSavedTypeAndMeaning() {
        fun card(form: String, kind: String, meaning: String?) = WorkbookCards.studyWordCard(
            form, kind, meaning, level = "desconocido", sentence = null, KiwiFixtures.dictionary, catalog = null, analyzer = null, month = "2026-12",
        )
        val big = card("크다", "adjetivo", "to be big;to grow")
        assertEquals("adjective", big.pos)
        assertEquals("", big.usage)
        assertEquals("to be big;to grow", big.meaningEs)
        assertEquals("grande", card("크다", "adjetivo", null).meaningEs)
        assertEquals("adverb", card("정말", "adverbio", "verdad").pos)
        assertEquals("verb", card("크다", "verbo", "crecer").pos)

        // «envolver» lo llenó la app desde el verbo: una tarjeta no mezcla dos palabras. Lo que escribiste tú se respeta.
        val cheap = card("싸다", "adjetivo", "envolver, empaquetar, empapelar, forrar")
        assertEquals("adjective" to "barato", cheap.pos to cheap.meaningEs)
        assertEquals("envolver un regalo", card("싸다", "adjetivo", "envolver un regalo").meaningEs)
        assertEquals("envolver, empaquetar, empapelar, forrar", card("싸다", "verbo", "envolver, empaquetar, empapelar, forrar").meaningEs)
    }

    @Test
    fun theSentencesPutYourCorrectedAnswersFirst() {
        val review = WorkbookParser.parseReview(
            """{"rev": [{"n": "1", "w": "숙제를 하느라고 못 가요.", "s": "fix", "c": "숙제를 하느라고 못 갔어요.", "nat": null, "x": "Pasado.", "tr": "I couldn't go because I was doing homework."}],
                "usados": []}"""
        )
        val sentences = WorkbookCards.sentences(hints, review, lessons = listOf("-느라고"), KiwiFixtures.dictionary, analyzer = null, source = "Workbook", month = "2026-11")
        // La respuesta corregida y la modelo son la misma oración: queda una, la tuya.
        assertEquals(listOf(SentenceOrigin.ANSWER, SentenceOrigin.HINT), sentences.map { it.origin })
        val answer = sentences[0]
        assertTrue(answer.preselected)
        assertFalse(sentences[1].preselected)
        assertEquals("숙제를 하느라고 못 갔어요.", answer.card.sentence)
        assertEquals("I couldn't go because I was doing homework.", answer.card.translation)
        // La gramática de la lección y, sin negrita, qué escribiste y por qué cambió.
        assertEquals(listOf("-느라고", ""), answer.card.grammar.map { it.head })
        assertEquals("Escribiste «숙제를 하느라고 못 가요.». Pasado.", answer.card.grammar[1].body)
        assertTrue(MaruCards.sentenceFields(answer.card)["Grammar"]!!.endsWith("<div>Escribiste «숙제를 하느라고 못 가요.». Pasado.</div>"))
        assertTrue(answer.card.words.any { it.word == "숙제" && it.meaningEs.isNotBlank() })
        assertEquals(listOf("diario", "sentence", "diario::workbook", "added::2026-11"), answer.card.tags)
        // El ejemplo de la pista explica su conector.
        assertEquals("-는데", sentences[1].card.grammar.last().head)
    }

    @Test
    fun aPageReadBeforeTheCardsAsksToBeReadAgain() {
        // Como las pistas y la revisión guardadas antes del 2026-11-30: sin "en", "o", "ot", "rt" ni "tr".
        val old = WorkbookParser.parseHints(
            """{"ejercicios": [{"n": "1", "e": "x", "p": [], "r": "숙제를 하느라고 못 갔어요."}],
                "vocab": [{"f": "학교", "t": "n", "s": "colegio"}]}"""
        )
        assertTrue(WorkbookCards.hintsLackCardData(old))
        assertFalse(WorkbookCards.hintsLackCardData(hints))
        val oldReview = WorkbookParser.parseReview("""{"rev": [{"n": "1", "w": "학교에 가요.", "s": "ok", "c": null, "nat": null, "x": "Bien."}], "usados": []}""")
        assertTrue(WorkbookCards.reviewLacksCardData(oldReview))
        assertFalse(WorkbookCards.reviewLacksCardData(null))
    }

    @Test
    fun theFixedResponsesBringWhatTheCardsNeed() {
        val fixed = WorkbookParser.parseHints(FixedResponses.answer(Prompts.workbookHints("4A", 4, listOf("-느라고"), LessonContext.Studied())))
        assertTrue(fixed.vocabExtras.values.all { !it.english.isNullOrBlank() && !it.sentence.isNullOrBlank() && !it.sentenceEnglish.isNullOrBlank() })
        assertTrue(fixed.exercises.all { it.answerEnglish.isNotBlank() })
        val review = WorkbookParser.parseReview(FixedResponses.answer(Prompts.workbookReview("4A", 4, fixed.exercises)))
        assertTrue(review.items.all { it.translation.isNotBlank() && it.fullSentence.isNotBlank() })
    }

    @Test
    fun blankFillingReviewUsesFullSentenceAndMatchesAnswerCounterparts() {
        val review = WorkbookParser.parseReview(
            """{"rev": [
                {"n": "1", "w": "만나느라고", "s": "ok", "c": null, "nat": null, "o": "어제 친구를 만나느라고 늦었어요.", "x": "Bien.", "tr": "Yesterday I was late because I was meeting a friend."},
                {"n": "2", "w": "① 학교에 가느라고 ② 친구을 만나느라고", "s": "fix", "c": "① 학교에 가느라고 ② 친구를 만나느라고", "nat": null,
                 "o": "① 아침에 학교에 가느라고 바빴어요. ② 저녁에 친구를 만나느라고 숙제를 못 했어요.", "x": "Después de vocal va 를.",
                 "tr": "① In the morning I was busy going to school. ② In the evening I couldn't do homework because I met a friend."}
            ], "usados": []}"""
        )
        val emptyHints = WorkbookParser.parseHints("""{"ejercicios": [{"n": "1", "e": "x", "p": [], "r": ""}], "vocab": []}""")
        val cards = WorkbookCards.sentences(emptyHints, review, lessons = listOf("-느라고"), KiwiFixtures.dictionary, analyzer = null, source = "Workbook", month = "2026-12")
        assertEquals(
            listOf(
                "어제 친구를 만나느라고 늦었어요.",
                "아침에 학교에 가느라고 바빴어요.",
                "저녁에 친구를 만나느라고 숙제를 못 했어요.",
            ),
            cards.map { it.card.sentence },
        )
        assertEquals("Yesterday I was late because I was meeting a friend.", cards[0].card.translation)
        // En la parte ① no cambió respecto de answerSentence, así que solo ② lleva la nota de corrección.
        assertTrue(cards[1].card.grammar.none { it.head.isEmpty() })
        assertEquals(listOf("Escribiste «친구를 만나느라고». Después de vocal va 를.".replace("친구를", "친구을")), cards[2].card.grammar.filter { it.head.isEmpty() }.map { it.body })
    }

    @Test
    fun sentenceEditsReplaceTextAndRecalculateWordsAndGrammar() {
        val emptyHints = WorkbookParser.parseHints(
            """{"ejercicios": [{"n": "1", "e": "x", "p": [], "r": ""}],
                "gram": [{"f": "-느라고", "s": "causa negativa", "foco": true, "d": "titulo"}]}"""
        )
        val review = WorkbookParser.parseReview(
            """{"rev": [{"n": "1", "w": "못 갔어요.", "s": "ok", "c": null, "nat": null, "x": "Bien.", "tr": "I couldn't go because I was doing homework."}], "usados": []}"""
        )
        val original = WorkbookCards.sentences(emptyHints, review, lessons = listOf("-느라고"), KiwiFixtures.dictionary, analyzer = null, source = "Workbook", month = "2026-12").single()
        assertFalse(original.edited)
        val edits = mapOf(original.rawKey to SentenceEdit("숙제를 하느라고 못 갔어요.", "I couldn't go because I was doing homework."))
        val edited = WorkbookCards.sentences(emptyHints, review, lessons = listOf("-느라고"), KiwiFixtures.dictionary, analyzer = null, source = "Workbook", month = "2026-12", edits = edits).single()
        assertTrue(edited.edited)
        assertEquals("숙제를 하느라고 못 갔어요.", edited.card.sentence)
        assertEquals("I couldn't go because I was doing homework.", edited.card.translation)
        assertEquals(original.rawKey, edited.rawKey)
        assertTrue(edited.card.grammar.any { it.head == "-느라고" })
        assertTrue(edited.card.words.any { it.word == "숙제" })
        // Las palabras agregadas a mano también ven la oración editada.
        val manual = WorkbookCards.manualWord(
            written = "숙제",
            english = "homework",
            hints = emptyHints,
            review = review,
            dictionary = KiwiFixtures.dictionary,
            catalog = null,
            analyzer = null,
            source = "Workbook",
            month = "2026-12",
            edits = edits,
        )!!
        assertEquals("숙제를 하느라고 못 갔어요.", manual.card.sentence)
        assertEquals("I couldn't go because I was doing homework.", manual.card.translation)
    }

    @Test
    fun theMeaningFollowsTheSentenceOfThePage() {
        val page = WorkbookParser.parseHints(
            """{"ejercicios": [{"n": "1", "e": "x", "p": [], "r": "교통 규칙을 지켜야 해요."}], "vocab": [
                {"f": "지키다", "t": "v", "o": "교통 규칙을 지켜야 해요.", "ot": "You must follow the traffic rules.", "s": "cumplir, obedecer, respetar", "en": "to follow"},
                {"f": "정", "t": "n", "o": "한 통에 스무 정이 들었어요.", "ot": "There are twenty tablets in a bottle.", "s": "pastillas, comprimidos", "en": "tablet"}
            ], "gram": []}"""
        )
        fun words(edits: Map<String, WordEdit> = emptyMap()) = WorkbookCards.words(
            page, KiwiFixtures.dictionary, catalog = null, analyzer = null, source = "Workbook", month = "2026-12", wordEdits = edits,
        )
        val (rules, tablets) = words()
        assertEquals("respetar" to false, rules.card.meaningEs to rules.meaningByAi)
        assertEquals("pastillas, comprimidos" to true, tablets.card.meaningEs to tablets.meaningByAi)
        assertTrue("sigue marcada: se avisa, no se quita", tablets.preselected)

        // Lo que escribes tú manda y ya no lleva el aviso; una edición de antes, sin español, no lo cambia.
        val mine = words(mapOf("w:정" to WordEdit("tablet", "한 통에 스무 정이 들었어요.", "", "pastilla"))).last()
        assertEquals("pastilla" to false, mine.card.meaningEs to mine.meaningByAi)
        val before = words(mapOf("w:정" to WordEdit("pill", "한 통에 스무 정이 들었어요.", ""))).last()
        assertEquals("pastillas, comprimidos" to true, before.card.meaningEs to before.meaningByAi)

        // En la tarjeta de la oración, lo mismo que en la de la palabra.
        fun glosses(mine: Map<String, String> = emptyMap()) = WorkbookCards.sentences(
            page, null, emptyList(), KiwiFixtures.dictionary, analyzer = null, source = "Workbook", month = "2026-12", meanings = mine,
        ).single().card.words.associate { it.word to it.meaningEs }
        assertEquals("respetar", glosses()["지키다"])
        assertEquals("proteger", glosses(mapOf("지키다" to "proteger"))["지키다"])
    }

    @Test
    fun aWordAddedByHandTakesTheMeaningOfItsSentence() {
        val page = WorkbookParser.parseHints("""{"ejercicios": [{"n": "1", "e": "x", "p": [], "r": "교통 규칙을 지켜야 해요."}], "vocab": []}""")
        fun manual(spanish: String) = WorkbookCards.manualWord(
            "지키다", "to follow", page, null, KiwiFixtures.dictionary, null, null, "Workbook", "2026-12", spanish = spanish,
        )!!.card.meaningEs
        assertEquals("proteger", manual(""))
        assertEquals("respetar", manual("cumplir, respetar"))
    }

    @Test
    fun partialMarkedCorrectionDoesNotAnnotateUnchangedParts() {
        val review = WorkbookParser.parseReview(
            """{"rev": [
                {"n": "1", "w": "① 가느라고 ② 먹느라고", "s": "fix", "c": "② 먹으니까", "nat": null,
                 "o": "① 학교에 가느라고 바빴어요. ② 밥을 먹으니까 기분이 좋아요.", "x": "En ② usa -으니까.",
                 "tr": "① I was busy going to school. ② I feel good after eating."}
            ], "usados": []}"""
        )
        val emptyHints = WorkbookParser.parseHints("""{"ejercicios": [{"n": "1", "e": "x", "p": [], "r": ""}], "vocab": []}""")
        val cards = WorkbookCards.sentences(emptyHints, review, lessons = emptyList(), KiwiFixtures.dictionary, analyzer = null, source = "Workbook", month = "2026-12")
        assertEquals(2, cards.size)
        // ① no apareció en "c" (estaba bien): no debe heredar la nota de corrección de ②.
        assertTrue(cards[0].card.grammar.none { it.head.isEmpty() })
        assertEquals(listOf("Escribiste «먹느라고». En ② usa -으니까."), cards[1].card.grammar.filter { it.head.isEmpty() }.map { it.body })
    }

    @Test
    fun bookGrammarNotationMatchesSentencesInAnkiCards() {
        val pageHints = WorkbookParser.parseHints(
            """{"ejercicios": [
                {"n": "1", "e": "x", "p": [], "r": "비가 오니까 우산을 쓰세요.", "rt": "Since it's raining, use an umbrella."},
                {"n": "2", "e": "x", "p": [], "r": "내일은 날씨가 추울 텐데 따뜻하게 입으세요.", "rt": "Tomorrow will probably be cold, so dress warmly."},
                {"n": "3", "e": "x", "p": [], "r": "하루 종일 공부만 해요.", "rt": "I only study all day."},
                {"n": "4", "e": "x", "p": [], "r": "숙제를 해서 마음이 편해요.", "rt": "I did homework so I feel relieved."},
                {"n": "5", "e": "x", "p": [], "r": "친구가 내일 온다고 해요.", "rt": "My friend says they're coming tomorrow."}
            ], "gram": [
                {"f": "A/V-(으)니까", "s": "porque, ya que", "foco": true, "d": "titulo"},
                {"f": "-(으)ㄹ 텐데", "s": "suposición y contexto", "foco": false, "d": "recuadro"},
                {"f": "N만 하다", "s": "solo hacer N", "foco": false, "d": "recuadro"},
                {"f": "A/V-아/어서", "s": "porque, y luego", "foco": false, "d": "recuadro"},
                {"f": "V-ㄴ/는다고 하다", "s": "dice que", "foco": false, "d": "recuadro"}
            ]}"""
        )
        val cards = WorkbookCards.sentences(pageHints, review = null, lessons = listOf("A/V-(으)니까"), KiwiFixtures.dictionary, analyzer = null, source = "Workbook", month = "2026-12")
        assertEquals(listOf("A/V-(으)니까"), cards[0].card.grammar.map { it.head })
        assertEquals(listOf("-(으)ㄹ 텐데"), cards[1].card.grammar.map { it.head })
        assertEquals(listOf("N만 하다"), cards[2].card.grammar.map { it.head })
        assertEquals(listOf("A/V-아/어서"), cards[3].card.grammar.map { it.head })
        assertEquals(listOf("V-ㄴ/는다고 하다"), cards[4].card.grammar.map { it.head })
    }

    @Test
    fun bookGrammarMatchingAvoidsFalsePositivesOnEndingsEndingInDa() {
        val pageHints = WorkbookParser.parseHints(
            """{"ejercicios": [
                {"n": "1", "e": "x", "p": [], "r": "친구를 만나려고 해요.", "rt": "I plan to meet a friend."},
                {"n": "2", "e": "x", "p": [], "r": "친구를 만나려다 말았어요.", "rt": "I was about to meet a friend and stopped."},
                {"n": "3", "e": "x", "p": [], "r": "날씨가 따뜻해졌어요.", "rt": "The weather got warm."},
                {"n": "4", "e": "x", "p": [], "r": "어제 영화를 봤어요.", "rt": "Yesterday I watched a movie."},
                {"n": "5", "e": "x", "p": [], "r": "어제보다 오늘이 더 추워요.", "rt": "Today is colder than yesterday."}
            ], "gram": [
                {"f": "V-(으)려다", "s": "estar a punto de", "foco": true, "d": "titulo"},
                {"f": "A/V-아/어지다", "s": "volverse", "foco": false, "d": "recuadro"},
                {"f": "N보다", "s": "más que", "foco": false, "d": "recuadro"}
            ]}"""
        )
        val cards = WorkbookCards.sentences(pageHints, review = null, lessons = emptyList(), KiwiFixtures.dictionary, analyzer = null, source = "Workbook", month = "2026-12")
        // -으려다 y 보다 no conjugan su 다 final: no deben dar falso positivo en 만나려고 ni en 봤어요.
        assertTrue("No debe dar falso positivo de V-(으)려다 en 만나려고: ${cards[0].card.grammar}", cards[0].card.grammar.isEmpty())
        assertEquals(listOf("V-(으)려다"), cards[1].card.grammar.map { it.head })
        // En cambio A/V-아/어지다 sí es verbal y debe detectar 따뜻해졌어요.
        assertEquals(listOf("A/V-아/어지다"), cards[2].card.grammar.map { it.head })
        assertTrue("No debe dar falso positivo de N보다 en 봤어요: ${cards[3].card.grammar}", cards[3].card.grammar.isEmpty())
        assertEquals(listOf("N보다"), cards[4].card.grammar.map { it.head })
    }

    @Test
    fun sentenceDuplicateCandidatesIncludeWithAndWithoutPunctuation() {
        val candidates = WorkbookCards.sentenceDuplicateCandidates("  학교에 갔어요. ")
        assertTrue("학교에 갔어요." in candidates)
        assertTrue("학교에 갔어요" in candidates)
        assertTrue("학교에 갔어요?" in candidates)
        assertTrue("학교에 갔어요!" in candidates)
        // Solo puntuación no debe sintetizar signos sueltos ajenos.
        assertEquals(listOf("."), WorkbookCards.sentenceDuplicateCandidates("."))
        assertTrue(WorkbookCards.sentenceDuplicateCandidates("   ").isEmpty())
    }

    @Test
    fun workbookPromptsAskForCompleteSentencesInBlanks() {
        val hintsPrompt = Prompts.workbookHints("3A", 3, listOf("-느라고"), LessonContext.Studied())
        assertTrue(hintsPrompt.contains("oración coreana COMPLETA"))
        assertTrue(hintsPrompt.contains("texto impreso antes y/o después del hueco"))

        val reviewPrompt = Prompts.workbookReview("3A", 3, hints.exercises)
        assertTrue(reviewPrompt.contains("\"o\": la oración coreana COMPLETA"))
        assertTrue(reviewPrompt.contains("texto impreso antes y/o después del hueco"))
        assertTrue(reviewPrompt.contains("solo el turno completo del estudiante"))
        assertTrue(reviewPrompt.contains("traducción completa al inglés de \"o\""))
    }

    // ───────────────────────────── el audio ─────────────────────────────

    /** Un tono de [ms] (como una palabra dicha) o silencio, a 24 kHz. */
    private fun pcm(vararg parts: Pair<Boolean, Int>): PcmAudio {
        val rate = 24_000
        val samples = parts.flatMap { (voice, ms) ->
            List(rate * ms / 1000) { i -> if (voice) (8000 * sin(2 * PI * 220 * i / rate)).toInt() else 0 }
        }
        val bytes = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, s -> bytes[2 * i] = s.toByte(); bytes[2 * i + 1] = (s shr 8).toByte() }
        return PcmAudio(bytes, rate)
    }

    @Test
    fun oneRequestIsCutIntoOneSoundPerText() {
        val audio = pcm(false to 300, true to 500, false to 1200, true to 1800, false to 1200, true to 600, false to 300)
        val parts = CardAudio.split(audio, listOf("학교", "학교에 가느라고 바빴어요.", "숙제"))!!
        assertEquals(3, parts.size)
        // Sin el silencio de las puntas: queda la voz y un respiro.
        assertTrue(parts.map { it.durationMs }.toString(), parts[0].durationMs in 450L..800L)
        assertTrue(parts[1].durationMs in 1700L..2100L)
    }

    @Test
    fun withoutPausesThereIsNoAudioRatherThanTheWrongOne() {
        assertNull(CardAudio.split(pcm(true to 4000), listOf("학교", "숙제", "만나다")))
    }

    @Test
    fun aSingleSoundIsCheckedToo() {
        assertNull("En silencio", CardAudio.split(pcm(false to 900), listOf("학교")))
        assertNull("Una explicación en vez de la palabra", CardAudio.split(pcm(true to 9000), listOf("학교")))
        assertNull("Media palabra", CardAudio.split(pcm(true to 60), listOf("오스트레일리아")))
        assertEquals(1, CardAudio.split(pcm(false to 200, true to 600, false to 200), listOf("학교"))!!.size)

        // Lo guardado antes en silencio no se reutiliza; de la voz del sistema solo se pide que suene.
        val slow = CardAudio.wav(pcm(false to 1500, true to 500, false to 1500))
        assertFalse(CardAudio.usable(CardAudio.wav(pcm(false to 900)), "학교", systemVoice = true))
        assertTrue(CardAudio.usable(slow, "학교", systemVoice = true))
        assertFalse(CardAudio.usable(slow, "학교", systemVoice = false))
        assertFalse(CardAudio.usable(ByteArray(10), "학교", systemVoice = true))
    }

    @Test
    fun theWavIsWhatAnkiPlays() {
        val audio = pcm(true to 200)
        val parsed = Wav.parse(CardAudio.wav(audio))
        assertEquals(24_000, parsed.rate)
        assertTrue(parsed.data.contentEquals(audio.data))
    }

    @Test
    fun eachTextOnceAndANamePerTextAndVoice() {
        val texts = CardAudio.texts(
            listOf(WordCard("학교", sentence = "학교에 가요."), WordCard("숙제", sentence = "학교에 가요.")),
            listOf(SentenceCard("학교에 가요.")),
        )
        assertEquals(listOf("학교", "학교에 가요.", "숙제"), texts)
        assertEquals(CardAudio.fileName("학교", "Kore"), CardAudio.fileName(" 학교 ", "Kore"))
        assertFalse(CardAudio.fileName("학교", "Kore") == CardAudio.fileName("학교", "Puck"))
        assertTrue(CardAudio.fileName("학교", "Kore").matches(Regex("diario_[0-9a-f]{32}\\.wav")))
    }

    @Test
    fun manualWordDoesNotAttachUnrelatedSinglePageSentence() {
        val singleSentenceHints = WorkbookParser.parseHints(
            """{"ejercicios": [{"n": "1", "e": "x", "p": [], "r": "오늘 날씨가 정말 좋아요.", "rt": "The weather is really nice today."}],
                "vocab": []}"""
        )
        val unrelated = WorkbookCards.manualWord(
            written = "강하다",
            english = "to be strong",
            hints = singleSentenceHints,
            review = null,
            dictionary = KiwiFixtures.dictionary,
            catalog = null,
            analyzer = null,
            source = "Workbook",
            month = "2026-11",
        )!!
        assertEquals("Una palabra ajena no debe heredar la única oración de la página", "", unrelated.card.sentence)
        assertEquals("", unrelated.card.translation)

        val related = WorkbookCards.manualWord(
            written = "날씨",
            english = "weather",
            hints = singleSentenceHints,
            review = null,
            dictionary = KiwiFixtures.dictionary,
            catalog = null,
            analyzer = null,
            source = "Workbook",
            month = "2026-11",
        )!!
        assertEquals("오늘 날씨가 정말 좋아요.", related.card.sentence)
        assertEquals("The weather is really nice today.", related.card.translation)
    }

    @Test
    fun studyWordCardRejectsUnrelatedSentenceAndHighlightsContractedVerb() {
        val unrelated = WorkbookCards.studyWordCard(
            form = "긴장되다",
            kind = "verbo",
            meaningEs = "ponerse nervioso",
            level = "desconocido",
            sentence = "오늘 발표를 것에요",
            dictionary = KiwiFixtures.dictionary,
            catalog = null,
            analyzer = null,
            month = "2026-12",
        )
        assertEquals("No debe adjuntar a Anki una oración que no usa la palabra", "", unrelated.sentence)

        val matched = WorkbookCards.studyWordCard(
            form = "긴장되다",
            kind = "verbo",
            meaningEs = "ponerse nervioso",
            level = "desconocido",
            sentence = "너무 긴장됐는데 잘했나 봐요.",
            dictionary = KiwiFixtures.dictionary,
            catalog = null,
            analyzer = null,
            month = "2026-12",
        )
        assertEquals("너무 긴장됐는데 잘했나 봐요.", matched.sentence)
        assertEquals("긴장됐는데", matched.surface)
        assertEquals("너무 <b>긴장됐는데</b> 잘했나 봐요.", MaruCards.wordFields(matched)["Sentence"])
        assertEquals("Intransitivo · N이/가 긴장되다", matched.usage)
        assertEquals("verb", matched.pos)
        assertTrue("pos::verb" in matched.tags)
        assertFalse(matched.tags.any { it.startsWith("verb::") })
    }

    @Test
    fun causativeAndPassiveVerbsPopulateUsageAndVerbTagKeepingPosClean() {
        val julidaHints = WorkbookParser.parseHints(
            """{"ejercicios": [], "vocab": [
                {"f": "줄이다", "t": "v", "s": "reducir", "en": "to reduce", "o": "비용을 줄였어요.", "ot": "I reduced costs."},
                {"f": "닫히다", "t": "v", "s": "cerrarse", "en": "to be closed", "o": "문이 닫혔어요.", "ot": "The door closed."}
            ]}"""
        )
        val proposals = WorkbookCards.words(julidaHints, KiwiFixtures.dictionary, catalog = null, analyzer = null, source = "Workbook 4A", month = "2026-12")
        val julida = proposals[0].card
        assertEquals("verb", julida.pos)
        assertTrue("pos::verb" in julida.tags)
        assertTrue("verb::causative" in julida.tags)
        assertTrue(julida.usage, julida.usage.startsWith("Causativo de 줄다 (") && julida.usage.endsWith(" · N을/를 줄이다"))
        assertEquals(julida.usage, MaruCards.wordFields(julida)["Usage"])

        val dathida = proposals[1].card
        assertEquals("verb", dathida.pos)
        assertTrue("pos::verb" in dathida.tags)
        assertTrue("verb::passive" in dathida.tags)
        assertTrue(dathida.usage, dathida.usage.startsWith("Pasivo de 닫다 (") && dathida.usage.endsWith(" · N이/가 닫히다"))

        val studyJulida = WorkbookCards.studyWordCard(
            form = "줄이다",
            kind = "verbo",
            meaningEs = "reducir",
            level = "1급",
            sentence = "비용을 줄였어요.",
            dictionary = KiwiFixtures.dictionary,
            catalog = null,
            analyzer = null,
            month = "2026-12",
        )
        assertEquals("verb", studyJulida.pos)
        assertTrue("verb::causative" in studyJulida.tags)
        assertEquals(julida.usage, studyJulida.usage)
    }
}
