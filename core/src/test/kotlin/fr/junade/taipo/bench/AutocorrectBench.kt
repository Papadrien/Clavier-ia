package fr.junade.taipo.bench

import fr.junade.taipo.KeyboardLanguage
import fr.junade.taipo.dictionary.AccentPolicy
import fr.junade.taipo.dictionary.Autocorrection
import fr.junade.taipo.dictionary.ContextualCorrection
import fr.junade.taipo.dictionary.CorrectionConfidence
import fr.junade.taipo.dictionary.Dictionary
import fr.junade.taipo.dictionary.FrenchContextCorrector
import fr.junade.taipo.dictionary.InflectionRule
import fr.junade.taipo.dictionary.InflectionRules
import fr.junade.taipo.dictionary.KeyProximity
import fr.junade.taipo.dictionary.NgramModel
import fr.junade.taipo.dictionary.TypedTouches
import fr.junade.taipo.dictionary.search.SearchEngine
import fr.junade.taipo.dictionary.search.SearchSettings
import fr.junade.taipo.suggestion.WordText
import java.io.File
import java.util.Random

/**
 * Banc de mesure de l'autocorrection française (phase 0 de la refonte de l'autocorrecteur, 30/10/2026).
 *
 * Il charge le vrai dictionnaire (`dictionaries/fr.txt`, mêmes seuils que `DictionaryLoader`) et mesure, de façon
 * reproductible (graine fixe) :
 *  - **fautes de frappe** tirées au hasard (touche voisine, lettre oubliée, doublée, ajoutée, inversion, accent oublié,
 *    apostrophe oubliée) : bien corrigées / non corrigées / mal corrigées ;
 *  - **fausses corrections** : mots justes que le moteur change à tort (le pire défaut d'un clavier) ;
 *  - **phrases justes** (`tools/autocorrect-bench/sentences-ok.txt`) : aucune ne doit changer ;
 *  - **cas de contexte** (`tools/autocorrect-bench/context-cases.tsv`) : phrase fautive -> phrase attendue, frappée mot par mot
 *    comme au clavier (correction du dictionnaire puis correction de contexte français, dans l'ordre de l'application) ;
 *  - **temps** de `correctionFor` (relatif : cette machine n'est pas un Pixel).
 *
 * Logique pure, sans JUnit : lancé par `main` (voir docs/autocorrection-bench.md) ou par `AutocorrectBaselineTest`.
 * Habitudes et dictionnaire personnel sont volontairement absents : on mesure le moteur général.
 */
object AutocorrectBench {

    private const val SEED = 20_261_030L
    private const val SAMPLES_PER_KIND = 1_000
    private const val VALID_SAMPLES = 5_000
    private const val MIN_FREQUENCY = 5L

    /** Frappe simulée (voir [touchMeasures]) : mots fautifs par jeu, écart-type des appuis et hauteur d'une rangée (largeurs de touche). */
    private const val TOUCH_SAMPLES = 2_000
    private const val TOUCH_NOISE = 0.25
    private const val TOUCH_ROW_HEIGHT = 1.25f

    /**
     * Frappe en marchant (étape 1 du plan du 18/12/2026, docs/autocorrection-bench.md) : écart-type des appuis 1,6 fois celui de
     * [TOUCH_NOISE]. Sert à `marche.frappe.*` et à pondérer les touches voisines ratées de `marche.deux.*` et `accentfaute.deux.*`.
     */
    private const val WALK_NOISE = TOUCH_NOISE * 1.6

    /**
     * Lettres dont la touche touche la barre d'espace, pour chaque disposition du banc, avec leur poids (voir [spaceSlipsOf]).
     * Déclarée avant les dispositions : l'objet initialise ses propriétés dans l'ordre du texte.
     */
    private val SPACE_SLIPS = java.util.IdentityHashMap<KeyProximity, Map<Char, Double>>()

    /** Proximité des rangées de lettres [rows] (le moteur ne change pas), et lettres voisines de l'espace de cette disposition. */
    private fun layout(rows: List<List<KeyProximity.KeyBox>>): KeyProximity =
        KeyProximity.fromRows(rows).also { SPACE_SLIPS[it] = spaceSlipsOf(rows) }

    /**
     * Lettres de la rangée du bas qui touchent la barre d'espace, lues dans la géométrie (jamais une liste fixe) : on ajoute sous
     * [rows] la rangée du bas de Taipo (`KeyboardLayout.punctuationRowWith` : ?123 1,4 ; virgule ; emoji ; espace 4,06, plus l'unité
     * de trop des rangées de 11 touches ; point ; Entrée 1,54), et `KeyProximity.isNextToSpace` dit quelles lettres touchent
     * l'espace. Poids : la largeur de touche au-dessus de la barre (entre 0,25 pour une touche qui ne fait que l'effleurer et 1).
     * AZERTY : c v b n (1), x (0,25). QWERTY : c v b (1), n (0,96), x et m (0,25). La virgule n'est pas voisine de l'espace (l'emoji
     * les sépare) et elle coupe déjà le mot : elle n'est pas tirée.
     */
    private fun spaceSlipsOf(rows: List<List<KeyProximity.KeyBox>>): Map<Char, Double> {
        val width = rows.maxOf { row -> row.sumOf { it.weight.toDouble() } }
        val extra = (width - 10.0).toFloat().coerceAtLeast(0f)
        val bottom = listOf(
            KeyProximity.KeyBox(null, 1.4f),
            KeyProximity.KeyBox(',', 1f),
            KeyProximity.KeyBox(null, 1f),
            KeyProximity.KeyBox(KeyProximity.SPACE, 4.06f + extra),
            KeyProximity.KeyBox('.', 1f),
            KeyProximity.KeyBox(null, 1.54f),
        )
        val withSpace = KeyProximity.fromRows(rows + listOf(bottom))
        val spaceStart = 3.4
        val spaceEnd = spaceStart + 4.06 + extra
        val lettersRow = rows.last()
        val rowTotal = lettersRow.sumOf { it.weight.toDouble() }
        val result = LinkedHashMap<Char, Double>()
        var x = 0.0
        for (key in lettersRow) {
            val start = x
            val end = x + key.weight * width / rowTotal
            x = end
            val c = key.char ?: continue
            if (!c.isLetter() || !withSpace.isNextToSpace(c)) continue
            result[c] = (minOf(end, spaceEnd) - maxOf(start, spaceStart)).coerceIn(0.25, 1.0)
        }
        return result
    }

    /** Proximité des touches AZERTY de Taipo (mêmes rangées et mêmes poids que KeyboardLayout et PruneDictionaryTypos). */
    private val AZERTY: KeyProximity = run {
        fun row(letters: String) = letters.map { KeyProximity.KeyBox(it, 1f) }
        layout(
            listOf(
                row("azertyuiop"),
                row("qsdfghjklm"),
                listOf(KeyProximity.KeyBox(null, 1.4f)) + row("wxcvbn") +
                    listOf(KeyProximity.KeyBox('\'', 1f), KeyProximity.KeyBox(null, 1.6f)),
            ),
        )
    }

    /**
     * Ce qui change d'une langue à l'autre dans le banc : dictionnaire, seuils, clavier, décision de déclenchement, correction
     * de contexte et jeux de phrases. [FRENCH] est le profil historique (la référence `baseline.txt` du français).
     */
    class Profile(
        val language: KeyboardLanguage,
        val proximity: KeyProximity,
        val inflections: InflectionRules,
        /** Fréquence minimale pour être proposé (`DictionaryLoader.candidateMinFrequency`). */
        val candidateMinFrequency: Long,
        val confidence: CorrectionConfidence,
        /** Correction de contexte appliquée après celle du dictionnaire : texte corrigé, ou null. */
        val context: (text: String, frequencyOf: (String) -> Long) -> String?,
        val sentencesPath: String,
        val casesPath: String,
        val baselinePath: String,
        /** Politique des oublis d'accent (`DictionaryLoader.accentPolicyOf`). */
        val accentPolicy: AccentPolicy = AccentPolicy.FRENCH,
    ) {
        val code: String get() = language.tag
    }

    private val QWERTY: KeyProximity = run {
        fun row(letters: String) = letters.map { KeyProximity.KeyBox(it, 1f) }
        layout(
            listOf(
                row("qwertyuiop"),
                listOf(KeyProximity.KeyBox(null, 0.5f)) + row("asdfghjkl") + listOf(KeyProximity.KeyBox(null, 0.5f)),
                listOf(KeyProximity.KeyBox(null, 1.5f)) + row("zxcvbnm") + listOf(KeyProximity.KeyBox(null, 1.5f)),
            ),
        )
    }

    val FRENCH = Profile(
        KeyboardLanguage.FR, AZERTY, InflectionRules.FRENCH, 100L, CorrectionConfidence.STANDARD,
        { text, f -> FrenchContextCorrector.correct(text, textMayBeTruncated = false, allowRetro = true, frequencyOf = f) },
        "tools/autocorrect-bench/sentences-ok.txt", "tools/autocorrect-bench/context-cases.tsv", "tools/autocorrect-bench/baseline.txt",
    )

    /** QWERTY espagnol : la touche Ñ ferme la rangée du milieu (10 lettres, sans marge). */
    private val QWERTY_N: KeyProximity = run {
        fun row(letters: String) = letters.map { KeyProximity.KeyBox(it, 1f) }
        layout(
            listOf(
                row("qwertyuiop"),
                row("asdfghjklñ"),
                listOf(KeyProximity.KeyBox(null, 1.5f)) + row("zxcvbnm") + listOf(KeyProximity.KeyBox(null, 1.5f)),
            ),
        )
    }

    /**
     * Espagnol : QWERTY avec Ñ, seuil de proposition de `DictionaryLoader`, valeurs de départ de `CorrectionConfidence.SPANISH`
     * (non mesurées), contexte de `SpanishConfusions` et politique d'accents de l'espagnol.
     */
    val SPANISH = Profile(
        KeyboardLanguage.ES, QWERTY_N, InflectionRules.SPANISH, 142L, CorrectionConfidence.SPANISH,
        { text, f -> ContextualCorrection.correctWithoutHabits(KeyboardLanguage.ES, text, textMayBeTruncated = false, allowRetro = true, frequencyOf = f) },
        "tools/autocorrect-bench/es/sentences-ok.txt", "tools/autocorrect-bench/es/context-cases.tsv", "tools/autocorrect-bench/es/baseline.txt",
        AccentPolicy.SPANISH,
    )

    /** Anglais : clavier QWERTY, seuil de proposition de `DictionaryLoader`, décision et contexte de l'anglais. */
    val ENGLISH = Profile(
        KeyboardLanguage.EN, QWERTY, InflectionRules.ENGLISH, 149L, CorrectionConfidence.ENGLISH,
        { text, f -> ContextualCorrection.correctWithoutHabits(KeyboardLanguage.EN, text, textMayBeTruncated = false, allowRetro = true, frequencyOf = f) },
        "tools/autocorrect-bench/en/sentences-ok.txt", "tools/autocorrect-bench/en/context-cases.tsv", "tools/autocorrect-bench/en/baseline.txt",
    )

