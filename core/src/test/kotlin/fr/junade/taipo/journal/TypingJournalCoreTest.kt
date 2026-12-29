package fr.junade.taipo.journal

import fr.junade.taipo.KeyboardLanguage
import fr.junade.taipo.dictionary.Autocorrection
import fr.junade.taipo.dictionary.DecisionTrace
import fr.junade.taipo.dictionary.Dictionary
import fr.junade.taipo.dictionary.TypedTouches
import fr.junade.taipo.dictionary.search.SearchEngine
import fr.junade.taipo.dictionary.search.SearchSettings
import fr.junade.taipo.dictionary.search.SearchTestLayouts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Journal de frappe (build debug) : lignes JSON, suivi des derniers mots, classement, origine des décisions. */
class TypingJournalCoreTest {

    private val dictionary = Dictionary.withFrequencies(
        mapOf(
            "je" to 900_000L, "suis" to 400_000L, "la" to 800_000L, "bonjour" to 90_000L, "chat" to 50_000L, "chien" to 60_000L,
            "école" to 40_000L, "merci" to 150_000L, "maison" to 90_000L, "tout" to 300_000L, "est" to 900_000L, "bien" to 400_000L,
        ),
        proximity = SearchTestLayouts.AZERTY,
        search = SearchSettings.forLanguage(KeyboardLanguage.FR, SearchEngine.TRIE),
    )

    private fun word(ref: Long, typed: String, result: String = typed, time: Long = ref * 1000, ending: WordEnding = WordEnding.KEY) =
        WordLine(ref, time, "fr", "com.exemple", "text", null, typed, result, ending)

    @Test
    fun `une ligne mot fait l'aller-retour en JSON avec son origine`() {
        val origin = DecisionOrigin(
            rule = "SEARCH", path = "SEARCH", kind = "NEIGHBOR", edits = 1, winner = "WORD", margin = 2.345,
            dictionaryFixed = true, withoutPrevious = "", habitUsage = 3,
        )
        val line = WordLine(
            ref = 42, time = 1_700_000_000_000, language = "fr", app = "com.exemple", field = "message", previous = "je",
            typed = "suos", result = "suis", ending = WordEnding.KEY, strip = listOf("suis", "sous", "suos"),
            touches = listOf(0.1234 to -0.2, 0.0 to 0.5, 0.3 to 0.1, -0.4 to 0.0), removed = "suos", inserted = "suis",
            origin = origin, gesture = true,
        )
        val json = line.toJson()
        assertFalse(json.contains('\n'))
        val back = JournalLine.parse(json) as WordLine
        assertEquals(json, back.toJson())
        assertEquals("suis", back.result)
        assertEquals(0.12, back.touches!![0]!!.first)
        assertEquals(2.35, back.origin!!.margin)
        assertEquals("", back.origin!!.withoutPrevious)
        assertTrue(back.origin!!.previousDecided)
        assertFalse(back.origin!!.habitsDecided)
        assertTrue(back.gesture)
    }

    @Test
    fun `le JSON garde les caracteres speciaux et rejette les lignes abimees`() {
        val note = NoteLine(7, 1, NoteLabel.OTHER, "guillemet \" barre \\ retour\nligne é 😀 \u0001")
        val back = JournalLine.parse(note.toJson()) as NoteLine
        assertEquals(note.comment, back.comment)
        assertNull(JournalLine.parse(""))
        assertNull(JournalLine.parse("{\"t\":\"word\""))
        assertNull(JournalLine.parse("{\"t\":\"inconnu\",\"id\":1}"))
        val followUp = JournalLine.parse(FollowUpLine(3, 9, FollowUpKind.PICKED, "chat").toJson()) as FollowUpLine
        assertEquals(FollowUpKind.PICKED, followUp.kind)
    }

