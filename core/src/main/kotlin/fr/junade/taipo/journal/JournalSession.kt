package fr.junade.taipo.journal

import fr.junade.taipo.dictionary.NgramModel
import fr.junade.taipo.dictionary.TypedTouches

/** Où l'on tape : langue du clavier, application (nom du paquet) et type de champ. */
class JournalField(val language: String, val app: String, val field: String)

/**
 * Le journal de frappe d'une session du clavier (build debug) : numérote les mots, suit les derniers ([RecentWords]) et rend les
 * lignes à écrire. Logique pure ; le clavier l'appelle depuis un seul fil (celui qui écrit le fichier), [recent] depuis un autre :
 * toutes les méthodes sont synchronisées.
 *
 * [firstRef] : premier numéro de mot ; pris à l'heure du démarrage, il reste unique d'un redémarrage du clavier à l'autre.
 */
class JournalSession(firstRef: Long) {

    private var nextRef = firstRef
    private val recentWords = RecentWords()

    /**
     * Le mot [typed], tapé après le texte [before], vient d'être fini par une touche ; [result] est le mot qui reste à sa place.
     * [removed] / [inserted] : le changement fait au texte par l'autocorrection (null : aucun).
     */
    @Synchronized
    @Suppress("LongParameterList")
    fun typed(
        time: Long,
        field: JournalField,
        before: String,
        typed: String,
        result: String,
        strip: List<String>,
        touches: TypedTouches?,
        removed: String?,
        inserted: String?,
        origin: DecisionOrigin?,
    ): List<JournalLine> = finish(
        WordLine(
            ref = nextRef++,
            time = time,
            language = field.language,
            app = field.app,
            field = field.field,
            previous = NgramModel.previousWordOf(before),
            typed = typed,
            result = result,
            ending = WordEnding.KEY,
            strip = strip,
            touches = touches?.let(::touchesOf),
            rowHeight = touches?.rowHeight?.toDouble(),
            removed = removed,
            inserted = inserted,
            origin = origin,
        ),
        before,
    )

    /**
     * [picked] (de sorte [kind]) vient d'être touché dans la bande à la place de [typed], tapé après [before] : suite d'un mot suivi
     * (curseur replacé dessus), ou nouveau mot fini par la bande.
     */
    @Synchronized
    @Suppress("LongParameterList")
    fun picked(
        time: Long,
        field: JournalField,
        before: String,
        typed: String,
        picked: String,
        kind: String,
        strip: List<String>,
        touches: TypedTouches?,
    ): List<JournalLine> {
        recentWords.picked(before, typed, picked, time)?.let { return listOf(it) }
        if (recentWords.recent().any { it.key == RecentWords.contextKey(before) && it.final == picked }) return emptyList()
        val word = WordLine(
            ref = nextRef++,
            time = time,
            language = field.language,
            app = field.app,
            field = field.field,
            previous = NgramModel.previousWordOf(before),
            typed = typed,
            result = picked,
            ending = WordEnding.STRIP,
            strip = strip,
            touches = touches?.let(::touchesOf),
            rowHeight = touches?.rowHeight?.toDouble(),
            stripKind = kind,
        )
        return finish(word, before)
    }

    /** La correction de [original] en [corrected] vient d'être annulée. */
    @Synchronized
    fun undone(time: Long, original: String, corrected: String): List<JournalLine> =
        listOfNotNull(recentWords.undone(original, corrected, time))

    /** Note de l'utilisateur sur le mot [ref]. */
    fun note(time: Long, ref: Long, label: NoteLabel, comment: String): JournalLine = NoteLine(ref, time, label, comment.trim())

    /** Les derniers mots du champ, du plus récent au plus ancien (fenêtre de commentaire). */
    @Synchronized
    fun recent(): List<RecentWords.Entry> = recentWords.recent()

    /** Nouveau champ : plus rien à suivre. */
    @Synchronized
    fun clear() = recentWords.clear()

    private fun finish(word: WordLine, before: String): List<JournalLine> {
        val (line, followUp) = recentWords.finished(word, before)
        return listOfNotNull(followUp, line)
    }

    private fun touchesOf(touches: TypedTouches): List<Pair<Double, Double>?>? =
        touches.allOffsets.takeIf { offsets -> offsets.any { it != null } }?.map { offset ->
            offset?.let { it.dx.toDouble() to it.dy.toDouble() }
        }
}
