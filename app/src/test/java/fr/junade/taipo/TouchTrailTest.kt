package fr.junade.taipo

import fr.junade.taipo.dictionary.TypedTouches
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TouchTrailTest {

    private val rowHeight = 1.25f

    private fun TouchTrail.type(text: String, dx: Float = 0.1f) =
        text.forEach { typed(it, TypedTouches.Offset(dx, 0f), rowHeight) }

    @Test
    fun `le mot qui vient d'etre tape a ses positions`() {
        val trail = TouchTrail()
        trail.type("bonjour")
        val touches = trail.touchesFor("bonjour")
        assertNotNull(touches)
        assertEquals("bonjour", touches!!.word)
        assertEquals(rowHeight, touches.rowHeight)
    }

    @Test
    fun `la casse du champ ne gene pas`() {
        val trail = TouchTrail()
        trail.type("Paris")
        assertNotNull(trail.touchesFor("paris"))
    }

    @Test
    fun `apres l'espace qui termine le mot, ses positions restent lisibles`() {
        val trail = TouchTrail()
        trail.type("chat")
        trail.boundary()
        assertNotNull(trail.touchesFor("chat"))
    }

    @Test
    fun `seul le dernier mot compte`() {
        val trail = TouchTrail()
        trail.type("le")
        trail.boundary()
        trail.type("chat")
        assertNotNull(trail.touchesFor("chat"))
        assertNull(trail.touchesFor("le"))
        // « hat » n'est pas un mot tapé : c'est la fin de « chat ».
        assertNull(trail.touchesFor("hat"))
    }

    @Test
    fun `le retour arriere retire la derniere lettre`() {
        val trail = TouchTrail()
        trail.type("chatt")
        trail.backspace()
        assertNotNull(trail.touchesFor("chat"))
        assertNull(trail.touchesFor("chatt"))
    }

    @Test
    fun `un mot change autrement que par la frappe n'a pas de positions`() {
        val trail = TouchTrail()
        trail.type("chta")
        assertNull(trail.touchesFor("chat"))
        trail.clear()
        assertNull(trail.touchesFor("chta"))
    }

    @Test
    fun `sans aucune position connue, rien n'est rendu`() {
        val trail = TouchTrail()
        "chat".forEach { trail.typed(it, null, rowHeight) }
        assertNull(trail.touchesFor("chat"))
    }

    @Test
    fun `seuls les derniers caracteres sont gardes`() {
        val trail = TouchTrail()
        repeat(40) {
            trail.type("abc")
            trail.boundary()
        }
        trail.type("fin")
        assertNotNull(trail.touchesFor("fin"))
    }
}
