package app.biblioteca

/**
 * Il frontespizio letto dalla foto (ML Kit): dalle righe di testo, con la loro posizione e altezza, si indovinano
 * titolo, autore, editore e anno. Di solito il titolo è la scritta più grande, l'autore sta sopra, l'editore in
 * fondo con la città e l'anno. È solo una proposta: nella schermata si corregge toccando le righe lette.
 */
object TitlePage {
    data class Line(val text: String, val top: Int, val height: Int)
    data class Guess(val title: String = "", val authors: String = "", val publisher: String = "", val year: String = "")

    private val yearRx = Regex("\\b(1[5-9]\\d\\d|20\\d\\d)\\b")

    private fun letters(text: String) = text.count { it.isLetter() }

    /** Le righe che contano, dall'alto in basso: via quelle senza lettere (salvo un anno) e i segni sparsi. */
    fun useful(lines: List<Line>): List<Line> =
        lines.map { it.copy(text = it.text.trim()) }
            .filter { letters(it.text) >= 2 || yearRx.containsMatchIn(it.text) }
            .sortedBy { it.top }

    fun guess(raw: List<Line>): Guess {
        val lines = useful(raw)
        // l'anno: di solito in fondo, con l'editore
        val year = lines.asReversed().firstNotNullOfOrNull { yearRx.find(it.text)?.value } ?: ""
        val words = lines.filter { letters(it.text) >= 2 }
        if (words.isEmpty()) return Guess(year = year)

        // il titolo: la riga più alta, con quelle accanto quasi altrettanto grandi (titoli su più righe)
        val tallest = words.maxOf { it.height }
        var from = words.indexOfFirst { it.height == tallest }
        var to = from
        while (from > 0 && words[from - 1].height >= tallest * 0.75) from--
        while (to < words.lastIndex && words[to + 1].height >= tallest * 0.75) to++
        val title = words.subList(from, to + 1).joinToString(" ") { it.text }

        val above = words.subList(0, from).filter { !it.text.any(Char::isDigit) }
        val below = words.subList(to + 1, words.size)
        // l'editore: l'ultima riga in fondo, senza la città davanti e senza l'anno
        val last = below.lastOrNull()
        val publisher = last?.let { clean(it.text) } ?: ""
        // l'autore: la riga sopra il titolo; se non c'è, la prima sotto (quando sotto resta anche l'editore)
        val author = above.lastOrNull()?.text
            ?: below.dropLast(1).firstOrNull { !it.text.any(Char::isDigit) }?.text
            ?: ""
        return Guess(sentence(title), names(author), names(publisher), year)
    }

    /** Le città degli editori, da togliere dalla riga dell'editore. */
    private val cities = setOf(
        "milano", "torino", "roma", "firenze", "bologna", "napoli", "venezia", "bari", "palermo", "genova", "padova",
        "trieste", "verona", "novara", "brescia", "bergamo", "pisa", "siena", "parma", "modena", "como", "london",
        "new york", "paris", "berlin", "madrid",
    )

    /** «MILANO, BOMPIANI, 1980» → «BOMPIANI»: via l'anno e la città. */
    private fun clean(text: String): String {
        val parts = yearRx.replace(text, "").split(',', '–', '-', '·').map { it.trim() }.filter { letters(it) >= 2 }
        return parts.firstOrNull { Text.norm(it) !in cities } ?: ""
    }

    private fun shouting(text: String) = letters(text) >= 2 && text.filter { it.isLetter() }.all { it.isUpperCase() }

    /** Un titolo tutto maiuscolo diventa «Il nome della rosa» (i nomi propri si correggono a mano). */
    fun sentence(text: String): String {
        if (!shouting(text)) return text
        val lower = text.lowercase()
        return lower.replaceFirstChar { it.uppercase() }
    }

    /** Nomi tutti maiuscoli: «UMBERTO ECO» → «Umberto Eco», «D'ANNUNZIO» → «D'Annunzio». */
    fun names(text: String): String {
        if (!shouting(text)) return text
        val out = StringBuilder()
        var start = true
        for (c in text.lowercase()) {
            out.append(if (start && c.isLetter()) c.uppercaseChar() else c)
            start = !c.isLetter()
        }
        return out.toString()
    }
}
