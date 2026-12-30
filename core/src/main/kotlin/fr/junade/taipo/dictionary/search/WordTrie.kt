package fr.junade.taipo.dictionary.search

import fr.junade.taipo.dictionary.WordForms
import kotlin.math.ln

/**
 * Arbre de lettres compact des mots proposables (étape 2 du plan du 18/12/2026), parcouru par [TrieSearch].
 *
 * Chaque nœud porte une lettre de la forme **nue** des mots ([bareForm] : sans accents ni apostrophe, sauf les lettres qui ont leur
 * propre touche sur la disposition, comme å, ä, ö, æ, ø ou ñ) ; la forme réelle n'apparaît qu'à la feuille. « très » et « tres »,
 * « j'ai » et « jai » suivent donc le même chemin : un accent ou une apostrophe oubliés ne coûtent rien en distance, seulement un
 * petit coût de départage ([TrieSearch]).
 *
 * Stockage en tableaux plats (pas d'objet par nœud), pour la mémoire et le ramasse-miettes. Les enfants d'un nœud sont chaînés par
 * ordre de lettre ([firstChild], [nextSibling]) ; les mots qui finissent sur un nœud aussi ([firstEntry], [entryNext]). Chaque nœud
 * garde la plus grande fréquence de son sous-arbre ([maxFrequency]), pour couper tôt une branche qui ne peut plus rien apporter.
 */
