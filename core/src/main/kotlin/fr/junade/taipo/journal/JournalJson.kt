package fr.junade.taipo.journal

/**
 * JSON minimal du journal de frappe (debug) : une ligne par objet (JSON Lines). Le module core n'a aucune dépendance : l'écriture
 * et la lecture tiennent ici. Valeurs gérées : texte, nombre, booléen, null, liste et objet (clés dans l'ordre d'insertion).
 */
object JournalJson {

    /** Écrit [value] : [String], [Number], [Boolean], null, [List] ou [Map] à clés texte. */
    fun write(value: Any?): String = StringBuilder().also { append(it, value) }.toString()

    private fun append(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is String -> appendString(out, value)
            is Boolean -> out.append(value)
            is Double -> out.append(if (value.isFinite()) value.toString() else "null")
            is Float -> out.append(if (value.isFinite()) value.toString() else "null")
            is Number -> out.append(value)
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { index, item ->
                    if (index > 0) out.append(',')
                    append(out, item)
                }
                out.append(']')
            }
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, item) in value) {
                    if (item == null) continue // champs absents plutôt que null : lignes plus courtes
                    if (!first) out.append(',')
                    first = false
                    appendString(out, key.toString())
                    out.append(':')
                    append(out, item)
                }
                out.append('}')
            }
            else -> appendString(out, value.toString())
        }
    }

    private fun appendString(out: StringBuilder, text: String) {
        out.append('"')
        for (c in text) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' -> out.append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", c.code))
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    /** Lit un texte JSON : [String], [Double], [Boolean], null, [List] ou [Map]. Lève [IllegalArgumentException] s'il est mal formé. */
    fun read(text: String): Any? {
        val reader = Reader(text)
        val value = reader.value()
        reader.skipSpaces()
        require(reader.atEnd()) { "texte en trop après la valeur JSON" }
        return value
    }

    private class Reader(private val text: String) {
        private var index = 0

        fun atEnd() = index >= text.length

        fun skipSpaces() {
            while (index < text.length && text[index].isWhitespace()) index++
        }

        fun value(): Any? {
            skipSpaces()
            require(index < text.length) { "valeur JSON attendue" }
            return when (val c = text[index]) {
                '{' -> objectValue()
                '[' -> listValue()
                '"' -> stringValue()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> {
                    require(c == '-' || c.isDigit()) { "caractère inattendu « $c »" }
                    numberValue()
                }
            }
        }

        private fun literal(word: String, result: Any?): Any? {
            require(text.startsWith(word, index)) { "« $word » attendu" }
            index += word.length
            return result
        }

        private fun numberValue(): Double {
            val start = index
            while (index < text.length && (text[index].isDigit() || text[index] in "+-.eE")) index++
            return text.substring(start, index).toDouble()
        }

        private fun stringValue(): String {
            index++ // guillemet ouvrant
            val out = StringBuilder()
            while (true) {
                require(index < text.length) { "texte JSON non fermé" }
                val c = text[index++]
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> out.append(escaped())
                    else -> out.append(c)
                }
            }
        }

        private fun escaped(): Char {
            require(index < text.length) { "échappement incomplet" }
            return when (val c = text[index++]) {
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'b' -> '\b'
                'f' -> '\u000C'
                'u' -> {
                    require(index + HEX_DIGITS <= text.length) { "échappement \\u incomplet" }
                    text.substring(index, index + HEX_DIGITS).toInt(HEX_RADIX).toChar().also { index += HEX_DIGITS }
                }
                else -> c // \" \\ \/
            }
        }

        private fun listValue(): List<Any?> {
            index++
            val list = ArrayList<Any?>()
            skipSpaces()
            if (index < text.length && text[index] == ']') {
                index++
                return list
            }
            while (true) {
                list += value()
                skipSpaces()
                require(index < text.length) { "liste JSON non fermée" }
                when (text[index++]) {
                    ',' -> continue
                    ']' -> return list
                    else -> throw IllegalArgumentException("« , » ou « ] » attendu")
                }
            }
        }

        private fun objectValue(): Map<String, Any?> {
            index++
            val map = LinkedHashMap<String, Any?>()
            skipSpaces()
            if (index < text.length && text[index] == '}') {
                index++
                return map
            }
            while (true) {
                skipSpaces()
                require(index < text.length && text[index] == '"') { "clé JSON attendue" }
                val key = stringValue()
                skipSpaces()
                require(index < text.length && text[index] == ':') { "« : » attendu" }
                index++
                map[key] = value()
                skipSpaces()
                require(index < text.length) { "objet JSON non fermé" }
                when (text[index++]) {
                    ',' -> continue
                    '}' -> return map
                    else -> throw IllegalArgumentException("« , » ou « } » attendu")
                }
            }
        }
    }

    private const val HEX_DIGITS = 4
    private const val HEX_RADIX = 16
}
