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

    /** Mémoire approchée de l'arbre parcouru ([WordTrie.approximateBytes]). */
    val approximateBytes: Long get() = trie.approximateBytes

    /** Reçoit chaque mot trouvé : forme réelle, fréquence, coût du chemin (accents compris), nombre de fautes. */
    fun interface Visitor {
        fun visit(word: String, frequency: Long, cost: Double, edits: Int)
    }

    /**
     * Coupe une branche qui ne peut plus compter : appelé avec `ln(1 + f)`, f la plus grande fréquence du sous-arbre, le plus petit
     * coût et le plus petit nombre de fautes de la ligne. Faux : aucun mot du sous-arbre ne peut entrer parmi les deux premiers du
     * concours. Doit rester vrai pour un coût et des fautes plus petits s'il l'est pour de plus grands (le parcours l'appelle aussi
     * avec la ligne du parent, plus petite, pour ne pas calculer celle d'un enfant perdu d'avance).
     */
    fun interface Pruner {
        fun canMatter(maxLogFrequency: Double, minCost: Double, minEdits: Int): Boolean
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
        Walk(model, typedReal, budget, maxEdits, pruner, visitor, null).run()
    }

    /** Reçoit chaque mot trouvé par [searchPrefixes] : longueur du début lu, puis comme [Visitor]. */
    fun interface PrefixVisitor {
        fun visit(length: Int, word: String, frequency: Long, cost: Double, edits: Int)
    }

    /**
     * [search] pour chaque début du mot tapé de [model] à la fois : un seul parcours au lieu d'un par longueur. Le début de L lettres
     * se lit avec le budget [budgets][L] et au plus [maxEdits][L] fautes ; [realOf] (L) donne sa forme réelle. Mêmes mots, mêmes coûts
     * et fautes que [search] sur `model.slice(0, L)`, à une réserve près : les fautes permises valent 0 ou 1, et 0 seulement avec
     * un budget nul ou des parties sans faute (cas de [Splitter]) ; une case n'y passe alors qu'exacte, dans un parcours comme dans
     * l'autre.
     */
    fun searchPrefixes(model: TouchModel, realOf: (Int) -> String, budgets: DoubleArray, maxEdits: IntArray, visitor: PrefixVisitor) {
        val n = model.typed.length
        if (n == 0) return
        val prefixes = Prefixes(model, realOf, budgets, maxEdits, visitor)
        Walk(model, realOf(n), (1..n).maxOf { budgets[it] }, (1..n).maxOf { maxEdits[it] }, null, null, prefixes).run()
    }

    /** Débuts lus par [searchPrefixes] ; modèle et accents de chaque début calculés au premier mot trouvé. */
    private inner class Prefixes(
        private val model: TouchModel,
        val realOf: (Int) -> String,
        val budgets: DoubleArray,
        val maxEdits: IntArray,
        val visitor: PrefixVisitor,
    ) {
        /** Coût de la dernière lettre d'un début si elle est en trop ([TouchModel.endExtra]). */
        val endExtras = DoubleArray(model.typed.length) { model.endExtra(it) }

        /** Vrai si la lettre [index] coûte autant en trop à la fin d'un début qu'au milieu : la colonne finale vaut alors la colonne. */
        val sameEnd = BooleanArray(model.typed.length) { endExtras[it] == model.extra(it) }
        private val models = arrayOfNulls<TouchModel>(model.typed.length + 1)
        private val marks = arrayOfNulls<String>(model.typed.length + 1)

        fun modelOf(length: Int): TouchModel = models[length] ?: model.slice(0, length).also { models[length] = it }

        fun marksOf(length: Int): String = marks[length] ?: typedMarksOf(realOf(length)).also { marks[length] = it }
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
                if (isSwapAt(typed, word, i, j)) take(twoAgo[j - 2] + model.swap + swapAccentCost(typed, word, i, j), twoAgoEdits[j - 2] + 1)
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

    /**
     * Vrai si les lettres [i] - 1 et [i] de [typed] sont celles de [j] - 1 et [j] de [word], inversées (indices à partir de 1), un
     * accent oublié en plus compris (journal de frappe du 29/12/2026 : « derneire » -> « dernière », une inversion, pas deux fautes).
     */
    private fun isSwapAt(typed: String, word: String, i: Int, j: Int): Boolean =
        i >= 2 && j >= 2 && typed[i - 1] != word[j - 1] && sameKey(typed[i - 1], word[j - 2]) && sameKey(typed[i - 2], word[j - 1])

    /** Lettre tapée [t] pour la lettre voulue [c] : la même, ou sa lettre nue (accent oublié). */
    private fun sameKey(t: Char, c: Char): Boolean = t == c || t == bareChar(c)

    /** Accents oubliés sur les deux lettres inversées vues par [isSwapAt] : [accentCost] chacun, sans faute. */
    private fun swapAccentCost(typed: String, word: String, i: Int, j: Int): Double =
        (if (typed[i - 1] != word[j - 2]) accentCost else 0.0) + (if (typed[i - 2] != word[j - 1]) accentCost else 0.0)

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

    /**
     * Un parcours de l'arbre : lignes de programmation dynamique, une par profondeur, rangées à plat ([costs] : case j de la profondeur
     * d en `d * width + j`). Avec [prefixes] ([searchPrefixes]), chaque ligne garde aussi, pour chaque longueur L, la case finale du
     * début de L lettres ([endCosts]) : elle ne diffère de la case L de la ligne que par la lettre L - 1 tapée en trop, qui finit alors
     * le mot ([Prefixes.endExtras]).
     */
    @Suppress("LongParameterList")
    private inner class Walk(
        private val model: TouchModel,
        private val typedReal: String,
        private val budget: Double,
        private val maxEdits: Int,
        private val pruner: Pruner?,
        private val visitor: Visitor?,
        private val prefixes: Prefixes?,
    ) {
        private val typed = model.typed
        private val n = typed.length
        private val width = n + 1
        private val maxDepth = n + maxEdits
        private val costs = DoubleArray((maxDepth + 1) * width)
        private val edits = IntArray((maxDepth + 1) * width)
        private val labels = CharArray(maxDepth + 1)
        private val extras = DoubleArray(n) { model.extra(it) }
        private val missing = model.missing
        private val swap = model.swap
        private val typedMarks = typedMarksOf(typedReal)
        private val endCosts = DoubleArray(if (prefixes == null) 0 else costs.size)
        private val endEdits = IntArray(endCosts.size)

        // Le mot tapé le plus court à lire : tout début peut finir dès la première lettre avec [prefixes].
        private val shortestTyped = if (prefixes == null) n else 1

        // Plus petit nombre de fautes de la dernière ligne remplie, parmi ses cases dans le budget (voir [Pruner]).
        private var rowMinEdits = 0

        fun run() {
            costs[0] = 0.0
            edits[0] = 0
            for (j in 1..n) {
                edits[j] = j
                costs[j] = if (j > maxEdits) INFINITE else costs[j - 1] + extras[j - 1]
            }
            if (prefixes != null) {
                for (length in 1..n) {
                    endEdits[length] = length
                    endCosts[length] = if (length > maxEdits) INFINITE else costs[length - 1] + prefixes.endExtras[length - 1]
                }
            }
            descend(WordTrie.ROOT, 0, 0.0, 0)
        }

        /**
         * Visite [node] puis ses enfants. [minCost], [minEdits] : ceux de la ligne de [node] ; la ligne d'un enfant ne peut pas
         * descendre plus bas, ils suffisent donc à écarter sans calcul un enfant que [pruner] couperait de toute façon.
         */
        private fun descend(node: Int, depth: Int, minCost: Double, minEdits: Int) {
            val trie = trie
            if (depth > 0 && trie.firstEntry[node] >= 0) visitWords(node, depth)
            if (depth == maxDepth) return
            var child = trie.firstChild[node]
            while (child >= 0) {
                val logFrequency = trie.maxLogFrequency[child]
                if (isLongEnough(child, depth + 1) && (pruner == null || pruner.canMatter(logFrequency, minCost, minEdits))) {
                    val childCost = fillRow(trie.label[child], depth + 1)
                    val childEdits = rowMinEdits
                    if (childCost <= budget && (pruner == null || pruner.canMatter(logFrequency, childCost, childEdits))) {
                        descend(child, depth + 1, childCost, childEdits)
                    }
                }
                child = trie.nextSibling[child]
            }
        }

        /**
         * Vrai si un mot du sous-arbre de [node] (profondeur [depth]) peut être assez long : un mot de D lettres ne lit pas plus de
         * D + [maxEdits] lettres tapées (bande de [fillRow]), sa dernière case serait infinie.
         */
        private fun isLongEnough(node: Int, depth: Int): Boolean {
            val remaining = trie.maxRemaining[node].toInt()
            return remaining == WordTrie.UNBOUNDED_REMAINING || depth + remaining + maxEdits >= shortestTyped
        }

        private fun visitWords(node: Int, depth: Int) {
            if (prefixes != null) return visitPrefixes(prefixes, node, depth)
            val visitor = visitor ?: return
            val cost = costs[depth * width + n]
            if (cost > budget) return
            val faults = edits[depth * width + n]
            var entry = trie.firstEntry[node]
            while (entry >= 0) {
                val word = trie.entryWord[entry]
                val final = finalCost(model, typedReal, typedMarks, word, cost, faults)
                if (final.edits <= maxEdits) visitor.visit(word, trie.entryFrequency[entry], final.cost, final.edits)
                entry = trie.entryNext[entry]
            }
        }

        /** Les mots de [node] pour chaque début dont la case finale ([endCosts]) tient dans son budget. */
        private fun visitPrefixes(prefixes: Prefixes, node: Int, depth: Int) {
            for (length in maxOf(1, depth - maxEdits)..minOf(n, depth + maxEdits)) {
                val cost = endCosts[depth * width + length]
                if (cost > prefixes.budgets[length]) continue
                val faults = endEdits[depth * width + length]
                var entry = trie.firstEntry[node]
                while (entry >= 0) {
                    val word = trie.entryWord[entry]
                    val final = finalCost(prefixes.modelOf(length), prefixes.realOf(length), prefixes.marksOf(length), word, cost, faults)
                    if (final.edits <= prefixes.maxEdits[length]) {
                        prefixes.visitor.visit(length, word, trie.entryFrequency[entry], final.cost, final.edits)
                    }
                    entry = trie.entryNext[entry]
                }
            }
        }

        /**
         * Ligne de la profondeur [depth] pour la lettre [c] ; renvoie son plus petit coût. Seule la bande des cases à [maxEdits] fautes
         * au plus de la diagonale est calculée (une case plus loin compte au moins `|j - depth|` fautes) ; ses deux bords et la
         * dernière case, lus ensuite, sont remis à l'infini.
         */
        private fun fillRow(c: Char, depth: Int): Double {
            labels[depth] = c
            val base = depth * width
            val replacements = model.replacementsFor(c)
            // Lettre du mot voulu absente du mot tapé, avant toute lettre tapée.
            edits[base] = edits[base - width] + 1
            costs[base] = if (edits[base] > maxEdits) INFINITE else costs[base - width] + missing
            var best = costs[base]
            var bestEdits = if (best <= budget) edits[base] else Int.MAX_VALUE
            val from = maxOf(1, depth - maxEdits)
            val to = minOf(n, depth + maxEdits)
            if (from - 1 >= 1) costs[base + from - 1] = INFINITE
            if (to + 1 <= n) costs[base + to + 1] = INFINITE
            if (to < n) costs[base + n] = INFINITE
            for (j in from..to) {
                val cost = fillCell(c, depth, j, replacements[j - 1], costs, edits, extras[j - 1])
                if (cost < best) best = cost
                if (cost <= budget && edits[base + j] < bestEdits) bestEdits = edits[base + j]
            }
            if (prefixes != null) {
                // Cases finales des débuts : même calcul, la lettre L - 1 en trop finissant le mot, la case d'au-dessus étant finale.
                if (from - 1 >= 1) endCosts[base + from - 1] = INFINITE
                if (to + 1 <= n) endCosts[base + to + 1] = INFINITE
                for (length in from..to) {
                    if (prefixes.sameEnd[length - 1]) {
                        endCosts[base + length] = costs[base + length]
                        endEdits[base + length] = edits[base + length]
                        continue
                    }
                    val cost = fillCell(c, depth, length, replacements[length - 1], endCosts, endEdits, prefixes.endExtras[length - 1])
                    if (cost < best) best = cost
                    if (cost <= budget && endEdits[base + length] < bestEdits) bestEdits = endEdits[base + length]
                }
            }
            rowMinEdits = bestEdits
            return best
        }

        /**
         * Meilleur pas vers la case [j] de la profondeur [depth] (lettre [c]) : lettre lue, oubliée, en trop, ou inversion ; à coût
         * égal, le moins de fautes. Écrit la case dans [into] et [intoEdits] (lignes de [costs] ou de [endCosts], d'où vient aussi la
         * case d'au-dessus : lettre oubliée) et renvoie son coût, infini au-delà de [maxEdits] fautes. [extra] : coût de la lettre
         * tapée [j] - 1 en trop.
         */
        @Suppress("LongParameterList")
        private fun fillCell(c: Char, depth: Int, j: Int, replace: Double, into: DoubleArray, intoEdits: IntArray, extra: Double): Double {
            val here = depth * width + j
            val diagonal = here - width - 1
            var cost = costs[diagonal] + replace
            var faults = edits[diagonal] + if (replace == 0.0) 0 else 1
            // Lettre oubliée.
            val upCost = into[here - width] + missing
            val upFaults = intoEdits[here - width] + 1
            if (upCost < cost || (upCost == cost && upFaults < faults)) {
                cost = upCost
                faults = upFaults
            }
            // Lettre tapée en trop.
            val leftCost = costs[here - 1] + extra
            val leftFaults = edits[here - 1] + 1
            if (leftCost < cost || (leftCost == cost && leftFaults < faults)) {
                cost = leftCost
                faults = leftFaults
            }
            if (isSwap(c, depth, j)) {
                val swapCost = costs[diagonal - width - 1] + swap
                val swapFaults = edits[diagonal - width - 1] + 1
                if (swapCost < cost || (swapCost == cost && swapFaults < faults)) {
                    cost = swapCost
                    faults = swapFaults
                }
            }
            if (faults > maxEdits) cost = INFINITE
            into[here] = cost
            intoEdits[here] = faults
            return cost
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
        private val prefixCache = HashMap<Int, Array<List<Hit>>>()
        private val sequenceCache = HashMap<Long, List<Split>>()

        /** Les meilleurs mots pour la partie [from] ..< [to] du mot tapé. */
        fun parts(from: Int, to: Int): List<Hit> = partsFrom(from)[to - from]

        /** Les meilleurs mots de chaque partie qui commence en [from], par longueur : un seul parcours ([searchPrefixes]). */
        private fun partsFrom(from: Int): Array<List<Hit>> = prefixCache.getOrPut(from) {
            val rest = typed.length - from
            val budgets = DoubleArray(rest + 1) { length -> minOf(budget, partBudgetFor(length)) }
            // Langue à mots composés : parties sans faute (« schwesterherz » n'est pas « schwestern herz »).
            val maxEdits = IntArray(rest + 1) { length -> if (settings.compounds) 0 else partEditsFor(length) }
            // Accents du mot tapé : seulement si la forme nue s'aligne lettre à lettre sur la forme réelle.
            val source = if (typedReal.length == typed.length) typedReal else typed
            val found = Array(rest + 1) { ArrayList<Hit>() }
            val realOf = { length: Int -> source.substring(from, from + length) }
            searchPrefixes(model.slice(from, typed.length), realOf, budgets, maxEdits) { length, word, frequency, cost, edits ->
                if (accepts(word, length)) found[length] += Hit(word, frequency, cost, edits)
            }
            Array(rest + 1) { length -> found[length].sortedByDescending { it.score }.take(MAX_PART_HITS) }
        }

        /** Suites d'au plus [partsLeft] mots qui couvrent le mot tapé depuis [from] (une seule partie comprise). */
        fun sequences(from: Int, partsLeft: Int): List<Split> =
            sequenceCache.getOrPut(from.toLong() shl Int.SIZE_BITS or partsLeft.toLong()) { computeSequences(from, partsLeft) }

        private fun computeSequences(from: Int, partsLeft: Int): List<Split> {
            val result = ArrayList<Split>()
            if (from > 0) for (hit in parts(from, typed.length)) result += Split(listOf(hit), emptyList(), 0.0, 0, elided = false)
            if (partsLeft < 2) return result
            // Les suites de fin d'abord : une partie de tête n'est cherchée que si une suite peut la suivre (la plupart des coupures
            // d'un mot collé n'en ont aucune, et chaque partie est une recherche dans l'arbre).
            for (k in from + 1 until typed.length) {
                // Espace oubliée : « bonjourtoi ».
                combineIfPossible(from, k, sequences(k, partsLeft - 1), settings.forgottenSpaceCost, result)
                // Lettre voisine de l'espace tapée à sa place : « jesuisnla ».
                if (k + 1 < typed.length && settings.touchesSpace(typed[k], proximity)) {
                    combineIfPossible(from, k, sequences(k + 1, partsLeft - 1), model.spaceSlip(k, settings.spaceSlipCost), result)
                }
            }
            return result.sortedBy { it.cost }.take(MAX_SEQUENCES)
        }

        /** [combine] avec les mots de [from] ..< [to] en tête, cherchés seulement si l'une des [tails] tient dans le budget. */
        private fun combineIfPossible(from: Int, to: Int, tails: List<Split>, joinCost: Double, into: MutableList<Split>) {
            if (tails.any { joinCost + it.cost <= budget }) combine(parts(from, to), tails, joinCost, into)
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
