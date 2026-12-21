package fr.junade.taipo

import android.content.Context
import android.os.SystemClock
import android.view.inputmethod.InputConnection
import fr.junade.taipo.diagnostic.TypingJournal
import fr.junade.taipo.dictionary.AutocorrectStats
import fr.junade.taipo.dictionary.Autocorrection
import fr.junade.taipo.dictionary.ContextualCorrection
import fr.junade.taipo.dictionary.CorrectionHabitsProvider
import fr.junade.taipo.dictionary.CorrectionHistory
import fr.junade.taipo.dictionary.DecisionTrace
import fr.junade.taipo.dictionary.Dictionary
import fr.junade.taipo.dictionary.DictionaryFiles
import fr.junade.taipo.dictionary.DictionaryLoader
import fr.junade.taipo.dictionary.HabitContext
import fr.junade.taipo.dictionary.HabitSignals
import fr.junade.taipo.dictionary.NgramModel
import fr.junade.taipo.dictionary.TypedTouches
import fr.junade.taipo.dictionary.WordSuggestion
import fr.junade.taipo.dictionary.download.BigramDownloadWorker
import fr.junade.taipo.dictionary.download.DictionaryDownloadScheduler
import fr.junade.taipo.dictionary.download.DictionaryDownloadState
import fr.junade.taipo.dictionary.download.DictionaryDownloadTracker
import fr.junade.taipo.journal.DecisionOrigin
import fr.junade.taipo.suggestion.EmailText
import fr.junade.taipo.suggestion.EmojiSuggesterLoader
import fr.junade.taipo.suggestion.NextWordModel
import fr.junade.taipo.suggestion.NextWordProvider
import fr.junade.taipo.suggestion.NextWordSlots
import fr.junade.taipo.suggestion.WordText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Nombre de caractères avant le curseur récupérés pour la majuscule automatique (1.2) et le dictionnaire local (1.3). */
internal const val TEXT_CONTEXT_LOOKBEHIND = 50

/**
 * Correction à appliquer à la fin du texte avant le curseur : supprimer [deleteCount] caractères avant le curseur,
 * puis insérer [insert]. Peut couvrir plus que le mot qui vient d'être tapé (le mot précédent est revu à rebours).
 */
class AutocorrectionEdit(val deleteCount: Int, val insert: String)

/**
 * Bande de suggestions (stories 1.16 et 1.17) : mots du dictionnaire pendant la frappe d'un mot, mots
 * probables après une espace (prédiction apprise sur l'appareil), emoji suggéré ; apprentissage du mot
 * suivant ; préchargement des dictionnaires (lot 1.4) et correction du dictionnaire pour l'autocorrection.
 * Extrait de `TaipoIme` au lot 2.3 de la revue de code, sans changement de comportement.
 *
 * Reste dans l'IME : le routage des touches (champ et mode prompt), les touches sur un mot ou un emoji
 * suggéré, l'application et l'annulation de l'autocorrection, qui écrivent dans le champ ou le prompt.
 *
 * Tout ce qui touche à l'IME passe par [Host]. Toutes les méthodes sont à appeler depuis le thread principal.
 */