    /** L'anglais tel qu'avant ce travail (aucune décision de déclenchement, aucun contexte) : pour comparer. Aucune référence écrite. */
    val ENGLISH_LEGACY = Profile(
        KeyboardLanguage.EN, QWERTY, InflectionRules.ENGLISH, 149L, CorrectionConfidence.NONE, { _, _ -> null },
        ENGLISH.sentencesPath, ENGLISH.casesPath, "tools/autocorrect-bench/en/baseline-legacy.txt",
    )

    /** QWERTZ allemand : Y et Z échangés par rapport au QWERTY ; les umlauts (ä, ö, ü) et ß sont en appui long, hors de la grille. */
    private val QWERTZ: KeyProximity = run {
        fun row(letters: String) = letters.map { KeyProximity.KeyBox(it, 1f) }
        layout(
            listOf(
                row("qwertzuiop"),
                listOf(KeyProximity.KeyBox(null, 0.5f)) + row("asdfghjkl") + listOf(KeyProximity.KeyBox(null, 0.5f)),
                listOf(KeyProximity.KeyBox(null, 1.5f)) + row("yxcvbnm") + listOf(KeyProximity.KeyBox(null, 1.5f)),
            ),
        )
    }

    /**
     * Allemand, **état d'avant tout calibrage** (phase 0 du plan du 06/11/2026) : seuil de proposition de `DictionaryLoader`,
     * aucune décision de déclenchement (`NONE`), politique d'accents d'origine, aucune règle de contexte. Les phases suivantes
     * changent ce profil et se jugent contre la référence que ce profil produit. La proximité est celle d'un QWERTZ simple
     * (les largeurs exactes de `KeyboardLayout` ne sont pas dans le module `core`).
     */
    val GERMAN = Profile(
        KeyboardLanguage.DE, QWERTZ, InflectionRules.GERMAN, 48L, CorrectionConfidence.GERMAN,
        { text, f -> ContextualCorrection.correctWithoutHabits(KeyboardLanguage.DE, text, textMayBeTruncated = false, allowRetro = true, frequencyOf = f) },
        "tools/autocorrect-bench/de/sentences-ok.txt", "tools/autocorrect-bench/de/context-cases.tsv", "tools/autocorrect-bench/de/baseline.txt",
        AccentPolicy.GERMAN,
    )

    // ------------------------------------------------------------------
    // Italien, portugais, néerlandais (07/11/2026) : clavier QWERTY (accents en appui long, hors de la grille).
    // Les profils *_LEGACY gardent le comportement d'avant leur calibrage, pour comparer ; ils n'ont pas de référence.
    // ------------------------------------------------------------------

    private fun italian(confidence: CorrectionConfidence, inflections: InflectionRules, accents: AccentPolicy, contextual: Boolean, baseline: String) = Profile(
        KeyboardLanguage.IT, QWERTY, inflections, 102L, confidence,
        if (contextual) {
            { text, f ->
                ContextualCorrection.correctWithoutHabits(KeyboardLanguage.IT, text, textMayBeTruncated = false, allowRetro = true, frequencyOf = f)
            }
        } else {
            { _, _ -> null }
        },
        "tools/autocorrect-bench/it/sentences-ok.txt", "tools/autocorrect-bench/it/context-cases.tsv", baseline, accents,
    )

    private fun portuguese(
        confidence: CorrectionConfidence,
        inflections: InflectionRules,
        accents: AccentPolicy,
        contextual: Boolean,
        baseline: String,
    ) = Profile(
        KeyboardLanguage.PT, QWERTY, inflections, 91L, confidence,
        if (contextual) {
            { text, f ->
                ContextualCorrection.correctWithoutHabits(KeyboardLanguage.PT, text, textMayBeTruncated = false, allowRetro = true, frequencyOf = f)
            }
        } else {
            { _, _ -> null }
        },
        "tools/autocorrect-bench/pt/sentences-ok.txt", "tools/autocorrect-bench/pt/context-cases.tsv", baseline, accents,
    )

    private fun dutch(confidence: CorrectionConfidence, inflections: InflectionRules, accents: AccentPolicy, contextual: Boolean, baseline: String) = Profile(
        KeyboardLanguage.NL, QWERTY, inflections, 77L, confidence,
        if (contextual) {
            { text, f ->
                ContextualCorrection.correctWithoutHabits(KeyboardLanguage.NL, text, textMayBeTruncated = false, allowRetro = true, frequencyOf = f)
            }
        } else {
            { _, _ -> null }
        },
        "tools/autocorrect-bench/nl/sentences-ok.txt", "tools/autocorrect-bench/nl/context-cases.tsv", baseline, accents,
    )

    val ITALIAN_LEGACY = italian(CorrectionConfidence.NONE, InflectionRules.NONE, AccentPolicy.FRENCH, false, "tools/autocorrect-bench/it/baseline-legacy.txt")
    val PORTUGUESE_LEGACY = portuguese(
        CorrectionConfidence.NONE,
        InflectionRules(listOf(InflectionRule("s"))),
        AccentPolicy.FRENCH,
        false,
        "tools/autocorrect-bench/pt/baseline-legacy.txt",
    )
    val DUTCH_LEGACY = dutch(CorrectionConfidence.NONE, InflectionRules.NONE, AccentPolicy.FRENCH, false, "tools/autocorrect-bench/nl/baseline-legacy.txt")

    val ITALIAN = italian(CorrectionConfidence.ITALIAN, InflectionRules.NONE, AccentPolicy.ITALIAN, true, "tools/autocorrect-bench/it/baseline.txt")
    val PORTUGUESE =
        portuguese(CorrectionConfidence.PORTUGUESE, InflectionRules.PORTUGUESE, AccentPolicy.PORTUGUESE, true, "tools/autocorrect-bench/pt/baseline.txt")
    val DUTCH = dutch(CorrectionConfidence.DUTCH, InflectionRules.DUTCH, AccentPolicy.DUTCH, true, "tools/autocorrect-bench/nl/baseline.txt")

    // ------------------------------------------------------------------
    // Langues ajoutées le 11/11/2026 : aucune règle de contexte ni de flexion, mêmes réglages que dans `DictionaryLoader`.
    // Le paramètre `confidence` sert à comparer des réglages (main --lang=<code> ; voir docs/autocorrection-bench.md).
    // ------------------------------------------------------------------

    /** QWERTY nordique : 11 touches sur les deux premières rangées (å, puis ö ä / æ ø / ø æ), Maj et Effacer de 2 unités. */
    private fun nordic(top: String, middle: String): KeyProximity {
        fun row(letters: String) = letters.map { KeyProximity.KeyBox(it, 1f) }
        return layout(
            listOf(
                row(top),
                row(middle),
                listOf(KeyProximity.KeyBox(null, 2f)) + row("zxcvbnm") + listOf(KeyProximity.KeyBox(null, 2f)),
            ),
        )
    }

    private val QWERTY_SV = nordic("qwertyuiopå", "asdfghjklöä")
    private val QWERTY_DA = nordic("qwertyuiopå", "asdfghjklæø")
    private val QWERTY_NO = nordic("qwertyuiopå", "asdfghjkløæ")

    private fun added(
        language: KeyboardLanguage,
        proximity: KeyProximity,
        candidateMinFrequency: Long,
        accents: AccentPolicy,
        confidence: CorrectionConfidence = CorrectionConfidence.LATIN,
        baseline: String = "tools/autocorrect-bench/${language.tag}/baseline.txt",
    ) = Profile(
        language, proximity, InflectionRules.NONE, candidateMinFrequency, confidence, { _, _ -> null },
        "tools/autocorrect-bench/${language.tag}/sentences-ok.txt", "tools/autocorrect-bench/${language.tag}/context-cases.tsv", baseline,
        accents,
    )

    val POLISH = added(KeyboardLanguage.PL, QWERTY, 219L, AccentPolicy.POLISH)
    val ROMANIAN = added(KeyboardLanguage.RO, QWERTY, 149L, AccentPolicy.ROMANIAN)
    val CZECH = added(KeyboardLanguage.CS, QWERTZ, 194L, AccentPolicy.CZECH)
    val HUNGARIAN = added(KeyboardLanguage.HU, QWERTZ, 213L, AccentPolicy.HUNGARIAN)
    val SWEDISH = added(KeyboardLanguage.SV, QWERTY_SV, 41L, AccentPolicy.NORDIC)
    val DANISH = added(KeyboardLanguage.DA, QWERTY_DA, 28L, AccentPolicy.NORDIC)
    val NORWEGIAN = added(KeyboardLanguage.NB, QWERTY_NO, 18L, AccentPolicy.NORDIC)
    val FINNISH = added(KeyboardLanguage.FI, QWERTY_SV, 134L, AccentPolicy.NORDIC)

    /** Les profils des langues ajoutées, par code (`main --lang=pl`…). */
    val ADDED: Map<String, Profile> =
        listOf(POLISH, ROMANIAN, CZECH, HUNGARIAN, SWEDISH, DANISH, NORWEGIAN, FINNISH).associateBy { it.code }

    /** Le même profil avec un autre réglage de décision, sans référence : pour comparer des réglages. */
    fun withConfidence(base: Profile, confidence: CorrectionConfidence): Profile = Profile(
        base.language, base.proximity, base.inflections, base.candidateMinFrequency, confidence, base.context,
        base.sentencesPath, base.casesPath, base.baselinePath + ".compare", base.accentPolicy,
    )

    /** Le même profil avec la référence du moteur d'origine (`baseline-engine-legacy.txt` à côté de `baseline.txt`). */
    fun withLegacyEngineBaseline(base: Profile): Profile = Profile(
        base.language, base.proximity, base.inflections, base.candidateMinFrequency, base.confidence, base.context,
        base.sentencesPath, base.casesPath, base.baselinePath.removeSuffix(".txt") + "-engine-legacy.txt", base.accentPolicy,
    )

    private var profile: Profile = FRENCH

    /** `-Dbench.dump=<fichier>` : chaque cas des mesures qui l'appellent (mesure, tapé, résultat, attendu), pour comparer deux réglages. */
    private val dumpFile: java.io.PrintWriter? by lazy {
        System.getProperty("bench.dump")?.let { java.io.PrintWriter(File(it).bufferedWriter(Charsets.UTF_8), true) }
    }

    private fun dump(measure: String, typed: String, result: String?, expected: String) {
        dumpFile?.println("$measure\t$typed\t${result ?: "-"}\t$expected")
    }

