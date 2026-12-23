package fr.junade.taipo.bench

import fr.junade.taipo.KeyboardLanguage
import fr.junade.taipo.dictionary.Autocorrection
import fr.junade.taipo.dictionary.DecisionTrace
import fr.junade.taipo.dictionary.Dictionary
import fr.junade.taipo.dictionary.TypedTouches
import fr.junade.taipo.journal.ClassifiedWord
import fr.junade.taipo.journal.JournalClassifier
import fr.junade.taipo.journal.JournalLine
import fr.junade.taipo.journal.WordCase
import fr.junade.taipo.journal.WordEnding
import fr.junade.taipo.journal.WordLine
import java.io.File

/**
 * Analyse d'un journal de frappe exporté du téléphone (étape 4 de docs/plan-journal-de-frappe.md), sur PC :
 * - **bilan** : part de chaque cas (bonne correction, mauvaise, faute ratée, rien à dire, mot de la bande), classement automatique
 *   comparé aux notes de l'utilisateur, origine des décisions (règle, type de faute, ce qui a fait pencher), mauvaises corrections
 *   et fautes ratées les plus fréquentes ;
 * - **rejeu** : chaque mot tapé repasse dans le moteur actuel (dictionnaire du banc, même mot précédent, mêmes appuis). On voit
 *   aussitôt ce qu'un réglage change sur la vraie frappe. Approché : ni habitudes ni dictionnaire personnel du téléphone, et seule
 *   la correction du dictionnaire est rejouée (pas celle de contexte) ;
 * - `--cases=<fichier>` : écrit les mauvaises corrections et fautes ratées en cas du banc (TSV : tapé, voulu, mot précédent), sans
 *   rien d'autre du journal. Le fichier n'est pas versé au dépôt tel quel : on le relit avant d'en garder des cas.
 *
 * `JournalAnalysis <journal.jsonl> [--no-replay] [--cases=<fichier>] [--engine=legacy]`. Voir docs/plan-journal-de-frappe.md.
 */
object JournalAnalysis {

    private const val TOP = 25

    fun read(file: File): List<JournalLine> =
        file.bufferedReader(Charsets.UTF_8).useLines { lines -> lines.mapNotNull(JournalLine::parse).toList() }

    fun report(words: List<ClassifiedWord>): String = buildString {
        appendLine("Journal de frappe : ${words.size} mots")
        if (words.isEmpty()) return@buildString
        appendLine()
        appendLine("Cas retenus (la note prime)")
        for (case in WordCase.entries) {
            val count = words.count { it.retained == case }
            appendLine("  %-11s %6d  %5.1f %%".format(case.name, count, percent(count, words.size)))
        }
        val corrected = words.count { it.word.ending == WordEnding.KEY && it.word.changed }
        val typedWords = words.count { it.word.ending == WordEnding.KEY }
        appendLine("  mots finis au clavier : $typedWords, corrigés : $corrected (${"%.1f".format(percent(corrected, typedWords))} %)")
        appendNotes(words)
        appendOrigins(words)
        appendTop("Mauvaises corrections (tapé -> corrigé -> final)", words.filter { it.retained == WordCase.BAD }) {
            "${it.word.typed} -> ${it.word.result} -> ${it.final}" + rule(it)
        }
        appendTop("Fautes ratées (tapé -> final)", words.filter { it.retained == WordCase.MISSED }) {
            "${it.word.typed} -> ${it.final}" + rule(it)
        }
    }

    private fun rule(word: ClassifiedWord): String = word.word.origin?.let { "  [${it.rule}${it.kind?.let { kind -> "/$kind" } ?: ""}]" } ?: ""

    private fun StringBuilder.appendNotes(words: List<ClassifiedWord>) {
        val noted = words.filter { it.note != null }
        if (noted.isEmpty()) return
        appendLine()
        appendLine("Notes de l'utilisateur : ${noted.size} (classement automatique -> note)")
        noted.groupingBy { "${it.automatic} -> ${it.note!!.label}" }.eachCount().entries.sortedByDescending { it.value }
            .forEach { appendLine("  %-24s %5d".format(it.key, it.value)) }
        val agree = noted.count { it.automatic == it.retained }
        appendLine("  accord du classement automatique : ${"%.1f".format(percent(agree, noted.size))} %")
        noted.filter { it.note!!.comment.isNotEmpty() }.forEach {
            appendLine("  « ${it.word.typed} » -> ${it.final} : ${it.note!!.comment}")
        }
    }

