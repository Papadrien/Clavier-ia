package fr.junade.taipo.clipboard

/**
 * Puce de collage dans les champs numériques (29/11/2026) : nombre, téléphone, date ou heure. La copie n'y est proposée que si
 * elle peut aller telle quelle dans le champ : chiffres et séparateurs du type de champ (« 06 12 34 56 78 », « +33 6… »,
 * « 1 234,56 », « 29/11/2026 »). Un texte (« Bonjour », « Votre code est 123456 ») n'y est pas proposé : l'application le
 * refuserait ou n'en garderait que des morceaux.
 *
 * Logique pure, testée en JVM (`NumericPasteTest`).
 */
object NumericPaste {

    enum class Field(internal val separators: String) {
        /** Nombre : signe, séparateurs décimaux et de milliers (espaces comprises, insécables aussi). */
        NUMBER("+-.,   '"),

        /** Téléphone : indicatif, tirets, points, parenthèses, barre, espaces. */
        PHONE("+-.()/   *#"),

        /** Date ou heure. */
        DATETIME("/-.: "),
    }

    /** Longueur maximale d'une copie proposée (au-delà, ce n'est pas un nombre que l'on colle dans ce champ). */
    const val MAX_LENGTH = 40

    /** Vrai si [text] (une copie) peut être collé dans un champ [field] : au moins un chiffre, et rien d'autre que ses séparateurs. */
    fun fits(text: String, field: Field): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) return false
        if (trimmed.none { it in '0'..'9' }) return false
        return trimmed.all { it in '0'..'9' || it in field.separators }
    }
}
