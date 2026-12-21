package fr.junade.taipo.journal

/**
 * Lignes du journal de frappe (build debug, voir docs/plan-journal-de-frappe.md) : une ligne JSON par événement, trois sortes.
 * - [WordLine] : un mot fini (espace, ponctuation, ou mot de la bande), avec ce que le moteur en a fait et pourquoi ;
 * - [FollowUpLine] : ce que l'utilisateur a fait ensuite de ce mot (correction annulée, autre mot de la bande, mot retapé) ;
 * - [NoteLine] : son commentaire, par le bouton « bug » de la barre.
 * Les deux dernières renvoient au mot par son [JournalLine.ref].
 */
sealed class JournalLine {
    /** Instant (millisecondes depuis 1970). */
    abstract val time: Long

    /** Numéro du mot concerné (celui de la ligne pour un [WordLine]). */
    abstract val ref: Long

    abstract fun toMap(): Map<String, Any?>

    fun toJson(): String = JournalJson.write(toMap())

    companion object {
        /** Lit une ligne du journal ; null si elle est vide, mal formée ou d'une sorte inconnue. */
        fun parse(line: String): JournalLine? {
            if (line.isBlank()) return null
            val map = runCatching { JournalJson.read(line) }.getOrNull() as? Map<*, *> ?: return null
            return runCatching {
                when (map["t"]) {
                    WordLine.TYPE -> WordLine.fromMap(map)
                    FollowUpLine.TYPE -> FollowUpLine.fromMap(map)
                    NoteLine.TYPE -> NoteLine.fromMap(map)
                    else -> null
                }
            }.getOrNull()
        }
    }
}

/** Ce qui a fini le mot : une touche (espace, ponctuation) ou un mot touché dans la bande. */
enum class WordEnding { KEY, STRIP }

/**
 * Un mot fini. [typed] : tel que tapé ; [result] : tel qu'il reste dans le texte juste après (le mot corrigé, le mot de la bande, ou
 * [typed]). [removed] / [inserted] : le changement réellement fait au texte par l'autocorrection, qui peut toucher le mot d'avant
 * (correction de contexte). [touches] : décalage de chaque appui depuis le centre de sa touche, en largeurs de touche (x, y), null
 * si inconnu. [strip] : les mots de la bande au moment de finir le mot. [stripKind] : sorte du mot touché dans la bande. [retypeOf] :
 * le mot effacé puis retapé à la même place. [gesture] : mot glissé plutôt que tapé lettre à lettre. [rowHeight] :
 * hauteur d'une rangée en largeurs de touche (pour rejouer [touches]).
 */
@Suppress("LongParameterList") // une ligne du journal : un champ par donnée notée
class WordLine(
    override val ref: Long,
    override val time: Long,
    val language: String,
    val app: String,
    val field: String,
    val previous: String?,
    val typed: String,
    val result: String,
    val ending: WordEnding,
    val strip: List<String> = emptyList(),
    val touches: List<Pair<Double, Double>?>? = null,
    val removed: String? = null,
    val inserted: String? = null,
    val stripKind: String? = null,
    val origin: DecisionOrigin? = null,
    val retypeOf: Long? = null,
    val gesture: Boolean = false,
    val rowHeight: Double? = null,
) : JournalLine() {

    /** Vrai si la frappe a changé le mot (autocorrection à la touche, ou mot de la bande différent du mot tapé). */
    val changed: Boolean get() = result != typed

    override fun toMap(): Map<String, Any?> = linkedMapOf(
        "t" to TYPE,
        "id" to ref,
        "time" to time,
        "lang" to language,
        "app" to app,
        "field" to field,
        "previous" to previous,
        "typed" to typed,
        "result" to result,
        "ending" to ending.name,
        "strip" to strip.takeIf { it.isNotEmpty() },
        "touches" to touches?.map { point -> point?.let { listOf(round(it.first), round(it.second)) } },
        "removed" to removed,
        "inserted" to inserted,
        "stripKind" to stripKind,
        "origin" to origin?.toMap(),
        "retypeOf" to retypeOf,
        "gesture" to gesture.takeIf { it },
        "rowHeight" to rowHeight?.let(::round),
    )

    companion object {
        const val TYPE = "word"

        fun fromMap(map: Map<*, *>) = WordLine(
            ref = map.long("id"),
            time = map.long("time"),
            language = map.text("lang") ?: "",
            app = map.text("app") ?: "",
            field = map.text("field") ?: "",
            previous = map.text("previous"),
            typed = map.text("typed") ?: "",
            result = map.text("result") ?: map.text("typed") ?: "",
            ending = map.text("ending")?.let { runCatching { WordEnding.valueOf(it) }.getOrNull() } ?: WordEnding.KEY,
            strip = (map["strip"] as? List<*>)?.mapNotNull { it as? String }.orEmpty(),
            touches = (map["touches"] as? List<*>)?.map { point ->
                val pair = point as? List<*>
                val x = (pair?.getOrNull(0) as? Number)?.toDouble()
                val y = (pair?.getOrNull(1) as? Number)?.toDouble()
                if (x != null && y != null) x to y else null
            },
            removed = map.text("removed"),
            inserted = map.text("inserted"),
            stripKind = map.text("stripKind"),
            origin = (map["origin"] as? Map<*, *>)?.let(DecisionOrigin::fromMap),
            retypeOf = (map["retypeOf"] as? Number)?.toLong(),
            gesture = map.flag("gesture"),
            rowHeight = (map["rowHeight"] as? Number)?.toDouble(),
        )

        private const val ROUNDING = 100.0

        private fun round(value: Double): Double = Math.round(value * ROUNDING) / ROUNDING
    }
}

