package fr.junade.taipo.dictionary.search

import fr.junade.taipo.KeyboardLanguage
import fr.junade.taipo.dictionary.Autocorrection
import fr.junade.taipo.dictionary.Dictionary
import fr.junade.taipo.dictionary.TypedTouches
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Moteur TRIE (étape 2 du plan du 18/12/2026) : cas fixes, coupures, mots jamais coupés, accents et apostrophe rétablis. */
class TrieSearchTest {

    private val words = mapOf(
        "je" to 900_000L, "suis" to 400_000L, "la" to 800_000L, "là" to 200_000L, "le" to 850_000L, "a" to 700_000L, "à" to 650_000L,
        "bonjour" to 90_000L, "toi" to 120_000L, "chat" to 50_000L, "chats" to 20_000L, "chien" to 60_000L, "école" to 40_000L,
        "ecole" to 30L, "merci" to 150_000L, "j'ai" to 300_000L, "porte" to 70_000L, "feuille" to 30_000L, "portefeuille" to 8_000L,
        "maison" to 90_000L, "tout" to 300_000L, "est" to 900_000L, "très" to 300_000L, "bien" to 400_000L,
    )

    private fun dictionary(engine: SearchEngine) = Dictionary.withFrequencies(
        words,
        proximity = SearchTestLayouts.AZERTY,
        search = SearchSettings.forLanguage(KeyboardLanguage.FR, engine),
    )

    private val trie = dictionary(SearchEngine.TRIE)
    private val legacy = dictionary(SearchEngine.LEGACY)

    @Test
    fun `deux touches voisines sur un mot court`() {
        // « vjat » : c -> v et h -> j. L'ancien moteur n'admet qu'une faute jusqu'à 4 lettres.
        assertEquals("chat", trie.correctionFor("vjat"))
        assertNull(legacy.correctionFor("vjat"))
    }

    @Test
    fun `les fautes simples restent corrigees`() {
        assertEquals("merci", trie.correctionFor("mercu"))
        assertEquals("chien", trie.correctionFor("chein"))
        assertEquals("maison", trie.correctionFor("maiosn"))
    }

    @Test
    fun `accent et apostrophe sont retablis sans compter pour une faute`() {
        // « ecple » : une seule touche voisine (p pour o) et l'accent ; l'ancien moteur y voyait deux fautes.
        assertEquals("école", trie.correctionFor("ecple"))
        assertEquals("j'ai", trie.correctionFor("jao"))
        assertEquals("très", trie.correctionFor("trrs"))
    }

    @Test
    fun `espace ratee sur une lettre voisine de la barre`() {
        // n touche la barre d'espace en AZERTY.
        assertEquals("je suis la", trie.correctionFor("jesuisnla"))
        assertEquals("Je suis la", trie.correctionFor("Jesuisnla"))
    }

    @Test
    fun `espace oubliee`() {
        assertEquals("bonjour toi", trie.correctionFor("bonjourtoi"))
        assertEquals("tout est bien", trie.correctionFor("toutestbien"))
    }

    @Test
    fun `deux mots remplacent le mot tape, majuscule sur le premier seulement`() {
        fun corrected(text: String) = Autocorrection.correctedText(
            text,
            textMayBeTruncated = false,
            allowRetro = false,
            dictionary = trie,
            personalWords = emptyList(),
            contextual = false,
            habitsFor = { null },
        )
        assertEquals("Salut. Je suis la", corrected("Salut. Jesuisnla"))
        assertEquals("alors je suis la", corrected("alors jesuisnla"))
    }

    @Test
    fun `elision oubliee avec une faute`() {
        assertEquals("l'école", trie.correctionFor("lecple"))
    }

    @Test
    fun `deux mots connus colles restent coupes malgre un mot long a trois fautes`() {
        // Étape 6 : deux mots de 4 lettres ou plus tapés sans faute ; le mot seul à trois fautes n'est pas cherché.
        val withRival = Dictionary.withFrequencies(
            words + ("maisonvhzt" to 5_000_000L),
            proximity = SearchTestLayouts.AZERTY,
            search = SearchSettings.forLanguage(KeyboardLanguage.FR, SearchEngine.TRIE),
        )
        assertEquals("maison chat", withRival.correctionFor("maisonchat"))
        // Espace ratée : n touche la barre en AZERTY.
        assertEquals("maison chat", withRival.correctionFor("maisonnchat"))
    }

