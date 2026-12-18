package fr.junade.taipo.dictionary.search

import fr.junade.taipo.dictionary.CandidateScore
import fr.junade.taipo.dictionary.KeyProximity
import kotlin.math.ln

/**
 * Recherche pondérée dans l'arbre de lettres (étape 2 du plan du 18/12/2026, docs/plan-autocorrection-frappe-en-marchant.md).
 *
 * Méthode inspirée du moteur d'AOSP (LatinIME, Apache 2.0), réécrite ici sans en reprendre le code : au lieu de calculer une
 * distance d'édition pour chaque mot proposable, on descend l'arbre ([WordTrie]) en tenant une ligne de programmation dynamique
 * (une case par lettre tapée) ; une branche dont toutes les cases dépassent le budget est abandonnée avec tout son sous-arbre.
 * Chaque pas a un coût ([TouchModel]) : lettre identique, remplacée, oubliée, en trop, ou deux lettres inversées. Les accents et
 * l'apostrophe ne sont pas dans l'arbre : ils ne coûtent aucune faute, seulement [accentCost] par différence, de quoi départager.
 *
 * Le budget se compte en coût et non en nombre de fautes : plusieurs fautes probables (touches voisines) passent, une seule faute
 * invraisemblable aussi, mais pas un mot refait. Voir [budgetFor].
 *
 * [splits] lit aussi le mot tapé comme deux ou trois mots : espace oubliée (« bonjourtoi »), lettre voisine de l'espace tapée à sa
 * place (« jesuisnla »), apostrophe d'élision oubliée (« lecple » -> « l'école »).
 *
 * Ne décide rien : `Dictionary` classe les candidats (fréquence, contexte, habitudes) dans le même concours que le moteur d'origine.
 */
