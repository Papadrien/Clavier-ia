package fr.junade.taipo.analytics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PurchaseTrackingTest {

    @Test
    fun `un achat pas encore confirme est compte`() {
        assertTrue(PurchaseTracking.shouldSend("a1", acknowledged = false, alreadySent = emptyList()))
    }

    @Test
    fun `un achat deja confirme n'est pas recompte`() {
        // Vu par une version précédente, ou restauré après une réinstallation.
        assertFalse(PurchaseTracking.shouldSend("a1", acknowledged = true, alreadySent = emptyList()))
    }

    @Test
    fun `un achat deja envoye n'est pas renvoye avant sa confirmation`() {
        // Fenêtre de paiement puis relecture immédiate : la confirmation n'est pas encore arrivée chez Google Play.
        assertFalse(PurchaseTracking.shouldSend("a1", acknowledged = false, alreadySent = listOf("a1")))
    }

    @Test
    fun `un identifiant vide n'est jamais envoye`() {
        assertFalse(PurchaseTracking.shouldSend("", acknowledged = false, alreadySent = emptyList()))
    }

    @Test
    fun `la liste garde les derniers achats sans doublon`() {
        assertEquals(listOf("a", "b"), PurchaseTracking.remember(listOf("b", "a"), "b"))
        assertEquals(listOf("a"), PurchaseTracking.remember(emptyList(), "a"))
        val full = (1..PurchaseTracking.MAX_REMEMBERED).map { "p$it" }
        val next = PurchaseTracking.remember(full, "nouveau")
        assertEquals(PurchaseTracking.MAX_REMEMBERED, next.size)
        assertEquals("nouveau", next.last())
        assertFalse("p1" in next)
    }
}
