package fr.junade.taipo.diagnostic

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import fr.junade.taipo.AppLog
import fr.junade.taipo.BuildConfig
import fr.junade.taipo.clipboard.ScreenshotFinder
import fr.junade.taipo.dictionary.TypedTouches
import fr.junade.taipo.journal.DecisionOrigin
import fr.junade.taipo.journal.JournalField
import fr.junade.taipo.journal.JournalLine
import fr.junade.taipo.journal.JournalSession
import fr.junade.taipo.journal.NoteLabel
import fr.junade.taipo.journal.RecentWords
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Journal de frappe (build debug seulement, voir docs/plan-journal-de-frappe.md) : chaque mot fini, ce que l'autocorrection en a
 * fait et pourquoi, ce que l'utilisateur en a fait ensuite, et ses notes (bouton « bug » de la barre).
 *
 * - Éteint par défaut ; l'interrupteur est dans l'écran Debug ([TypingJournalActivity]). En release, [enabled] est toujours faux.
 * - Jamais dans un champ sensible (mot de passe, code), un champ sans apprentissage (navigation privée), un champ sans
 *   autocorrection (e-mail, adresse web, nombre, téléphone, terminal), ni dans Taipo lui-même (la fenêtre de commentaire comprise),
 *   ni en mode prompt : le clavier n'appelle [startField] avec un champ que s'il est permis.
 * - Un fichier par jour, dans le stockage privé de l'application, jamais envoyé : « Partager » (copie dans le cache, puis
 *   FileProvider) et « Effacer » dans l'écran Debug. Au-delà de [MAX_TOTAL_BYTES], les plus vieux jours partent d'abord.
 *
 * Tout le travail (calcul de l'origine des décisions, suivi des mots, écriture) se fait sur un seul fil, dans l'ordre des appels.
 */
object TypingJournal {

    private const val TAG = "TypingJournal"
    private const val PREFS = "typing_journal"
    private const val KEY_ENABLED = "enabled"
    private const val DIRECTORY = "typing-journal"
    private const val EXPORT_DIRECTORY = "typing-journal-export"
    private const val EXPORT_FILE = "typing-journal.jsonl"

    private const val RECENT_WAIT_MS = 500L

    /** Taille maximale de tous les fichiers du journal : 20 Mo. */
    const val MAX_TOTAL_BYTES = 20L * 1024 * 1024

    private val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, TAG).apply { isDaemon = true } }
    private val session = JournalSession(firstRef = System.currentTimeMillis())

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var enabledCache: Boolean? = null

    /** Champ en cours (application, type), s'il est permis et que le journal est actif ; null sinon (rien n'est noté). */
    @Volatile
    private var currentField: Pair<String, String>? = null

    private var fieldKey: String? = null

    private fun context(context: Context): Context = appContext ?: context.applicationContext.also { appContext = it }

    /** Le journal est allumé (interrupteur de l'écran Debug), en build debug seulement. */
    fun enabled(context: Context): Boolean {
        if (!BuildConfig.DEBUG) return false
        return enabledCache ?: context(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false).also { enabledCache = it }
    }

    fun setEnabled(context: Context, value: Boolean) {
        if (!BuildConfig.DEBUG) return
        context(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()
        enabledCache = value
        if (!value) currentField = null
    }

    /** Vrai si le mot en cours est à noter. */
    val active: Boolean get() = currentField != null

    /**
     * Nouveau champ de l'application [app], de type [field] : [allowed] dit s'il peut être noté (voir la règle en tête). [key]
     * repère le champ (application et identifiant du champ) : revenir au même champ (après la fenêtre de commentaire, par exemple)
     * garde le suivi des derniers mots.
     * [ownApp] : champ de Taipo lui-même ; le suivi n'est alors pas oublié (la fenêtre de commentaire s'ouvre par-dessus le champ).
     */
    @Suppress("LongParameterList")
    fun startField(context: Context, allowed: Boolean, app: String, field: String, key: String, ownApp: Boolean) {
        currentField = if (allowed && enabled(context)) app to field else null
        if (ownApp || key == fieldKey) return
        fieldKey = key
        if (enabled(context)) executor.execute { session.clear() }
    }

    /** Le mot [typed] tapé après [before] vient d'être fini par une touche (voir [JournalSession.typed]). */
    @Suppress("LongParameterList")
    fun typed(
        language: String,
        before: String,
        typed: String,
        result: String,
        strip: List<String>,
        touches: TypedTouches?,
        removed: String?,
        inserted: String?,
        origin: () -> DecisionOrigin?,
    ) {
        val current = journalField(language) ?: return
        val time = System.currentTimeMillis()
        post { session.typed(time, current, before, typed, result, strip, touches, removed, inserted, safely(origin)) }
    }

    /** [picked] a été touché dans la bande à la place de [typed] (voir [JournalSession.picked]). */
    @Suppress("LongParameterList")
    fun picked(language: String, before: String, typed: String, picked: String, kind: String, strip: List<String>, touches: TypedTouches?) {
        val current = journalField(language) ?: return
        val time = System.currentTimeMillis()
        post { session.picked(time, current, before, typed, picked, kind, strip, touches) }
    }

    /** La correction de [original] en [corrected] vient d'être annulée. */
    fun undone(original: String, corrected: String) {
        if (currentField == null) return
        val time = System.currentTimeMillis()
        post { session.undone(time, original, corrected) }
    }

    /** Note de l'utilisateur (fenêtre du bouton « bug ») sur le mot [ref]. */
    fun note(context: Context, ref: Long, label: NoteLabel, comment: String) {
        if (!enabled(context)) return
        val time = System.currentTimeMillis()
        post { listOf(session.note(time, ref, label, comment)) }
    }

    /**
     * Les derniers mots du champ, du plus récent au plus ancien, une fois notés les mots déjà finis (attente brève : le calcul
     * de l'origine d'un mot prend quelques millisecondes).
     */
    fun recent(): List<RecentWords.Entry> {
        // Délai dépassé : les mots déjà notés suffisent.
        runCatching { executor.submit {}.get(RECENT_WAIT_MS, TimeUnit.MILLISECONDS) }
        return session.recent()
    }

    private fun journalField(language: String): JournalField? = currentField?.let { (app, type) -> JournalField(language, app, type) }

    // Outil de debug : une erreur, quelle qu'elle soit, ne doit jamais faire tomber le clavier.
    @Suppress("TooGenericExceptionCaught")
    private fun safely(origin: () -> DecisionOrigin?): DecisionOrigin? = try {
        origin()
    } catch (e: RuntimeException) {
        AppLog.e(TAG, "Origine de la décision non calculée", e)
        null
    }

    @Suppress("TooGenericExceptionCaught")
    private fun post(lines: () -> List<JournalLine>) {
        val context = appContext ?: return
        executor.execute {
            try {
                write(context, lines())
            } catch (e: RuntimeException) {
                AppLog.e(TAG, "Ligne du journal non écrite", e)
            } catch (e: java.io.IOException) {
                AppLog.e(TAG, "Ligne du journal non écrite", e)
            }
        }
    }

    private fun directory(context: Context) = File(context.filesDir, DIRECTORY)

    private fun write(context: Context, lines: List<JournalLine>) {
        if (lines.isEmpty()) return
        val directory = directory(context)
        if (!directory.isDirectory && !directory.mkdirs()) return
        val today = File(directory, "journal-" + SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date()) + ".jsonl")
        makeRoom(directory, today)
        if (today.length() >= MAX_TOTAL_BYTES) return // une journée seule au plafond : plus rien jusqu'à demain
        today.appendText(lines.joinToString(separator = "") { it.toJson() + "\n" })
    }

    /** Au-delà de [MAX_TOTAL_BYTES], les plus vieux jours partent d'abord (jamais celui de [today]). */
    private fun makeRoom(directory: File, today: File) {
        val files = directory.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty().toMutableList()
        var total = files.sumOf { it.length() }
        while (total >= MAX_TOTAL_BYTES) {
            val oldest = files.firstOrNull { it.name != today.name } ?: return
            files.remove(oldest)
            total -= oldest.length()
            if (!oldest.delete()) return
        }
    }

    /** État du journal pour l'écran Debug : nombre de fichiers, de lignes et taille. */
    class Status(val files: Int, val lines: Int, val bytes: Long)

    /** À appeler hors du thread principal. */
    fun status(context: Context): Status {
        val files = directory(context(context)).listFiles()?.filter { it.isFile }.orEmpty()
        val lines = files.sumOf { file -> file.useLines { lines -> lines.count { it.isNotBlank() } } }
        return Status(files.size, lines, files.sumOf { it.length() })
    }

    /**
     * Copie tous les fichiers du journal, dans l'ordre des jours, en un seul fichier du cache, et rend son adresse à partager ;
     * null s'il n'y a rien. Attend la fin des écritures en cours. À appeler hors du thread principal.
     */
    fun export(context: Context): Uri? {
        val app = context(context)
        executor.submit {}.get() // les lignes déjà demandées sont écrites avant la copie
        val files = directory(app).listFiles()?.filter { it.isFile && it.name.endsWith(".jsonl") }?.sortedBy { it.name }.orEmpty()
        if (files.isEmpty()) return null
        val exportDirectory = File(app.cacheDir, EXPORT_DIRECTORY).apply { mkdirs() }
        val target = File(exportDirectory, EXPORT_FILE)
        target.outputStream().use { out -> files.forEach { file -> file.inputStream().use { it.copyTo(out) } } }
        return FileProvider.getUriForFile(app, ScreenshotFinder.authority(app), target)
    }

    /** Efface tous les fichiers du journal et la copie partagée. À appeler hors du thread principal. */
    fun clear(context: Context) {
        val app = context(context)
        executor.submit {
            session.clear()
            directory(app).deleteRecursively()
            File(app.cacheDir, EXPORT_DIRECTORY).deleteRecursively()
        }.get()
    }
}
