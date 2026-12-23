package fr.junade.taipo.dictionary

import android.content.Context
import fr.junade.taipo.AppLog
import fr.junade.taipo.KeyboardLanguage
import fr.junade.taipo.KeyboardPreferences
import fr.junade.taipo.Sections
import fr.junade.taipo.dictionary.search.SearchEngine
import fr.junade.taipo.dictionary.search.SearchSettings
import fr.junade.taipo.traced
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Charge le [Dictionary] correspondant à une [KeyboardLanguage] depuis les fichiers téléchargés
 * (`filesDir/dictionaries/`, voir [DictionaryFiles] : ils ne sont plus dans l'APK, le clavier les télécharge dès qu'une
 * langue est utilisée). Un fichier texte, une ligne « mot fréquence », triés par fréquence décroissante ; la fréquence
 * sert à départager les corrections, story 1.14). `<code>.txt` : liste COMPLÈTE de la langue (fr, en, es, de, it, pt, nl).
 * Repli : si la mémoire manque pour la liste complète, le chargeur la relit en ne gardant que les ~50 000 mots les plus
 * fréquents (fréquence >= [reducedMinFrequency]) au lieu de laisser le clavier sans dictionnaire.
 *
 * Listes complètes : deux seuils de fréquence ([MIN_FREQUENCY], [candidateMinFrequency], détail sur leurs
 * constantes) gardent la mémoire et la vitesse d'autocorrection proches de celles d'une liste de 50 000 mots.
 *
 * Résultat mis en cache par langue : le fichier n'est lu qu'une fois par processus IME. Une langue dont les fichiers ne sont
 * pas (encore) téléchargés n'est PAS mise en cache : le chargement reprend dès qu'ils sont là.
 *
 * Lot 1.4 de la revue de code : le chargement (lecture + indexation de dizaines de milliers de mots) est lent et ne
 * doit jamais se faire sur le thread principal. [forLanguage] est bloquant : il est réservé au
 * préchargement sur un thread d'arrière-plan. Le thread principal utilise [peek], qui ne bloque
 * jamais (null tant que la langue n'est pas chargée).
 */
object DictionaryLoader {

    private const val TAG = "DictionaryLoader"

    /**
     * Fréquence minimale d'un mot pour être retenu (valide, donc jamais « corrigé »). Les mots vus moins de 5 fois
     * dans le corpus sont surtout des fautes de frappe et des débris d'OCR : avec tous les mots, ~13 % des fautes
     * de frappe aléatoires tombaient sur un « mot » valide et n'étaient plus corrigées (~6 % à 5, ~2,5 % pour la
     * liste de 50 000 mots ; mesuré sur le français). 1 = tous les mots du fichier.
     */
    private const val MIN_FREQUENCY = 5L

    /**
     * Fréquence minimale d'un mot pour être proposé comme correction ou complétion : environ 50 000 mots par
     * langue (la fréquence du 50 000e mot de chaque liste, les corpus n'ayant pas la même taille). Les mots plus
     * rares restent valides mais ne sont jamais suggérés.
     */
    internal fun candidateMinFrequency(language: KeyboardLanguage): Long = when (language) {
        KeyboardLanguage.FR -> 100L
        KeyboardLanguage.EN -> 149L
        KeyboardLanguage.ES -> 142L // 08/11/2026 : listes alignées sur AOSP et LibreOffice (tools/align_open_lexicons.py), 50 000e mot
        KeyboardLanguage.DE -> 48L // idem
        KeyboardLanguage.IT -> 102L
        KeyboardLanguage.PT -> 91L
        KeyboardLanguage.NL -> 77L
        // 11/11/2026 : listes FrequencyWords alignées sur AOSP et LibreOffice (finnois : FrequencyWords seule), 50 000e mot.
        KeyboardLanguage.PL -> 219L
        KeyboardLanguage.RO -> 149L
        KeyboardLanguage.CS -> 194L
        KeyboardLanguage.HU -> 213L
        KeyboardLanguage.SV -> 41L
        KeyboardLanguage.DA -> 28L
        KeyboardLanguage.NB -> 18L
        KeyboardLanguage.FI -> 134L
    }

    /**
     * Seuil du repli mémoire ([reducedSourceFor]) : ~50 000 mots par langue (fréquence du 50 000e mot). Égal à
     * [candidateMinFrequency], sauf en français : l'enrichissement du 17/11/2026 (vocabulaire d'aujourd'hui) a relevé les
     * fréquences, et le seuil de proposition (100) y garde ~64 600 mots. Ce seuil reste à 100 pour proposer les mots récents
     * (« emojis », « fablab ») ; le repli, lui, ne garde que les ~50 000 plus fréquents.
     */
    internal fun reducedMinFrequency(language: KeyboardLanguage): Long = when (language) {
        KeyboardLanguage.FR -> 169L
        else -> candidateMinFrequency(language)
    }

    /** Fichier et seuils de fréquence d'une liste. */
    private class Source(val file: File, val minFrequency: Long = 0L, val candidateMinFrequency: Long = 0L)

    private val cache = ConcurrentHashMap<KeyboardLanguage, Dictionary>()

    /**
     * Audit UX-01 : liste de démarrage embarquée (les 40 000 mots les plus fréquents, `assets/dictionaries/starter/`), pour
     * chaque langue du clavier ([STARTER_LANGUAGES]). Elle sert tant que la liste complète
     * n'est pas téléchargée (installation hors connexion) : le clavier corrige et propose dès la première frappe. Jamais mise
     * dans [cache], pour que la liste complète la remplace.
     */
    private val starters = ConcurrentHashMap<KeyboardLanguage, Dictionary>()

    /**
     * Langues qui ont une liste de démarrage embarquée : toutes depuis le 19/11/2026 (es, de, it, pt et nl n'en avaient pas et ne
     * corrigeaient rien avant la fin du téléchargement, contrairement au français et à l'anglais).
     */
    val STARTER_LANGUAGES: Set<KeyboardLanguage> = KeyboardLanguage.entries.toSet()

    /** Chemin de la liste de démarrage dans les assets. */
    fun starterAssetPath(language: KeyboardLanguage): String = "dictionaries/starter/${language.tag}.txt"

    /** Dictionnaire déjà chargé pour [language], ou null. Ne bloque jamais et ne charge rien. */
    fun peek(language: KeyboardLanguage): Dictionary? = cache[language] ?: starters[language]

    /** La liste complète est chargée (pas seulement la liste de démarrage). */
    fun isFullyLoaded(language: KeyboardLanguage): Boolean = cache.containsKey(language)

    /**
     * Charge la liste de démarrage de [language] si la liste complète manque (hors du thread principal). Renvoie vrai si un
     * dictionnaire (de démarrage) est désormais disponible.
     */
    fun loadStarter(context: Context, language: KeyboardLanguage): Boolean {
        if (cache.containsKey(language) || starters.containsKey(language)) return true
        if (language !in STARTER_LANGUAGES) return false
        val dictionary = try {
            val bytes = context.assets.open(starterAssetPath(language)).use { it.readBytes() }
            Dictionary.withFrequencies(
                Dictionary.parseFrequencyBytes(bytes, MIN_FREQUENCY, expectedEntries = STARTER_ENTRIES),
                inflectionsFor(language),
                candidateMinFrequency(language),
                proximityOf(context, language),
                confidence = confidenceOf(language),
                accentPolicy = accentPolicyOf(language),
                search = searchOf(context, language),
                foreignWords = englishWordsFor(context, language),
            ).also {
                it.warmSearchIndex()
                it.warmUp()
            }
        } catch (e: java.io.IOException) {
            AppLog.w(TAG, "liste de démarrage $language illisible", e)
            return false
        }
        starters.putIfAbsent(language, dictionary)
        return true
    }

    /**
     * Oublie le dictionnaire chargé de [language] : il est relu au prochain préchargement (ouverture d'un champ). Appelé
     * quand la disposition de la langue change dans les paramètres, car la proximité des touches en dépend.
     */
    fun evict(language: KeyboardLanguage) {
        cache.remove(language)
    }

    /**
     * Oublie tous les dictionnaires chargés (listes complètes et de démarrage) : relus au prochain préchargement. Appelé quand le
     * moteur de recherche change (build debug, [KeyboardPreferences.isTrieSearchEnabled]).
     */
    fun evictAll() {
        cache.clear()
        starters.clear()
    }

    /** Charge (si besoin) et renvoie le dictionnaire : bloquant, à appeler hors du thread principal. */
    fun forLanguage(context: Context, language: KeyboardLanguage): Dictionary {
        cache[language]?.let { return it }
        synchronized(this) {
            cache[language]?.let { return it }
            // Fichiers pas (encore) téléchargés : on tape sans autocorrection ni suggestions (dictionnaire vide), sans le
            // mettre en cache.
            if (!DictionaryFiles.isInstalled(context.filesDir, language)) {
                return if (loadStarter(context, language)) starters.getValue(language) else emptyDictionary(context, language)
            }
            DictionaryFiles.deleteObsoleteBackup(context.filesDir, language)
            val dictionary = traced(Sections.DICTIONARY_LOAD) { loadWithReducedFallback(context, language) }
            cache[language] = dictionary
            starters.remove(language) // la liste complète remplace la liste de démarrage
            return dictionary
        }
    }

    /**
     * Écran de diagnostic (builds debug) : construit le dictionnaire complet de [language] comme pour le clavier, **sans le
     * mettre en cache** (pour mesurer sa mémoire et son temps de chargement) ; null si ses fichiers ne sont pas téléchargés.
     */
    internal fun buildUncachedForDiagnostic(context: Context, language: KeyboardLanguage, timings: LoadTimings? = null): Dictionary? =
        if (DictionaryFiles.isInstalled(context.filesDir, language)) load(context, language, sourceFor(context, language), timings) else null

    /**
     * Écran de diagnostic : durée de chaque étape d'un chargement ([buildUncachedForDiagnostic]), dans l'ordre où elles
     * s'exécutent. « construction » couvre le constructeur de [Dictionary] (tableaux des candidats, index par longueur,
     * contractions, formes accentuées, noms).
     */
    internal class LoadTimings {
        private val phases = LinkedHashMap<String, Long>()

        /** Étape -> durée en millisecondes. */
        val millis: Map<String, Long> get() = phases.mapValues { it.value / 1_000_000 }

        fun record(phase: String, nanos: Long) {
            phases[phase] = (phases[phase] ?: 0L) + nanos
        }
    }

    /** Exécute [block] et, si [timings] n'est pas null, y range sa durée sous [name]. Sans mesure : appel direct. */
    private inline fun <T> phase(timings: LoadTimings?, name: String, block: () -> T): T {
        if (timings == null) return block()
        val start = System.nanoTime()
        val result = block()
        timings.record(name, System.nanoTime() - start)
        return result
    }

    /** Écran de diagnostic : le fichier de la liste complète de [language] (qu'il soit téléchargé ou non). */
    internal fun fullListFile(context: Context, language: KeyboardLanguage): File = sourceFor(context, language).file

    /** Liste complète de [language] : `<code>.txt`. */
    private fun sourceFor(context: Context, language: KeyboardLanguage): Source =
        Source(DictionaryFiles.localFile(context.filesDir, language, DictionaryFile.FULL), MIN_FREQUENCY, candidateMinFrequency(language))

    /**
     * Repli de [language] : la même liste complète, mais seuls les mots de fréquence >= [reducedMinFrequency] sont gardés
     * (~50 000 mots, tous proposables en correction) ; ceux d'en dessous ne servaient surtout qu'à valider un mot tapé.
     */
    private fun reducedSourceFor(context: Context, language: KeyboardLanguage): Source =
        Source(DictionaryFiles.localFile(context.filesDir, language, DictionaryFile.FULL), reducedMinFrequency(language), candidateMinFrequency(language))

    private fun emptyDictionary(context: Context, language: KeyboardLanguage): Dictionary {
        AppLog.w(TAG, "dictionnaire $language pas encore téléchargé : saisie sans autocorrection ni suggestions")
        return Dictionary.withFrequencies(emptyMap(), inflectionsFor(language), 0L, proximityOf(context, language))
    }

    /**
     * Moteur de recherche des corrections de [language] (étape 4 du plan du 18/12/2026) : le nouveau ([SearchEngine.TRIE]), sauf si
     * le build debug a choisi l'ancien ([KeyboardPreferences.isTrieSearchEnabled]). Lettres voisines de l'espace lues dans la géométrie.
     */
    private fun searchOf(context: Context, language: KeyboardLanguage): SearchSettings {
        val engine = if (KeyboardPreferences(context).isTrieSearchEnabled) SearchEngine.TRIE else SearchEngine.LEGACY
        return SearchSettings.forLanguage(language, engine)
    }

    /** Proximité des touches de la disposition choisie pour [language] dans les paramètres. */
    private fun proximityOf(context: Context, language: KeyboardLanguage): KeyProximity =
        KeyProximityFactory.forLanguage(language, KeyboardPreferences(context).letterArrangementOf(language))

    /** Charge la liste complète ; si la mémoire manque, la recharge réduite aux mots proposables ([reducedSourceFor]). */
    private fun loadWithReducedFallback(context: Context, language: KeyboardLanguage): Dictionary =
        try {
            load(context, language, sourceFor(context, language))
        } catch (e: OutOfMemoryError) {
            AppLog.e(TAG, "mémoire insuffisante pour le dictionnaire $language : repli sur la liste réduite", e)
            load(context, language, reducedSourceFor(context, language))
        }

    private fun load(context: Context, language: KeyboardLanguage, source: Source, timings: LoadTimings? = null): Dictionary {
        var frequencies = phase(timings, "table") { readFile(source.file, source.minFrequency) }
        // Prénoms (et, en allemand, noms communs) avec leur majuscule (les listes de fréquence sont toutes en minuscules).
        var names = phase(timings, "noms") { readNames(context, language) }
        if (swissSpelling(language)) {
            phase(timings, "variantes suisses") {
                frequencies = GermanVariants.swissFrequencies(frequencies)
                names = GermanVariants.swissNames(names)
            }
        }
        // Proximité des touches de la disposition de la langue : départage les corrections à distance égale.
        val proximity = phase(timings, "proximité") { proximityOf(context, language) }
        val ngrams = phase(timings, "bigrammes") { readBigrams(context, language) }
        val dictionary = phase(timings, "construction") {
            Dictionary.withFrequencies(
                frequencies,
                inflectionsFor(language),
                source.candidateMinFrequency,
                proximity,
                properNames = names,
                confidence = confidenceOf(language),
                accentPolicy = accentPolicyOf(language),
                ngrams = ngrams,
                search = searchOf(context, language),
                foreignWords = phase(timings, "mots anglais") { englishWordsFor(context, language) },
            )
        }
        // Arbre du nouveau moteur de recherche construit ici, hors du thread principal (étape 6 du plan du 18/12/2026).
        phase(timings, "arbre de recherche") { dictionary.warmSearchIndex() }
        // Première correction et première bande préparées ici aussi (index paresseux, compilation du code).
        phase(timings, "préchauffage") { dictionary.warmUp() }
        return dictionary
    }

    /**
     * Mots anglais courants gardés tels quels dans les autres langues (`assets/dictionaries/english-words.txt`, voir
     * tools/english-words/build.sh) ; aucun pour l'anglais, ou si le fichier est illisible.
     */
    private fun englishWordsFor(context: Context, language: KeyboardLanguage): Map<String, Long> {
        if (language == KeyboardLanguage.EN) return emptyMap()
        return try {
            Dictionary.parseFrequencyBytes(context.assets.open(ENGLISH_WORDS_ASSET).use { it.readBytes() })
        } catch (e: java.io.IOException) {
            AppLog.w(TAG, "mots anglais illisibles : aucun gardé tel quel", e)
            emptyMap()
        }
    }

    /**
     * Bigrammes de [language] s'ils sont téléchargés (facultatifs, voir [DictionaryFiles.bigramFile]) ; sinon, ou si la mémoire
     * manque, aucun : l'autocorrection fonctionne alors sans le mot précédent, comme avant.
     */
    private fun readBigrams(context: Context, language: KeyboardLanguage): NgramModel {
        val file = DictionaryFiles.bigramFile(context.filesDir, language)
        if (language !in DictionaryFiles.BIGRAM_LANGUAGES || !file.isFile) return NgramModel.EMPTY
        return try {
            NgramModel.parseBytes(file.readBytes())
        } catch (e: OutOfMemoryError) {
            AppLog.e(TAG, "mémoire insuffisante pour les bigrammes $language : autocorrection sans contexte", e)
            NgramModel.EMPTY
        } catch (e: java.io.IOException) {
            AppLog.w(TAG, "bigrammes $language illisibles : autocorrection sans contexte", e)
            NgramModel.EMPTY
        }
    }

    /**
     * Allemand écrit à la suisse (phase 6) : la région du système est la Suisse ou le Liechtenstein, donc « ss » à la place de « ß » (voir
     * [GermanVariants]). Lu au chargement : un changement de région du système ne prend effet qu'au prochain chargement du dictionnaire
     * (redémarrage du clavier ou changement de langue, voir [evict]).
     */
    private fun swissSpelling(language: KeyboardLanguage): Boolean =
        language == KeyboardLanguage.DE && GermanVariants.usesSwissSpelling(java.util.Locale.getDefault().country)

    /**
     * Décision de déclenchement de l'autocorrection (phase 3) : chaque langue a la sienne, mesurée sur son banc (docs/autocorrection-bench.md,
     * docs/autocorrection-roadmap.md) ; l'espagnol garde des valeurs de départ.
     */
    private fun confidenceOf(language: KeyboardLanguage): CorrectionConfidence = when (language) {
        KeyboardLanguage.FR -> CorrectionConfidence.STANDARD
        KeyboardLanguage.EN -> CorrectionConfidence.ENGLISH
        KeyboardLanguage.ES -> CorrectionConfidence.SPANISH
        KeyboardLanguage.DE -> CorrectionConfidence.GERMAN
        KeyboardLanguage.IT -> CorrectionConfidence.ITALIAN
        KeyboardLanguage.PT -> CorrectionConfidence.PORTUGUESE
        KeyboardLanguage.NL -> CorrectionConfidence.DUTCH
        KeyboardLanguage.PL, KeyboardLanguage.RO, KeyboardLanguage.CS, KeyboardLanguage.HU,
        KeyboardLanguage.SV, KeyboardLanguage.DA, KeyboardLanguage.NB, KeyboardLanguage.FI,
        -> CorrectionConfidence.LATIN
    }

    /** Seuil des oublis d'accent de chaque langue (voir [AccentPolicy]) : l'accent distingue souvent deux mots justes (esta / está, e / è). */
    private fun accentPolicyOf(language: KeyboardLanguage): AccentPolicy =
        when (language) {
            KeyboardLanguage.ES -> AccentPolicy.SPANISH
            KeyboardLanguage.DE -> AccentPolicy.GERMAN
            KeyboardLanguage.IT -> AccentPolicy.ITALIAN
            KeyboardLanguage.PT -> AccentPolicy.PORTUGUESE
            KeyboardLanguage.NL -> AccentPolicy.DUTCH
            KeyboardLanguage.PL -> AccentPolicy.POLISH
            KeyboardLanguage.RO -> AccentPolicy.ROMANIAN
            KeyboardLanguage.CS -> AccentPolicy.CZECH
            KeyboardLanguage.HU -> AccentPolicy.HUNGARIAN
            KeyboardLanguage.SV, KeyboardLanguage.DA, KeyboardLanguage.NB, KeyboardLanguage.FI -> AccentPolicy.NORDIC
            KeyboardLanguage.FR, KeyboardLanguage.EN -> AccentPolicy.FRENCH
        }

    /** Prénoms de [language] : `names/<code>.txt`, un par ligne, « # » = commentaire. Absent : aucun nom. */
    private fun readNames(context: Context, language: KeyboardLanguage): List<String> {
        val file = DictionaryFiles.localFile(context.filesDir, language, DictionaryFile.NAMES)
        if (!file.isFile) return emptyList()
        return file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
        }
    }

    /** Formes régulières (pluriels, etc.) absentes des listes de fréquence : voir [InflectionRules]. */
    private fun inflectionsFor(language: KeyboardLanguage): InflectionRules = when (language) {
        KeyboardLanguage.FR -> InflectionRules.FRENCH
        KeyboardLanguage.EN -> InflectionRules.ENGLISH
        KeyboardLanguage.ES -> InflectionRules.SPANISH
        KeyboardLanguage.PT -> InflectionRules.PORTUGUESE
        KeyboardLanguage.DE -> InflectionRules.GERMAN
        // Néerlandais : « foto's » et mots composés (voir InflectionRules.DUTCH) ; italien : les formes fléchies sont dans la liste.
        KeyboardLanguage.NL -> InflectionRules.DUTCH
        KeyboardLanguage.IT -> InflectionRules.NONE
        // Langues ajoutées le 11/11/2026 : langues à déclinaisons, les formes fléchies courantes sont dans la liste.
        KeyboardLanguage.PL, KeyboardLanguage.RO, KeyboardLanguage.CS, KeyboardLanguage.HU,
        KeyboardLanguage.SV, KeyboardLanguage.DA, KeyboardLanguage.NB, KeyboardLanguage.FI,
        -> InflectionRules.NONE
    }

    /**
     * Revue de code (performance) : le fichier est lu d'un bloc et analysé sur ses octets ([Dictionary.parseFrequencyBytes]) :
     * aucune chaîne n'est créée pour les lignes écartées par [minFrequency] (près des deux tiers en français).
     */
    private fun readFile(file: File, minFrequency: Long): Map<String, Long> =
        Dictionary.parseFrequencyBytes(file.readBytes(), minFrequency, expectedEntries = (file.length() / BYTES_PER_KEPT_ENTRY).toInt())

    /** Estimation de la taille de la table : environ 35 octets de fichier par mot gardé (liste française, seuil 5). */
    private const val BYTES_PER_KEPT_ENTRY = 35L
    private const val STARTER_ENTRIES = 40_000

    /** Mots anglais courants gardés dans les autres langues (voir [englishWordsFor]). */
    private const val ENGLISH_WORDS_ASSET = "dictionaries/english-words.txt"
}
