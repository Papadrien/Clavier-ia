package fr.junade.taipo.dictionary

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Position des appuis dans leurs touches (04/12/2026, comme Gboard) : invraisemblance d'un remplacement de lettre selon l'endroit
 * où le doigt est tombé, horizontalement et verticalement, et effet sur le choix de la correction.
 */
class TouchPositionTest {

    private fun letters(text: String) = text.map { KeyProximity.KeyBox(it, 1f) }

    /** AZERTY de l'application : Maj 1,4 + wxcvbn + apostrophe + Effacer 1,6 = 10 unités. */
    private val azerty = KeyProximity.fromRows(
        listOf(
            letters("azertyuiop"),
            letters("qsdfghjklm"),
            listOf(KeyProximity.KeyBox(null, 1.4f)) + letters("wxcvbn'") + listOf(KeyProximity.KeyBox(null, 1.6f)),
        ),
    )

    private val rowHeight = 1.25f

    private fun at(dx: Float, dy: Float = 0f) = TypedTouches.Offset(dx, dy)

    private fun penalty(typed: String, candidate: String, offsets: List<TypedTouches.Offset?>) =
        azerty.touchPenalty(typed, candidate, offsets, rowHeight)

    @Test
    fun `un appui au centre d'une touche rend tout remplacement de sa lettre peu vraisemblable`() {
        val centered = listOf(at(0f), at(0f), at(0f))
        assertTrue(penalty("les", "lrs", centered) > 1.5)
        assertEquals(0.0, penalty("les", "les", centered))
    }

    @Test
    fun `un appui au bord d'une touche rend sa voisine de ce cote presque aussi vraisemblable`() {
        // « e » touché tout près de « r » : « r » ne coûte presque rien, « z » (de l'autre côté) beaucoup.
        val towardR = listOf(at(0f), at(0.45f), at(0f))
        assertTrue(penalty("les", "lrs", towardR) < 0.5)
        assertTrue(penalty("les", "lzs", towardR) > 3.0)
    }

    @Test
    fun `la position verticale compte aussi`() {
        // « e » touché vers le bas : « d », la touche du dessous, devient plus vraisemblable que « r », à côté.
        val low = listOf(at(0f), at(0f, 0.55f), at(0f))
        assertTrue(penalty("les", "lds", low) < penalty("les", "lrs", low))
        // Touché vers le haut : « d » s'éloigne.
        val high = listOf(at(0f), at(0f, -0.55f), at(0f))
        assertTrue(penalty("les", "lds", high) > penalty("les", "lds", low) + 2.0)
    }

    @Test
    fun `position inconnue ou mal alignee sans effet`() {
        assertEquals(0.0, penalty("les", "lrs", listOf(at(0f), null, at(0f))))
        assertEquals(0.0, penalty("les", "lrs", listOf(at(0f), at(0f))))
        assertEquals(0.0, KeyProximity.NONE.touchPenalty("les", "lrs", listOf(at(0f), at(0f), at(0f)), rowHeight))
    }

    @Test
    fun `une lettre qui a sa propre touche garde son propre centre`() {
        val nordic = KeyProximity.fromRows(
            listOf(
                letters("qwertyuiopå"),
                letters("asdfghjklöä"),
                listOf(KeyProximity.KeyBox(null, 2f)) + letters("zxcvbnm") + listOf(KeyProximity.KeyBox(null, 2f)),
            ),
        )
        // « a » touché en son centre : « å », tout en haut à droite, est très loin ; « s », à côté, bien plus proche.
        val centered = listOf(at(0f), at(0f))
        val toRing = nordic.touchPenalty("ja", "jå", centered, rowHeight)
        val toS = nordic.touchPenalty("ja", "js", centered, rowHeight)
        assertTrue(toRing > toS * 10, "å $toRing, s $toS")
    }

    @Test
    fun `les positions ne valent que pour le mot tape`() {
        val touches = TypedTouches("Bage", listOf(at(0f), at(0f), at(0f), at(0f)), rowHeight)
        assertEquals(4, touches.offsetsFor("bage")?.size)
        assertNull(touches.offsetsFor("bagel"))
        assertNull(touches.offsetsFor("page"))
        assertNull(TypedTouches("bage", listOf(null, null, null, null), rowHeight).offsetsFor("bage"))
    }

    @Test
    fun `l'endroit de l'appui departage deux corrections aussi plausibles`() {
        val dictionary = Dictionary.withFrequencies(mapOf("bafe" to 1_000L, "bahe" to 1_000L), proximity = azerty)
        fun touchedG(dx: Float) = TypedTouches("bage", listOf(at(0f), at(0f), at(dx), at(0f)), rowHeight)
        // Sans position : égalité parfaite entre « f » et « h », voisines de « g » : rien n'est corrigé.
        assertNull(dictionary.correctionFor("bage"))
        assertEquals("bahe", dictionary.correctionFor("bage", touches = touchedG(0.45f)))
        assertEquals("bafe", dictionary.correctionFor("bage", touches = touchedG(-0.45f)))
        // Positions d'un autre mot : ignorées.
        assertNull(dictionary.correctionFor("bage", touches = TypedTouches("bagr", listOf(at(0f), at(0f), at(0.45f), at(0f)), rowHeight)))
    }
}