    /**
     * Moteur de recherche des candidats : le nouveau ([SearchEngine.TRIE]) par défaut depuis l'étape 4 du plan du 18/12/2026, comme
     * l'application ; `baseline.txt` est sa référence, vérifiée par `AutocorrectBaselineTest`. `main --engine=legacy` mesure le moteur
     * d'origine, avec sa propre référence (`baseline-engine-legacy.txt`, jamais vérifiée), le temps qu'il reste dans le code.
     */
    var engine: SearchEngine = SearchEngine.TRIE

    class Report(
        /** Mesures en pour cent (« typos.courants.ok » = 93,4), dans l'ordre d'affichage. */
        val metrics: LinkedHashMap<String, Double>,
        /** Cas de contexte qui échouent : « categorie<TAB>texte tapé ». */
        val failingCases: List<String>,
        /** Phrases justes que le moteur change. */
        val changedSentences: List<String>,
        /** Lignes de détail (exemples d'erreurs), pour la lecture humaine seulement. */
        val details: List<String>,
        /** Temps de correctionFor en microsecondes : p50, p95, p99, max. */
        val timingsMicros: List<Long>,
        val loadMillis: Long,
    ) {
        fun render(): String = buildString {
            appendLine("== Mesures (en %) ==")
            metrics.forEach { (key, value) -> appendLine("%-34s %6.2f".format(key, value)) }
            appendLine()
            appendLine(
                "== Temps de correctionFor (µs, cette machine) : p50=%d p95=%d p99=%d max=%d ; chargement du dictionnaire %d ms ==".format(
                    timingsMicros[0],
                    timingsMicros[1],
                    timingsMicros[2],
                    timingsMicros[3],
                    loadMillis,
                ),
            )
            appendLine()
            appendLine("== Phrases justes changées à tort (${changedSentences.size}) ==")
            changedSentences.forEach { appendLine(it) }
            appendLine()
            appendLine("== Cas de contexte en échec (${failingCases.size}) ==")
            failingCases.forEach { appendLine(it.replace("\t", " | ")) }
            appendLine()
            appendLine("== Détails ==")
            details.forEach { appendLine(it) }
        }
    }

    fun findRoot(start: File): File {
        var dir: File? = start.absoluteFile
        while (dir != null) {
            if (File(dir, "dictionaries/fr.txt").isFile && File(dir, "tools/autocorrect-bench").isDirectory) return dir
            dir = dir.parentFile
        }
        error("Racine du projet introuvable depuis $start (dictionaries/fr.txt et tools/autocorrect-bench attendus)")
    }

    /**
     * Le mot attendu est retrouvé. La majuscule d'un nom (« haus » -> « Haus », « sarah » -> « Sarah ») est voulue, pas une erreur :
     * la liste de noms la pose, et les listes de fréquences sont en minuscules. D'abord réservé à l'allemand ; étendu à toutes les
     * langues le 16/11/2026, quand les listes de noms ont reçu pays, villes et prénoms (tools/enrich_modern_usage.py).
     */
    private fun sameWord(result: String?, word: String): Boolean = result != null && (result == word || result.lowercase() == word)

    /** Le dictionnaire du banc pour [profile] (mesure des temps, [LatencyBench]). */
    fun dictionaryFor(root: File, profile: Profile): Dictionary {
        this.profile = profile
        return loadDictionary(root)
    }

    fun loadDictionary(root: File, without: Set<String> = emptySet()): Dictionary {
        val frequencies = File(root, "dictionaries/${profile.code}.txt").bufferedReader(Charsets.UTF_8).useLines { lines ->
            Dictionary.parseFrequencyLines(lines, MIN_FREQUENCY)
        }
        val names = File(root, "dictionaries/names/${profile.code}.txt").takeIf { it.isFile }?.readLines(Charsets.UTF_8)
            ?.map { it.trim() }?.filter { it.isNotEmpty() && !it.startsWith("#") }.orEmpty()
        // [without] : mots retirés des listes (mesure des mots justes inconnus du dictionnaire, voir [unknownWordMeasures]).
        val entries = if (without.isEmpty()) frequencies else frequencies.filterKeys { it !in without }
        return Dictionary.withFrequencies(
            entries,
            profile.inflections,
            profile.candidateMinFrequency,
            profile.proximity,
            properNames = names,
            confidence = profile.confidence, // la même décision que la langue de l'application (DictionaryLoader)
            accentPolicy = profile.accentPolicy,
            ngrams = loadNgrams(root),
            search = tuned(SearchSettings.forLanguage(profile.language, engine, SPACE_SLIPS[profile.proximity]?.keys)),
            foreignWords = if (profile.code == "en") emptyMap() else loadEnglishWords(root),
        )
    }

    /** Mots anglais courants gardés dans les autres langues (`app/src/main/assets/dictionaries/english-words.txt`), comme l'application. */
    fun loadEnglishWords(root: File): Map<String, Long> {
        val file = File(root, "app/src/main/assets/dictionaries/english-words.txt").takeIf { it.isFile } ?: return emptyMap()
        return file.bufferedReader(Charsets.UTF_8).useLines { Dictionary.parseFrequencyLines(it, 0L) }
    }

    /**
     * Réglage du moteur TRIE pour l'étape 3 (comparer des valeurs sans recompiler) : propriétés système `trie.spaceSlip`,
     * `trie.forgotten`, `trie.partShare`, `trie.minBonus` (« none » : aucune exigence), `trie.removedAccent`, `trie.elision`.
     */
    private fun tuned(base: SearchSettings): SearchSettings {
        fun number(name: String) = System.getProperty("trie.$name")?.toDoubleOrNull()
        return base.copy(
            spaceSlipCost = number("spaceSlip") ?: base.spaceSlipCost,
            forgottenSpaceCost = number("forgotten") ?: base.forgottenSpaceCost,
            splitPartMinShare = number("partShare")?.toLong() ?: base.splitPartMinShare,
            splitMinBonus = if (System.getProperty("trie.minBonus") == "none") null else number("minBonus") ?: base.splitMinBonus,
            removedAccentCost = number("removedAccent") ?: base.removedAccentCost,
            elisionCost = number("elision") ?: base.elisionCost,
            unsupportedSplitsWhenAlone = System.getProperty("trie.alone")?.toBoolean() ?: base.unsupportedSplitsWhenAlone,
            shortTwoEditsMaxCost = number("shortTwo")?.toInt() ?: base.shortTwoEditsMaxCost,
            shortTwoEditsMinMargin = number("shortTwoMargin") ?: base.shortTwoEditsMinMargin,
        )
    }

    /** Bigrammes de la langue (`dictionaries/bigrams/<code>.txt`, voir tools/build_ngrams.py) ; vide s'il n'y en a pas. */
    fun loadNgrams(root: File): NgramModel {
        val file = File(root, "dictionaries/bigrams/${profile.code}.txt").takeIf { it.isFile } ?: return NgramModel.EMPTY
        return NgramModel.parseBytes(file.readBytes())
    }

    fun run(root: File, profile: Profile = FRENCH): Report {
        this.profile = profile
        val started = System.nanoTime()
        val dictionary = loadDictionary(root)
        val loadMillis = (System.nanoTime() - started) / 1_000_000
        val frequencies = File(root, "dictionaries/${profile.code}.txt").bufferedReader(Charsets.UTF_8).useLines { lines ->
            Dictionary.parseFrequencyLines(lines, profile.candidateMinFrequency)
        }
        val metrics = LinkedHashMap<String, Double>()
        val details = ArrayList<String>()
        val timings = ArrayList<Long>()

        typoMeasures(dictionary, frequencies, metrics, details, timings)
        validWordMeasures(dictionary, frequencies, metrics, details)
        longWordMeasures(dictionary, frequencies, metrics, details)
        accentTypoMeasures(dictionary, frequencies, metrics, details)
        unknownWordMeasures(root, frequencies, metrics, details)
        rareValidWordMeasures(root, dictionary, metrics, details)
        val changedSentences = sentenceMeasures(root, dictionary, metrics)
        val failingCases = contextMeasures(root, dictionary, metrics, details)
        heldoutMeasures(root, dictionary, frequencies, metrics, details)
        touchMeasures(dictionary, frequencies, metrics, details)
        // Frappe en marchant, étape 1 du plan du 18/12/2026 : mesures seules, le moteur ne change pas.
        walkingTwoFaultMeasures(dictionary, frequencies, metrics, details)
        touchMeasures(dictionary, frequencies, metrics, details, TouchRun("marche.frappe", WALK_NOISE, 70))
        accentTwoTypoMeasures(dictionary, frequencies, metrics, details)
        spaceSlipMeasures(root, dictionary, metrics, details)
        val failingWalkingCases = walkingCaseMeasures(root, dictionary, metrics, details)

        timings.sort()
        fun percentile(p: Double) = if (timings.isEmpty()) 0L else timings[minOf(timings.size - 1, (timings.size * p).toInt())]
        val timingList = listOf(percentile(0.50), percentile(0.95), percentile(0.99), timings.lastOrNull() ?: 0L)
        return Report(metrics, failingCases + failingWalkingCases, changedSentences, details, timingList, loadMillis)
    }

    // ------------------------------------------------------------------
    // Fautes de frappe tirées au hasard
    // ------------------------------------------------------------------

    private enum class Kind(val label: String) {
        NEIGHBOR("voisine"),
        OMISSION("oubli"),
        DOUBLE("doublon"),
        SWAP("inversion"),
        INSERT("ajout"),
        ACCENT("accent"),
        APOSTROPHE("apostrophe"),

        /** Allemand seulement : « ss » tapé pour « ß » (Straße -> Strasse). */
        ESZETT("ss-pour-eszett"),

        /** Allemand seulement : « ae / oe / ue » tapé pour « ä / ö / ü » (für -> fuer). */
        TRANSLIT("ae-oe-ue"),
    }

    /** Types de fautes propres à l'allemand : ignorés pour les autres langues, dont les références ne changent donc pas. */
    private val GERMAN_ONLY = setOf(Kind.ESZETT, Kind.TRANSLIT)

