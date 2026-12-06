package fr.junade.taipo.suggestion

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NextWordSlotsTest {

    @Test
    fun `les habitudes passent avant les bigrammes du dictionnaire`() {
        assertEquals(listOf("vais", "suis", "ne"), NextWordSlots.merge(listOf("vais"), listOf("suis", "ne", "me"), 3))
    }

    @Test
    fun `sans habitudes la bande est remplie par le dictionnaire`() {
        assertEquals(listOf("suis", "ne", "me"), NextWordSlots.merge(emptyList(), listOf("suis", "ne", "me", "te"), 3))
    }

    @Test
    fun `un mot deja propose n'est pas repete, casse ignoree`() {
        assertEquals(listOf("Suis", "ne"), NextWordSlots.merge(listOf("Suis"), listOf("suis", "ne"), 3))
    }

    @Test
    fun `rien pour zero emplacement`() {
        assertTrue(NextWordSlots.merge(listOf("a"), listOf("b"), 0).isEmpty())
    }
}