    private fun StringBuilder.appendOrigins(words: List<ClassifiedWord>) {
        val withOrigin = words.filter { it.word.origin != null }
        if (withOrigin.isEmpty()) return
        appendLine()
        appendLine("Origine des décisions (mots finis au clavier) : source, règle, cas")
        withOrigin.groupingBy { "${it.word.origin!!.source} / ${it.word.origin!!.rule} / ${it.retained}" }.eachCount().entries
            .sortedByDescending { it.value }.forEach { appendLine("  %-50s %5d".format(it.key, it.value)) }
        val corrections = withOrigin.filter { it.word.changed }
        if (corrections.isEmpty()) return
        fun share(label: String, predicate: (ClassifiedWord) -> Boolean) {
            val count = corrections.count(predicate)
            val bad = corrections.count { predicate(it) && it.retained == WordCase.BAD }
            appendLine("  %-40s %5d  dont mauvaises %d".format(label, count, bad))
        }
        appendLine("Ce qui a fait pencher les corrections (décision changée sans l'élément)")
        share("habitudes", { it.word.origin!!.habitsDecided })
        share("mot précédent", { it.word.origin!!.previousDecided })
        share("position des appuis", { it.word.origin!!.touchesDecided })
        share("trois fautes (mots longs)", { it.word.origin!!.threeEdits })
    }

    private fun StringBuilder.appendTop(title: String, words: List<ClassifiedWord>, line: (ClassifiedWord) -> String) {
        if (words.isEmpty()) return
        appendLine()
        appendLine("$title : ${words.size}")
        words.groupingBy(line).eachCount().entries.sortedByDescending { it.value }.take(TOP)
            .forEach { appendLine("  %4d  %s".format(it.value, it.key)) }
    }

    /**
     * Résultat du rejeu d'un mot : ce que le moteur actuel en fait, et s'il donne le mot voulu (le mot final). Seul le dernier mot compte
     * des deux côtés : une coupure (« mebreponds » -> « me réponds ») ou un trait d'union (« Donne-moi ») laisse le mot voulu à la fin.
     */
    class Replay(val word: ClassifiedWord, val now: String) {
        val before: String get() = word.word.result
        val wanted: String get() = word.final
        val wasRight: Boolean get() = lastWord(before) == lastWord(wanted)
        val isRight: Boolean get() = lastWord(now) == lastWord(wanted)

        private fun lastWord(text: String): String = text.substringAfterLast(' ').substringAfterLast('-')
    }

    /**
     * Rejoue les mots finis au clavier de [words] dans [dictionary], comme au clavier ([Autocorrection.correctedText] : contexte
     * compris, après le mot précédent). Dictionnaire personnel : les mots que le journal a vus gagner comme mots personnels.
     */
    fun replay(dictionary: Dictionary, words: List<ClassifiedWord>, language: KeyboardLanguage = KeyboardLanguage.FR): List<Replay> {
        val personal = personalWordsOf(words)
        return words
            .filter { it.word.ending == WordEnding.KEY && !it.word.gesture }
            .map { classified ->
                val line = classified.word
                val prefix = line.previous?.let { "$it " }.orEmpty()
                val output = Autocorrection.correctedText(
                    prefix + line.typed,
                    textMayBeTruncated = true,
                    allowRetro = true,
                    dictionary = dictionary,
                    personalWords = personal,
                    contextual = language == KeyboardLanguage.FR || language == KeyboardLanguage.EN,
                    habitsFor = { null },
                    language = language,
                    touches = touchesOf(line),
                )
                Replay(classified, if (output.startsWith(prefix)) output.substring(prefix.length) else output)
            }
    }

    /** Mots personnels vus dans le journal : mot gardé par la règle des mots personnels, ou gagnant de la recherche comme tel. */
    private fun personalWordsOf(words: List<ClassifiedWord>): Set<String> = words.mapNotNullTo(HashSet()) { classified ->
        val origin = classified.word.origin ?: return@mapNotNullTo null
        when {
            origin.rule == DecisionTrace.Rule.PERSONAL_WORD.name -> classified.word.typed
            origin.rule == DecisionTrace.Rule.PERSONAL_ACCENT.name -> classified.word.result
            origin.winner == DecisionTrace.Winner.PERSONAL.name -> classified.word.result
            else -> null
        }
    }

