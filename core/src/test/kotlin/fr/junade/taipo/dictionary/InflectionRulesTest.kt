package fr.junade.taipo.dictionary

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class InflectionRulesTest {

    @Test
    fun `baseOf remonte de la forme fleschie vers le mot de base`() {
        assertEquals("durée", InflectionRule("s").baseOf("durées"))
        assertEquals("cheval", InflectionRule("aux", "al").baseOf("chevaux"))
        assertEquals("city", InflectionRule("ies", "y").baseOf("cities"))
    }

    @Test
    fun `baseOf renvoie null si le suffixe ne correspond pas`() {
        assertNull(InflectionRule("s").baseOf("chat"))
        assertNull(InflectionRule("aux", "al").baseOf("cheval"))
    }

    @Test
    fun `baseOf refuse une base de moins de trois lettres`() {
        assertNull(InflectionRule("s").baseOf("as")) // « as » ne vient pas de « a »
        assertEquals("mot", InflectionRule("s").baseOf("mots"))
    }

    @Test
    fun `un mot termine par s x ou z ne prend pas de s ni de x de pluriel`() {
        // Rapport Taipo / Gboard du 03/12/2026 : « nouss », « danss », « moinss » sont des lettres doublées, pas des pluriels.
        assertNull(InflectionRule("s").baseOf("nouss"))
        assertNull(InflectionRule("s").baseOf("danss"))
        assertNull(InflectionRule("s").baseOf("less")) // « les » + « s »
        assertNull(InflectionRule("s").baseOf("gazs"))
        assertNull(InflectionRule("x").baseOf("prixx"))
        assertNull(InflectionRule("s").formOf("nous"))
        // « es » reste possible (« buses »).
        assertEquals("bus", InflectionRule("es").baseOf("buses"))
    }

    @Test
    fun `le pluriel en x du francais ne suit que au eu ou`() {
        val x = InflectionRules.FRENCH.rules.single { it.suffix == "x" }
        assertEquals("jeu", x.baseOf("jeux"))
        assertEquals("bijou", x.baseOf("bijoux"))
        assertEquals("tuyau", x.baseOf("tuyaux"))
        assertEquals("vœu", x.baseOf("vœux"))
        assertNull(x.baseOf("avecx"))
        assertNull(x.baseOf("chatx"))
        assertNull(x.formOf("avec"))
    }

    @Test
    fun `une lettre doublee en fin de mot est corrigee au lieu d'etre prise pour un pluriel`() {
        val dictionary = Dictionary.withFrequencies(
            mapOf("nous" to 50_000L, "dans" to 40_000L, "avec" to 30_000L, "pousse" to 200L, "danse" to 900L, "chat" to 500L),
            InflectionRules.FRENCH,
        )
        assertEquals("nous", dictionary.correctionFor("nouss"))
        assertEquals("dans", dictionary.correctionFor("danss"))
        assertEquals("avec", dictionary.correctionFor("avecx"))
        // Le vrai pluriel reste juste.
        assertNull(dictionary.correctionFor("chats"))
    }

    @Test
    fun `formOf reconstruit la forme fleschie`() {
        assertEquals("durées", InflectionRule("s").formOf("durée"))
        assertEquals("chevaux", InflectionRule("aux", "al").formOf("cheval"))
        assertNull(InflectionRule("aux", "al").formOf("chat"))
    }
}