    private fun typoMeasures(
        dictionary: Dictionary,
        frequencies: Map<String, Long>,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
        timings: MutableList<Long>,
    ) {
        val plain = frequencies.keys.filter { w -> w.length >= 4 && w.all { it.isLetter() } }.sorted()
        val accented = plain.filter { Dictionary.foldAccents(it) != it }
        val eszett = plain.filter { 'ß' in it }
        val umlauts = plain.filter { w -> w.any { it in "äöü" } }
        val contractions = frequencies.keys.filter { '\'' in it && it.length >= 4 && it.count { c -> c == '\'' } == 1 }.sorted()
        for (weighted in listOf(true, false)) {
            val setName = if (weighted) "courants" else "varies"
            val random = Random(SEED + if (weighted) 1 else 2)
            var ok = 0
            var missed = 0
            var wrong = 0
            var onValidWord = 0
            var rescued = 0
            val wrongExamples = ArrayList<String>()
            for (kind in Kind.values()) {
                if (kind in GERMAN_ONLY && profile.language != KeyboardLanguage.DE) continue
                val pool = when (kind) {
                    Kind.ACCENT -> accented
                    Kind.APOSTROPHE -> contractions
                    Kind.ESZETT -> eszett
                    Kind.TRANSLIT -> umlauts
                    else -> plain
                }
                if (pool.isEmpty()) continue // anglais : ni accents ni contractions oubliées sans pool
                val sampler = Sampler(pool, frequencies, weighted, random)
                var kindOk = 0
                var kindTotal = 0
                var attempts = 0
                while (kindTotal < SAMPLES_PER_KIND && attempts++ < SAMPLES_PER_KIND * 20) {
                    val word = sampler.next()
                    val typo = makeTypo(word, kind, random) ?: continue
                    if (typo == word) continue
                    if (dictionary.contains(typo)) {
                        onValidWord++
                        continue
                    }
                    kindTotal++
                    val t0 = System.nanoTime()
                    val result = dictionary.correctionFor(typo)
                    timings += (System.nanoTime() - t0) / 1_000
                    dump("typos.$setName", typo, result, word)
                    if (!sameWord(result, word) && stripShows(dictionary, typo, word, null)) rescued++
                    when {
                        sameWord(result, word) -> {
                            ok++
                            kindOk++
                        }
                        result == null || result == typo -> missed++
                        else -> {
                            wrong++
                            if (wrongExamples.size < 25 ||
                                (kind == Kind.ACCENT && System.getProperty("dbgaccent") != null)
                            ) {
                                wrongExamples +=
                                    "  [$setName/${kind.label}] $typo -> $result (attendu $word)"
                            }
                        }
                    }
                }
                metrics["typos.$setName.${kind.label}.ok"] = percent(kindOk, kindTotal)
            }
            val total = ok + missed + wrong
            metrics["typos.$setName.ok"] = percent(ok, total)
            metrics["typos.$setName.missed"] = percent(missed, total)
            metrics["typos.$setName.wrong"] = percent(wrong, total)
            metrics["typos.$setName.surMotValide"] = percent(onValidWord, total + onValidWord)
            // Rapport Taipo / Gboard du 03/12/2026 : quand la correction échoue, le bon mot est-il au moins dans la bande avant l'espace ?
            metrics["bande.typos.$setName.rattrapage.ok"] = percent(rescued, missed + wrong)
            details += "Fautes tombant sur un mot valide ($setName) : $onValidWord, non comptées dans ok/missed/wrong (le dictionnaire ne peut pas les voir)."
            details += "Exemples de mauvaises corrections ($setName) :"
            details += wrongExamples
        }
    }