    @Test
    fun `annuler une correction donne une suite annulee`() {
        val recent = RecentWords()
        recent.finished(word(1, "chqt", "chat"), "le ")
        val undone = recent.undone("chqt", "chat", 1500)
        assertEquals(FollowUpKind.UNDONE, undone!!.kind)
        assertEquals(1L, undone.ref)
        assertEquals("chqt", undone.final)
        // Le mot rendu est fini de nouveau tel quel : pas de seconde suite, mais la ligne renvoie au premier mot.
        val (again, followUp) = recent.finished(word(2, "chqt"), "le ")
        assertNull(followUp)
        assertEquals(1L, again.retypeOf)
    }

    @Test
    fun `un mot efface puis retape autrement donne une suite modifiee`() {
        val recent = RecentWords()
        recent.finished(word(1, "bonjour"), "")
        recent.finished(word(2, "chein"), "bonjour ")
        val (line, followUp) = recent.finished(word(3, "chien"), "bonjour ")
        assertEquals(FollowUpKind.EDITED, followUp!!.kind)
        assertEquals(2L, followUp.ref)
        assertEquals("chien", followUp.final)
        assertEquals(2L, line.retypeOf)
        assertEquals(listOf(3L, 1L), recent.recent().map { it.ref })
    }

    @Test
    fun `un mot retape longtemps apres n'est pas une modification`() {
        val recent = RecentWords()
        recent.finished(word(1, "salut", time = 0), "")
        val (line, followUp) = recent.finished(word(2, "merci", time = RecentWords.RETYPE_WINDOW_MS + 1), "")
        assertNull(followUp)
        assertNull(line.retypeOf)
    }

    @Test
    fun `un mot suivi choisi dans la bande donne une suite, un mot en cours non`() {
        val recent = RecentWords()
        recent.finished(word(1, "maisob"), "la ")
        assertEquals(FollowUpKind.PICKED, recent.picked("la ", "maisob", "maison", 2000)!!.kind)
        assertNull(recent.picked("la maison ", "ch", "chat", 3000))
    }

    @Test
    fun `seuls les cinq derniers mots sont suivis`() {
        val recent = RecentWords()
        var before = ""
        for (ref in 1L..7L) {
            recent.finished(word(ref, "mot$ref"), before)
            before += "mot$ref "
        }
        assertEquals(listOf(7L, 6L, 5L, 4L, 3L), recent.recent().map { it.ref })
        recent.clear()
        assertTrue(recent.recent().isEmpty())
    }

    @Test
    fun `classement automatique des quatre cas et de la bande`() {
        assertEquals(WordCase.GOOD, JournalClassifier.classify(word(1, "chqt", "chat"), emptyList()))
        assertEquals(WordCase.BAD, JournalClassifier.classify(word(1, "chqt", "chat"), listOf(FollowUpLine(1, 2, FollowUpKind.UNDONE, "chqt"))))
        assertEquals(WordCase.MISSED, JournalClassifier.classify(word(1, "chein"), listOf(FollowUpLine(1, 2, FollowUpKind.EDITED, "chien"))))
        assertEquals(WordCase.NOTHING, JournalClassifier.classify(word(1, "chien"), emptyList()))
        assertEquals(WordCase.COMPLETION, JournalClassifier.classify(word(1, "bonj", "bonjour", ending = WordEnding.STRIP), emptyList()))
        val proposed = WordLine(1, 1, "fr", "a", "text", null, "chein", "chien", WordEnding.STRIP, stripKind = "AUTOCORRECTION")
        // La correction en gras touchée dans la bande est celle que l'espace aurait appliquée : bonne correction.
        assertEquals(WordCase.GOOD, JournalClassifier.classify(proposed, emptyList()))
    }

