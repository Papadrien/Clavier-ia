package fr.junade.taipo.dictionary.search

import fr.junade.taipo.dictionary.KeyProximity

/** Dispositions des tests du moteur TRIE : AZERTY de l'application, avec la rangée du bas (barre d'espace) de Taipo. */
internal object SearchTestLayouts {

    private fun letters(text: String) = text.map { KeyProximity.KeyBox(it, 1f) }

    private val bottom = listOf(
        KeyProximity.KeyBox(null, 1.4f),
        KeyProximity.KeyBox(',', 1f),
        KeyProximity.KeyBox(null, 1f),
        KeyProximity.KeyBox(KeyProximity.SPACE, 4.06f),
        KeyProximity.KeyBox('.', 1f),
        KeyProximity.KeyBox(null, 1.54f),
    )

    val AZERTY: KeyProximity = KeyProximity.fromRows(
        listOf(
            letters("azertyuiop"),
            letters("qsdfghjklm"),
            listOf(KeyProximity.KeyBox(null, 1.4f)) + letters("wxcvbn'") + listOf(KeyProximity.KeyBox(null, 1.6f)),
            bottom,
        ),
    )

    /** QWERTY suédois : å, ö, ä ont leur propre touche. */
    val SWEDISH: KeyProximity = KeyProximity.fromRows(
        listOf(
            letters("qwertyuiopå"),
            letters("asdfghjklöä"),
            listOf(KeyProximity.KeyBox(null, 2f)) + letters("zxcvbnm") + listOf(KeyProximity.KeyBox(null, 2f)),
            bottom,
        ),
    )
}
