package app.biblioteca

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * I dati di un libro dal suo ISBN: prima Google Books (copre bene anche i libri italiani), poi Open Library per
 * quello che manca (spesso la copertina o l'editore). Tutti e due gratuiti e senza chiave.
 */
object Lookup {
    data class Info(
        val title: String = "", val authors: String = "", val publisher: String = "", val year: String = "",
        val pages: String = "", val language: String = "", val subjects: String = "", val description: String = "",
        val cover: String = "", val source: String = "",
        /** Il volume su Google (per chiederne la scheda completa) e le sue categorie in inglese, così come arrivano. */
        val ref: String = "", val categories: List<String> = emptyList(),
    )

    /**
     * La chiave di Google Books (dal segreto GOOGLE_BOOKS_KEY su GitHub): senza, le richieste anonime finiscono spesso
     * nel limite comune a tutti e si usa solo Open Library. [androidHeaders] dicono a Google che chiede questa app,
     * se la chiave è limitata all'app (Setup).
     */
    @Volatile var key: String = ""
    @Volatile var androidHeaders: Map<String, String> = emptyMap()

    /** Da dove vengono i dati quando Google ha risposto ma non conosce il libro: inutile richiederglielo. */
    const val OPEN_LIBRARY_ONLY = "Open Library · non su Google"
    const val OPEN_LIBRARY = "Open Library"

    /**
     * [info] null: non trovato. [offline]: nessuno dei due servizi ha risposto (rete assente o limite raggiunto).
     * [googleDown]: Google non ha risposto (quota del giorno finita o rete): i dati, se ci sono, sono di Open Library
     * e vale la pena richiederli a Google più tardi.
     */
    class Result(val info: Info?, val offline: Boolean, val googleDown: Boolean = false)

    fun find(isbn: String): Result {
        var reached = false
        var googleDown = false
        var google: Info? = null
        var open: Info? = null
        try {
            val withKey = if (key.isNotEmpty()) "&key=$key" else ""
            google = parseGoogle(get("https://www.googleapis.com/books/v1/volumes?q=isbn:$isbn$withKey", androidHeaders), isbn)
            reached = true
        } catch (_: Exception) {
            googleDown = true
        }
        google = google?.let { withDetail(it) }
        if (google == null || google.cover.isEmpty() || google.publisher.isEmpty() || google.year.isEmpty()) {
            try {
                open = parseOpenLibrary(get("https://openlibrary.org/api/books?bibkeys=ISBN:$isbn&format=json&jscmd=data"), isbn)
                reached = true
            } catch (_: Exception) {
            }
        }
        var info = merge(google, open)
        // Google c'era ma non lo conosce: lo si scrive, così «Completa i dati da Google» non lo richiede
        if (google == null && !googleDown && info != null) info = info.copy(source = OPEN_LIBRARY_ONLY)
        return Result(info, offline = !reached, googleDown = googleDown)
    }

    /**
     * Un romanzo: il genere preciso (e spesso una trama più completa) è solo nella scheda del volume, che costa una
     * ricerca in più. Se la scheda non arriva resta quello che c'è.
     */
    fun withDetail(found: Info): Info {
        if (found.ref.isEmpty() || !Genres.needsDetail(found.categories)) return found
        return try {
            val withKey = if (key.isNotEmpty()) "?key=$key" else ""
            val detail = parseGoogleVolume(get("https://www.googleapis.com/books/v1/volumes/${found.ref}$withKey", androidHeaders))
                ?: return found
            found.copy(
                subjects = detail.subjects.ifBlank { found.subjects },
                description = detail.description.ifBlank { found.description },
                cover = found.cover.ifBlank { detail.cover },
            )
        } catch (_: Exception) {
            found
        }
    }

    /**
     * La ricerca per titolo (e cognome dell'autore) per i libri senza ISBN: il titolo letto dalla foto del
     * frontespizio, l'autore se c'è. Se con l'autore non si trova niente si riprova col solo titolo (l'autore letto
     * può essere sbagliato). Prima i libri in italiano. Lancia un'eccezione se Google non risponde.
     */
    fun searchTitle(title: String, authors: String): List<Info> {
        val withKey = if (key.isNotEmpty()) "&key=$key" else ""
        val found = mutableListOf<Info>()
        var answered = false
        // Google: dalla ricerca più stretta alla più larga, ci si ferma alla prima che trova qualcosa
        for (query in titleQueries(title, authors)) {
            try {
                val list = parseGoogleList(get(
                    "https://www.googleapis.com/books/v1/volumes?q=${java.net.URLEncoder.encode(query, "UTF-8")}" +
                        "&maxResults=10&printType=books$withKey", androidHeaders))
                answered = true
                if (list.isNotEmpty()) {
                    found += list
                    break
                }
            } catch (_: Exception) {
                break
            }
        }
        // Open Library: nessuna quota, e ha molti libri vecchi; serve anche quando Google non risponde
        if (found.size < 3) {
            for ((words, author) in openLibraryTries(title, authors)) {
                try {
                    val by = if (author != null) "&author=" + java.net.URLEncoder.encode(author, "UTF-8") else ""
                    val list = parseOpenLibrarySearch(get("https://openlibrary.org/search.json?title=" +
                        java.net.URLEncoder.encode(words, "UTF-8") + by +
                        "&limit=10&fields=title,subtitle,author_name,publisher,first_publish_year,cover_i,language"))
                    answered = true
                    if (list.isNotEmpty()) {
                        found += list
                        break
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }
        if (!answered) throw java.io.IOException("nessuna risposta")
        return rank(found, title, authors)
    }

    /**
     * Le ricerche su Open Library, che non tollera errori: tutte le parole, poi (se non trova niente) togliendone
     * una alla volta, così una parola letta male non blocca la ricerca; in fondo senza l'autore. Al più sei.
     */
    fun openLibraryTries(title: String, authors: String): List<Pair<String, String?>> {
        val words = cleanTitle(title).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val surname = surname(authors)
        val tries = mutableListOf<Pair<String, String?>>(words.joinToString(" ") to surname)
        if (words.size >= 3 || (words.size == 2 && surname != null)) {
            // prima si tolgono le parole lunghe: quelle corte («il», «di») sono lette quasi sempre bene
            words.indices.sortedByDescending { words[it].length }.forEach { skip ->
                tries += words.filterIndexed { i, _ -> i != skip }.joinToString(" ") to surname
            }
        }
        if (surname != null) tries += words.joinToString(" ") to null
        return tries.distinct().take(6)
    }

    /** Le parole comuni dei titoli, per correggere le lettere che l'OCR confonde («delia» → «della»). */
    private val common = setOf(
        "della", "delle", "dello", "degli", "dalla", "dalle", "dallo", "dagli", "nella", "nelle", "nello", "negli",
        "sulla", "sulle", "sullo", "sugli", "alla", "alle", "allo", "agli", "il", "lo", "la", "le", "gli", "un", "uno",
        "una", "di", "da", "in", "con", "per", "tra", "fra", "del", "dei", "nel", "nei", "al", "ai", "dal", "dai", "sul",
        "sui", "the", "of", "and",
    )

    /** Le lettere che l'OCR scambia fra loro. */
    private val confusable = setOf("il", "li", "1l", "l1", "1i", "i1", "0o", "o0", "ce", "ec")

    /** Una parola letta con una sola lettera sbagliata, fra quelle che l'OCR confonde, diventa la parola comune. */
    fun fixWord(word: String): String {
        val w = word.lowercase()
        if (w.length < 2 || w in common) return word
        val match = common.firstOrNull { c ->
            c.length == w.length && c.indices.count { c[it] != w[it] } == 1 &&
                c.indices.first { c[it] != w[it] }.let { i -> "${w[i]}${c[i]}" in confusable }
        } ?: return word
        return if (word.first().isUpperCase()) match.replaceFirstChar { it.uppercase() } else match
    }

    /** Il titolo letto, senza punteggiatura e lettere sparse (rumore dell'OCR) e con le parole comuni corrette. */
    fun cleanTitle(title: String): String =
        title.map { if (it.isLetterOrDigit() || it == '\'') it else ' ' }.joinToString("")
            .split(' ').filter { it.length > 1 || it.equals("e", true) || it.equals("a", true) || it.equals("i", true) }
            .map { fixWord(it) }
            .take(8).joinToString(" ")

    /** Il cognome del primo autore (l'ultima parola), se c'è. */
    fun surname(authors: String): String? =
        authors.split(',', ';').first().trim().split(' ').last().trim().takeIf { it.length > 1 }

    /**
     * Le ricerche da provare: titolo e cognome come campi precisi, poi le stesse parole libere (tollerano una
     * parola letta male), poi il solo titolo.
     */
    fun titleQueries(title: String, authors: String): List<String> {
        val words = cleanTitle(title)
        if (words.isEmpty()) return emptyList()
        val surname = surname(authors)
        return listOfNotNull(
            "intitle:$words" + if (surname != null) " inauthor:$surname" else "",
            if (surname != null) "$words $surname" else null,
            words,
        ).distinct()
    }

    private val openLanguages = mapOf("ita" to "italiano", "eng" to "inglese", "fre" to "francese", "ger" to "tedesco",
        "spa" to "spagnolo", "lat" to "latino")

    /** La ricerca di Open Library (search.json): titolo, autori, un editore, anno della prima edizione, copertina. */
    fun parseOpenLibrarySearch(json: String): List<Info> {
        val docs = JSONObject(json).optJSONArray("docs") ?: return emptyList()
        return (0 until docs.length()).mapNotNull { i ->
            val d = docs.optJSONObject(i) ?: return@mapNotNull null
            val title = listOf(d.optString("title").trim(), d.optString("subtitle").trim()).filter { it.isNotEmpty() }.joinToString(". ")
            if (title.isEmpty()) return@mapNotNull null
            val langs = strings(d.optJSONArray("language"))
            val cover = d.optInt("cover_i", 0)
            Info(
                title = title,
                authors = strings(d.optJSONArray("author_name")).take(3).joinToString(", "),
                publisher = strings(d.optJSONArray("publisher")).firstOrNull() ?: "",
                year = d.optInt("first_publish_year", 0).takeIf { it > 0 }?.toString() ?: "",
                language = if ("ita" in langs) "italiano" else langs.firstOrNull()?.let { openLanguages[it] ?: it } ?: "",
                cover = if (cover > 0) "https://covers.openlibrary.org/b/id/$cover-M.jpg" else "",
                source = OPEN_LIBRARY,
            )
        }
    }

    /** Quanto due testi si somigliano (0…1), a gruppi di tre lettere: regge le lettere lette male dall'OCR. */
    fun similarity(a: String, b: String): Double {
        fun grams(s: String): Set<String> {
            val t = " " + Text.norm(s).map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
                .split(' ').filter { it.isNotEmpty() }.joinToString(" ") + " "
            return if (t.length < 3) emptySet() else (0..t.length - 3).map { t.substring(it, it + 3) }.toSet()
        }
        val x = grams(a)
        val y = grams(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        return 2.0 * x.intersect(y).size / (x.size + y.size)
    }

    /**
     * I risultati in ordine: prima quelli col titolo (e l'autore) più simili a quelli letti, un piccolo vantaggio a
     * quelli in italiano. Via i doppioni e, se ce ne sono di somiglianti, quelli che non c'entrano.
     */
    fun rank(found: List<Info>, title: String, authors: String): List<Info> {
        fun score(i: Info): Double {
            val t = maxOf(similarity(title, i.title), similarity(title, i.title.substringBefore(". ")))
            val a = if (authors.isNotBlank() && i.authors.isNotBlank()) similarity(authors, i.authors) else 0.0
            return 2 * t + a + if (i.language == "italiano") 0.3 else 0.0
        }
        val unique = found.distinctBy { Text.norm(it.title) + "|" + Text.norm(it.authors) + "|" + it.publisher + "|" + it.year }
        val scored = unique.map { it to score(it) }.sortedByDescending { it.second }
        val good = scored.filter { it.second >= 0.6 }
        return (good.ifEmpty { scored }).map { it.first }.take(12)
    }

    /** Tutti i volumi di una risposta di Google Books. */
    fun parseGoogleList(json: String): List<Info> {
        val items = JSONObject(json).optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i -> items.optJSONObject(i)?.let { volume(it) } }
    }

    /** Google prima, Open Library per i campi vuoti. */
    fun merge(first: Info?, second: Info?): Info? {
        if (first == null) return second
        if (second == null) return first
        val merged = first.copy(
            source = "",
            title = first.title.ifBlank { second.title }, authors = first.authors.ifBlank { second.authors },
            publisher = first.publisher.ifBlank { second.publisher }, year = first.year.ifBlank { second.year },
            pages = first.pages.ifBlank { second.pages }, language = first.language.ifBlank { second.language },
            subjects = first.subjects.ifBlank { second.subjects },
            description = first.description.ifBlank { second.description }, cover = first.cover.ifBlank { second.cover },
        )
        val both = merged != first.copy(source = "")
        return merged.copy(source = if (both) "${first.source} + ${second.source}" else first.source)
    }

    private val year = Regex("\\b(1[4-9]\\d\\d|20\\d\\d)\\b")

    private val languages = mapOf(
        "it" to "italiano", "en" to "inglese", "fr" to "francese", "de" to "tedesco", "es" to "spagnolo",
        "pt" to "portoghese", "la" to "latino", "el" to "greco",
    )

    private fun strings(array: JSONArray?, key: String? = null): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val v = if (key == null) array.optString(i) else array.optJSONObject(i)?.optString(key)
            v?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    /** La risposta di Google Books (volumes?q=isbn:…): il volume che ha proprio quell'ISBN, o il primo. */
    fun parseGoogle(json: String, isbn: String): Info? {
        val items = JSONObject(json).optJSONArray("items") ?: return null
        val isbn10 = Isbn.to10(isbn)
        var chosen: JSONObject? = null
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val volume = item.optJSONObject("volumeInfo") ?: continue
            val ids = strings(volume.optJSONArray("industryIdentifiers"), "identifier")
            if (ids.any { it == isbn || it == isbn10 }) {
                chosen = item
                break
            }
            if (chosen == null && ids.isEmpty()) chosen = item
        }
        return chosen?.let { volume(it) }
    }

    /** La scheda completa di un volume (volumes/ID): qui le categorie sono intere («Fiction / Fantasy / Epic»). */
    fun parseGoogleVolume(json: String): Info? = volume(JSONObject(json))

    private fun volume(item: JSONObject): Info? {
        val v = item.optJSONObject("volumeInfo") ?: return null
        val title = listOf(v.optString("title").trim(), v.optString("subtitle").trim()).filter { it.isNotEmpty() }.joinToString(". ")
        if (title.isEmpty()) return null
        val links = v.optJSONObject("imageLinks")
        val cover = (links?.optString("thumbnail")?.takeIf { it.isNotEmpty() } ?: links?.optString("smallThumbnail") ?: "")
            .replace("http://", "https://").replace("&edge=curl", "")
        val pages = v.optInt("pageCount", 0)
        val lang = v.optString("language").trim()
        val categories = strings(v.optJSONArray("categories"))
        return Info(
            title = title,
            authors = strings(v.optJSONArray("authors")).joinToString(", "),
            publisher = v.optString("publisher").trim(),
            year = year.find(v.optString("publishedDate"))?.value ?: "",
            pages = if (pages > 0) pages.toString() else "",
            language = languages[lang] ?: lang,
            subjects = Genres.fromCategories(categories),
            description = Genres.synopsis(v.optString("description")),
            cover = cover,
            source = "Google Books",
            ref = item.optString("id"),
            categories = categories,
        )
    }

    /** La risposta di Open Library (api/books?bibkeys=ISBN:…&jscmd=data). */
    fun parseOpenLibrary(json: String, isbn: String): Info? {
        val book = JSONObject(json).optJSONObject("ISBN:$isbn") ?: return null
        val title = listOf(book.optString("title").trim(), book.optString("subtitle").trim()).filter { it.isNotEmpty() }.joinToString(". ")
        if (title.isEmpty()) return null
        val pages = book.optInt("number_of_pages", 0)
        val cover = book.optJSONObject("cover")
        return Info(
            title = title,
            authors = strings(book.optJSONArray("authors"), "name").joinToString(", "),
            publisher = strings(book.optJSONArray("publishers"), "name").joinToString(", "),
            year = year.find(book.optString("publish_date"))?.value ?: "",
            pages = if (pages > 0) pages.toString() else "",
            cover = cover?.optString("medium")?.takeIf { it.isNotEmpty() } ?: cover?.optString("small") ?: "",
            source = OPEN_LIBRARY,
        )
    }

    private fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "Biblioteca/1.0 (app Android per una biblioteca scolastica)")
        headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
        try {
            if (connection.responseCode != 200) error("risposta ${connection.responseCode}")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
