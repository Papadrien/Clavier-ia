package fr.junade.taipo.journal

/** Cas d'un mot du journal (plan du journal, « Classement automatique »). */
enum class WordCase {
    /** Corrigé (à l'espace, ou en touchant la correction en gras de la bande), et gardé. */
    GOOD,

    /** Corrigé, puis annulé, remplacé par un mot de la bande ou modifié ensuite. */
    BAD,

    /** Pas corrigé, puis modifié ensuite ou remplacé par un mot de la bande. */
    MISSED,

    /** Pas corrigé, et gardé. */
    NOTHING,

    /** Mot fini en touchant la bande (complétion ou prédiction) : hors du sujet de l'autocorrection. */
    COMPLETION,
}

/** Un mot du journal avec ses suites, sa note, et ses deux classements. */
class ClassifiedWord(val word: WordLine, val followUps: List<FollowUpLine>, val note: NoteLine?) {
    /** Le mot qui reste à la fin, après toutes les suites. */
    val final: String get() = followUps.lastOrNull()?.final ?: word.result

    /** Classement automatique, d'après les lignes « mot » et « suite ». */
    val automatic: WordCase = JournalClassifier.classify(word, followUps)

    /** Classement retenu : la note de l'utilisateur prime ([NoteLabel.OTHER] et [NoteLabel.NOTHING] gardent le classement automatique). */
    val retained: WordCase
        get() = when (note?.label) {
            NoteLabel.GOOD -> WordCase.GOOD
            NoteLabel.BAD -> WordCase.BAD
            NoteLabel.MISSED -> WordCase.MISSED
            NoteLabel.NOTHING -> if (word.changed) WordCase.GOOD else WordCase.NOTHING
            NoteLabel.OTHER, null -> automatic
        }
}

/** Classement automatique des mots du journal. Logique pure, testée en JVM. */
object JournalClassifier {

    fun classify(word: WordLine, followUps: List<FollowUpLine>): WordCase {
        val final = followUps.lastOrNull()?.final ?: word.result
        return when {
            word.ending == WordEnding.STRIP -> stripCase(word, final)
            word.changed -> if (final == word.result) WordCase.GOOD else WordCase.BAD
            final != word.result -> WordCase.MISSED
            else -> WordCase.NOTHING
        }
    }

    /**
     * Mot fini par la bande : le mot tapé lui-même (rien à dire), la correction proposée en gras (celle que l'espace aurait appliquée :
     * bonne correction, journal de frappe du 29/12/2026), un mot qui ne prolonge pas le mot tapé (faute ratée, rattrapée à la main), ou
     * un mot qui le prolonge (complétion).
     */
    private fun stripCase(word: WordLine, final: String): WordCase = when {
        final != word.result -> WordCase.MISSED
        word.result == word.typed -> WordCase.NOTHING
        word.stripKind == AUTOCORRECTION_KIND -> WordCase.GOOD
        word.result.startsWith(word.typed, ignoreCase = true) -> WordCase.COMPLETION
        else -> WordCase.MISSED
    }

    /** Nom de [fr.junade.taipo.dictionary.WordSuggestion.Kind.AUTOCORRECTION], tel que noté dans [WordLine.stripKind]. */
    private const val AUTOCORRECTION_KIND = "AUTOCORRECTION"

    /**
     * Regroupe les lignes d'un journal : chaque mot avec ses suites et sa dernière note. Un mot retapé ([WordLine.retypeOf]) n'est
     * pas compté une seconde fois : sa suite « modifié » est déjà sur le premier.
     */
    fun group(lines: List<JournalLine>): List<ClassifiedWord> {
        val followUps = lines.filterIsInstance<FollowUpLine>().groupBy { it.ref }
        val notes = lines.filterIsInstance<NoteLine>().associateBy { it.ref }
        return lines.filterIsInstance<WordLine>()
            .filter { it.retypeOf == null || notes.containsKey(it.ref) }
            .map { ClassifiedWord(it, followUps[it.ref].orEmpty().sortedBy(FollowUpLine::time), notes[it.ref]) }
    }
}