    private class Sampler(
        private val pool: List<String>,
        frequencies: Map<String, Long>,
        private val weighted: Boolean,
        private val random: Random,
    ) {
        private val cumulative = LongArray(pool.size)

        init {
            var sum = 0L
            for (i in pool.indices) {
                sum += frequencies.getValue(pool[i])
                cumulative[i] = sum
            }
        }

        fun next(): String {
            if (!weighted) return pool[random.nextInt(pool.size)]
            val target = (random.nextDouble() * cumulative.last()).toLong()
            var lo = 0
            var hi = cumulative.size - 1
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (cumulative[mid] <= target) lo = mid + 1 else hi = mid
            }
            return pool[lo]
        }
    }

    private fun makeTypo(word: String, kind: Kind, random: Random): String? = when (kind) {
        Kind.NEIGHBOR -> {
            val i = random.nextInt(word.length)
            val options = profile.proximity.neighborsOf(word[i]).filter { it.isLetter() }.sorted()
            if (options.isEmpty()) null else word.substring(0, i) + options[random.nextInt(options.size)] + word.substring(i + 1)
        }
        Kind.OMISSION -> {
            val i = 1 + random.nextInt(word.length - 1)
            word.removeRange(i, i + 1)
        }
        Kind.DOUBLE -> {
            val i = random.nextInt(word.length)
            if (i + 1 < word.length && word[i] == word[i + 1]) null else word.substring(0, i + 1) + word[i] + word.substring(i + 1)
        }
        Kind.SWAP -> {
            val i = 1 + random.nextInt(word.length - 2)
            if (word[i] == word[i + 1]) null else word.substring(0, i) + word[i + 1] + word[i] + word.substring(i + 2)
        }
        Kind.INSERT -> {
            val i = random.nextInt(word.length)
            val options = profile.proximity.neighborsOf(word[i]).filter { it.isLetter() }.sorted()
            if (options.isEmpty()) null else word.substring(0, i + 1) + options[random.nextInt(options.size)] + word.substring(i + 1)
        }
        Kind.ACCENT -> Dictionary.foldAccents(word)
        Kind.APOSTROPHE -> word.replace("'", "")
        Kind.ESZETT -> word.replace("ß", "ss")
        Kind.TRANSLIT -> word.replace("ä", "ae").replace("ö", "oe").replace("ü", "ue")
    }

    // ------------------------------------------------------------------
    // Mots justes
    // ------------------------------------------------------------------

    private fun validWordMeasures(
        dictionary: Dictionary,
        frequencies: Map<String, Long>,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ) {
        val pool = frequencies.keys.filter { it.length >= 2 && '\'' !in it }.sorted()
        for (weighted in listOf(true, false)) {
            val setName = if (weighted) "courants" else "varies"
            val random = Random(SEED + if (weighted) 11 else 12)
            val sampler = Sampler(pool, frequencies, weighted, random)
            var changed = 0
            var restored = 0
            val offenders = LinkedHashMap<String, String>()
            repeat(VALID_SAMPLES) {
                val word = sampler.next()
                val result = dictionary.correctionFor(word)
                if (result == null || result == word) return@repeat
                // Accent rétabli ou majuscule d'un prénom (« ca » -> « ça », « kevin » -> « Kévin ») : voulu, pas une erreur.
                if (benchFold(result.lowercase()) == benchFold(word)) {
                    restored++
                } else {
                    changed++
                    if (offenders.size < 25) offenders.putIfAbsent(word, result)
                }
            }
            metrics["valides.$setName.faux"] = percent(changed, VALID_SAMPLES)
            metrics["valides.$setName.restaure"] = percent(restored, VALID_SAMPLES)
            details += "Mots justes remplacés par un autre mot ($setName), exemples :"
            offenders.forEach { (word, result) -> details += "  $word -> $result" }
        }
    }

    // ------------------------------------------------------------------
    // Mots longs à plusieurs erreurs (phase 3 : distance 3 des mots longs)
    // ------------------------------------------------------------------

    private const val LONG_SAMPLES = 300
    private const val LONG_MIN_LENGTH = 8
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz"

    /**
     * Mots d'au moins [LONG_MIN_LENGTH] lettres abîmés par 2 ou 3 erreurs aléatoires (touche voisine, lettre oubliée,
     * ajoutée, doublée ou quelconque), à la distance d'édition exacte voulue. Mesurés à part de `typos.*` : ces mesures ne
     * changent pas les totaux de référence. `ok` = le mot d'origine est rétabli, `wrong` = un autre mot le remplace.
     */
    private fun longWordMeasures(
        dictionary: Dictionary,
        frequencies: Map<String, Long>,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ) {
        val pool = frequencies.keys.filter { w -> w.length >= LONG_MIN_LENGTH && w.all { it.isLetter() } }.sorted()
        for (weighted in listOf(true, false)) {
            val setName = if (weighted) "courants" else "varies"
            val random = Random(SEED + if (weighted) 21 else 22)
            val sampler = Sampler(pool, frequencies, weighted, random)
            for ((edits, label) in listOf(2 to "deux", 3 to "trois")) {
                var ok = 0
                var wrong = 0
                var total = 0
                var attempts = 0
                val examples = ArrayList<String>()
                while (total < LONG_SAMPLES && attempts++ < LONG_SAMPLES * 50) {
                    val word = sampler.next()
                    var typo = word
                    repeat(edits) { typo = randomEdit(typo, random) }
                    if (typo == word || dictionary.contains(typo) || Dictionary.damerauLevenshtein(typo, word) != edits) continue
                    total++
                    val result = dictionary.correctionFor(typo)
                    dump("longues.$setName.$label", typo, result, word)
                    when {
                        sameWord(result, word) -> ok++
                        result == null || result == typo -> {}
                        else -> {
                            wrong++
                            if (examples.size < 10) examples += "  [$setName/$label] $typo -> $result (attendu $word)"
                        }
                    }
                }
                metrics["longues.$setName.$label.ok"] = percent(ok, total)
                metrics["longues.$setName.$label.wrong"] = percent(wrong, total)
                details += "Mots longs à $edits erreurs ($setName), mauvaises corrections :"
                details += examples
            }
        }
    }

    // ------------------------------------------------------------------
    // Accent oublié ET faute de frappe (19/11/2026)
    // ------------------------------------------------------------------

    private const val ACCENT_TYPO_SAMPLES = 1000
    private val ACCENT_TYPO_KINDS = listOf(Kind.NEIGHBOR, Kind.OMISSION, Kind.DOUBLE, Kind.SWAP)

    /**
     * Mot accentué tapé sans ses accents (lettres de base du clavier) et avec une faute de frappe en plus (touche voisine, lettre
     * oubliée, doublée, inversion) : « delws » pour « děláš ». Cas courant en polonais, roumain, tchèque ou hongrois, où l'on tape
     * souvent sans signes diacritiques. Mesuré à part de `typos.*` (les totaux de référence ne changent pas). Rien pour l'anglais.
     */
    private fun accentTypoMeasures(
        dictionary: Dictionary,
        frequencies: Map<String, Long>,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ) {
        val pool = frequencies.keys.filter { w -> w.length >= 4 && w.all { it.isLetter() } && Dictionary.foldAccents(w) != w }.sorted()
        if (pool.isEmpty()) return
        for (weighted in listOf(true, false)) {
            val setName = if (weighted) "courants" else "varies"
            val random = Random(SEED + if (weighted) 51 else 52)
            accentTypoSet(dictionary, Sampler(pool, frequencies, weighted, random), random, setName, metrics, details)
        }
    }

    /** Un jeu de [accentTypoMeasures] : [ACCENT_TYPO_SAMPLES] mots tirés par [sampler]. */
    private fun accentTypoSet(
        dictionary: Dictionary,
        sampler: Sampler,
        random: Random,
        setName: String,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ) {
        var ok = 0
        var wrong = 0
        var total = 0
        var attempts = 0
        val examples = ArrayList<String>()
        while (total < ACCENT_TYPO_SAMPLES && attempts++ < ACCENT_TYPO_SAMPLES * 50) {
            val word = sampler.next()
            val plain = Dictionary.foldAccents(word)
            val typo = makeTypo(plain, ACCENT_TYPO_KINDS[random.nextInt(ACCENT_TYPO_KINDS.size)], random) ?: continue
            if (typo == plain || dictionary.contains(typo)) continue
            total++
            val result = dictionary.correctionFor(typo)
            dump("accentfaute", typo, result, word)
            if (sameWord(result, word)) {
                ok++
            } else if (result != null && result != typo) {
                wrong++
                if (examples.size < 15) examples += "  [$setName] $typo -> $result (attendu $word)"
            }
        }
        metrics["accentfaute.$setName.ok"] = percent(ok, total)
        metrics["accentfaute.$setName.wrong"] = percent(wrong, total)
        details += "Accent oublié et faute de frappe ($setName), mauvaises corrections :"
        details += examples
    }

    private fun randomEdit(word: String, random: Random): String {
        val i = 1 + random.nextInt(word.length - 2)
        return when (random.nextInt(5)) {
            0 -> {
                val options = profile.proximity.neighborsOf(word[i]).filter { it.isLetter() }.sorted()
                if (options.isEmpty()) word else word.substring(0, i) + options[random.nextInt(options.size)] + word.substring(i + 1)
            }
            1 -> word.removeRange(i, i + 1)
            2 -> word.substring(0, i) + ALPHABET[random.nextInt(ALPHABET.length)] + word.substring(i)
            3 -> word.substring(0, i) + word[i] + word.substring(i)
            else -> word.substring(0, i) + ALPHABET[random.nextInt(ALPHABET.length)] + word.substring(i + 1)
        }
    }

    // ------------------------------------------------------------------
    // Mots justes inconnus du dictionnaire
    // ------------------------------------------------------------------

    private const val UNKNOWN_SAMPLES = 300

    /**
     * Prénoms, mots d'argot ou termes techniques : des mots justes que le dictionnaire ne connaît pas et que le moteur ne
     * doit pas remplacer par un autre mot. On les imite en retirant des mots courants des listes puis en les tapant :
     * c'est une borne haute pessimiste (un mot courant retiré laisse des voisins proches, ce qui n'est pas le cas d'un
     * vrai nom propre), à suivre en valeur relative d'une phase à l'autre. `faux` = le mot est remplacé par un autre.
     */
    private fun unknownWordMeasures(
        root: File,
        frequencies: Map<String, Long>,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ) {
        val pool = frequencies.keys.filter { w -> w.length >= 5 && w.all { it.isLetter() } }.sorted()
        val samples = LinkedHashMap<Boolean, List<String>>()
        for (weighted in listOf(true, false)) {
            val random = Random(SEED + if (weighted) 31 else 32)
            val sampler = Sampler(pool, frequencies, weighted, random)
            samples[weighted] = List(UNKNOWN_SAMPLES) { sampler.next() }
        }
        val dictionary = loadDictionary(root, without = samples.values.flatten().toSet())
        for ((weighted, words) in samples) {
            val setName = if (weighted) "courants" else "varies"
            val replaced = words.mapNotNull { word -> dictionary.correctionFor(word)?.takeIf { it != word }?.let { word to it } }
            if (dumpFile != null) for (word in words) dump("inconnus.$setName", word, dictionary.correctionFor(word), word)
            metrics["inconnus.$setName.faux"] = percent(replaced.size, words.size)
            details += "Mots justes retirés du dictionnaire puis remplacés ($setName), exemples :"
            replaced.take(10).forEach { (word, result) -> details += "  $word -> $result" }
        }
    }

    // ------------------------------------------------------------------
    // Mots justes rares (allemand : composés)
    // ------------------------------------------------------------------

    /**
     * Mots justes (validés par des lexiques de clavier, voir `tools/de_bench_data.py`) que `de.txt` ne contient pas :
     * surtout des composés (« abendkleid »). Tapés tels quels, le moteur ne doit pas les remplacer. `faux` = remplacé par un
     * autre mot ; `restaure` = seul l'accent, le ß ou la majuscule est rétabli. Mesure présente seulement si le fichier
     * `valid-rare-words.txt` existe à côté des jeux de phrases de la langue.
     */
    private fun rareValidWordMeasures(
        root: File,
        dictionary: Dictionary,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ) {
        val file = File(File(root, profile.sentencesPath).parentFile, "valid-rare-words.txt").takeIf { it.isFile } ?: return
        val words = dataLines(file).map { it.trim() }.filter { it.isNotEmpty() }
        var changed = 0
        var restored = 0
        val examples = ArrayList<String>()
        for (word in words) {
            val result = dictionary.correctionFor(word)?.takeIf { it != word } ?: continue
            if (benchFold(result.lowercase()) == benchFold(word)) {
                restored++
            } else {
                changed++
                if (examples.size < 40) examples += "  $word -> $result"
            }
        }
        metrics["composes.rares.faux"] = percent(changed, words.size)
        metrics["composes.rares.restaure"] = percent(restored, words.size)
        details += "Mots justes rares (absents de la liste) remplacés par un autre mot (${words.size} tirés), exemples :"
        details += examples
    }

    // ------------------------------------------------------------------
    // Phrases
    // ------------------------------------------------------------------

    /**
     * Frappe [sentence] caractère par caractère. L'autocorrection se déclenche quand un caractère qui n'est pas dans un mot
     * (espace, ponctuation) va être tapé, et à la fin de la phrase : même ordre que `SuggestionController.autocorrectionFor`
     * (correction du dictionnaire, puis correction de contexte français), sans habitudes ni dictionnaire personnel.
     */
    fun typeSentence(dictionary: Dictionary, sentence: String): String {
        var text = ""
        for (c in sentence) {
            if (!WordText.isWordChar(c)) text = autocorrect(dictionary, text)
            text += c
        }
        return autocorrect(dictionary, text)
    }

    private fun autocorrect(dictionary: Dictionary, textBeforeCursor: String): String {
        val word = WordText.trailingWord(textBeforeCursor)
        if (word.isEmpty()) return textBeforeCursor
        // Comme Autocorrection.correctedText : espace tapée à la place d'une lettre (« la gues » -> « langues »).
        Autocorrection.joinedText(textBeforeCursor, word, true, dictionary, emptyList())?.let { return it }
        val before = textBeforeCursor.dropLast(word.length)
        val fix = dictionary.correctionFor(word, previousWord = NgramModel.previousWordOf(before))?.takeIf { it != word }
        var result = if (fix != null) before + fix else textBeforeCursor
        val contextual = profile.context(result, dictionary::frequencyOf)
        if (contextual != null) result = contextual
        return result
    }

    private fun sentenceMeasures(root: File, dictionary: Dictionary, metrics: LinkedHashMap<String, Double>): List<String> {
        val sentences = dataLines(File(root, profile.sentencesPath))
        val changed = sentences.filter { typeSentence(dictionary, it) != it }.map { "$it -> ${typeSentence(dictionary, it)}" }
        metrics["phrases.justes.changees"] = percent(changed.size, sentences.size)
        return changed
    }

    private fun contextMeasures(
        root: File,
        dictionary: Dictionary,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ): List<String> = caseMeasures(File(root, profile.casesPath), dictionary, metrics, details, metricPrefix = "contexte", failingPrefix = "")

    /**
     * Cas « phrase tapée -> phrase attendue » de [file] (`catégorie<TAB>tapé<TAB>attendu`), frappés comme au clavier
     * ([typeSentence]) : `<metricPrefix>.<catégorie>.ok` et `<metricPrefix>.total.ok`. Renvoie les cas en échec
     * (« <failingPrefix>catégorie<TAB>tapé »).
     */
    private fun caseMeasures(
        file: File,
        dictionary: Dictionary,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
        metricPrefix: String,
        failingPrefix: String,
    ): List<String> {
        val cases = dataLines(file).map { it.split('\t') }
        val failing = ArrayList<String>()
        val perCategory = LinkedHashMap<String, IntArray>() // [réussis, total]
        details += "Cas de ${file.name} en échec (résultat obtenu) :"
        for (parts in cases) {
            check(parts.size == 3) { "ligne invalide dans ${file.name} : $parts" }
            val (category, typed, expected) = parts
            val got = typeSentence(dictionary, typed)
            val counts = perCategory.getOrPut(category) { IntArray(2) }
            counts[1]++
            if (got == expected) {
                counts[0]++
            } else {
                failing += "$failingPrefix$category\t$typed"
                details += "  [$category] $typed -> $got (attendu $expected)"
            }
        }
        var passed = 0
        var total = 0
        perCategory.forEach { (category, counts) ->
            metrics["$metricPrefix.$category.ok"] = percent(counts[0], counts[1])
            passed += counts[0]
            total += counts[1]
        }
        metrics["$metricPrefix.total.ok"] = percent(passed, total)
        return failing
    }

    // ------------------------------------------------------------------
    // Phrases mises de côté (point 6 de docs/autocorrection-roadmap.md)
    // ------------------------------------------------------------------

    private const val HELDOUT_TYPED_SENTENCES = 1_000
    private val SENTENCE_TYPO_KINDS = listOf(Kind.NEIGHBOR, Kind.OMISSION, Kind.DOUBLE, Kind.SWAP, Kind.INSERT)

    /** Mots d'une phrase (découpage du clavier) avec le mot qui les précède à une seule espace (null sinon). */
    private fun wordsWithPrevious(sentence: String): List<Pair<String, String?>> {
        val result = ArrayList<Pair<String, String?>>()
        var i = 0
        while (i < sentence.length) {
            if (!WordText.isWordChar(sentence[i])) {
                i++
                continue
            }
            var end = i
            while (end < sentence.length && WordText.isWordChar(sentence[end])) end++
            result += sentence.substring(i, end) to NgramModel.previousWordOf(sentence.substring(0, i))
            i = end
        }
        return result
    }

    /**
     * Phrases réelles jamais vues par les bigrammes (`tools/autocorrect-bench/heldout/<code>.txt`, tirées de Tatoeba) :
     * - `heldout.fautes.*` : une faute de frappe (touche voisine, oubli, doublon, inversion, ajout) dans un mot qui suit un autre
     *   mot ; corrigée avec le mot précédent (comme au clavier) ; `sansContexte.ok` : même faute sans le mot précédent, pour voir ce
     *   qu'apporte le contexte ; `surMotValide` : la faute donne un autre mot juste ;
     * - `heldout.justes.faux` : les phrases justes frappées mot à mot ; part des mots changés à tort (taux d'erreur par mot
     *   ajouté par le clavier sur un texte juste).
     * Absent si le fichier n'existe pas.
     */
    private fun heldoutMeasures(
        root: File,
        dictionary: Dictionary,
        frequencies: Map<String, Long>,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ) {
        val file = File(root, "tools/autocorrect-bench/heldout/${profile.code}.txt").takeIf { it.isFile } ?: return
        val sentences = dataLines(file)
        val random = Random(SEED + 31)
        var ok = 0
        var wrong = 0
        var missed = 0
        var okWithout = 0
        var onValid = 0
        var inStrip = 0
        var stripRescued = 0
        val examples = ArrayList<String>()
        for (sentence in sentences) {
            for ((original, previous) in wordsWithPrevious(sentence)) {
                if (previous == null) continue
                val word = original.lowercase()
                if (word.length < 3 || !word.all { it.isLetter() } || word !in frequencies) continue
                val kind = SENTENCE_TYPO_KINDS[random.nextInt(SENTENCE_TYPO_KINDS.size)]
                val typo = makeTypo(word, kind, random) ?: continue
                if (typo == word) continue
                if (dictionary.contains(typo)) {
                    onValid++
                    continue
                }
                val result = dictionary.correctionFor(typo, previousWord = previous)
                if (stripShows(dictionary, typo, word, previous)) {
                    inStrip++
                    if (result?.lowercase() != word) stripRescued++
                }
                // Le mot attendu est en minuscules (phrase passée en minuscules) : « Paul » pour « paul » est juste.
                when {
                    result?.lowercase() == word -> ok++
                    result == null || result == typo -> missed++
                    else -> {
                        wrong++
                        if (examples.size < 25) examples += "  [${kind.label}] $previous $typo -> $result (attendu $word)"
                    }
                }
                if (dictionary.correctionFor(typo)?.lowercase() == word) okWithout++
            }
        }
        val total = ok + wrong + missed
        metrics["heldout.fautes.ok"] = percent(ok, total)
        metrics["heldout.fautes.wrong"] = percent(wrong, total)
        metrics["heldout.fautes.missed"] = percent(missed, total)
        metrics["heldout.fautes.sansContexte.ok"] = percent(okWithout, total)
        metrics["heldout.fautes.surMotValide"] = percent(onValid, total + onValid)
        // Bande juste avant l'espace (rapport Taipo / Gboard du 03/12/2026) : bon mot présent ; et, parmi les fautes mal ou non corrigées,
        // part que la bande rattrape (une touche).
        metrics["bande.fautes.ok"] = percent(inStrip, total)
        metrics["bande.fautes.rattrapage.ok"] = percent(stripRescued, wrong + missed)
        details += "Phrases mises de côté : $total fautes en contexte, mauvaises corrections :"
        details += examples

        var words = 0
        var changedWords = 0
        var restoredWords = 0
        val changedExamples = ArrayList<String>()
        for (sentence in sentences.take(HELDOUT_TYPED_SENTENCES)) {
            val typed = typeSentence(dictionary, sentence)
            val expected = wordsWithPrevious(sentence).map { it.first }
            val got = wordsWithPrevious(typed).map { it.first }
            words += expected.size
            if (typed == sentence) continue
            if (got.size != expected.size) {
                changedWords += expected.size
                if (changedExamples.size < 25) changedExamples += "  $sentence -> $typed"
                continue
            }
            var changedHere = false
            for (i in expected.indices) {
                if (expected[i] == got[i]) continue
                // Accent ou majuscule seulement (« plait » -> « plaît », « he » -> « hé ») : voulu, compté à part.
                if (benchFold(expected[i].lowercase()) == benchFold(got[i].lowercase())) {
                    restoredWords++
                } else {
                    changedWords++
                    changedHere = true
                }
            }
            if (changedHere && changedExamples.size < 25) changedExamples += "  $sentence -> $typed"
        }
        completionMeasures(dictionary, sentences, metrics, details)
        metrics["heldout.justes.faux"] = percent(changedWords, words)
        metrics["heldout.justes.restaure"] = percent(restoredWords, words)
        details += "Phrases justes mises de côté changées à tort :"
        details += changedExamples
    }

    private const val COMPLETION_SENTENCES = 250
    private const val COMPLETION_MIN_LENGTH = 6

    /**
     * Complétion (point 5 de docs/autocorrection-roadmap.md), sur les phrases mises de côté, mots d'au moins [COMPLETION_MIN_LENGTH]
     * lettres qui suivent un autre mot :
     * - `completion.frappesEconomisees.ok` : lettres économisées si l'on touche le mot dès qu'il apparaît dans la bande ;
     * - `completion.fautes.ok` : une touche voisine se glisse dans les deux premières lettres ; part des mots qui apparaissent
     *   quand même dans la bande avant d'être tapés en entier.
     */
    private fun completionMeasures(
        dictionary: Dictionary,
        sentences: List<String>,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ) {
        val random = Random(SEED + 41)
        var letters = 0
        var saved = 0
        var withTypo = 0
        var foundWithTypo = 0
        var targets = 0
        var predicted = 0
        val missedExamples = ArrayList<String>()
        val timings = ArrayList<Long>()
        fun firstShown(typed: String, word: String, previous: String): Int? {
            for (k in 1 until typed.length) {
                val t0 = System.nanoTime()
                val slots = dictionary.suggestionSlotsFor(typed.substring(0, k), previousWord = previous)
                timings += (System.nanoTime() - t0) / 1_000
                if (slots.any { it != null && it.text.lowercase() == word }) return k
            }
            return null
        }
        for (sentence in sentences.take(COMPLETION_SENTENCES)) {
            for ((original, previous) in wordsWithPrevious(sentence)) {
                val word = original.lowercase()
                if (previous == null || word.length < COMPLETION_MIN_LENGTH || !word.all { it.isLetter() }) continue
                letters += word.length
                targets++
                if (dictionary.predictionsAfter(previous).any { it.lowercase() == word }) predicted++
                firstShown(word, word, previous)?.let { saved += word.length - it }
                val i = random.nextInt(2)
                val options = profile.proximity.neighborsOf(word[i]).filter { it.isLetter() }.sorted()
                if (options.isEmpty()) continue
                val typo = word.substring(0, i) + options[random.nextInt(options.size)] + word.substring(i + 1)
                withTypo++
                if (firstShown(typo, word, previous) !=
                    null
                ) {
                    foundWithTypo++
                } else if (missedExamples.size < 15) {
                    missedExamples += "  $previous $typo (attendu $word)"
                }
            }
        }
        metrics["completion.frappesEconomisees.ok"] = percent(saved, letters)
        metrics["completion.fautes.ok"] = percent(foundWithTypo, withTypo)
        // Mot suivant proposé avant toute lettre, sans habitudes (bigrammes livrés : voir Dictionary.predictionsAfter).
        metrics["prediction.motSuivant.ok"] = percent(predicted, targets)
        timings.sort()
        if (timings.isNotEmpty()) {
            details +=
                "Temps de suggestionSlotsFor (µs, cette machine) : p50=${timings[timings.size / 2]} p95=${timings[timings.size * 95 / 100]} max=${timings.last()}"
        }
        details += "Complétion : mots jamais proposés malgré une faute au début :"
        details += missedExamples
    }

    /** Vrai si [word] figure dans la bande affichée pour [typed] juste avant l'espace. */
    private fun stripShows(dictionary: Dictionary, typed: String, word: String, previous: String?): Boolean =
        dictionary.suggestionSlotsFor(typed, previousWord = previous).any { it != null && it.text.lowercase() == word.lowercase() }

    // ------------------------------------------------------------------
    // Frappe simulée sur la disposition du clavier (04/12/2026)
    // ------------------------------------------------------------------

    /**
     * Mots tapés lettre par lettre avec un doigt imprécis, sur la disposition de la langue (rangées et largeurs de touche de
     * [Profile.proximity]) : chaque appui tombe autour du centre de la touche visée, avec un écart gaussien de [TOUCH_NOISE]
     * largeur de touche, **horizontalement et verticalement** ; les rangées sont espacées de [TOUCH_ROW_HEIGHT] largeurs de touche
     * (Taipo sur un téléphone de 411 dp). La touche saisie est celle sous le doigt (rangée d'après la hauteur, touche d'après la
     * largeur, comme `KeyboardView.keyAt`) : un appui peut glisser sur la rangée du dessus ou du dessous. Une lettre sans touche
     * propre (é en AZERTY, choisie dans une bulle) est saisie juste, sans position.
     *
     * Seuls les mots où au moins un appui est tombé sur une autre touche, sans former un mot valide, sont comptés. Chacun est
     * corrigé deux fois : sans la position des appuis (`frappe.<jeu>.sansPosition.*`, l'autocorrection d'avant) et avec
     * (`frappe.<jeu>.*`, comme Gboard : voir [TypedTouches]).
     */
    private fun touchMeasures(
        dictionary: Dictionary,
        frequencies: Map<String, Long>,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
        run: TouchRun = TouchRun("frappe", TOUCH_NOISE, 0),
    ) {
        if (profile.proximity.rowCount == 0) return
        val pool = frequencies.keys.filter { w -> w.length >= 4 && w.all { it.isLetter() } }.sorted()
        for (weighted in listOf(true, false)) touchSetMeasures(dictionary, pool, frequencies, weighted, metrics, details, run)
    }

    /** Une série de frappe simulée : préfixe des mesures, écart-type des appuis (largeurs de touche), décalage des graines. */
    private class TouchRun(val prefix: String, val noise: Double, val seedOffset: Int)

    /** Un jeu de [touchMeasures] : mots courants ([weighted]) ou variés. */
    private fun touchSetMeasures(
        dictionary: Dictionary,
        pool: List<String>,
        frequencies: Map<String, Long>,
        weighted: Boolean,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
        run: TouchRun,
    ) {
        val setName = if (weighted) "courants" else "varies"
        val prefix = run.prefix
        val random = Random(SEED + run.seedOffset + if (weighted) 7 else 8)
        val sampler = Sampler(pool, frequencies, weighted, random)
        val without = IntArray(3) // ok, non corrigées, mauvaises
        val with = IntArray(3)
        var counted = 0
        var onValidWord = 0
        var attempts = 0
        val changes = ArrayList<String>()
        while (counted < TOUCH_SAMPLES && attempts++ < TOUCH_SAMPLES * 50) {
            val word = sampler.next()
            val (text, offsets) = typeWithTouches(word, random, run.noise)
            if (text == word) continue
            if (dictionary.contains(text)) {
                onValidWord++
                continue
            }
            counted++
            val plain = dictionary.correctionFor(text)
            val placed = dictionary.correctionFor(text, touches = TypedTouches(text, offsets, TOUCH_ROW_HEIGHT))
            dump("frappe", text, placed, word)
            without[outcome(plain, word, text)]++
            with[outcome(placed, word, text)]++
            val gained = sameWord(placed, word)
            if (sameWord(plain, word) != gained && changes.size < 30) {
                changes += "  [$setName] ${if (gained) "+" else "-"} $text -> sans position : $plain, avec : $placed (attendu $word)"
            }
        }
        for ((key, counts) in listOf("$prefix.$setName.sansPosition" to without, "$prefix.$setName" to with)) {
            metrics["$key.ok"] = percent(counts[0], counted)
            metrics["$key.missed"] = percent(counts[1], counted)
            metrics["$key.wrong"] = percent(counts[2], counted)
        }
        metrics["$prefix.$setName.surMotValide"] = percent(onValidWord, counted + onValidWord)
        details += "Frappe simulée ($prefix, $setName, écart-type ${run.noise}) : corrections changées par la position des appuis (+ gagnée, - perdue) :"
        details += changes
    }

    /** 0 : bien corrigé ; 1 : laissé tel quel ; 2 : remplacé par un autre mot. */
    private fun outcome(result: String?, word: String, typed: String): Int = when {
        sameWord(result, word) -> 0
        result == null || result == typed -> 1
        else -> 2
    }

    /**
     * [word] tapé lettre par lettre avec un doigt imprécis (voir [touchMeasures]) : le texte saisi et, pour chaque lettre, l'écart de
     * l'appui au centre de la touche saisie (null pour une lettre sans touche propre, saisie juste).
     */
    private fun typeWithTouches(word: String, random: Random, noise: Double = TOUCH_NOISE): Pair<String, List<TypedTouches.Offset?>> {
        val proximity = profile.proximity
        val typed = StringBuilder()
        val offsets = ArrayList<TypedTouches.Offset?>()
        for (c in word) {
            val center = proximity.keyCenter(c)
            if (center == null) {
                typed.append(c)
                offsets += null
                continue
            }
            val x = center.first + (random.nextGaussian() * noise).toFloat()
            val y = center.second * TOUCH_ROW_HEIGHT + (random.nextGaussian() * noise).toFloat()
            val row = Math.round(y / TOUCH_ROW_HEIGHT).coerceIn(0, proximity.rowCount - 1)
            val hit = proximity.keyAt(x, row) ?: c
            val hitCenter = proximity.keyCenter(hit) ?: center
            typed.append(hit)
            offsets += TypedTouches.Offset(x - hitCenter.first, y - hitCenter.second * TOUCH_ROW_HEIGHT)
        }
        return typed.toString() to offsets
    }

    // ------------------------------------------------------------------
    // Frappe en marchant (étape 1 du plan du 18/12/2026) : ce que le moteur rate en marchant, d'une main
    // ------------------------------------------------------------------

    private const val WALK_SAMPLES = 2_000
    private const val WALK_ACCENT_SAMPLES = 1_000
    private const val SPACE_SLIP_PAIRS = 1_000
    private const val SPACE_FORGOTTEN_PAIRS = 300

    /** Fautes de doigt de `marche.deux.*` : touche voisine (pondérée, voir [weightedNeighbor]), lettre oubliée, doublée, inversion. */
    private val WALK_FAULTS = listOf(Kind.NEIGHBOR, Kind.OMISSION, Kind.DOUBLE, Kind.SWAP)

    /** Sous-totaux de `marche.deux.*` par longueur du mot visé. */
    private val WALK_LENGTHS = listOf("3-4" to 3..4, "5" to 5..5, "6-7" to 6..7)

    /**
     * `marche.deux.<jeu>.*` : [WALK_SAMPLES] mots de 3 à 7 lettres abîmés par **deux** fautes de doigt ([WALK_FAULTS]), à distance
     * d'édition exacte 2 du mot visé ; corrigés sans mot précédent, comme `typos.*`. Sous-totaux par longueur ([WALK_LENGTHS]). Les
     * fautes qui tombent sur un mot valide sont comptées à part (`surMotValide`).
     */
    private fun walkingTwoFaultMeasures(
        dictionary: Dictionary,
        frequencies: Map<String, Long>,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ) {
        val pool = frequencies.keys.filter { w -> w.length in 3..7 && w.all { it.isLetter() } }.sorted()
        if (pool.isEmpty()) return
        for (weighted in listOf(true, false)) {
            val setName = if (weighted) "courants" else "varies"
            val random = Random(SEED + if (weighted) 61 else 62)
            val sampler = Sampler(pool, frequencies, weighted, random)
            val byLength = LinkedHashMap<String, IntArray>() // ok, non corrigées, mauvaises
            WALK_LENGTHS.forEach { byLength[it.first] = IntArray(3) }
            val tally = runDraws(dictionary, WALK_SAMPLES, setName, maxExamples = 20, draw = { twoWalkingFaults(sampler.next(), random) }) { draw, outcome ->
                byLength.getValue(WALK_LENGTHS.first { draw.expected.length in it.second }.first)[outcome]++
            }
            putOutcomes(metrics, "marche.deux.$setName", tally.counts)
            byLength.forEach { (label, counts) -> putOutcomes(metrics, "marche.deux.$setName.$label", counts) }
            metrics["marche.deux.$setName.surMotValide"] = tally.validWordShare()
            details += "Deux fautes de doigt sur un mot de 3 à 7 lettres ($setName), mauvaises corrections :"
            details += tally.examples
        }
    }

    /** [word] abîmé par deux fautes de doigt ([WALK_FAULTS]) à distance exacte 2 ; null si le tirage est à refaire. */
    private fun twoWalkingFaults(word: String, random: Random): Draw? {
        var typo: String? = word
        for (n in 0 until 2) typo = typo?.let { walkingFault(it, WALK_FAULTS[random.nextInt(WALK_FAULTS.size)], random) }
        val typed = typo ?: return null
        return if (typed == word || Dictionary.damerauLevenshtein(typed, word) != 2) null else Draw(typed, word)
    }

    /**
     * `accentfaute.deux.<jeu>.*` : mot à accent ou à apostrophe tapé sans eux (« lécole » sans accent ni apostrophe), plus **deux**
     * touches voisines ratées à deux places différentes ([weightedNeighbor]) : « dont » -> « dpnr » pour « don't ». Un caractère qui
     * a sa propre touche sur la disposition (å, ä, ö, æ, ø en nordique, ñ en espagnol) est une lettre, pas un accent : il est gardé.
     * Mots d'au moins 4 lettres une fois tapés ainsi (deux lettres fausses sur trois, « n'ai » -> « bqi », ne se retrouvent pas).
     * [WALK_ACCENT_SAMPLES] tirages par jeu, sans mot précédent, hors des totaux `typos.*` et `accentfaute.*`.
     */
    private fun accentTwoTypoMeasures(
        dictionary: Dictionary,
        frequencies: Map<String, Long>,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ) {
        val pool = frequencies.keys.filter { w ->
            w.length >= 4 && w.all { it.isLetter() || it == '\'' } && plainTyped(w).let { it != w && it.length >= 4 }
        }.sorted()
        if (pool.isEmpty()) return
        for (weighted in listOf(true, false)) {
            val setName = if (weighted) "courants" else "varies"
            val random = Random(SEED + if (weighted) 91 else 92)
            val sampler = Sampler(pool, frequencies, weighted, random)
            val tally = runDraws(dictionary, WALK_ACCENT_SAMPLES, setName, maxExamples = 15, draw = { accentTwoTypo(sampler.next(), random) })
            putOutcomes(metrics, "accentfaute.deux.$setName", tally.counts)
            metrics["accentfaute.deux.$setName.surMotValide"] = tally.validWordShare()
            details += "Accent ou apostrophe oubliés et deux touches voisines ratées ($setName), mauvaises corrections :"
            details += tally.examples
        }
    }

    /** [word] tapé sans accents ni apostrophe ([plainTyped]), avec deux touches voisines ratées à deux places différentes. */
    private fun accentTwoTypo(word: String, random: Random): Draw? {
        val plain = plainTyped(word)
        val first = random.nextInt(plain.length)
        val second = random.nextInt(plain.length - 1).let { if (it >= first) it + 1 else it }
        val chars = plain.toCharArray()
        chars[first] = weightedNeighbor(plain[first], random) ?: return null
        chars[second] = weightedNeighbor(plain[second], random) ?: return null
        return Draw(String(chars), word)
    }

    /**
     * `marche.espace.lettre.*` : [SPACE_SLIP_PAIRS] paires de mots consécutifs (tous deux connus du dictionnaire) où l'espace est
     * remplacée par une lettre voisine de la barre d'espace (« jesuisnla »), tirée avec les poids de [spaceSlipsOf] ;
     * `marche.espace.oubli.*` : [SPACE_FORGOTTEN_PAIRS] paires où l'espace est oubliée (« bonjourtoi »). Attendu : les deux mots,
     * séparés par une espace. Corrigé avec le mot qui précède la paire. Paires tirées des phrases mises de côté
     * (`heldout/<code>.txt`), ou des phrases justes de la langue quand elle n'en a pas (allemand, espagnol).
     */
    private fun spaceSlipMeasures(
        root: File,
        dictionary: Dictionary,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ) {
        val heldout = File(root, "tools/autocorrect-bench/heldout/${profile.code}.txt")
        val source = if (heldout.isFile) heldout else File(root, profile.sentencesPath)
        val pairs = wordPairs(source, dictionary)
        if (pairs.isEmpty()) return
        val slips = SPACE_SLIPS[profile.proximity].orEmpty().toList()
        details += "Espace ratée : ${pairs.size} paires tirées de ${source.relativeTo(root)} ; lettres voisines de l'espace : " +
            slips.joinToString { (c, w) -> "$c=%.2f".format(w) }
        for ((label, samples, seed) in listOf(Triple("lettre", SPACE_SLIP_PAIRS, 81), Triple("oubli", SPACE_FORGOTTEN_PAIRS, 82))) {
            if (label == "lettre" && slips.isEmpty()) continue
            val random = Random(SEED + seed)
            val tally = runDraws(dictionary, samples, label, maxExamples = 15, draw = {
                val (previous, left, right) = pairs[random.nextInt(pairs.size)]
                val glue = if (label == "lettre") pickWeighted(slips, random).toString() else ""
                Draw(left + glue + right, "$left $right", previous)
            })
            putOutcomes(metrics, "marche.espace.$label", tally.counts)
            metrics["marche.espace.$label.surMotValide"] = tally.validWordShare()
            details += "Espace ratée ($label), mauvaises corrections :"
            details += tally.examples
        }
    }

    /** Paires de mots consécutifs (séparés par une espace, tous deux connus de [dictionary]) des phrases de [source], en minuscules. */
    private fun wordPairs(source: File, dictionary: Dictionary): List<Triple<String?, String, String>> {
        val pairs = ArrayList<Triple<String?, String, String>>() // mot précédent, gauche, droite
        for (sentence in dataLines(source)) {
            val words = wordsWithPrevious(sentence)
            for (i in 1 until words.size) {
                val left = words[i - 1].first.lowercase()
                val right = words[i].first.lowercase()
                val known = left.all { it.isLetter() } && right.all { it.isLetter() } && dictionary.contains(left) && dictionary.contains(right)
                if (words[i].second != null && known) pairs += Triple(words[i - 1].second, left, right)
            }
        }
        return pairs
    }

    /** Un tirage de frappe en marchant : texte tapé, texte attendu (minuscules), mot qui précède. */
    private class Draw(val typed: String, val expected: String, val previous: String? = null)

    /** Comptes d'une série de tirages : bien corrigés, non corrigés, remplacés par un autre texte ; fautes tombées sur un mot valide. */
    private class Tally {
        val counts = IntArray(3)
        var onValidWord = 0
        val examples = ArrayList<String>()

        fun validWordShare(): Double = percent(onValidWord, counts.sum() + onValidWord)
    }

    /**
     * Tire jusqu'à [samples] fautes avec [draw] (null : tirage à refaire ; au plus 50 essais par faute), les corrige sans habitudes,
     * avec le mot qui précède, et compte le résultat : 0 bien corrigé (attendu retrouvé, majuscule d'un nom admise), 1 laissé tel
     * quel, 2 remplacé par autre chose. Une faute qui donne un mot valide est comptée à part. [record] reçoit chaque résultat.
     */
    private fun runDraws(
        dictionary: Dictionary,
        samples: Int,
        tag: String,
        maxExamples: Int,
        draw: () -> Draw?,
        record: (Draw, Int) -> Unit = { _, _ -> },
    ): Tally {
        val tally = Tally()
        var attempts = 0
        while (tally.counts.sum() < samples && attempts++ < samples * 50) {
            val next = draw() ?: continue
            if (dictionary.contains(next.typed)) {
                tally.onValidWord++
                continue
            }
            val result = dictionary.correctionFor(next.typed, previousWord = next.previous)
            dump("marche", next.typed, result, next.expected)
            val outcome = when {
                result != null && result.lowercase() == next.expected -> 0
                result == null || result == next.typed -> 1
                else -> 2
            }
            tally.counts[outcome]++
            record(next, outcome)
            if (outcome == 2 && tally.examples.size < maxExamples) {
                tally.examples += "  [$tag] ${next.typed} -> $result (attendu ${next.expected})"
            }
        }
        return tally
    }

    /**
     * Cas fixes de frappe en marchant (`walking-cases.tsv` à côté des phrases justes de la langue, même format que
     * `context-cases.tsv`) : `marche.cas.<catégorie>.ok`. Les cas en échec rejoignent ceux du contexte, préfixés « marche: », pour
     * que la référence signale un cas qui passait et ne passe plus. Absent si le fichier n'existe pas.
     */
    private fun walkingCaseMeasures(
        root: File,
        dictionary: Dictionary,
        metrics: LinkedHashMap<String, Double>,
        details: MutableList<String>,
    ): List<String> {
        val file = File(File(root, profile.sentencesPath).parentFile, "walking-cases.tsv").takeIf { it.isFile } ?: return emptyList()
        return caseMeasures(file, dictionary, metrics, details, metricPrefix = "marche.cas", failingPrefix = "marche:")
    }

    /** Une faute de doigt de [kind] dans [typed] (déjà abîmé ou non) ; null si elle est impossible (mot trop court, pas de touche). */
    private fun walkingFault(typed: String, kind: Kind, random: Random): String? = when (kind) {
        Kind.NEIGHBOR -> {
            val i = random.nextInt(typed.length)
            weightedNeighbor(typed[i], random)?.let { typed.substring(0, i) + it + typed.substring(i + 1) }
        }
        Kind.OMISSION, Kind.SWAP -> if (typed.length < 3) null else makeTypo(typed, kind, random)
        else -> makeTypo(typed, kind, random)
    }

    /**
     * Touche voisine ratée à la place de [c] : une des voisines de [c] (lettres, `KeyProximity.neighborsOf`), tirée avec le poids
     * d'un appui gaussien d'écart-type [WALK_NOISE] centré sur la touche de [c] (une voisine de la même rangée est plus probable
     * qu'une voisine de la rangée d'à côté, plus loin). Null si [c] n'a pas de touche.
     */
    private fun weightedNeighbor(c: Char, random: Random): Char? {
        val from = keyPoint(c) ?: return null
        val options = profile.proximity.neighborsOf(c).filter { it.isLetter() }.sorted().mapNotNull { n ->
            keyPoint(n)?.let { to ->
                val d2 = (to.first - from.first) * (to.first - from.first) + (to.second - from.second) * (to.second - from.second)
                n to Math.exp(-d2 / (2 * WALK_NOISE * WALK_NOISE))
            }
        }
        return if (options.isEmpty()) null else pickWeighted(options, random)
    }

    /** Centre de la touche de [c] en largeurs de touche (y : rangée × [TOUCH_ROW_HEIGHT]) : sa touche, sinon celle de sa lettre de base. */
    private fun keyPoint(c: Char): Pair<Double, Double>? {
        val lower = c.lowercaseChar()
        val center = profile.proximity.keyCenter(lower)
            ?: Dictionary.foldAccents(lower.toString()).singleOrNull()?.let { profile.proximity.keyCenter(it) }
            ?: return null
        return center.first.toDouble() to center.second * TOUCH_ROW_HEIGHT.toDouble()
    }

    /** [word] tapé sans apostrophe et sans les accents qui n'ont pas leur propre touche sur la disposition de la langue. */
    private fun plainTyped(word: String): String = buildString {
        for (c in word) {
            when {
                c == '\'' -> {}
                profile.proximity.keyCenter(c) != null -> append(c)
                else -> append(Dictionary.foldAccents(c.toString()))
            }
        }
    }

    private fun <T> pickWeighted(options: List<Pair<T, Double>>, random: Random): T {
        var target = random.nextDouble() * options.sumOf { it.second }
        for ((value, weight) in options) {
            target -= weight
            if (target < 0) return value
        }
        return options.last().first
    }

    /** `<prefix>.ok / missed / wrong` à partir des comptes [counts] (bien corrigés, non corrigés, remplacés par un autre mot). */
    private fun putOutcomes(metrics: LinkedHashMap<String, Double>, prefix: String, counts: IntArray) {
        val total = counts.sum()
        metrics["$prefix.ok"] = percent(counts[0], total)
        metrics["$prefix.missed"] = percent(counts[1], total)
        metrics["$prefix.wrong"] = percent(counts[2], total)
    }

    private fun dataLines(file: File): List<String> =
        file.readLines(Charsets.UTF_8).filter { it.isNotBlank() && !it.startsWith("#") }

    /** Repli de comparaison du banc : accents ôtés, et « ß » = « ss » (sans effet hors allemand). */
    private fun benchFold(word: String): String = Dictionary.foldAccents(word.replace("ß", "ss"))

    private fun percent(part: Int, total: Int): Double = if (total == 0) 0.0 else Math.round(part * 10_000.0 / total) / 100.0

    // ------------------------------------------------------------------
    // Référence (baseline)
    // ------------------------------------------------------------------

    fun writeBaseline(root: File, report: Report, profile: Profile = FRENCH) {
        val text = buildString {
            appendLine("# Référence du banc d'autocorrection (docs/autocorrection-bench.md). Générée par `main --write-baseline`.")
            appendLine("# À régénérer volontairement quand une phase de la refonte change le comportement, jamais pour masquer une régression.")
            appendLine("[metrics]")
            report.metrics.forEach { (key, value) -> appendLine("$key=$value") }
            appendLine("[failing-cases]")
            report.failingCases.forEach { appendLine(it) }
            appendLine("[changed-sentences]")
            report.changedSentences.forEach { appendLine(it) }
        }
        File(root, profile.baselinePath).writeText(text, Charsets.UTF_8)
    }

    class Baseline(val metrics: Map<String, Double>, val failingCases: Set<String>, val changedSentences: Set<String>)

    fun readBaseline(root: File, profile: Profile = FRENCH): Baseline? {
        val file = File(root, profile.baselinePath).takeIf { it.isFile } ?: return null
        val metrics = LinkedHashMap<String, Double>()
        val cases = LinkedHashSet<String>()
        val sentences = LinkedHashSet<String>()
        var section = ""
        for (line in file.readLines(Charsets.UTF_8)) {
            when {
                line.startsWith("#") || line.isBlank() -> {}
                line.startsWith("[") -> section = line
                section == "[metrics]" -> line.split('=').let { metrics[it[0]] = it[1].toDouble() }
                section == "[failing-cases]" -> cases += line
                section == "[changed-sentences]" -> sentences += line
            }
        }
        return Baseline(metrics, cases, sentences)
    }
}

