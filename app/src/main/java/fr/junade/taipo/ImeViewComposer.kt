package fr.junade.taipo

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import fr.junade.taipo.backdrop.KeyboardBackdrop
import fr.junade.taipo.dictionary.WordSuggestion
import fr.junade.taipo.emoji.EmojiPanelView
import fr.junade.taipo.emoji.RecentEmojiBarView

/**
 * Construction de la vue du clavier (`onCreateInputView`) : clavier, barre du haut, barre des emojis récents,
 * panneau emoji, et assemblage avec la zone de chat, la barre et les suggestions du mode prompt et le
 * panneau Smart Clipboard. Extrait de `TaipoIme` au lot 2.3 de la revue de code (A4), sans changement de
 * comportement : chaque écouteur de vue renvoie vers [Host], l'IME reste seul à décider quoi faire.
 *
 * Le mode prompt et le presse-papiers fournissent eux-mêmes leurs vues (`createViews`, `createPanel`) :
 * ils sont passés directement. Toutes les méthodes sont à appeler depuis le thread principal.
 */
class ImeViewComposer(
    private val context: Context,
    private val prompt: PromptModeController,
    private val clipboard: ClipboardController,
    private val host: Host,
) {

    /** Ce que les vues demandent à l'IME. */
    interface Host {
        /** Échelle de hauteur du clavier (réglage « hauteur »), relue à chaque création. */
        fun heightScale(): Float

        fun onKey(key: Key)

        fun onCursorMoved(steps: Int)

        /** Saisie par glissement : tracé terminé (voir [KeyboardView.OnGestureListener]). */
        fun onGesture(path: List<fr.junade.taipo.dictionary.GestureDecoder.Point>, keys: Map<Char, fr.junade.taipo.dictionary.GestureDecoder.Point>)

        /** Touche globe de la bulle d'Entrée (clavier multilingue) relâchée : changement de langue. */
        fun onGlobeSelected()

        /** Touche mode une main de la bulle d'Entrée relâchée : active ou quitte le mode une main. */
        fun onOneHandedToggled()

        /** Bouton « changer de côté » de la zone libre relâché : le mode une main passe à l'autre bord. */
        fun onOneHandedSideSwitched()

        /** Touche clavier flottant de la bulle d'Entrée relâchée : détache le clavier ou le recolle en bas. */
        fun onFloatingToggled()

        /** Chiffre d'une touche du haut saisi par appui long : le tip « Swipe vers le bas » peut s'afficher. */
        fun onDigitLongPressed()

        /** Chiffre d'une touche du haut saisi par glissement vers le bas : le geste est connu, le tip n'est plus utile. */
        fun onDigitSwiped()

        fun onDeleteSwipeUpdate(words: Int)

        fun onDeleteSwipeRelease()

        fun onDeleteSwipeCancel()

        fun onRecentEmojiClicked(emoji: String)

        fun onCorrectClicked()

        /** Retour haptique d'une touche (niveau des paramètres), pour le bouton « ··· » de gauche. */
        fun haptic()

        /** Son « interrupteur » des boutons Paramètres et Smart Clipboard (Annuler le joue dans [onUndoClicked]). */
        fun playBarButtonSound()

        /** Joue [sound] si le réglage « Sons de la barre supérieure » est activé (robot, menu de gauche). */
        fun playSound(sound: KeySound)

        /** Joue [sound] si le réglage « Son du clavier » est activé (choix d'un emoji dans le panneau). */
        fun playKeySound(sound: KeySound)

        /** Son des boutons d'action IA : robot, Chat, Corriger (lancer ou annuler) et Transcription IA. */
        fun playAiButtonSound()

        /** Nouvelle touche sur Corriger pendant le chargement ou la correction : l'annuler. */
        fun onCancelCorrectionClicked()

        /** Bouton Annuler (à droite du bouton Smart Clipboard) : défait la dernière action. */
        fun onUndoClicked()

        fun onVoiceTouch(event: MotionEvent): Boolean

        /** Lot 20 : activation du bouton Vocal par l'accessibilité (TalkBack, double appui) : bascule l'écoute. */
        fun onVoiceClick()

        /** Story 10.1 : le champ est sensible (mot de passe) : actions IA et Smart Clipboard grisés. */
        fun sensitiveField(): Boolean

        /** Story 10.1 : message court qui explique pourquoi le bouton touché est grisé. */
        fun showSensitiveFieldMessage()

        /** Story 14.5 : touche sur le bouton « voix vers texte » (transcription IA). */
        fun onAiTranscriptionClick()

        fun onEmojiSuggestionClicked()

        fun onWordSuggestionClicked(suggestion: WordSuggestion)

        /** Appui long sur un mot suggéré : pop-up « Ajouter au dictionnaire » / « Retirer du dictionnaire ». */
        fun onWordSuggestionLongPress(suggestion: WordSuggestion)

        /** Ajout du mot au dictionnaire personnel (action TalkBack, ou bouton du pop-up). */
        fun onWordSuggestionAdd(suggestion: WordSuggestion)

        /** Retrait du mot du dictionnaire personnel (action TalkBack, ou bouton du pop-up). */
        fun onWordSuggestionRemove(suggestion: WordSuggestion)

        fun openAppHome()

        fun onEmojiSelected(emoji: String)

        fun onEmojiBackspace()

        fun onEmojiPanelClose()

        /** Appui sur un onglet de catégorie du panneau emoji : retour haptique. */
        fun onEmojiTabSelected()

        /** Bouton IA de la barre : ouvre ou referme le panneau IA. */
        fun onAiPanelClick()

        /** Actions « Ton » et « Traduire » épinglées dans la barre. */
        fun onToneClick()
        fun onTranslateClick()

        /** Les vues sont toutes créées et assemblées : l'IME peut les mettre à jour (état des touches...). */
        fun onViewsCreated()
    }

    lateinit var keyboardView: KeyboardView
        private set

    /** Pile clavier + panneaux (emoji, Smart Clipboard) : les panneaux y suivent la largeur du mode une main. */
    lateinit var keyboardStack: KeyboardStackLayout
        private set

    /** Racine de la vue : porte tout le clavier, ancré en bas ou flottant (voir [FloatingKeyboardFrame]). */
    lateinit var floatingFrame: FloatingKeyboardFrame
        private set

    /** La carte du clavier, qui porte le fond commun ([KeyboardBackgroundDrawable]). */
    private lateinit var card: LinearLayout
    private val cardLocation = IntArray(2)
    private val keysLocation = IntArray(2)

    private val background: KeyboardBackgroundDrawable? get() = if (::card.isInitialized) card.background as? KeyboardBackgroundDrawable else null

    /**
     * Fond du clavier (page « Thème ») : motif, tirage de sa disposition, animation pendant la frappe, couleur d'accent et thème.
     * Un motif rend les touches translucides. Relu à chaque ouverture de champ ; sans effet si rien ne change.
     */
    @Suppress("LongParameterList")
    fun applyBackdrop(backdrop: KeyboardBackdrop, seed: Long, animated: Boolean, accent: Int, dark: Boolean) {
        if (!isComposed) return
        background?.apply {
            setBackdrop(backdrop, seed, accent, dark)
            this.animated = animated
        }
        keyboardView.translucentKeys = backdrop.isPattern
    }

    /** Action IA en cours ([busy]) : le fond animé s'anime comme pendant la frappe ([KeyboardBackgroundDrawable.aiBusy]). */
    fun setBackdropAiBusy(busy: Boolean) {
        if (!isComposed) return
        background?.aiBusy = busy
    }

    /** Image du fond « Image » ([fr.junade.taipo.backdrop.PhotoBackdrop]), ou null pour la libérer (autre fond choisi). */
    fun applyBackdropPhoto(photo: android.graphics.Bitmap?) {
        if (!isComposed) return
        background?.setPhoto(photo)
    }

    lateinit var correctionBar: CorrectionBarView
        private set

    /** Story 1.15 : panneau emoji, superposé au clavier (même taille) tant qu'il est affiché. */
    lateinit var emojiPanel: EmojiPanelView
        private set

    /** Panneau IA (20/11/2026), superposé au clavier (même taille) tant qu'il est affiché. */
    internal lateinit var aiPanel: AiPanelView
        private set

    /** Barre des emojis récents (champs de messagerie), au-dessus de la barre du haut. */
    lateinit var recentEmojiBar: RecentEmojiBarView
        private set

    /** Vrai dès que les vues ont été créées une première fois (elles sont recréées, par exemple à la rotation). */
    var isComposed = false
        private set

    /** Crée toutes les vues et renvoie la racine à afficher. */
    /** Story 10.1 : vrai (avec le message) si le champ est sensible : l'action demandée n'est pas lancée. */
    private fun blockedBySensitiveField(): Boolean {
        if (!host.sensitiveField()) return false
        host.showSensitiveFieldMessage()
        return true
    }

    fun compose(): View {
        keyboardView = KeyboardView(context)
        keyboardView.heightScale = host.heightScale()
        keyboardView.setOnKeyListener { key -> host.onKey(key) }
        keyboardView.setOnCursorMoveListener { steps -> host.onCursorMoved(steps) }
        keyboardView.setOnGestureListener { path, keys -> host.onGesture(path, keys) }
        keyboardView.setOnGlobeSelectedListener { host.onGlobeSelected() }
        keyboardView.setOnOneHandedToggleListener { host.onOneHandedToggled() }
        keyboardView.setOnFloatingToggleListener { host.onFloatingToggled() }
        keyboardView.setOnOneHandedSwitchSideListener { host.onOneHandedSideSwitched() }
        keyboardView.setOnDigitHintListener(object : KeyboardView.OnDigitHintListener {
            override fun onLongPressDigit() = host.onDigitLongPressed()
            override fun onSwipeDigit() = host.onDigitSwiped()
        })
        keyboardView.setOnDeleteSwipeListener(object : KeyboardView.OnDeleteSwipeListener {
            override fun onDeleteSwipeUpdate(words: Int) = host.onDeleteSwipeUpdate(words)
            override fun onDeleteSwipeRelease() = host.onDeleteSwipeRelease()
            override fun onDeleteSwipeCancel() = host.onDeleteSwipeCancel()
        })

        prompt.createViews() // zone de chat, barre du prompt et bande de suggestions (masquées)

        recentEmojiBar = RecentEmojiBarView(context)
        recentEmojiBar.visibility = View.GONE
        recentEmojiBar.setOnEmojiClickListener { emoji -> host.onRecentEmojiClicked(emoji) }

        correctionBar = CorrectionBarView(context)
        correctionBar.setOnCorrectListener {
            if (blockedBySensitiveField()) return@setOnCorrectListener
            host.playAiButtonSound()
            host.onCorrectClicked()
        }
        correctionBar.setOnActionsMenuClickListener {
            // robot (menu de gauche) : même vibration qu'une touche
            host.haptic()
            host.playAiButtonSound()
        }
        correctionBar.setOnUndoListener { host.onUndoClicked() }
        correctionBar.setOnCancelListener {
            host.playAiButtonSound()
            host.onCancelCorrectionClicked()
        }
        correctionBar.setOnGenerateClickListener {
            if (blockedBySensitiveField()) return@setOnGenerateClickListener
            host.playAiButtonSound()
            prompt.enter()
        }
        val voiceTouchListener = View.OnTouchListener { view, event ->
            // Story 10.1 : champ sensible, le bouton est grisé ; le message s'affiche au relâchement.
            if (host.sensitiveField()) {
                if (event.actionMasked == MotionEvent.ACTION_UP) host.showSensitiveFieldMessage()
                return@OnTouchListener true
            }
            // Rendu seul (lot 08) : l'écouteur consomme l'événement, la vue ne passerait pas à « pressée » sans cela.
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Transcription en cours : le bouton est grisé, il ne passe pas à « pressé » (l'appui est ignoré par la dictée).
                    view.isPressed = !BarVisibility.transcriptionInProgress(correctionBar.voiceState, correctionBar.aiTranscriptionState)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.isPressed = false
            }
            host.onVoiceTouch(event)
        }
        // Lot 20 : l'écouteur tactile ci-dessus consomme tout toucher, le clic n'arrive donc que de l'accessibilité.
        correctionBar.voiceButton.setOnTouchListener(voiceTouchListener)
        correctionBar.voiceButton.setOnClickListener {
            if (blockedBySensitiveField()) return@setOnClickListener
            host.onVoiceClick()
        }
        correctionBar.setOnAiTranscriptionClickListener {
            if (blockedBySensitiveField()) return@setOnAiTranscriptionClickListener
            host.playAiButtonSound()
            host.onAiTranscriptionClick()
        }
        // Le bouton micro de la barre du prompt déclenche la même dictée (appui bref : marche/arrêt, appui long : tant que maintenu).
        prompt.promptBar.voiceButton.setOnTouchListener(voiceTouchListener)
        prompt.promptBar.voiceButton.setOnClickListener { host.onVoiceClick() }
        correctionBar.setOnEmojiSuggestionClickListener {
            host.playKeySound(KeySound.KEY) // tic de clavier à chaque suggestion choisie
            host.onEmojiSuggestionClicked()
        }
        // Le même bouton ouvre le panneau et, tant qu'il est ouvert (bouton coloré), le referme.
        // Le panneau s'ouvre aussi dans un champ de mot de passe (16/11/2026) : on y colle, rien n'est lu dans le champ.
        correctionBar.setOnClipboardClickListener {
            host.playBarButtonSound()
            clipboard.onPanelButtonClicked()
        }
        correctionBar.setOnClipboardCloseClickListener {
            clipboard.hidePanel()
        }
        correctionBar.setOnSettingsClickListener {
            host.playBarButtonSound()
            host.openAppHome()
        }
        for (journal in correctionBar.journalButtons) {
            journal.listener = {
                host.playBarButtonSound()
                fr.junade.taipo.diagnostic.JournalNoteActivity.open(context)
            }
        }
        correctionBar.setOnPasteClickListener {
            clipboard.onPasteTapped()
        }
        correctionBar.setOnWordSuggestionClickListener { suggestion ->
            host.playKeySound(KeySound.KEY)
            host.onWordSuggestionClicked(suggestion)
        }
        correctionBar.setOnWordSuggestionEditListener(
            object : SuggestionStripView.OnWordEditListener {
                override fun onWordLongPress(suggestion: WordSuggestion) = host.onWordSuggestionLongPress(suggestion)
                override fun onWordAdd(suggestion: WordSuggestion) = host.onWordSuggestionAdd(suggestion)
                override fun onWordRemove(suggestion: WordSuggestion) = host.onWordSuggestionRemove(suggestion)
            },
        )

        emojiPanel = EmojiPanelView(context)
        emojiPanel.visibility = View.GONE
        emojiPanel.setOnEmojiSelectedListener { emoji ->
            host.playKeySound(KeySound.KEY) // tic de clavier à chaque emoji choisi dans le panneau
            host.onEmojiSelected(emoji)
        }
        emojiPanel.setOnBackspaceListener { host.onEmojiBackspace() }
        emojiPanel.setOnCloseListener { host.onEmojiPanelClose() }
        emojiPanel.setOnTabTappedListener { host.onEmojiTabSelected() }

        aiPanel = AiPanelView(context)
        aiPanel.visibility = View.GONE
        correctionBar.setOnAiPanelClickListener {
            host.haptic()
            host.onAiPanelClick()
        }
        correctionBar.setOnToneClickListener {
            if (blockedBySensitiveField()) return@setOnToneClickListener
            host.onToneClick()
        }
        correctionBar.setOnTranslateClickListener {
            if (blockedBySensitiveField()) return@setOnTranslateClickListener
            host.onTranslateClick()
        }

        val clipboardPanel = clipboard.createPanel()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // Fond commun à la barre du haut et au clavier (les vues enfants sont transparentes) :
            // les animations de fond futures se dessineront dans ce seul drawable.
            background = KeyboardBackgroundDrawable(context.themeColor(R.color.keyboard_background))
            // Story 1.8 : la bulle d'accents des touches du haut est dessinée par le clavier
            // au-dessus de sa propre zone, par-dessus la barre d'actions.
            clipChildren = false
            // Phase 5.1-2 : la zone de chat est le premier enfant, au-dessus de la barre d'emojis
            // récents et de la barre du haut (décisions 3 et 12).
            addView(
                prompt.chatZone,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            addView(
                recentEmojiBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            addView(
                correctionBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            // Phase 5.1-4 : la barre du mode prompt prend la place de la barre du haut (masquée en dehors du mode).
            // Mode Traduction : bandeau des langues juste au-dessus de la zone de saisie (masqué en dehors du mode).
            addView(
                prompt.translationBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            addView(
                prompt.promptBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            // Suggestions du prompt, entre la pilule de saisie et les touches (masquées en dehors du mode).
            addView(
                prompt.suggestionBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            // Les panneaux (emoji, Smart Clipboard) recouvrent exactement le clavier (le clavier reste
            // mesuré, seulement masqué) : la hauteur est celle du clavier et ne change pas en
            // basculant, même si le contenu d'un panneau est plus haut (rotation et réglage compris).
            addView(
                KeyboardStackLayout(context).apply {
                    keyboardStack = this
                    clipChildren = false
                    addView(
                        keyboardView,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                    addView(
                        emojiPanel,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                    addView(
                        aiPanel,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                    addView(
                        prompt.translationPanel,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                    addView(
                        clipboardPanel,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }

        // Le plafond de la zone de chat (moitié de la hauteur du clavier) se mesure sur la pile
        // clavier + panneaux, dernier enfant de la racine.
        prompt.chatZone.heightReference = root.getChildAt(root.childCount - 1)
        // Clavier flottant : la carte (tout le clavier) est portée par une racine qui la place ; la poignée de déplacement,
        // masquée quand le clavier est ancré, vient sous les touches.
        card = root
        // Voile du fond sous la barre du haut : tout ce qui est au-dessus des touches (barre, suggestions, zone de chat) ; suit la
        // hauteur de cette zone, qui change avec la barre d'emojis récents ou le mode prompt.
        val scrimFade = context.resources.displayMetrics.density * TOP_BAR_SCRIM_FADE_DP
        keyboardStack.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            background?.setTopBar(view.top.toFloat(), scrimFade)
        }
        // Fond animé : chaque doigt posé sur les touches fait réagir le fond, en coordonnées de la carte.
        keyboardView.touchDownListener = { x, y ->
            card.getLocationInWindow(cardLocation)
            keyboardView.getLocationInWindow(keysLocation)
            background?.onKeyPress(x + keysLocation[0] - cardLocation[0], y + keysLocation[1] - cardLocation[1])
        }
        val frame = FloatingKeyboardFrame(context, root)
        root.addView(
            frame.handle,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        floatingFrame = frame
        isComposed = true
        prompt.applyViews() // la vue est recréée (rotation...) alors que le mode prompt peut être actif
        host.onViewsCreated()
        return frame
    }

    private companion object {
        /** Hauteur du dégradé par lequel le voile de la barre du haut s'efface, juste au-dessus des touches. */
        const val TOP_BAR_SCRIM_FADE_DP = 14f
    }
}
