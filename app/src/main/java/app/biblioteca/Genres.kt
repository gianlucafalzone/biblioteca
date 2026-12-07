package app.biblioteca

/**
 * I generi in italiano, per una biblioteca scolastica. Google Books usa le categorie BISAC in inglese
 * («Fiction / Mystery & Detective / General», «Juvenile Fiction / Fantasy & Magic»): qui si traducono nei generi
 * dell'elenco. Il genere si può sempre scegliere o correggere a mano dalla scheda.
 */
object Genres {
    val all = listOf(
        "Narrativa", "Classici", "Giallo", "Thriller", "Horror", "Fantasy", "Fantascienza", "Avventura",
        "Romanzo storico", "Rosa", "Umoristico", "Racconti", "Fiabe e favole", "Ragazzi", "Young adult", "Fumetti",
        "Poesia", "Teatro", "Biografia", "Storia", "Scienze", "Arte", "Musica", "Viaggi", "Religione", "Filosofia",
        "Psicologia", "Lingue e dizionari", "Didattica", "Sport", "Cucina", "Saggistica",
    )

    /** Le sottocategorie della narrativa, nell'ordine in cui si cercano (la prima che c'è vince). */
    private val fiction = listOf(
        "thriller" to "Thriller", "suspense" to "Thriller", "mystery" to "Giallo", "detective" to "Giallo",
        "crime" to "Giallo", "horror" to "Horror", "ghost" to "Horror", "fantasy" to "Fantasy",
        "science fiction" to "Fantascienza", "dystopian" to "Fantascienza", "romance" to "Rosa",
        "historical" to "Romanzo storico", "action & adventure" to "Avventura", "adventure" to "Avventura",
        "humor" to "Umoristico", "classics" to "Classici", "fairy tales" to "Fiabe e favole", "folk" to "Fiabe e favole",
        "legends" to "Fiabe e favole", "short stories" to "Racconti", "comics" to "Fumetti", "graphic novel" to "Fumetti",
    )

    /** Le categorie principali fuori dalla narrativa. */
    private val topLevel = mapOf(
        "comics & graphic novels" to "Fumetti", "poetry" to "Poesia", "drama" to "Teatro", "performing arts" to "Teatro",
        "biography & autobiography" to "Biografia", "history" to "Storia", "science" to "Scienze", "nature" to "Scienze",
        "mathematics" to "Scienze", "technology & engineering" to "Scienze", "medical" to "Scienze",
        "computers" to "Scienze", "art" to "Arte", "photography" to "Arte", "architecture" to "Arte", "design" to "Arte",
        "music" to "Musica", "travel" to "Viaggi", "religion" to "Religione", "bibles" to "Religione",
        "philosophy" to "Filosofia", "psychology" to "Psicologia", "self-help" to "Psicologia",
        "foreign language study" to "Lingue e dizionari", "language arts & disciplines" to "Lingue e dizionari",
        "reference" to "Lingue e dizionari", "education" to "Didattica", "study aids" to "Didattica",
        "sports & recreation" to "Sport", "cooking" to "Cucina", "humor" to "Umoristico",
        "literary criticism" to "Saggistica", "literary collections" to "Classici", "social science" to "Saggistica",
        "political science" to "Saggistica", "business & economics" to "Saggistica", "law" to "Saggistica",
        "family & relationships" to "Psicologia", "health & fitness" to "Scienze",
        // i nomi delle sottocategorie per ragazzi («Juvenile Nonfiction / Science & Nature»)
        "animals" to "Scienze", "language arts" to "Lingue e dizionari", "games & activities" to "Didattica",
    )

    /** Una categoria principale, anche quando il nome è più lungo («science & nature» → «science»). */
    private fun main(name: String): String? =
        topLevel[name] ?: topLevel.entries.firstOrNull { name.startsWith(it.key + " ") }?.value

    private val narrative = setOf("fiction", "juvenile fiction", "young adult fiction")

    /** I generi (al più tre, separati da virgola) dalle categorie di Google; vuoto se non si riconosce niente. */
    fun fromCategories(categories: List<String>): String {
        val genres = LinkedHashSet<String>()
        val readers = LinkedHashSet<String>()
        for (category in categories) {
            val parts = category.split('/').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            if (parts.isEmpty()) continue
            val top = parts[0]
            val rest = parts.drop(1).joinToString(" / ")
            when {
                top in narrative -> {
                    if (top == "juvenile fiction") readers.add("Ragazzi")
                    if (top == "young adult fiction") readers.add("Young adult")
                    genres.add(fiction.firstOrNull { rest.contains(it.first) }?.second ?: "Narrativa")
                }
                top == "juvenile nonfiction" || top == "young adult nonfiction" -> {
                    readers.add(if (top.startsWith("juvenile")) "Ragazzi" else "Young adult")
                    genres.add(parts.getOrNull(1)?.let { main(it) } ?: "Saggistica")
                }
                else -> main(top)?.let { genres.add(it) }
            }
        }
        // «Narrativa» è il ripiego: se c'è un genere più preciso non serve
        if (genres.size > 1) genres.remove("Narrativa")
        return (genres + readers).take(3).joinToString(", ")
    }

    /**
     * La ricerca per ISBN di Google dà solo la categoria principale («Fiction»): per un romanzo serve la scheda
     * completa del volume per sapere se è un giallo, un fantasy… Le altre categorie bastano così.
     */
    fun needsDetail(categories: List<String>): Boolean =
        categories.isEmpty() || categories.any { c -> '/' !in c && c.trim().lowercase() in narrative }

    private val tags = Regex("<[^>]+>")
    private val breaks = Regex("(?i)<br\\s*/?>|</p>|</div>|</li>")
    private val numeric = Regex("&#(\\d+);")
    private val spaces = Regex("[ \\t\\u00A0]+")

    /**
     * La trama dalla descrizione dell'editore: senza HTML e accorciata a una frase intera entro [max] caratteri.
     */
    fun synopsis(description: String, max: Int = 600): String {
        var t = breaks.replace(description, "\n")
        t = tags.replace(t, "")
        t = numeric.replace(t) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: "" }
        t = t.replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&nbsp;", " ")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
        t = t.lines().map { spaces.replace(it, " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        if (t.length <= max) return t
        val cut = t.substring(0, max)
        val end = listOf(". ", "! ", "? ", ".\n", "!\n", "?\n", "» ").maxOf { cut.lastIndexOf(it) }
        return if (end > max / 3) cut.substring(0, end + 1).trimEnd()
        else cut.substring(0, cut.lastIndexOf(' ').coerceAtLeast(1)).trimEnd() + "…"
    }
}