/** Ce que l'utilisateur a fait d'un mot, après coup. */
enum class FollowUpKind {
    /** Correction annulée (retour arrière juste après) : le mot tapé est revenu. */
    UNDONE,

    /** Curseur replacé sur le mot, puis un autre mot touché dans la bande. */
    PICKED,

    /** Mot effacé puis retapé autrement à la même place. */
    EDITED,
}

/** Suite donnée au mot [ref] : [kind], et le mot [final] qui le remplace. */
class FollowUpLine(
    override val ref: Long,
    override val time: Long,
    val kind: FollowUpKind,
    val final: String,
) : JournalLine() {
    override fun toMap(): Map<String, Any?> = linkedMapOf("t" to TYPE, "ref" to ref, "time" to time, "kind" to kind.name, "final" to final)

    companion object {
        const val TYPE = "followup"

        fun fromMap(map: Map<*, *>) = FollowUpLine(
            ref = map.long("ref"),
            time = map.long("time"),
            kind = FollowUpKind.valueOf(map.text("kind") ?: ""),
            final = map.text("final") ?: "",
        )
    }
}

/** Réponses toutes faites du bouton « bug ». */
enum class NoteLabel {
    /** Bonne correction. */
    GOOD,

    /** Mauvaise correction. */
    BAD,

    /** Faute pas corrigée. */
    MISSED,

    /** Rien à dire. */
    NOTHING,

    /** Autre (voir le commentaire). */
    OTHER,
}

/** Note de l'utilisateur sur le mot [ref] : [label] et un [comment] libre (vide s'il n'en a pas écrit). */
class NoteLine(
    override val ref: Long,
    override val time: Long,
    val label: NoteLabel,
    val comment: String,
) : JournalLine() {
    override fun toMap(): Map<String, Any?> = linkedMapOf(
        "t" to TYPE,
        "ref" to ref,
        "time" to time,
        "label" to label.name,
        "comment" to comment.takeIf { it.isNotEmpty() },
    )

    companion object {
        const val TYPE = "note"

        fun fromMap(map: Map<*, *>) = NoteLine(
            ref = map.long("ref"),
            time = map.long("time"),
            label = NoteLabel.valueOf(map.text("label") ?: ""),
            comment = map.text("comment") ?: "",
        )
    }
}

internal fun Map<*, *>.text(key: String): String? = this[key] as? String

internal fun Map<*, *>.long(key: String): Long = (this[key] as? Number)?.toLong() ?: error("champ « $key » manquant")

internal fun Map<*, *>.int(key: String): Int = (this[key] as? Number)?.toInt() ?: 0

internal fun Map<*, *>.flag(key: String): Boolean = this[key] as? Boolean ?: false
