package fr.junade.taipo

import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import fr.junade.taipo.analytics.Analytics
import fr.junade.taipo.analytics.AnalyticsEvents
import fr.junade.taipo.clipboard.ClipboardEditBridge
import fr.junade.taipo.clipboard.ClipboardItems
import fr.junade.taipo.clipboard.ClipboardPanelView
import fr.junade.taipo.clipboard.ClipboardPreview
import fr.junade.taipo.clipboard.ClipboardProvider
import fr.junade.taipo.clipboard.ClipboardReader
import fr.junade.taipo.clipboard.ClipboardSuggestionState
import fr.junade.taipo.clipboard.ImageAcceptance
import fr.junade.taipo.clipboard.PasteChipChoice
import fr.junade.taipo.clipboard.ScreenshotFinder
import fr.junade.taipo.clipboard.ScreenshotSuggestionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Smart Clipboard (épopée 2) : puce de collage après une copie récente (stories 2.2 et 2.3) ou une capture d'écran récente
 * (réglage optionnel, permission d'images ; la plus récente des deux est proposée), panneau
 * des copies récentes et des éléments épinglés (2.1, 2.5 à 2.9). Extrait de `TaipoIme` au lot 2.3
 * de la revue de code, sans changement de comportement.
 *
 * Tout ce qui touche à l'IME (champ de saisie, barre, clavier, autres panneaux) passe par [Host].
 * Toutes les méthodes sont à appeler depuis le thread principal.
 */
class ClipboardController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mainHandler: Handler,
    private val host: Host,
) {

    /** Ce que le presse-papiers demande à l'IME. */
    interface Host {
        fun showMessage(message: String)

        /** Message avec un bouton d'action ([action], qui appelle [onAction]) en plus de OK. */
        fun showMessageWithAction(message: String, action: String, onAction: () -> Unit)

        fun inputConnection(): InputConnection?

        /** Le champ de saisie courant (collage d'une capture d'écran : `commitContent` en a besoin). */
        fun editorInfo(): EditorInfo?

        /** Retour haptique d'un appui. */
        fun haptic()

        /** Son de touche (réglage « Son du clavier ») : appui sur une carte du panneau. */
        fun playKeySound(sound: KeySound)

        fun clearHighlight()

        /** Oublie l'autocorrection en attente (le texte collé la rend caduque). */
        fun clearPendingAutocorrection()

        /** Un collage vient d'avoir lieu : [inserted] a pris la place de [original] (la sélection, vide sinon) ; bouton Annuler. */
        fun recordUndoEdit(inserted: String, original: String)

        /** La barre du haut est créée (sinon la puce n'est pas mise à jour). */
        fun barReady(): Boolean

        fun collapseMenu()

        fun setClipboardPanelOpen(open: Boolean)

        fun setPasteSuggestion(preview: String?, sensitive: Boolean)

        fun isRecording(): Boolean

        fun isCorrectionInProgress(): Boolean

        fun isEmojiPanelVisible(): Boolean

        /** Referme le panneau emoji sans resynchroniser (le panneau presse-papiers prend sa place). */
        fun hideEmojiPanel()

        fun keyboardBottomInsetPx(): Int

        fun setKeyboardVisible(visible: Boolean)

        fun refreshRecentEmojiBar()

        fun clearSuggestions()

        /** Majuscule automatique, état des touches et barre : à resynchroniser après un collage ou la fermeture du panneau. */
        fun resyncKeyboard()

        /** Le champ affiché est un champ de mot de passe (audit SEC-01). */
        fun sensitiveFieldActive(): Boolean
    }

    private var panel: ClipboardPanelView? = null

    // Story 2.2 : puce de collage après une copie récente. Seule la dernière copie est gardée, en
    // mémoire vive ; l'expiration à 10 minutes (story 2.3) est planifiée avec [pasteExpiryRunnable].
    private val state = ClipboardSuggestionState(
        clock = { System.currentTimeMillis() },
        panelRetentionMillis = { ClipboardItems.historyRetentionMillis(PremiumPass.isActive) },
    )
    private val reader by lazy { ClipboardReader(context.applicationContext) { onClipboardChanged() } }
    private var currentPasteSuggestion: ClipboardSuggestionState.Suggestion? = null

    // Capture d'écran récente proposée au collage (réglage « Proposer les captures d'écran récentes »). Une seule puce est
    // affichée : la plus récente entre la copie de texte et la capture.
    private val screenshotState = ScreenshotSuggestionState(clock = { System.currentTimeMillis() })
    private val screenshotFinder by lazy { ScreenshotFinder(context.applicationContext) }
    private val keyboardPreferences by lazy { KeyboardPreferences(context.applicationContext) }
    private var currentScreenshotChip: ScreenshotSuggestionState.Shot? = null
    private var screenshotObserverRegistered = false
    private var screenshotJob: Job? = null
    private var screenshotPasteJob: Job? = null
    private val screenshotRefreshRunnable = Runnable { refreshScreenshot() }
    private val screenshotObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            // Plusieurs notifications par capture (fichier en cours d'écriture puis terminé) : une seule recherche, un peu après.
            mainHandler.removeCallbacks(screenshotRefreshRunnable)
            mainHandler.postDelayed(screenshotRefreshRunnable, SCREENSHOT_REFRESH_DELAY_MS)
        }
    }

    /** Types d'images acceptés par le champ courant (`EditorInfo.contentMimeTypes`), relus à chaque champ ; vide = texte seulement. */
    var fieldImageMimeTypes: List<String> = emptyList()

    /** Vrai entre l'ouverture et la fermeture d'un champ de texte ([startListening] / [stopListening]). */
    private var inputActive = false

    // Story 2.5 : éléments épinglés (base chiffrée séparée de celle du dictionnaire personnel).
    // Le dépôt est instancié dès la création du service : l'ouverture de la base (Keystore) est
    // asynchrone et doit être terminée avant la première ouverture du panneau.
    private val pinnedRepository by lazy { ClipboardProvider.repository(context.applicationContext) }

    // Story 2.9 : historique des copies (12 h, chiffré), dans la même base que les éléments épinglés.
    private val historyRepository by lazy { ClipboardProvider.historyRepository(context.applicationContext) }
    private var panelJob: Job? = null
    private val pasteExpiryRunnable = Runnable { refreshPasteSuggestion() }

    /** Faux dans les champs de mot de passe : la puce de collage y est masquée (story 10.1), relu à chaque champ. */
    var pasteAllowedInField = true

    /** Champ numérique (nombre, téléphone, date) : seule une copie qui y entre telle quelle est proposée ; null ailleurs. */
    var numericPasteField: fr.junade.taipo.clipboard.NumericPaste.Field? = null

    val isPanelVisible: Boolean
        get() = panel?.visibility == View.VISIBLE

    /** Une copie a été lue (diagnostic de la puce : aucun texte n'est journalisé). */
    val hasLastClip: Boolean get() = state.lastClip() != null

    val hasSuggestion: Boolean get() = state.suggestion() != null

    /**
     * Création du service : ouvre les bases chiffrées dès maintenant (asynchrone, doit être prête
     * avant la première ouverture du panneau) et branche le retour de l'écran de modification (2.6).
     */
    fun start() {
        pinnedRepository
        historyRepository
        // Les copies s'enregistrent dans l'historique pendant toute la vie du service, même sans champ actif : le clavier
        // par défaut peut lire le presse-papiers en arrière-plan, et sans cela une copie remplacée par la suivante
        // (faite hors d'un champ de texte) n'était jamais vue, donc absente du Smart Clipboard.
        reader.start()
        ClipboardEditBridge.onLastClipEdited = { text -> onLastClipEdited(text) } // story 2.6
    }

    /** Destruction du service. */
    fun release() {
        mainHandler.removeCallbacks(pasteExpiryRunnable)
        stopScreenshotWatch()
        screenshotState.clear()
        reader.stop()
        state.clear()
        ClipboardEditBridge.onLastClipEdited = null
        ClipboardEditBridge.lastClipText = null
    }

    /** Crée le panneau (masqué) : à ajouter à la hiérarchie de vues par l'IME. */
    fun createPanel(): ClipboardPanelView {
        val view = ClipboardPanelView(context)
        view.visibility = View.GONE
        view.setOnPasteListener { item -> onItemTapped(item) }
        view.setOnPinListener { item -> onItemPin(item) }
        view.setOnEditListener { item -> onItemEdit(item) }
        view.setOnLabelListener { item -> onItemLabel(item) }
        view.setOnDeleteLabelListener { item -> onItemDeleteLabel(item) }
        view.setOnDeleteListener { item -> onItemDelete(item) }
        panel = view
        return view
    }

    /** Un champ est actif : la puce et le panneau suivent les copies. Relecture à l'ouverture (le processus a pu être tué). */
    fun startListening() {
        inputActive = true
        reader.start() // déjà démarré par [start] ; sans effet sauf si l'écoute avait été coupée
        readClipboard()
        startScreenshotWatch()
    }

    /** Plus de champ actif : les copies continuent d'être enregistrées dans l'historique, mais plus de puce à rafraîchir. */
    fun stopListening() {
        inputActive = false
        mainHandler.removeCallbacks(pasteExpiryRunnable)
        stopScreenshotWatch()
        scope.launch(Dispatchers.IO) { screenshotFinder.purgeShared() } // audit UX-04 : copies de plus d'une heure
    }

    /** Le même bouton de la barre ouvre le panneau et, tant qu'il est ouvert (bouton coloré), le referme. */
    fun onPanelButtonClicked() {
        if (isPanelVisible) {
            host.haptic()
            hidePanel()
        } else {
            showPanel()
        }
    }

    // ------------------------------------------------------------------
    // Panneau Smart Clipboard (stories 2.1 et 2.5)
    // ------------------------------------------------------------------

    fun showPanel() {
        if (host.isRecording() || host.isCorrectionInProgress()) return
        val view = panel ?: return
        host.haptic()
        host.hideEmojiPanel()
        view.configure(host.keyboardBottomInsetPx())
        host.setKeyboardVisible(false)
        view.visibility = View.VISIBLE
        host.setClipboardPanelOpen(true) // fige l'affichage de la barre, menu ouvert compris
        // Le menu du robot n'est pas refermé à l'ouverture : la barre le garde affiché pendant le panneau, et le retrouve ouvert
        // à sa fermeture (croix, bouton Smart Clipboard). Il se referme à la frappe ou au collage d'une carte (voir onItemTapped).
        host.refreshRecentEmojiBar()
        host.clearSuggestions()
        // Stories 2.5 et 2.9 : les cartes suivent les éléments épinglés et l'historique tant que le
        // panneau est ouvert ; les copies expirées sont purgées à l'ouverture.
        refreshPanel()
        panelJob?.cancel()
        panelJob = scope.launch {
            launch { pinnedRepository.pinned.collect { refreshPanel() } }
            launch { historyRepository.history.collect { refreshPanel() } }
            launch {
                try {
                    historyRepository.purgeExpired()
                } catch (e: CancellationException) {
                    throw e // annulation de la tâche (clavier fermé…) : à laisser remonter, ce n'est pas une erreur
                } catch (t: Throwable) {
                    AppLog.e(TAG, "Échec de la purge de l'historique du presse-papiers", t)
                }
            }
        }
    }

    /** Retour aux touches (croix de la barre, nouveau champ, rotation) ; [resync] resynchronise majuscule et barre. */
    fun hidePanel(resync: Boolean = true) {
        if (!isPanelVisible) return
        val view = panel ?: return
        panelJob?.cancel()
        panelJob = null
        view.closeMenu()
        view.visibility = View.GONE
        host.setClipboardPanelOpen(false)
        host.setKeyboardVisible(true)
        host.refreshRecentEmojiBar()
        if (resync) host.resyncKeyboard()
    }

    /**
     * Cartes du panneau : dernière copie (même écartée ou collée), copies récentes de l'historique
     * (moins de 12 h), puis éléments épinglés.
     */
    private fun refreshPanel() {
        if (!isPanelVisible) return
        panel?.setItems(
            ClipboardItems.build(
                lastClip = state.lastClip(),
                pinned = pinnedRepository.snapshot(),
                history = historyRepository.snapshot(),
                nowMillis = System.currentTimeMillis(),
                retentionMillis = ClipboardItems.historyRetentionMillis(PremiumPass.isActive),
            ),
        )
    }

    /**
     * Appui sur une carte : colle son texte au curseur (`commitText` remplace une éventuelle
     * sélection) et revient aux touches. Coller la dernière copie compte comme collage de la puce.
     */
    private fun onItemTapped(item: ClipboardItems.Item) {
        val ic = host.inputConnection() ?: return
        host.haptic()
        host.playKeySound(KeySound.KEY)
        host.clearHighlight()
        host.clearPendingAutocorrection()
        val replaced = selectionToReplace(ic)
        ic.commitText(item.text, 1)
        host.recordUndoEdit(inserted = item.text, original = replaced)
        if (item.isLastClip) state.onPasted()
        host.collapseMenu()
        hidePanel() // resynchronise majuscule, suggestions et barre
    }

    /** Menu d'appui long, « Épingler » : refus expliqués par un message (sensible, vide, trop long, doublon, plafond). */
    private fun onItemPin(item: ClipboardItems.Item) {
        ClipboardItems.pinRefusal(item.text, item.sensitive)?.let {
            host.showMessage(pinMessage(it))
            return
        }
        scope.launch {
            try {
                val result = pinnedRepository.pin(item.text)
                if (result == ClipboardItems.PinResult.PINNED) {
                    Analytics.track(context, AnalyticsEvents.CLIPBOARD_USED, "action" to "pin")
                }
                // Plafond de la version gratuite : le message propose le pass premium (ouvre son écran dans l'application).
                if (result == ClipboardItems.PinResult.FULL && !PremiumPass.isActive) {
                    host.showMessageWithAction(
                        context.getString(R.string.clipboard_pin_full_free),
                        context.getString(R.string.clipboard_pin_full_action),
                    ) { openPremium() }
                    return@launch
                }
                host.showMessage(pinMessage(result))
            } catch (e: CancellationException) {
                throw e // annulation de la tâche (clavier fermé…) : à laisser remonter, ce n'est pas une erreur
            } catch (t: Throwable) {
                AppLog.e(TAG, "Échec de l'épinglage", t)
                host.showMessage(context.getString(R.string.clipboard_pin_error))
            }
        }
    }

    /** Ouvre l'écran du pass premium dans l'application (depuis le clavier : nouvelle tâche). */
    private fun openPremium() {
        try {
            context.startActivity(
                PremiumActivity.intent(context, PremiumActivity.SOURCE_CLIPBOARD_PIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (t: Throwable) {
            AppLog.e(TAG, "Échec de l'ouverture de l'écran du pass premium", t)
        }
    }

    private fun pinMessage(result: ClipboardItems.PinResult): String = context.getString(
        when (result) {
            ClipboardItems.PinResult.PINNED -> R.string.clipboard_pin_done
            ClipboardItems.PinResult.ALREADY_PINNED -> R.string.clipboard_pin_already
            ClipboardItems.PinResult.FULL -> R.string.clipboard_pin_full
            ClipboardItems.PinResult.TOO_LONG -> R.string.clipboard_pin_too_long
            ClipboardItems.PinResult.SENSITIVE -> R.string.clipboard_pin_sensitive
            ClipboardItems.PinResult.EMPTY -> R.string.clipboard_pin_empty
        },
    )

    /**
     * Story 2.6, menu d'appui long, « Modifier » : ouvre l'écran de modification. Un élément épinglé
     * ou une ligne d'historique (story 2.9) y est identifié par son id ; la dernière copie, qui
     * existe en mémoire ici, lui est passée par [ClipboardEditBridge] et revient par [onLastClipEdited].
     */
    private fun onItemEdit(item: ClipboardItems.Item) {
        if (!ClipboardItems.canEdit(item)) return
        val intent = Intent(context, ClipboardEditActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pinnedId = item.pinnedId
        val historyId = item.historyId
        if (pinnedId != null) {
            intent.putExtra(ClipboardEditActivity.EXTRA_PINNED_ID, pinnedId)
        } else if (!item.isLastClip && historyId != null) {
            // Story 2.9 : ligne d'historique (pas la dernière copie) : relue et réécrite par son id.
            intent.putExtra(ClipboardEditActivity.EXTRA_HISTORY_ID, historyId)
        } else {
            ClipboardEditBridge.lastClipText = item.text
        }
        try {
            context.startActivity(intent)
        } catch (t: Throwable) {
            AppLog.e(TAG, "Échec de l'ouverture de l'écran de modification", t)
            ClipboardEditBridge.lastClipText = null
            host.showMessage(context.getString(R.string.clipboard_edit_error))
        }
    }

    /**
     * Stories 2.7 et 2.8, menu d'appui long, « Ajouter une étiquette » / « Modifier l'étiquette » :
     * ouvre le pop-up de saisie de l'étiquette de l'élément épinglé (identifié par son id).
     */
    private fun onItemLabel(item: ClipboardItems.Item) {
        if (!ClipboardItems.canLabel(item)) return
        val id = item.pinnedId ?: return
        val intent = Intent(context, ClipboardLabelActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(ClipboardLabelActivity.EXTRA_PINNED_ID, id)
        try {
            context.startActivity(intent)
        } catch (t: Throwable) {
            AppLog.e(TAG, "Échec de l'ouverture du pop-up d'étiquette", t)
            host.showMessage(context.getString(R.string.clipboard_label_error))
        }
    }

    /** Story 2.8, « Supprimer l'étiquette » (après confirmation dans le panneau) : le panneau suit le flux des éléments épinglés. */
    private fun onItemDeleteLabel(item: ClipboardItems.Item) {
        val id = item.pinnedId ?: return
        scope.launch {
            try {
                pinnedRepository.clearLabel(id)
            } catch (e: CancellationException) {
                throw e // annulation de la tâche (clavier fermé…) : à laisser remonter, ce n'est pas une erreur
            } catch (t: Throwable) {
                AppLog.e(TAG, "Échec de la suppression d'une étiquette", t)
                host.showMessage(context.getString(R.string.clipboard_label_delete_error))
            }
        }
    }

    /** Retour de l'écran de modification pour la dernière copie : le panneau et la puce montrent le nouveau texte. */
    private fun onLastClipEdited(text: String) {
        val previous = state.lastClip()?.text
        state.onEdited(text)
        if (previous != null && previous != text) {
            // Story 2.9 : sa ligne d'historique suit, sinon l'ancien texte réapparaîtrait en doublon.
            scope.launch {
                try {
                    historyRepository.replaceText(previous, text)
                } catch (e: CancellationException) {
                    throw e // annulation de la tâche (clavier fermé…) : à laisser remonter, ce n'est pas une erreur
                } catch (t: Throwable) {
                    AppLog.e(TAG, "Échec de la mise à jour de l'historique après modification", t)
                }
            }
        }
        refreshPanel()
        refreshPasteSuggestion()
    }

    /**
     * Menu d'appui long, « Supprimer » (après confirmation dans le panneau) : un élément épinglé est
     * retiré de la base ; la dernière copie est retirée du panneau (et de la puce) jusqu'à la
     * prochaine copie ; la ligne d'historique qui porte le même texte (story 2.9) est supprimée
     * aussi, sinon la carte reviendrait aussitôt comme copie récente.
     */
    private fun onItemDelete(item: ClipboardItems.Item) {
        if (item.isLastClip) {
            state.onDeleted()
            refreshPanel()
        }
        val pinnedId = item.pinnedId
        val historyId = item.historyId
        if (pinnedId == null && historyId == null) return
        scope.launch {
            try {
                // Le panneau se met à jour via les flux des éléments épinglés et de l'historique.
                if (pinnedId != null) pinnedRepository.remove(pinnedId)
                if (historyId != null) historyRepository.remove(historyId)
            } catch (e: CancellationException) {
                throw e // annulation de la tâche (clavier fermé…) : à laisser remonter, ce n'est pas une erreur
            } catch (t: Throwable) {
                AppLog.e(TAG, "Échec de la suppression d'un élément du presse-papiers", t)
                host.showMessage(context.getString(R.string.clipboard_delete_error))
            }
        }
    }

    // ------------------------------------------------------------------
    // Puce de collage après une copie récente (stories 2.2 et 2.3)
    // ------------------------------------------------------------------

    /** Une copie vient d'être faite (écoute active pendant toute la vie du service, champ de texte actif ou non). */
    private fun onClipboardChanged() {
        // Copie faite depuis un champ de mot de passe (mot de passe visible, par exemple) : traitée comme sensible, son aperçu
        // est masqué (« •••• ») ; elle n'entre pas non plus dans l'historique (voir recordInHistory).
        readClipboard(copiedInSensitiveField = inputActive && host.sensitiveFieldActive())
        if (!inputActive) return // copie faite hors d'un champ : historique à jour, rien à afficher
        refreshPasteSuggestion()
        refreshPanel() // story 2.5 : une copie faite pendant que le panneau est ouvert s'y ajoute
    }

    private fun readClipboard(copiedInSensitiveField: Boolean = false) {
        val snapshot = reader.read()
        val sensitive = (snapshot?.sensitive ?: false) || copiedInSensitiveField
        val isNewCopy = state.onClipRead(snapshot?.text, snapshot?.copiedAtMillis ?: 0L, sensitive)
        if (isNewCopy && snapshot != null) recordInHistory(snapshot)
    }

    /**
     * Story 2.9 : une nouvelle copie entre dans l'historique chiffré (12 h). Une copie vide ou de
     * plus de 10 000 caractères reste en mémoire du clavier seulement, comme une copie sensible
     * (audit SEC-01 : jamais écrite dans l'historique, proposée masquée par la puce de collage). Le
     * texte copié n'est jamais journalisé.
     */
    private fun recordInHistory(snapshot: ClipboardReader.Snapshot) {
        if (ClipboardItems.historyRefusal(snapshot.text)) return
        // Audit SEC-01 : historique désactivé dans les réglages, ou copie faite depuis un champ de mot de passe (avant
        // Android 13, le drapeau « sensible » n'existe pas : c'est le seul indice qu'on a).
        if (!keyboardPreferences.isClipboardHistoryEnabled) return
        if (inputActive && host.sensitiveFieldActive()) return
        scope.launch {
            try {
                historyRepository.record(snapshot.text, snapshot.copiedAtMillis, snapshot.sensitive)
            } catch (e: CancellationException) {
                throw e // annulation de la tâche (clavier fermé…) : à laisser remonter, ce n'est pas une erreur
            } catch (t: Throwable) {
                AppLog.e(TAG, "Échec de l'enregistrement dans l'historique du presse-papiers", t)
            }
        }
    }

    /**
     * Rien n'est proposé pendant une dictée ou une correction, sous un panneau (emoji, presse-papiers),
     * ni dans les champs qui ne sont pas du texte ou des chiffres (voir SuggestionPolicy.allowsPasteSuggestion).
     */
    private fun pasteSuggestionAllowed(): Boolean =
        pasteAllowedInField &&
            !host.isRecording() &&
            !host.isCorrectionInProgress() &&
            !host.isEmojiPanelVisible() &&
            !isPanelVisible

    /** La copie [text] peut être proposée dans le champ actif (toujours, hors champ numérique). */
    private fun fitsField(text: String): Boolean =
        numericPasteField?.let { fr.junade.taipo.clipboard.NumericPaste.fits(text, it) } ?: true

    /**
     * Met la puce de la barre d'accord avec l'état de la copie (ou de la capture d'écran, si elle est plus récente), et
     * planifie son expiration (story 2.3).
     */
    fun refreshPasteSuggestion() {
        if (!host.barReady()) return
        val allowed = pasteSuggestionAllowed()
        val text = if (allowed) state.suggestion()?.takeIf { fitsField(it.text) } else null
        val shot = if (allowed) screenshotCandidate() else null
        val kind = PasteChipChoice.pick(
            textCopiedAtMillis = if (text != null) state.suggestionCopiedAtMillis() else null,
            screenshotTakenAtMillis = shot?.takenAtMillis,
        )
        val newText = if (kind == PasteChipChoice.Kind.TEXT) text else null
        val newShot = if (kind == PasteChipChoice.Kind.SCREENSHOT) shot else null
        if (newText != currentPasteSuggestion || newShot != currentScreenshotChip) {
            currentPasteSuggestion = newText
            currentScreenshotChip = newShot
            when {
                newText != null -> {
                    val preview = ClipboardPreview.forDisplay(newText.text, newText.sensitive)
                    host.setPasteSuggestion(preview, newText.sensitive)
                }
                newShot != null -> host.setPasteSuggestion(context.getString(R.string.clipboard_screenshot_chip), sensitive = false)
                else -> host.setPasteSuggestion(null, sensitive = false)
            }
        }
        mainHandler.removeCallbacks(pasteExpiryRunnable)
        val delay = listOfNotNull(state.expiresInMillis(), screenshotState.expiresInMillis()).minOrNull()
        delay?.let { mainHandler.postDelayed(pasteExpiryRunnable, it + PASTE_EXPIRY_MARGIN_MS) }
    }

    // ------------------------------------------------------------------
    // Capture d'écran récente proposée au collage
    // ------------------------------------------------------------------

    /** Le réglage est activé et la permission d'images accordée (elle peut être retirée à tout moment dans les réglages Android). */
    private fun screenshotsEnabled(): Boolean = keyboardPreferences.isScreenshotSuggestionEnabled && screenshotFinder.hasPermission()

    /** La capture proposée si le champ accepte son type d'image ; null sinon (réglage coupé, aucune capture, champ texte seul). */
    private fun screenshotCandidate(): ScreenshotSuggestionState.Shot? {
        if (!screenshotsEnabled()) return null
        val shot = screenshotState.suggestion() ?: return null
        return shot.takeIf { ImageAcceptance.accepts(fieldImageMimeTypes, it.mimeType) }
    }

    /** Un champ est actif : cherche la capture récente et en surveille de nouvelles tant que le champ reste actif. */
    private fun startScreenshotWatch() {
        if (!screenshotsEnabled()) {
            // Réglage coupé ou permission retirée : plus de capture proposée.
            AppLog.d(TAG, "capture: inactive reglage=${keyboardPreferences.isScreenshotSuggestionEnabled} permission=${screenshotFinder.hasPermission()}")
            screenshotState.clear()
            stopScreenshotWatch()
            refreshPasteSuggestion()
            return
        }
        if (!screenshotObserverRegistered) {
            try {
                context.contentResolver.registerContentObserver(ScreenshotFinder.observedUri, true, screenshotObserver)
                screenshotObserverRegistered = true
            } catch (e: RuntimeException) {
                AppLog.w(TAG, "Surveillance des captures d'écran impossible", e)
            }
        }
        refreshScreenshot()
    }

    private fun stopScreenshotWatch() {
        mainHandler.removeCallbacks(screenshotRefreshRunnable)
        screenshotJob?.cancel()
        screenshotJob = null
        if (screenshotObserverRegistered) {
            context.contentResolver.unregisterContentObserver(screenshotObserver)
            screenshotObserverRegistered = false
        }
    }

    /** Cherche la capture la plus récente (hors du thread principal) puis met la puce à jour. */
    private fun refreshScreenshot() {
        if (!inputActive || !screenshotsEnabled()) return
        val since = System.currentTimeMillis() - ScreenshotSuggestionState.EXPIRATION_MILLIS
        screenshotJob?.cancel()
        screenshotJob = scope.launch {
            val found = withContext(Dispatchers.IO) { screenshotFinder.findLatest(since) }
            screenshotState.onFound(found)
            // Diagnostic (debug seulement) : pourquoi la puce « Capture d'écran » est ou n'est pas proposée. Aucun contenu journalisé.
            AppLog.d(
                TAG,
                "capture: trouvee=${found != null} mime=${found?.mimeType} proposee=${screenshotState.suggestion() != null} " +
                    "typesChamp=$fieldImageMimeTypes accepteParChamp=${found?.let { ImageAcceptance.accepts(fieldImageMimeTypes, it.mimeType) }}",
            )
            refreshPasteSuggestion()
        }
    }

    /**
     * Appui sur la puce « Capture d'écran » : copie la capture dans le cache de l'application, puis la confie au champ par
     * `commitContent` (autorisation de lecture temporaire). Un refus du champ ou un échec de copie est expliqué par un message.
     */
    private fun pasteScreenshot(shot: ScreenshotSuggestionState.Shot) {
        // Collage déjà en cours (double appui) : on le laisse finir. L'annuler ne stoppait pas la copie, qui pouvait encore
        // écrire pendant qu'un second collage préparait la sienne.
        if (screenshotPasteJob?.isActive == true) return
        host.haptic()
        host.playKeySound(KeySound.KEY) // même tic que le collage d'une carte du Smart Clipboard
        host.clearHighlight()
        screenshotPasteJob = scope.launch {
            val shared = withContext(Dispatchers.IO) { screenshotFinder.copyForSharing(shot) }
            val ic = host.inputConnection()
            val info = host.editorInfo()
            if (shared == null || ic == null || info == null) {
                host.showMessage(context.getString(R.string.clipboard_screenshot_error))
                return@launch
            }
            if (!ImageAcceptance.accepts(fieldImageMimeTypes, shared.mimeType)) {
                host.showMessage(context.getString(R.string.clipboard_screenshot_refused))
                return@launch
            }
            val description = ClipDescription(SCREENSHOT_LABEL, arrayOf(shared.mimeType))
            val content = InputContentInfoCompat(shared.uri, description, null)
            val accepted = InputConnectionCompat.commitContent(ic, info, content, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
            if (!accepted) {
                host.showMessage(context.getString(R.string.clipboard_screenshot_refused))
                return@launch
            }
            Analytics.track(context, AnalyticsEvents.CLIPBOARD_USED, "action" to "paste_screenshot")
            screenshotState.onPasted()
            host.collapseMenu()
            host.resyncKeyboard()
            refreshPasteSuggestion()
        }
    }

    /**
     * Texte sélectionné que le collage va remplacer (pour pouvoir l'annuler). Jamais lu dans un champ de mot de passe : le
     * clavier n'y lit rien, et l'annulation y est de toute façon coupée.
     */
    private fun selectionToReplace(ic: InputConnection): String =
        if (host.sensitiveFieldActive()) "" else ic.getSelectedText(0)?.toString().orEmpty()

    /**
     * Appui sur la puce : colle le texte copié au curseur (`commitText` remplace une éventuelle
     * sélection), réinitialise l'autocorrection en attente et resynchronise la barre.
     */
    fun onPasteTapped() {
        if (host.isRecording() || host.isCorrectionInProgress()) return
        currentScreenshotChip?.let { shot ->
            pasteScreenshot(shot)
            return
        }
        val suggestion = currentPasteSuggestion ?: return
        val ic = host.inputConnection() ?: return
        host.haptic()
        host.playKeySound(KeySound.KEY) // même tic que le collage d'une carte du Smart Clipboard
        host.clearHighlight()
        host.clearPendingAutocorrection()
        val replaced = selectionToReplace(ic)
        ic.commitText(suggestion.text, 1)
        host.recordUndoEdit(inserted = suggestion.text, original = replaced)
        Analytics.track(context, AnalyticsEvents.CLIPBOARD_USED, "action" to "paste")
        state.onPasted()
        host.collapseMenu()
        host.resyncKeyboard()
    }

    private companion object {
        private const val TAG = "ClipboardController"

        /** Marge ajoutée au délai d'expiration de la puce, pour que l'horloge ait bien dépassé l'échéance. */
        private const val PASTE_EXPIRY_MARGIN_MS = 50L

        /** Délai avant de chercher la capture après une notification du MediaStore (le fichier finit d'être écrit). */
        private const val SCREENSHOT_REFRESH_DELAY_MS = 800L

        /** Étiquette technique du contenu confié au champ (non affichée). */
        private const val SCREENSHOT_LABEL = "Screenshot"
    }
}
