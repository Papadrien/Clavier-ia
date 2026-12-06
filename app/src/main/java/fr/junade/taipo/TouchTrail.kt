package fr.junade.taipo

import fr.junade.taipo.dictionary.TypedTouches

/**
 * Position des derniers appuis dans leurs touches (04/12/2026, comme Gboard), pour l'autocorrection du mot en cours : chaque
 * caractère tapé est retenu avec l'écart de l'appui au centre de sa touche ([KeyboardView.lastKeyTouch]), le retour arrière
 * retire le dernier, toute autre touche coupe le mot.
 *
 * Rien n'est aligné à l'aveugle : [touchesFor] ne rend les positions que si les derniers caractères retenus sont exactement
 * le mot qui précède le curseur, précédés d'une coupure. Un mot changé autrement (suggestion touchée, autocorrection, collage,
 * curseur déplacé, saisie par glissement) ne correspond plus : l'autocorrection fait alors sans position, comme avant.
 * Rien n'est écrit sur l'appareil ; seuls les [CAPACITY] derniers caractères sont gardés.
 */
internal class TouchTrail {

    private val chars = StringBuilder()
    private val offsets = ArrayList<TypedTouches.Offset?>()
    private var rowHeight = 0f

    /** Caractère [char] saisi par un appui à [offset] du centre de sa touche (null : position inconnue). */
    fun typed(char: Char, offset: TypedTouches.Offset?, rowHeightInKeyWidths: Float) {
        if (offset != null) rowHeight = rowHeightInKeyWidths
        chars.append(char)
        offsets += offset
        if (chars.length > CAPACITY) {
            val excess = chars.length - CAPACITY
            chars.delete(0, excess)
            offsets.subList(0, excess).clear()
        }
    }

    /** Retour arrière : le dernier caractère retenu s'en va. */
    fun backspace() {
        if (chars.isEmpty()) return
        chars.setLength(chars.length - 1)
        offsets.removeAt(offsets.lastIndex)
    }

    /** Touche qui coupe le mot (espace, Entrée, ponctuation...) : les caractères suivants forment un nouveau mot. */
    fun boundary() = typed(BOUNDARY, null, rowHeight)

    /** Plus rien de fiable (nouveau champ, texte remplacé) : tout est oublié. */
    fun clear() {
        chars.setLength(0)
        offsets.clear()
    }

    /** Positions des appuis de [word] s'il vient d'être tapé tel quel, touche par touche ; sinon null. */
    fun touchesFor(word: String): TypedTouches? {
        if (word.isEmpty() || rowHeight <= 0f) return null
        var end = chars.length
        while (end > 0 && chars[end - 1] == BOUNDARY) end--
        val start = end - word.length
        if (start < 0 || (start > 0 && chars[start - 1] != BOUNDARY)) return null
        if (!chars.substring(start, end).equals(word, ignoreCase = true)) return null
        val wordOffsets = offsets.subList(start, end).toList()
        if (wordOffsets.all { it == null }) return null
        return TypedTouches(word, wordOffsets, rowHeight)
    }

    private companion object {
        const val CAPACITY = 64

        /** Coupure de mot dans [chars] (aucun caractère tapé ne la produit). */
        const val BOUNDARY = '\u0000'
    }
}