class SuggestionController(
    context: Context,
    private val scope: CoroutineScope,
    private val host: Host,
) {

    /**
     * Revue de code (performance) : un seul calcul de la bande de mots à la fois (file sur un fil du pool de calcul). Les
     * calculs dépassés ne tournent plus en parallèle des nouveaux : moins de processeur et de batterie en frappe rapide.
     */
    private val suggestionDispatcher = Dispatchers.Default.limitedParallelism(1)

    /** Ce que la bande de suggestions demande à l'IME. */
    interface Host {
        fun inputConnection(): InputConnection?

        /** Le mode prompt est actif : texte, curseur et barre sont ceux du prompt, pas du champ de l'application. */
        fun promptActive(): Boolean

        fun promptTextBeforeCursor(): String

        fun promptTextAfterCursor(): String

        fun barReady(): Boolean

        fun language(): KeyboardLanguage

        fun isRecording(): Boolean

        fun isCorrectionInProgress(): Boolean

        fun isEmojiPanelVisible(): Boolean

        fun isClipboardPanelVisible(): Boolean

        fun hasSelection(): Boolean

        fun isInputViewShown(): Boolean

        /** Mots du dictionnaire personnel (jamais corrigés, candidats de correction). */
        fun personalWords(): List<String>

        /** Affiche l'emoji suggéré (barre du haut, ou barre du prompt en mode prompt). */
        fun showEmoji(emoji: String?)

        /** Affiche les mots suggérés (barre du haut, ou barre du prompt en mode prompt). */
        fun showWords(words: List<WordSuggestion?>)

        /** Vide les deux barres, et fait suivre la puce de collage. */
        fun clearBars()

        /** Un mot touché pendant la dictée attend sa correction : la bande propose ses alternatives malgré l'écoute. */
        fun voiceWordPicked(): Boolean = false
    }

    private val appContext = context.applicationContext

    /** Dictionnaire téléchargé pendant que le clavier est ouvert : la langue active se charge sans attendre le prochain champ. */
    private val dictionaryDownloadListener = DictionaryDownloadTracker.Listener { language, state ->
        if (state == DictionaryDownloadState.Installed) {
            scope.launch(Dispatchers.Main) { if (language == host.language()) preloadDictionaries() }
        }
    }

    init {
        DictionaryDownloadTracker.addListener(dictionaryDownloadListener)
    }

    /** À appeler à la destruction du service. */
    fun release() {
        DictionaryDownloadTracker.removeListener(dictionaryDownloadListener)
    }

    // Story 1.16 : emoji suggéré d'après le dernier mot (4e emplacement de la barre de suggestions).
    private val emojiSuggester by lazy { EmojiSuggesterLoader.get(appContext) }

    /** Emoji actuellement proposé, s'il y en a un. */
    var currentEmojiSuggestion: String? = null
        private set

    /** Prédiction du mot suivant d'après les habitudes d'écriture (apprentissage local, chiffré). */
    val nextWords by lazy { NextWordProvider.repository(appContext) }

    /** Faux dans les champs sans suggestions et quand l'application demande de ne pas apprendre (mode privé). */
    var learningAllowed = true

    /** Habitudes de correction : comptées (phase 2), refus après 2 annulations (phase 3), départage de candidats à distance égale (phase 4). */
    val correctionHabits by lazy { CorrectionHabitsProvider.repository(appContext) }
    private val habitSignals by lazy { HabitSignals(correctionHabits.habits) }

    /**
     * Phase 6 : compteurs de décision et de latence de l'autocorrection, pour ajuster les seuils à l'usage (logcat, filtre
     * `SuggestionController`). Builds debug seulement : null en release, donc aucun coût et aucune trace. Jamais de texte
     * saisi, seulement des nombres et des types (voir [AutocorrectStats]).
     */
    private val autocorrectStats: AutocorrectStats? = if (BuildConfig.DEBUG) AutocorrectStats() else null

    // Écrit le rapport des compteurs dans logcat tous les STATS_LOG_EVERY mots examinés, ou tout de suite si [force].
    private fun logAutocorrectStats(force: Boolean) {
        val stats = autocorrectStats ?: return
        if (!force && stats.wordCount() % STATS_LOG_EVERY != 0L) return
        stats.report().forEach { AppLog.d(TAG, it) }
    }

    // Réglage « Apprendre de mes habitudes », relu à chaque champ.
    private var habitLearningEnabled = KeyboardPreferences.DEFAULT_HABIT_LEARNING

    /** Compter les habitudes : mêmes interdictions que la prédiction du mot suivant (champ sensible, navigation privée) + le réglage. */
    private val habitsAllowed: Boolean get() = learningAllowed && habitLearningEnabled

    /**
     * Les adresses e-mail peuvent être apprises et proposées dans ce champ : texte libre ou champ d'adresse e-mail (là où
     * elles servent le plus, alors que les autres suggestions y sont coupées), jamais mot de passe, adresse web ni
     * navigation privée. Relu à chaque champ (faux tant qu'il n'a pas été posé).
     */
    var emailFieldAllowed = false

    /** Le champ est un champ d'adresse e-mail : les adresses y sont proposées dès la première lettre. */
    var isEmailAddressField = false

    // Adresses : mêmes interdictions que les habitudes, plus le réglage « Apprendre de mes habitudes ».
    private val emailsAllowed: Boolean get() = emailFieldAllowed && habitLearningEnabled

    // Dernière adresse retenue, tant que rien n'a été tapé depuis : évite de la compter deux fois (retour à la ligne puis sortie du champ).
    private var lastEmailRecorded: String? = null

    // Une touche du clavier a été pressée dans ce champ : seul du texte tapé (pas collé ni rempli par une appli) est retenu à la sortie du champ.
    private var typedInField = false

    // Texte avant le curseur lu au dernier rafraîchissement dans le champ de l'application (29/11/2026) : à la sortie du champ
    // (champ suivant touché, action « Suivant »), l'application ne répond souvent plus sur le champ quitté ; [finishField] s'en sert
    // alors pour retenir l'adresse tapée en dernier.
    private var lastFieldTextBefore: String? = null

    /** À appeler à chaque nouveau champ, une fois [learningAllowed] à jour : relit le réglage et oublie les corrections en cours. */
    fun refreshHabitLearning(enabled: Boolean) {
        habitLearningEnabled = enabled
        habitSignals.reset() // une correction suivie dans un autre champ (ou quand l'apprentissage est interdit) ne se compte pas
    }

    /**
     * Une autocorrection vient d'être appliquée (à signaler avant [learnFromTyping] de la même touche) :
     * [original] (fin de [textBeforeCursor]) a été remplacé par [corrected].
     */
    fun habitAutocorrectionApplied(textBeforeCursor: String, original: String, corrected: String) {
        autocorrectStats?.confirmApplied() // phase 6 (debug) : cette correction est celle qu'une annulation défera
        if (!habitsAllowed) return
        habitSignals.autocorrectionApplied(host.language(), textBeforeCursor, original, corrected)
    }

    /**
     * Phase 4 : habitudes à consulter pour départager des corrections à distance égale (acceptée, puis contexte, puis
     * usage), pour le mot qui termine [textBeforeCursor]. Null si l'apprentissage est désactivé ou interdit dans ce
     * champ : la correction est alors celle d'avant. Le contexte est le mot qui précède, d'après les bigrammes du mot suivant.
     */
    private fun habitContextFor(textBeforeCursor: String): HabitContext? {
        if (!habitsAllowed) return null
        val before = textBeforeCursor.dropLast(WordText.trailingWord(textBeforeCursor).length)
        // Un ou deux mots de contexte : les paires et les triplets (tournures habituelles) du modèle du mot suivant.
        val context = HabitContext.contextOf(before, truncated = textBeforeCursor.length >= TEXT_CONTEXT_LOOKBEHIND)
        return HabitContext(correctionHabits.habits, host.language(), nextWords.model, context?.first, context?.second)
    }

    /** L'utilisateur vient d'annuler une autocorrection. */
    fun habitAutocorrectionUndone(original: String, corrected: String) {
        autocorrectStats?.recordUndone() // phase 6 (debug)
        TypingJournal.undone(original, corrected) // journal de frappe (debug, éteint par défaut)
        if (!habitsAllowed) return
        if (habitSignals.autocorrectionUndone(original, corrected)) onHabitsChanged()
    }

    private fun onHabitsChanged() {
        correctionHabits.markDirty()
        // Compteurs de debug uniquement (builds debug) : jamais de texte saisi.
        AppLog.d(
            TAG,
            "Habitudes : annulations=${habitSignals.recordedUndos} acceptations=${habitSignals.recordedAccepted} " +
                "usages=${habitSignals.recordedUsages} adresses=${habitSignals.recordedEmails} entrées=${correctionHabits.habits.size()}",
        )
    }

    /** Faux dans les champs sans suggestions (mot de passe, e-mail, URL, nombre...), relu à chaque champ. */
    var suggestionsAllowed = true

    /** Faux dans les champs sans emoji suggérés (adresse web...), relu à chaque champ. */
    var emojiAllowed = true

    /**
     * Faux dans les champs où les mots sont proposés sans autocorrection (adresse web...), relu à chaque champ : la correction
     * y est affichée comme une simple suggestion (poids normal), qui ne remplace rien à l'espace. Le mode prompt n'est pas concerné.
     */
    var autocorrectsInField = true

    // Story 1.17 : mots suggérés d'après le mot en cours de frappe (3 premiers emplacements).
    var currentWordSuggestions: List<WordSuggestion?> = emptyList()
        private set

    // Entrée de la dernière mise à jour des suggestions : évite de tout recalculer quand la même
    // mise à jour est demandée deux fois de suite (touche puis onUpdateSelection).
    private var lastSuggestionInput: SuggestionInput? = null

    // Lot 1.4 : les mots du dictionnaire sont calculés hors du thread principal, « le dernier gagne » :
    // chaque nouvelle demande annule la précédente, et un résultat périmé n'est jamais affiché.
    private var suggestionJob: Job? = null

    @Volatile // lu par le calcul en arrière-plan pour abandonner une demande dépassée
    private var suggestionSequence = 0

    private data class SuggestionInput(
        val text: String,
        val language: KeyboardLanguage,
        val available: Boolean,
        /** Suite du mot après le curseur (curseur placé dans un mot) : changer de position dans le mot relance le calcul. */
        val wordAfter: String,
        /** Curseur posé sur un mot déjà écrit (et non en train d'en taper un) : mêmes lettres, autres propositions. */
        val placement: Boolean,
        /** Adresses e-mail proposables (champ et réglage) : en changer relance le calcul. */
        val emailAvailable: Boolean,
    )

    // Mots corrigés par l'autocorrection pendant cette saisie : curseur posé sur l'un d'eux, l'emplacement de gauche
    // propose de revenir à la forme d'origine.
    private val correctionHistory = CorrectionHistory()

    // Instant de la dernière touche du clavier : tant qu'elle est récente, le curseur « suit » la frappe ; sinon il a été posé.
    private var lastTypingAt = 0L

    /**
     * Position des derniers appuis dans leurs touches (04/12/2026, comme Gboard) : l'autocorrection et la bande la lisent pour
     * le mot qui précède le curseur, s'il vient d'être tapé tel quel (voir [TouchTrail]).
     */
    private val touchTrail = TouchTrail()

    /** Faux : l'autocorrection ignore la position des appuis (comparaison en debug, voir [KeyboardPreferences.isTouchPositionEnabled]). */
    var touchPositionsEnabled = true

    /** Touche [action] saisie par un appui à [offset] du centre de sa touche (null : position inconnue), avant son traitement. */
    fun recordKeyTouch(action: KeyAction, offset: TypedTouches.Offset?, rowHeightInKeyWidths: Float) {
        when (action) {
            is KeyAction.TypeChar ->
                if (WordText.isWordChar(action.char)) touchTrail.typed(action.char, offset, rowHeightInKeyWidths) else touchTrail.boundary()
            KeyAction.Backspace -> touchTrail.backspace()
            KeyAction.Space, KeyAction.Enter -> touchTrail.boundary()
            else -> Unit // Maj, changement de page, emoji... : le texte ne change pas
        }
    }

    /** Texte changé autrement que par la frappe (nouveau champ, mot glissé) : les positions retenues ne valent plus. */
    fun forgetKeyTouches() = touchTrail.clear()

    /** Une touche du clavier vient d'être pressée : le curseur qui bouge ensuite suit la frappe, il n'a pas été posé. */
    fun markTyping() {
        lastTypingAt = SystemClock.uptimeMillis()
        // Les touches tapées dans le prompt ne disent rien du texte du champ de l'application.
        if (!host.promptActive()) typedInField = true
        lastEmailRecorded = null
    }

    private fun plainIfNoAutocorrect(words: List<WordSuggestion?>, promptActive: Boolean): List<WordSuggestion?> {
        if (autocorrectsInField || promptActive) return words
        return words.map {
            if (it != null && it.kind == WordSuggestion.Kind.AUTOCORRECTION) it.copy(kind = WordSuggestion.Kind.COMPLETION) else it
        }
    }

    /** Une touche du clavier a été pressée il y a peu : le curseur suit la frappe, il n'a pas été posé par un toucher. */
    fun typedRecently(): Boolean = SystemClock.uptimeMillis() - lastTypingAt <= TYPING_WINDOW_MS

    /** Retient qu'[original] (tel que tapé) a été remplacé par [corrected] (voir [CorrectionHistory.record]). */
    fun recordCorrection(original: String, corrected: String) = correctionHistory.record(original, corrected)

    /**
     * Retient une autocorrection qui vient d'être appliquée à [textBeforeCursor] (voir [CorrectionHistory.recordEdit]) :
     * [edit] ne couvre que la fin des mots modifiés, l'historique garde les mots entiers tels que tapés.
     */
    fun recordCorrection(textBeforeCursor: String, edit: AutocorrectionEdit) =
        correctionHistory.recordEdit(textBeforeCursor, edit.deleteCount, edit.insert)

    /** Oublie la dernière entrée : la prochaine demande recalcule tout (nouveau champ). */
    fun invalidate() {
        pinned = null
        lastSuggestionInput = null
        correctionHistory.clear()
        typedInField = false
        lastEmailRecorded = null
        lastFieldTextBefore = null
    }

    /**
     * Stories 1.16 et 1.17 : met à jour les suggestions de la barre (mots et emoji) d'après le texte
     * avant le curseur. Rien n'est proposé quand le panneau emoji est ouvert, pendant une dictée ou
     * une correction, avec une sélection, ou dans un champ sans suggestions.
     *
     * Pendant la frappe d'un mot (le curseur suit une lettre, et la lettre suivante, s'il y en a une,
     * n'appartient pas au même mot), les mots sont ceux du dictionnaire (complétions, autocorrection).
     * Après une espace, ce sont les mots qui suivent le plus souvent ce qui précède, d'après les
     * habitudes d'écriture apprises sur l'appareil, complétés par les bigrammes livrés avec le dictionnaire
     * (le dictionnaire reste fixe). L'emoji du dernier
     * mot reste proposé après lui (story 1.16) ; à défaut, l'emoji qui suit habituellement ce contexte.
     */
    fun refresh(textBeforeCursor: String) {
        if (!host.promptActive()) lastFieldTextBefore = textBeforeCursor
        if (!host.barReady()) return
        // Saisie par glissement : les autres mots possibles restent affichés tant que le mot glissé est juste avant le curseur.
        pinned?.let { p ->
            if (textBeforeCursor.endsWith(p.suffix)) {
                publishSuggestions(null, p.words)
                return
            }
            unpinWords()
        }
        val language = host.language()
        // Le prompt est un champ de texte libre : ni le type du champ de l'application ni sa sélection n'y comptent.
        val promptActive = host.promptActive()
        // Mot touché pendant la dictée : la bande propose ses alternatives (pas d'emoji, d'adresse ni de mot suivant).
        val voiceWordPick = host.isRecording() && host.voiceWordPicked()
        val idle = (!host.isRecording() || voiceWordPick) &&
            !host.isCorrectionInProgress() &&
            !host.isEmojiPanelVisible() &&
            !host.isClipboardPanelVisible() &&
            (promptActive || !host.hasSelection())
        val available = (promptActive || suggestionsAllowed) && idle
        val emailAvailable = emailsAllowed && idle && !voiceWordPick
        val wordAfter = if (available) wordAfterCursor() else ""
        // Curseur dans un mot, ou posé là sans frappe récente : le mot est déjà écrit, on propose des alternatives.
        val placement = voiceWordPick || wordAfter.isNotEmpty() || SystemClock.uptimeMillis() - lastTypingAt > TYPING_WINDOW_MS
        val input = SuggestionInput(textBeforeCursor, language, available, wordAfter, placement, emailAvailable)
        if (input == lastSuggestionInput) return
        lastSuggestionInput = input
        cancelPendingSuggestions()
        val sequence = suggestionSequence

        // Adresse e-mail en cours de frappe : proposée seule si c'est clairement une adresse (« @ » tapé, champ d'adresse),
        // sinon dans le dernier emplacement, à côté des mots (placement : curseur posé sur un mot, rien n'est proposé).
        val emailChoice = emailChoiceFor(textBeforeCursor, usable = emailAvailable, placement = placement)
        if (publishExclusiveEmails(emailChoice)) return
        val emailSuggestion = emailChoice?.suggestions?.first()

        var emoji = if (available && emojiAllowed && !voiceWordPick) emojiSuggester.suggest(textBeforeCursor, language) else null
        val typed = if (available) typedWordForSuggestions(textBeforeCursor, wordAfter) else ""
        if (typed.isNotEmpty()) {
            // Mot en cours de frappe : complétions et autocorrection du dictionnaire, calculées hors du
            // thread principal. L'emoji s'affiche tout de suite, les mots dès que le calcul est fini.
            val dictionary = DictionaryLoader.peek(language)
            if (dictionary == null) {
                // Dictionnaire pas encore chargé : pas de mots (onDictionariesLoaded relance le calcul).
                publishSuggestions(emoji, withEmail(List(Dictionary.SUGGESTION_LIMIT) { null }, emailSuggestion))
                return
            }
            val personalWords = host.personalWords()
            val habits = habitContextFor(textBeforeCursor) // lu ici (thread principal), consulté pendant le calcul
            // Texte avant le curseur jusqu'au mot entier (partie après le curseur comprise), pour lire l'auxiliaire qui le précède.
            val textUpToWord = textBeforeCursor.dropLast(WordText.trailingWord(textBeforeCursor).length) + typed
            // Mot précédent : le même que celui que lit l'autocorrection (Autocorrection.correctedText), pour que le gras soit ce qui sera appliqué.
            val previousWord = NgramModel.previousWordOf(textBeforeCursor.dropLast(WordText.trailingWord(textBeforeCursor).length))
            // Position des appuis du mot en cours (lue ici, sur le thread principal) : la même que lira l'autocorrection.
            val touches = if (placement || !touchPositionsEnabled) null else touchTrail.touchesFor(typed)
            val french = language == KeyboardLanguage.FR
            val truncated = textBeforeCursor.length >= TEXT_CONTEXT_LOOKBEHIND
            currentWordSuggestions = emptyList() // un appui sur un mot périmé est ignoré
            publishEmoji(emoji)
            suggestionJob = scope.launch(suggestionDispatcher) {
                // Frappe plus rapide que le calcul : une demande déjà dépassée n'est pas calculée du tout. La recherche du
                // dictionnaire ne s'interrompt pas en cours de route ; avec un seul calcul à la fois, au plus un calcul périmé
                // finit pendant qu'on tape, au lieu de plusieurs en parallèle.
                if (sequence != suggestionSequence) return@launch
                val suggestionsStarted = if (autocorrectStats != null) System.nanoTime() else 0L
                val compound = if (language == KeyboardLanguage.DE &&
                    !placement &&
                    wordAfter.isEmpty()
                ) {
                    compoundSuggestion(dictionary, textBeforeCursor, typed)
                } else {
                    null
                }
                val words = traced(Sections.SUGGESTIONS) {
                    // Correction de contexte du mot (« ils on » -> « ont », « il a observe » -> « observé ») ou participe proposé : la
                    // même analyse que l'autocorrection, habitudes et refus compris (voir [ContextualCorrection.lastWordFix]).
                    val participle = if (french || language in CONTEXTUAL_LANGUAGES) {
                        ContextualCorrection.lastWordFix(textUpToWord, truncated, dictionary::frequencyOf, { habits }, language)
                    } else {
                        null
                    }
                    if (placement) {
                        dictionary.placementSlotsFor(
                            typed,
                            personalWords,
                            previousForm = correctionHistory.originalOf(typed),
                            habits = habits,
                            participle = participle,
                            previousWord = previousWord,
                        )
                    } else {
                        dictionary.suggestionSlotsFor(
                            typed,
                            personalWords = personalWords,
                            habits = habits,
                            participle = participle,
                            previousWord = previousWord,
                            touches = touches,
                        )
                    }
                }
                autocorrectStats?.recordLatency(AutocorrectStats.Section.SUGGESTIONS, System.nanoTime() - suggestionsStarted)
                withContext(Dispatchers.Main) {
                    if (sequence == suggestionSequence &&
                        promptActive == host.promptActive()
                    ) {
                        publishWords(withEmail(withCompound(plainIfNoAutocorrect(words, promptActive), compound), emailSuggestion))
                    }
                }
            }
            return
        }

        var words: List<WordSuggestion?> = emptyList()
        if (available && !voiceWordPick) {
            // Aucun mot en cours de frappe : mots (et emoji, si l'emoji du mot précédent n'en propose pas)
            // qui suivent le plus souvent ce qui précède, d'après les habitudes d'écriture.
            val prediction = predictNext(textBeforeCursor, wordAfter)
            words = prediction.words.map { WordSuggestion(it, WordSuggestion.Kind.PREDICTION) }
            if (emoji == null) emoji = prediction.emoji
            // Emplacements encore libres : mots qui suivent le plus souvent le mot précédent d'après les bigrammes du dictionnaire (rien
            // d'appris : aussi en navigation privée, comme les complétions). Calculés hors du thread principal (quelques milliers de
            // recherches), affichés à côté de ceux des habitudes, qui s'affichent tout de suite.
            val dictionary = DictionaryLoader.peek(language)
            val previous = if (wordAfter.isEmpty()) NgramModel.previousWordOf(textBeforeCursor) else null
            if (dictionary != null && previous != null && prediction.words.size < SuggestionStripView.WORD_SLOT_COUNT) {
                publishSuggestions(emoji, withEmail(words, emailSuggestion))
                val learned = prediction.words
                suggestionJob = scope.launch(suggestionDispatcher) {
                    if (sequence != suggestionSequence) return@launch
                    val fromDictionary = dictionary.predictionsAfter(previous, SuggestionStripView.WORD_SLOT_COUNT)
                    if (fromDictionary.isEmpty()) return@launch
                    val merged = NextWordSlots.merge(learned, fromDictionary, SuggestionStripView.WORD_SLOT_COUNT)
                        .map { WordSuggestion(it, WordSuggestion.Kind.PREDICTION) }
                    withContext(Dispatchers.Main) {
                        if (sequence == suggestionSequence && promptActive == host.promptActive()) publishWords(withEmail(merged, emailSuggestion))
                    }
                }
                return
            }
        }
        publishSuggestions(emoji, withEmail(words, emailSuggestion))
    }

    /** Adresses proposées pour ce que l'utilisateur tape ; [exclusive] : elles remplacent les mots de la bande. */
    private class EmailChoice(emails: List<String>, val exclusive: Boolean) {
        val suggestions: List<WordSuggestion> = emails.map { WordSuggestion(it, WordSuggestion.Kind.EMAIL) }
    }

    /** Vrai (et les adresses sont publiées, seules) si [choice] remplace les mots de la bande. */
    private fun publishExclusiveEmails(choice: EmailChoice?): Boolean {
        if (choice == null || !choice.exclusive) return false
        publishSuggestions(null, choice.suggestions)
        return true
    }

    /**
     * Adresses déjà tapées qui commencent comme le jeton qui touche le curseur, ou null si rien n'est pertinent :
     * jeton coupé au début de la fenêtre, curseur au milieu d'une adresse, jeton trop court (3 caractères dans un
     * texte libre pour ne pas encombrer la frappe d'un mot ordinaire ; une seule dans un champ d'adresse ou dès
     * qu'un « @ » est tapé) ou aucune adresse qui commence ainsi. [usable] : adresses proposables dans ce champ ;
     * [placement] : curseur posé sur un mot déjà écrit, rien n'est proposé (sauf dans un champ d'adresse e-mail).
     *
     * Champ d'adresse e-mail (06/12/2026) : les adresses sont proposées dès qu'il reçoit le focus, avant toute frappe
     * (les plus tapées d'abord), puis filtrées lettre après lettre.
     */
    private fun emailChoiceFor(textBeforeCursor: String, usable: Boolean, placement: Boolean): EmailChoice? {
        if (!usable) return null
        val emailField = isEmailAddressField && !host.promptActive()
        // Le focus vient d'arriver dans le champ (aucune frappe récente) : c'est un « placement », mais dans un champ
        // d'adresse e-mail c'est justement le moment de proposer les adresses.
        if (placement && !emailField) return null
        val token = EmailText.trailingToken(textBeforeCursor, truncated = textBeforeCursor.length >= TEXT_CONTEXT_LOOKBEHIND)
        if (token == null) {
            // Rien de commencé : champ vide, ou après un séparateur (plusieurs destinataires). Seulement dans un champ d'adresse.
            if (!emailField || !startsNewEmail(textBeforeCursor) || cursorInsideEmail()) return null
            val emails = correctionHabits.habits.topEmails(SuggestionStripView.WORD_SLOT_COUNT)
            return if (emails.isEmpty()) null else EmailChoice(emails, exclusive = true)
        }
        val clearlyAnEmail = '@' in token || emailField
        if (token.length < (if (clearlyAnEmail) 1 else MIN_EMAIL_PREFIX_LENGTH)) return null
        // Curseur placé dans une adresse déjà écrite : rien à compléter.
        if (cursorInsideEmail()) return null
        val emails = correctionHabits.habits.suggestEmails(token, SuggestionStripView.WORD_SLOT_COUNT)
        if (emails.isEmpty()) return null
        return EmailChoice(emails, exclusive = clearlyAnEmail)
    }

    /** Le caractère juste après le curseur appartient à une adresse : le curseur est dans une adresse déjà écrite. */
    private fun cursorInsideEmail(): Boolean = textAfterCursor().firstOrNull()?.let { EmailText.isEmailChar(it) } == true

    /** Le curseur est au début d'une adresse à taper : champ vide, ou après une espace, une virgule ou un point-virgule. */
    private fun startsNewEmail(textBeforeCursor: String): Boolean {
        val last = textBeforeCursor.lastOrNull() ?: return true
        return last.isWhitespace() || last == ',' || last == ';'
    }

    /**
     * Allemand : deux noms tapés à la suite (« Haus tür ») proposés réunis (« Haustür »). Le mot en cours de frappe [typed] est le second, le premier
     * le précède, séparé par une seule espace ; null si rien n'est à proposer. Disparaît dès l'espace qui suit le second mot : à toucher avant.
     */
    private fun compoundSuggestion(dictionary: Dictionary, textBeforeCursor: String, typed: String): WordSuggestion? {
        val first = WordText.wordBeforeSingleSpace(textBeforeCursor.dropLast(typed.length))
        if (first.isEmpty()) return null
        return dictionary.compoundMergeFor(first, typed)?.let { WordSuggestion(it, WordSuggestion.Kind.COMPOUND) }
    }

    /** [words] dont le dernier emplacement est pris par [compound] (s'il y en a un) : les deux premiers mots restent visibles. */
    private fun withCompound(words: List<WordSuggestion?>, compound: WordSuggestion?): List<WordSuggestion?> = withEmail(words, compound)

    /** [words] dont le dernier emplacement est pris par [email] (s'il y en a une) : les deux premiers mots restent visibles. */
    private fun withEmail(words: List<WordSuggestion?>, email: WordSuggestion?): List<WordSuggestion?> {
        if (email == null) return words
        val slots = MutableList<WordSuggestion?>(SuggestionStripView.WORD_SLOT_COUNT) { words.getOrNull(it) }
        slots[slots.size - 1] = email
        return slots
    }

    /** Mots imposés par la saisie par glissement ([pinWords]) : affichés tant que le texte avant le curseur finit par [suffix]. */
    private class PinnedWords(val suffix: String, val words: List<WordSuggestion?>)

    private var pinned: PinnedWords? = null

    /**
     * Saisie par glissement : affiche [words] (les autres mots possibles autour du mot glissé) à la place des suggestions
     * calculées, tant que le texte avant le curseur se termine par [suffix] (le mot glissé). Un appui sur l'un d'eux remplace le
     * mot glissé, comme une suggestion ordinaire.
     */
    fun pinWords(suffix: String, words: List<WordSuggestion?>) {
        pinned = PinnedWords(suffix, words)
        lastSuggestionInput = null
        cancelPendingSuggestions()
        if (host.barReady()) publishSuggestions(null, words)
    }

    /** Fin des mots imposés par la saisie par glissement : le prochain rafraîchissement recalcule les suggestions. */
    fun unpinWords() {
        if (pinned == null) return
        pinned = null
        lastSuggestionInput = null
    }

    /** Annule le calcul de suggestions en cours : son résultat, même terminé, ne sera pas affiché. */
    private fun cancelPendingSuggestions() {
        suggestionJob?.cancel()
        suggestionJob = null
        suggestionSequence++
    }

    private fun publishSuggestions(emoji: String?, words: List<WordSuggestion?>) {
        publishEmoji(emoji)
        publishWords(words)
    }

    private fun publishEmoji(emoji: String?) {
        currentEmojiSuggestion = emoji
        host.showEmoji(emoji)
    }

    private fun publishWords(words: List<WordSuggestion?>) {
        // Mots bloqués par l'utilisateur (« Retirer du dictionnaire ») : jamais proposés, le mot tapé reste.
        val shown = fr.junade.taipo.dictionary.BlockedWordFilter.slots(words, fr.junade.taipo.dictionary.BlockedWords.keys(appContext))
        currentWordSuggestions = shown
        host.showWords(shown)
    }

    /** Vide la bande de suggestions (panneau emoji, dictée ou correction en cours). */
    fun clear() {
        pinned = null
        lastSuggestionInput = null
        cancelPendingSuggestions()
        currentEmojiSuggestion = null
        currentWordSuggestions = emptyList()
        if (!host.barReady()) return
        host.clearBars()
    }

    /**
     * Charge le dictionnaire de la langue active en arrière-plan (lot 1.4) : lecture et indexation
     * (liste complète de la langue), jamais sur le thread principal.
     * Appelé à la création du service puis à chaque ouverture de champ : sans effet si la langue est déjà
     * chargée, et un changement de langue dans les paramètres charge la nouvelle langue ici.
     */
    fun preloadDictionaries() {
        val language = host.language()
        // Bigrammes facultatifs (mot précédent, point 1 de docs/autocorrection-roadmap.md) : téléchargés au mieux, une fois par processus.
        if (DictionaryFiles.isInstalled(appContext.filesDir, language)) BigramDownloadWorker.ensure(appContext, language)
        if (DictionaryLoader.isFullyLoaded(language)) return
        // Les dictionnaires ne sont plus dans l'APK : langue pas encore téléchargée (première utilisation, ou mise à jour
        // depuis une version qui les embarquait) = on lance le téléchargement ; le chargement suit à son arrivée.
        if (!DictionaryFiles.isInstalled(appContext.filesDir, language)) {
            DictionaryDownloadScheduler.ensure(appContext, language)
            // Audit UX-01 : en attendant, liste de démarrage embarquée (français, anglais), chargée en arrière-plan.
            if (DictionaryLoader.peek(language) == null && language in DictionaryLoader.STARTER_LANGUAGES) {
                scope.launch(Dispatchers.IO) {
                    if (DictionaryLoader.loadStarter(appContext, language)) withContext(Dispatchers.Main) { onDictionariesLoaded() }
                }
            }
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                // Index des complétions construit ici, en arrière-plan, plutôt qu'à la première lettre tapée.
                DictionaryLoader.forLanguage(appContext, language).warmSuggestionIndex()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                AppLog.w(TAG, "préchargement du dictionnaire $language", t)
            }
            withContext(Dispatchers.Main) { onDictionariesLoaded() }
        }
    }

    /** Un dictionnaire vient d'être chargé : les suggestions déjà demandées sans lui sont recalculées. */
    private fun onDictionariesLoaded() {
        if (!host.isInputViewShown() || !host.barReady()) return
        lastSuggestionInput = null
        val before = if (host.promptActive()) {
            host.promptTextBeforeCursor().takeLast(TEXT_CONTEXT_LOOKBEHIND)
        } else {
            host.inputConnection()?.getTextBeforeCursor(TEXT_CONTEXT_LOOKBEHIND, 0)?.toString().orEmpty()
        }
        refresh(before)
    }

    /** Mots et emoji probables après [textBeforeCursor] (qui doit finir par une espace), selon ce que le clavier a appris. */
    private fun predictNext(textBeforeCursor: String, wordAfter: String): NextWordModel.Prediction {
        if (!learningAllowed || textBeforeCursor.isEmpty()) return NextWordModel.Prediction.NONE
        // Curseur au milieu d'un mot : insérer un mot entier à cet endroit serait trompeur.
        if (wordAfter.isNotEmpty()) return NextWordModel.Prediction.NONE
        return nextWords.model.predict(
            textBeforeCursor,
            truncated = textBeforeCursor.length >= TEXT_CONTEXT_LOOKBEHIND,
            maxWords = SuggestionStripView.WORD_SLOT_COUNT,
        )
    }

    /**
     * Apprend, pour la prédiction du mot suivant, le dernier mot (ou emoji) terminé avant le curseur.
     * Appelé après une saisie de l'utilisateur uniquement (espace, retour à la ligne, suggestion ou emoji
     * touchés), jamais pour du texte dicté ou collé, ni dans un champ sans suggestions.
     */
    fun learnFromTyping(terminator: String = "") {
        if (host.isRecording() || host.isCorrectionInProgress()) return
        // Les adresses e-mail s'apprennent aussi dans les champs d'adresse, où les mots ne s'apprennent pas.
        if (!learningAllowed && !emailsAllowed) return
        val before: String
        if (host.promptActive()) {
            // Mode prompt : on apprend du texte du prompt, jamais de celui du champ de l'application.
            before = host.promptTextBeforeCursor().takeLast(TEXT_CONTEXT_LOOKBEHIND)
        } else {
            if (host.hasSelection()) return
            before = host.inputConnection()?.getTextBeforeCursor(TEXT_CONTEXT_LOOKBEHIND, 0)?.toString() ?: return
        }
        // [terminator] : séparateur à considérer comme tapé après le texte (envoi du prompt sans espace finale).
        val text = before + terminator
        val truncated = before.length >= TEXT_CONTEXT_LOOKBEHIND
        if (emailsAllowed) recordTypedEmail(text, truncated)
        if (!learningAllowed) return
        if (habitsAllowed && habitSignals.wordCompleted(host.language(), text, truncated)) onHabitsChanged()
        // Une adresse n'est pas une suite de mots : « jean.dupont@gmail.com » n'apprend pas « com » après un début de phrase.
        if (EmailText.completedEmail(text, truncated) != null) return
        val repository = nextWords
        if (repository.model.learn(text, truncated = truncated)) repository.markDirty()
    }

    /** Retient l'adresse que [textBeforeCursor] vient de terminer, une seule fois tant que rien n'est tapé de plus. */
    private fun recordTypedEmail(textBeforeCursor: String, truncated: Boolean) {
        val email = EmailText.completedEmail(textBeforeCursor, truncated) ?: return
        if (email == lastEmailRecorded) return
        if (habitSignals.emailCompleted(textBeforeCursor, truncated)) {
            lastEmailRecorded = email
            onHabitsChanged()
        }
    }

    /**
     * À appeler quand le clavier quitte un champ : une adresse tapée en dernier, sans espace ni retour à la ligne
     * après elle (champ d'adresse e-mail, formulaire de connexion), est retenue. Seulement si l'utilisateur a tapé
     * dans ce champ, jamais en mode prompt (le texte du champ n'est alors pas le sien).
     */
    fun finishField(readLiveText: Boolean = true) {
        logAutocorrectStats(force = true) // phase 6 (debug) : bilan à la sortie de chaque champ
        if (!typedInField || !emailsAllowed || host.promptActive()) return
        typedInField = false
        // Le champ quitté ne répond souvent plus (rien, ou vide) : le texte lu au dernier rafraîchissement le remplace.
        // [readLiveText] faux : la connexion est déjà celle du champ suivant, seul le texte retenu vaut.
        val live = if (readLiveText) host.inputConnection()?.getTextBeforeCursor(TEXT_CONTEXT_LOOKBEHIND, 0)?.toString() else null
        val before = live?.takeIf { it.isNotEmpty() } ?: lastFieldTextBefore ?: return
        lastFieldTextBefore = null
        // Terminée par une espace ou un retour à la ligne, elle a déjà été retenue à ce moment-là.
        if (before.isEmpty() || before.last().isWhitespace()) return
        recordTypedEmail(before, truncated = before.length >= TEXT_CONTEXT_LOOKBEHIND)
    }

    /** Texte juste après le curseur : dans le prompt en mode prompt, sinon dans le champ de l'application. */
    private fun textAfterCursor(): String =
        if (host.promptActive()) {
            host.promptTextAfterCursor().take(TEXT_CONTEXT_LOOKBEHIND)
        } else {
            host.inputConnection()?.getTextAfterCursor(TEXT_CONTEXT_LOOKBEHIND, 0)?.toString().orEmpty()
        }

    /** Suite du mot après le curseur (vide si le curseur est en fin de mot ou hors d'un mot). */
    private fun wordAfterCursor(): String = WordText.leadingWord(textAfterCursor())

    /**
     * Mot entier qui touche le curseur : ce qui le précède et ce qui le suit. Curseur en fin de mot, c'est le mot
     * en cours de frappe ; curseur placé dans un mot (tap), c'est le mot complet, pour proposer ses corrections.
     * Vide si le curseur n'est contre aucun mot.
     */
    private fun typedWordForSuggestions(textBeforeCursor: String, wordAfter: String): String =
        WordText.trailingWord(textBeforeCursor) + wordAfter

    /**
     * Autocorrection de la fin de [textBeforeCursor] au moment où un mot se termine : correction du dictionnaire pour
     * le mot qui vient d'être tapé, puis, en français, correction tenant compte des mots voisins (« a » / « à »,
     * homophones, infinitif / participe passé : voir [ContextualCorrection]), puis tournure habituelle. Tout est calculé
     * par [Autocorrection], la même chose que lit la bande de suggestions. Renvoie null s'il n'y a rien à changer.
     * [allowRetro] : autorise la révision du mot précédent (désactivée juste après une annulation de l'utilisateur).
     */
    fun autocorrectionFor(textBeforeCursor: String, allowRetro: Boolean): AutocorrectionEdit? {
        val word = WordText.trailingWord(textBeforeCursor)
        if (word.isEmpty()) return null
        // Une adresse e-mail en cours de frappe n'est jamais corrigée (« gmal », « com »...) : l'utilisateur la tape telle quelle.
        val token = EmailText.trailingToken(textBeforeCursor, truncated = textBeforeCursor.length >= TEXT_CONTEXT_LOOKBEHIND)
        if (token != null && token.indexOf('@') > 0) return null
        // Jamais d'attente du chargement sur le thread principal : tant que le dictionnaire n'est pas prêt, pas d'autocorrection.
        val dictionary = DictionaryLoader.peek(host.language()) ?: return null
        val personalWords = host.personalWords()
        val touches = if (touchPositionsEnabled) touchTrail.touchesFor(word) else null
        // Journal de frappe (debug, éteint par défaut) : la décision est notée, jamais dans le prompt.
        val journalTrace = if (TypingJournal.active && !host.promptActive()) DecisionTrace() else null
        val corrected = traced(Sections.AUTOCORRECTION) {
            Autocorrection.correctedText(
                textBeforeCursor = textBeforeCursor,
                textMayBeTruncated = textBeforeCursor.length >= TEXT_CONTEXT_LOOKBEHIND,
                allowRetro = allowRetro,
                dictionary = dictionary,
                personalWords = personalWords,
                // Corrections de contexte : chaque langue du clavier a sa table (FrenchConfusions, EnglishConfusions, SpanishConfusions, GermanConfusions,
                // ItalianConfusions, PortugueseConfusions, DutchConfusions).
                contextual = host.language() in CONTEXTUAL_LANGUAGES,
                habitsFor = { habitContextFor(it) },
                stats = autocorrectStats,
                language = host.language(),
                touches = touches,
                trace = journalTrace,
            )
        }
        logAutocorrectStats(force = false)
        val edit = editBetween(textBeforeCursor, corrected)
        if (journalTrace != null) {
            journalWord(textBeforeCursor, word, if (edit != null) corrected else textBeforeCursor, edit, journalTrace, touches)
        }
        return edit
    }

    /** Changement de [textBeforeCursor] en [corrected] ; null s'il n'y en a pas, ou s'il mène à un mot bloqué par l'utilisateur. */
    private fun editBetween(textBeforeCursor: String, corrected: String): AutocorrectionEdit? {
        if (corrected == textBeforeCursor) return null
        var common = 0
        val limit = minOf(corrected.length, textBeforeCursor.length)
        while (common < limit && corrected[common] == textBeforeCursor[common]) common++
        val removed = textBeforeCursor.substring(common)
        val inserted = corrected.substring(common)
        // Une correction vers un mot bloqué par l'utilisateur n'est pas faite : le mot tapé reste.
        val blocked = fr.junade.taipo.dictionary.BlockedWords.keys(appContext)
        if (fr.junade.taipo.dictionary.BlockedWordFilter.blocksCorrection(removed, inserted, blocked)) return null
        return AutocorrectionEdit(deleteCount = removed.length, insert = inserted)
    }

    /**
     * Journal de frappe (debug) : note le mot [word] qui finit [textBeforeCursor], devenu [output], avec l'origine de la décision.
     * Ce qui a fait pencher la décision (habitudes, mot précédent, appuis) est recalculé sur le fil du journal, jamais ici.
     */
    private fun journalWord(
        textBeforeCursor: String,
        word: String,
        output: String,
        edit: AutocorrectionEdit?,
        trace: DecisionTrace,
        touches: TypedTouches?,
    ) {
        val dictionary = DictionaryLoader.peek(host.language()) ?: return
        val before = textBeforeCursor.dropLast(word.length)
        val personalWords = host.personalWords()
        val habits = habitContextFor(textBeforeCursor)
        val previous = NgramModel.previousWordOf(before)
        TypingJournal.typed(
            language = host.language().tag,
            before = before,
            typed = word,
            result = WordText.trailingWord(output),
            strip = currentWordSuggestions.mapNotNull { it?.text },
            touches = touches,
            removed = edit?.let { textBeforeCursor.takeLast(it.deleteCount) },
            inserted = edit?.insert,
        ) {
            DecisionOrigin.of(trace, DecisionOrigin.Influence.measure(dictionary, word, personalWords, habits, previous, touches))
        }
    }

    /**
     * Journal de frappe (debug) : [picked] vient d'être touché dans la bande à la place de [typed], dont [typedBefore] est la partie
     * avant le curseur, à la fin de [textBeforeCursor].
     */
    fun journalPicked(textBeforeCursor: String, typedBefore: String, typed: String, picked: WordSuggestion) {
        if (!TypingJournal.active || host.promptActive()) return
        val touches = if (touchPositionsEnabled) touchTrail.touchesFor(typed) else null
        val before = textBeforeCursor.dropLast(typedBefore.length)
        val strip = currentWordSuggestions.mapNotNull { it?.text }
        TypingJournal.picked(host.language().tag, before, typed, picked.text, picked.kind.name, strip, touches)
    }

    private companion object {
        private const val TAG = "SuggestionController"

        /** Langues qui ont des règles de contexte (homophones, confusions de mots) : voir [ContextualCorrection]. */
        private val CONTEXTUAL_LANGUAGES = KeyboardLanguage.entries.toSet()

        /** Phase 6 (debug) : le rapport des compteurs de l'autocorrection est écrit dans logcat tous les 100 mots examinés. */
        private const val STATS_LOG_EVERY = 100L

        /** Durée après une touche pendant laquelle un curseur qui bouge est considéré comme suivant la frappe. */
        private const val TYPING_WINDOW_MS = 1_200L

        /** Caractères tapés avant de proposer une adresse e-mail dans un texte libre (sans « @ » ni champ d'adresse). */
        private const val MIN_EMAIL_PREFIX_LENGTH = 3
    }
}
