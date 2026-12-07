package app.biblioteca

/**
 * Il frontespizio (o la copertina) letto dalla foto con ML Kit: dalle righe di testo, con la loro posizione e altezza,
 * si indovinano titolo, autore, editore e anno.
 *
 * Le regole, in ordine:
 * - si scartano i segni sparsi e le righe che non sono titolo né autore («traduzione di…», «a cura di…», «romanzo»);
 * - l'editore si riconosce dal nome (Mondadori, Einaudi…) o da «editore», «edizioni»; altrimenti è l'ultima riga;
 * - il titolo è la scritta più grande fra quelle rimaste, con le righe accanto quasi altrettanto grandi;
 * - l'autore è la riga che sembra un nome di persona, prima sopra il titolo, poi sotto.
 * È una proposta: nella schermata si corregge toccando le righe lette.
 */
object TitlePage {
    data class Line(val text: String, val top: Int, val height: Int)
    data class Guess(val title: String = "", val authors: String = "", val publisher: String = "", val year: String = "")

    private val yearRx = Regex("\\b(1[5-9]\\d\\d|20\\d\\d)\\b")

    /** Gli editori italiani più comuni e le parole che di solito accompagnano l'editore. */
    private val publishers = listOf(
        "mondadori", "einaudi", "feltrinelli", "bompiani", "rizzoli", "garzanti", "adelphi", "laterza", "zanichelli",
        "giunti", "salani", "piemme", "sellerio", "newton compton", "longanesi", "guanda", "marsilio", "il mulino",
        "utet", "hoepli", "de agostini", "fabbri editori", "mursia", "sansoni", "le monnier", "paravia", "loescher",
        "principato", "petrini", "bur", "sonzogno", "vallardi", "bietti", "corbaccio", "castoldi", "neri pozza",
        "minimum fax", "fazi", "sperling", "electa", "san paolo", "paoline", "elledici", "editore", "editori",
        "editrice", "edizioni", "edition", "verlag", "publishing", "press",
    )

    /** Righe che non sono né titolo né autore: ruoli, generi, diciture di stampa. */
    private val noise = listOf(
        "traduzione", "tradotto", "traduttore", "a cura di", "cura di", "prefazione", "introduzione", "postfazione",
        "illustrazioni", "illustrato", "disegni di", "note di", "con un saggio", "versione di", "nuova edizione",
        "edizione integrale", "prima edizione", "ristampa", "copyright", "isbn", "collana", "romanzo", "racconti",
        "tutti i diritti", "stampato", "volume", "vol",
    )

    /** Particelle dei cognomi, che restano minuscole o maiuscole come capita. */
    private val particles = setOf("de", "di", "da", "del", "della", "von", "van", "la", "le", "d'", "mc")

    private fun letters(text: String) = text.count { it.isLetter() }

    /** Parole intere: «bur» è la BUR, non «burattino». */
    private fun has(text: String, words: List<String>): Boolean {
        val t = " " + Text.norm(text).map { if (it.isLetterOrDigit() || it == '\'') it else ' ' }.joinToString("") + " "
        return words.any { w -> t.contains(" $w ") }
    }

    fun isPublisher(text: String) = has(text, publishers)
    private fun isNoise(text: String) = has(text, noise)

    /** Le righe che contano, dall'alto in basso: via i segni sparsi e le righe fatte più di simboli che di lettere. */
    fun useful(lines: List<Line>): List<Line> =
        lines.map { it.copy(text = it.text.trim()) }
            .filter { l ->
                val chars = l.text.count { !it.isWhitespace() }
                (letters(l.text) >= 2 && letters(l.text) * 2 >= chars) || yearRx.containsMatchIn(l.text)
            }
            .sortedBy { it.top }

    /** «Umberto Eco», «EDMONDO DE AMICIS», «di Italo Calvino»: da due a cinque parole con la maiuscola, senza cifre. */
    fun looksLikeName(text: String): Boolean {
        val words = text.removePrefix("di ").removePrefix("DI ").split(' ', ',').filter { it.isNotBlank() }
        if (words.size !in 2..5 || text.any { it.isDigit() }) return false
        return words.all { w ->
            Text.norm(w) in particles || (w.first().isUpperCase() && w.all { it.isLetter() || it == '\'' || it == '.' || it == '-' })
        }
    }

    fun guess(raw: List<Line>): Guess {
        val lines = useful(raw)
        val year = lines.asReversed().firstNotNullOfOrNull { yearRx.find(it.text)?.value } ?: ""
        val words = lines.filter { letters(it.text) >= 2 }
        if (words.isEmpty()) return Guess(year = year)

        val publisherLines = words.filter { isPublisher(it.text) }
        val candidates = words.filter { it !in publisherLines && !isNoise(it.text) }.ifEmpty { words - publisherLines.toSet() }
        if (candidates.isEmpty()) return Guess(publisher = names(clean(publisherLines.last().text)), year = year)

        // il titolo: la scritta più grande, con le righe vicine quasi altrettanto grandi (titoli su più righe)
        val tallest = candidates.maxOf { it.height }
        var from = candidates.indexOfFirst { it.height == tallest }
        var to = from
        // [next] si aggiunge al titolo se è quasi alta come la più alta e sta subito accanto a [line]
        fun joins(next: Line, line: Line) = next.height >= tallest * 0.75 && kotlin.math.abs(next.top - line.top) <= tallest * 2.2
        while (from > 0 && joins(candidates[from - 1], candidates[from])) from--
        while (to < candidates.lastIndex && joins(candidates[to + 1], candidates[to])) to++
        val titleLines = candidates.subList(from, to + 1)
        val title = titleLines.joinToString(" ") { it.text }
        val titleTop = titleLines.first().top

        // l'autore: un nome di persona, prima sopra il titolo e poi sotto; altrimenti la riga subito sopra
        val above = candidates.subList(0, from)
        val below = candidates.subList(to + 1, candidates.size)
        val authorLine = above.lastOrNull { looksLikeName(it.text) }
            ?: below.firstOrNull { looksLikeName(it.text) }
            ?: above.lastOrNull { !it.text.any(Char::isDigit) }
        val author = authorLine?.text?.let { stripDi(it) } ?: ""

        // l'editore: quello riconosciuto (il più in basso), o l'ultima riga sotto il titolo che non è l'autore
        val publisherLine = publisherLines.lastOrNull { it.top > titleTop } ?: publisherLines.lastOrNull()
            ?: below.lastOrNull { it != authorLine }
        val publisher = publisherLine?.let { clean(it.text) } ?: ""

        return Guess(sentence(title), names(author), names(publisher), year)
    }

    private fun stripDi(text: String) = text.replace(Regex("^(?i)di\\s+"), "").trim()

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
        return text.lowercase().replaceFirstChar { it.uppercase() }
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
