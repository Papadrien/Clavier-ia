package fr.junade.taipo.dictionary

import fr.junade.taipo.KeyboardLanguage
import fr.junade.taipo.dictionary.search.SearchEngine
import fr.junade.taipo.dictionary.search.SearchSettings
import fr.junade.taipo.dictionary.search.SearchTestLayouts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Corrections tirées du journal de frappe du 29/12/2026 (six jours de saisie en français). */
class JournalFindingsDecemberTest {

    private fun dictionary(words: Map<String, Long>, ngrams: NgramModel = NgramModel.EMPTY): Dictionary = Dictionary.withFrequencies(
        words,
        InflectionRules.FRENCH,
        candidateMinFrequency = 100L,
        proximity = SearchTestLayouts.AZERTY,
        confidence = CorrectionConfidence.STANDARD,
        ngrams = ngrams,
        search = SearchSettings.forLanguage(KeyboardLanguage.FR, SearchEngine.TRIE),
    )

    // --- à, où, là (correction de contexte) ---

    private val known = setOf("raconter", "raconté", "manger", "mangé", "monte")
    private val frequencyOf: (String) -> Long = { word -> if (word in known) 1_000L else 0L }

    private fun correct(text: String): String = typeWithContext(text) { FrenchContextCorrector.correct(it, false, true, frequencyOf) }

    @Test
    fun `a apres un verbe conjugue derriere son sujet devient a accent grave`() {
        assertEquals("je monte à ce télésiège", correct("je monte a ce télésiège"))
        assertEquals("j'arrive à l'heure", correct("j'arrive a l'heure"))
        assertEquals("tu as tendance à en mettre", correct("tu as tendance a en mettre"))
    }

    @Test
    fun `a devant un infinitif apres un mot sans determinant devient a accent grave`() {
        assertEquals("l'histoire suivante à raconter", correct("l'histoire suivante a raconter"))
    }

    @Test
    fun `le verbe avoir reste apres un pronom, un adverbe ou un nom determine`() {
        assertEquals("il y a du monde", correct("il y a du monde"))
        assertEquals("elle en a marre", correct("elle en a marre"))
        assertEquals("il nous a dit", correct("il nous a dit"))
        assertEquals("elle aussi a faim", correct("elle aussi a faim"))
        assertEquals("nous on a gagné", correct("nous on a gagné"))
        assertEquals("ma mère a mangé", correct("ma mère a mangé"))
    }

    @Test
    fun `ou apres etre ou devant elle devient ou accent grave`() {
        assertEquals("T'en es où de ta descente", correct("T'en es ou de ta descente"))
        assertEquals("Vous êtes où là", correct("Vous êtes ou là"))
        assertEquals("sur le plan où elle", correct("sur le plan ou elle"))
        assertEquals("toi ou elle", correct("toi ou elle"))
    }

    @Test
    fun `la devant un mot que l'article ne peut pas preceder devient la accent grave`() {
        assertEquals("c'est là qu'il fallait", correct("c'est la qu'il fallait"))
        assertEquals("son menton là elle est", correct("son menton la elle est"))
        assertEquals("ces histoires là mais", correct("ces histoires la mais"))
        assertEquals("je la vois demain", correct("je la vois demain"))
        assertEquals("la maison est belle", correct("la maison est belle"))
    }

    // --- inversion à côté d'un accent ---

    @Test
    fun `une inversion avec un accent oublie compte pour une seule faute`() {
        val dictionary = dictionary(mapOf("dernière" to 96_000L, "dernier" to 102_000L, "première" to 120_000L, "premier" to 130_000L))
        assertEquals("dernière", dictionary.correctionFor("derneire"))
        assertEquals("première", dictionary.correctionFor("premeire"))
    }

    // --- lecture bien plus courante que le gagnant de la recherche ---

    @Test
    fun `lettre en trop au debut d'un mot tres courant`() {
        val dictionary = dictionary(mapOf("toi" to 700_000L, "ito" to 316L, "itou" to 200L))
        assertEquals("toi", dictionary.correctionFor("itoi"))
    }

    @Test
    fun `elision dont le mot porte une faute de saisie`() {
        val dictionary = dictionary(mapOf("c'est" to 4_000_000L, "cet" to 160_000L, "est" to 3_000_000L))
        assertEquals("c'est", dictionary.correctionFor("cedt"))
    }

    // --- faute sur un mot rare démentie par le mot précédent ---

    private val ngrams = NgramModel.parse(
        sequenceOf(
            "pour 30000", "va 6000", "et 35000", "demain 800",
            "pour le 2000", "pour el 2", "va faire 199", "et pas 86", "demain matin 186",
        ),
    )

    private val words = mapOf(
        "le" to 5_000_000L, "el" to 6_000L, "faire" to 960_000L, "fair" to 750L, "pas" to 5_800_000L, "mas" to 164L,
        "m'as" to 30_000L, "matin" to 78_000L, "maton" to 200L, "pour" to 2_000_000L, "va" to 600_000L, "et" to 8_000_000L,
        "demain" to 90_000L,
    )

    @Test
    fun `mot rare corrige quand le mot precedent appelle nettement un mot voisin`() {
        val dictionary = dictionary(words, ngrams)
        assertEquals("le", dictionary.correctionFor("el", previousWord = "pour"))
        assertEquals("faire", dictionary.correctionFor("fair", previousWord = "va"))
        assertEquals("pas", dictionary.correctionFor("mas", previousWord = "et"))
        assertEquals("matin", dictionary.correctionFor("maton", previousWord = "demain"))
    }

    @Test
    fun `mot rare garde sans contexte qui le dement`() {
        val dictionary = dictionary(words, ngrams)
        assertNull(dictionary.correctionFor("el"))
        assertNull(dictionary.correctionFor("fair", previousWord = "pour"))
        assertNull(dictionary.correctionFor("maton", previousWord = "et"))
    }

    // --- faute apprise comme un mot ---

    @Test
    fun `une faute d'un mot tres courant n'est apprise qu'apres six usages`() {
        val dictionary = dictionary(mapOf("est" to 3_000_000L, "mais" to 1_600_000L))
        val habits = CorrectionHabits()
        val fr = KeyboardLanguage.FR
        repeat(2) {
            habits.recordUsage(fr, "ezt")
            habits.recordUsage(fr, "naé")
        }
        val context = HabitContext(habits, fr, null, null)
        assertEquals("est", dictionary.correctionFor("ezt", habits = context))
        assertNull(dictionary.correctionFor("naé", habits = context))
        repeat(4) { habits.recordUsage(fr, "ezt") }
        assertNull(dictionary.correctionFor("ezt", habits = context))
    }
}
