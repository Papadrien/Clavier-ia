package fr.junade.taipo.dictionary

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/**
 * Accent léger (29/11/2026) : dans une faute à plusieurs erreurs, un accent oublié pèse moitié moins qu'une touche voisine
 * ([AccentPolicy.lightAccentSlips]). « onserer » = touche voisine (o pour i) + accent oublié : « insérer », et non un mot plus
 * fréquent à deux touches voisines (« observer » : n pour b, v oublié).
 */
class LightAccentSlipTest {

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

    private val words = mapOf("insérer" to 1_693L, "observer" to 6_740L, "conserver" to 9_742L)

    private fun dictionary(policy: AccentPolicy) = Dictionary.withFrequencies(
        words,
        proximity = azerty,
        confidence = CorrectionConfidence.STANDARD,
        accentPolicy = policy,
    )

    @Test
    fun `un accent oublie avec une faute de frappe est corrige`() {
        assertEquals("insérer", dictionary(AccentPolicy.FRENCH).correctionFor("onserer"))
    }

    @Test
    fun `sans accent leger, l'accent oublie compte comme une touche voisine`() {
        assertNotEquals("insérer", dictionary(AccentPolicy.NORDIC).correctionFor("onserer"))
    }

    @Test
    fun `une faute simple ne change pas`() {
        assertEquals("observer", dictionary(AccentPolicy.FRENCH).correctionFor("obserrer"))
    }
}