    fun replayReport(replays: List<Replay>): String = buildString {
        appendLine()
        appendLine("Rejeu dans le moteur actuel : ${replays.size} mots (contexte et mots personnels du journal, sans habitudes)")
        val right = replays.count { it.isRight }
        val wasRight = replays.count { it.wasRight }
        appendLine("  mot voulu obtenu : sur le téléphone $wasRight, maintenant $right")
        val fixed = replays.filter { !it.wasRight && it.isRight }
        val broken = replays.filter { it.wasRight && !it.isRight }
        appendLine("  réparés : ${fixed.size}, cassés : ${broken.size}")
        appendChanges("Réparés (tapé : avant -> maintenant)", fixed)
        appendChanges("Cassés (tapé : avant -> maintenant)", broken)
    }

    private fun StringBuilder.appendChanges(title: String, replays: List<Replay>) {
        if (replays.isEmpty()) return
        appendLine(title)
        replays.groupingBy { "${it.word.word.typed} : ${it.before} -> ${it.now}" }.eachCount().entries.sortedByDescending { it.value }
            .take(TOP).forEach { appendLine("  %4d  %s".format(it.value, it.key)) }
    }

    /** Cas du banc tirés du journal : mot tapé, mot voulu, mot précédent ; rien d'autre. */
    fun benchCases(words: List<ClassifiedWord>): List<String> = words
        .filter { (it.retained == WordCase.BAD || it.retained == WordCase.MISSED) && it.word.ending == WordEnding.KEY }
        .map { "${it.word.typed}\t${it.final}\t${it.word.previous.orEmpty()}" }
        .distinct()

    private fun touchesOf(line: WordLine): TypedTouches? {
        val points = line.touches ?: return null
        val rowHeight = line.rowHeight ?: return null
        if (points.size != line.typed.length) return null
        val offsets = points.map { point -> point?.let { TypedTouches.Offset(it.first.toFloat(), it.second.toFloat()) } }
        return TypedTouches(line.typed, offsets, rowHeight.toFloat())
    }

    private fun percent(part: Int, total: Int): Double = if (total == 0) 0.0 else part * 100.0 / total

    /** Profil du banc pour un code de langue du journal (null : langue inconnue du banc). */
    fun profileFor(code: String): AutocorrectBench.Profile? = (
        listOf(
            AutocorrectBench.FRENCH,
            AutocorrectBench.ENGLISH,
            AutocorrectBench.SPANISH,
            AutocorrectBench.GERMAN,
            AutocorrectBench.ITALIAN,
            AutocorrectBench.PORTUGUESE,
            AutocorrectBench.DUTCH,
        ) + AutocorrectBench.ADDED.values
        ).firstOrNull { it.code == code }

    /** Voir l'en-tête : `java -cp <banc> fr.junade.taipo.bench.JournalAnalysis <journal.jsonl> [options]`. */
    @JvmStatic
    fun main(args: Array<String>) {
        analyze(args)
    }
}

private fun analyze(args: Array<String>) {
    val path = args.firstOrNull { !it.startsWith("--") }
        ?: error("Usage : JournalAnalysis <journal.jsonl> [--no-replay] [--cases=<fichier>] [--engine=legacy]")
    if ("--engine=legacy" in args) AutocorrectBench.engine = fr.junade.taipo.dictionary.search.SearchEngine.LEGACY
    val lines = JournalAnalysis.read(File(path))
    val words = JournalClassifier.group(lines)
    println(JournalAnalysis.report(words))
    if ("--no-replay" !in args) {
        val root = AutocorrectBench.findRoot(File(System.getProperty("user.dir")))
        for ((language, group) in words.groupBy { it.word.language }) {
            val profile = JournalAnalysis.profileFor(language)
            if (profile == null) {
                println("Langue « $language » inconnue du banc : ${group.size} mots non rejoués")
                continue
            }
            val dictionary = AutocorrectBench.dictionaryFor(root, profile)
            print("[$language]")
            println(JournalAnalysis.replayReport(JournalAnalysis.replay(dictionary, group, profile.language)))
        }
    }
    args.firstOrNull { it.startsWith("--cases=") }?.removePrefix("--cases=")?.let { target ->
        val cases = JournalAnalysis.benchCases(words)
        File(target).writeText(cases.joinToString(separator = "") { "$it\n" }, Charsets.UTF_8)
        println("${cases.size} cas écrits dans $target")
    }
}
