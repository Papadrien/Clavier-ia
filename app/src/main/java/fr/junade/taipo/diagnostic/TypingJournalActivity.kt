package fr.junade.taipo.diagnostic

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import fr.junade.taipo.KeyboardTheme
import fr.junade.taipo.R
import fr.junade.taipo.applySystemBarInsets
import fr.junade.taipo.applyTaipoFontToTree
import fr.junade.taipo.showScreenMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Écran « Journal de frappe » (build debug, bouton en bas de l'accueil) : l'interrupteur (éteint par défaut), l'état du journal, et
 * les boutons « Partager » et « Effacer ». Voir [TypingJournal].
 */
class TypingJournalActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var status: TextView

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(KeyboardTheme.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = resources.getDimensionPixelSize(R.dimen.taipo_settings_screen_padding)
        val gap = resources.getDimensionPixelSize(R.dimen.taipo_settings_gap_md)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        column.addView(TextView(this, null, 0, R.style.TaipoText_Title).apply { setText(R.string.journal_title) })
        column.addView(TextView(this, null, 0, R.style.TaipoText_Caption).apply { setText(R.string.journal_explanation) }, params(gap))
        column.addView(
            Switch(this).apply {
                id = R.id.journal_switch
                setText(R.string.journal_switch)
                isChecked = TypingJournal.enabled(this@TypingJournalActivity)
                setOnCheckedChangeListener { _, checked -> TypingJournal.setEnabled(this@TypingJournalActivity, checked) }
            },
            params(gap),
        )
        status = TextView(this, null, 0, R.style.TaipoText_Info)
        column.addView(status, params(gap))
        column.addView(
            Button(this, null, 0, R.style.TaipoButton_Primary).apply {
                setText(R.string.journal_share)
                setOnClickListener { share() }
            },
            params(gap),
        )
        column.addView(
            Button(this, null, 0, R.style.TaipoButton_Secondary).apply {
                setText(R.string.journal_clear)
                setOnClickListener { clear() }
            },
            params(gap / 2),
        )
        setContentView(ScrollView(this).apply { addView(column) })
        findViewById<View>(android.R.id.content).applyTaipoFontToTree()
        applySystemBarInsets()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun params(top: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = top }

    private fun refreshStatus() {
        scope.launch {
            val state = withContext(Dispatchers.IO) { TypingJournal.status(applicationContext) }
            status.text = getString(
                R.string.journal_status,
                state.lines,
                state.files,
                Formatter.formatShortFileSize(this@TypingJournalActivity, state.bytes),
            )
        }
    }

    private fun share() {
        scope.launch {
            val uri = withContext(Dispatchers.IO) { TypingJournal.export(applicationContext) }
            if (uri == null) {
                showScreenMessage(R.string.journal_empty)
                return@launch
            }
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, getString(R.string.journal_share)))
        }
    }

    private fun clear() {
        scope.launch {
            withContext(Dispatchers.IO) { TypingJournal.clear(applicationContext) }
            showScreenMessage(R.string.journal_cleared)
            refreshStatus()
        }
    }
}
