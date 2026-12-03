package fr.junade.taipo.dictionary

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Bande de suggestions et mot suivant, d'après le rapport Taipo / Gboard du 03/12/2026 : correction seulement proposée quand elle
 * n'est pas assez sûre pour être appliquée, candidat suivant à côté d'une correction, complétions classées par le mot précédent et
 * mots suivants tirés des bigrammes livrés.
 */
class StripProposalTest {

    private val ngrams = NgramModel.parse(
        sequenceOf(
            "je 1000", "il 1000", "ai 1000", "suis 10", "suit 10",
            "je suis 400", "je ne 300", "je me 100", "je te 1", "il suit 50", "ai appris 60",
        ),
    )

    private val dictionary = Dictionary.withFrequencies(
        mapOf(
            "je" to 9_000L, "il" to 9_000L, "ai" to 9_000L, "ne" to 8_000L, "me" to 7_000L, "te" to 6_000L,
            "suis" to 5_000L, "suit" to 5_000L, "sont" to 4_000L, "soient" to 400L,
            "après" to 3_000L, "appris" to 300L, "appel" to 200L, "bon" to 500L, "bonjour" to 100L,
        ),
        InflectionRules.NONE,
        confidence = CorrectionConfidence.STANDARD,
        ngrams = ngrams,
    )

    @Test
    fun `une correction trop incertaine pour etre appliquee est proposee au centre`() {
        // « suiq » : « suis » et « suit » à égalité sans contexte, rien n'est appliqué à l'espace…
        assertNull(dictionary.correctionFor("suiq"))
        val slots = dictionary.suggestionSlotsFor("suiq")
        // … mais le meilleur candidat est au centre, en simple suggestion (poids normal), à toucher pour l'adopter.
        val middle = slots[1]!!
        assertTrue(middle.text == "suis" || middle.text == "suit")
        assertEquals(WordSuggestion.Kind.COMPLETION, middle.kind)
        assertTrue(slots.none { it?.kind == WordSuggestion.Kind.AUTOCORRECTION })
    }

    @Test
    fun `une correction appliquee garde le gras au centre`() {
        val slots = dictionary.suggestionSlotsFor("suiq", previousWord = "je")
        assertEquals(WordSuggestion("suiq", WordSuggestion.Kind.TYPED), slots[0])
        assertEquals(WordSuggestion("suis", WordSuggestion.Kind.AUTOCORRECTION), slots[1])
    }

    @Test
    fun `le candidat suivant est montre a cote de la correction d'un mot qui ne commence aucun mot`() {
        assertEquals("sont", dictionary.correctionFor("soint"))
        val slots = dictionary.suggestionSlotsFor("soint")
        assertEquals(WordSuggestion("sont", WordSuggestion.Kind.AUTOCORRECTION), slots[1])
        assertEquals("soient", slots[2]?.text)
    }

    @Test
    fun `un debut de mot garde sa completion a droite de la correction`() {
        // « bonj » est corrigé en « bon », mais commence « bonjour » : la complétion reste proposée.
        val slots = dictionary.suggestionSlotsFor("bonj")
        assertEquals("bon", slots[1]?.text)
        assertEquals("bonjour", slots[2]?.text)
    }

    @Test
    fun `les completions sont classees selon le mot precedent`() {
        assertEquals("après", dictionary.contextualCompletions("ap", 3, previousWord = null).first())
        assertEquals("appris", dictionary.contextualCompletions("ap", 3, previousWord = "ai").first())
        // Mot précédent inconnu des bigrammes : ordre par fréquence, inchangé.
        assertEquals(dictionary.topCompletions("ap", 3), dictionary.contextualCompletions("ap", 3, previousWord = "xyz"))
    }

    @Test
    fun `les mots suivants viennent des bigrammes livres`() {
        assertEquals(listOf("suis", "ne", "me"), dictionary.predictionsAfter("je"))
        assertEquals(listOf("suis", "ne"), dictionary.predictionsAfter("Je", count = 2))
        // « je te » n'est vu qu'une fois : trop peu pour être prédit.
        assertTrue("te" !in dictionary.predictionsAfter("je", count = 5))
        assertTrue(dictionary.predictionsAfter("inconnu").isEmpty())
        assertTrue(dictionary.predictionsAfter("je", count = 0).isEmpty())
    }
}
