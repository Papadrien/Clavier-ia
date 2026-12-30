package fr.junade.taipo.dictionary

import fr.junade.taipo.dictionary.search.SearchEngine
import fr.junade.taipo.dictionary.search.SearchSettings
import fr.junade.taipo.dictionary.search.TouchModel
import fr.junade.taipo.dictionary.search.TrieSearch
import fr.junade.taipo.dictionary.search.WordTrie
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Dictionnaire local pour l'autocorrection/les suggestions (story 1.3).
 *
 * Décision produit : pas d'IA pour cette fonction (jugée plus rapide et plus
 * fiable qu'une correction IA pour cet usage), et pas d'apprentissage
 * automatique — l'ensemble de mots est fixe une fois chargé. Le dictionnaire
 * personnel (ajout manuel par l'utilisateur, story 1.4) est une
 * responsabilité séparée (voir [PersonalDictionary]) : ses mots sont
 * simplement transmis à [correctionFor] à chaque appel, sans jamais être
 * mélangés à l'ensemble fixe chargé ici.
 *
 * Classe pure (aucune dépendance Android) : le chargement depuis les assets
 * de l'app se fait ailleurs (voir DictionaryLoader), pour rester testable en
 * JVM simple.
 */
@Suppress("LongParameterList")
class Dictionary private constructor(
    /**
     * Liste lue (mot en minuscules -> fréquence). Seuls [candidateWords] et [candidateFrequencies] la lisent : tout le reste passe
     * par [frequencies], sa copie compacte. Aucune référence n'y est gardée, pour qu'elle soit libérée après la construction.
     */
    source: Map<String, Long>,
    private val inflections: InflectionRules,
    candidateMinFrequency: Long,
    internal val proximity: KeyProximity = KeyProximity.NONE,
    private val letterPrefilter: Boolean = true,
    properNames: Collection<String> = emptyList(),
    internal val confidence: CorrectionConfidence = CorrectionConfidence.NONE,
    private val accentPolicy: AccentPolicy = AccentPolicy.FRENCH,
    /** Bigrammes livrés (point 1 de docs/autocorrection-roadmap.md) ; leur poids est [CorrectionConfidence.contextWeight]. */
    internal val ngrams: NgramModel = NgramModel.EMPTY,
    /** Moteur de recherche des candidats et ses réglages (étape 2 du plan du 18/12/2026) ; par défaut, le moteur d'origine. */
    internal val search: SearchSettings = SearchSettings.LEGACY,
    /** Mots anglais courants (mot -> fréquence) gardés tels quels dans une autre langue (voir [foreignWordCorrection]). */
    foreignWords: Map<String, Long> = emptyMap(),
) {

    // minuscule -> fréquence (nombre d'occurrences dans le corpus source), en table compacte ([CompactWordTable]) : environ
    // 40 % de la mémoire d'une HashMap pour une liste complète. Déclarée en premier : les index ci-dessous la lisent.
    private val table: CompactWordTable = CompactWordTable.from(source)
    internal val frequencies: Map<String, Long> = table

    private val foldsAccentsInSearch: Boolean = accentPolicy.foldsAccentsInSearch

    // Journal de frappe (23/12/2026) : mots anglais courants absents de la liste de la langue (« release », « born », « decode »).
    private val foreignWords: Map<String, Long> = foreignWords.filterKeys { it !in frequencies }

    // Mots anglais courants qui figurent aussi dans la liste (« less », « faith ») : jamais pris pour du bruit ([dominatingNeighbour]).
    private val listedForeignWords: Set<String> = foreignWords.keys.filterTo(HashSet()) { it in frequencies }

    // Prénoms et noms propres courants (forme avec majuscule, « Adrien », « Éric ») : les listes de fréquence sont
    // toutes en minuscules, elles ne savent donc pas qu'un mot prend une majuscule. Clé = minuscules.
    private val exactNames: Map<String, String> = properNames.associateBy { it.lowercase() }

    // Clé sans accent -> forme accentuée (« eric » -> « Éric »), pour un mot tapé en minuscules sans ses accents.
    private val foldedNames: Map<String, String> = HashMap<String, String>().apply {
        for ((key, display) in exactNames) {
            val folded = WordForms.foldAccents(key)
            if (folded != key && folded !in exactNames) putIfAbsent(folded, display)
            // Allemand : « juergen » -> « Jürgen », « uebung » -> « Übung » (transcription ae, oe, ue, ss).
            if (accentPolicy.transliteration) {
                val transliterated = WordForms.transliterateGerman(key)
                if (transliterated != key && transliterated !in exactNames) putIfAbsent(transliterated, display)
            }
        }
    }

    // Fréquence donnée aux prénoms quand ils sont proposés en correction (celle du seuil : jamais devant un vrai mot).
    private val nameFrequency: Long = maxOf(1L, candidateMinFrequency)

    // Journal de frappe (23/12/2026) : un accent choisi par le mot précédent ([contextAccentForm]) ne mène qu'à un mot assez courant. Pas
    // pour l'accent rétabli sur un mot inconnu (« todo » -> « tôdô », 104) : le banc y perdait 4 points de fautes d'accent.
    private val accentTargetMinFrequency: Long = candidateMinFrequency * ACCENT_TARGET_MIN_SHARE

    // Noms à proposer en correction faute d'être assez fréquents dans les listes, rangés par longueur (comme les candidats des listes) :
    // avec une liste de noms allemande de plusieurs dizaines de milliers de mots, parcourir tous les noms à chaque correction coûterait trop cher.
    private val rareNamesByLength: Array<List<String>> by lazy(LazyThreadSafetyMode.NONE) {
        val rare = exactNames.keys.filter { (frequencies[it] ?: 0L) < nameFrequency }
        val maxLength = rare.maxOfOrNull { it.length } ?: 0
        Array(maxLength + 1) { length -> rare.filter { it.length == length } }
    }

    // Moteur TRIE (étape 2 du plan du 18/12/2026) : arbre des mots proposables et des prénoms rares, construit au chargement
    // ([warmSearchIndex]) ou, à défaut, au premier besoin (jamais avec le moteur d'origine). Les lettres qui ont leur propre touche
    // (å, ö, ñ) restent dans les chemins de l'arbre.
    private val keepsLetter: (Char) -> Boolean = { proximity.hasOwnKey(it) }

    private val trieSearch: TrieSearch by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val names = rareNamesByLength.flatMap { it }.filter { it !in frequencies }
        val words = ArrayList<String>(candidateWords.size + names.size)
        words.addAll(candidateWords)
        words.addAll(names)
        val counts = LongArray(words.size) { if (it < candidateWords.size) candidateFrequencies[it] else nameFrequency }
        TrieSearch(WordTrie.build(words, counts, keepsLetter), keepsLetter, accentPolicy.missingAccentCost, search.removedAccentCost)
    }

    // Somme des fréquences des mots proposables : une suite de mots se compare à un mot seul en probabilités (voir [trieCandidates]).
    private val totalFrequency: Long by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { candidateFrequencies.sum() }

    /**
     * Étape 6 du plan du 18/12/2026 : construit l'arbre du moteur TRIE (sans effet avec le moteur d'origine). À appeler pendant le
     * chargement, hors du thread principal : sinon la première correction à l'espace, sur le thread principal, le construirait.
     */
    fun warmSearchIndex() {
        if (search.engine != SearchEngine.TRIE) return
        trieSearch
        totalFrequency
    }

    /**
     * Préchauffage, après [warmSearchIndex] et hors du thread principal : une correction et une bande sur des mots faits d'un mot
     * courant de la liste (faute, mots collés, début de mot). Le premier appel payait seul les index paresseux et la compilation du
     * code (79 ms sur Pixel 9, étape 6) ; c'est fait ici, au chargement. Sans effet sur l'état du dictionnaire.
     */
    fun warmUp() {
        val best = candidateWords.indices
            .filter { candidateWords[it].length in WARM_UP_LENGTHS && candidateWords[it].all { c -> c in 'a'..'z' } }
            .maxByOrNull { candidateFrequencies[it] } ?: return
        val word = candidateWords[best]
        val middle = word.length / 2
        val typo = word.substring(0, middle - 1) + word[middle] + word[middle - 1] + word.substring(middle + 1)
        for (text in listOf(typo, typo.dropLast(1), word + word, word + "n" + word)) {
            correctionFor(text)
            suggestionSlotsFor(text)
        }
        suggestionSlotsFor(word.take(WARM_UP_PREFIX))
    }

    /** Moteur de recherche des corrections ([SearchSettings.engine]), pour l'écran de diagnostic. */
    val searchEngine: SearchEngine get() = search.engine

    /** Mémoire approchée de l'arbre du moteur TRIE, en octets ; 0 avec le moteur d'origine (voir [WordTrie.approximateBytes]). */
    val searchIndexBytes: Long
        get() = if (search.engine == SearchEngine.TRIE) trieSearch.approximateBytes else 0L

    /**
     * Mots seuls (sans fréquence connue) : tous ont la même fréquence, donc aucun n'est
     * préféré à un autre — comportement historique (égalité = ambiguïté).
     */
    constructor(
        words: Collection<String>,
        extraWords: Collection<String> = emptySet(),
        inflections: InflectionRules = InflectionRules.NONE,
    ) : this(
        HashMap<String, Long>(words.size + extraWords.size).apply {
            words.forEach { put(it.lowercase(), 1L) }
            extraWords.forEach { put(it.lowercase(), 1L) }
        },
        inflections,
        0L,
    )

    // Candidats de correction et de complétion : les mots de fréquence >= candidateMinFrequency. Avec une liste
    // complète (~250 000 mots et plus), les mots rares valident un mot tapé (ils ne sont pas « corrigés ») mais ne
    // sont jamais proposés : la recherche par distance d'édition reste aussi rapide qu'avec 50 000 mots, et les
    // suggestions ne se remplissent pas de fautes du corpus. 0 = tous les mots sont candidats.
    // Copies en tableaux parallèles : parcours des candidats plus rapide que sur la Map.
    // Lues dans [source] (et non dans la table compacte) : mêmes chaînes, même ordre qu'avant, sans en recréer.
    internal val candidateWords: Array<String> = if (candidateMinFrequency <= 0L) {
        source.keys.toTypedArray()
    } else {
        source.entries.asSequence().filter { it.value >= candidateMinFrequency }.map { it.key }.toList().toTypedArray()
    }
    internal val candidateFrequencies: LongArray = LongArray(candidateWords.size) { source.getValue(candidateWords[it]) }

    // Mots valides mais trop rares pour être candidats (« sédentaire ») : retrouvés seulement par leurs accents (voir
    // [RareWords]). Null quand tous les mots sont candidats.
    private val rareWords: RareWords? = RareWords.forCandidates(table, candidateMinFrequency, candidateWords)

    // Masque des lettres de chaque candidat (voir [letterMask]) : pré-filtre bon marché de la recherche par distance
    // d'édition. 8 octets par candidat (~400 Ko pour 50 000 mots).
    internal val candidateMasks: LongArray = LongArray(candidateWords.size) { letterMask(candidateWords[it]) }

    // Deux premières lettres de chaque candidat (première << 16 | deuxième ; 0 pour une lettre absente), pour [fuzzyCompletions].
    private val candidateHeads: IntArray by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        IntArray(candidateWords.size) { i ->
            val word = candidateWords[i]
            val first = word.getOrNull(0)?.code ?: 0
            val second = word.getOrNull(1)?.code ?: 0
            (first shl Char.SIZE_BITS) or second
        }
    }

    // Recherche sans accents ([AccentPolicy.foldsAccentsInSearch]) : forme sans accents de chaque candidat accentué (null s'il n'en a
    // pas), pour qu'un mot tapé sans signes diacritiques ne paie pas chaque accent comme une faute (« delws » -> « děláš » : une
    // seule faute de frappe, pas trois erreurs). Vide si la langue ne s'en sert pas.
    private val candidateFolded: Array<String?> = if (!foldsAccentsInSearch) {
        emptyArray()
    } else {
        Array(candidateWords.size) { i -> WordForms.foldAccents(candidateWords[i]).takeIf { it != candidateWords[i] } }
    }

    // Masques des lettres des formes sans accents (pré-filtre de la recherche sans accents, aussi exact que [candidateMasks]) ; vide
    // si la langue ne s'en sert pas.
    private val candidateFoldedMasks: LongArray = if (!foldsAccentsInSearch) {
        LongArray(0)
    } else {
        LongArray(candidateWords.size) { i -> candidateFolded[i]?.let(::letterMask) ?: candidateMasks[i] }
    }

    // Indices des candidats regroupés par longueur (ordre d'origine conservé dans chaque groupe) : la
    // recherche par distance d'édition ne parcourt que les longueurs à ±distance du mot tapé, au lieu
    // des ~50 000 mots (lot 1.4 de la revue de code). Le résultat est inchangé : un candidat dont la
    // longueur s'écarte de plus que la distance autorisée était déjà écarté.
    internal val indicesByLength: Array<IntArray> = run {
        val maxLength = candidateWords.maxOfOrNull { it.length } ?: 0
        val counts = IntArray(maxLength + 1)
        for (word in candidateWords) counts[word.length]++
        val groups = Array(maxLength + 1) { IntArray(counts[it]) }
        val filled = IntArray(maxLength + 1)
        for (i in candidateWords.indices) {
            val length = candidateWords[i].length
            groups[length][filled[length]++] = i
        }
        groups
    }

    // Contractions indexées sans leur apostrophe ("jai" -> "j'ai", "dont" -> "don't") : oublier
    // l'apostrophe est l'erreur la plus courante au clavier ; en cas de collision, la plus fréquente gagne.
    private val contractionsWithoutApostrophe: Map<String, String> = HashMap<String, String>().apply {
        for (i in candidateWords.indices) {
            val word = candidateWords[i]
            if ('\'' !in word) continue
            val key = word.replace("'", "")
            val existing = get(key)
            if (existing == null || candidateFrequencies[i] > frequencies.getValue(existing)) put(key, word)
        }
    }

    // Contractions dont l'écriture sans apostrophe et sans accent diffère de leur forme sans apostrophe seule
    // (« jetais » -> « j'étais »). Même règle de collision : la plus fréquente gagne.
    private val contractionsFolded: Map<String, String> = HashMap<String, String>().apply {
        for (i in candidateWords.indices) {
            val word = candidateWords[i]
            if ('\'' !in word) continue
            val key = foldAccents(word.replace("'", ""))
            if (key == word.replace("'", "")) continue // déjà couvert par contractionsWithoutApostrophe
            val existing = get(key)
            if (existing == null || candidateFrequencies[i] > frequencies.getValue(existing)) put(key, word)
        }
    }

    // Écriture sans ligature -> écriture avec ligature (« coeur » -> « cœur », « oeuvre » -> « œuvre ») : voir
    // [FrenchCanonicalizer.ligatureRestorations]. Vide pour les langues sans « œ » dans leur liste.
    private val ligatureForms: Map<String, String> =
        FrenchCanonicalizer.ligatureRestorations(candidateWords, candidateFrequencies) { frequencies[it] ?: 0L }

    // Fréquence attribuée aux mots personnels : strictement supérieure à toutes celles du dictionnaire
    // (l'utilisateur les a ajoutés volontairement, ils priment sur un mot du dictionnaire à distance égale).
    internal val personalFrequency: Long = (candidateFrequencies.maxOrNull() ?: 0L) + 1L

    // Fréquence au-delà de laquelle un mot de la liste est courant : un mot personnel qui n'en diffère que par ses accents ne le
    // remplace pas (« Côme » ne remplace pas l'anglais « come »). En dessous, la forme sans accent est un mot rare ou un nom écrit
    // sans ses accents (« nae », « chloe ») : le mot personnel s'applique (voir [correctionWithoutNames]).
    private val commonWordFrequency: Long = (personalFrequency - 1L) / PERSONAL_ACCENT_COMMON_SHARE

    // Mots accentués indexés par leur forme sans accent (« annee » -> [« année »]) : oublier un
    // accent est la faute la plus courante en français. Seuls les mots qui contiennent un accent
    // sont indexés (~12 000 sur 50 000).
    private val accentedByFolded: Map<String, List<String>> = HashMap<String, MutableList<String>>().apply {
        for (word in candidateWords) {
            val folded = foldAccents(word)
            if (folded != word) getOrPut(folded) { ArrayList(2) }.add(word)
        }
    }

    // Allemand : mots à umlaut ou ß indexés par leur transcription (« für » -> « fuer », « straße » -> « strasse »), pour un mot tapé
    // avec « ae / oe / ue » au lieu de l'umlaut. Vide pour les autres langues ([AccentPolicy.transliteration]).
    private val accentedByTranslit: Map<String, List<String>> = HashMap<String, MutableList<String>>().apply {
        if (!accentPolicy.transliteration) return@apply
        for (word in candidateWords) {
            val transliterated = WordForms.transliterateGerman(word)
            if (transliterated != word) getOrPut(transliterated) { ArrayList(2) }.add(word)
        }
    }

    // Formes sans accent présentes dans les listes mais nettement moins fréquentes que leur forme
    // accentuée : ce sont des fautes du corpus (« ca », « etait », « tres », « duree »), pas des mots.
    // Valeur = forme accentuée à proposer. Assez strict pour laisser « a »/« à », « ou »/« où »,
    // « la »/« là » intacts (les deux formes existent et sont fréquentes).
    //
    // Deux seuils : une paire « e / é » finale (« tue / tué », « essaye / essayé », « rencontres / rencontrés ») garde
    // le seuil strict, car la forme sans accent est un vrai mot (verbe conjugué, pluriel) ; toute autre paire
    // (« ecoute / écoute », « grace / grâce », « eglise / église ») passe au seuil souple : la forme sans accent n'est
    // alors presque toujours une faute (sauf quelques exceptions, voir [AccentPolicy.keptPlain]).
    internal val dominatedByAccented: Map<String, String> = HashMap<String, String>().apply {
        for ((folded, accented) in accentedByFolded) {
            val plainFrequency = frequencies[folded] ?: continue
            if (folded in accentPolicy.keptPlain) continue
            val top = accented.maxOf { frequencies.getValue(it) }
            val leaders = accented.filter { frequencies.getValue(it) == top }
            if (leaders.size != 1) continue
            val dominance = accentPolicy.dominanceFor(folded, leaders[0])
            if (top >= plainFrequency * dominance) put(folded, leaders[0])
        }
        // Allemand : une transcription présente dans les listes (« ueber », « buero ») mais très rare face au mot à umlaut.
        for ((transliterated, accented) in accentedByTranslit) {
            val plainFrequency = frequencies[transliterated] ?: continue
            if (transliterated in accentPolicy.keptPlain || containsKey(transliterated)) continue
            val top = accented.maxOf { frequencies.getValue(it) }
            val leaders = accented.filter { frequencies.getValue(it) == top }
            if (leaders.size != 1) continue
            if (top >= plainFrequency * accentPolicy.dominanceFor(transliterated, leaders[0])) put(transliterated, leaders[0])
        }
    }

    /** Vrai si [word] figure dans le dictionnaire (comparaison insensible à la casse). */
    fun contains(word: String): Boolean = word.lowercase() in frequencies

    /** Fréquence de [word] dans les listes (insensible à la casse), 0 s'il n'y figure pas. */
    fun frequencyOf(word: String): Long = frequencies[word.lowercase()] ?: 0L

    /**
     * Espace tapée à la place d'une lettre voisine de la barre d'espace (journal de frappe du 23/12/2026 : « la gues » pour « langues »,
     * « dern iere » pour « dernière ») : le mot à mettre à la place de « [previous] [word] », ou null. Seulement si [word] n'est ni un
     * mot proposable ni un mot personnel, et si le mot recollé (accents rétablis au besoin) est courant ([JOINED_MIN_SHARE] fois le seuil des
     * candidats). La casse de [previous] est reprise.
     */
    fun spaceSlipJoin(previous: String, word: String, personalWords: Collection<String> = emptyList()): String? {
        if (!canJoin(previous, word, personalWords)) return null
        val head = previous.lowercase()
        val lower = word.lowercase()
        var best: String? = null
        var bestFrequency = maxOf(1L, nameFrequency) * JOINED_MIN_SHARE - 1L
        for (c in 'a'..'z') {
            if (!isNextToSpace(c)) continue
            val joined = head + c + lower
            val form = if (joined in frequencies) joined else accentRestoration(joined)?.word ?: continue
            val frequency = frequencies[form] ?: continue
            if (frequency > bestFrequency && form !in dominatedByAccented) {
                best = form
                bestFrequency = frequency
            }
        }
        return best?.let { applyOriginalCasing(previous, it) }
    }

    /**
     * [spaceSlipJoin] peut-il recoller [previous] et [word] ? Deux morceaux de lettres, et [word] n'est pas un mot proposable : un mot
     * rare ou une forme fléchie supposée (« gues », pluriel de « gue ») peut être la fin d'un mot coupé ; ni l'un ni l'autre n'est un mot
     * personnel.
     */
    private fun canJoin(previous: String, word: String, personalWords: Collection<String>): Boolean {
        if (!proximity.hasGeometry || word.length < MIN_JOINED_PART) return false
        if (previous.isEmpty() || !previous.all { it.isLetter() } || !word.all { it.isLetter() }) return false
        if ((frequencies[word.lowercase()] ?: 0L) >= nameFrequency) return false
        return personalWords.none { it.equals(word, ignoreCase = true) || it.equals(previous, ignoreCase = true) }
    }

    /** La touche de [c] touche la barre d'espace (lettres données par [SearchSettings.spaceNeighbors] au banc, sinon la géométrie). */
    private fun isNextToSpace(c: Char): Boolean = search.spaceNeighbors?.contains(c) ?: proximity.isNextToSpace(c)

    /**
     * Correction suggérée pour [word] si celui-ci ne figure pas dans le
     * dictionnaire, en cherchant le mot le plus proche à une distance
     * d'édition (Damerau-Levenshtein : une inversion de deux lettres voisines compte
     * pour 1, pas pour 2) d'au plus [maxDistance]. La casse de la
     * première lettre du mot d'origine est réappliquée à la correction.
     *
     * [personalWords] (story 1.4) : mots ajoutés par l'utilisateur. Ils sont
     * considérés comme corrects (jamais corrigés) et servent aussi de
     * candidats de correction ; un mot personnel garde la casse enregistrée
     * par l'utilisateur (ex. "iPhone"), sauf s'il a été saisi en minuscules.
     *
     * Choix du candidat (story 1.14 — fréquences) : le plus proche d'abord (distance d'édition
     * minimale) ; à distance égale, le mot le plus fréquent dans le corpus l'emporte
     * (ex. "dont" -> "done" plutôt qu'un mot rare). Les mots personnels priment sur ceux du
     * dictionnaire à distance égale. Un dictionnaire sans fréquences (constructeur [Collection]) donne la même
     * fréquence à tous les mots : l'égalité reste alors ambiguë.
     *
     * Accents (story 1.14 bis) : un mot dont la seule différence avec un mot connu est l'absence
     * d'accent est d'abord rétabli (« durees » -> « durées », « etre » -> « être », « ca » -> « ça »)
     * avant toute recherche par distance d'édition. Une forme sans accent présente dans les listes
     * (faute fréquente du corpus : « ca », « etait », « tres ») est aussi corrigée quand la forme
     * accentuée est au moins 10 fois plus fréquente.
     *
     * Formes régulières : un pluriel/féminin/conjugaison régulier d'un mot connu (voir
     * [InflectionRules]) est considéré comme correct et n'est pas modifié (« durées »).
     *
     * Habitudes ([habits], phase 4) : à distance d'édition égale, et après le mot personnel, le candidat que
     * l'utilisateur a déjà laissé en place (paire « tapé -> candidat » acceptée au moins
     * [CorrectionHabits.ACCEPTANCE_THRESHOLD] fois) l'emporte, puis celui qui suit habituellement le mot précédent
     * (bigrammes), puis celui qu'il tape le plus (voir [HabitScore]), avant la proximité des touches. Elles ne
     * réordonnent que des candidats à distance égale, et peuvent lever une égalité qui laissait le mot sans
     * correction. Sans habitudes (null, ou rien d'appris), le résultat est identique. Le mot collé à une élision
     * (« t'inscrir ») est examiné sans elles : seul le reste du mot est cherché.
     *
     * Proximité des touches ([KeyProximity]) : à distance d'édition égale, le candidat dont la différence est la
     * plus plausible au clavier (touche voisine, lettre effleurée en trop) l'emporte, avant l'inversion de lettres
     * et la fréquence (« cgat » -> « chat », g et h étant voisines). Sans proximité, comportement inchangé.
     *
     * Longueur : les mots de 4 lettres ou moins ne sont corrigés qu'à distance 1 (à distance 2, la
     * moitié du mot serait changée, ex. « teh » -> « t'en »). À distance égale, une inversion de
     * deux lettres voisines (« teh » -> « the ») l'emporte sur les autres candidats.
     *
     * Cas particulier : un mot qui n'est qu'une contraction du dictionnaire sans son apostrophe
     * ("jai", "cest", "dont" en anglais) est corrigé directement en "j'ai", "c'est", "don't".
     *
     * Retourne null si :
     * - le mot est déjà dans le dictionnaire, ou dans [personalWords] (rien à corriger) ;
     * - le mot est trop court pour qu'une correction soit fiable ;
     * - le mot contient un chiffre (probablement pas un mot du langage courant : numéro, code...), sauf un
     *   chiffre unique tapé à la place d'une lettre voisine (voir [digitSlipCorrection]) ;
     * - le mot est entièrement en majuscules (probablement un acronyme) ;
     * - aucun candidat n'est assez proche, ou plusieurs candidats sont à égalité de
     *   distance ET de fréquence (ambiguïté : mieux vaut ne rien changer qu'un mauvais choix).
     *
     * [trace] (phase 6) : si fourni, reçoit le chemin pris et la marge de la décision (voir [DecisionTrace]). Il ne change
     * jamais le résultat.
     *
     * [touches] (04/12/2026) : position des appuis de [word] dans leurs touches, s'ils sont connus ; départage les candidats
     * d'après l'endroit où le doigt est tombé (voir [TypedTouches] et [KeyProximity.touchPenalty]). Ignoré pour un autre mot.
     */
    @Suppress("LongParameterList")
    fun correctionFor(
        word: String,
        maxDistance: Int = 2,
        personalWords: Collection<String> = emptyList(),
        habits: HabitContext? = null,
        trace: DecisionTrace? = null,
        previousWord: String? = null,
        touches: TypedTouches? = null,
    ): String? = decide(word, maxDistance, personalWords, habits, trace, previousWord, proposal = null, touches)

    /**
     * Correction de [word] (voir [correctionFor]) et, à défaut, correction à seulement **proposer** dans la bande (rapport Taipo / Gboard
     * du 03/12/2026) : le meilleur candidat de la recherche quand la décision de déclenchement ne l'applique pas (marge trop faible sur le
     * suivant, mot court à deux erreurs sans contexte, nom propre probable en milieu de phrase). Gboard montre ainsi le bon mot au centre
     * de sa bande dans 8 cas sur 10 où il ne corrige pas ; Taipo ne montrait que des complétions du début tapé (« nouss » -> « pousse »).
     * Une correction refusée deux fois (voir [HabitContext.isRefused]) n'est pas proposée non plus. Une seule recherche pour les deux.
     */
    internal fun correctionOrProposalFor(
        word: String,
        personalWords: Collection<String> = emptyList(),
        habits: HabitContext? = null,
        previousWord: String? = null,
        touches: TypedTouches? = null,
    ): StripCorrection {
        val proposal = Proposal()
        val correction = decide(word, 2, personalWords, habits, null, previousWord, proposal, touches)
        fun usable(candidate: String?) = candidate?.takeUnless { it.equals(word, ignoreCase = true) || habits?.isRefused(word, it) == true }
        if (correction != null) return StripCorrection(correction, null, usable(proposal.runnerUp)?.takeUnless { it.equals(correction, ignoreCase = true) })
        return StripCorrection(null, usable(proposal.word), null)
    }

    /**
     * Ce que la bande montre d'une faute (voir [correctionOrProposalFor]) : [correction] appliquée à l'espace (en gras), ou à défaut
     * [proposal], seulement proposée ; [runnerUp] : le candidat suivant de la correction (« soint » -> « sont », puis « soient »), à
     * montrer à côté quand le mot tapé ne commence aucun mot connu.
     */
    internal class StripCorrection(val correction: String?, val proposal: String?, val runnerUp: String?)

    /** Candidats écartés ou suivants, retenus pour la bande (voir [correctionOrProposalFor]). */
    private class Proposal {
        var word: String? = null
        var runnerUp: String? = null
    }

    @Suppress("LongParameterList")
    private fun decide(
        word: String,
        maxDistance: Int,
        personalWords: Collection<String>,
        habits: HabitContext?,
        trace: DecisionTrace?,
        previousWord: String?,
        proposal: Proposal?,
        touches: TypedTouches?,
    ): String? {
        val correction = correctionWithoutNames(word, maxDistance, personalWords, habits, trace, previousWord, proposal, touches)
        val named = properNameForm(word, correction, personalWords)
        if (named != null) trace?.nameForm = true
        var result = named ?: correction
        // Point 4 : « … avec Kubernets » : un mot inconnu à majuscule juste après un autre mot est sans doute un nom propre ; il n'est
        // remplacé que par un nom connu (« Adrein » -> « Adrien »), jamais par un mot courant.
        if (result != null &&
            confidence.protectsMidSentenceCapitals &&
            previousWord != null &&
            isCapitalized(word) &&
            word.lowercase() !in frequencies &&
            result.lowercase() !in exactNames
        ) {
            proposal?.word = result
            result = null
            trace?.capitalProtected = true
        }
        // Phase 5 : une correction annulée deux fois (voir [HabitContext.isRefused]) n'est plus proposée nulle part, ni à
        // l'espace ni dans la bande : celle-ci montre toujours ce que l'autocorrection applique.
        val refused = result != null && habits != null && habits.isRefused(word, result)
        // Phase 6 : [trace] (null hors debug) retient seulement le chemin pris et le refus, jamais le texte.
        if (trace != null) {
            if (refused) trace.refusedByHabits = true
            if (result != null && trace.path == DecisionTrace.Path.NONE) trace.path = DecisionTrace.Path.DIRECT
        }
        return if (refused) null else result
    }

    /**
     * Tournure habituelle à mettre à la place de [word], même s'il est valide (voir [PhraseHabits]) : à appeler quand
     * [correctionFor] n'a rien changé. Null sans habitudes, si [word] est un mot personnel (choix volontaire) ou si les
     * habitudes ne disent pas clairement autre chose. Le mot habituel doit être connu (liste ou mot personnel). La casse
     * du mot tapé est reprise.
     */
    fun habitPhraseCorrectionFor(
        word: String,
        personalWords: Collection<String> = emptyList(),
        habits: HabitContext? = null,
    ): String? {
        if (habits == null || habits.isInert() || word.length < PhraseHabits.MIN_WORD_LENGTH) return null
        if (personalWords.any { it.equals(word, ignoreCase = true) }) return null
        val known = { candidate: String -> candidate in frequencies || personalWords.any { it.equals(candidate, ignoreCase = true) } }
        val candidate = habits.phraseCorrectionFor(word, known) ?: return null
        val stored = personalWords.firstOrNull { it.equals(candidate, ignoreCase = true) }
        return stored ?: applyOriginalCasing(word, candidate)
    }

    /** Nature du mot gagnant de la recherche, pour [DecisionTrace.winner]. */
    private fun winnerOf(correction: String, personal: Map<String, String>): DecisionTrace.Winner = when {
        ' ' in correction -> DecisionTrace.Winner.SEVERAL_WORDS
        correction in personal -> DecisionTrace.Winner.PERSONAL
        correction !in frequencies -> DecisionTrace.Winner.NAME
        else -> DecisionTrace.Winner.WORD
    }

    /**
     * Forme d'un prénom ou nom propre connu : « adrien » -> « Adrien », « adrein » -> « Adrien » (faute corrigée puis
     * mise en majuscule), « eric » -> « Éric ». Null si le mot n'est pas un nom connu ou s'il est déjà bien écrit.
     * Un mot du dictionnaire personnel garde toujours la forme choisie par l'utilisateur, et un mot tapé avec une
     * majuscule garde ses accents (« Eric » reste « Eric »). Les noms qui sont aussi des mots courants (« rose »,
     * « pierre », « will ») ne figurent pas dans les listes de noms.
     */
    private fun properNameForm(word: String, correction: String?, personalWords: Collection<String>): String? {
        if (exactNames.isEmpty() || word.length < MIN_WORD_LENGTH_FOR_CORRECTION || word.any { it.isDigit() }) return null
        if (word.all { it.isUpperCase() }) return null // acronyme ou nom écrit en capitales
        if (personalWords.any { it.equals(word, ignoreCase = true) || (correction != null && it.equals(correction, ignoreCase = true)) }) return null
        val target = correction ?: word
        exactNames[target.lowercase()]?.let { return it.takeIf { display -> display != word } }
        if (correction == null && word == word.lowercase()) {
            val restored = foldedNames[word]
            // Allemand : la liste contient des noms (« Höhe », « Bär »), dont la forme sans umlaut est parfois un autre mot juste
            // (« hohe », « bar ») : un mot de la liste n'est jamais remplacé par un nom pour son umlaut seul.
            if (restored != null && !(accentPolicy.nounsKeepValidWords && word in frequencies)) return restored
        }
        return null
    }

    /** Correction d'un mot présent dans les listes : juste en général, sauf forme fautive dominée (voir [correctionWithoutNames]). */
    private fun knownWordCorrection(word: String, lower: String, personal: Map<String, String>, previousWord: String?): String? {
        // Accent oublié sur un mot personnel dont la forme sans accent est un mot rare de la liste (« nae », mot écossais de la
        // liste anglaise, pour « Naé ») : le mot ajouté volontairement par l'utilisateur l'emporte.
        if (frequencies.getValue(lower) < commonWordFrequency) personalAccentRestoration(word, lower, personal)?.let { return it }
        // « coeur » -> « cœur » : la liste contient les deux écritures, seule celle avec la ligature est juste.
        ligatureForms[lower]?.let { return applyOriginalCasing(word, it) }
        // Mot présent dans les listes : corrigé seulement si c'est une faute du corpus dont la
        // version accentuée domine nettement (« ca » -> « ça »).
        dominatedByAccented[lower]?.let { return applyOriginalCasing(word, it) }
        contextAccentRestoration(lower, previousWord)?.let { return applyOriginalCasing(word, it) }
        // ... ou une contraction écrite sans apostrophe, très nettement plus fréquente (« jetais » 293 contre
        // « j'étais » 276 000) : « tes » / « t'es » restent intacts, les deux formes étant courantes.
        val contraction = contractionsFolded[lower] ?: contractionsWithoutApostrophe[lower]
            ?: return (dominatingNeighbour(lower, previousWord) ?: contextualNeighbour(lower, frequencies.getValue(lower), previousWord))
                ?.let { applyOriginalCasing(word, it) }
        // Le mot précédent appelle nettement un mot voisin plutôt que les deux (« et mas » -> « et pas », ni « mas » ni « m'as »).
        contextualNeighbour(lower, frequencies.getValue(lower), previousWord, contraction)?.let { return applyOriginalCasing(word, it) }
        if (frequencies.getValue(contraction) < frequencies.getValue(lower) * CONTRACTION_DOMINANCE) return null
        // Point 1 (bigrammes) : le mot précédent dit lequel des deux est attendu (« la lune » reste « lune », pas « la l'une » ;
        // « fallen ill » reste « ill », pas « I'll »).
        if (contextPrefers(previousWord, lower, contraction)) return null
        return applyOriginalCasing(word, contraction)
    }

    /**
     * Mot très rare de la liste écrasé par un mot à une touche voisine (journal de frappe du 23/12/2026 : « lez » 130 contre « les »
     * 3 millions, « masi » contre « mais ») : ces formes rares viennent du bruit du corpus, elles sont presque toujours des fautes.
     * Seulement là où [CorrectionConfidence.fixesRareNeighbours] le demande. Le mot voisin doit être [NEIGHBOUR_DOMINANCE] fois plus
     * fréquent, à une faute de saisie probable (touche voisine, lettre oubliée, inversion), et le mot précédent ne doit pas préférer le
     * mot tapé.
     */
    private fun dominatingNeighbour(lower: String, previousWord: String?): String? {
        if (!confidence.fixesRareNeighbours || !proximity.hasGeometry) return null
        val frequency = frequencies.getValue(lower)
        if (frequency >= RARE_KNOWN_MAX_FREQUENCY || lower.length < MIN_DOMINATED_LENGTH) return null
        // Pas une élision (« m'aimer », « l'ion ») ni un mot anglais courant (« less », « led ») : des formes voulues.
        if ('\'' in lower || lower in listedForeignWords) return null
        val best = bestNeighbour(lower, frequency * NEIGHBOUR_DOMINANCE, previousWord) ?: return null
        return best.takeUnless { it in dominatedByAccented || contextPrefers(previousWord, lower, best) }
    }

    /**
     * Faute qui tombe sur un mot juste, mais rare, que le mot précédent dément (journal de frappe du 29/12/2026) : « pour el » ->
     * « pour le », « va fair » -> « va faire », « et mas » -> « et pas », « demain maton » -> « demain matin ». Seulement là où
     * [CorrectionConfidence.fixesRareNeighbours] le demande. Le mot voisin, à une faute de saisie probable, doit être
     * [CONTEXT_NEIGHBOUR_DOMINANCE] fois plus fréquent que le mot tapé ([typedFrequency], et que le seuil des mots proposables), et
     * les bigrammes doivent l'attendre nettement après [previousWord] : [CONTEXT_NEIGHBOUR_MIN_PAIRS] paires au moins,
     * [CONTEXT_NEIGHBOUR_PAIR_SHARE] fois plus que le mot tapé et que [rival] (la contraction qu'il donnerait : « m'as » pour « mas »).
     */
    private fun contextualNeighbour(lower: String, typedFrequency: Long, previousWord: String?, rival: String? = null): String? {
        if (!confidence.fixesRareNeighbours || !proximity.hasGeometry || previousWord == null) return null
        val previous = previousWord.lowercase()
        if (ngrams.contextCount(previous) == 0) return null
        val typedPairs = maxOf(ngrams.pairCount(previous, lower), rival?.let { ngrams.pairCount(previous, it) } ?: 0)
        val minPairs = maxOf(CONTEXT_NEIGHBOUR_MIN_PAIRS, (typedPairs + 1) * CONTEXT_NEIGHBOUR_PAIR_SHARE)
        val minFrequency = maxOf(typedFrequency, nameFrequency) * CONTEXT_NEIGHBOUR_DOMINANCE
        return bestNeighbour(lower, minFrequency, null) { it !in dominatedByAccented && ngrams.pairCount(previous, it) >= minPairs }
    }

    /**
     * [contraction] (« d'aire » pour « daire », null pour une forme fléchie juste) mise à la casse de [word], sauf si le mot précédent
     * appelle nettement un mot voisin ([contextualNeighbour] : « peux daire » -> « faire », « l'autre foos » -> « fois »).
     */
    private fun contracted(word: String, lower: String, contraction: String?, previousWord: String?): String? =
        (contextualNeighbour(lower, 0L, previousWord, contraction) ?: contraction)?.let { applyOriginalCasing(word, it) }

    /** [lower], mot inconnu, est un mot appris de l'utilisateur ([HabitContext.isLearnedWord], seuil de [learnedWordUsage]). */
    private fun isLearned(lower: String, habits: HabitContext?): Boolean {
        if (habits == null || lower in frequencies || !habits.isLearnedWord(lower)) return false
        return habits.isLearnedWord(lower, learnedWordUsage(lower))
    }

    /**
     * Usages à atteindre pour que [lower] (mot inconnu) soit un mot appris : [LEARNED_SLIP_USAGE] s'il est à une faute de saisie
     * probable d'un mot très courant (journal de frappe du 29/12/2026 : « ezt » pour « est », « maos » pour « mais », appris en deux
     * fois), sinon le seuil habituel ([HabitContext.LEARNED_WORD_USAGE]).
     */
    private fun learnedWordUsage(lower: String): Int {
        if (!proximity.hasGeometry) return HabitContext.LEARNED_WORD_USAGE
        val common = bestNeighbour(lower, nameFrequency * SLIP_TARGET_SHARE, null)
        return if (common != null) LEARNED_SLIP_USAGE else HabitContext.LEARNED_WORD_USAGE
    }

    /**
     * Lecture du mot tapé bien plus courante que le gagnant de la recherche, quand celui-ci est un mot des listes à une faute
     * (journal de frappe du 29/12/2026) : élision dont le mot porte une faute de saisie (« cedt » -> « c'est », pas « cet » : la
     * recherche ne tente pas la coupure « c' » + « edt » quand un mot seul est déjà à une faute probable),
     * [ELIDED_READING_DOMINANCE] fois plus fréquente, si le mot précédent ne préfère pas le gagnant (« je sios » : pas « s'ils ») ; ou
     * lettre en trop au début (« itoi » -> « toi », pas « ito »), [STRAY_LETTER_DOMINANCE] fois plus fréquente.
     */
    private fun dominantReading(lower: String, contest: CandidateContest, personal: Map<String, String>, previousWord: String?): String? {
        val best = contest.best ?: return null
        if (contest.bestDistance != 1 || best in personal || !proximity.hasGeometry) return null
        val bestFrequency = frequencies[best] ?: return null
        val elided = elidedReadings(lower).filter { it != best }.maxByOrNull { frequencies.getValue(it) }
        if (elided != null && frequencies.getValue(elided) >= bestFrequency * ELIDED_READING_DOMINANCE) {
            if (!contextPrefers(previousWord, best, elided)) return elided
        }
        if (lower.length < MIN_STRAY_LENGTH) return null
        val rest = lower.substring(1)
        val restFrequency = frequencies[rest] ?: return null
        if (rest == best || rest in dominatedByAccented) return null
        return rest.takeIf { restFrequency >= maxOf(nameFrequency, bestFrequency * STRAY_LETTER_DOMINANCE) }
    }

    /** Formes élidées des listes à une faute de saisie probable de [lower] (« cedt » : « c' » + « est »). */
    private fun elidedReadings(lower: String): List<String> = search.elisions.mapNotNull { elision ->
        if (lower.length <= elision.length + 1 || !lower.startsWith(elision)) return@mapNotNull null
        val rest = lower.substring(elision.length)
        bestNeighbour(rest, 0L, null) { "$elision'$it" in frequencies }?.let { "$elision'$it" }
    }

    /**
     * Meilleur mot des listes à une faute de saisie probable de [lower] (touche voisine, lettre oubliée, inversion : coût
     * [NEIGHBOUR_MAX_COST] au plus), au moins aussi fréquent que [minFrequency] et accepté par [accepts], d'après le score des
     * candidats : fréquence, coût de saisie et mot précédent.
     */
    private fun bestNeighbour(lower: String, minFrequency: Long, previousWord: String?, accepts: (String) -> Boolean = { true }): String? {
        val context = previousWord?.lowercase()?.takeIf { confidence.contextWeight > 0.0 && ngrams.contextCount(it) > 0 }
        var best: String? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (neighbour in oneEditNeighbours(lower)) {
            val neighbourFrequency = frequencies[neighbour] ?: continue
            if (neighbourFrequency < minFrequency || !accepts(neighbour)) continue
            val cost = proximity.editCost(lower, neighbour)
            if (cost > NEIGHBOUR_MAX_COST) continue
            var score = CandidateScore.of(neighbourFrequency, cost, false, false, HabitScore.NONE)
            if (context != null) score += confidence.contextWeight * ngrams.bonus(context, neighbour)
            // À coût égal, une touche voisine (même longueur) plutôt qu'une lettre en trop : « lez » -> « les », pas « le ».
            if (neighbour.length != lower.length) score -= NEIGHBOUR_LENGTH_CHANGE
            if (score > bestScore) {
                best = neighbour
                bestScore = score
            }
        }
        return best
    }

    /**
     * Apostrophe tapée à la place d'une lettre voisine (journal de frappe du 23/12/2026, AZERTY : l'apostrophe est à droite du « n ») :
     * « da's » -> « dans ». Seulement si le mot obtenu est un mot proposable et si la forme avec apostrophe n'est pas une élision juste
     * (« l'ami ») ni un mot suivi d'un clitique anglais nettement plus courant que lui (« he's » reste, « hens » est bien plus rare).
     */
    private fun apostropheSlip(word: String, lower: String): String? {
        val apostrophe = lower.indexOf('\'')
        if (!confidence.apostropheSlips || !proximity.hasGeometry) return null
        if (apostrophe <= 0 || apostrophe != lower.lastIndexOf('\'')) return null
        val head = lower.substring(0, apostrophe)
        val tail = lower.substring(apostrophe + 1)
        if (head in APOSTROPHE_ELISIONS && (tail in frequencies || isInflectedForm(tail))) return null
        val best = proximity.neighborsOf('\'')
            .map { lower.substring(0, apostrophe) + it + tail }
            .filter { (frequencies[it] ?: 0L) >= nameFrequency }
            .maxByOrNull { frequencies.getValue(it) } ?: return null
        val headFrequency = frequencies[head] ?: 0L
        if (tail in ENGLISH_CLITICS && frequencies.getValue(best) < headFrequency * APOSTROPHE_SLIP_DOMINANCE) return null
        return applyOriginalCasing(word, best)
    }

    /** Mots à une faute de [lower] : lettre remplacée ou oubliée (a-z), lettre en trop, deux lettres voisines inversées. */
    private fun oneEditNeighbours(lower: String): Sequence<String> = sequence {
        for (i in lower.indices) {
            yield(lower.removeRange(i, i + 1))
            if (i + 1 < lower.length) yield(lower.substring(0, i) + lower[i + 1] + lower[i] + lower.substring(i + 2))
            for (c in 'a'..'z') if (c != lower[i]) yield(lower.substring(0, i) + c + lower.substring(i + 1))
        }
        for (i in 0..lower.length) for (c in 'a'..'z') yield(lower.substring(0, i) + c + lower.substring(i))
    }

    /**
     * Mot anglais courant tapé dans une autre langue ([foreignWords]) : gardé, sauf faute d'une lettre sur un mot de la langue bien plus
     * fréquent (« come » -> « comme »). Ni accent ajouté (« decode » restait « décodé »), ni nom propre (« born » -> « Bron »), ni
     * deuxième faute (« release » -> « Reese »).
     */
    private fun foreignWordCorrection(word: String, lower: String, previousWord: String?): String? {
        val foreignFrequency = foreignWords.getValue(lower)
        // Apostrophe oubliée d'un mot de la langue : « fotos » -> « foto's » (néerlandais), comme sans la liste anglaise.
        (contractionsWithoutApostrophe[lower] ?: contractionsFolded[lower])?.let { return applyOriginalCasing(word, it) }
        // Accent oublié sur un mot de la langue : courant (« general » -> « général »), au moins le tiers du mot anglais (« credit » ->
        // « crédit »), ou proposable avec un seul accent (« terrier » -> « terriër » en néerlandais). « decode » (735) reste : « décodé »
        // (222) est rare et demande deux accents.
        accentRestoration(lower, previousWord)?.word?.let { if (acceptsForeignAccent(lower, it, foreignFrequency)) return applyOriginalCasing(word, it) }
        // Forme régulière d'un mot de la langue (« commits », pluriel de « commit ») : juste, comme sans la liste anglaise.
        if (isInflectedForm(lower)) return null
        val best = candidatesFor(lower, 1, 1, emptyMap(), null, previousWord, null).best ?: return null
        val frequency = frequencies[best] ?: return null
        if (' ' in best || frequency < foreignFrequency * FOREIGN_WORD_DOMINANCE) return null
        return applyOriginalCasing(word, best)
    }

    /** Forme accentuée [form] affichée pour [word] : casse de [word], ligature rétablie (« coeur » -> « cœur »). */
    private fun accentedDisplay(word: String, form: String): String = applyOriginalCasing(word, ligatureForms[form] ?: form)

    /** Voir [foreignWordCorrection] : l'accent rétabli [accented] l'emporte-t-il sur le mot anglais [lower] ? */
    private fun acceptsForeignAccent(lower: String, accented: String, foreignFrequency: Long): Boolean {
        val frequency = frequencies[accented] ?: 0L
        if (frequency >= accentTargetMinFrequency || frequency * FOREIGN_ACCENT_SHARE >= foreignFrequency) return true
        val accents = if (accented.length == lower.length) accented.indices.count { accented[it] != lower[it] } else Int.MAX_VALUE
        return accents == 1 && frequency >= nameFrequency
    }

    private fun shapeRule(word: String): DecisionTrace.Rule? = when {
        word.length < MIN_WORD_LENGTH_FOR_CORRECTION -> DecisionTrace.Rule.TOO_SHORT
        word.any { it.isDigit() } -> DecisionTrace.Rule.DIGITS
        word.length > 1 && word.all { it.isUpperCase() } -> DecisionTrace.Rule.ACRONYM
        else -> null
    }

    @Suppress("LongParameterList")
    private fun correctionWithoutNames(
        word: String,
        maxDistance: Int,
        personalWords: Collection<String>,
        habits: HabitContext?,
        trace: DecisionTrace?,
        previousWord: String? = null,
        proposal: Proposal? = null,
        touches: TypedTouches? = null,
    ): String? {
        // [trace] (debug) : chaque sortie note la règle qui a décidé ([DecisionTrace.Rule]), jamais le texte.
        // Mot trop court, avec un chiffre (seul un chiffre tapé à la place d'une lettre voisine est corrigé) ou sigle.
        shapeRule(word)?.let { return trace.decided(it, if (it == DecisionTrace.Rule.DIGITS) digitSlipCorrection(word) else null) }

        val lower = word.lowercase()

        // minuscule -> forme enregistrée par l'utilisateur
        val personal = personalWords.associateByTo(HashMap(personalWords.size)) { it.lowercase() }
        // Mot personnel tapé en minuscules alors qu'il a été enregistré avec une majuscule (« brice » pour « Brice », « iphone »
        // pour « iPhone ») : la forme enregistrée s'applique, comme pour un prénom de la liste (« adrien » -> « Adrien »).
        personal[lower]?.let { stored -> return trace.decided(DecisionTrace.Rule.PERSONAL_WORD, stored.takeIf { word == lower && it != lower }) }
        // Point 4 : un mot inconnu que l'utilisateur a déjà gardé deux fois est un mot à lui (nom, argot, sigle) : plus de correction.
        if (isLearned(lower, habits)) return trace.decided(DecisionTrace.Rule.LEARNED_WORD, null)
        // « l'Taipo », « d'Adrien », « Taipo's » : le clavier voit un seul mot avec apostrophe.
        if (isPersonalWithApostrophe(lower, personal)) return trace.decided(DecisionTrace.Rule.PERSONAL_WORD, null)

        if (lower in frequencies) return trace.decided(DecisionTrace.Rule.KNOWN_WORD, knownWordCorrection(word, lower, personal, previousWord))
        if (lower in foreignWords) return trace.decided(DecisionTrace.Rule.FOREIGN_WORD, foreignWordCorrection(word, lower, previousWord))

        // Contraction écrite sans apostrophe, absente des listes (« thats » -> « that's », « theyre » -> « they're ») : avant les
        // flexions, car « thats » se lirait « that » + « s », un pluriel régulier.
        contractionsWithoutApostrophe[lower]?.let { return trace.decided(DecisionTrace.Rule.CONTRACTION, contracted(word, lower, it, previousWord)) }

        // Pluriel, féminin ou conjugaison régulière d'un mot connu : correct, absent des listes (sauf contexte : voir [contracted]).
        if (isInflectedForm(lower)) return trace.decided(DecisionTrace.Rule.INFLECTED_FORM, contracted(word, lower, null, previousWord))

        // Mot composé (allemand) : juste s'il se découpe en parties connues et n'est pas une faute de frappe d'un mot fréquent.
        if (isCompoundForm(lower)) return trace.decided(DecisionTrace.Rule.COMPOUND, null)

        // Élision (« t'inscrire », « l'ordinateur ») ou possessif anglais (« today's ») : seul le mot
        // collé à l'apostrophe est examiné, la partie élidée est conservée telle quelle. Sans cela, la
        // recherche par distance d'édition retirait « t' » (« t'inscrire » -> « inscrire »).
        apostropheCorrection(word, lower, maxDistance, personalWords)?.let { return trace.decided(DecisionTrace.Rule.APOSTROPHE, it.value) }

        // Accent oublié sur un mot personnel (« Nae » pour « Naé ») : la forme enregistrée est la
        // correction évidente, avant toute recherche par distance d'édition.
        personalAccentRestoration(word, lower, personal)?.let { return trace.decided(DecisionTrace.Rule.PERSONAL_ACCENT, it) }

        // Apostrophe oubliée : correction directe, sans passer par la distance d'édition (où un mot
        // voisin plus fréquent, comme "est" pour "cest", l'emporterait à tort sur "c'est").
        (contractionsWithoutApostrophe[lower] ?: contractionsFolded[lower])?.let {
            return trace.decided(DecisionTrace.Rule.CONTRACTION, contracted(word, lower, it, previousWord))
        }

        // Accent oublié : la forme accentuée (éventuellement fléchie) est la correction évidente.
        accentRestoration(lower, previousWord)?.word?.let { return trace.decided(DecisionTrace.Rule.ACCENT, accentedDisplay(word, it)) }

        // Apostrophe d'élision oubliée devant un mot connu (« tinquiete » -> « t'inquiète », « lorsquun » ->
        // « lorsqu'un »), avant la recherche par distance d'édition qui, sinon, retirerait la lettre élidée.
        elisionRestoration(lower)?.let { return trace.decided(DecisionTrace.Rule.ELISION, applyOriginalCasing(word, it)) }

        val allowedDistance = minOf(maxDistance, maxDistanceForLength(lower.length))
        // Rien d'appris : aucun départage possible, on ne calcule rien (résultat identique à l'absence d'habitudes).
        val activeHabits = habits?.takeUnless { it.isInert() }

        // Position des appuis (04/12/2026) : seulement si elle a été relevée pour ce mot-là, lettre par lettre.
        val placedTouches = touches?.takeIf { proximity.hasGeometry && it.offsetsFor(lower) != null }
        var contest = candidatesFor(lower, maxDistance, allowedDistance, personal, activeHabits, previousWord, placedTouches)
        // Accent oublié sur un mot rare (« sedentaire » -> « sédentaire ») : seulement si aucun mot proposable n'est à une seule
        // faute ; il passe alors devant un mot proposable plus éloigné (« dentaire », à deux fautes). Avant toute recherche, il
        // prenait la place de fautes de frappe de mots courants (banc d'autocorrection).
        val rare = if (contest.best == null || contest.bestDistance > 1) rareWords?.accentRestoration(lower, ::keepsTypedAccents) else null
        if (rare != null) return trace.decided(DecisionTrace.Rule.RARE_ACCENT, applyOriginalCasing(word, rare))
        // Mot long sans aucun candidat à distance 2 ou moins : trois erreurs d'édition sont tentées (phase 3), sous réserve
        // d'une marge forte (voir [CorrectionConfidence]). Pas si l'appelant a volontairement limité la distance.
        if (needsThreeEditSearch(contest, lower, maxDistance)) {
            trace?.threeEditsSearched = true
            contest = searchCandidates(lower, confidence.longWordDistance, personal, activeHabits, previousWord, placedTouches)
        }

        // Décision de déclenchement (phase 3) : le meilleur candidat ne s'applique que si sa marge sur le suivant atteint
        // le seuil de son type de faute. Une égalité stricte (marge nulle) ne corrige jamais.
        val correction = contest.best ?: return trace.decided(DecisionTrace.Rule.NO_CANDIDATE, null)
        dominantReading(lower, contest, personal, previousWord)?.let { return trace.decided(DecisionTrace.Rule.SEARCH, applyOriginalCasing(word, it)) }
        trace?.recordWinner(contest.bestDistance, winnerOf(correction, personal))
        val stored = personal[correction]
        val display = if (stored != null && stored != stored.lowercase()) stored else applyOriginalCasing(word, correction)
        // Point 4 : un mot court à deux erreurs de tout mot connu est souvent un mot juste inconnu (nom, argot) ; on ne le remplace
        // que si le mot précédent soutient la correction. Il reste proposé dans la bande.
        if (blocksShortTwoEdits(contest, lower) && !contextSupports(previousWord, correction)) {
            proposal?.word = display
            return trace.decided(DecisionTrace.Rule.SHORT_TWO_EDITS, null)
        }
        val kind = confidence.kindOf(lower, correction, contest.bestDistance, contest.bestIsSwap, contest.bestCost)
        val margin = contest.margin()
        val accepted = confidence.accepts(kind, margin, contest.bestCost)
        trace?.recordSearch(kind, margin, accepted)
        if (!accepted) {
            // Pas assez sûr pour remplacer le mot à l'espace : proposé dans la bande, à toucher (voir [correctionOrProposalFor]).
            proposal?.word = display
            return null
        }
        if (proposal != null) {
            proposal.runnerUp = contest.second?.let { second ->
                val storedSecond = personal[second]
                if (storedSecond != null && storedSecond != storedSecond.lowercase()) storedSecond else applyOriginalCasing(word, second)
            }
        }
        return display
    }

    /** Note dans la trace (debug) la décision de déclenchement de la recherche : type de faute, marge, appliquée ou non. */
    private fun DecisionTrace.recordSearch(kind: FaultKind, margin: Double, accepted: Boolean) {
        path = DecisionTrace.Path.SEARCH
        this.kind = kind
        this.margin = margin
        this.accepted = accepted
        rule = if (accepted) DecisionTrace.Rule.SEARCH else DecisionTrace.Rule.LOW_MARGIN
    }

    /**
     * Le bonus du mot personnel ([CandidateScore.PERSONAL]) ne vaut qu'à [PERSONAL_BONUS_MAX_EDITS] faute (journal de frappe du
     * 23/12/2026) : à deux, « Merge » battait « mettre » (à une faute) pour « metrre ». Au-delà, le mot personnel compte comme le mot le
     * plus fréquent de la liste.
     */
    private fun personalBonus(isPersonal: Boolean, edits: Int): Boolean = isPersonal && edits <= PERSONAL_BONUS_MAX_EDITS

    /** Candidats de [lower] avec le moteur choisi ([SearchSettings.engine]) : [trieCandidates] ou [searchCandidates]. */
    @Suppress("LongParameterList")
    private fun candidatesFor(
        lower: String,
        maxDistance: Int,
        allowedDistance: Int,
        personal: Map<String, String>,
        activeHabits: HabitContext?,
        previousWord: String?,
        touches: TypedTouches?,
    ): CandidateContest = if (search.engine == SearchEngine.TRIE) {
        trieCandidates(lower, maxDistance, personal, activeHabits, previousWord, touches)
    } else {
        searchCandidates(lower, allowedDistance, personal, activeHabits, previousWord, touches)
    }

    /**
     * Vrai s'il faut une seconde recherche à trois erreurs (mot long sans aucun candidat). Le moteur TRIE n'en a pas besoin : son
     * budget se compte en coût, plusieurs fautes probables y passent déjà.
     */
    private fun needsThreeEditSearch(contest: CandidateContest, lower: String, maxDistance: Int): Boolean {
        if (search.engine != SearchEngine.LEGACY || contest.best != null) return false
        return maxDistance >= 2 && confidence.allowsThreeEditsFor(lower.length)
    }

    /**
     * Coût de saisie de [candidate] pour [lower], à [distance] erreurs (au moins 2), quand un accent oublié ou mal mis fait partie de
     * la faute (29/11/2026) : coût des formes sans accents, plus [ACCENT_SLIP_COST] par accent, au lieu d'un coût de touche voisine.
     * « onserer » -> « insérer » (touche voisine + accent oublié) passe ainsi devant les mots à deux touches voisines. Réservé aux
     * fautes à plusieurs erreurs : appliqué aussi à une seule erreur, il faisait passer des mots accentués devant les bonnes
     * corrections de lettres oubliées (banc du 29/11/2026, toutes langues). Seulement si la langue le prévoit
     * ([AccentPolicy.lightAccentSlips]) ; sinon, coût habituel.
     */
    private fun accentAwareCost(lower: String, candidate: String, distance: Int): Int {
        val cost = proximity.editCost(lower, candidate)
        if (!accentPolicy.lightAccentSlips || !proximity.isEnabled) return cost
        val typedPlain = WordForms.foldAccents(lower)
        val candidatePlain = WordForms.foldAccents(candidate)
        if (typedPlain == lower && candidatePlain == candidate) return cost
        val plainDistance = damerauLevenshteinBounded(typedPlain, candidatePlain, distance)
        if (plainDistance >= distance) return cost
        return minOf(cost, proximity.editCost(typedPlain, candidatePlain) + ACCENT_SLIP_COST * (distance - plainDistance))
    }

    /** Majuscule initiale suivie d'au moins une minuscule (« Paris », pas « PARIS » ni « paris »). */
    private fun isCapitalized(word: String): Boolean =
        word.length > 1 && word[0].isUpperCase() && word.drop(1).any { it.isLowerCase() }

    /** Vrai si le modèle de bigrammes attend [candidate] après [previousWord] plus que sans contexte (point 4). */
    private fun contextSupports(previousWord: String?, candidate: String): Boolean =
        previousWord != null && confidence.contextWeight > 0.0 && ngrams.contextCount(previousWord) > 0 && ngrams.bonus(previousWord, candidate) > 0.0

    /** Vrai si, après [previousWord], le modèle de bigrammes attend nettement plus [typed] que [replacement] (point 1). */
    private fun contextPrefers(previousWord: String?, typed: String, replacement: String): Boolean {
        if (previousWord == null || confidence.contextWeight <= 0.0 || ngrams.contextCount(previousWord) == 0) return false
        return ngrams.bonus(previousWord, typed) > ngrams.bonus(previousWord, replacement)
    }

    /**
     * Cherche dans les listes, les mots personnels et les prénoms les candidats à au plus [allowedDistance] erreurs
     * d'édition de [lower] et les range dans un [CandidateContest] (le meilleur, le suivant, la marge). Ne décide rien.
     */
    private fun searchCandidates(
        lower: String,
        allowedDistance: Int,
        personal: Map<String, String>,
        activeHabits: HabitContext?,
        previousWord: String? = null,
        touches: TypedTouches? = null,
    ): CandidateContest {
        // Sans géométrie de clavier, le coût de saisie vaut 0 : une erreur y compte alors comme une erreur quelconque (COST x 4).
        val penalty = confidence.distancePenalty?.let { if (proximity === KeyProximity.NONE) it + NO_PROXIMITY_EDIT_PENALTY else it }
        val contest = CandidateContest(penalty)
        // Point 1 (bigrammes) : le mot précédent départage les candidats, s'il est connu du modèle et que la langue lui donne un poids.
        val context = previousWord?.takeIf { confidence.contextWeight > 0.0 && ngrams.contextCount(it) > 0 }

        // Position des appuis (04/12/2026) : écarts au centre des touches saisies, alignés sur [lower].
        val offsets = touches?.offsetsFor(lower)
        val rowHeight = touches?.rowHeight ?: 0f

        // Mot tapé sans aucun accent, dans une langue qui cherche sans accents : la distance se mesure sur la forme sans accents.
        val typedPlain = foldsAccentsInSearch && WordForms.foldAccents(lower) == lower

        fun consider(candidate: String, frequency: Long, isPersonal: Boolean = false, folded: String? = null) {
            // Distance bornée : renvoie allowedDistance + 1 dès que le candidat est trop loin (même
            // résultat que damerauLevenshtein pour tout candidat retenu, mais sans calculer le reste).
            val target = if (typedPlain && folded != null) folded else candidate
            val distance = damerauLevenshteinBounded(lower, target, allowedDistance)
            if (distance > allowedDistance) return
            // Un mot sans accent dont la version accentuée domine (« ete » pour « été ») est une faute du corpus : jamais
            // une correction (« eet » -> « est », pas « ete »).
            if (candidate in dominatedByAccented) return
            // Inversion, aussi quand un accent manque en plus (« peice » -> « pièce ») dans les langues à accent léger.
            val isSwap = (distance == 1 && isAdjacentSwap(lower, candidate)) ||
                (distance == 2 && accentPolicy.lightAccentSlips && isAdjacentSwap(lower, WordForms.foldAccents(candidate)))
            // Habitudes : seulement pour un candidat qui peut encore passer devant ou à égalité (plus loin, il est battu).
            val habit = if (activeHabits != null && distance <= contest.bestDistance) activeHabits.score(lower, candidate) else HabitScore.NONE
            // Coût pondéré par la proximité des touches (0 si elle est désactivée : sans effet). Un accent oublié ou mal mis au sein
            // d'une faute à plusieurs erreurs pèse moins qu'une touche voisine (voir [accentAwareCost]).
            val cost = if (distance >= 2) accentAwareCost(lower, candidate, distance) else proximity.editCost(lower, candidate)
            // À distance égale, le meilleur score gagne (voir [CandidateScore] : mot personnel, habitudes, plausibilité de la
            // faute au clavier, inversion, fréquence). L'écart avec le suivant est la marge de confiance.
            var score = CandidateScore.of(frequency, cost, isSwap, personalBonus(isPersonal, distance), habit)
            if (context != null) score += confidence.contextWeight * ngrams.bonus(context, candidate)
            // Lettres remplacées que l'appui rend peu vraisemblables : un doigt posé en plein centre d'une touche l'a visée.
            if (offsets != null) score -= CandidateScore.TOUCH * proximity.touchPenalty(lower, candidate, offsets, rowHeight)
            contest.offer(candidate, distance, score, cost, isSwap)
        }

        val minLength = maxOf(0, lower.length - allowedDistance)
        val maxLength = minOf(indicesByLength.size - 1, lower.length + allowedDistance)
        // Pré-filtre : à distance d'édition d au plus, le mot tapé et le candidat ne diffèrent que d'au plus d lettres
        // (chaque insertion, suppression ou substitution change l'ensemble des lettres d'au plus une lettre de
        // chaque côté ; une inversion ne le change pas). Un candidat qui en diffère de plus est trop loin : il était
        // déjà écarté par la distance bornée, le résultat est donc strictement identique, sans calculer la distance.
        // Recherche sans accents : masques sans accents des deux côtés (une erreur de la forme sans accents change au plus une lettre).
        val typedMask = letterMask(if (foldsAccentsInSearch) WordForms.foldAccents(lower) else lower)
        val masks = if (foldsAccentsInSearch) candidateFoldedMasks else candidateMasks
        for (length in minLength..maxLength) {
            for (i in indicesByLength[length]) {
                if (letterPrefilter) {
                    val mask = masks[i]
                    if ((typedMask and mask.inv()).countOneBits() > allowedDistance ||
                        (mask and typedMask.inv()).countOneBits() > allowedDistance
                    ) {
                        continue
                    }
                }
                consider(candidateWords[i], candidateFrequencies[i], folded = if (typedPlain) candidateFolded[i] else null)
            }
        }
        for (candidate in personal.keys) if (candidate !in frequencies) consider(candidate, personalFrequency, isPersonal = true)
        // Prénoms courants : proposés en correction même s'ils sont absents des listes ou trop rares pour y être candidats.
        val rareNames = rareNamesByLength
        for (length in minLength..minOf(rareNames.size - 1, lower.length + allowedDistance)) {
            for (name in rareNames[length]) consider(name, nameFrequency)
        }
        return contest
    }

    /**
     * Moteur TRIE (étape 2 du plan du 18/12/2026) : mêmes candidats que [searchCandidates] (mots proposables, mots personnels,
     * prénoms), cherchés dans l'arbre ([TrieSearch]) avec un budget de coût au lieu d'une distance bornée, plus les lectures en
     * plusieurs mots (espace oubliée ou ratée, élision oubliée). Même concours ([CandidateContest]) et même décision ensuite.
     *
     * Score : celui de [CandidateScore] (fréquence, habitudes, inversion, mot personnel), moins [CandidateScore.COST] fois le coût
     * du chemin (qui contient déjà la position des appuis, voir [TouchModel] : pas de [KeyProximity.touchPenalty] en plus), plus le
     * contexte. « Distance » du concours : nombre de fautes du chemin (accents et apostrophes exclus). [maxDistance] < 2 (appelant
     * qui limite la recherche) borne ce nombre ; sinon deux, ou trois sur un mot long (voir [CorrectionConfidence.allowsThreeEditsFor]) ; un mot à
     * trois fautes ne compte que si aucun mot n'est à deux fautes ou moins.
     */
    /**
     * Point 4 : mot court à deux erreurs, bloqué sans contexte. Moteur TRIE (étape 3) : pas quand les deux fautes sont probables et la
     * marge nette ([SearchSettings.shortTwoEditsMaxCost], [SearchSettings.shortTwoEditsMinMargin]).
     */
    private fun blocksShortTwoEdits(contest: CandidateContest, lower: String): Boolean {
        if (contest.bestDistance != 2 || lower.length >= confidence.twoEditsMinLengthWithoutContext) return false
        if (search.engine != SearchEngine.TRIE) return true
        val maxCost = search.shortTwoEditsMaxCost ?: return true
        return contest.bestCost > maxCost || contest.margin() < search.shortTwoEditsMinMargin
    }

    @Suppress("LongParameterList")
    private fun trieCandidates(
        lower: String,
        maxDistance: Int,
        personal: Map<String, String>,
        activeHabits: HabitContext?,
        previousWord: String?,
        touches: TypedTouches?,
    ): CandidateContest {
        val penalty = confidence.distancePenalty?.let { if (proximity === KeyProximity.NONE) it + NO_PROXIMITY_EDIT_PENALTY else it }
        val contest = CandidateContest(penalty)
        val context = previousWord?.takeIf { confidence.contextWeight > 0.0 && ngrams.contextCount(it) > 0 }
        val engine = trieSearch
        val typedBare = WordTrie.typedForm(lower, keepsLetter)
        // Positions des appuis alignées sur le mot tapé : seulement si la forme tapée garde toutes ses lettres.
        val offsets = touches?.offsetsFor(lower)?.takeIf { typedBare.length == lower.length }
        val model = TouchModel(proximity, typedBare, offsets, touches?.rowHeight ?: 0f)
        // Trois fautes seulement là où la décision les accepte ([CorrectionConfidence.allowsThreeEditsFor] : 8 lettres en français,
        // jamais en allemand), comme le moteur historique : ailleurs, elles changeaient des mots justes inconnus (banc, étape 3).
        val threeEdits = maxDistance >= 2 && confidence.allowsThreeEditsFor(typedBare.length)
        val budget = TrieSearch.budgetFor(typedBare.length, threeEdits)
        val maxEdits = trieMaxEdits(maxDistance, threeEdits)
        // Mots à trois fautes : un concours à part, retenu seulement si aucun mot n'est à deux fautes ou moins (ordre du moteur
        // historique, qui ne les cherche qu'à défaut) ; sinon un mot fréquent à trois fautes passait devant le bon (« trrouvegt »).
        val far = CandidateContest(penalty)
        // Rivaux des mots à trois fautes : eux plus les coupures, pour écarter plus tôt les mots qui ne peuvent plus compter.
        val rivals = CandidateContest(penalty)
        val splitBudget = TrieSearch.budgetFor(typedBare.length)

        fun offer(candidate: String, frequency: Long, cost: Double, edits: Int, isPersonal: Boolean) {
            if (candidate in dominatedByAccented) return
            val isSwap = edits == 1 && isAdjacentSwap(typedBare, WordTrie.bareForm(candidate, keepsLetter))
            val habit = if (activeHabits != null && edits <= contest.bestDistance) activeHabits.score(lower, candidate) else HabitScore.NONE
            // Bonus du mot personnel : à une faute au plus ([personalBonus]).
            var score = CandidateScore.of(frequency, 0, isSwap, personalBonus(isPersonal, edits), habit) - CandidateScore.COST * cost
            if (context != null) score += confidence.contextWeight * ngrams.bonus(context, candidate)
            if (edits >= THREE_EDITS) {
                far.offer(candidate, edits, score, cost.roundToInt(), isSwap)
                rivals.offer(candidate, edits, score, cost.roundToInt(), isSwap)
            } else {
                contest.offer(candidate, edits, score, cost.roundToInt(), isSwap)
            }
        }

        val pruner = if (activeHabits != null) null else triePruner(context != null, contest, far)
        val farSearch = FarSearch(engine, model, lower, splitBudget, context, pruner != null, far, rivals)
        searchNearFirst(engine, model, lower, budget, maxEdits, pruner, contest, farSearch::pruner) { word, frequency, cost, edits ->
            offer(word, frequency, cost, edits, false)
        }
        // Mots personnels absents des listes : un petit arbre à eux, le temps de l'appel.
        ownWordsSearch(personal)?.search(model, lower, budget, maxEdits) { word, frequency, cost, edits ->
            offer(word, frequency, cost, edits, true)
        }
        // Coupures : pas quand un mot seul est déjà à une faute probable (une coupure compte au moins une faute, et le parcours des
        // parties coûte autant que la recherche elle-même).
        val result = if (contest.best == null && far.best != null) far else contest
        if (maxDistance >= 2 && !hasCheapSingle(result)) {
            offerSplits(farSearch.splits ?: scoredSplits(engine, model, lower, splitBudget, context), result)
        }
        return result
    }

    /**
     * Recherche de [trieCandidates]. Les mots à trois fautes ne servent qu'à défaut des autres ([contest] vide) : un premier parcours
     * n'entre que dans les branches qui peuvent encore donner deux fautes au plus (mêmes mots, mêmes coûts, même ordre que le parcours
     * complet), et le parcours complet n'a lieu que s'il n'en trouve aucun (étape 6 : un mot long faux coûtait trois fois plus). Il
     * ne donne alors que des mots à trois fautes, coupés d'après [farPruner] (appelé juste avant).
     */
    @Suppress("LongParameterList")
    private fun searchNearFirst(
        engine: TrieSearch,
        model: TouchModel,
        lower: String,
        budget: Double,
        maxEdits: Int,
        pruner: TrieSearch.Pruner?,
        contest: CandidateContest,
        farPruner: () -> TrieSearch.Pruner?,
        visitor: TrieSearch.Visitor,
    ) {
        if (maxEdits >= THREE_EDITS) {
            val near = TrieSearch.Pruner { logFrequency, cost, edits ->
                edits < THREE_EDITS && pruner?.canMatter(logFrequency, cost, edits) != false
            }
            engine.search(model, lower, budget, maxEdits, near) { word, frequency, cost, edits ->
                if (edits < THREE_EDITS) visitor.visit(word, frequency, cost, edits)
            }
            if (contest.best != null) return
            engine.search(model, lower, budget, maxEdits, farPruner(), visitor)
            return
        }
        engine.search(model, lower, budget, maxEdits, pruner, visitor)
    }

    /** Fautes permises au moteur TRIE : [maxDistance] s'il borne la recherche, sinon deux, ou trois sur un mot long ([threeEdits]). */
    private fun trieMaxEdits(maxDistance: Int, threeEdits: Boolean): Int = when {
        maxDistance < 2 -> maxDistance
        threeEdits -> THREE_EDITS
        else -> 2
    }

    /** Vrai si le meilleur mot seul de [contest] est à une faute probable au plus. */
    private fun hasCheapSingle(contest: CandidateContest): Boolean =
        contest.best != null && contest.bestDistance <= 1 && contest.bestCost <= PLAUSIBLE_SLIP_COST

    /**
     * Coupe des branches (plan : fréquence maximale du sous-arbre) : un mot qui ne peut entrer parmi les deux premiers du concours
     * ([contest], ou [far] pour trois fautes tant que [contest] est vide) ne change rien à la décision. Pas avec des habitudes, dont
     * les poids ne sont pas bornés de la même façon (l'appelant n'en demande pas).
     */
    private fun triePruner(hasContext: Boolean, contest: CandidateContest, far: CandidateContest): TrieSearch.Pruner {
        val contextBound = if (hasContext) confidence.contextWeight * NgramModel.MAX_BONUS else 0.0
        return TrieSearch.Pruner { maxLogFrequency, minCost, minEdits ->
            val bound = CandidateScore.FREQUENCY * maxLogFrequency - CandidateScore.COST * minCost + CandidateScore.SWAP + contextBound
            if (minEdits >= THREE_EDITS) contest.best == null && far.couldPlace(minEdits, bound) else contest.couldPlace(minEdits, bound)
        }
    }

    /**
     * Parcours à trois fautes de [trieCandidates] (voir [searchNearFirst]), qui ne donne que des mots à trois fautes : le premier
     * parcours a trouvé tous ceux à deux fautes ou moins, aucun. Juste avant, [pruner] cherche les coupures ([splits], cherchées de
     * toute façon ensuite). Deux mots connus collés tels quels ([isExactGlue]) : aucun mot à trois fautes. Sinon, avec la coupe des
     * branches ([prunes]) : tant que [far] est vide, rien n'est coupé (un premier mot à trois fautes change les coupures permises,
     * [isPlausibleSplit], `alone`) ; ensuite, un mot qui ne peut entrer parmi les deux premiers de [rivals] (mots à trois fautes et
     * coupures permises) ne change rien au concours final, où ils se retrouvent tous.
     */
    @Suppress("LongParameterList")
    private inner class FarSearch(
        private val engine: TrieSearch,
        private val model: TouchModel,
        private val lower: String,
        private val splitBudget: Double,
        private val context: String?,
        private val prunes: Boolean,
        private val far: CandidateContest,
        private val rivals: CandidateContest,
    ) {
        var splits: List<ScoredSplit>? = null
            private set

        fun pruner(): TrieSearch.Pruner? {
            val found = scoredSplits(engine, model, lower, splitBudget, context).also { splits = it }
            if (found.any { isExactGlue(it.split, lower) }) return NOTHING_MATTERS
            if (!prunes) return null
            for (scored in found) if (isPlausibleSplit(scored.split, alone = false)) scored.offerTo(rivals)
            val contextBound = if (context != null) confidence.contextWeight * NgramModel.MAX_BONUS else 0.0
            return TrieSearch.Pruner { maxLogFrequency, minCost, _ ->
                val bound = CandidateScore.FREQUENCY * maxLogFrequency - CandidateScore.COST * minCost + CandidateScore.SWAP + contextBound
                far.best == null || rivals.couldPlace(THREE_EDITS, bound)
            }
        }
    }

    /** Petit arbre des mots personnels ([personal]) absents des listes, le temps d'un appel ; null s'il n'y en a pas. */
    private fun ownWordsSearch(personal: Map<String, String>): TrieSearch? {
        val ownWords = personal.keys.filter { it !in frequencies }
        if (ownWords.isEmpty()) return null
        return TrieSearch(
            WordTrie.build(ownWords, LongArray(ownWords.size) { personalFrequency }, keepsLetter),
            keepsLetter,
            accentPolicy.missingAccentCost,
            search.removedAccentCost,
        )
    }

    /**
     * Vrai si [split] lit [lower] comme deux mots d'au moins [MIN_GLUED_PART] lettres tapés sans faute, l'espace oubliée
     * (« faireaussi ») ou ratée sur une lettre voisine de la barre (« fairenaussi »). Un mot seul à trois fautes n'est alors pas
     * cherché (étape 6 : c'était les deux tiers du temps d'un mot collé, pour ne rien trouver le plus souvent). Banc : espace
     * oubliée + 0,7 à + 5,3 points selon la langue, espace ratée + 0,2 à + 1,6 ; un ou deux mots inconnus sur 300 coupés à tort ;
     * mots longs à trois fautes - 0,33 en français, anglais et finnois. Mots de 3 lettres ou moins exclus : « jesuisnla » et des
     * mots longs à trois fautes s'y perdaient.
     */
    private fun isExactGlue(split: TrieSearch.Split, lower: String): Boolean {
        if (split.elided || split.parts.size != 2 || split.text.length - lower.length !in 0..1) return false
        return split.parts.all { it.edits == 0 && it.word.length >= MIN_GLUED_PART }
    }

    /** Une lecture en plusieurs mots et son score au concours. */
    private class ScoredSplit(val split: TrieSearch.Split, val score: Double) {
        fun offerTo(contest: CandidateContest) = contest.offer(split.text, split.edits, score, split.cost.roundToInt(), false)
    }

    /**
     * Lectures de [lower] en plusieurs mots (voir [TrieSearch.splits]), pour le même concours que les mots seuls. Score : somme des
     * ln(1 + fréquence) des mots, moins ln(total) par mot ajouté (probabilité de la suite contre celle d'un mot), moins le coût, plus
     * le contexte (mot précédent -> premier mot, puis chaque mot -> le suivant). Une élision (« l' ») ne compte pas comme un mot.
     */
    private fun scoredSplits(
        engine: TrieSearch,
        model: TouchModel,
        lower: String,
        budget: Double,
        context: String?,
    ): List<ScoredSplit> {
        val commonFrequency = commonWordFrequency
        val splits = engine.splits(
            model,
            lower,
            search,
            proximity,
            budget,
            totalFrequency,
            isCommon = { (frequencies[it] ?: 0L) >= commonFrequency },
            isExcluded = { it in dominatedByAccented },
        )
        if (splits.isEmpty()) return emptyList()
        val logTotal = ln(1.0 + totalFrequency)
        val weight = confidence.contextWeight
        return splits.map { split ->
            // Une élision (« l' ») ne compte pas comme un mot : elle forme un seul mot avec le suivant (« l'école »).
            val counted = if (split.elided) split.parts.drop(1) else split.parts
            val words = counted.map { it.word }.toMutableList()
            if (split.elided) words[0] = split.parts[0].word + split.joiners[0] + words[0]
            var score = counted.sumOf { CandidateScore.FREQUENCY * ln(1.0 + it.frequency) } - (counted.size - 1) * logTotal -
                CandidateScore.COST * split.cost
            if (weight > 0.0) {
                if (context != null) score += weight * ngrams.bonus(context, words.first())
                for (i in 1 until words.size) score += weight * ngrams.bonus(words[i - 1], words[i])
            }
            ScoredSplit(split, score)
        }
    }

    /** Met au concours [contest] les coupures [splits] permises ([isPlausibleSplit]). */
    private fun offerSplits(splits: List<ScoredSplit>, contest: CandidateContest) {
        // Sans mot seul au concours, une coupure que les bigrammes ne soutiennent pas reste permise (mots courants quand même).
        val alone = contest.best == null && search.unsupportedSplitsWhenAlone
        for (scored in splits) if (isPlausibleSplit(scored.split, alone)) scored.offerTo(contest)
    }

    /**
     * Étape 3 : garde-fous d'une coupure. Élision : mêmes règles que [elisionRestoration] (langue qui élide, assez de lettres après une
     * lettre élidée, « c' » devant e seulement, mot assez fréquent). Mots : chaque mot de deux lettres ou plus assez courant
     * ([SearchSettings.splitPartMinShare]) et, quand la langue a des bigrammes, chaque mot de gauche connu d'eux et une suite attendue
     * ([SearchSettings.splitMinBonus]). [alone] : aucun mot seul au concours ([SearchSettings.unsupportedSplitsWhenAlone]) ; une coupure
     * en mots tapés sans faute passe alors sans bigramme.
     */
    private fun isPlausibleSplit(split: TrieSearch.Split, alone: Boolean): Boolean {
        val words = if (split.elided) split.parts.drop(1) else split.parts
        if (split.elided && !isPlausibleElision(split.parts[0].word, words[0])) return false
        // Mots courts (« au », « si », « ce ») : courants ; mots plus longs : pas trop rares.
        val minFrequency = (personalFrequency - 1L) / search.splitPartMinShare
        if (words.any { it.frequency < if (it.word.length <= SHORT_SPLIT_PART) commonWordFrequency else minFrequency }) return false
        val minBonus = search.splitMinBonus ?: return true
        if (confidence.contextWeight <= 0.0 || ngrams === NgramModel.EMPTY) return true
        val texts = words.map { it.word }.toMutableList()
        if (split.elided) texts[0] = split.parts[0].word + "'" + texts[0]
        // Sans mot seul au concours, une suite que les bigrammes ne soutiennent pas : seulement des mots tapés sans faute.
        if (alone && words.all { it.edits == 0 }) return true
        // Bigrammes connus : chaque mot de gauche doit être connu du modèle, et la suite attendue.
        return (1 until texts.size).all { i ->
            ngrams.contextCount(texts[i - 1]) > 0 && ngrams.bonus(texts[i - 1], texts[i]) >= minBonus
        }
    }

    /** Vrai si « [elision]' [word] » suit les règles de [elisionRestoration]. */
    private fun isPlausibleElision(elision: String, hit: TrieSearch.Hit): Boolean {
        val word = hit.word
        if (!confidence.restoresElisions || word.length < 2) return false
        if (elision.length == 1 && word.length < confidence.singleLetterElisionMinRest) return false
        if (confidence.cElisionOnlyBeforeE && elision == "c" && word.first() !in "eéèêë") return false
        return hit.frequency >= ELIDED_WORD_MIN_FREQUENCY
    }

    // Suggestions de la bande : voir DictionarySuggestions (audit 2.1, étape 10). Sans état : une instance paresseuse suffit.
    private val suggestions by lazy(LazyThreadSafetyMode.NONE) { DictionarySuggestions(this) }

    /** Story 1.17 : mots proposés pour le mot en cours de frappe [typed] (au plus [limit]) ; voir [DictionarySuggestions]. */
    fun suggestionsFor(
        typed: String,
        limit: Int = SUGGESTION_LIMIT,
        personalWords: Collection<String> = emptyList(),
        habits: HabitContext? = null,
        previousWord: String? = null,
    ): List<String> = suggestions.suggestionsFor(typed, limit, personalWords, habits, previousWord)

    /** Story 1.17 : contenu des [SUGGESTION_LIMIT] emplacements de mots de la bande (null = vide). */
    fun suggestionSlotsFor(
        typed: String,
        personalWords: Collection<String> = emptyList(),
        habits: HabitContext? = null,
        participle: ParticipleFix? = null,
        previousWord: String? = null,
        touches: TypedTouches? = null,
    ): List<WordSuggestion?> = suggestions.suggestionSlotsFor(typed, personalWords, habits, participle, previousWord, touches)

    /** Emplacements quand le curseur est posé sur un mot déjà écrit ([typed]) ; voir [DictionarySuggestions]. */
    fun placementSlotsFor(
        typed: String,
        personalWords: Collection<String> = emptyList(),
        previousForm: String? = null,
        habits: HabitContext? = null,
        participle: ParticipleFix? = null,
        previousWord: String? = null,
    ): List<WordSuggestion?> = suggestions.placementSlotsFor(typed, personalWords, previousForm, habits, participle, previousWord)

    /** Au plus [limit] alternatives pour le mot entier [typed] ; voir [DictionarySuggestions]. */
    fun alternativesFor(
        typed: String,
        limit: Int,
        personalWords: Collection<String> = emptyList(),
        exclude: Set<String> = emptySet(),
    ): List<String> = suggestions.alternativesFor(typed, limit, personalWords, exclude)

    /** Vrai si [stem] commence par une voyelle (accentuée ou non) ou un h : seuls ces mots s'élident. */
    internal fun canFollowElision(stem: String): Boolean = stem.firstOrNull()?.lowercaseChar()?.let {
        it in "aeiouyhàâäéèêëîïôöùûüœæ"
    } == true

    /**
     * Vrai si [lower] (minuscules) est un mot personnel collé à une élision (« l'Taipo », « qu'Adrien »,
     * soit le mot personnel après la dernière apostrophe) ou suivi du possessif anglais (« Taipo's »).
     */
    private fun isPersonalWithApostrophe(lower: String, personal: Map<String, String>): Boolean {
        val last = lower.lastIndexOf('\'')
        if (last < 0) return false
        val after = lower.substring(last + 1)
        if (after.length >= MIN_WORD_LENGTH_FOR_CORRECTION && after in personal) return true
        val first = lower.indexOf('\'')
        return lower.substring(first + 1) == "s" && lower.substring(0, first) in personal
    }

    /** Résultat de [apostropheCorrection] : [value] null = mot à laisser tel quel. */
    private class ApostropheResult(val value: String?)

    /**
     * Traitement d'un mot qui contient une apostrophe et n'est pas dans les listes. Renvoie null si le
     * mot n'a pas cette forme (la recherche normale s'applique), sinon un [ApostropheResult] :
     * - élision française (« t'inscrire ») : seul le mot qui suit l'apostrophe est corrigé
     *   (« t'inscrir » -> « t'inscrire ») ; valeur null si ce mot est correct ;
     * - possessif/clitique anglais (« today's ») dont la base est un mot connu : valeur null.
     */
    private fun apostropheCorrection(
        word: String,
        lower: String,
        maxDistance: Int,
        personalWords: Collection<String>,
    ): ApostropheResult? {
        val apostrophe = lower.indexOf('\'')
        // Apostrophe tapée à la place d'une lettre voisine (« da's » -> « dans »).
        apostropheSlip(word, lower)?.let { return ApostropheResult(it) }
        // Apostrophe initiale (néerlandais « 's avonds », « 't », anglais « 'em ») : forme voulue, jamais corrigée.
        if (apostrophe == 0) return ApostropheResult(null)
        // Apostrophe finale après un mot connu : possessif d'un pluriel (« teachers' », « days' ») ou élision finale italienne (« po' »).
        if (apostrophe == lower.length - 1 && apostrophe > 1) {
            val head = lower.substring(0, apostrophe)
            if (head in frequencies || isInflectedForm(head)) return ApostropheResult(null)
        }
        if (apostrophe <= 0 || apostrophe >= lower.length - 1) return null
        val head = lower.substring(0, apostrophe)
        val tail = lower.substring(apostrophe + 1)
        if (head in APOSTROPHE_ELISIONS) {
            // Le reste du mot est examiné seul : correct (listes, forme régulière, mot personnel) ou corrigé.
            val stem = word.substring(apostrophe + 1)
            // Journal de frappe (23/12/2026) : « c'esr » restait tel quel ; après « c' », seul un mot en « e » est possible (« c'est »).
            val corrected = correctionFor(stem, maxDistance, personalWords)
                ?: elidedNeighbour(head, tail)?.let { applyOriginalCasing(stem, it) }
                ?: return ApostropheResult(null)
            return ApostropheResult(word.substring(0, apostrophe + 1) + corrected)
        }
        if (tail in ENGLISH_CLITICS && (head in frequencies || isInflectedForm(head))) return ApostropheResult(null)
        return null
    }

    /** Après « c' », mot inconnu à une faute de saisie d'un mot en « e » assez courant (« c'esr » -> « c'est »). */
    private fun elidedNeighbour(head: String, tail: String): String? {
        if (head != "c" || !confidence.cElisionOnlyBeforeE || !proximity.hasGeometry) return null
        if (tail in frequencies || isInflectedForm(tail)) return null
        return bestNeighbour(tail, nameFrequency, null) { it.first() in "eéèê" }
    }

    /**
     * Mot élidé (« t'inquiète », « lorsqu'un ») dont [lower] est l'écriture sans apostrophe (et éventuellement sans
     * accent), ou null. Seul un mot absent des listes arrive ici. Le reste du mot doit commencer par une voyelle ou un
     * h, être un mot connu (ou une forme régulière, ou se retrouver en rétablissant ses accents) et assez courant ;
     * après une seule lettre élidée, il doit compter au moins 3 lettres (« tai », « lon » sont trop ambigus).
     */
    private fun elisionRestoration(lower: String): String? {
        if (!confidence.restoresElisions) return null
        for (prefix in ELISION_PREFIXES) {
            if (!lower.startsWith(prefix) || lower.length == prefix.length) continue
            val rest = lower.substring(prefix.length)
            val minRest = if (prefix.length == 1) confidence.singleLetterElisionMinRest else 2
            if (rest.length < minRest || !canFollowElision(rest)) continue
            val word = elidedWord(rest) ?: continue
            if (!canFollowElision(word)) continue
            // « c' » ne s'élide que devant « ce » ou « ça » : « c'est », « c'était », « c'en » (« cait » n'est pas « c'ait »).
            if (confidence.cElisionOnlyBeforeE && prefix == "c" && word.first() !in "eéèêë") continue
            return "$prefix'$word"
        }
        return null
    }

    /** Le mot à placer après l'élision pour le reste [rest] tapé (accents rétablis si besoin), ou null s'il n'est pas assez sûr. */
    private fun elidedWord(rest: String): String? {
        if (rest in frequencies) {
            val word = dominatedByAccented[rest] ?: rest
            return if (frequencies.getValue(word) >= ELIDED_WORD_MIN_FREQUENCY) word else null
        }
        if (isInflectedForm(rest)) return rest
        val restored = accentRestoration(rest)?.word ?: return null
        // Une forme fléchie rétablie (« olés » pour « olé ») n'a pas de fréquence propre : trop incertaine pour une élision
        // (getValue la faisait planter : trouvé par le banc d'autocorrection, phase 0).
        return if ((frequencies[restored] ?: 0L) >= ELIDED_WORD_MIN_FREQUENCY) restored else null
    }

    /**
     * Formes accentuées du mot [lower] tel que tapé (« corrige » -> « corrigé », « ou » -> « où », « la » -> « là »),
     * les plus fréquentes d'abord, au plus [MAX_ACCENT_VARIANTS]. Proposées avant les complétions : un mot complet sans
     * accent est souvent un accent oublié.
     */
    internal fun accentVariants(lower: String): List<String> {
        val variants = accentedByFolded[foldAccents(lower)] ?: return emptyList()
        // Plus fréquent d'abord ; une forme très rare face à la plus courante est un débris du corpus (« lã », « oû »).
        val sorted = variants.sortedByDescending { frequencies.getValue(it) }
        val top = frequencies.getValue(sorted[0])
        return sorted.asSequence()
            .filter { it != lower && frequencies.getValue(it) * MIN_VARIANT_SHARE_DIVISOR >= top }
            .take(MAX_ACCENT_VARIANTS)
            .toList()
    }

    /** Forme enregistrée d'un mot personnel qui ne diffère de [word] que par les accents, ou null. */
    private fun personalAccentRestoration(word: String, lower: String, personal: Map<String, String>): String? {
        val folded = foldAccents(lower)
        var found: String? = null
        for ((key, stored) in personal) {
            if (key == lower || foldAccents(key) != folded) continue
            if (found != null) return null // plusieurs formes possibles : ambiguïté
            found = stored
        }
        return found?.let { personalDisplay(word, it) }
    }

    /** Mot personnel tel qu'affiché : casse enregistrée si elle est particulière, sinon casse tapée. */
    internal fun personalDisplay(typed: String, stored: String): String =
        if (stored != stored.lowercase()) stored else applyOriginalCasing(typed, stored)

    /**
     * Indices des candidats ([candidateWords]) dans l'ordre alphabétique (ordre de [String.compareTo]) : les mots qui commencent
     * par un même début y forment une plage contiguë, trouvée par dichotomie ([firstSortedAtLeast]). Avant cet index,
     * [topCompletions] parcourait tous les candidats à chaque lettre tapée (~0,6 ms sur PC quelle que soit la longueur du début,
     * 16 à 32 ms mesurés sur Pixel 9 en build debug). Construit à la première demande, ou au préchargement ([warmSuggestionIndex]).
     */
    private val sortedCandidates: IntArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        candidateWords.indices.sortedWith { a, b -> candidateWords[a].compareTo(candidateWords[b]) }.toIntArray()
    }

    /** Construit l'index des complétions s'il ne l'est pas encore (préchargement, hors du thread principal). */
    fun warmSuggestionIndex() {
        sortedCandidates
    }

    /** Première position de [sortedCandidates] dont le mot est >= [prefix] (taille de l'index s'il n'y en a pas). */
    private fun firstSortedAtLeast(prefix: String): Int {
        val sorted = sortedCandidates
        var low = 0
        var high = sorted.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (candidateWords[sorted[middle]] < prefix) low = middle + 1 else high = middle
        }
        return low
    }

    /**
     * Les [count] mots du dictionnaire qui commencent par [prefix] (minuscules) et sont plus longs
     * que lui : fréquence décroissante, puis longueur croissante, puis ordre alphabétique.
     * Insertion bornée : pas de tri des quelques milliers de mots qui commencent par une lettre.
     */
    internal fun topCompletions(prefix: String, count: Int): List<String> {
        // Marge de 2 pour absorber les doublons avec les mots personnels déjà proposés.
        val capacity = count + 2
        val bestWords = arrayOfNulls<String>(capacity)
        val bestFrequencies = LongArray(capacity)
        var size = 0

        fun ranksBefore(word: String, frequency: Long, otherWord: String, otherFrequency: Long): Boolean = when {
            frequency != otherFrequency -> frequency > otherFrequency
            word.length != otherWord.length -> word.length < otherWord.length
            else -> word < otherWord
        }

        // Seuls les candidats qui commencent par [prefix] sont parcourus : une plage contiguë de l'index trié (le classement
        // ne dépend pas de l'ordre de parcours : fréquence, longueur puis ordre alphabétique départagent tout).
        val sorted = sortedCandidates
        var at = firstSortedAtLeast(prefix)
        while (at < sorted.size) {
            val i = sorted[at++]
            val word = candidateWords[i]
            if (!word.startsWith(prefix)) break
            if (word.length <= prefix.length) continue
            val frequency = candidateFrequencies[i]
            if (size == capacity && !ranksBefore(word, frequency, bestWords[size - 1]!!, bestFrequencies[size - 1])) continue

            var position = if (size < capacity) size else size - 1
            while (position > 0 && ranksBefore(word, frequency, bestWords[position - 1]!!, bestFrequencies[position - 1])) {
                bestWords[position] = bestWords[position - 1]
                bestFrequencies[position] = bestFrequencies[position - 1]
                position--
            }
            bestWords[position] = word
            bestFrequencies[position] = frequency
            if (size < capacity) size++
        }
        return List(size) { bestWords[it]!! }
    }

    /**
     * Les [count] meilleures complétions de [prefix] après [previousWord] (rapport Taipo / Gboard du 03/12/2026) : parmi les
     * [CONTEXT_COMPLETION_POOL] plus fréquentes, classées par ln(fréquence) + ce que les bigrammes livrés disent du mot après
     * [previousWord] (voir [NgramModel.bonus], même échelle), soit ln P(mot | mot précédent) à une constante près. « J'ai ap » propose
     * « appris » avant « après ». Sans mot précédent connu des bigrammes : [topCompletions], inchangé.
     */
    internal fun contextualCompletions(prefix: String, count: Int, previousWord: String?): List<String> {
        val context = previousWord?.lowercase()?.takeIf { ngrams.contextCount(it) > 0 } ?: return topCompletions(prefix, count)
        val pool = topCompletions(prefix, maxOf(count, CONTEXT_COMPLETION_POOL))
        if (pool.size <= 1) return pool.take(count)
        return pool
            .map { it to ln(frequencies.getValue(it).toDouble()) + ngrams.bonus(context, it) }
            .sortedByDescending { it.second }
            .take(count)
            .map { it.first }
    }

    /**
     * Mots qui suivent le plus souvent [previousWord] d'après les bigrammes livrés (rapport Taipo / Gboard du 03/12/2026) : prédiction
     * du mot suivant sans aucune habitude apprise (Gboard en propose même en navigation privée). Seuls les
     * [PREDICTION_POOL] mots les plus fréquents sont examinés (le modèle ne garde pas les mots, seulement leurs empreintes) ; un mot
     * doit suivre [previousWord] au moins [PREDICTION_MIN_PAIRS] fois. Classés par nombre de paires (P(mot | mot précédent)).
     * Vide si [previousWord] est inconnu des bigrammes.
     */
    fun predictionsAfter(previousWord: String, count: Int = SUGGESTION_LIMIT): List<String> {
        val context = previousWord.lowercase()
        if (count <= 0 || ngrams.contextCount(context) == 0) return emptyList()
        // Appelé à chaque espace : les derniers contextes sont gardés (quelques milliers de recherches chacun).
        val key = "$count $context"
        synchronized(predictionCache) { predictionCache[key] }?.let { return it }
        val result = computePredictions(context, count)
        synchronized(predictionCache) { predictionCache[key] = result }
        return result
    }

    private val predictionCache = object : LinkedHashMap<String, List<String>>(PREDICTION_CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean = size > PREDICTION_CACHE_SIZE
    }

    private fun computePredictions(context: String, count: Int): List<String> {
        val best = ArrayList<Pair<String, Int>>(count + 1)
        for (word in frequentWords) {
            val pairs = ngrams.pairCount(context, word)
            if (pairs < PREDICTION_MIN_PAIRS || (best.size == count && pairs <= best[count - 1].second)) continue
            var position = best.size
            while (position > 0 && pairs > best[position - 1].second) position--
            best.add(position, word to pairs)
            if (best.size > count) best.removeAt(count)
        }
        return best.map { it.first }
    }

    /** Les [PREDICTION_POOL] mots proposables les plus fréquents (pour [predictionsAfter]), calculés une fois. */
    private val frequentWords: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        candidateWords.indices
            .filter { candidateWords[it] !in dominatedByAccented }
            .sortedByDescending { candidateFrequencies[it] }
            .take(PREDICTION_POOL)
            .map { candidateWords[it] }
    }

    /**
     * Point 5 de docs/autocorrection-roadmap.md : complétions tolérantes à UNE faute dans le début tapé (« aujoudr » -> « aujourd'hui »,
     * « ordona » -> « ordinateur »), les plus fréquentes d'abord, au plus [count]. Seuls les mots dont un début est à exactement une
     * erreur (touche remplacée, oubliée, ajoutée ou inversion) de [prefix] y figurent : ceux qui commencent par [prefix] sont déjà
     * dans [topCompletions]. Rien pour un début de moins de [FUZZY_MIN_PREFIX] lettres (trop de mots à une erreur près).
     */
    internal fun fuzzyCompletions(prefix: String, count: Int): List<String> {
        val n = prefix.length
        if (n < FUZZY_MIN_PREFIX || count <= 0) return emptyList()
        val bestWords = ArrayList<String>(count + 1)
        val bestFrequencies = ArrayList<Long>(count + 1)
        // Lignes de la distance d'édition (avec inversion) entre [prefix] et le début du mot, réutilisées d'un mot à l'autre.
        var before = IntArray(n + 1)
        var previous = IntArray(n + 1)
        var current = IntArray(n + 1)
        // Pré-filtre : à une erreur près, au plus une lettre du début tapé manque au mot (même idée que [searchCandidates]).
        val typedMask = letterMask(prefix)
        val heads = candidateHeads
        for (i in candidateWords.indices) {
            if ((typedMask and candidateMasks[i].inv()).countOneBits() > 1) continue
            val frequency = candidateFrequencies[i]
            if (bestWords.size == count && frequency <= bestFrequencies[count - 1]) continue
            if (!mayStartWithin1(heads[i], prefix)) continue
            val word = candidateWords[i]
            if (word.length < n || word.startsWith(prefix)) continue
            // Début du mot à une erreur de [prefix] : la ligne j = n - 1, n ou n + 1 lettres du mot doit atteindre 1 en colonne n.
            for (k in 0..n) previous[k] = k
            var found = false
            var j = 1
            val lastRow = minOf(word.length, n + 1)
            while (j <= lastRow) {
                current[0] = j
                var rowMin = j
                val c = word[j - 1]
                for (k in 1..n) {
                    val cost = if (prefix[k - 1] == c) 0 else 1
                    var value = minOf(previous[k] + 1, current[k - 1] + 1, previous[k - 1] + cost)
                    if (j > 1 && k > 1 && prefix[k - 1] == word[j - 2] && prefix[k - 2] == c) value = minOf(value, before[k - 2] + 1)
                    current[k] = value
                    if (value < rowMin) rowMin = value
                }
                if (j >= n - 1 && current[n] <= 1) {
                    found = true
                    break
                }
                if (rowMin > 1) break
                val recycled = before
                before = previous
                previous = current
                current = recycled
                j++
            }
            if (!found || word in dominatedByAccented) continue
            var position = bestWords.size
            while (position > 0 && frequency > bestFrequencies[position - 1]) position--
            bestWords.add(position, word)
            bestFrequencies.add(position, frequency)
            if (bestWords.size > count) {
                bestWords.removeAt(count)
                bestFrequencies.removeAt(count)
            }
        }
        return bestWords
    }

    /**
     * Condition nécessaire pour qu'un début de [word] soit à une erreur au plus de [prefix] (deux lettres au moins chacun) : sans
     * erreur sur la première lettre, elles sont égales ; sinon, remplacée, la deuxième est commune ; oubliée ou inversée, le mot
     * commence par la deuxième tapée ; ajoutée, sa deuxième lettre est la première tapée. Évite la plupart des calculs de
     * [fuzzyCompletions] (étape 6 du plan du 18/12/2026), sur les deux lettres rangées dans [head] ([candidateHeads]) : pas de
     * lecture du mot lui-même.
     */
    private fun mayStartWithin1(head: Int, prefix: String): Boolean {
        val w0 = (head ushr Char.SIZE_BITS).toChar()
        val w1 = (head and HEAD_LETTER_MASK).toChar()
        return w0 == prefix[0] || w0 == prefix[1] || w1 == prefix[1] || w1 == prefix[0]
    }

    /** Forme accentuée trouvée pour une forme tapée. */
    private class Restoration(val word: String)

    /**
     * Forme accentuée de [lower] : un mot connu qui n'en diffère que par les accents, ou une forme
     * régulière d'un tel mot (« durees » -> « durées »). Null s'il n'y en a pas, ou si plusieurs
     * formes sont à égalité de fréquence (ambiguïté). Une forme fléchie hérite d'une fréquence
     * réduite : à égalité de lettres, le mot du dictionnaire prime.
     */
    private fun accentRestoration(lower: String, previousWord: String? = null): Restoration? {
        val folded = foldAccents(lower)
        var best: String? = null
        var bestFrequency = -1L
        var tie = false

        fun offer(candidate: String, frequency: Long) {
            if (candidate == lower) return
            when {
                frequency > bestFrequency -> {
                    best = candidate
                    bestFrequency = frequency
                    tie = false
                }
                frequency == bestFrequency && candidate != best -> tie = true
            }
        }

        // Les accents déjà tapés sont gardés : « grösser » -> « größer », pas « großer » (plus fréquent, mais sans le « ö » tapé).
        // Si aucune forme ne les contient tous, toutes restent possibles (accent mal placé).
        val direct = (accentedByFolded[folded].orEmpty() + accentedByTranslit[lower].orEmpty())
        val keepingTyped = direct.filter { keepsTypedAccents(lower, it) }
        (keepingTyped.ifEmpty { direct }).forEach { offer(it, frequencies.getValue(it)) }
        for (rule in inflections.rules) {
            val base = rule.baseOf(folded) ?: continue
            accentedByFolded[base]?.forEach { accentedBase ->
                val form = rule.formOf(accentedBase) ?: return@forEach
                offer(form, frequencies.getValue(accentedBase) / INFLECTED_FREQUENCY_DIVISOR)
            }
        }
        val result = best ?: return null
        // Journal de frappe (23/12/2026) : le mot précédent choisit la forme (« je ne declare » : « déclare », pas « déclaré », plus
        // fréquent seul).
        contextAccentForm(previousWord, direct.filter { frequencies.getValue(it) >= accentTargetMinFrequency }, result)?.let { return Restoration(it) }
        return if (tie) null else Restoration(result)
    }

    /**
     * Forme parmi [forms] que le mot précédent attend nettement plus que [current] (au moins [CONTEXT_ACCENT_MIN_PAIRS] fois vue après
     * lui et [CONTEXT_ACCENT_DOMINANCE] fois plus que [current]) ; null sinon, ou sans bigrammes.
     */
    private fun contextAccentForm(previousWord: String?, forms: Collection<String>, current: String): String? {
        if (previousWord == null || confidence.contextWeight <= 0.0 || ngrams.contextCount(previousWord) == 0) return null
        val previous = previousWord.lowercase()
        val currentPairs = ngrams.pairCount(previous, current)
        val best = forms.filter { it != current }.maxByOrNull { ngrams.pairCount(previous, it) } ?: return null
        val pairs = ngrams.pairCount(previous, best)
        return best.takeIf { pairs >= CONTEXT_ACCENT_MIN_PAIRS && pairs >= (currentPairs + 1L) * CONTEXT_ACCENT_DOMINANCE }
    }

    /**
     * Mot juste sans accent que le mot précédent attend avec un accent (journal de frappe du 23/12/2026 : « dessin anime » -> « dessin
     * animé », « en prive » -> « en privé ») : voir [contextAccentForm]. Les accents déjà tapés sont gardés.
     */
    private fun contextAccentRestoration(lower: String, previousWord: String?): String? {
        // Seulement vers une forme plus courante que le mot tapé : « A cause » restait « A causé » (« a causé » est une paire fréquente).
        val typedFrequency = frequencies.getValue(lower)
        val forms = accentedByFolded[foldAccents(lower)]?.filter {
            keepsTypedAccents(lower, it) && frequencies.getValue(it) >= maxOf(accentTargetMinFrequency, typedFrequency + 1L)
        }
        if (forms.isNullOrEmpty()) return null
        return contextAccentForm(previousWord, forms, lower)
    }

    /** Vrai si [candidate] contient au moins autant de fois chaque lettre accentuée de [typed] (« größer » pour « grösser », pas « großer »). */
    private fun keepsTypedAccents(typed: String, candidate: String): Boolean {
        for (c in typed) {
            if (c in 'a'..'z') continue
            if (candidate.count { it == c } < typed.count { it == c }) return false
        }
        return true
    }

    /** Vrai si [lower] est une forme régulière (voir [InflectionRules]) d'un mot du dictionnaire. */
    private fun isInflectedForm(lower: String): Boolean = inflections.rules.any { rule ->
        // Une base qui est une faute du corpus (« duree ») ne valide pas sa forme fléchie (« durees »).
        rule.baseOf(lower)?.let {
            it in frequencies &&
                it !in dominatedByAccented &&
                frequencies.getValue(it) >= inflections.minBaseFrequency &&
                !isUndoubledConsonant(it, rule)
        } == true
    }

    /**
     * Allemand, proposition seulement (jamais appliquée d'office) : « Haus » + « tür » -> « Haustür ». Vrai composé si les deux mots sont des
     * noms de la liste de noms (voir [properNameForm]) et si leur réunion, avec une liaison de [CompoundRules.links] au besoin
     * (« Arbeit » + « zimmer » -> « Arbeitszimmer »), est un mot des listes ou un composé valide. Parmi plusieurs liaisons valides, la plus
     * fréquente l'emporte. Le composé est un nom : majuscule initiale, le second mot passe en minuscules. Null : rien à proposer.
     *
     * Limite : la liste de noms contient aussi des prénoms, « Herr Thomas » peut donc être proposé en « Herrthomas » si les deux sont connus.
     */
    fun compoundMergeFor(first: String, second: String): String? {
        val rules = inflections.compounds ?: return null
        if (first.length < MIN_MERGE_PART_LENGTH || second.length < MIN_MERGE_PART_LENGTH) return null
        if (!first.all { it.isLetter() } || !second.all { it.isLetter() }) return null
        val firstLower = first.lowercase()
        val secondLower = second.lowercase()
        if (firstLower !in exactNames || secondLower !in exactNames) return null
        var best: String? = null
        var bestFrequency = -1L
        for (link in rules.links) {
            val merged = firstLower + link + secondLower
            val frequency = frequencies[merged] ?: 0L
            val known = frequency >= nameFrequency && merged !in dominatedByAccented
            if (!known && !isCompoundForm(merged)) continue
            if (frequency > bestFrequency) {
                bestFrequency = frequency
                best = first.replaceFirstChar { it.uppercaseChar() } + link + secondLower
            }
        }
        return best
    }

    /**
     * Vrai si [lower] est un composé valide (voir [CompoundRules]) : au moins deux parties connues, et aucun mot fréquent à une faute de
     * frappe (« krankenhauss » se découpe en « krankenhaus » + « s », mais reste une faute de « krankenhaus »). Un mot à chiffre ou apostrophe
     * n'est jamais un composé.
     */
    private fun isCompoundForm(lower: String): Boolean {
        val rules = inflections.compounds ?: return false
        if (lower.length < 2 * rules.minPartLength || !lower.all { it.isLetter() }) return false
        // Un mot des listes qui n'en diffère que par les accents, l'umlaut ou ß l'emporte sur le découpage : « grosszügig » est « großzügig »
        // oublié, pas « gross » + « zügig » ; « gewissermassen » est « gewissermaßen ».
        if (accentedByFolded[foldAccents(lower)]?.any { it != lower } == true || accentedByTranslit.containsKey(lower)) return false
        if (!splitsIntoKnownParts(lower, rules)) return false
        return searchCandidates(lower, 1, emptyMap(), null).best == null
    }

    /** Découpe [lower] en parties connues d'au moins [CompoundRules.minPartLength] lettres, reliées par une liaison de [CompoundRules.links]. */
    private fun splitsIntoKnownParts(lower: String, rules: CompoundRules): Boolean {
        val length = lower.length
        val minPart = rules.minPartLength
        // startsHere[i] : le début de [lower] jusqu'à i est découpé et une partie peut commencer en i.
        val startsHere = BooleanArray(length + 1)
        startsHere[0] = true
        for (start in 0 until length) {
            if (!startsHere[start]) continue
            for (end in start + minPart..length) {
                val part = lower.substring(start, end)
                if ((frequencies[part] ?: 0L) < nameFrequency || part in dominatedByAccented) continue
                if (end == length) {
                    if (start > 0) return true
                    continue
                }
                for (link in rules.links) {
                    val next = end + link.length
                    if (next <= length - minPart && lower.startsWith(link, end)) startsHere[next] = true
                }
            }
        }
        return false
    }

    /** « occur » + « ed » : la forme juste double le r (« occurred », connue) ; « occured » est une faute. Voir [InflectionRules.checksDoubledConsonant]. */
    private fun isUndoubledConsonant(base: String, rule: InflectionRule): Boolean {
        if (!inflections.checksDoubledConsonant || rule.baseEnding.isNotEmpty() || (rule.suffix != "ed" && rule.suffix != "ing")) return false
        if (base.length < 3) return false
        val last = base.last()
        if (last in "aeiouwxy" || base[base.length - 2] !in "aeiou" || base[base.length - 3] in "aeiou") return false
        return (base + last + rule.suffix) in frequencies
    }

    /**
     * Chiffre tapé à la place d'une lettre (« 3crire » pour « écrire » : le doigt a visé la rangée du dessus). Cas
     * volontairement étroit, car un mot avec chiffre est en général un code ou un numéro : un seul chiffre, au moins
     * 4 caractères, le reste en lettres, et le chiffre remplacé par une lettre dont la touche est voisine. Corrigé
     * seulement si un seul mot du dictionnaire sort de ce remplacement (ou si l'un est nettement plus fréquent).
     */
    private fun digitSlipCorrection(word: String): String? {
        if (!proximity.isEnabled || word.length < DIGIT_SLIP_MIN_LENGTH) return null
        if (word.count { it.isDigit() } != 1 || !word.all { it.isLetterOrDigit() }) return null
        val digitIndex = word.indexOfFirst { it.isDigit() }
        val letters = word.filterIndexed { i, _ -> i != digitIndex }
        if (letters.length > 1 && letters.all { it.isUpperCase() }) return null
        val lower = word.lowercase()
        val matches = proximity.neighborsOf(word[digitIndex]).filter { it.isLetter() }
            .map { lower.replaceRange(digitIndex, digitIndex + 1, it.toString()) }
            .filter { it in frequencies }
            .sortedByDescending { frequencies.getValue(it) }
        val best = matches.firstOrNull() ?: return null
        if (matches.size > 1 && frequencies.getValue(best) == frequencies.getValue(matches[1])) return null
        return applyOriginalCasing(word, best)
    }

    companion object {
        private const val MIN_WORD_LENGTH_FOR_CORRECTION = 2

        /** Part de la fréquence du mot le plus courant au-delà de laquelle un mot est courant (voir [commonWordFrequency]). */
        private const val PERSONAL_ACCENT_COMMON_SHARE = 1_000L

        /** Un accent choisi par le contexte mène à un mot au moins 3 fois plus fréquent que le seuil des candidats ([accentTargetMinFrequency]). */
        private const val ACCENT_TARGET_MIN_SHARE = 3L

        /** [dominatingNeighbour] : mots de la liste examinés (moins fréquents que ce seuil), longueur minimale, écart, coût de saisie. */
        private const val RARE_KNOWN_MAX_FREQUENCY = 1_000L
        private const val MIN_DOMINATED_LENGTH = 3
        private const val NEIGHBOUR_DOMINANCE = 10_000L
        private const val NEIGHBOUR_MAX_COST = 2
        private const val NEIGHBOUR_LENGTH_CHANGE = 1.0

        /** [spaceSlipJoin] : longueur minimale du second morceau, et fréquence du mot recollé (en multiple du seuil des candidats). */
        private const val MIN_JOINED_PART = 2
        private const val JOINED_MIN_SHARE = 10L

        /** [apostropheSlip] : devant un clitique anglais (« da's »), le mot obtenu doit être 100 fois plus courant que le début. */
        private const val APOSTROPHE_SLIP_DOMINANCE = 100L

        /** [contextAccentForm] : paires vues au minimum, et écart avec la forme tapée. */
        private const val CONTEXT_ACCENT_MIN_PAIRS = 5L
        private const val CONTEXT_ACCENT_DOMINANCE = 10L

        /** Un mot anglais courant n'est corrigé que vers un mot de la langue au moins 2 fois plus fréquent (« timer » reste, « time » ne l'est guère plus). */
        private const val FOREIGN_WORD_DOMINANCE = 2L
        private const val FOREIGN_ACCENT_SHARE = 3L

        /** Fautes au plus pour qu'un mot personnel passe devant tout autre candidat ([CandidateScore.PERSONAL]). */
        private const val PERSONAL_BONUS_MAX_EDITS = 1

        // Journal de frappe du 29/12/2026 : faute sur un mot rare démentie par le mot précédent ([contextualNeighbour]).
        private const val CONTEXT_NEIGHBOUR_DOMINANCE = 100L
        private const val CONTEXT_NEIGHBOUR_MIN_PAIRS = 20
        private const val CONTEXT_NEIGHBOUR_PAIR_SHARE = 20

        // Faute apprise comme un mot ([learnedWordUsage]) : à une faute d'un mot 1 000 fois plus fréquent que le seuil des mots
        // proposables (« est », « mais »), il faut six usages au lieu de deux.
        private const val SLIP_TARGET_SHARE = 1_000L
        private const val LEARNED_SLIP_USAGE = 6

        // Lecture plus courante que le gagnant de la recherche ([dominantReading]).
        private const val ELIDED_READING_DOMINANCE = 10L
        private const val STRAY_LETTER_DOMINANCE = 1_000L
        private const val MIN_STRAY_LENGTH = 4

        private const val DIGIT_SLIP_MIN_LENGTH = 4

        /** Partie de coupure courte (« au », « si », « des ») : elle doit être un mot courant ([commonWordFrequency]). */
        private const val SHORT_SPLIT_PART = 3

        /** Élisions françaises (partie avant l'apostrophe, minuscules) : « l'ami », « qu'il », « jusqu'à ». */
        private val ELISIONS = setOf(
            "l", "d", "j", "t", "m", "s", "n", "c", "qu", "jusqu", "lorsqu", "puisqu", "quoiqu", "quelqu", "presqu",
        )

        /**
         * Élisions italiennes (« un'altra », « dell'acqua », « all'inizio », « quest'anno ») : le corpus italien les
         * sépare (« dell' » + « acqua »), donc le mot collé n'est jamais dans la liste ; comme en français, seul le
         * mot qui suit l'apostrophe est examiné. Non utilisées pour restituer une apostrophe oubliée
         * ([ELISION_PREFIXES]) : « un » ou « all » en tête de mot y feraient trop de faux positifs en français.
         */
        private val ITALIAN_ELISIONS = setOf(
            "un", "dell", "all", "nell", "dall", "sull", "quest", "quell", "com", "anch", "sant", "bell",
        )

        /** Élisions dont le mot collé à l'apostrophe est examiné seul : françaises et italiennes. */
        internal val APOSTROPHE_ELISIONS = ELISIONS + ITALIAN_ELISIONS

        /** Élisions classées de la plus longue à la plus courte (« lorsqu » avant « qu », « qu » avant « c »). */
        private val ELISION_PREFIXES = ELISIONS.sortedByDescending { it.length }

        /** Terminaisons anglaises après l'apostrophe : « today's », « they're », « we'll ». */
        private val ENGLISH_CLITICS = setOf("s", "t", "re", "ve", "ll", "d", "m")

        /** Story 1.17 : nombre d'emplacements de mots de la bande de suggestions. */
        const val SUGGESTION_LIMIT = 3

        /** Complétions examinées par [contextualCompletions] avant d'être reclassées par le mot précédent. */
        internal const val CONTEXT_COMPLETION_POOL = 40

        /** Mots les plus fréquents examinés par [predictionsAfter]. */
        internal const val PREDICTION_POOL = 3_000

        /**
         * Paires vues au moins ce nombre de fois pour qu'un mot soit prédit (une seule : bruit du corpus). Réglé sur le banc français
         * (03/12/2026) : 2 paires et 3 000 mots devinent 4,0 % des mots de 6 lettres et plus (3,8 % avec 3 paires) et 31 % de tous les
         * mots, en 0,8 ms par appel sur un Mac ; 10 000 mots n'apportent que 0,9 point pour un coût triplé.
         */
        internal const val PREDICTION_MIN_PAIRS = 2

        /** Contextes dont les prédictions sont gardées en mémoire. */
        private const val PREDICTION_CACHE_SIZE = 64
        private val WARM_UP_LENGTHS = 6..10
        private const val MIN_GLUED_PART = 4

        /** Coupe toutes les branches : aucun mot cherché. */
        private val NOTHING_MATTERS = TrieSearch.Pruner { _, _, _ -> false }
        private const val WARM_UP_PREFIX = 3

        /** Longueur minimale du début tapé pour proposer des complétions malgré une faute ([fuzzyCompletions]). */
        private const val FUZZY_MIN_PREFIX = 4
        private const val HEAD_LETTER_MASK = 0xFFFF

        /** Pénalité d'une erreur d'édition dans le score unique quand la proximité des touches est inconnue (voir [searchCandidates]). */
        private const val NO_PROXIMITY_EDIT_PENALTY = 40.0

        /** Une contraction écrite sans apostrophe est corrigée si la contraction est au moins 100 fois plus fréquente. */
        private const val CONTRACTION_DOMINANCE = 100L

        /** Fréquence minimale du mot placé après une élision rétablie (« t'inquiète » : « inquiète » 44 000). */
        private const val ELIDED_WORD_MIN_FREQUENCY = 500L

        /** Une forme accentuée proposée en tête doit valoir au moins 1/20 de la plus fréquente des formes accentuées. */
        private const val MIN_VARIANT_SHARE_DIVISOR = 20L

        /** Longueur minimale du mot pour lui chercher des voisins (« la », « ou » seraient noyés de mots courants). */
        internal const val MIN_WORD_LENGTH_FOR_NEIGHBORS = 3

        /** Un voisin proposé doit valoir au moins 1/20 de la fréquence du mot tapé (il ne doit pas être bien plus rare). */
        internal const val NEIGHBOR_MIN_SHARE_DIVISOR = 20L

        /** Coût maximal de [KeyProximity.editCost] d'une faute « plausible » (touche voisine, lettre oubliée ou effleurée, inversion). */
        internal const val PLAUSIBLE_SLIP_COST = 2
        private const val THREE_EDITS = 3

        /** Coût d'un accent oublié ou mal mis dans une faute à plusieurs erreurs : moitié d'une touche voisine (voir [accentAwareCost]). */
        private const val ACCENT_SLIP_COST = 1

        /** Nombre maximal de formes accentuées proposées en tête de la bande de suggestions. */
        private const val MAX_ACCENT_VARIANTS = 2

        /** Une forme fléchie retrouvée par les règles compte pour 1/4 de la fréquence de son mot de base. */
        private const val INFLECTED_FREQUENCY_DIVISOR = 4L

        /** Distance d'édition maximale selon la longueur du mot tapé : 1 pour 4 lettres ou moins. */
        /** Une partie plus courte qu'un mot (« Bus », « Tür ») reste possible dans une proposition de composé ; moins, non. */
        private const val MIN_MERGE_PART_LENGTH = 3

        private fun maxDistanceForLength(length: Int): Int = if (length <= 4) 1 else Int.MAX_VALUE

        /**
         * Dictionnaire avec fréquences (mot -> nombre d'occurrences). Les mots sont mis en
         * minuscules ; si deux formes ne diffèrent que par la casse, la plus fréquente est gardée.
         * [candidateMinFrequency] : seuls les mots au moins aussi fréquents peuvent être proposés comme
         * correction ou complétion ; tous les mots de [entries] restent valides (jamais corrigés).
         * [proximity] : proximité des touches du clavier, pour départager les candidats à distance égale.
         * [letterPrefilter] : pré-filtre par les lettres de la recherche par distance d'édition (résultat identique,
         * beaucoup plus rapide) ; désactivable uniquement pour mesurer ou comparer.
         * [properNames] : prénoms et noms propres courants avec leur majuscule (voir [properNameForm]).
         * [confidence] : décision de déclenchement (phase 3, voir [CorrectionConfidence]) ; par défaut, le comportement
         * d'avant la phase 3 (seule une égalité stricte bloque la correction).
         * [search] : moteur de recherche des candidats (étape 2 du plan du 18/12/2026, voir [SearchSettings]).
         */
        @Suppress("LongParameterList")
        fun withFrequencies(
            entries: Map<String, Long>,
            inflections: InflectionRules = InflectionRules.NONE,
            candidateMinFrequency: Long = 0L,
            proximity: KeyProximity = KeyProximity.NONE,
            letterPrefilter: Boolean = true,
            properNames: Collection<String> = emptyList(),
            confidence: CorrectionConfidence = CorrectionConfidence.NONE,
            accentPolicy: AccentPolicy = AccentPolicy.FRENCH,
            ngrams: NgramModel = NgramModel.EMPTY,
            search: SearchSettings = SearchSettings.LEGACY,
            foreignWords: Map<String, Long> = emptyMap(),
        ): Dictionary {
            // Liste déjà en minuscules (cas des listes de l'application) : pas de copie, ce qui évite de
            // doubler la mémoire avec une liste complète de plusieurs centaines de milliers de mots.
            if (entries.keys.all {
                    it == it.lowercase()
                }
            ) {
                return Dictionary(
                    entries, inflections, candidateMinFrequency, proximity, letterPrefilter, properNames, confidence, accentPolicy, ngrams, search,
                    foreignWords,
                )
            }
            val merged = HashMap<String, Long>(entries.size)
            entries.forEach { (word, count) ->
                val key = word.lowercase()
                val previous = merged[key]
                if (previous == null || count > previous) merged[key] = count
            }
            return Dictionary(
                merged, inflections, candidateMinFrequency, proximity, letterPrefilter, properNames, confidence, accentPolicy, ngrams, search,
                foreignWords,
            )
        }

        // Relais vers EditDistance et WordForms (audit 2.1, étape 6) : l'API de Dictionary reste celle d'avant.
        fun levenshtein(a: String, b: String): Int = EditDistance.levenshtein(a, b)

        fun damerauLevenshtein(a: String, b: String): Int = EditDistance.damerauLevenshtein(a, b)

        internal fun damerauLevenshteinBounded(a: String, b: String, maxDistance: Int): Int =
            EditDistance.damerauLevenshteinBounded(a, b, maxDistance)

        internal fun isAdjacentSwap(a: String, b: String): Boolean = EditDistance.isAdjacentSwap(a, b)

        internal fun letterMask(word: String): Long = EditDistance.letterMask(word)

        fun foldAccents(word: String): String = WordForms.foldAccents(word)

        fun parseFrequencyLines(lines: Sequence<String>, minFrequency: Long = 0L): Map<String, Long> =
            WordForms.parseFrequencyLines(lines, minFrequency)

        /** Lecture rapide d'un fichier de fréquences entier (voir [WordForms.parseFrequencyBytes]). */
        fun parseFrequencyBytes(bytes: ByteArray, minFrequency: Long = 0L, expectedEntries: Int = 0): Map<String, Long> =
            WordForms.parseFrequencyBytes(bytes, minFrequency, expectedEntries)

        fun applyOriginalCasing(original: String, correction: String): String =
            WordForms.applyOriginalCasing(original, correction)
    }
}
