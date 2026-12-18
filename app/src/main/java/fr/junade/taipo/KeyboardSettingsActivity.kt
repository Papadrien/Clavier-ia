package fr.junade.taipo

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.Button
import android.widget.CompoundButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import fr.junade.taipo.analytics.Analytics
import fr.junade.taipo.clipboard.ClipboardProvider
import fr.junade.taipo.clipboard.ScreenshotFinder
import fr.junade.taipo.dictionary.CorrectionHabitsProvider
import fr.junade.taipo.dictionary.DictionaryLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Écran « Paramètres du clavier » (v3 : réglages rangés en cartes). Dans l'ordre : Langues (ligne vers [LanguagesActivity]),
 * Disposition des touches (rangée de chiffres, touches du bas), Taille et position (hauteur, marge du bas, mode du clavier :
 * normal, une main ou flottant, et leurs largeurs),
 * Sons et vibrations, Saisie intelligente (apprentissage des habitudes, captures d'écran), puis le lien Confidentialité.
 * En debug seulement : Précision de frappe.
 */
class KeyboardSettingsActivity : Activity() {

    /** Interrupteur « captures d'écran » : remis à faux si la permission d'images est refusée. */
    private var screenshotSwitch: CompoundButton? = null

    /** Vrai pendant que l'interrupteur est changé par le code (refus de la permission) : le changement n'est ni enregistré ni mesuré. */
    private var settingScreenshotSwitch = false

    /** Lecteur d'aperçu du curseur de volume (préparé au premier toucher du curseur). */
    private val previewPlayer by lazy { KeySoundPlayer(applicationContext) }

    // Écrans de l'application : même thème que le clavier (page « Apparence »), voir KeyboardTheme.wrap.
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(KeyboardTheme.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_keyboard_settings)
        val preferences = KeyboardPreferences(this)
        setUpLanguagesRow()
        SettingsRowIcons.apply(this)
        findViewById<android.view.View>(android.R.id.content).applyTaipoFontToTree()
        applySystemBarInsets()

        // « Uniquement dans les champs mot de passe » n'a plus d'objet quand la rangée est toujours affichée : l'option est grisée.
        val passwordOnlySwitch = findViewById<CompoundButton>(R.id.switch_number_row_passwords).apply {
            isChecked = preferences.isNumberRowInPasswordFieldsOnly
            isEnabled = !preferences.isNumberRowEnabled
            setOnCheckedChangeListener { _, checked ->
                preferences.isNumberRowInPasswordFieldsOnly = checked
                Analytics.setting(this@KeyboardSettingsActivity, "number_row_password_only", checked)
            }
        }
        findViewById<CompoundButton>(R.id.switch_number_row).apply {
            isChecked = preferences.isNumberRowEnabled
            setOnCheckedChangeListener { _, checked ->
                preferences.isNumberRowEnabled = checked
                passwordOnlySwitch.isEnabled = !checked
                Analytics.setting(this@KeyboardSettingsActivity, "number_row", checked)
            }
        }

        // Touches du bas : relues par le clavier à la prochaine ouverture d'un champ.
        findViewById<CompoundButton>(R.id.switch_show_emoji_key).apply {
            isChecked = preferences.isEmojiKeyShown
            setOnCheckedChangeListener { _, checked ->
                preferences.isEmojiKeyShown = checked
                Analytics.setting(this@KeyboardSettingsActivity, "show_emoji_key", checked)
            }
        }
        findViewById<CompoundButton>(R.id.switch_show_comma_key).apply {
            isChecked = preferences.isCommaKeyShown
            setOnCheckedChangeListener { _, checked ->
                preferences.isCommaKeyShown = checked
                Analytics.setting(this@KeyboardSettingsActivity, "show_comma_key", checked)
            }
        }
        findViewById<CompoundButton>(R.id.switch_show_period_key).apply {
            isChecked = preferences.isPeriodKeyShown
            setOnCheckedChangeListener { _, checked ->
                preferences.isPeriodKeyShown = checked
                Analytics.setting(this@KeyboardSettingsActivity, "show_period_key", checked)
            }
        }

        // Bulle au-dessus des touches : relue par le clavier à la prochaine ouverture d'un champ.
        findViewById<CompoundButton>(R.id.switch_key_preview).apply {
            isChecked = preferences.isKeyPreviewEnabled
            setOnCheckedChangeListener { _, checked ->
                preferences.isKeyPreviewEnabled = checked
                Analytics.setting(this@KeyboardSettingsActivity, "key_preview", checked)
            }
        }

        setUpClipboardHistory(preferences)
        setUpScreenshotSuggestions(preferences)

        val radioGroup = findViewById<RadioGroup>(R.id.radio_group_haptic)
        val radioIds = mapOf(
            HapticIntensity.OFF to R.id.radio_haptic_off,
            HapticIntensity.LIGHT to R.id.radio_haptic_light,
            HapticIntensity.MEDIUM to R.id.radio_haptic_medium,
            HapticIntensity.STRONG to R.id.radio_haptic_strong,
        )
        radioGroup.check(radioIds.getValue(preferences.hapticIntensity))
        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            val selected = radioIds.entries.firstOrNull { it.value == checkedId }?.key ?: return@setOnCheckedChangeListener
            preferences.hapticIntensity = selected
            Analytics.setting(this, "haptic", selected.storageKey)
        }

        findViewById<CompoundButton>(R.id.switch_key_sound).apply {
            isChecked = preferences.isKeySoundEnabled
            setOnCheckedChangeListener { _, checked ->
                preferences.isKeySoundEnabled = checked
                updateVolumeVisibility(preferences)
                Analytics.setting(this@KeyboardSettingsActivity, "key_sound", checked)
            }
        }

        findViewById<CompoundButton>(R.id.switch_bar_sound).apply {
            isChecked = preferences.isBarSoundEnabled
            setOnCheckedChangeListener { _, checked ->
                preferences.isBarSoundEnabled = checked
                updateVolumeVisibility(preferences)
                Analytics.setting(this@KeyboardSettingsActivity, "bar_sound", checked)
            }
        }
        setUpSoundVolume(preferences)
        updateVolumeVisibility(preferences)
        setUpBottomMargin(preferences)
        setUpOneHanded(preferences)

        val heightGroup = findViewById<RadioGroup>(R.id.radio_group_height)
        val heightIds = mapOf(
            KeyboardHeight.COMPACT to R.id.radio_height_compact,
            KeyboardHeight.SMALL to R.id.radio_height_small,
            KeyboardHeight.NORMAL to R.id.radio_height_normal,
            KeyboardHeight.LARGE to R.id.radio_height_large,
            KeyboardHeight.EXTRA_LARGE to R.id.radio_height_extra_large,
        )
        heightGroup.check(heightIds.getValue(preferences.keyboardHeight))
        heightGroup.setOnCheckedChangeListener { _, checkedId ->
            val selected = heightIds.entries.firstOrNull { it.value == checkedId }?.key ?: return@setOnCheckedChangeListener
            preferences.keyboardHeight = selected
            Analytics.setting(this, "keyboard_height", selected.storageKey)
        }

        findViewById<CompoundButton>(R.id.switch_swipe_typing).apply {
            isChecked = preferences.isSwipeTypingEnabled
            setOnCheckedChangeListener { _, checked ->
                preferences.isSwipeTypingEnabled = checked
                Analytics.setting(this@KeyboardSettingsActivity, "swipe_typing", checked)
            }
        }
        // Position des appuis dans les touches : interrupteur de comparaison, builds debug seulement (toujours active en release).
        findViewById<View>(R.id.group_touch_position_debug).visibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE
        findViewById<CompoundButton>(R.id.switch_touch_position).apply {
            isChecked = preferences.isTouchPositionEnabled
            setOnCheckedChangeListener { _, checked -> preferences.isTouchPositionEnabled = checked }
        }
        // Moteur de recherche des corrections (étape 4) : retour à l'ancien, builds debug seulement. Les dictionnaires déjà chargés
        // sont oubliés : ils se reconstruisent avec le moteur choisi à l'ouverture du prochain champ.
        findViewById<CompoundButton>(R.id.switch_trie_search).apply {
            isChecked = preferences.isTrieSearchEnabled
            setOnCheckedChangeListener { _, checked ->
                preferences.isTrieSearchEnabled = checked
                DictionaryLoader.evictAll()
            }
        }
        findViewById<CompoundButton>(R.id.switch_habit_learning).apply {
            isChecked = preferences.isHabitLearningEnabled
            setOnCheckedChangeListener { _, checked ->
                preferences.isHabitLearningEnabled = checked
                Analytics.setting(this@KeyboardSettingsActivity, "habit_learning", checked)
            }
        }
        findViewById<View>(R.id.link_privacy).setOnClickListener { startActivity(Intent(this, PrivacyActivity::class.java)) }
        findViewById<Button>(R.id.button_habit_clear).setOnClickListener { confirmClearHabits() }
        KeyboardSettingsSection.fromKey(intent.getStringExtra(EXTRA_SECTION))?.let(::showOnly)
    }

    /**
     * Page d'un seul thème (ouverte depuis une ligne de l'accueil) : son titre devient celui de la page, les autres cartes (et la
     * ligne Langues, qui a la sienne sur l'accueil) sont masquées. Sans section : toutes les cartes, comme avant.
     */
    private fun showOnly(section: KeyboardSettingsSection) {
        title = getString(section.titleRes)
        findViewById<TextView>(R.id.keyboard_settings_heading).setText(section.titleRes)
        val cards = mapOf(
            KeyboardSettingsSection.LAYOUT to (R.id.section_title_layout to R.id.card_layout),
            KeyboardSettingsSection.SIZE to (R.id.section_title_size to R.id.card_size),
            KeyboardSettingsSection.SOUNDS to (R.id.section_title_sounds to R.id.card_sounds),
            KeyboardSettingsSection.SMART to (R.id.section_title_smart to R.id.card_smart),
        )
        listOf(R.id.section_title_languages, R.id.card_languages).forEach { findViewById<View>(it).visibility = View.GONE }
        for ((key, ids) in cards) {
            val (titleId, cardId) = ids
            findViewById<View>(titleId).visibility = View.GONE // le titre de la page le remplace
            val card = findViewById<View>(cardId)
            if (key == section) {
                (card.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { params ->
                    params.topMargin = resources.getDimensionPixelSize(R.dimen.taipo_settings_gap_lg)
                    card.layoutParams = params
                }
            } else {
                card.visibility = View.GONE
            }
        }
        if (section != KeyboardSettingsSection.SMART) {
            // Lien vers vos données : avec la saisie intelligente (apprentissage, presse-papiers).
            findViewById<View>(R.id.link_privacy).visibility = View.GONE
        }
    }

    override fun onStart() {
        super.onStart()
        showLanguagesSummary() // l'écran « Langues » a pu changer la liste
    }

    override fun onDestroy() {
        previewPlayer.release()
        super.onDestroy()
    }

    /**
     * Curseur du volume des sons (0 à 100 %). Au relâchement, un tic de lettre est joué au nouveau volume pour
     * l'entendre ; le réglage est écrit au fil du déplacement et relu par le clavier à l'ouverture du prochain champ.
     */
    private fun setUpSoundVolume(preferences: KeyboardPreferences) {
        val seekBar = findViewById<SeekBar>(R.id.seek_sound_volume)
        val label = findViewById<TextView>(R.id.text_sound_volume)
        fun showValue(percent: Int) {
            label.text = getString(R.string.keyboard_settings_sound_volume_value, percent)
            seekBar.contentDescription = label.text
        }
        seekBar.max = KeySoundVolume.MAX_PERCENT
        seekBar.progress = preferences.keySoundVolumePercent
        showValue(seekBar.progress)
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                showValue(progress)
                if (fromUser) preferences.keySoundVolumePercent = progress
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                previewPlayer.prepare() // synthèse des sons avant le relâchement
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                previewPlayer.volumePercent = bar.progress
                previewPlayer.play(KeySound.KEY)
                Analytics.setting(this@KeyboardSettingsActivity, "sound_volume", bar.progress)
            }
        })
    }

    /** Le curseur du volume n'a d'objet que si le son des touches ou celui de la barre est activé : masqué sinon. */
    private fun updateVolumeVisibility(preferences: KeyboardPreferences) {
        val anySound = preferences.isKeySoundEnabled || preferences.isBarSoundEnabled
        findViewById<View>(R.id.group_sound_volume).visibility = if (anySound) View.VISIBLE else View.GONE
    }

    /** Curseur « Marge inférieure » (0 à 100 dp) : écrit au fil du déplacement, relu par le clavier à l'ouverture du prochain champ. */
    private fun setUpBottomMargin(preferences: KeyboardPreferences) {
        val seekBar = findViewById<SeekBar>(R.id.seek_bottom_margin)
        val label = findViewById<TextView>(R.id.text_bottom_margin)
        fun showValue(dp: Int) {
            label.text = getString(R.string.keyboard_settings_bottom_margin_value, dp)
            seekBar.contentDescription = label.text
        }
        seekBar.max = KeyboardBottomMargin.MAX_DP
        seekBar.progress = preferences.bottomMarginDp
        showValue(seekBar.progress)
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                showValue(progress)
                if (fromUser) preferences.bottomMarginDp = progress
            }

            override fun onStartTrackingTouch(bar: SeekBar) = Unit

            override fun onStopTrackingTouch(bar: SeekBar) {
                Analytics.setting(this@KeyboardSettingsActivity, "bottom_margin", bar.progress)
            }
        })
    }

    /**
     * Mode du clavier : normal, une main (à gauche, à droite) ou flottant, un seul à la fois ; puis les deux largeurs,
     * indépendantes (mode une main, clavier flottant), toujours affichées. Relus à la prochaine ouverture d'un champ.
     */
    private fun setUpOneHanded(preferences: KeyboardPreferences) {
        val group = findViewById<RadioGroup>(R.id.radio_group_keyboard_mode)
        val current = when {
            preferences.isFloatingKeyboard -> R.id.radio_mode_floating
            preferences.oneHandedMode == OneHandedMode.LEFT -> R.id.radio_mode_left
            preferences.oneHandedMode == OneHandedMode.RIGHT -> R.id.radio_mode_right
            else -> R.id.radio_mode_normal
        }
        group.check(current)
        group.setOnCheckedChangeListener { _, checkedId ->
            val (floating, oneHanded, key) = when (checkedId) {
                R.id.radio_mode_left -> Triple(false, OneHandedMode.LEFT, "left")
                R.id.radio_mode_right -> Triple(false, OneHandedMode.RIGHT, "right")
                R.id.radio_mode_floating -> Triple(true, OneHandedMode.OFF, "floating")
                R.id.radio_mode_normal -> Triple(false, OneHandedMode.OFF, "normal")
                else -> return@setOnCheckedChangeListener
            }
            preferences.isFloatingKeyboard = floating
            preferences.oneHandedMode = oneHanded
            Analytics.setting(this, "keyboard_mode", key)
        }

        setUpWidthSlider(
            seekBar = findViewById(R.id.seek_one_handed_width),
            label = findViewById(R.id.text_one_handed_width),
            valueText = R.string.keyboard_settings_one_handed_width_value,
            range = OneHandedWidth.MIN_PERCENT..OneHandedWidth.MAX_PERCENT,
            initial = preferences.oneHandedWidthPercent,
            analyticsKey = "one_handed_width",
        ) { preferences.oneHandedWidthPercent = it }
        setUpWidthSlider(
            seekBar = findViewById(R.id.seek_floating_width),
            label = findViewById(R.id.text_floating_width),
            valueText = R.string.keyboard_settings_floating_width_value,
            range = FloatingWidth.MIN_PERCENT..FloatingWidth.MAX_PERCENT,
            initial = preferences.floatingWidthPercent,
            analyticsKey = "floating_width",
        ) { preferences.floatingWidthPercent = it }
    }

    /** Curseur de largeur en % ([range]) : écrit au fil du déplacement, mesuré au relâchement. */
    @Suppress("LongParameterList")
    private fun setUpWidthSlider(
        seekBar: SeekBar,
        label: TextView,
        valueText: Int,
        range: IntRange,
        initial: Int,
        analyticsKey: String,
        save: (Int) -> Unit,
    ) {
        fun showValue(percent: Int) {
            label.text = getString(valueText, percent)
            seekBar.contentDescription = label.text
        }
        seekBar.max = range.last - range.first
        seekBar.progress = initial - range.first
        showValue(initial)
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                val percent = progress + range.first
                showValue(percent)
                if (fromUser) save(percent)
            }

            override fun onStartTrackingTouch(bar: SeekBar) = Unit

            override fun onStopTrackingTouch(bar: SeekBar) {
                Analytics.setting(this@KeyboardSettingsActivity, analyticsKey, bar.progress + range.first)
            }
        })
    }

    /** Ligne « Langues » : ouvre l'écran des langues (liste, disposition et dictionnaire de chacune). */
    private fun setUpLanguagesRow() {
        findViewById<View>(R.id.button_languages).apply {
            findViewById<TextView>(R.id.row_title).setText(R.string.languages_title)
            setOnClickListener { startActivity(Intent(this@KeyboardSettingsActivity, LanguagesActivity::class.java)) }
        }
        showLanguagesSummary()
    }

    /** Sous-titre de la ligne « Langues » : les langues utilisées (ex. « Français, English »), relu à chaque retour sur l'écran. */
    private fun showLanguagesSummary() {
        val languages = KeyboardPreferences(this).languageSetup.inUse(automaticKeyboardLanguage())
        findViewById<View>(R.id.button_languages).findViewById<TextView>(R.id.row_subtitle).text =
            languages.joinToString(", ") { it.displayName }
    }

    /**
     * « Proposer les captures d'écran récentes » : l'activer demande la permission d'images (un clavier ne peut pas la demander
     * lui-même). Le réglage n'est enregistré qu'une fois la permission accordée ; il reste coché seulement tant qu'elle l'est.
     */
    /** Audit SEC-01 : historique du presse-papiers ; le désactiver efface tout de suite l'historique existant. */
    private fun setUpClipboardHistory(preferences: KeyboardPreferences) {
        val switch = findViewById<CompoundButton>(R.id.switch_clipboard_history)
        switch.isChecked = preferences.isClipboardHistoryEnabled
        switch.setOnCheckedChangeListener { _, checked ->
            preferences.isClipboardHistoryEnabled = checked
            Analytics.setting(this, "clipboard_history", checked)
            if (!checked) {
                val history = ClipboardProvider.historyRepository(this)
                ProcessScope.launch(Dispatchers.IO) { runCatching { history.clearAll() } }
            }
        }
    }

    private fun setUpScreenshotSuggestions(preferences: KeyboardPreferences) {
        val switch = findViewById<CompoundButton>(R.id.switch_screenshot_suggestions)
        if (!ScreenshotFinder.FEATURE_ENABLED) {
            // Fonction désactivée (permission retirée pour Google Play) : la section entière est masquée.
            listOf(R.id.title_screenshot_suggestions, R.id.switch_screenshot_suggestions, R.id.description_screenshot_suggestions)
                .forEach { findViewById<View>(it).visibility = View.GONE }
            return
        }
        screenshotSwitch = switch
        switch.isChecked = preferences.isScreenshotSuggestionEnabled && ScreenshotFinder.hasPermission(this)
        switch.setOnCheckedChangeListener { _, checked ->
            if (settingScreenshotSwitch) return@setOnCheckedChangeListener
            if (checked && !ScreenshotFinder.hasPermission(this)) {
                requestPermissions(ScreenshotFinder.requestedPermissions, REQUEST_SCREENSHOT_PERMISSION)
            } else {
                preferences.isScreenshotSuggestionEnabled = checked
                Analytics.setting(this, "screenshot_suggestions", checked)
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_SCREENSHOT_PERMISSION) return
        val granted = ScreenshotFinder.hasPermission(this)
        KeyboardPreferences(this).isScreenshotSuggestionEnabled = granted
        Analytics.setting(this, "screenshot_suggestions", granted)
        if (!granted) {
            settingScreenshotSwitch = true
            screenshotSwitch?.isChecked = false
            settingScreenshotSwitch = false
            // Audit UX-04 : « Sélectionner des photos » ne suffit pas, les nouvelles captures ne seraient pas visibles.
            val message = if (ScreenshotFinder.hasOnlyPartialAccess(this)) {
                R.string.keyboard_settings_screenshots_partial
            } else {
                R.string.keyboard_settings_screenshots_denied
            }
            showScreenMessage(message)
        }
    }

    /**
     * « Mesure d'usage anonyme » (Aptabase) : activée par défaut, désactivable ici. Désactivée, plus aucun événement n'est
     * créé (le SDK n'est plus appelé). Le passage à « activé » est le seul réglage de mesure qui est lui-même mesuré.
     */
    private fun confirmClearHabits() {
        AlertDialog.Builder(ContextThemeWrapper(this, R.style.MessageDialogTheme))
            .setTitle(R.string.keyboard_settings_habits_clear_title)
            .setMessage(R.string.keyboard_settings_habits_clear_message)
            .setPositiveButton(R.string.keyboard_settings_habits_clear_confirm) { _, _ ->
                CorrectionHabitsProvider.repository(this).clear()
                showScreenMessage(R.string.keyboard_settings_habits_cleared)
            }
            .setNegativeButton(R.string.keyboard_settings_habits_clear_cancel, null)
            .show()
    }

    companion object {
        /** Code de la demande de permission d'images (captures d'écran). */
        private const val REQUEST_SCREENSHOT_PERMISSION = 4101

        /** Section à afficher seule ([KeyboardSettingsSection.storageKey]) ; absente : toutes. */
        const val EXTRA_SECTION = "fr.junade.taipo.extra.KEYBOARD_SETTINGS_SECTION"

        fun intent(context: Context, section: KeyboardSettingsSection): Intent =
            Intent(context, KeyboardSettingsActivity::class.java).putExtra(EXTRA_SECTION, section.storageKey)
    }
}