class WordTrie private constructor(
    internal val label: CharArray,
    internal val firstChild: IntArray,
    internal val nextSibling: IntArray,
    internal val maxFrequency: LongArray,
    internal val firstEntry: IntArray,
    internal val entryWord: Array<String>,
    internal val entryFrequency: LongArray,
    internal val entryNext: IntArray,
) {

    /**
     * Lettres de plus que le nœud du plus long mot de son sous-arbre (0 si aucun ne continue), au plus [UNBOUNDED_REMAINING] : le
     * parcours n'entre pas dans un sous-arbre dont tous les mots sont trop courts pour le mot tapé.
     */
    internal val maxRemaining = ByteArray(label.size)

    init {
        // Un enfant est créé après son parent : en remontant de la fin, chaque nœud voit ses enfants déjà calculés.
        for (node in label.size - 1 downTo 0) {
            var longest = 0
            var child = firstChild[node]
            while (child >= 0) {
                longest = maxOf(longest, minOf(maxRemaining[child] + 1, UNBOUNDED_REMAINING))
                child = nextSibling[child]
            }
            maxRemaining[node] = longest.toByte()
        }
    }

    /** `ln(1 + [maxFrequency])` de chaque nœud, calculé une fois : la coupe des branches ([TrieSearch.Pruner]) le lit à chaque nœud. */
    internal val maxLogFrequency: DoubleArray = DoubleArray(maxFrequency.size) { ln(1.0 + maxFrequency[it]) }

    /** Nombre de nœuds, racine comprise. */
    val nodeCount: Int get() = label.size

    /** Nombre de mots rangés. */
    val wordCount: Int get() = entryWord.size

    /**
     * Mémoire approchée des tableaux de l'arbre, en octets (étape 6 du plan : mesure sur téléphone). Les mots eux-mêmes n'y sont pas :
     * ce sont les chaînes déjà gardées par le dictionnaire, seule leur référence (4 octets, références compressées) compte ici.
     */
    val approximateBytes: Long
        get() {
            val nodes = label.size.toLong()
            val entries = entryWord.size.toLong()
            // Lettre, premier enfant, frère, premier mot, fréquence maximale et son logarithme, plus long reste.
            val perNode = Char.SIZE_BYTES + Int.SIZE_BYTES * 3 + Long.SIZE_BYTES + Double.SIZE_BYTES + Byte.SIZE_BYTES
            val perEntry = REFERENCE_BYTES + Long.SIZE_BYTES + Int.SIZE_BYTES // mot, fréquence, suivant
            return nodes * perNode + entries * perEntry + ARRAY_HEADER_BYTES * ARRAY_COUNT
        }

    /** Le nœud atteint en suivant [bare] depuis la racine, ou -1. */
    internal fun find(bare: String): Int {
        var node = ROOT
        for (c in bare) {
            node = childOf(node, c)
            if (node < 0) return -1
        }
        return node
    }

    /** L'enfant de [node] qui porte [c], ou -1. */
    internal fun childOf(node: Int, c: Char): Int {
        var child = firstChild[node]
        while (child >= 0) {
            if (label[child] == c) return child
            child = nextSibling[child]
        }
        return -1
    }

    /** Les mots qui finissent exactement sur [node] (formes réelles). */
    internal fun wordsAt(node: Int): List<String> {
        val result = ArrayList<String>(2)
        var entry = firstEntry[node]
        while (entry >= 0) {
            result += entryWord[entry]
            entry = entryNext[entry]
        }
        return result
    }

    /** Vrai si [word] (forme réelle, minuscules) est rangé dans l'arbre. */
    fun contains(word: String, keepsLetter: (Char) -> Boolean): Boolean {
        val node = find(bareForm(word, keepsLetter))
        return node >= 0 && word in wordsAt(node)
    }

    companion object {
        private const val REFERENCE_BYTES = 4
        private const val ARRAY_HEADER_BYTES = 16
        private const val ARRAY_COUNT = 10

        /** Valeur de [maxRemaining] qui veut dire « autant ou plus » : aucune coupe d'après la longueur. */
        internal const val UNBOUNDED_REMAINING = Byte.MAX_VALUE.toInt()
        internal const val ROOT = 0

        /**
         * Forme nue de [word] : apostrophes retirées, accents ôtés (« œ » -> « oe », « ß » -> « ss »), sauf pour les lettres que
         * [keepsLetter] garde (celles qui ont leur propre touche sur la disposition de la langue).
         */
        fun bareForm(word: String, keepsLetter: (Char) -> Boolean): String {
            var plain = true
            for (c in word) {
                if (c == '\'' || c.code >= 128) {
                    plain = false
                    break
                }
            }
            if (plain) return word
            val builder = StringBuilder(word.length + 1)
            for (c in word) {
                when {
                    c == '\'' -> {}
                    c.code < 128 || keepsLetter(c) -> builder.append(c)
                    else -> builder.append(WordForms.foldAccents(c.toString()))
                }
            }
            return builder.toString()
        }

        /**
         * Forme du mot **tapé** pour le parcours : comme [bareForm], mais l'apostrophe reste. Tapée, c'est une vraie touche (en AZERTY,
         * voisine de « n » : « gé'iale » pour « géniale ») ; la retirer décalerait toutes les lettres qui suivent. Une apostrophe en trop
         * coûte peu ([TouchModel]), et celle d'un mot élidé (« j'ao » pour « j'ai ») passe ainsi presque gratuitement.
         */
        fun typedForm(word: String, keepsLetter: (Char) -> Boolean): String {
            if ('\'' !in word) return bareForm(word, keepsLetter)
            return word.split('\'').joinToString("'") { bareForm(it, keepsLetter) }
        }

        /**
         * Arbre des mots de [words] (minuscules, sans doublon) avec leurs fréquences [frequencies]. [keepsLetter] : voir [bareForm].
         * Les formes nues sont triées puis insérées dans l'ordre : chaque nouveau nœud est le dernier enfant de son parent, ce qui
         * garde les enfants rangés par lettre sans les déplacer.
         */
        fun build(words: List<String>, frequencies: LongArray, keepsLetter: (Char) -> Boolean): WordTrie {
            require(words.size == frequencies.size) { "un mot, une fréquence" }
            val bare = Array(words.size) { bareForm(words[it], keepsLetter) }
            val order = words.indices.sortedWith { a, b -> bare[a].compareTo(bare[b]) }
            val nodes = Growable()
            nodes.add('\u0000', -1)
            val entryNext = IntArray(words.size) { -1 }
            val entryWord = Array(words.size) { "" }
            val entryFrequency = LongArray(words.size)
            val lastEntry = HashMap<Int, Int>()
            // Chemin du mot précédent : path[d] = nœud atteint après d lettres.
            var path = IntArray(16)
            var previous = ""
            for ((position, index) in order.withIndex()) {
                val form = bare[index]
                var common = 0
                while (common < form.length && common < previous.length && form[common] == previous[common]) common++
                if (path.size <= form.length) path = path.copyOf(form.length * 2 + 1)
                path[0] = ROOT
                for (d in common until form.length) {
                    path[d + 1] = nodes.add(form[d], path[d])
                }
                val node = path[form.length]
                entryWord[position] = words[index]
                entryFrequency[position] = frequencies[index]
                val last = lastEntry[node]
                if (last == null) nodes.firstEntry[node] = position else entryNext[last] = position
                lastEntry[node] = position
                previous = form
            }
            // Fréquence maximale de chaque sous-arbre : les nœuds sont créés parent d'abord, on remonte donc de la fin.
            val count = nodes.size
            val maxFrequency = LongArray(count)
            for (node in 0 until count) {
                var entry = nodes.firstEntry[node]
                while (entry >= 0) {
                    maxFrequency[node] = maxOf(maxFrequency[node], entryFrequency[entry])
                    entry = entryNext[entry]
                }
            }
            for (node in count - 1 downTo 1) {
                val parent = nodes.parent[node]
                if (maxFrequency[node] > maxFrequency[parent]) maxFrequency[parent] = maxFrequency[node]
            }
            return WordTrie(
                nodes.label.copyOf(count),
                nodes.firstChild.copyOf(count),
                nodes.nextSibling.copyOf(count),
                maxFrequency,
                nodes.firstEntry.copyOf(count),
                entryWord,
                entryFrequency,
                entryNext,
            )
        }
    }

    /** Tableaux de nœuds qui grandissent pendant la construction. */
    private class Growable {
        var label = CharArray(1024)
        var firstChild = IntArray(1024)
        var nextSibling = IntArray(1024)
        var lastChild = IntArray(1024)
        var parent = IntArray(1024)
        var firstEntry = IntArray(1024)
        var size = 0

        fun add(c: Char, parentNode: Int): Int {
            if (size == label.size) grow()
            val node = size++
            label[node] = c
            firstChild[node] = -1
            nextSibling[node] = -1
            lastChild[node] = -1
            parent[node] = parentNode
            firstEntry[node] = -1
            if (parentNode >= 0) {
                val last = lastChild[parentNode]
                if (last < 0) firstChild[parentNode] = node else nextSibling[last] = node
                lastChild[parentNode] = node
            }
            return node
        }

        private fun grow() {
            val capacity = label.size * 2
            label = label.copyOf(capacity)
            firstChild = firstChild.copyOf(capacity)
            nextSibling = nextSibling.copyOf(capacity)
            lastChild = lastChild.copyOf(capacity)
            parent = parent.copyOf(capacity)
            firstEntry = firstEntry.copyOf(capacity)
        }
    }
}
