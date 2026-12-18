package fr.junade.taipo.dictionary

/**
 * Proximité des touches du clavier pour l'autocorrection.
 *
 * Décision produit : l'autocorrection reste 100 % locale et instantanée, sans modèle IA (le chargement
 * d'un modèle peut prendre plusieurs secondes). La proximité des touches est donc calculée à partir de la
 * géométrie réelle des rangées du clavier : deux lettres sont voisines si leurs touches se touchent ou se
 * recouvrent horizontalement sur la même rangée ou sur deux rangées contiguës.
 *
 * Elle ne change jamais l'ensemble des candidats (la distance d'édition de [Dictionary] reste le filtre) :
 * elle sert à départager les candidats situés à la même distance d'édition. Une faute d'un doigt qui glisse
 * sur la touche d'à côté (« cgat » -> « chat ») est plus probable qu'une lettre sans rapport avec la touche
 * visée.
 *
 * Classe pure (aucune dépendance Android) : le module de l'application construit les rangées à partir des
 * dispositions réelles (voir KeyProximityFactory).
 */
class KeyProximity private constructor(
    private val neighbors: Map<Char, Set<Char>>,
    private val missingLetterCost: Int,
    // Centre de chaque touche de caractère, par caractère exact en minuscule (04/12/2026) : x en largeurs de touche depuis le bord
    // gauche du clavier, y en rangées depuis la rangée du haut. Sert à juger la position réelle des appuis (voir [touchPenalty]).
    private val centers: Map<Char, Center> = emptyMap(),
    private val slots: List<Slot> = emptyList(),
) {

    private class Center(val x: Float, val row: Int)

    /** Touche de caractère placée : [start] et [end] en largeurs de touche depuis le bord gauche, rangée [row] depuis le haut. */
    private class Slot(val char: Char, val row: Int, val start: Float, val end: Float)

    /** Nombre de rangées de la géométrie (banc : simulation des appuis). */
    internal val rowCount: Int get() = (slots.maxOfOrNull { it.row } ?: -1) + 1

    /** Centre de la touche qui porte exactement [c] (minuscule) : x en largeurs de touche, rangée ; null si aucune touche ne le porte. */
    internal fun keyCenter(c: Char): Pair<Float, Int>? =
        slots.firstOrNull { it.char == c }?.let { (it.start + it.end) / 2f to it.row }

    /**
     * Caractère de la touche sous [x] (largeurs de touche) dans la rangée [row], comme `KeyboardView.keyAt` ; hors de toute touche de
     * caractère (marge, Maj, Effacer), la touche de caractère la plus proche de la rangée (banc : simulation des appuis).
     */
    internal fun keyAt(x: Float, row: Int): Char? = slots.filter { it.row == row }.minByOrNull { slot ->
        when {
            x < slot.start -> slot.start - x
            x >= slot.end -> x - slot.end
            else -> -1f
        }
    }?.char

    /** Une touche d'une rangée : [char] est null pour une touche sans caractère (Maj, Effacer...) ; [SPACE] pour la barre d'espace. */
    class KeyBox(val char: Char?, val weight: Float)

    /** Faux pour [NONE] : aucune information de proximité, le coût pondéré n'est alors pas utilisé. */
    val isEnabled: Boolean get() = neighbors.isNotEmpty()

    /** Vrai si [a] et [b] sont deux touches voisines (insensible à la casse et aux accents). */
    fun areNeighbors(a: Char, b: Char): Boolean {
        val x = fold(a)
        val y = fold(b)
        if (x == y) return false
        return neighbors[x]?.contains(y) == true
    }

    /** Touches voisines de [c] (en minuscules, sans accent) : lettres, chiffres, symboles et [SPACE]. */
    fun neighborsOf(c: Char): Set<Char> = neighbors[fold(c)].orEmpty()

    /** Vrai si la touche de [c] touche la barre d'espace (le doigt vise l'espace et effleure la lettre voisine). */
    fun isNextToSpace(c: Char): Boolean = areNeighbors(c, SPACE)

    /**
     * Coût d'édition pondéré pour passer de [typed] (minuscules) à [candidate] (minuscules), variante
     * « optimal string alignment » comme [Dictionary.damerauLevenshtein] mais avec des coûts qui
     * tiennent compte de la proximité des touches (échelle entière : 2 = « probable », 4 = « normal ») :
     *
     * - substitution par une touche voisine (ou même lettre sans l'accent) : 2 ; autre substitution : 4 ;
     * - lettre en trop dans le mot tapé, doublée ou voisine d'une lettre adjacente (doigt qui effleure deux
     *   touches), ou, en début ou fin de mot, voisine de la barre d'espace (espace visée, lettre touchée) : 2 ;
     *   autre lettre en trop : 4 ;
     * - lettre manquante dans le mot tapé : [DEFAULT_MISSING_LETTER_COST] par défaut (réglable, voir [fromRows]) :
     *   2 par défaut, comme une touche voisine : oublier une lettre est aussi plausible que glisser sur la touche
     *   d'à côté, et à coût égal la fréquence départage (valeur retenue après mesure : 2 corrige mieux que 3 ou 4) ;
     * - inversion de deux lettres voisines : 2.
     *
     * Sert uniquement à départager des candidats déjà à la même distance d'édition ; renvoie 0 si la
     * proximité est désactivée.
     */
    fun editCost(typed: String, candidate: String): Int {
        if (!isEnabled || typed == candidate) return 0
        if (typed.isEmpty()) return candidate.length * missingLetterCost
        if (candidate.isEmpty()) return typed.length * COST_NORMAL

        var twoRowsAgo = IntArray(candidate.length + 1)
        var previousRow = IntArray(candidate.length + 1) { it * missingLetterCost }
        var currentRow = IntArray(candidate.length + 1)

        for (i in 1..typed.length) {
            val typedChar = typed[i - 1]
            currentRow[0] = previousRow[0] + extraCost(typed, i - 1)
            for (j in 1..candidate.length) {
                val candidateChar = candidate[j - 1]
                val substitution = when {
                    typedChar == candidateChar -> 0
                    sameKeyOrNeighbor(typedChar, candidateChar) -> COST_PROBABLE
                    else -> COST_NORMAL
                }
                var value = minOf(
                    currentRow[j - 1] + missingLetterCost, // lettre manquante dans le mot tapé
                    previousRow[j] + extraCost(typed, i - 1), // lettre en trop dans le mot tapé
                    previousRow[j - 1] + substitution,
                )
                if (i > 1 && j > 1 && typedChar == candidate[j - 2] && typed[i - 2] == candidateChar) {
                    value = minOf(value, twoRowsAgo[j - 2] + COST_PROBABLE)
                }
                currentRow[j] = value
            }
            val recycled = twoRowsAgo
            twoRowsAgo = previousRow
            previousRow = currentRow
            currentRow = recycled
        }
        return previousRow[candidate.length]
    }

    /** Coût de la lettre [index] de [typed] si elle est en trop : probable si elle double ou touche une lettre adjacente. */
    private fun extraCost(typed: String, index: Int): Int {
        val c = typed[index]
        val before = typed.getOrNull(index - 1)
        val after = typed.getOrNull(index + 1)
        val touchesBefore = before != null && (fold(before) == fold(c) || areNeighbors(before, c))
        val touchesAfter = after != null && (fold(after) == fold(c) || areNeighbors(after, c))
        val touchesSpace = (index == 0 || index == typed.lastIndex) && areNeighbors(c, SPACE)
        return if (touchesBefore || touchesAfter || touchesSpace) COST_PROBABLE else COST_NORMAL
    }

    private fun sameKeyOrNeighbor(a: Char, b: Char): Boolean = fold(a) == fold(b) || areNeighbors(a, b)

    /** Coût de lire [candidateChar] à la place de [typedChar] (même échelle que [editCost]). */
    private fun substitutionCost(typedChar: Char, candidateChar: Char): Int = when {
        typedChar == candidateChar -> 0
        sameKeyOrNeighbor(typedChar, candidateChar) -> COST_PROBABLE
        else -> COST_NORMAL
    }

    /**
     * Invraisemblance des remplacements de lettres de [candidate] au vu de la position des appuis de [typed] (04/12/2026, comme
     * Gboard) : 0 quand le candidat garde les lettres tapées, et pour chaque lettre remplacée, l'écart de log-vraisemblance entre la
     * touche du candidat et la touche saisie, pour un appui tombé à cet endroit. Modèle d'appui : nuage gaussien autour du centre
     * de la touche visée, de même écart-type ([TOUCH_SIGMA]) horizontalement et verticalement ; [rowHeight] (hauteur d'une rangée,
     * en largeurs de touche) place les rangées les unes par rapport aux autres, comme à l'écran.
     *
     * Un appui au bord de « e », côté « r », ne coûte presque rien pour « r » ; en plein centre de « e », il coûte d'autant plus
     * que la touche du candidat est loin, dans les deux directions (« e » pour « d », la touche du dessous, compte comme « e »
     * pour « r »). Les lettres oubliées, en trop ou inversées ne coûtent rien ici : [editCost] les juge déjà. Même alignement
     * que [editCost] (parmi les alignements de coût minimal, le plus vraisemblable). [offsets] : un écart par lettre de [typed]
     * (null : position inconnue, aucun coût). 0 sans géométrie connue.
     */
    fun touchPenalty(typed: String, candidate: String, offsets: List<TypedTouches.Offset?>, rowHeight: Float): Double {
        if (centers.isEmpty() || offsets.size != typed.length) return 0.0
        if (typed == candidate || candidate.isEmpty()) return 0.0
        val width = candidate.length + 1
        // Alignement sur deux critères : coût d'édition d'abord (celui de [editCost]), puis invraisemblance des appuis.
        var twoRowsAgo = IntArray(width)
        var previousRow = IntArray(width) { it * missingLetterCost }
        var currentRow = IntArray(width)
        var twoRowsAgoPenalty = DoubleArray(width)
        var previousPenalty = DoubleArray(width)
        var currentPenalty = DoubleArray(width)
        for (i in 1..typed.length) {
            val typedChar = typed[i - 1]
            val offset = offsets[i - 1]
            currentRow[0] = previousRow[0] + extraCost(typed, i - 1)
            currentPenalty[0] = previousPenalty[0]
            for (j in 1..candidate.length) {
                val candidateChar = candidate[j - 1]
                var cost = currentRow[j - 1] + missingLetterCost
                var penalty = currentPenalty[j - 1]
                fun consider(c: Int, p: Double) {
                    if (c < cost || (c == cost && p < penalty)) {
                        cost = c
                        penalty = p
                    }
                }
                consider(previousRow[j] + extraCost(typed, i - 1), previousPenalty[j])
                val replaced = if (typedChar == candidateChar) 0.0 else substitutionPenalty(typedChar, candidateChar, offset, rowHeight)
                consider(previousRow[j - 1] + substitutionCost(typedChar, candidateChar), previousPenalty[j - 1] + replaced)
                if (i > 1 && j > 1 && typedChar == candidate[j - 2] && typed[i - 2] == candidateChar) {
                    consider(twoRowsAgo[j - 2] + COST_PROBABLE, twoRowsAgoPenalty[j - 2])
                }
                currentRow[j] = cost
                currentPenalty[j] = penalty
            }
            val recycled = twoRowsAgo
            twoRowsAgo = previousRow
            previousRow = currentRow
            currentRow = recycled
            val recycledPenalty = twoRowsAgoPenalty
            twoRowsAgoPenalty = previousPenalty
            previousPenalty = currentPenalty
            currentPenalty = recycledPenalty
        }
        return previousPenalty[candidate.length]
    }

    /**
     * Pour un appui décalé de [offset] par rapport au centre de la touche de [typed] : log-vraisemblance perdue en lisant
     * [replacement] à la place (jamais négative). 0 si la position ou l'une des deux touches est inconnue.
     */
    private fun substitutionPenalty(typed: Char, replacement: Char, offset: TypedTouches.Offset?, rowHeight: Float): Double {
        if (offset == null) return 0.0
        val hit = centerOf(typed) ?: return 0.0
        val target = centerOf(replacement) ?: return 0.0
        // Position de l'appui, puis écarts à la touche du remplaçant, horizontalement et verticalement.
        val dx = hit.x + offset.dx - target.x
        val dy = (hit.row - target.row) * rowHeight + offset.dy
        val toTarget = dx * dx + dy * dy
        val toHit = offset.dx * offset.dx + offset.dy * offset.dy
        return ((toTarget - toHit) / (2.0 * TOUCH_SIGMA * TOUCH_SIGMA)).coerceAtLeast(0.0)
    }

    /**
     * Centre de la touche de [c] : sa propre touche s'il en a une (å, ö, ñ...), sinon celle de sa lettre de base (é -> e, tapé
     * depuis la bulle de e). Null si aucune touche ne le porte.
     */
    private fun centerOf(c: Char): Center? {
        val lower = c.lowercaseChar()
        return centers[lower] ?: centers[fold(lower)]
    }

    /** Vrai si la position des appuis peut être jugée (géométrie du clavier connue). */
    val hasGeometry: Boolean get() = centers.isNotEmpty()

    // Accès du moteur TRIE (étape 2 du plan du 18/12/2026, voir fr.junade.taipo.dictionary.search.TouchModel) : mêmes règles que
    // [editCost] et [touchPenalty], sans rien changer à leur comportement.

    /** Coût d'une lettre oubliée dans le mot tapé (échelle de [editCost]). */
    internal val missingCost: Int get() = missingLetterCost

    /** Coût de la lettre [index] de [typed] si elle est en trop (échelle de [editCost]). */
    internal fun extraLetterCost(typed: String, index: Int): Int = extraCost(typed, index)

    /** Coût de lire [candidateChar] à la place de [typedChar] (échelle de [editCost]). */
    internal fun replacementCost(typedChar: Char, candidateChar: Char): Int = substitutionCost(typedChar, candidateChar)

    /** Log-vraisemblance perdue en lisant [replacement] pour un appui de [typed] décalé de [offset] (voir [touchPenalty]). */
    internal fun replacementLoss(typed: Char, replacement: Char, offset: TypedTouches.Offset?, rowHeight: Float): Double =
        substitutionPenalty(typed, replacement, offset, rowHeight)

    /** Vrai si [c] (minuscule) a sa propre touche sur la disposition (å, ö, ñ...), et non une bulle d'accents. */
    internal fun hasOwnKey(c: Char): Boolean = c in centers

    /** Coût d'une inversion de deux lettres voisines (échelle de [editCost]). */
    internal val swapCost: Int get() = COST_PROBABLE

    companion object {
        /** Caractère de la barre d'espace dans les rangées de [fromRows]. */
        const val SPACE = ' '

        private const val COST_PROBABLE = 2
        private const val COST_NORMAL = 4

        /** Aucune proximité connue : [Dictionary] se comporte exactement comme avant (départage par fréquence). */
        val NONE = KeyProximity(emptyMap(), COST_NORMAL)

        /**
         * Écart-type de la position d'un appui autour du centre de la touche visée, en largeurs de touche, le même dans les deux
         * directions (voir [touchPenalty]). Réglé sur le banc (`frappe.*`, docs/autocorrection-bench.md).
         */
        const val TOUCH_SIGMA = 0.5

        /** Coût d'une lettre manquante (échelle de [editCost]) : 2 = aussi probable qu'une touche voisine, 4 = erreur quelconque. */
        const val DEFAULT_MISSING_LETTER_COST = 2

        /**
         * Construit la proximité à partir de [rows] (de haut en bas, chaque rangée de gauche à droite). La
         * largeur d'une touche est proportionnelle à son poids, comme à l'écran : chaque rangée occupe toute la
         * largeur du clavier. Deux touches de caractère sont voisines si elles sont sur la même rangée ou sur
         * deux rangées contiguës et se touchent ou se recouvrent horizontalement.
         */
        fun fromRows(
            rows: List<List<KeyBox>>,
            missingLetterCost: Int = DEFAULT_MISSING_LETTER_COST,
        ): KeyProximity {
            class Placed(val char: Char, val row: Int, val start: Float, val end: Float)

            val placed = ArrayList<Placed>()
            val centers = HashMap<Char, Center>()
            val slots = ArrayList<Slot>()
            rows.forEachIndexed { rowIndex, row ->
                val total = row.fold(0f) { acc, key -> acc + key.weight }
                if (total <= 0f) return@forEachIndexed
                var x = 0f
                for (key in row) {
                    val width = key.weight / total
                    key.char?.let {
                        placed += Placed(fold(it), rowIndex, x, x + width)
                        // Centre en largeurs de touche : les rangées ont toutes la largeur du clavier (marges comprises).
                        // Clé : le caractère exact de la touche (« å » a sa touche, distincte de celle de « a »).
                        centers.putIfAbsent(it.lowercaseChar(), Center((x + width / 2f) * total, rowIndex))
                        slots += Slot(it.lowercaseChar(), rowIndex, x * total, (x + width) * total)
                    }
                    x += width
                }
            }

            val result = HashMap<Char, MutableSet<Char>>()
            for (a in placed) {
                for (b in placed) {
                    if (a === b || a.char == b.char) continue
                    if (kotlin.math.abs(a.row - b.row) > 1) continue
                    // Marge de 1 % de la largeur du clavier : deux touches côte à côte se touchent exactement.
                    val overlap = minOf(a.end, b.end) - maxOf(a.start, b.start)
                    if (overlap >= -TOUCH_TOLERANCE) result.getOrPut(a.char) { HashSet() }.add(b.char)
                }
            }
            return KeyProximity(result, missingLetterCost, centers, slots)
        }

        private const val TOUCH_TOLERANCE = 0.01f

        /** Lettre de base en minuscule (« É » -> « e »). */
        private fun fold(c: Char): Char {
            val lower = c.lowercaseChar()
            if (lower.code < 128) return lower
            // « ñ » est une lettre à part, avec sa propre touche (clavier espagnol) : elle ne se replie pas sur « n ».
            if (lower == 'ñ') return lower
            return Dictionary.foldAccents(lower.toString()).firstOrNull() ?: lower
        }
    }
}
