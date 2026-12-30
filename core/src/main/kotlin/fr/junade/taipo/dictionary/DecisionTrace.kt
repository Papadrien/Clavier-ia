package fr.junade.taipo.dictionary

/**
 * Ce que [Dictionary.correctionFor] a décidé pour un mot (phase 6) : des types et des nombres, **jamais le texte**. C'est le
 * paramètre de sortie facultatif qui permet de compter, en debug, les décisions du moteur pour ajuster les seuils de
 * [CorrectionConfidence] à l'usage. Sans trace (null, le cas normal), le moteur ne fait rien de plus et rend le même résultat.
 *
 * Une trace sert à un seul mot : un nouvel objet à chaque appel. Logique pure, testée en JVM.
 */
class DecisionTrace {

    /** Par où la décision est passée. */
    enum class Path {
        /** Aucune correction n'a été examinée : mot valide, trop court, acronyme, mot personnel, aucun candidat. */
        NONE,

        /** Une règle directe (accent, apostrophe, ligature, élision, nom propre) : pas de concours de candidats. */
        DIRECT,

        /** La recherche par distance d'édition a trouvé un meilleur candidat, soumis au seuil de marge. */
        SEARCH,
    }

    var path: Path = Path.NONE
        internal set

    /** Type de faute du meilleur candidat (seulement pour [Path.SEARCH]). */
    var kind: FaultKind? = null
        internal set

    /** Marge du meilleur candidat sur le suivant, en unités de ln(fréquence) ; l'infini s'il n'a pas de rival. */
    var margin: Double = 0.0
        internal set

    /** Le meilleur candidat a atteint le seuil de son type de faute (seulement pour [Path.SEARCH]). */
    var accepted: Boolean = false
        internal set

    /** La recherche à trois erreurs d'édition (mots longs) a été tentée : c'est le chemin le plus coûteux. */
    var threeEditsSearched: Boolean = false
        internal set

    /** Une correction trouvée a été écartée parce que l'utilisateur l'a annulée deux fois. */
    var refusedByHabits: Boolean = false
        internal set

    /**
     * Journal de frappe (debug, 21/12/2026) : la règle qui a décidé, correction ou non. Une règle directe ([Path.DIRECT]) corrige
     * sans concours ; les autres disent pourquoi le mot reste tel quel ou comment la recherche a tranché.
     */
    enum class Rule {
        /** Pas encore de décision (ou mot non examiné). */
        NONE,

        /** Mot trop court pour être corrigé. */
        TOO_SHORT,

        /** Mot avec un chiffre : seul un chiffre tapé à la place d'une lettre voisine est corrigé. */
        DIGITS,

        /** Mot tout en capitales (sigle). */
        ACRONYM,

        /** Mot du dictionnaire personnel (corrigé seulement pour sa forme enregistrée : majuscule). */
        PERSONAL_WORD,

        /** Mot inconnu que l'utilisateur a déjà gardé deux fois : plus corrigé. */
        LEARNED_WORD,

        /** Mot des listes : juste, sauf forme fautive dominée (« ca » -> « ça », ligature, contraction). */
        KNOWN_WORD,

        /** Espace tapée à la place d'une lettre : le mot précédent et ce mot recollés (« la gues » -> « langues »). */
        JOINED_WORDS,

        /** Mot anglais courant tapé dans une autre langue : gardé, sauf faute d'une lettre sur un mot bien plus fréquent. */
        FOREIGN_WORD,

        /** Contraction sans apostrophe (« cest » -> « c'est », « thats » -> « that's »). */
        CONTRACTION,

        /** Pluriel, féminin ou conjugaison régulière d'un mot connu : juste. */
        INFLECTED_FORM,

        /** Mot composé de parties connues (allemand) : juste. */
        COMPOUND,

        /** Mot avec apostrophe : seule la partie après l'apostrophe est examinée. */
        APOSTROPHE,

        /** Accent oublié sur un mot personnel. */
        PERSONAL_ACCENT,

        /** Accent oublié sur un mot courant. */
        ACCENT,

        /** Apostrophe d'élision oubliée (« tinquiete » -> « t'inquiète »). */
        ELISION,

        /** Accent oublié sur un mot rare, faute de mot courant proche. */
        RARE_ACCENT,

        /** La recherche n'a trouvé aucun candidat. */
        NO_CANDIDATE,

        /** Mot court à deux fautes, sans contexte qui soutienne la correction : proposé dans la bande seulement. */
        SHORT_TWO_EDITS,

        /** Marge trop faible sur le second candidat : proposé dans la bande seulement. */
        LOW_MARGIN,

        /** La recherche a corrigé. */
        SEARCH,
    }

    /** Nature du meilleur candidat de la recherche. */
    enum class Winner { WORD, PERSONAL, NAME, SEVERAL_WORDS }

    var rule: Rule = Rule.NONE
        internal set

    /** Nombre de fautes du meilleur candidat de la recherche (0 sans recherche). */
    var edits: Int = 0
        internal set

    /** Nature du meilleur candidat de la recherche (null sans recherche). */
    var winner: Winner? = null
        internal set

    /** Le résultat a pris la forme d'un nom propre connu (« adrien » -> « Adrien »). */
    var nameForm: Boolean = false
        internal set

    /** Correction écartée : mot inconnu à majuscule en milieu de phrase, sans doute un nom propre. */
    var capitalProtected: Boolean = false
        internal set

    // Étapes d'[Autocorrection.correctedText] après le dictionnaire.

    /** Le dictionnaire a changé le mot. */
    var dictionaryFixed: Boolean = false
        internal set

    /** Une correction de contexte a changé le texte (« a » -> « à », accords). */
    var contextApplied: Boolean = false
        internal set

    /** Une tournure habituelle a remplacé le mot. */
    var phraseApplied: Boolean = false
        internal set

    /** La correction finale a été écartée : l'utilisateur l'a annulée deux fois. */
    var refusedAtEnd: Boolean = false
        internal set

    internal fun recordWinner(edits: Int, winner: Winner) {
        this.edits = edits
        this.winner = winner
    }
}

/** Note [rule] dans la trace (si elle existe) et rend [result] : une sortie de la décision en une ligne. */
internal fun DecisionTrace?.decided(rule: DecisionTrace.Rule, result: String?): String? {
    if (this != null) this.rule = rule
    return result
}
