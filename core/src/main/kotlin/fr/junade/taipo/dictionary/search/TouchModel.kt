package fr.junade.taipo.dictionary.search

import fr.junade.taipo.dictionary.CandidateScore
import fr.junade.taipo.dictionary.KeyProximity
import fr.junade.taipo.dictionary.TypedTouches

/**
 * Coût de chaque pas du parcours de [TrieSearch] pour un mot tapé (étape 2 du plan du 18/12/2026), dans l'unité de
 * [KeyProximity.editCost] : 2 = faute probable, 4 = faute quelconque.
 *
 * - Sans position d'appui : les coûts de [KeyProximity.editCost] (touche voisine, lettre oubliée, lettre en trop doublée ou
 *   voisine, inversion).
 * - Avec la position d'un appui ([offsets]) : le remplacement d'une lettre coûte en plus la log-vraisemblance perdue d'après le
 *   nuage gaussien autour des touches ([KeyProximity.replacementLoss]), ramenée à l'unité de coût. Elle remplace la pénalité
 *   d'appui que le moteur d'origine ajoute après coup ([KeyProximity.touchPenalty]) : rien n'est compté deux fois, et le score
 *   final vaut celui du moteur d'origine pour un même alignement.
 *
 * [typed] : forme nue du mot tapé ([WordTrie.bareForm]) ; [offsets] : un écart par lettre de [typed], ou null.
 */
internal class TouchModel(
    private val proximity: KeyProximity,
    val typed: String,
    private val offsets: List<TypedTouches.Offset?>?,
    private val rowHeight: Float,
) {

    /** Coût d'une lettre du mot voulu absente du mot tapé. */
    val missing: Double = if (proximity.isEnabled) proximity.missingCost.toDouble() else COST_NORMAL

    /** Coût d'une inversion de deux lettres voisines. */
    val swap: Double = if (proximity.isEnabled) proximity.swapCost.toDouble() else COST_NORMAL

    // Coût de chaque lettre tapée si elle est en trop (doublée, voisine d'une lettre adjacente, ou de l'espace en bord de mot).
    // Une apostrophe tapée en trop coûte au plus [APOSTROPHE_EXTRA] : celle d'un mot élidé que l'arbre range sans apostrophe.
    private val extras: DoubleArray = DoubleArray(typed.length) { index -> extraCost(typed, index) }

    // Coûts de remplacement déjà calculés : par lettre du mot voulu, un tableau sur les lettres tapées.
    // Lettres d'un octet dans un tableau (pas de clé `Char` mise en boîte à chaque ligne du parcours), les autres dans une table.
    private val latinReplacements = arrayOfNulls<DoubleArray>(LATIN_LIMIT)
    private val otherReplacements = HashMap<Char, DoubleArray>()

    /** Coût de la lettre tapée [index] si elle est en trop. */
    fun extra(index: Int): Double = extras[index]

    /** Coût de la lettre tapée [index] si elle est en trop et finit le mot tapé : celui de `slice(0, index + 1)`. */
    fun endExtra(index: Int): Double = if (index == typed.lastIndex) extras[index] else extraCost(typed.substring(0, index + 1), index)

    private fun extraCost(word: String, index: Int): Double {
        val cost = if (proximity.isEnabled) proximity.extraLetterCost(word, index).toDouble() else COST_NORMAL
        return if (word[index] == '\'') minOf(cost, APOSTROPHE_EXTRA) else cost
    }

    /** Coût de lire [wanted] (lettre du mot voulu) à la place de la lettre tapée [index] ; 0 si ce sont les mêmes. */
    fun replace(index: Int, wanted: Char): Double = replacementsFor(wanted)[index]

    /**
     * Coûts de lire [wanted] à la place de chaque lettre tapée (0 là où c'est la même lettre), calculés une fois par lettre : le
     * parcours de l'arbre lit ce tableau pour toute une ligne.
     */
    fun replacementsFor(wanted: Char): DoubleArray {
        if (wanted.code >= LATIN_LIMIT) return otherReplacements.getOrPut(wanted) { computeReplacements(wanted) }
        return latinReplacements[wanted.code] ?: computeReplacements(wanted).also { latinReplacements[wanted.code] = it }
    }

    private fun computeReplacements(wanted: Char) = DoubleArray(typed.length) { index -> computeReplace(index, wanted) }

    private fun computeReplace(index: Int, wanted: Char): Double {
        val typedChar = typed[index]
        if (typedChar == wanted) return 0.0
        if (!proximity.isEnabled) return COST_NORMAL
        val base = proximity.replacementCost(typedChar, wanted).toDouble()
        val offset = offsets?.get(index) ?: return base
        return base + proximity.replacementLoss(typedChar, wanted, offset, rowHeight) / CandidateScore.COST
    }

    /**
     * Coût de lire la lettre tapée [index] comme une espace ratée, [base] pour un appui sans position : un appui vers le bas de sa
     * touche, côté barre d'espace, rend la coupure plus probable (jusqu'à moitié prix), un appui vers le haut moins (jusqu'à 1,5 fois).
     */
    fun spaceSlip(index: Int, base: Double): Double {
        val dy = offsets?.get(index)?.dy ?: return base
        return base * (1.0 - dy.toDouble().coerceIn(-HALF_KEY, HALF_KEY))
    }

    /** Le même modèle pour la partie [from] ..< [to] du mot tapé (un mot d'une coupure). */
    fun slice(from: Int, to: Int): TouchModel =
        TouchModel(proximity, typed.substring(from, to), offsets?.subList(from, to), rowHeight)

    companion object {
        /** Coût d'une erreur quelconque (sans géométrie du clavier). */
        const val COST_NORMAL = 4.0

        private const val HALF_KEY = 0.5
        private const val LATIN_LIMIT = 256
        private const val APOSTROPHE_EXTRA = 1.0
    }
}