    @Test
    fun `le prechauffage ne change aucune correction`() {
        val typed = listOf("vjat", "mercu", "ecple", "jesuisnla", "bonjourtoi", "maisonchat", "chein", "por")
        val fresh = dictionary(SearchEngine.TRIE)
        val before = typed.map { fresh.correctionFor(it) to fresh.suggestionSlotsFor(it).toString() }
        fresh.warmUp()
        assertEquals(before, typed.map { fresh.correctionFor(it) to fresh.suggestionSlotsFor(it).toString() })
        // Sans mot assez long, rien à préchauffer : pas d'erreur.
        Dictionary.withFrequencies(mapOf("je" to 10L), search = SearchSettings.forLanguage(KeyboardLanguage.FR, SearchEngine.TRIE)).warmUp()
    }

    @Test
    fun `un mot connu n'est jamais coupe`() {
        assertNull(trie.correctionFor("portefeuille"))
        assertNull(trie.correctionFor("bonjour"))
    }

    @Test
    fun `un mot personnel n'est jamais coupe ni corrige`() {
        assertNull(trie.correctionFor("bonjourtoi", personalWords = listOf("bonjourtoi")))
    }

    @Test
    fun `un mot personnel est retrouve malgre une faute`() {
        assertEquals("Taipo", trie.correctionFor("taipi", personalWords = listOf("Taipo")))
    }

    @Test
    fun `une recherche limitee a une faute ne coupe pas`() {
        assertNull(trie.correctionFor("bonjourtoi", maxDistance = 1))
    }

    @Test
    fun `le budget depend de la longueur`() {
        assertTrue(TrieSearch.budgetFor(3) < TrieSearch.budgetFor(6))
        assertTrue(TrieSearch.budgetFor(6) < TrieSearch.budgetFor(12))
        assertTrue(TrieSearch.budgetFor(6, threeEdits = true) > TrieSearch.budgetFor(6))
    }

    @Test
    fun `la recherche visite les mots dans le budget avec leurs fautes`() {
        val plain: (Char) -> Boolean = { false }
        val search = TrieSearch(WordTrie.build(listOf("chat", "chien", "école"), longArrayOf(5, 6, 7), plain), plain, 1.0)
        val found = HashMap<String, Pair<Double, Int>>()
        search.search(TouchModel(SearchTestLayouts.AZERTY, "cgat", null, 0f), "", 4.5, 2) { word, _, cost, edits ->
            found[word] = cost to edits
        }
        assertEquals(2.0 to 1, found["chat"])
        assertTrue("chien" !in found)
        found.clear()
        search.search(TouchModel(SearchTestLayouts.AZERTY, "ecole", null, 0f), "", 4.5, 2) { word, _, cost, edits ->
            found[word] = cost to edits
        }
        assertEquals(1.0 to 0, found["école"])
    }

    @Test
    fun `un parcours pour tous les debuts donne les memes mots que des recherches separees`() {
        // Étape 6 : les parties d'une coupure se cherchent en un parcours par point de départ ([TrieSearch.searchPrefixes]).
        val plain: (Char) -> Boolean = { false }
        val list = words.keys.toList() + listOf("bonjo", "jesu", "suisse", "touts", "toute", "ai", "es", "en")
        val search = TrieSearch(WordTrie.build(list, LongArray(list.size) { 1_000L + it }, plain), plain, 1.0)
        val offsets = listOf(TypedTouches.Offset(0.3f, 0.4f), null, TypedTouches.Offset(-0.4f, -0.2f))
        for (typed in listOf("jesuisla", "bonjourtoi", "jesuisnla", "toutestbien", "jai", "lecole", "mercu")) {
            for (touches in listOf(null, List(typed.length) { offsets[it % offsets.size] })) {
                val model = TouchModel(SearchTestLayouts.AZERTY, typed, touches, 1.3f)
                assertSamePrefixes(search, model, exactOnly = false)
                assertSamePrefixes(search, model, exactOnly = true)
            }
        }
    }

    /** Budgets et fautes de [TrieSearch.splits] (parties sans faute si [exactOnly], comme en allemand). */
    private fun assertSamePrefixes(search: TrieSearch, model: TouchModel, exactOnly: Boolean) {
        val typed = model.typed
        val budgets = DoubleArray(typed.length + 1) { if (it <= 3) 0.0 else 2.5 }
        val edits = IntArray(typed.length + 1) { if (exactOnly || it <= 3) 0 else 1 }
        val joint = HashMap<Int, MutableList<String>>()
        search.searchPrefixes(model, { typed.substring(0, it) }, budgets, edits) { length, word, _, cost, faults ->
            joint.getOrPut(length) { ArrayList() } += "$word $cost $faults"
        }
        for (length in 1..typed.length) {
            val alone = ArrayList<String>()
            val slice = model.slice(0, length)
            search.search(slice, typed.substring(0, length), budgets[length], edits[length]) { word, _, cost, faults ->
                alone += "$word $cost $faults"
            }
            assertEquals(alone, joint[length].orEmpty(), "$typed, $length lettres")
        }
    }
}
