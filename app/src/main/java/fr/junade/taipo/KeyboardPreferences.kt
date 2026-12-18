package fr.junade.taipo

import android.content.Context
import fr.junade.taipo.emoji.RecentEmojis

/**
 * Paramètres du clavier modifiables depuis l'écran « Paramètres du clavier »
 * (KeyboardSettingsActivity) et lus par l'IME. Les futurs réglages du clavier
 * (hauteur du clavier : story 1.12...) sont regroupés ici.
 *
 * Le clavier relit ces valeurs à chaque ouverture d'un champ de saisie : un
 * réglage modifié dans l'écran est donc pris en compte dès le prochain champ
 * (le clavier est de toute façon masqué pendant qu'on est dans les paramètres).
 */
class KeyboardPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Rangée de chiffres au-dessus des lettres (story 1.5). Désactivée par défaut, comme sur Gboard. */
    var isNumberRowEnabled: Boolean
        get() = prefs.getBoolean(KEY_NUMBER_ROW, DEFAULT_NUMBER_ROW)
        set(value) {
            prefs.edit().putBoolean(KEY_NUMBER_ROW, value).apply()
        }

    /**
     * Rangée de chiffres seulement dans les champs mot de passe (pour saisir un mot de passe avec ses chiffres sous la main, sans
     * encombrer le clavier ailleurs). Sans effet quand [isNumberRowEnabled] est actif : la rangée est alors toujours affichée.
     */
    var isNumberRowInPasswordFieldsOnly: Boolean
        get() = prefs.getBoolean(KEY_NUMBER_ROW_PASSWORD_ONLY, DEFAULT_NUMBER_ROW_PASSWORD_ONLY)
        set(value) {
            prefs.edit().putBoolean(KEY_NUMBER_ROW_PASSWORD_ONLY, value).apply()
        }

    /** Touche emoji dans la rangée du bas. Affichée par défaut ; masquée, la barre d'espace reprend sa largeur. */
    var isEmojiKeyShown: Boolean
        get() = prefs.getBoolean(KEY_SHOW_EMOJI_KEY, DEFAULT_SHOW_BOTTOM_KEY)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_EMOJI_KEY, value).apply()
        }

    /** Touche virgule dans la rangée du bas (la touche « @ » ou « / » des champs e-mail et URL reste toujours affichée). */
    var isCommaKeyShown: Boolean
        get() = prefs.getBoolean(KEY_SHOW_COMMA_KEY, DEFAULT_SHOW_BOTTOM_KEY)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_COMMA_KEY, value).apply()
        }

    /** Touche point dans la rangée du bas. Masquée, les symboles de son appui long ne sont plus accessibles depuis cette touche. */
    var isPeriodKeyShown: Boolean
        get() = prefs.getBoolean(KEY_SHOW_PERIOD_KEY, DEFAULT_SHOW_BOTTOM_KEY)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_PERIOD_KEY, value).apply()
        }

    /** Les trois réglages ci-dessus réunis, relus à chaque ouverture de champ. */
    val bottomRowKeys: BottomRowKeys
        get() = BottomRowKeys(emoji = isEmojiKeyShown, comma = isCommaKeyShown, period = isPeriodKeyShown)

    /**
     * Smart Clipboard : propose de coller la capture d'écran récente (moins de 10 minutes) dans les champs qui acceptent les
     * images. Désactivé par défaut : il demande la permission d'images, accordée depuis l'écran des paramètres. Sans cette
     * permission le réglage reste sans effet, même activé (elle peut être retirée dans les réglages Android).
     */
    /**
     * Audit SEC-01 : historique du presse-papiers (copies récentes gardées dans la base chiffrée, 12 h ou 7 jours avec le pass).
     * Activé par défaut ; désactivé, plus rien n'est enregistré et l'historique existant est effacé (écran des paramètres).
     * Les copies sensibles ne sont jamais enregistrées, quel que soit ce réglage.
     */
    var isClipboardHistoryEnabled: Boolean
        get() = prefs.getBoolean(KEY_CLIPBOARD_HISTORY, DEFAULT_CLIPBOARD_HISTORY)
        set(value) {
            prefs.edit().putBoolean(KEY_CLIPBOARD_HISTORY, value).apply()
        }

    var isScreenshotSuggestionEnabled: Boolean
        get() = prefs.getBoolean(KEY_SCREENSHOT_SUGGESTION, DEFAULT_SCREENSHOT_SUGGESTION)
        set(value) {
            prefs.edit().putBoolean(KEY_SCREENSHOT_SUGGESTION, value).apply()
        }

    /**
     * Vrai dès que l'utilisateur a saisi un chiffre par glissement vers le bas sur une touche du haut : le tip « Swipe vers le
     * bas » (affiché après un chiffre saisi par appui long) ne s'affiche plus.
     */
    var hasUsedDigitSwipe: Boolean
        get() = prefs.getBoolean(KEY_DIGIT_SWIPE_USED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_DIGIT_SWIPE_USED, value).apply()
        }

    /** Retour haptique au toucher des touches (story 1.11). Moyen par défaut. */
    var hapticIntensity: HapticIntensity
        get() = HapticIntensity.fromStorageKey(prefs.getString(KEY_HAPTIC_INTENSITY, null))
        set(value) {
            prefs.edit().putString(KEY_HAPTIC_INTENSITY, value.storageKey).apply()
        }

    /**
     * Thème du clavier (clair, sombre, automatique). Système, automatique par défaut (voir [ThemeChoice.DEFAULT]). Écrire le
     * réglage met aussi à jour [KeyboardTheme.choice], lu par toutes les vues du clavier.
     */
    var themeChoice: ThemeChoice
        get() = ThemeChoice.fromStorageKey(prefs.getString(KEY_THEME_CHOICE, null))
        set(value) {
            prefs.edit().putString(KEY_THEME_CHOICE, value.storageKey).apply()
            KeyboardTheme.choice = value
        }

    /**
     * Couleur d'accent du clavier (section « Couleur » de la page « Thème »). Violet par défaut. C'est le choix enregistré : la
     * palette appliquée ([KeyboardTheme.palette]) retombe sur le violet si celle-ci est réservée au pass premium et qu'il n'est pas
     * actif ([AccentPalette.effective]). Écrire le réglage met aussi à jour [KeyboardTheme.palette].
     */
    var accentPalette: AccentPalette
        get() = AccentPalette.fromStorageKey(prefs.getString(KEY_ACCENT_PALETTE, null))
        set(value) {
            prefs.edit().putString(KEY_ACCENT_PALETTE, value.storageKey).apply()
            KeyboardTheme.palette = AccentPalette.effective(value, PremiumPass.isActive)
        }

    /**
     * Forme des touches du clavier (section « Forme des touches » de la page « Apparence »). Arrondi par défaut. C'est le choix
     * enregistré : la forme appliquée ([KeyboardTheme.shape]) retombe sur Arrondi si celle-ci est réservée au pass premium et qu'il
     * n'est pas actif ([KeyShape.effective]). Écrire le réglage met aussi à jour [KeyboardTheme.shape].
     */
    var keyShape: KeyShape
        get() = KeyShape.fromStorageKey(prefs.getString(KEY_KEY_SHAPE, null))
        set(value) {
            prefs.edit().putString(KEY_KEY_SHAPE, value.storageKey).apply()
            KeyboardTheme.shape = KeyShape.effective(value, PremiumPass.isActive)
        }

    /**
     * Style des animations (section « Animations » de la page « Apparence »), Ressort par défaut. Gelée est réservée au pack
     * premium : sans lui, le clavier reprend Ressort ([MotionStyle.effective]) mais le choix est gardé pour le retour du pack.
     * Écrire le réglage met aussi à jour [MotionStyle.current].
     */
    var motionStyle: MotionStyle
        get() = MotionStyle.fromStorageKey(prefs.getString(KEY_MOTION_STYLE, null))
        set(value) {
            prefs.edit().putString(KEY_MOTION_STYLE, value.storageKey).apply()
            MotionStyle.current = MotionStyle.effective(value, PremiumPass.isActive)
        }

    /**
     * Police du clavier (page « Thème »), Open Sans par défaut. Les autres polices sont réservées au pass premium : sans lui, le
     * clavier reprend Open Sans ([KeyboardFont.effective]) mais le choix est gardé pour le retour du pass.
     */
    var keyboardFont: KeyboardFont
        get() = KeyboardFont.fromStorageKey(prefs.getString(KEY_KEYBOARD_FONT, null))
        set(value) {
            prefs.edit().putString(KEY_KEYBOARD_FONT, value.storageKey).apply()
            TaipoType.keyboardFont = KeyboardFont.effective(value, PremiumPass.isActive)
        }

    /** Fond du clavier (page « Thème ») : uni par défaut ; les motifs demandent le pass premium ([KeyboardBackdrop.effective]). */
    var keyboardBackdrop: fr.junade.taipo.backdrop.KeyboardBackdrop
        get() = fr.junade.taipo.backdrop.KeyboardBackdrop.fromStorageKey(prefs.getString(KEY_BACKDROP, null))
        set(value) {
            prefs.edit().putString(KEY_BACKDROP, value.storageKey).apply()
        }

    /** Le motif s'anime pendant la frappe. Activé par défaut. */
    var isBackdropAnimated: Boolean
        get() = prefs.getBoolean(KEY_BACKDROP_ANIMATED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_BACKDROP_ANIMATED, value).apply()
        }

    /**
     * Tirage de la disposition du motif (positions, tailles, orientations des formes). Tiré au hasard à la première lecture puis
     * gardé : chaque clavier a son motif. [newBackdropSeed] en tire un nouveau (« Changer la disposition du motif »).
     */
    val backdropSeed: Long
        get() = prefs.getLong(KEY_BACKDROP_SEED, 0L).takeIf { it != 0L } ?: newBackdropSeed()

    /**
     * Version de l'image du fond « Image » ([fr.junade.taipo.backdrop.PhotoBackdrop]) : changée à chaque import, elle dit au
     * clavier de relire l'image au prochain champ. 0 tant qu'aucune image n'a été importée.
     */
    var backdropPhotoVersion: Long
        get() = prefs.getLong(KEY_BACKDROP_PHOTO_VERSION, 0L)
        set(value) {
            prefs.edit().putLong(KEY_BACKDROP_PHOTO_VERSION, value).apply()
        }

    fun newBackdropSeed(): Long {
        val seed = java.util.Random().nextLong().takeIf { it != 0L } ?: 1L
        prefs.edit().putLong(KEY_BACKDROP_SEED, seed).apply()
        return seed
    }

    /** Bulle d'agrandissement au-dessus de la touche de caractère appuyée ([KeyPreview]). Activée par défaut (réglage du 16/11/2026). */
    var isKeyPreviewEnabled: Boolean
        get() = prefs.getBoolean(KEY_KEY_PREVIEW, true)
        set(value) {
            prefs.edit().putBoolean(KEY_KEY_PREVIEW, value).apply()
        }

    /** Panneau IA (20/11/2026) : actions épinglées dans la barre du haut, deux au plus ([AiPins]). Par défaut : Corriger, Transcription. */
    var pinnedAiActions: List<AiAction>
        get() = AiPins.parse(prefs.getString(KEY_PINNED_AI_ACTIONS, null))
        set(value) {
            prefs.edit().putString(KEY_PINNED_AI_ACTIONS, AiPins.serialize(value.take(AiPins.MAX))).apply()
        }

    /** Nombre d'ouvertures du panneau IA (l'astuce d'épinglage s'affiche les premières fois, voir [AiPins.showsPinTip]). */
    var aiPanelOpenCount: Int
        get() = prefs.getInt(KEY_AI_PANEL_OPEN_COUNT, 0)
        set(value) {
            prefs.edit().putInt(KEY_AI_PANEL_OPEN_COUNT, value).apply()
        }

    /** Traduction : dernière langue cible (étiquette BCP 47), null tant qu'aucune n'a été choisie. */
    var translationTarget: String?
        get() = prefs.getString(KEY_TRANSLATION_TARGET, null)
        set(value) {
            prefs.edit().putString(KEY_TRANSLATION_TARGET, value).apply()
        }

    /** Traduction : langue de départ (étiquette BCP 47) ; null : détectée par le modèle. */
    var translationSource: String?
        get() = prefs.getString(KEY_TRANSLATION_SOURCE, null)
        set(value) {
            prefs.edit().putString(KEY_TRANSLATION_SOURCE, value).apply()
        }

    /** Traduction : langues récentes (départ ou arrivée), la plus récente d'abord. */
    var translationRecent: List<String>
        get() = prefs.getString(KEY_TRANSLATION_RECENT, null)?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        set(value) {
            prefs.edit().putString(KEY_TRANSLATION_RECENT, value.joinToString(",")).apply()
        }

    /** Son du clavier (tic doux à chaque frappe, plus aigu pour la barre d'espace). Activé par défaut. */
    var isKeySoundEnabled: Boolean
        get() = prefs.getBoolean(KEY_KEY_SOUND, DEFAULT_KEY_SOUND)
        set(value) {
            prefs.edit().putBoolean(KEY_KEY_SOUND, value).apply()
        }

    /**
     * Sons des actions de la barre supérieure (Paramètres, Smart Clipboard, Annuler, robot, Chat, Corriger, saisie
     * vocale, transcription IA). Activé par défaut ; tant qu'il n'a jamais été réglé, il reprend l'ancien réglage
     * unique « Son des touches », pour ne pas réactiver des sons qu'on avait coupés.
     */
    var isBarSoundEnabled: Boolean
        get() = if (prefs.contains(KEY_BAR_SOUND)) {
            prefs.getBoolean(KEY_BAR_SOUND, DEFAULT_BAR_SOUND)
        } else {
            prefs.getBoolean(KEY_KEY_SOUND, DEFAULT_BAR_SOUND)
        }
        set(value) {
            prefs.edit().putBoolean(KEY_BAR_SOUND, value).apply()
        }

    /**
     * Volume des sons du clavier et de la barre supérieure, en pourcentage (0 à 100, voir [KeySoundVolume]). 80 % par
     * défaut : le volume d'avant l'ajout du curseur. Relu à chaque ouverture de champ.
     */
    var keySoundVolumePercent: Int
        get() {
            migrateVolumeScale()
            return KeySoundVolume.clamp(prefs.getInt(KEY_SOUND_VOLUME, KeySoundVolume.DEFAULT_PERCENT))
        }
        set(value) {
            migrateVolumeScale()
            prefs.edit().putInt(KEY_SOUND_VOLUME, KeySoundVolume.clamp(value)).apply()
        }

    /**
     * Le maximum du curseur de volume a été divisé par deux (l'ancien 50 % est devenu 100 %) : une valeur enregistrée
     * avec l'ancienne échelle est doublée (plafonnée à 100) une seule fois, pour garder le même volume.
     */
    private fun migrateVolumeScale() {
        if (prefs.getBoolean(KEY_VOLUME_RESCALED, false)) return
        prefs.edit().apply {
            if (prefs.contains(KEY_SOUND_VOLUME)) {
                putInt(KEY_SOUND_VOLUME, KeySoundVolume.clamp(prefs.getInt(KEY_SOUND_VOLUME, 0) * 2))
            }
            putBoolean(KEY_VOLUME_RESCALED, true)
        }.apply()
    }

    /** Hauteur du clavier (story 1.12). Normale (100 %) par défaut. */
    var keyboardHeight: KeyboardHeight
        get() = KeyboardHeight.fromStorageKey(prefs.getString(KEY_KEYBOARD_HEIGHT, null))
        set(value) {
            prefs.edit().putString(KEY_KEYBOARD_HEIGHT, value.storageKey).apply()
        }

    /** Mode une main (touches serrées à gauche ou à droite). Désactivé par défaut. Relu à chaque ouverture de champ. */
    var oneHandedMode: OneHandedMode
        get() = OneHandedMode.fromStorageKey(prefs.getString(KEY_ONE_HANDED_MODE, null))
        set(value) {
            prefs.edit().apply {
                putString(KEY_ONE_HANDED_MODE, value.storageKey)
                // Le dernier côté choisi est retenu même après avoir quitté le mode (voir [lastOneHandedSide]).
                if (value.isActive) putString(KEY_ONE_HANDED_SIDE, value.storageKey)
            }.apply()
        }

    /** Dernier côté choisi du mode une main ([OneHandedMode.LEFT] ou [OneHandedMode.RIGHT]) : celui qu'on retrouve en réactivant le mode. Droite par défaut. */
    val lastOneHandedSide: OneHandedMode
        get() = OneHandedMode.fromStorageKey(prefs.getString(KEY_ONE_HANDED_SIDE, null)).takeIf { it.isActive } ?: OneHandedMode.RIGHT

    /** Largeur de la zone des touches en mode une main, en % de la largeur normale ([OneHandedWidth]). 80 % par défaut. */
    var oneHandedWidthPercent: Int
        get() = OneHandedWidth.clamp(prefs.getInt(KEY_ONE_HANDED_WIDTH, OneHandedWidth.DEFAULT_PERCENT))
        set(value) {
            prefs.edit().putInt(KEY_ONE_HANDED_WIDTH, OneHandedWidth.clamp(value)).apply()
        }

    /**
     * Clavier flottant : détaché du bas de l'écran, déplaçable. Exclut le mode une main. Désactivé par défaut. Relu à chaque
     * ouverture de champ.
     */
    var isFloatingKeyboard: Boolean
        get() = prefs.getBoolean(KEY_FLOATING, false)
        set(value) {
            prefs.edit().putBoolean(KEY_FLOATING, value).apply()
        }

    /** Largeur du clavier flottant, en % de la largeur de l'écran ([FloatingWidth]) : indépendante de celle du mode une main. */
    var floatingWidthPercent: Int
        get() = FloatingWidth.clamp(prefs.getInt(KEY_FLOATING_WIDTH, FloatingWidth.DEFAULT_PERCENT))
        set(value) {
            prefs.edit().putInt(KEY_FLOATING_WIDTH, FloatingWidth.clamp(value)).apply()
        }

    /** Position du clavier flottant, retenue séparément en portrait et en paysage. */
    fun floatingPosition(landscape: Boolean): FloatingPosition {
        val suffix = if (landscape) SUFFIX_LANDSCAPE else SUFFIX_PORTRAIT
        return FloatingPosition.of(
            prefs.getFloat(KEY_FLOATING_X + suffix, FloatingPosition.DEFAULT.x),
            prefs.getFloat(KEY_FLOATING_Y + suffix, FloatingPosition.DEFAULT.y),
        )
    }

    fun setFloatingPosition(landscape: Boolean, position: FloatingPosition) {
        val suffix = if (landscape) SUFFIX_LANDSCAPE else SUFFIX_PORTRAIT
        prefs.edit().putFloat(KEY_FLOATING_X + suffix, position.x).putFloat(KEY_FLOATING_Y + suffix, position.y).apply()
    }

    /** Marge sous les touches en portrait, en dp ([KeyboardBottomMargin]). 60 dp par défaut. Relue à chaque ouverture de champ. */
    var bottomMarginDp: Int
        get() = KeyboardBottomMargin.clamp(prefs.getInt(KEY_BOTTOM_MARGIN, KeyboardBottomMargin.DEFAULT_DP))
        set(value) {
            prefs.edit().putInt(KEY_BOTTOM_MARGIN, KeyboardBottomMargin.clamp(value)).apply()
        }

    /**
     * Langue du clavier choisie dans les paramètres (disposition, accents, dictionnaire, autocorrection) ; null =
     * automatique : première langue du système gérée par le clavier, sinon anglais ([KeyboardLanguageChoice]).
     * Relue à chaque ouverture d'un champ.
     */
    var isMultilingualEnabled: Boolean
        get() = prefs.getBoolean(KEY_MULTILINGUAL, false)
        set(value) {
            prefs.edit().putBoolean(KEY_MULTILINGUAL, value).apply()
        }

    /** Langues cochées pour le clavier multilingue (dans l'ordre de [KeyboardLanguage.entries]). */
    var multilingualSelection: List<KeyboardLanguage>
        get() = MultilingualChoice.decode(prefs.getString(KEY_MULTILINGUAL_LANGUAGES, null))
        set(value) {
            prefs.edit().putString(KEY_MULTILINGUAL_LANGUAGES, MultilingualChoice.encode(value)).apply()
        }

    /** Langues du clavier multilingue effectivement utilisées : vide si le mode est désactivé ou si moins de deux sont cochées. */
    val multilingualLanguages: List<KeyboardLanguage>
        get() = if (isMultilingualEnabled) multilingualSelection.takeIf { MultilingualChoice.isActive(it) }.orEmpty() else emptyList()

    /** Dernière langue choisie par appui long sur Entrée (conservée entre les champs). */
    var activeMultilingualLanguage: KeyboardLanguage?
        get() = KeyboardLanguage.fromTag(prefs.getString(KEY_MULTILINGUAL_ACTIVE, null))
        set(value) {
            prefs.edit().apply {
                if (value == null) remove(KEY_MULTILINGUAL_ACTIVE) else putString(KEY_MULTILINGUAL_ACTIVE, value.tag)
            }.apply()
        }

    var keyboardLanguage: KeyboardLanguage?
        get() = KeyboardLanguage.fromTag(prefs.getString(KEY_LANGUAGE, null))
        set(value) {
            prefs.edit().apply {
                if (value == null) remove(KEY_LANGUAGE) else putString(KEY_LANGUAGE, value.tag)
            }.apply()
        }

    /**
     * Réglage des langues vu comme une seule liste (écran « Langues ») : langue choisie, langues cochées et mode multilingue,
     * lus et écrits ensemble pour rester cohérents (voir [LanguageList]).
     */
    var languageSetup: LanguageSetup
        get() = LanguageSetup(keyboardLanguage, multilingualSelection, isMultilingualEnabled)
        set(value) {
            keyboardLanguage = value.chosen
            multilingualSelection = value.selection
            isMultilingualEnabled = value.multilingualEnabled
        }

    /** Disposition des lettres choisie pour [language] ; sans choix, celle d'origine de la langue ([LetterArrangement.defaultFor]). */
    fun letterArrangementOf(language: KeyboardLanguage): LetterArrangement =
        LetterArrangement.fromTag(prefs.getString(KEY_ARRANGEMENT_PREFIX + language.tag, null)) ?: LetterArrangement.defaultFor(language)

    /** Enregistre la disposition de [language] ; la disposition d'origine efface le choix. Relue à l'ouverture du prochain champ. */
    fun setLetterArrangement(language: KeyboardLanguage, arrangement: LetterArrangement) {
        prefs.edit().apply {
            if (arrangement == LetterArrangement.defaultFor(language)) {
                remove(KEY_ARRANGEMENT_PREFIX + language.tag)
            } else {
                putString(KEY_ARRANGEMENT_PREFIX + language.tag, arrangement.tag)
            }
        }.apply()
    }

    /**
     * Emojis récemment utilisés (story 1.15), du plus récent au plus ancien. Stockés localement,
     * comme les autres réglages : juste la liste des derniers emojis choisis, rien n'est analysé.
     */
    var recentEmojis: List<String>
        get() = RecentEmojis.decode(prefs.getString(KEY_RECENT_EMOJIS, null))
        set(value) {
            prefs.edit().putString(KEY_RECENT_EMOJIS, RecentEmojis.encode(value)).apply()
        }

    /**
     * « Apprendre de mes habitudes » : le clavier compte ce que l'utilisateur fait des corrections automatiques
     * (annulée, restée en place) et des mots qu'il valide, pour s'y adapter (apprentissage des habitudes de
     * correction). Activé par défaut, comme la prédiction du mot suivant. Désactivé, plus rien n'est compté ;
     * ce qui l'a déjà été reste jusqu'à l'effacement depuis l'écran des paramètres.
     * Lu par SuggestionController à chaque nouveau champ.
     */
    var isHabitLearningEnabled: Boolean
        get() = prefs.getBoolean(KEY_HABIT_LEARNING, DEFAULT_HABIT_LEARNING)
        set(value) {
            prefs.edit().putBoolean(KEY_HABIT_LEARNING, value).apply()
        }

    /**
     * Saisie par glissement (Paramètres du clavier > Saisie intelligente, 19/11/2026) : le doigt glisse de lettre en lettre sans
     * se lever, le mot s'écrit au relâchement ([fr.junade.taipo.dictionary.GestureDecoder]). Désactivée par défaut, dans tous
     * les builds (décision du 19/11/2026) : l'utilisateur l'active dans les paramètres.
     */
    /**
     * Position des appuis dans les touches pour l'autocorrection (04/12/2026, comme Gboard ; voir [fr.junade.taipo.dictionary.TypedTouches]).
     * Active par défaut. Le build debug permet de la couper (Paramètres du clavier > Saisie intelligente) pour comparer à l'usage ;
     * en release, elle est toujours active, quel que soit le réglage enregistré.
     */
    var isTouchPositionEnabled: Boolean
        get() = !BuildConfig.DEBUG || prefs.getBoolean(KEY_TOUCH_POSITION, true)
        set(value) {
            prefs.edit().putBoolean(KEY_TOUCH_POSITION, value).apply()
        }

    /**
     * Moteur de recherche des corrections (étape 4 du plan du 18/12/2026, docs/plan-autocorrection-frappe-en-marchant.md) : le nouveau
     * moteur ([fr.junade.taipo.dictionary.search.SearchEngine.TRIE]) par défaut. Le build debug permet de revenir à l'ancien
     * (Paramètres du clavier > Saisie intelligente) pour comparer à l'usage, pendant une version ; en release, toujours le nouveau.
     */
    var isTrieSearchEnabled: Boolean
        get() = !BuildConfig.DEBUG || prefs.getBoolean(KEY_TRIE_SEARCH, true)
        set(value) {
            prefs.edit().putBoolean(KEY_TRIE_SEARCH, value).apply()
        }

    var isSwipeTypingEnabled: Boolean
        get() = prefs.getBoolean(KEY_SWIPE_TYPING, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SWIPE_TYPING, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "keyboard_prefs"
        private const val KEY_THEME_CHOICE = "theme_choice"
        private const val KEY_FLOATING = "floating_keyboard"
        private const val KEY_KEYBOARD_FONT = "keyboard_font"
        private const val KEY_BACKDROP = "keyboard_backdrop"
        private const val KEY_BACKDROP_ANIMATED = "keyboard_backdrop_animated"
        private const val KEY_BACKDROP_SEED = "keyboard_backdrop_seed"
        private const val KEY_BACKDROP_PHOTO_VERSION = "keyboard_backdrop_photo_version"
        private const val KEY_SWIPE_TYPING = "swipe_typing"
        private const val KEY_FLOATING_WIDTH = "floating_keyboard_width"
        private const val KEY_FLOATING_X = "floating_keyboard_x"
        private const val KEY_FLOATING_Y = "floating_keyboard_y"
        private const val SUFFIX_PORTRAIT = "_portrait"
        private const val SUFFIX_LANDSCAPE = "_landscape"
        private const val KEY_ACCENT_PALETTE = "accent_palette"
        private const val KEY_KEY_SHAPE = "key_shape"
        private const val KEY_MOTION_STYLE = "motion_style"
        private const val KEY_KEY_PREVIEW = "key_preview"
        private const val KEY_PINNED_AI_ACTIONS = "pinned_ai_actions"
        private const val KEY_AI_PANEL_OPEN_COUNT = "ai_panel_open_count"
        private const val KEY_TRANSLATION_TARGET = "translation_target"
        private const val KEY_TRANSLATION_RECENT = "translation_recent"
        private const val KEY_TRANSLATION_SOURCE = "translation_source"
        private const val KEY_NUMBER_ROW = "number_row_enabled"
        private const val KEY_TOUCH_POSITION = "touch_position_enabled"
        private const val KEY_TRIE_SEARCH = "trie_search_enabled"
        const val DEFAULT_NUMBER_ROW = false
        private const val KEY_NUMBER_ROW_PASSWORD_ONLY = "number_row_password_only"
        const val DEFAULT_NUMBER_ROW_PASSWORD_ONLY = false
        private const val KEY_SHOW_EMOJI_KEY = "show_emoji_key"
        private const val KEY_SHOW_COMMA_KEY = "show_comma_key"
        private const val KEY_SHOW_PERIOD_KEY = "show_period_key"
        const val DEFAULT_SHOW_BOTTOM_KEY = true
        private const val KEY_CLIPBOARD_HISTORY = "clipboard_history_enabled"
        const val DEFAULT_CLIPBOARD_HISTORY = true
        private const val KEY_SCREENSHOT_SUGGESTION = "screenshot_suggestion_enabled"
        const val DEFAULT_SCREENSHOT_SUGGESTION = false
        private const val KEY_DIGIT_SWIPE_USED = "digit_swipe_used"
        private const val KEY_KEY_SOUND = "key_sound_enabled"
        const val DEFAULT_KEY_SOUND = true
        private const val KEY_SOUND_VOLUME = "key_sound_volume_percent"
        private const val KEY_VOLUME_RESCALED = "key_sound_volume_rescaled"
        private const val KEY_BAR_SOUND = "bar_sound_enabled"
        const val DEFAULT_BAR_SOUND = true
        private const val KEY_HAPTIC_INTENSITY = "haptic_intensity"
        private const val KEY_KEYBOARD_HEIGHT = "keyboard_height"
        private const val KEY_BOTTOM_MARGIN = "bottom_margin_dp"
        private const val KEY_ONE_HANDED_MODE = "one_handed_mode"
        private const val KEY_ONE_HANDED_SIDE = "one_handed_side"
        private const val KEY_ONE_HANDED_WIDTH = "one_handed_width_percent"
        private const val KEY_LANGUAGE = "keyboard_language"
        private const val KEY_MULTILINGUAL = "multilingual_enabled"
        private const val KEY_MULTILINGUAL_LANGUAGES = "multilingual_languages"
        private const val KEY_MULTILINGUAL_ACTIVE = "multilingual_active_language"
        private const val KEY_ARRANGEMENT_PREFIX = "letter_arrangement_"
        private const val KEY_RECENT_EMOJIS = "recent_emojis"
        private const val KEY_HABIT_LEARNING = "habit_learning_enabled"
        const val DEFAULT_HABIT_LEARNING = true
    }
}
