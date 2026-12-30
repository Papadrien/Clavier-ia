package fr.junade.taipo.dictionary.search

import fr.junade.taipo.KeyboardLanguage
import fr.junade.taipo.dictionary.KeyProximity

/**
 * Moteur qui cherche les candidats d'une correction (étape 2 du plan du 18/12/2026, docs/plan-autocorrection-frappe-en-marchant.md).
 *
 * - [LEGACY] : la recherche d'origine, qui passe en revue les mots proposables et calcule une distance d'édition bornée pour chacun,
 *   puis ajoute la position des appuis après coup.
 * - [TRIE] : parcours d'un arbre de lettres ([WordTrie]) avec un coût à chaque pas ([TrieSearch]), d'après la méthode du moteur
 *   d'AOSP (LatinIME), réécrite en Kotlin : accents et apostrophe gratuits en distance, plusieurs fautes tant que le coût total reste
 *   bas, coupure d'un mot en deux ou trois sur une espace ratée.
 *
 * Réglage interne, par langue ([SearchSettings.engine]) : [LEGACY] partout tant que le banc n'a pas montré que [TRIE] fait mieux
 * (étapes 3 et 4 du plan).
 */
enum class SearchEngine {
    LEGACY,
    TRIE,
}

/**
 * Ce qui change d'une langue à l'autre pour le moteur [SearchEngine.TRIE] (étape 2 du plan) : rien n'y est codé en dur pour le
 * français. Le coût d'un accent oublié vient de [fr.junade.taipo.dictionary.AccentPolicy.missingAccentCost] ; les lettres qui ont
 * leur propre touche (å, ä, ö, æ, ø, ñ) se lisent dans la géométrie du clavier.
 *
 * Coûts dans l'unité de [fr.junade.taipo.dictionary.KeyProximity.editCost] : 2 = faute probable (touche voisine, lettre oubliée),
 * 4 = faute quelconque.
 */