    @Test
    fun `la note prime sur le classement automatique, les mots retapes ne comptent pas deux fois`() {
        val lines = listOf(
            word(1, "chqt", "chat"),
            NoteLine(1, 5, NoteLabel.BAD, "je voulais chqt"),
            word(2, "chein"),
            FollowUpLine(2, 6, FollowUpKind.EDITED, "chien"),
            WordLine(3, 7, "fr", "a", "text", null, "chien", "chien", WordEnding.KEY, retypeOf = 2),
        )
        val words = JournalClassifier.group(lines)
        assertEquals(listOf(1L, 2L), words.map { it.word.ref })
        assertEquals(WordCase.GOOD, words[0].automatic)
        assertEquals(WordCase.BAD, words[0].retained)
        assertEquals(WordCase.MISSED, words[1].retained)
        assertEquals("chien", words[1].final)
    }

    @Test
    fun `la trace ne change jamais le resultat`() {
        val typed = listOf("chqt", "bonjoue", "ecole", "suos", "mercii", "maisonchat", "tout", "zzzz", "JE", "c3at", "bein", "jesuis")
        for (previous in listOf(null, "je", "la")) {
            for (w in typed) {
                val plain = dictionary.correctionFor(w, previousWord = previous)
                val trace = DecisionTrace()
                assertEquals(plain, dictionary.correctionFor(w, trace = trace, previousWord = previous), "mot $w")
                assertFalse(trace.rule == DecisionTrace.Rule.NONE && plain != null, "règle notée pour $w")
            }
        }
    }

    @Test
    fun `l'origine dit la regle et ce qui a decide`() {
        val trace = DecisionTrace()
        val text = Autocorrection.correctedText(
            "le chqt",
            textMayBeTruncated = false,
            allowRetro = false,
            dictionary = dictionary,
            personalWords = emptyList(),
            contextual = true,
            habitsFor = { null },
            trace = trace,
        )
        assertEquals("le chat", text)
        val origin = DecisionOrigin.of(trace, DecisionOrigin.Influence.measure(dictionary, "chqt", emptyList(), null, "le", null))
        assertEquals("SEARCH", origin.rule)
        assertTrue(origin.dictionaryFixed)
        assertEquals("dictionnaire", origin.source)
        assertEquals(1, origin.edits)
        assertNull(origin.withoutHabits)
        assertNull(origin.withoutTouches)

        val known = DecisionTrace()
        assertNull(dictionary.correctionFor("chat", trace = known))
        assertEquals(DecisionTrace.Rule.KNOWN_WORD, known.rule)
        assertNotNull(DecisionOrigin.fromMap(DecisionOrigin.of(known, null).toMap()))
    }

    @Test
    fun `la session numerote les mots et rend les suites`() {
        val session = JournalSession(firstRef = 100)
        val field = JournalField("fr", "com.exemple", "message")
        val touches = TypedTouches("chqt", listOf(TypedTouches.Offset(0.1f, 0f), null, TypedTouches.Offset(-0.4f, 0.2f), null), 1.3f)
        val first = session.typed(10, field, "le ", "chqt", "chat", listOf("chat"), touches, "chqt", "chat", null)
        val word = first.single() as WordLine
        assertEquals(100L, word.ref)
        assertEquals("le", word.previous)
        assertNull(word.touches!![1])
        assertEquals(word.toJson(), JournalLine.parse(word.toJson())!!.toJson())
        assertEquals(FollowUpKind.UNDONE, (session.undone(20, "chqt", "chat").single() as FollowUpLine).kind)

        val strip = session.picked(30, field, "le chqt ", "bonj", "bonjour", "COMPLETION", listOf("bonjour"), null)
        assertEquals(101L, strip.single().ref)
        assertEquals(WordEnding.STRIP, (strip.single() as WordLine).ending)
        // Curseur replacé sur « chqt » puis « chat » touché dans la bande : suite du premier mot.
        val again = session.picked(40, field, "le ", "chqt", "chat", "TYPED", listOf("chat"), null).single() as FollowUpLine
        assertEquals(FollowUpKind.PICKED, again.kind)
        assertEquals(100L, again.ref)
        assertEquals(listOf(101L, 100L), session.recent().map { it.ref })
        session.clear()
        assertTrue(session.recent().isEmpty())
    }
}
