package fr.junade.taipo.diagnostic

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import fr.junade.taipo.AppLog
import fr.junade.taipo.KeyboardTheme
import fr.junade.taipo.R
import fr.junade.taipo.TaipoType
import fr.junade.taipo.applyTaipoFontToTree
import fr.junade.taipo.finishWithMessage
import fr.junade.taipo.journal.NoteLabel
import fr.junade.taipo.journal.RecentWords
import fr.junade.taipo.showScreenMessage
import fr.junade.taipo.useTaipoFont

/**
 * Journal de frappe (build debug) : fenêtre ouverte par le bouton « bug » de la barre. On choisit un des derniers mots (le dernier
 * d'avance), une réponse toute faite et, si l'on veut, un commentaire libre ; « Enregistrer » ajoute une ligne « note » liée au mot.
 * Une fenêtre de dialogue, comme [fr.junade.taipo.ClipboardLabelActivity] : un clavier ne peut pas se taper lui-même. Le champ de
 * commentaire est un champ de Taipo : rien de ce qu'on y tape n'est noté dans le journal.
 */
class JournalNoteActivity : Activity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(KeyboardTheme.wrap(newBase))
    }

    private lateinit var words: RadioGroup
    private lateinit var labels: RadioGroup
    private lateinit var comment: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val recent = TypingJournal.recent()
        if (recent.isEmpty()) {
            finishWithMessage(getString(R.string.journal_note_no_word))
            return
        }
        val gap = resources.getDimensionPixelSize(R.dimen.taipo_dialog_gap)
        val horizontal = resources.getDimensionPixelSize(R.dimen.taipo_dialog_content_padding_horizontal)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                horizontal,
                resources.getDimensionPixelSize(R.dimen.taipo_dialog_content_padding_vertical),
                horizontal,
                resources.getDimensionPixelSize(R.dimen.taipo_dialog_content_padding_bottom),
            )
        }
        root.addView(heading(), matchWidth(0))
        words = wordChoices(recent)
        root.addView(words, matchWidth(gap))
        labels = labelChoices()
        root.addView(labels, matchWidth(gap))
        comment = commentField()
        root.addView(comment, matchWidth(gap))
        root.addView(buttons(gap), matchWidth(gap))
        setContentView(ScrollView(this).apply { addView(root) })
        findViewById<View>(android.R.id.content).applyTaipoFontToTree()
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun heading() = TextView(this).apply {
        text = getString(R.string.journal_note_title)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.taipo_dialog_title_text_size))
        useTaipoFont(TaipoType.Weight.BOLD)
    }

    /** Les derniers mots, le plus récent coché d'avance ; « tapé → final » quand le mot a changé. */
    private fun wordChoices(recent: List<RecentWords.Entry>) = RadioGroup(this).apply {
        id = R.id.journal_note_words
        for (entry in recent) {
            val label = if (entry.final == entry.typed) {
                entry.typed
            } else {
                getString(R.string.journal_note_word_changed, entry.typed, entry.final)
            }
            addView(radio(label, entry.ref))
        }
        check(getChildAt(0).id)
    }

    private fun labelChoices() = RadioGroup(this).apply {
        id = R.id.journal_note_labels
        for ((label, text) in LABELS) addView(radio(getString(text), label))
    }

    private fun radio(label: String, value: Any) = RadioButton(this).apply {
        id = View.generateViewId()
        text = label
        tag = value
    }

    private fun commentField() = EditText(this).apply {
        id = R.id.journal_note_comment
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        hint = getString(R.string.journal_note_comment_hint)
        minLines = 2
    }

    private fun buttons(gap: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        addView(
            Button(this@JournalNoteActivity, null, 0, R.style.TaipoButton_Secondary).apply {
                setText(R.string.journal_note_cancel)
                setOnClickListener { finish() }
            },
        )
        addView(
            Button(this@JournalNoteActivity, null, 0, R.style.TaipoButton_Primary).apply {
                setText(R.string.journal_note_save)
                setOnClickListener { save() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = gap },
        )
    }

    private fun matchWidth(top: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = top }

    private fun save() {
        val ref = findViewById<RadioButton>(words.checkedRadioButtonId)?.tag as? Long ?: return
        val text = comment.text.toString().trim()
        val label = findViewById<RadioButton>(labels.checkedRadioButtonId)?.tag as? NoteLabel
            ?: if (text.isNotEmpty()) NoteLabel.OTHER else null
        if (label == null) {
            showScreenMessage(getString(R.string.journal_note_choose))
            return
        }
        TypingJournal.note(this, ref, label, text)
        AppLog.d(TAG, "Note ajoutée au journal")
        finishWithMessage(getString(R.string.journal_note_saved))
    }

    companion object {
        private const val TAG = "JournalNoteActivity"

        private val LABELS = listOf(
            NoteLabel.GOOD to R.string.journal_note_good,
            NoteLabel.BAD to R.string.journal_note_bad,
            NoteLabel.MISSED to R.string.journal_note_missed,
            NoteLabel.NOTHING to R.string.journal_note_nothing,
            NoteLabel.OTHER to R.string.journal_note_other,
        )

        /** Ouvre la fenêtre depuis le clavier (contexte du service : nouvelle tâche). */
        fun open(context: Context) {
            val intent = Intent(context, JournalNoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (e: android.content.ActivityNotFoundException) {
                AppLog.e(TAG, "Fenêtre de note introuvable", e)
            }
        }
    }
}
