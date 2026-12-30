package fr.junade.taipo.dictionary

/**
 * Position de chaque appui du mot tapé (04/12/2026), comme le fait Gboard : les zones de touche restent fixes, mais
 * l'autocorrection sait où le doigt est tombé dans la touche. Un appui au bord de « e », du côté de « r », rend « r » presque
 * aussi plausible que « e » ; un appui en plein centre de « e » rend tout remplacement de cette lettre moins probable.
 *
 * Chaque [Offset] est l'écart entre l'appui et le centre de la touche saisie, horizontalement ([Offset.dx]) et
 * verticalement ([Offset.dy]), en largeurs de touche de lettre. [rowHeight] : hauteur d'une rangée, dans la même unité ; elle
 * place les rangées les unes par rapport aux autres (voir [KeyProximity.touchPenalty]). Un écart null : position inconnue
 * (lettre choisie dans une bulle, collée, dictée...).
 *
 * Les positions ne valent que pour le mot [word] tel qu'il a été tapé : [offsetsFor] ne les rend que pour ce mot, ce qui
 * protège de tout décalage entre le texte du champ et les appuis retenus.
 */
class TypedTouches(val word: String, offsets: List<Offset?>, val rowHeight: Float) {

    /** Écart de l'appui au centre de la touche saisie, en largeurs de touche (x vers la droite, y vers le bas). */
    class Offset(val dx: Float, val dy: Float)

    private val offsets: List<Offset?> = offsets.toList()

    /** Tous les écarts retenus, dans l'ordre des lettres (journal de frappe, debug). */
    val allOffsets: List<Offset?> get() = offsets

    /** Écarts alignés sur [lower] (le mot tapé en minuscules), ou null s'ils ne correspondent pas à ce mot ou sont tous inconnus. */
    internal fun offsetsFor(lower: String): List<Offset?>? {
        if (rowHeight <= 0f || offsets.size != lower.length || offsets.all { it == null }) return null
        return offsets.takeIf { word.lowercase() == lower }
    }
}
