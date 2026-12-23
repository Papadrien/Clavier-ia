package fr.junade.taipo.dictionary

import fr.junade.taipo.dictionary.search.SearchTestLayouts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Corrections tirées du journal de frappe du 23/12/2026 (trois jours de saisie en français). */
class JournalFindingsTest {

    private fun dictionary(
        words: Map<String, Long>,
        foreign: Map<String, Long> = emptyMap(),
        proximity: KeyProximity = SearchTestLayouts.AZERTY,
    ): Dictionary = Dictionary.withFrequencies(
        words,
        InflectionRules.FRENCH,
        candidateMinFrequency = 100L,
        proximity = proximity,
        confidence = CorrectionConfidence.STANDARD,
        foreignWords = foreign,
    )

    // --- a / à (correction de contexte) ---

    private val known = setOf("mettre", "aider", "préparer", "préparé", "générer", "généré", "dîner", "manger", "mangé", "jour")
    private val frequencyOf: (String) -> Long = { word -> if (word in known) 1_000L else 0L }

    private fun correct(text: String): String = typeWithContext(text) { FrenchContextCorrector.correct(it, false, true, frequencyOf) }

    @Test
    fun `a apres un infinitif devient a accent grave`() {
        assertEquals("Tu peux mettre à jour", correct("Tu peux mettre a jour"))
        assertEquals("avant de générer à nouveau", correct("avant de générer a nouveau"))
        assertEquals("Tu peux la mettre à jour", correct("Tu peux la mettre a jour"))
    }

    @Test
    fun `a apres un nom pluriel derriere son determinant devient a accent grave`() {
        assertEquals("les tags à copier", correct("les tags a copier"))
        assertEquals("les designs à présenter", correct("les designs a présenter"))
    }

    @Test
    fun `a apres un imperatif et son pronom ou un nom qui appelle a`() {
        assertEquals("Aide-moi à", correct("Aide-moi a"))
        assertEquals("Fais attention à ne pas", correct("Fais attention a ne pas"))
        assertEquals("en réponse à la question", correct("en réponse a la question"))
        assertEquals("J'ai mis à jour", correct("J'ai mis a jour"))
    }

    @Test
    fun `le verbe avoir reste apres un sujet ou un infinitif employe comme nom`() {
        assertEquals("le dîner a été servi", correct("le dîner a été servi"))
        assertEquals("la réponse a changé", correct("la réponse a changé"))
        assertEquals("il a mangé", correct("il a mangé"))
    }

    // --- mots personnels ---

    @Test
    fun `un mot personnel a deux fautes ne bat plus un mot a une faute`() {
        val dictionary = dictionary(mapOf("mettre" to 50_000L, "merci" to 80_000L))
        assertEquals("mettre", dictionary.correctionFor("metrre", personalWords = listOf("Merge")))
        assertEquals("Merge", dictionary.correctionFor("merfe", personalWords = listOf("Merge")))
    }

    // --- mots anglais courants ---

    @Test
    fun `un mot anglais courant reste tel quel`() {
        val dictionary = dictionary(mapOf("reese" to 2_000L, "publié" to 30_000L, "bord" to 5_000L), foreign = mapOf("release" to 30_000L, "born" to 70_000L))
        assertNull(dictionary.correctionFor("release"))
        assertNull(dictionary.correctionFor("born"))
    }

    @Test
    fun `un mot anglais est corrige vers un mot bien plus frequent ou un accent courant`() {
        val dictionary = dictionary(
            mapOf("comme" to 900_000L, "crédit" to 18_000L, "décodé" to 222L),
            foreign = mapOf("come" to 50_000L, "credit" to 31_000L, "decode" to 735L),
        )
        assertEquals("comme", dictionary.correctionFor("come"))
        assertEquals("crédit", dictionary.correctionFor("credit"))
        assertNull(dictionary.correctionFor("decode"))
    }

    // --- mots rares écrasés par un voisin ---

    @Test
    fun `un mot tres rare a une touche d'un mot tres courant est corrige`() {
        val dictionary = dictionary(mapOf("les" to 3_000_000L, "le" to 3_500_000L, "lez" to 130L, "mais" to 1_600_000L, "masi" to 20L))
        assertEquals("les", dictionary.correctionFor("lez"))
        assertEquals("mais", dictionary.correctionFor("masi"))
    }

    @Test
    fun `un mot rare sans voisin dominant reste`() {
        val dictionary = dictionary(mapOf("nef" to 300L, "ne" to 500L, "les" to 3_000_000L))
        assertNull(dictionary.correctionFor("nef"))
    }

    // --- apostrophe à la place de « n » ---

    @Test
    fun `apostrophe tapee a la place de n`() {
        val dictionary = dictionary(mapOf("dans" to 1_000_000L, "da" to 500L, "est" to 2_000_000L, "ami" to 50_000L))
        assertEquals("dans", dictionary.correctionFor("da's"))
        assertEquals("c'est", dictionary.correctionFor("c'esr"))
        assertNull(dictionary.correctionFor("l'ami"))
    }

    // --- espace à la place d'une lettre ---

    @Test
    fun `espace tapee a la place d'une lettre voisine de la barre`() {
        val dictionary = dictionary(mapOf("langues" to 14_000L, "la" to 2_000_000L, "dernière" to 50_000L))
        assertEquals("langues", dictionary.spaceSlipJoin("la", "gues"))
        assertEquals("dernière", dictionary.spaceSlipJoin("der", "iere"))
        assertEquals("Langues", dictionary.spaceSlipJoin("La", "gues"))
        assertNull(dictionary.spaceSlipJoin("la", "langues"))
    }

    @Test
    fun `l'autocorrection recolle les deux morceaux`() {
        val dictionary = dictionary(mapOf("langues" to 14_000L, "la" to 2_000_000L, "les" to 3_000_000L))
        val text = Autocorrection.correctedText("les la gues", false, true, dictionary, emptyList(), false, { null })
        assertEquals("les langues", text)
    }
}
