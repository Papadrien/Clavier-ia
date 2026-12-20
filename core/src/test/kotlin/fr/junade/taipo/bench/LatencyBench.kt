package fr.junade.taipo.bench

import fr.junade.taipo.dictionary.Dictionary
import java.util.Random

/**
 * Temps du moteur de correction sur cette machine (étape 6 du plan du 18/12/2026) : `main --latency [--lang=<code>]
 * [--engine=legacy]`. Corpus tirés des mots fréquents du dictionnaire du banc, toujours les mêmes (graine fixe) : une faute, deux
 * fautes, deux mots collés, puis la bande de suggestions sur des débuts de mot et sur des mots à deux fautes. Chaque texte est
 * mesuré [PASSES] fois et garde son temps le plus court (les pauses de la machine ne comptent pas), après [WARMUP] passages
 * d'échauffement (compilation à la volée). Les chiffres d'un ordinateur ne valent pas ceux d'un téléphone : ils servent à comparer
 * deux versions du moteur ; les seuils du plan se vérifient sur téléphone (écran « Diagnostic mémoire », AutocorrectionLatencyTest).
 */
object LatencyBench {

    private const val SEED = 11L
    private const val TYPOS = 400
    private const val GLUED = 300
    private const val PREFIXES = 600
    private const val MIN_FREQUENCY = 3_000L
    private const val MIN_LENGTH = 3
    private const val MAX_LENGTH = 10
    private const val WARMUP = 3
    private const val PASSES = 5
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz"
    private val GLUE = listOf("", "n", "v", "b", "c")

    fun report(dictionary: Dictionary, language: String): String = buildString {
        val started = System.nanoTime()
        dictionary.warmSearchIndex()
        val buildMillis = (System.nanoTime() - started) / 1_000_000
        dictionary.warmSuggestionIndex()
        appendLine(
            "== Temps, $language, moteur ${dictionary.searchEngine.name} (cette machine) : arbre construit en $buildMillis ms, " +
                "%.1f Mo ==".format(dictionary.searchIndexBytes / 1_048_576.0),
        )
        val corpora = Corpora.of(dictionary)
        line("correction, une faute", corpora.one) { dictionary.correctionFor(it) }
        line("correction, deux fautes", corpora.two) { dictionary.correctionFor(it) }
        line("correction, mots collés", corpora.glued) { dictionary.correctionFor(it) }
        line("bande, début de mot", corpora.prefixes) { dictionary.suggestionSlotsFor(it) }
        line("bande, mot faux", corpora.two) { dictionary.suggestionSlotsFor(it) }
    }

    private inline fun StringBuilder.line(label: String, texts: List<String>, action: (String) -> Unit) {
        repeat(WARMUP) { texts.forEach(action) }
        val best = LongArray(texts.size) { Long.MAX_VALUE }
        repeat(PASSES) {
            texts.forEachIndexed { i, text ->
                val started = System.nanoTime()
                action(text)
                best[i] = minOf(best[i], System.nanoTime() - started)
            }
        }
        best.sort()
        appendLine(
            "${label.padEnd(24)} p50 ${at(best, 0.5)} µs, p95 ${at(best, 0.95)} µs, p99 ${at(best, 0.99)} µs, " +
                "max ${best.last() / 1_000} µs",
        )
    }

    /** Valeur de rang [fraction] de [sorted] (nanosecondes), en microsecondes. */
    private fun at(sorted: LongArray, fraction: Double): Long = sorted[((sorted.size - 1) * fraction).toInt()] / 1_000

    /** Textes mesurés, tirés de [Dictionary.frequencyOf] des mots courants de 3 à 10 lettres. */
    private class Corpora(val one: List<String>, val two: List<String>, val glued: List<String>, val prefixes: List<String>) {
        companion object {
            fun of(dictionary: Dictionary): Corpora {
                val words = dictionary.candidateWords.filter { word ->
                    word.length in MIN_LENGTH..MAX_LENGTH && word.all(Char::isLetter) && dictionary.frequencyOf(word) > MIN_FREQUENCY
                }.sorted()
                val random = Random(SEED)
                fun any() = words[random.nextInt(words.size)]
                fun fault(word: String): String {
                    val i = random.nextInt(word.length)
                    return when (random.nextInt(3)) {
                        0 -> word.substring(0, i) + ALPHABET[random.nextInt(ALPHABET.length)] + word.substring(i + 1)
                        1 -> word.removeRange(i, i + 1)
                        else -> word.substring(0, i) + word[i] + word.substring(i)
                    }
                }
                return Corpora(
                    one = List(TYPOS) { fault(any()) },
                    two = List(TYPOS) { fault(fault(any())) },
                    glued = List(GLUED) { any() + GLUE[random.nextInt(GLUE.size)] + any() },
                    prefixes = List(PREFIXES) { any().let { word -> word.take(1 + random.nextInt(word.length)) } },
                )
            }
        }
    }
}
