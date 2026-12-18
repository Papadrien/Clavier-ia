package fr.junade.taipo.dictionary.search

import fr.junade.taipo.dictionary.CandidateScore
import fr.junade.taipo.dictionary.KeyProximity
import fr.junade.taipo.dictionary.WordForms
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
    /** Coût d'un accent ou d'une apostrophe tapés mais absents du candidat : compte aussi pour une faute (voir [SearchSettings]). */
    private val removedAccentCost: Double = SearchSettings.REMOVED_ACCENT_COST,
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
     * [typedReal] : le mot tapé tel quel (minuscules, accents compris), pour juger les accents de chaque mot trouvé (voir [finalCost]).
     */
    fun search(model: TouchModel, typedReal: String, budget: Double, maxEdits: Int, pruner: Pruner? = null, visitor: Visitor) {
        if (model.typed.isEmpty()) return
        Walk(model, typedReal, budget, maxEdits, pruner, visitor).run()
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

    /** Accents du mot tapé (voir [marksOf]), sans ses apostrophes : celles-ci restent dans le parcours ([WordTrie.typedForm]). */
    fun typedMarksOf(word: String): String = marksOf(word).replace("'", "")

    /**
     * Accents et apostrophes qui changent entre [typedMarks] et [candidateMarks] (multiensembles) : ceux que le candidat ajoute
     * (oubliés à la frappe) et ceux qu'il retire (tapés exprès, par appui long). Résultat : ajoutés + [REMOVED_SHIFT] x retirés.
     */
    private fun markChanges(typedMarks: String, candidateMarks: String): Int {
        if (typedMarks.isEmpty()) return candidateMarks.length
        val remaining = StringBuilder(typedMarks)
        var added = 0
        for (c in candidateMarks) {
            val at = remaining.indexOf(c.toString())
            if (at >= 0) remaining.deleteCharAt(at) else added++
        }
        // Un accent remplacé par un autre (é tapé, è voulu) compte comme un ajout, pas comme un retrait.
        val removed = (remaining.length - added).coerceAtLeast(0)
        return added + REMOVED_SHIFT * removed
    }

    /** Coût et fautes d'un mot trouvé, accents compris. */
    private class Final(val cost: Double, val edits: Int)

    /**
     * Coût final de [word] (forme réelle) pour le mot tapé [typedReal] : l'alignement est refait sur les formes réelles, pour que
     * l'accent d'une lettre déjà fautive ne coûte rien de plus (« vexf » -> « vexé » : une touche voisine, pas une touche et un
     * accent), qu'un accent oublié sur une lettre bien tapée coûte [accentCost] (sans faute) et qu'un accent tapé mais retiré coûte
     * [removedAccentCost] (une faute). Repli quand les formes ne s'alignent pas lettre à lettre (« œ », « ß ») : le coût du
     * parcours, plus le décompte des accents qui changent ([markChanges]). [pathCost], [pathEdits] : ceux du parcours.
     */
    @Suppress("LongParameterList")
    private fun finalCost(model: TouchModel, typedReal: String, typedMarks: String, word: String, pathCost: Double, pathEdits: Int): Final {
        if (typedReal == word) return Final(0.0, 0)
        // Ni accent ni apostrophe d'un côté comme de l'autre : le parcours a déjà le bon coût.
        if (typedMarks.isEmpty() && '\'' !in typedReal && marksOf(word).isEmpty()) return Final(pathCost, pathEdits)
        val final = if (typedReal.length == model.typed.length && alignsLetterByLetter(word)) {
            aligned(model, typedReal, word)
        } else {
            val changes = markChanges(typedMarks, marksOf(word))
            val removed = changes / REMOVED_SHIFT
            Final(pathCost + accentCost * (changes % REMOVED_SHIFT) + removedAccentCost * removed, pathEdits + removed)
        }
        // Apostrophe ajoutée avec des lettres ajoutées (« property » -> « property's », « islam » -> « l'islam ») : une autre forme
        // du mot tapé plutôt qu'une faute de frappe ; l'apostrophe y compte comme une lettre oubliée (faute et coût), comme dans le
        // moteur historique. Seule (« jai » -> « j'ai »), elle reste sans faute.
        val addsApostrophe = '\'' in word && '\'' !in typedReal && word.count { it != '\'' } > model.typed.length
        if (addsApostrophe) return Final(final.cost - accentCost + model.missing, final.edits + 1)
        // Accent changé en plus de deux fautes qui ne sont pas toutes deux probables (« entkalkt » -> « enthält » : touche lointaine et
        // lettre oubliée) : l'accent compte comme une faute, comme dans le moteur d'origine. Deux touches voisines ratées et un accent
        // oublié (« dpnr » -> « don't ») restent à deux fautes.
        val accentsChanged = final.cost > pathCost
        return if (accentsChanged && final.edits >= 2 && pathCost > TWO_PROBABLE_FAULTS) Final(final.cost, final.edits + 1) else final
    }

    /** Vrai si chaque lettre de [word] a une seule lettre nue (pas de « œ » ni de « ß »). */
    private fun alignsLetterByLetter(word: String): Boolean = word.all { it.code < ASCII_END || it == '\'' || bareChar(it) != null }

    /** Lettre nue de [c] ([WordTrie.bareForm]) si elle tient en une lettre ; null sinon. */
    private fun bareChar(c: Char): Char? {
        if (c.code < ASCII_END || keepsLetter(c)) return c
        val folded = WordForms.foldAccents(c.toString())
        return folded.singleOrNull()
    }

    /** Alignement pondéré de [typed] (mot tapé réel) sur [word], mêmes pas que le parcours, avec les accents (voir [finalCost]). */
    private fun aligned(model: TouchModel, typed: String, word: String): Final {
        val m = word.length
        var twoAgo = DoubleArray(m + 1)
        var above = DoubleArray(m + 1)
        var row = DoubleArray(m + 1)
        var twoAgoEdits = IntArray(m + 1)
        var aboveEdits = IntArray(m + 1)
        var rowEdits = IntArray(m + 1)
        for (j in 1..m) {
            above[j] = above[j - 1] + missingCost(model, word[j - 1])
            aboveEdits[j] = aboveEdits[j - 1] + if (word[j - 1] == '\'') 0 else 1
        }
        for (i in 1..typed.length) {
            val t = typed[i - 1]
            row[0] = above[0] + model.extra(i - 1)
            rowEdits[0] = aboveEdits[0] + 1
            for (j in 1..m) {
                val c = word[j - 1]
                var cost = above[j - 1] + replaceCost(model, i - 1, t, c)
                var edits = aboveEdits[j - 1] + replaceEdits(model, i - 1, t, c)
                fun take(candidate: Double, candidateEdits: Int) {
                    if (candidate < cost || (candidate == cost && candidateEdits < edits)) {
                        cost = candidate
                        edits = candidateEdits
                    }
                }
                take(row[j - 1] + missingCost(model, c), rowEdits[j - 1] + if (c == '\'') 0 else 1)
                take(above[j] + model.extra(i - 1), aboveEdits[j] + 1)
                if (isSwapAt(typed, word, i, j)) take(twoAgo[j - 2] + model.swap, twoAgoEdits[j - 2] + 1)
                row[j] = cost
                rowEdits[j] = edits
            }
            val recycled = twoAgo
            twoAgo = above
            above = row
            row = recycled
            val recycledEdits = twoAgoEdits
            twoAgoEdits = aboveEdits
            aboveEdits = rowEdits
            rowEdits = recycledEdits
        }
        return Final(above[m], aboveEdits[m])
    }

    /** Vrai si les lettres [i] - 1 et [i] de [typed] sont celles de [j] - 1 et [j] de [word], inversées (indices à partir de 1). */
    private fun isSwapAt(typed: String, word: String, i: Int, j: Int): Boolean =
        i >= 2 && j >= 2 && typed[i - 1] != word[j - 1] && typed[i - 1] == word[j - 2] && typed[i - 2] == word[j - 1]

    /** Lettre [c] du mot voulu absente du mot tapé : une apostrophe oubliée coûte [accentCost], sans faute. */
    private fun missingCost(model: TouchModel, c: Char): Double = if (c == '\'') accentCost else model.missing

    /** Coût de lire [c] (lettre réelle du mot voulu) pour la lettre tapée [t] (position [index]). */
    private fun replaceCost(model: TouchModel, index: Int, t: Char, c: Char): Double {
        if (t == c) return 0.0
        val bare = bareChar(c) ?: c
        if (bare != model.typed[index]) return model.replace(index, bare) // autre touche : l'accent de [c] ne coûte rien de plus
        // Même lettre de base : seul l'accent change. Retirer un accent tapé exprès coûte une faute.
        return if (isAccentRemoved(model, index, t, c)) removedAccentCost else accentCost
    }

    /** Fautes comptées pour [replaceCost] : une autre touche, ou un accent tapé retiré. */
    private fun replaceEdits(model: TouchModel, index: Int, t: Char, c: Char): Int {
        if (t == c) return 0
        val bare = bareChar(c) ?: c
        if (bare != model.typed[index]) return 1
        return if (isAccentRemoved(model, index, t, c)) 1 else 0
    }

    /** Vrai si la lettre tapée [t] portait un accent et que [c], de même lettre de base, n'en porte pas. */
    private fun isAccentRemoved(model: TouchModel, index: Int, t: Char, c: Char): Boolean = t != model.typed[index] && c == model.typed[index]

    /** Un parcours de l'arbre : lignes de programmation dynamique, une par profondeur. */
    private inner class Walk(
        private val model: TouchModel,
        private val typedReal: String,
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
        private val typedMarks = typedMarksOf(typedReal)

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
                val final = finalCost(model, typedReal, typedMarks, word, cost, faults)
                if (final.edits <= maxEdits) visitor.visit(word, trie.entryFrequency[entry], final.cost, final.edits)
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
            val real = if (typedReal.length == typed.length) typedReal.substring(from, to) else typed.substring(from, to)
            // Langue à mots composés : parties sans faute (« schwesterherz » n'est pas « schwestern herz »).
            val partEdits = if (settings.compounds) 0 else partEditsFor(length)
            search(model.slice(from, to), real, partBudget, partEdits) { word, frequency, cost, edits ->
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

        // Codage des changements d'accents (voir [markChanges]) : ajoutés + REMOVED_SHIFT x retirés.
        private const val REMOVED_SHIFT = 1_000
        private const val ASCII_END = 128

        /**
         * Budget de coût (unité de [KeyProximity.editCost]) selon la longueur du mot tapé (plan : 4,5 / 8,5 / 12,5) ; le plus grand dès
         * que trois fautes sont permises ([threeEdits]).
         */
        fun budgetFor(length: Int, threeEdits: Boolean = false): Double = when {
            threeEdits -> LONG_BUDGET
            length <= SHORT_WORD -> SHORT_BUDGET
            length < LONG_WORD -> MEDIUM_BUDGET
            else -> LONG_BUDGET
        }

        private const val SHORT_WORD = 3
        private const val LONG_WORD = 9

        /** Coût de deux fautes probables (2 + 2, unités de [KeyProximity.editCost]), plus une marge pour la position des appuis. */
        private const val TWO_PROBABLE_FAULTS = 5.0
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
