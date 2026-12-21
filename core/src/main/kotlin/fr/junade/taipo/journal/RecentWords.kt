package fr.junade.taipo.journal

/**
 * Suivi des derniers mots finis du champ (journal de frappe) : il reconnaît ce que l'utilisateur en fait ensuite et le rend en
 * lignes « suite » ([FollowUpLine]). Un mot est repéré par le texte qui le précède ([contextKey]) : effacé puis retapé à la même
 * place, il garde ce repère. Logique pure, testée en JVM ; un seul fil l'appelle (le journal le garde sous verrou).
 */
class RecentWords(private val capacity: Int = CAPACITY) {

    /** Un mot suivi : [final] est le mot qui est à sa place maintenant (après les suites déjà notées). */
    class Entry(val ref: Long, val time: Long, val key: String, val typed: String, val result: String, var final: String)

    private val entries = ArrayDeque<Entry>()

    /**
     * Le mot [word] vient d'être fini après le texte [before]. Rend la ligne à écrire (avec [WordLine.retypeOf] si le mot en
     * remplace un suivi à la même place) et la suite éventuelle du mot remplacé (modifié ensuite).
     */
    fun finished(word: WordLine, before: String): Pair<WordLine, FollowUpLine?> {
        val key = contextKey(before)
        val replaced = entries.lastOrNull { it.key == key && word.time - it.time <= RETYPE_WINDOW_MS }
        var line = word
        var followUp: FollowUpLine? = null
        if (replaced != null) {
            entries.remove(replaced)
            line = word.copyWithRetype(replaced.ref)
            if (!word.result.equals(replaced.final, ignoreCase = false)) {
                followUp = FollowUpLine(replaced.ref, word.time, FollowUpKind.EDITED, word.result)
            }
        }
        entries.addLast(Entry(word.ref, word.time, key, word.typed, word.result, word.result))
        while (entries.size > capacity) entries.removeFirst()
        return line to followUp
    }

    /** La correction de [original] en [corrected] vient d'être annulée : suite « annulé » du dernier mot qui y correspond. */
    fun undone(original: String, corrected: String, time: Long): FollowUpLine? {
        val entry = entries.lastOrNull { it.final == corrected && it.typed == original } ?: return null
        entry.final = original
        return FollowUpLine(entry.ref, time, FollowUpKind.UNDONE, original)
    }

    /**
     * Le mot [typed], après le texte [before], vient d'être remplacé par [picked] touché dans la bande. Si c'est un mot suivi (curseur
     * replacé dessus), rend sa suite « choisi dans la bande » ; sinon null : c'est un nouveau mot, fini par la bande.
     */
    fun picked(before: String, typed: String, picked: String, time: Long): FollowUpLine? {
        val key = contextKey(before)
        val entry = entries.lastOrNull { it.key == key && it.final == typed } ?: return null
        if (entry.final == picked) return null
        entry.final = picked
        return FollowUpLine(entry.ref, time, FollowUpKind.PICKED, picked)
    }

    /** Les derniers mots suivis, du plus récent au plus ancien (pour la fenêtre de commentaire). */
    fun recent(): List<Entry> = entries.reversed()

    /** Nouveau champ, ou texte changé hors du clavier : plus rien à suivre. */
    fun clear() = entries.clear()

    companion object {
        /** Les 5 derniers mots du champ (plan du journal). */
        const val CAPACITY = 5

        /** Longueur du texte d'avant qui repère un mot. */
        const val KEY_LENGTH = 48

        /** Un mot retapé à la même place plus de deux minutes après n'est plus pris pour une modification du premier. */
        const val RETYPE_WINDOW_MS = 120_000L

        /** Repère d'un mot : la fin du texte qui le précède, espaces de fin compris (ils séparent les mots). */
        fun contextKey(before: String): String = before.takeLast(KEY_LENGTH)
    }
}

private fun WordLine.copyWithRetype(retypeOf: Long) = WordLine(
    ref = ref,
    time = time,
    language = language,
    app = app,
    field = field,
    previous = previous,
    typed = typed,
    result = result,
    ending = ending,
    strip = strip,
    touches = touches,
    removed = removed,
    inserted = inserted,
    stripKind = stripKind,
    origin = origin,
    retypeOf = retypeOf,
    gesture = gesture,
    rowHeight = rowHeight,
)
