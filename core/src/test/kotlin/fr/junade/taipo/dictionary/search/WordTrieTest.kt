package fr.junade.taipo.dictionary.search

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WordTrieTest {

    private val plain: (Char) -> Boolean = { false }

    @Test
    fun `la forme nue retire accents et apostrophe`() {
        assertEquals("ecole", WordTrie.bareForm("école", plain))
        assertEquals("jai", WordTrie.bareForm("j'ai", plain))
        assertEquals("coeur", WordTrie.bareForm("cœur", plain))
        assertEquals("strasse", WordTrie.bareForm("straße", plain))
        assertEquals("chat", WordTrie.bareForm("chat", plain))
    }

    @Test
    fun `une lettre qui a sa propre touche reste dans la forme nue`() {
        val swedish = SearchTestLayouts.SWEDISH
        assertEquals("på", WordTrie.bareForm("på", swedish::hasOwnKey))
        assertEquals("cafe", WordTrie.bareForm("café", swedish::hasOwnKey))
    }

    @Test
    fun `les formes qui ne different que par l'accent partagent un noeud`() {
        val trie = WordTrie.build(listOf("tres", "très", "chat", "chats", "j'ai"), longArrayOf(5, 500, 300, 100, 900), plain)
        assertEquals(5, trie.wordCount)
        val node = trie.find("tres")
        assertTrue(node > 0)
        assertEquals(setOf("tres", "très"), trie.wordsAt(node).toSet())
        assertEquals(listOf("j'ai"), trie.wordsAt(trie.find("jai")))
        assertTrue(trie.contains("très", plain))
        assertFalse(trie.contains("tré", plain))
        assertEquals(-1, trie.find("chien"))
    }

    @Test
    fun `chaque noeud connait la plus grande frequence de son sous-arbre`() {
        val trie = WordTrie.build(listOf("chat", "chats", "chien", "zoo"), longArrayOf(300, 100, 800, 50), plain)
        assertEquals(800, trie.maxFrequency[WordTrie.ROOT])
        assertEquals(300, trie.maxFrequency[trie.find("chat")])
        assertEquals(800, trie.maxFrequency[trie.find("ch")])
        assertEquals(50, trie.maxFrequency[trie.find("z")])
    }

    @Test
    fun `les enfants sont ranges par lettre`() {
        val trie = WordTrie.build(listOf("bc", "ba", "bb"), longArrayOf(1, 2, 3), plain)
        val b = trie.find("b")
        val letters = StringBuilder()
        var child = trie.firstChild[b]
        while (child >= 0) {
            letters.append(trie.label[child])
            child = trie.nextSibling[child]
        }
        assertEquals("abc", letters.toString())
    }

    @Test
    fun `chaque noeud connait le reste du plus long mot de son sous-arbre`() {
        val trie = WordTrie.build(listOf("chat", "chats", "chien", "a"), longArrayOf(1, 2, 3, 4), plain)
        assertEquals(5, trie.maxRemaining[WordTrie.ROOT].toInt())
        assertEquals(3, trie.maxRemaining[trie.find("ch")].toInt())
        assertEquals(1, trie.maxRemaining[trie.find("chat")].toInt())
        assertEquals(0, trie.maxRemaining[trie.find("chats")].toInt())
        assertEquals(0, trie.maxRemaining[trie.find("a")].toInt())
    }
}
