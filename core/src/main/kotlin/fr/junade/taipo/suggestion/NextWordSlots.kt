package fr.junade.taipo.suggestion

/**
 * Mots proposés après une espace (rapport Taipo / Gboard du 03/12/2026) : d'abord ceux des habitudes d'écriture ([NextWordModel]),
 * puis, pour remplir la bande, ceux qui suivent le plus souvent le mot précédent d'après les bigrammes livrés avec le dictionnaire
 * (`Dictionary.predictionsAfter`, sans aucun apprentissage). Gboard en propose ainsi même en navigation privée ; Taipo n'en proposait
 * aucun tant que rien n'était appris.
 *
 * Logique pure, testée en JVM (`NextWordSlotsTest`).
 */
object NextWordSlots {

    /** Au plus [slots] mots : [learned] dans l'ordre, puis ceux de [fromDictionary] qui n'y sont pas déjà (casse ignorée). */
    fun merge(learned: List<String>, fromDictionary: List<String>, slots: Int): List<String> {
        if (slots <= 0) return emptyList()
        val result = ArrayList<String>(slots)
        val seen = HashSet<String>()
        for (word in learned + fromDictionary) {
            if (result.size == slots) break
            if (word.isNotEmpty() && seen.add(word.lowercase())) result += word
        }
        return result
    }
}
