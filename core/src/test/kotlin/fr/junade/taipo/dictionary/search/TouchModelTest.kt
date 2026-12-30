package fr.junade.taipo.dictionary.search

import fr.junade.taipo.dictionary.KeyProximity
import fr.junade.taipo.dictionary.TypedTouches
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TouchModelTest {

    private val azerty = SearchTestLayouts.AZERTY

    @Test
    fun `sans position, les couts de editCost`() {
        val model = TouchModel(azerty, "cgat", null, 0f)
        assertEquals(0.0, model.replace(0, 'c'))
        assertEquals(2.0, model.replace(1, 'h')) // g et h voisines
        assertEquals(4.0, model.replace(1, 'p')) // touche éloignée
        assertEquals(2.0, model.missing)
        assertEquals(2.0, model.swap)
    }

    @Test
    fun `une lettre doublee ou voisine en trop est probable`() {
        val model = TouchModel(azerty, "chaat", null, 0f)
        assertEquals(2.0, model.extra(3))
        val far = TouchModel(azerty, "chapt", null, 0f)
        assertEquals(4.0, far.extra(3))
    }

    @Test
    fun `l'appui pres de la touche voulue rend le remplacement moins cher`() {
        // « e » tapé : appui au bord droit (vers « r ») ou au bord gauche (vers « z »).
        val towardR = TouchModel(azerty, "e", listOf(TypedTouches.Offset(0.45f, 0f)), 1.3f)
        val towardZ = TouchModel(azerty, "e", listOf(TypedTouches.Offset(-0.45f, 0f)), 1.3f)
        assertTrue(towardR.replace(0, 'r') < towardZ.replace(0, 'r'))
        assertTrue(towardR.replace(0, 'r') >= 2.0)
    }

    @Test
    fun `sans geometrie, toute faute coute autant`() {
        val model = TouchModel(KeyProximity.NONE, "chat", null, 0f)
        assertEquals(TouchModel.COST_NORMAL, model.replace(0, 'x'))
        assertEquals(TouchModel.COST_NORMAL, model.extra(0))
    }

    @Test
    fun `une tranche garde les positions de ses lettres`() {
        val offsets = listOf(null, TypedTouches.Offset(0.45f, 0f), null)
        val slice = TouchModel(azerty, "aez", offsets, 1.3f).slice(1, 2)
        assertEquals("e", slice.typed)
        assertTrue(slice.replace(0, 'r') < TouchModel(azerty, "e", listOf(TypedTouches.Offset(-0.45f, 0f)), 1.3f).replace(0, 'r'))
    }
}
