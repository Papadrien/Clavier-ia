package fr.junade.taipo.analytics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PurchaseAmountTest {

    private fun sent(micros: Long, currency: String?) =
        AnalyticsProps.of(*PurchaseAmount.props(micros, currency)).forSdk()

    @Test
    fun `le prix part dans la devise affichee`() {
        assertEquals(mapOf("currency" to "eur", "price" to "2.99", "price_cents" to 299), sent(2_990_000L, "EUR"))
        assertEquals(mapOf("currency" to "usd", "price" to "3", "price_cents" to 300), sent(3_000_000L, "USD"))
    }

    @Test
    fun `une devise sans decimales garde son montant`() {
        assertEquals(mapOf("currency" to "jpy", "price" to "450", "price_cents" to 45_000), sent(450_000_000L, "JPY"))
        assertEquals(mapOf("currency" to "krw", "price" to "4400", "price_cents" to 440_000), sent(4_400_000_000L, "KRW"))
    }

    @Test
    fun `un montant ou une devise invalides ne partent pas`() {
        assertTrue(sent(-1L, "EUR").isEmpty())
        assertTrue(sent(2_990_000L, null).isEmpty())
        assertTrue(sent(2_990_000L, "euro").isEmpty())
    }
}