data class SearchSettings(
    val engine: SearchEngine = SearchEngine.LEGACY,
    /**
     * Élisions de la langue (partie avant l'apostrophe, minuscules) : « lecple » peut se lire « l' » + « école ». Le mot qui suit
     * doit commencer par une voyelle ou un h. Vide : la langue n'élide pas, rien n'est ajouté au parcours.
     */
    val elisions: Set<String> = emptySet(),
    /** Coût d'une apostrophe d'élision oubliée (0 faute : seulement de quoi départager). */
    val elisionCost: Double = ELISION_COST,
    /** Coût d'une lettre voisine de la barre d'espace tapée à la place de l'espace (« jesuisnla »), pour un appui sans position. */
    val spaceSlipCost: Double = SPACE_SLIP_COST,
    /** Coût d'une espace oubliée (« bonjourtoi »). */
    val forgottenSpaceCost: Double = FORGOTTEN_SPACE_COST,
    /**
     * Langue à mots composés écrits collés (allemand, néerlandais, langues nordiques, finnois, hongrois) : un composé inconnu formé de
     * deux mots connus est souvent juste. La coupure sans lettre retirée y coûte bien plus cher, et la coupure sur une lettre voisine de
     * l'espace un peu plus.
     */
    val compounds: Boolean = false,
    /** Nombre maximal de mots tirés d'un mot tapé (« jesuisnla » -> « je suis là » : 3). 1 : jamais de coupure. */
    val maxParts: Int = MAX_PARTS,
    /**
     * Lettres qui touchent la barre d'espace, si la géométrie du clavier ne contient pas la rangée du bas (banc) ; null : lues dans la
     * géométrie ([KeyProximity.isNextToSpace]), comme dans l'application.
     */
    val spaceNeighbors: Set<Char>? = null,
    /**
     * Étape 3 : une partie de coupure (deux lettres ou plus) doit valoir au moins la fréquence du mot le plus courant divisée par cette
     * part (« ai si » pour « ainsi » : des mots courants ; « arr rient » : non).
     */
    val splitPartMinShare: Long = SPLIT_PART_MIN_SHARE,
    /**
     * Étape 3 : quand le modèle de bigrammes connaît le mot de gauche, la suite « gauche droite » doit avoir au moins ce bonus
     * ([fr.junade.taipo.dictionary.NgramModel.bonus]) : « je suis » oui, « veiller ai » non. Null : pas d'exigence.
     */
    val splitMinBonus: Double? = SPLIT_MIN_BONUS,
    /**
     * Étape 3 : quand aucun mot seul n'est trouvé, une coupure de mots courants est permise même sans bigramme qui la soutienne
     * (« jesuisnla » sans mot proche) ; quand un mot seul existe, il garde l'avantage.
     */
    val unsupportedSplitsWhenAlone: Boolean = true,
    /**
     * Étape 3 : mot court à deux fautes ([fr.junade.taipo.dictionary.CorrectionConfidence.twoEditsMinLengthWithoutContext]) corrigé
     * sans contexte si le coût de frappe de la correction (unités de [KeyProximity.editCost]) ne dépasse pas cette valeur. Null : jamais.
     */
    val shortTwoEditsMaxCost: Int? = SHORT_TWO_EDITS_MAX_COST,
    /** Étape 3 : marge minimale sur le suivant ([fr.junade.taipo.dictionary.CandidateContest.margin]) pour [shortTwoEditsMaxCost]. */
    val shortTwoEditsMinMargin: Double = SHORT_TWO_EDITS_MIN_MARGIN,
    /**
     * Étape 3 : un accent ou une apostrophe tapés (appui long, choix voulu) mais absents du candidat coûtent une faute entière
     * (« moitié » ne devient pas « moitie »).
     */
    val removedAccentCost: Double = REMOVED_ACCENT_COST,
) {

    /** Vrai si [c] (forme nue, minuscule) touche la barre d'espace. */
    internal fun touchesSpace(c: Char, proximity: KeyProximity): Boolean =
        spaceNeighbors?.contains(c) ?: proximity.isNextToSpace(c)

    companion object {
        const val ELISION_COST = 0.5
        const val SPACE_SLIP_COST = 2.0
        const val FORGOTTEN_SPACE_COST = 3.0

        /** Langues à composés : la coupure sans lettre retirée n'est admise que si tout le reste la soutient fortement. */
        const val COMPOUND_FORGOTTEN_SPACE_COST = 8.0
        const val COMPOUND_SPACE_SLIP_COST = 3.0

        /**
         * Étape 3 : langue sans bigrammes livrés (espagnol ; l'allemand est déjà une langue à composés) : rien ne vérifie la suite des
         * mots d'une coupure, qui coûte donc plus (banc es : mots longs 85,3 -> 87,0 %, espace ratée 96 % gardée, oubliée 80 -> 70 %).
         */
        const val NO_BIGRAM_SPACE_SLIP_COST = 3.5
        const val NO_BIGRAM_FORGOTTEN_SPACE_COST = 4.5
        private val WITHOUT_BIGRAMS = setOf(KeyboardLanguage.ES)
        const val MAX_PARTS = 3
        const val SPLIT_PART_MIN_SHARE = 100_000L
        const val SPLIT_MIN_BONUS = 0.0
        const val REMOVED_ACCENT_COST = 4.0

        /** Étape 3 (banc fr/en : 3 sans effet, 5 trop de mauvaises corrections) : deux touches probables au plus. */
        const val SHORT_TWO_EDITS_MAX_COST = 4

        /** Étape 3 (banc fr/en : 0 / 2 / 4) : 4 garde les mauvaises corrections sous celles du moteur historique. */
        const val SHORT_TWO_EDITS_MIN_MARGIN = 4.0

        /** Comportement d'avant l'étape 2 : moteur d'origine. */
        val LEGACY = SearchSettings()

        /** Élisions françaises (plan : l', d', j', c', n', s', qu', m', t'). */
        private val FRENCH_ELISIONS = setOf("l", "d", "j", "c", "n", "s", "qu", "m", "t")

        /** Élisions italiennes (plan : l', un', dell', all', dall', nell', sull', c'è). */
        private val ITALIAN_ELISIONS = setOf("l", "un", "dell", "all", "dall", "nell", "sull", "c")

        private val COMPOUND_LANGUAGES = setOf(
            KeyboardLanguage.DE,
            KeyboardLanguage.NL,
            KeyboardLanguage.SV,
            KeyboardLanguage.DA,
            KeyboardLanguage.NB,
            KeyboardLanguage.FI,
            KeyboardLanguage.HU,
        )

        /** Réglages de [language] avec le moteur [engine]. */
        fun forLanguage(
            language: KeyboardLanguage,
            engine: SearchEngine = SearchEngine.LEGACY,
            spaceNeighbors: Set<Char>? = null,
        ): SearchSettings {
            val compounds = language in COMPOUND_LANGUAGES
            return SearchSettings(
                engine = engine,
                elisions = when (language) {
                    KeyboardLanguage.FR -> FRENCH_ELISIONS
                    KeyboardLanguage.IT -> ITALIAN_ELISIONS
                    else -> emptySet()
                },
                spaceSlipCost = when {
                    compounds -> COMPOUND_SPACE_SLIP_COST
                    language in WITHOUT_BIGRAMS -> NO_BIGRAM_SPACE_SLIP_COST
                    else -> SPACE_SLIP_COST
                },
                forgottenSpaceCost = when {
                    compounds -> COMPOUND_FORGOTTEN_SPACE_COST
                    language in WITHOUT_BIGRAMS -> NO_BIGRAM_FORGOTTEN_SPACE_COST
                    else -> FORGOTTEN_SPACE_COST
                },
                compounds = compounds,
                spaceNeighbors = spaceNeighbors,
            )
        }
    }
}
