package fr.junade.taipo.dictionary

import fr.junade.taipo.KeyboardLanguage
import fr.junade.taipo.suggestion.NextWordModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/**
 * 29/11/2026 : le contexte appris et l'usage départagent les fautes aussi plausibles, mais ne passent plus devant une faute
 * nettement plus plausible au clavier (voir [CandidateScore.CONTEXT_BASE]). Une paire acceptée garde la priorité.
 */
class HabitPlausibilityTest {

    private val fr = KeyboardLanguage.FR

    private val azerty: KeyProximity = run {
        fun row(letters: String) = letters.map { KeyProximity.KeyBox(it, 1f) }
        KeyProximity.fromRows(
            listOf(
                row("azertyuiop"),
                row("qsdfghjklm"),
                listOf(KeyProximity.KeyBox(null, 1.4f)) + row("wxcvbn") +
                    listOf(KeyProximity.KeyBox('\'', 1f), KeyProximity.KeyBox(null, 1.6f)),
            ),
        )
    }

    private fun dictionary(words: Map<String, Long>) =
        Dictionary.withFrequencies(words, proximity = azerty, confidence = CorrectionConfidence.STANDARD, accentPolicy = AccentPolicy.FRENCH)

    private val habits = CorrectionHabits()
    private val model = NextWordModel()

    private fun context(previous: String? = null) = HabitContext(habits, fr, model, previous)

    @Test
    fun `un mot tres tape ne remplace pas une touche voisine par une touche eloignee`() {
        val dictionary = dictionary(mapOf("que" to 5_083_052L, "qui" to 1_665_879L))
        repeat(800) { habits.recordUsage(fr, "que") }
        assertEquals("qui", dictionary.correctionFor("quo", habits = context("je")))
    }

    @Test
    fun `le contexte appris ne remplace pas une inversion par deux touches eloignees`() {
        val dictionary = dictionary(mapOf("pièce" to 37_391L, "place" to 157_995L))
        repeat(100) { habits.recordUsage(fr, "place") }
        repeat(40) { model.learn("en place ", truncated = false) }
        // Sans bigrammes du corpus, un mot de 5 lettres n'est pas corrigé à deux erreurs (point 4) : avec ceux du français, « pièce »
        // l'est (banc). Ici, seul compte que « place » (deux touches éloignées) ne soit plus choisi pour le contexte appris.
        assertNotEquals("place", dictionary.correctionFor("peice", habits = context("en"), previousWord = "en"))
    }

    @Test
    fun `une paire acceptee garde la priorite`() {
        val dictionary = dictionary(mapOf("que" to 5_083_052L, "qui" to 1_665_879L))
        repeat(CorrectionHabits.ACCEPTANCE_THRESHOLD) { habits.recordAccepted(fr, "quo", "que") }
        assertEquals("que", dictionary.correctionFor("quo", habits = context()))
        assertNotEquals("qui", dictionary.correctionFor("quo", habits = context()))
    }
}
