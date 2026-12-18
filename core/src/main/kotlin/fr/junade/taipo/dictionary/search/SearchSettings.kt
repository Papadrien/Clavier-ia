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
class SearchSettings(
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
        const val MAX_PARTS = 3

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
                spaceSlipCost = if (compounds) COMPOUND_SPACE_SLIP_COST else SPACE_SLIP_COST,
                forgottenSpaceCost = if (compounds) COMPOUND_FORGOTTEN_SPACE_COST else FORGOTTEN_SPACE_COST,
                compounds = compounds,
                spaceNeighbors = spaceNeighbors,
            )
        }
    }
}
