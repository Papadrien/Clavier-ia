package fr.junade.taipo.clipboard

import fr.junade.taipo.clipboard.NumericPaste.Field
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NumericPasteTest {

    @Test
    fun `un numero de telephone se colle dans un champ telephone`() {
        listOf("0612345678", "06 12 34 56 78", "+33 6 12 34 56 78", "06.12.34.56.78", "(555) 123-4567", " 0612345678\n").forEach {
            assertTrue(NumericPaste.fits(it, Field.PHONE), it)
        }
    }

    @Test
    fun `un nombre se colle dans un champ nombre`() {
        listOf("42", "-12", "3.14", "1 234,56", "1 234,56", "123456").forEach { assertTrue(NumericPaste.fits(it, Field.NUMBER), it) }
    }

    @Test
    fun `une date ou une heure se colle dans un champ date`() {
        listOf("29/11/2026", "2026-11-29", "14:30").forEach { assertTrue(NumericPaste.fits(it, Field.DATETIME), it) }
    }

    @Test
    fun `un texte n'est pas propose`() {
        listOf("Bonjour", "Votre code est 123456", "", "   ", "+-.", "jean@x.fr").forEach {
            assertFalse(NumericPaste.fits(it, Field.PHONE), it)
            assertFalse(NumericPaste.fits(it, Field.NUMBER), it)
        }
        assertFalse(NumericPaste.fits("(555) 123-4567", Field.NUMBER), "parenthèses : pas dans un nombre")
        assertFalse(NumericPaste.fits("1".repeat(NumericPaste.MAX_LENGTH + 1), Field.NUMBER), "trop long")
    }
}