/**
 * `main [--lang=<code>] [--engine=legacy] [--write-baseline] [--latency]` : affiche le rapport du banc (fr par défaut ; en, es, de,
 * it, pt, nl, pl, ro, cs, hu, sv, da, nb, fi). `--engine=legacy` : moteur de recherche d'origine (avant l'étape 4 du plan du
 * 18/12/2026), référence `baseline-engine-legacy.txt`. `--latency` : seulement les temps de l'étape 6 ([LatencyBench]).
 */
fun main(args: Array<String>) {
    val root = AutocorrectBench.findRoot(File(System.getProperty("user.dir")))
    val legacy = "--engine=legacy" in args
    if (legacy) AutocorrectBench.engine = SearchEngine.LEGACY
    val chosen = profileFor(args)
    val profile = if (legacy) AutocorrectBench.withLegacyEngineBaseline(chosen) else chosen
    if ("--latency" in args) {
        println(LatencyBench.report(AutocorrectBench.dictionaryFor(root, profile), profile.code))
        return
    }
    val report = AutocorrectBench.run(root, profile)
    println(report.render())
    if ("--write-baseline" in args) {
        AutocorrectBench.writeBaseline(root, report, profile)
        println("Référence écrite dans ${profile.baselinePath}")
    }
}

private fun profileFor(args: Array<String>): AutocorrectBench.Profile =
    when {
        "--lang=en-legacy" in args -> AutocorrectBench.ENGLISH_LEGACY
        "--lang=en" in args -> AutocorrectBench.ENGLISH
        "--lang=es" in args -> AutocorrectBench.SPANISH
        "--lang=de" in args -> AutocorrectBench.GERMAN
        "--lang=it" in args -> AutocorrectBench.ITALIAN
        "--lang=pt" in args -> AutocorrectBench.PORTUGUESE
        "--lang=nl" in args -> AutocorrectBench.DUTCH
        "--lang=it-legacy" in args -> AutocorrectBench.ITALIAN_LEGACY
        "--lang=pt-legacy" in args -> AutocorrectBench.PORTUGUESE_LEGACY
        "--lang=nl-legacy" in args -> AutocorrectBench.DUTCH_LEGACY
        else -> args.firstOrNull { it.startsWith("--lang=") }?.removePrefix("--lang=")?.let { AutocorrectBench.ADDED[it] }
            ?: AutocorrectBench.FRENCH
    }
