package app.biblioteca

/**
 * Il CSV per Excel: in Italia Excel usa il punto e virgola e vuole il segno BOM davanti per leggere le lettere
 * accentate. In lettura il separatore si indovina dalla prima riga (punto e virgola, virgola o tabulazione).
 */
object Csv {
    private const val BOM = '﻿'

    fun write(rows: List<List<String>>, separator: Char = ';'): String {
        val out = StringBuilder().append(BOM)
        for (row in rows) {
            row.forEachIndexed { i, field ->
                if (i > 0) out.append(separator)
                out.append(quote(field, separator))
            }
            out.append("\r\n")
        }
        return out.toString()
    }

    private fun quote(field: String, separator: Char): String {
        val needs = field.any { it == separator || it == '"' || it == '\n' || it == '\r' } ||
            field.startsWith(' ') || field.endsWith(' ')
        return if (needs) "\"" + field.replace("\"", "\"\"") + "\"" else field
    }

    /** Il separatore più frequente nella prima riga (fuori dalle virgolette). */
    fun detect(text: String): Char {
        val counts = mutableMapOf(';' to 0, ',' to 0, '\t' to 0)
        var quoted = false
        for (c in text) {
            if (c == '"') quoted = !quoted
            else if (!quoted && (c == '\n' || c == '\r')) break
            else if (!quoted && c in counts) counts[c] = counts.getValue(c) + 1
        }
        return counts.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key ?: ';'
    }

    /** Le righe del file, ognuna con i suoi campi; le righe tutte vuote si saltano. */
    fun parse(input: String): List<List<String>> {
        val text = input.removePrefix(BOM.toString())
        val separator = detect(text)
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        fun endRow() {
            row.add(field.toString())
            field.setLength(0)
            if (row.any { it.isNotBlank() }) rows.add(row)
            row = mutableListOf()
        }
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        quoted = false
                    }
                } else {
                    field.append(c)
                }
            } else when (c) {
                '"' -> quoted = true
                separator -> {
                    row.add(field.toString())
                    field.setLength(0)
                }
                '\r' -> {
                    if (i + 1 < text.length && text[i + 1] == '\n') i++
                    endRow()
                }
                '\n' -> endRow()
                else -> field.append(c)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }
}
