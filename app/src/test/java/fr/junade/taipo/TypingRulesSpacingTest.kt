package fr.junade.taipo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Espaces autour de la ponctuation : pas d'espace ajoutée devant elle, et ponctuation tapée après une espace remise devant. */
class TypingRulesSpacingTest {

    private val fr = KeyboardLanguage.FR
    private val en = KeyboardLanguage.EN

    private fun char(c: Char) = Key("k_$c", c.toString(), KeyAction.TypeChar(c))

    @Test
    fun `aucune espace apres une suggestion suivie d'une ponctuation qui se colle`() {
        listOf(",", ".", "…", ")", "]", "}", "”").forEach { next ->
            assertEquals("", TypingRules.separatorAfterSuggestion("$next suite", "", fr), "suivi de '$next'")
        }
        assertEquals("", TypingRules.separatorAfterSuggestion("ur. Fin", "ur", fr)) // curseur dans le mot
    }

    @Test
    fun `une espace apres une suggestion suivie d'un mot, d'une espace ou de rien`() {
        listOf("", " suite", "suite", "(note)", "\n").forEach { after ->
            assertEquals(" ", TypingRules.separatorAfterSuggestion(after, "", fr), "suivi de '$after'")
        }
    }

    @Test
    fun `en francais point d'exclamation, d'interrogation, deux-points et point-virgule gardent leur espace`() {
        listOf("!", "?", ":", ";", "»").forEach { next ->
            assertEquals(" ", TypingRules.separatorAfterSuggestion(next, "", fr), "fr '$next'")
            assertEquals("", TypingRules.separatorAfterSuggestion(next, "", en), "en '$next'")
        }
    }

    @Test
    fun `la ponctuation tapee apres mot et espace passe devant l'espace`() {
        assertTrue(TypingRules.movesBeforeSpace("bonjour ", '.', fr))
        assertTrue(TypingRules.movesBeforeSpace("bonjour ", ',', fr))
        assertTrue(TypingRules.movesBeforeSpace("(voir 12 ", ')', fr))
        assertTrue(TypingRules.movesBeforeSpace("(voir) ", '.', fr))
        assertTrue(TypingRules.movesBeforeSpace("hello ", '!', en))
    }

    @Test
    fun `la ponctuation reste ou elle est hors de ce cas`() {
        assertFalse(TypingRules.movesBeforeSpace("bonjour", '.', fr)) // pas d'espace
        assertFalse(TypingRules.movesBeforeSpace("bonjour  ", '.', fr)) // deux espaces
        assertFalse(TypingRules.movesBeforeSpace(" ", '.', fr)) // pas de mot
        assertFalse(TypingRules.movesBeforeSpace("", '.', fr))
        assertFalse(TypingRules.movesBeforeSpace("fin. ", '.', fr)) // après une ponctuation de fin
        assertFalse(TypingRules.movesBeforeSpace("bonjour ", '(', fr)) // ouverture
        assertFalse(TypingRules.movesBeforeSpace("bonjour ", '!', fr)) // français : « Bonjour ! »
        assertFalse(TypingRules.movesBeforeSpace("bonjour ", '-', fr))
    }

    @Test
    fun `le controleur remet la ponctuation devant l'espace`() {
        val result = KeyboardController().onKey(char('.'), "bonjour ")
        assertEquals(". ", result.commit)
        assertEquals(1, result.deleteBefore)

        val plain = KeyboardController().onKey(char('.'), "bonjour")
        assertEquals(".", plain.commit)
        assertEquals(0, plain.deleteBefore)

        assertEquals(".", KeyboardController().onKey(char('.')).commit) // sans contexte : inchangé
    }

    @Test
    fun `seules les touches de ponctuation sont concernees`() {
        assertTrue(TypingRules.isPunctuationKey(char('.')))
        assertTrue(TypingRules.isPunctuationKey(char(')')))
        assertFalse(TypingRules.isPunctuationKey(char('a')))
        assertFalse(TypingRules.isPunctuationKey(char('7')))
        assertFalse(TypingRules.isPunctuationKey(char('\'')))
        assertFalse(TypingRules.isPunctuationKey(Key("space", " ", KeyAction.Space)))
    }
}