internal class TrieSearch(
    private val trie: WordTrie,
    private val keepsLetter: (Char) -> Boolean,
    private val accentCost: Double,
) {

    /** Reçoit chaque mot trouvé : forme réelle, fréquence, coût du chemin (accents compris), nombre de fautes. */
    fun interface Visitor {
        fun visit(word: String, frequency: Long, cost: Double, edits: Int)
    }

    /**
     * Coupe une branche qui ne peut plus compter : appelé avec la plus grande fréquence du sous-arbre, le plus petit coût et le plus
     * petit nombre de fautes de la ligne. Faux : aucun mot du sous-arbre ne peut entrer parmi les deux premiers du concours.
     */
    fun interface Pruner {
        fun canMatter(maxFrequency: Long, minCost: Double, minEdits: Int): Boolean
    }

    /** Un mot trouvé : forme réelle, fréquence, coût (accents compris), fautes. */
    class Hit(val word: String, val frequency: Long, val cost: Double, val edits: Int) {
        /** Score sans contexte : fréquence moins le coût (échelle de [CandidateScore]). */
        val score: Double get() = CandidateScore.FREQUENCY * ln(1.0 + frequency) - CandidateScore.COST * cost
    }

    /**
     * Lecture du mot tapé en plusieurs mots : [parts] (au moins deux), reliés par [joiners] (« » ou « ' »). [joinCost] et
     * [joinEdits] : coût et fautes des coupures seules ; [elided] : la première partie est une élision (« l »), pas un mot.
     */
    class Split(val parts: List<Hit>, val joiners: List<String>, val joinCost: Double, val joinEdits: Int, val elided: Boolean) {
        val text: String = buildString {
            parts.forEachIndexed { index, hit ->
                if (index > 0) append(joiners[index - 1])
                append(hit.word)
            }
        }
        val cost: Double get() = joinCost + parts.sumOf { it.cost }
        val edits: Int get() = joinEdits + parts.sumOf { it.edits }
    }

    /**
     * Visite tous les mots dont le chemin coûte au plus [budget] avec au plus [maxEdits] fautes pour le mot tapé de [model].
     * [typedMarks] : accents et apostrophes du mot tapé (voir [marksOf]), pour compter ceux qui changent.
     */
    fun search(model: TouchModel, typedMarks: String, budget: Double, maxEdits: Int, pruner: Pruner? = null, visitor: Visitor) {
        if (model.typed.isEmpty()) return
        Walk(model, typedMarks, budget, maxEdits, pruner, visitor).run()
    }

    /** Lettres qui comptent comme accent ou apostrophe : celles que l'arbre efface ([WordTrie.bareForm]). */
    fun marksOf(word: String): String {
        var marks: StringBuilder? = null
        for (c in word) {
            if (c == '\'' || (c.code >= ASCII_END && !keepsLetter(c))) {
                if (marks == null) marks = StringBuilder()
                marks.append(c)
            }
        }
        return marks?.toString() ?: ""
    }

    /** Nombre d'accents ou d'apostrophes à changer pour passer de [typedMarks] à [candidateMarks] (multiensembles). */
    private fun markChanges(typedMarks: String, candidateMarks: String): Int {
        if (typedMarks.isEmpty()) return candidateMarks.length
        if (candidateMarks.isEmpty()) return typedMarks.length
        val remaining = StringBuilder(typedMarks)
        var added = 0
        for (c in candidateMarks) {
            val at = remaining.indexOf(c.toString())
            if (at >= 0) remaining.deleteCharAt(at) else added++
        }
        return maxOf(added, remaining.length)
    }

    /** Un parcours de l'arbre : lignes de programmation dynamique, une par profondeur. */
    private inner class Walk(
        private val model: TouchModel,
        private val typedMarks: String,
        private val budget: Double,
        private val maxEdits: Int,
        private val pruner: Pruner?,
        private val visitor: Visitor,
    ) {
        private val typed = model.typed
        private val n = typed.length
        private val maxDepth = n + maxEdits
        private val costs = Array(maxDepth + 1) { DoubleArray(n + 1) }
        private val edits = Array(maxDepth + 1) { IntArray(n + 1) }
        private val labels = CharArray(maxDepth + 1)
        private val extras = DoubleArray(n) { model.extra(it) }

        // Plus petit nombre de fautes de la dernière ligne remplie, parmi ses cases dans le budget (voir [Pruner]).
        private var rowMinEdits = 0

        fun run() {
            val root = costs[0]
            val rootEdits = edits[0]
            root[0] = 0.0
            rootEdits[0] = 0
            for (j in 1..n) {
                rootEdits[j] = j
                root[j] = if (j > maxEdits) INFINITE else root[j - 1] + model.extra(j - 1)
            }
            descend(WordTrie.ROOT, 0)
        }

        private fun descend(node: Int, depth: Int) {
            if (depth > 0 && trie.firstEntry[node] >= 0) visitWords(node, depth)
            if (depth == maxDepth) return
            var child = trie.firstChild[node]
            while (child >= 0) {
                val minCost = fillRow(trie.label[child], depth + 1)
                if (minCost <= budget && (pruner == null || pruner.canMatter(trie.maxFrequency[child], minCost, rowMinEdits))) {
                    descend(child, depth + 1)
                }
                child = trie.nextSibling[child]
            }
        }

        private fun visitWords(node: Int, depth: Int) {
            val cost = costs[depth][n]
            if (cost > budget) return
            val faults = edits[depth][n]
            var entry = trie.firstEntry[node]
            while (entry >= 0) {
                val word = trie.entryWord[entry]
                val total = cost + accentCost * markChanges(typedMarks, marksOf(word))
                visitor.visit(word, trie.entryFrequency[entry], total, faults)
                entry = trie.entryNext[entry]
            }
        }

        // Case en cours de calcul (voir [fillCell]) : coût et fautes du meilleur pas trouvé.
        private var stepCost = 0.0
        private var stepFaults = 0

        /** Ligne de la profondeur [depth] pour la lettre [c] ; renvoie son plus petit coût. */
        private fun fillRow(c: Char, depth: Int): Double {
            labels[depth] = c
            val row = costs[depth]
            val rowEdits = edits[depth]
            val replacements = model.replacementsFor(c)
            // Lettre du mot voulu absente du mot tapé, avant toute lettre tapée.
            rowEdits[0] = edits[depth - 1][0] + 1
            row[0] = if (rowEdits[0] > maxEdits) INFINITE else costs[depth - 1][0] + model.missing
            var best = row[0]
            var bestEdits = if (row[0] <= budget) rowEdits[0] else Int.MAX_VALUE
            for (j in 1..n) {
                fillCell(c, depth, j, replacements[j - 1])
                val cost = if (stepFaults > maxEdits) INFINITE else stepCost
                row[j] = cost
                rowEdits[j] = stepFaults
                if (cost < best) best = cost
                if (cost <= budget && stepFaults < bestEdits) bestEdits = stepFaults
            }
            rowMinEdits = bestEdits
            return best
        }

        /** Meilleur pas vers la case [j] de la profondeur [depth] (lettre [c]) : lettre lue, oubliée, en trop, ou inversion. */
        private fun fillCell(c: Char, depth: Int, j: Int, replace: Double) {
            val above = costs[depth - 1]
            val aboveEdits = edits[depth - 1]
            stepCost = above[j - 1] + replace
            stepFaults = aboveEdits[j - 1] + if (replace == 0.0) 0 else 1
            take(above[j] + model.missing, aboveEdits[j] + 1) // lettre oubliée
            take(costs[depth][j - 1] + extras[j - 1], edits[depth][j - 1] + 1) // lettre tapée en trop
            if (isSwap(c, depth, j)) take(costs[depth - 2][j - 2] + model.swap, edits[depth - 2][j - 2] + 1)
        }

        /** Garde le pas ([cost], [faults]) s'il coûte moins (à coût égal, s'il compte moins de fautes). */
        private fun take(cost: Double, faults: Int) {
            if (cost < stepCost || (cost == stepCost && faults < stepFaults)) {
                stepCost = cost
                stepFaults = faults
            }
        }

        /** Vrai si les lettres tapées [j] - 2 et [j] - 1 sont les deux dernières lettres du chemin, inversées. */
        private fun isSwap(c: Char, depth: Int, j: Int): Boolean {
            if (j < 2 || depth < 2) return false
            val previous = labels[depth - 1]
            return previous != c && typed[j - 1] == previous && typed[j - 2] == c
        }
    }

    /**
     * Lectures du mot tapé de [model] en deux mots ou plus (au plus [settings].maxParts), de coût total au plus [budget]. [isCommon] :
     * un mot d'une lettre n'est accepté que s'il est courant (« a », « y », « à ») ; [isExcluded] : mot jamais proposé (forme fautive du
     * corpus, « ecole »). [proximity] : lettres voisines de l'espace.
     * [totalFrequency] : somme des fréquences, pour comparer une suite de mots à un mot seul. Les meilleures lectures seulement.
     */
    @Suppress("LongParameterList")
    fun splits(
        model: TouchModel,
        typedReal: String,
        settings: SearchSettings,
        proximity: KeyProximity,
        budget: Double,
        totalFrequency: Long,
        isCommon: (String) -> Boolean,
        isExcluded: (String) -> Boolean,
    ): List<Split> {
        val typed = model.typed
        if (settings.maxParts < 2 || typed.length < MIN_SPLIT_LENGTH) return emptyList()
        val splitter = Splitter(model, typedReal, settings, proximity, budget) { word, length ->
            !isExcluded(word) && (length > 1 || isCommon(word))
        }
        val logTotal = ln(1.0 + totalFrequency)
        val results = ArrayList<Split>()
        // Élision oubliée en tête (« lecole », « lecple ») : l'élision n'est pas un mot. L'apostrophe compte pour une faute dans le
        // concours (prudence : sans elle, « l' » + un mot à une faute passerait devant tout mot seul à une faute).
        for (elision in settings.elisions) results += elidedSplits(elision, splitter, typed, settings, budget)
        for (sequence in splitter.sequences(0, settings.maxParts)) {
            if (sequence.parts.size >= 2 && sequence.cost <= budget) results += sequence
        }
        // Les meilleures lectures, d'après la fréquence des mots et le coût : une suite de mots paie ln(total) par mot ajouté.
        fun rank(split: Split): Double {
            val words = if (split.elided) split.parts.drop(1) else split.parts
            return words.sumOf { CandidateScore.FREQUENCY * ln(1.0 + it.frequency) } - (words.size - 1) * logTotal -
                CandidateScore.COST * split.cost
        }
        return results.sortedByDescending(::rank).take(MAX_SPLITS)
    }

    /** Lectures « [elision]' + mot(s) » du mot tapé [typed], de coût au plus [budget]. */
    private fun elidedSplits(elision: String, splitter: Splitter, typed: String, settings: SearchSettings, budget: Double): List<Split> {
        val k = elision.length
        if (k >= typed.length - 1 || !typed.startsWith(elision) || !startsLikeElided(typed[k])) return emptyList()
        return splitter.sequences(k, settings.maxParts - 1)
            .filter { tail -> WordTrie.bareForm(tail.parts[0].word, keepsLetter).firstOrNull()?.let(::startsLikeElided) == true }
            .map { tail ->
                Split(
                    listOf(Hit(elision, 0L, 0.0, 0)) + tail.parts,
                    listOf("'") + tail.joiners,
                    settings.elisionCost + tail.joinCost,
                    1 + tail.joinEdits,
                    elided = true,
                )
            }
            .filter { it.cost <= budget }
    }

    /** Première lettre (forme nue) d'un mot qui peut suivre une élision : voyelle ou h. */
    private fun startsLikeElided(c: Char): Boolean = c in ELIDED_STARTS

    /** Énumère les coupures du mot tapé, avec le meilleur de chaque partie (mémorisé par intervalle). */
    private inner class Splitter(
        private val model: TouchModel,
        private val typedReal: String,
        private val settings: SearchSettings,
        private val proximity: KeyProximity,
        private val budget: Double,
        private val accepts: (word: String, length: Int) -> Boolean,
    ) {
        private val typed = model.typed
        private val partCache = HashMap<Long, List<Hit>>()
        private val sequenceCache = HashMap<Long, List<Split>>()

        /** Les meilleurs mots pour la partie [from] ..< [to] du mot tapé. */
        fun parts(from: Int, to: Int): List<Hit> = partCache.getOrPut(from.toLong() shl Int.SIZE_BITS or to.toLong()) {
            val length = to - from
            val partBudget = minOf(budget, partBudgetFor(length))
            val found = ArrayList<Hit>()
            // Accents du mot tapé : seulement si la forme nue s'aligne lettre à lettre sur la forme réelle.
            val marks = if (typedReal.length == typed.length) marksOf(typedReal.substring(from, to)) else ""
            search(model.slice(from, to), marks, partBudget, partEditsFor(length)) { word, frequency, cost, edits ->
                if (accepts(word, length)) found += Hit(word, frequency, cost, edits)
            }
            found.sortedByDescending { it.score }.take(MAX_PART_HITS)
        }

        /** Suites d'au plus [partsLeft] mots qui couvrent le mot tapé depuis [from] (une seule partie comprise). */
        fun sequences(from: Int, partsLeft: Int): List<Split> =
            sequenceCache.getOrPut(from.toLong() shl Int.SIZE_BITS or partsLeft.toLong()) { computeSequences(from, partsLeft) }

        private fun computeSequences(from: Int, partsLeft: Int): List<Split> {
            val result = ArrayList<Split>()
            if (from > 0) for (hit in parts(from, typed.length)) result += Split(listOf(hit), emptyList(), 0.0, 0, elided = false)
            if (partsLeft < 2) return result
            for (k in from + 1 until typed.length) {
                // Espace oubliée : « bonjourtoi ».
                combine(parts(from, k), sequences(k, partsLeft - 1), settings.forgottenSpaceCost, result)
                // Lettre voisine de l'espace tapée à sa place : « jesuisnla ».
                if (k + 1 < typed.length && settings.touchesSpace(typed[k], proximity)) {
                    combine(parts(from, k), sequences(k + 1, partsLeft - 1), model.spaceSlip(k, settings.spaceSlipCost), result)
                }
            }
            return result.sortedBy { it.cost }.take(MAX_SEQUENCES)
        }

        private fun combine(heads: List<Hit>, tails: List<Split>, joinCost: Double, into: MutableList<Split>) {
            for (head in heads) {
                for (tail in tails) {
                    val split = Split(listOf(head) + tail.parts, listOf(" ") + tail.joiners, joinCost + tail.joinCost, 1 + tail.joinEdits, false)
                    if (split.cost <= budget) into += split
                }
            }
        }
    }

    companion object {
        private const val INFINITE = Double.MAX_VALUE / 4
        private const val ASCII_END = 128

        /** Budget de coût (unité de [KeyProximity.editCost]) selon la longueur du mot tapé (plan : 4,5 / 8,5 / 12,5). */
        fun budgetFor(length: Int): Double = when {
            length <= SHORT_WORD -> SHORT_BUDGET
            length < LONG_WORD -> MEDIUM_BUDGET
            else -> LONG_BUDGET
        }

        /** Nombre maximal de fautes selon la longueur (plan : deux jusqu'à 8 lettres, trois au-delà) : jamais un mot refait. */
        fun maxEditsFor(length: Int): Int = if (length < LONG_WORD) 2 else 3

        private const val SHORT_WORD = 3
        private const val LONG_WORD = 9
        private const val SHORT_BUDGET = 4.5
        private const val MEDIUM_BUDGET = 8.5
        private const val LONG_BUDGET = 12.5

        /** Un mot tapé plus court n'est jamais coupé. */
        private const val MIN_SPLIT_LENGTH = 4

        /** Budget d'une partie : exacte (accents près) jusqu'à 3 lettres, une faute probable au-delà. */
        private fun partBudgetFor(length: Int): Double = if (length <= SHORT_WORD) 0.0 else PART_BUDGET

        private fun partEditsFor(length: Int): Int = if (length <= SHORT_WORD) 0 else 1

        private const val PART_BUDGET = 2.5

        private const val MAX_PART_HITS = 3
        private const val MAX_SEQUENCES = 6
        private const val MAX_SPLITS = 6

        private const val ELIDED_STARTS = "aeiouyh"
    }
}
