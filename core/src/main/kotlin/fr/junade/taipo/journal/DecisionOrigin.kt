package fr.junade.taipo.journal

import fr.junade.taipo.dictionary.DecisionTrace
import fr.junade.taipo.dictionary.Dictionary
import fr.junade.taipo.dictionary.HabitContext
import fr.junade.taipo.dictionary.TypedTouches

/**
 * Origine d'une décision de l'autocorrection, pour le journal de frappe : la règle qui a décidé ([DecisionTrace.Rule]), ce qu'a
 * donné la recherche, les étapes d'après le dictionnaire (contexte, tournure habituelle, refus), et ce qui a fait pencher la
 * décision du dictionnaire ([withoutHabits], [withoutPrevious], [withoutTouches] : la correction qu'il aurait faite sans cet
 * élément, seulement si elle diffère ; texte vide = aucune correction).
 */
@Suppress("LongParameterList") // une ligne du journal : un champ par donnée notée
class DecisionOrigin(
    val rule: String,
    val path: String,
    val kind: String? = null,
    val edits: Int = 0,
    val winner: String? = null,
    val margin: Double? = null,
    val threeEdits: Boolean = false,
    val nameForm: Boolean = false,
    val capitalProtected: Boolean = false,
    val dictionaryFixed: Boolean = false,
    val contextApplied: Boolean = false,
    val phraseApplied: Boolean = false,
    val refused: Boolean = false,
    val withoutHabits: String? = null,
    val withoutPrevious: String? = null,
    val withoutTouches: String? = null,
    val habitAccepted: Int = 0,
    val habitContext: Int = 0,
    val habitUsage: Int = 0,
) {
    /** Les habitudes ont changé la décision du dictionnaire. */
    val habitsDecided: Boolean get() = withoutHabits != null

    /** Le mot précédent (bigrammes) a changé la décision du dictionnaire. */
    val previousDecided: Boolean get() = withoutPrevious != null

    /** La position des appuis a changé la décision du dictionnaire. */
    val touchesDecided: Boolean get() = withoutTouches != null

    /** Qui a changé le texte, en un mot : contexte, tournure habituelle, dictionnaire (règle) ou rien. */
    val source: String
        get() = when {
            refused -> "refus"
            phraseApplied -> "tournure habituelle"
            contextApplied && !dictionaryFixed -> "contexte"
            contextApplied -> "dictionnaire + contexte"
            dictionaryFixed && nameForm && rule != DecisionTrace.Rule.SEARCH.name -> "nom propre"
            dictionaryFixed -> "dictionnaire"
            else -> "aucune"
        }

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "rule" to rule,
        "path" to path,
        "kind" to kind,
        "edits" to edits.takeIf { it > 0 },
        "winner" to winner,
        "margin" to margin?.takeIf { it.isFinite() }?.let { Math.round(it * MARGIN_ROUNDING) / MARGIN_ROUNDING },
        "threeEdits" to threeEdits.takeIf { it },
        "nameForm" to nameForm.takeIf { it },
        "capitalProtected" to capitalProtected.takeIf { it },
        "dictionaryFixed" to dictionaryFixed.takeIf { it },
        "contextApplied" to contextApplied.takeIf { it },
        "phraseApplied" to phraseApplied.takeIf { it },
        "refused" to refused.takeIf { it },
        "withoutHabits" to withoutHabits,
        "withoutPrevious" to withoutPrevious,
        "withoutTouches" to withoutTouches,
        "habitAccepted" to habitAccepted.takeIf { it > 0 },
        "habitContext" to habitContext.takeIf { it > 0 },
        "habitUsage" to habitUsage.takeIf { it > 0 },
    )

    companion object {
        private const val MARGIN_ROUNDING = 100.0

        fun fromMap(map: Map<*, *>) = DecisionOrigin(
            rule = map.text("rule") ?: DecisionTrace.Rule.NONE.name,
            path = map.text("path") ?: DecisionTrace.Path.NONE.name,
            kind = map.text("kind"),
            edits = map.int("edits"),
            winner = map.text("winner"),
            margin = (map["margin"] as? Number)?.toDouble(),
            threeEdits = map.flag("threeEdits"),
            nameForm = map.flag("nameForm"),
            capitalProtected = map.flag("capitalProtected"),
            dictionaryFixed = map.flag("dictionaryFixed"),
            contextApplied = map.flag("contextApplied"),
            phraseApplied = map.flag("phraseApplied"),
            refused = map.flag("refused"),
            withoutHabits = map.text("withoutHabits"),
            withoutPrevious = map.text("withoutPrevious"),
            withoutTouches = map.text("withoutTouches"),
            habitAccepted = map.int("habitAccepted"),
            habitContext = map.int("habitContext"),
            habitUsage = map.int("habitUsage"),
        )

        /** Origine d'après [trace] (remplie par [fr.junade.taipo.dictionary.Autocorrection.correctedText]) et [influence]. */
        fun of(trace: DecisionTrace, influence: Influence?) = DecisionOrigin(
            rule = trace.rule.name,
            path = trace.path.name,
            kind = trace.kind?.name,
            edits = trace.edits,
            winner = trace.winner?.name,
            margin = if (trace.path == DecisionTrace.Path.SEARCH) trace.margin else null,
            threeEdits = trace.threeEditsSearched,
            nameForm = trace.nameForm,
            capitalProtected = trace.capitalProtected,
            dictionaryFixed = trace.dictionaryFixed,
            contextApplied = trace.contextApplied,
            phraseApplied = trace.phraseApplied,
            refused = trace.refusedByHabits || trace.refusedAtEnd,
            withoutHabits = influence?.withoutHabits,
            withoutPrevious = influence?.withoutPrevious,
            withoutTouches = influence?.withoutTouches,
            habitAccepted = influence?.habitAccepted ?: 0,
            habitContext = influence?.habitContext ?: 0,
            habitUsage = influence?.habitUsage ?: 0,
        )
    }

    /**
     * Ce qui a fait pencher la décision du dictionnaire : la même décision refaite sans habitudes, sans mot précédent, sans
     * position des appuis (voir [measure]). Champ null : même décision sans l'élément.
     */
    class Influence(
        val withoutHabits: String?,
        val withoutPrevious: String?,
        val withoutTouches: String?,
        val habitAccepted: Int,
        val habitContext: Int,
        val habitUsage: Int,
    ) {
        companion object {
            /**
             * Refait la décision de [dictionary] pour [word] sans chacun des trois éléments, avec les mêmes autres entrées. Trois
             * recherches de plus : à appeler hors du thread principal (le journal le fait sur son propre fil).
             */
            @Suppress("LongParameterList")
            fun measure(
                dictionary: Dictionary,
                word: String,
                personalWords: Collection<String>,
                habits: HabitContext?,
                previousWord: String?,
                touches: TypedTouches?,
            ): Influence {
                fun decide(withHabits: Boolean, withPrevious: Boolean, withTouches: Boolean): String? = dictionary.correctionFor(
                    word,
                    personalWords = personalWords,
                    habits = if (withHabits) habits else null,
                    previousWord = if (withPrevious) previousWord else null,
                    touches = if (withTouches) touches else null,
                )?.takeIf { it != word }

                val actual = decide(withHabits = true, withPrevious = true, withTouches = true)
                fun differing(other: String?): String? = if (other == actual) null else other ?: ""
                val withoutHabits = if (habits == null || habits.isInert()) null else differing(decide(false, true, true))
                val withoutPrevious = if (previousWord == null) null else differing(decide(true, false, true))
                val withoutTouches = if (touches == null) null else differing(decide(true, true, false))
                val score = if (habits != null && actual != null) habits.score(word.lowercase(), actual.lowercase()) else null
                return Influence(
                    withoutHabits = withoutHabits,
                    withoutPrevious = withoutPrevious,
                    withoutTouches = withoutTouches,
                    habitAccepted = score?.accepted ?: 0,
                    habitContext = score?.context ?: 0,
                    habitUsage = score?.usage ?: 0,
                )
            }
        }
    }
}
