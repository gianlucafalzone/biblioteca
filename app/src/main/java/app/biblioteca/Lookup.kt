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
        fun search(query: String): List<Info> = parseGoogleList(get(
            "https://www.googleapis.com/books/v1/volumes?q=${java.net.URLEncoder.encode(query, "UTF-8")}" +
                "&maxResults=10&printType=books$withKey", androidHeaders))
        val full = titleQuery(title, authors)
        var found = search(full)
        val bare = titleQuery(title, "")
        if (found.isEmpty() && bare != full) found = search(bare)
        return found.sortedBy { if (it.language == "italiano") 0 else 1 }
    }

    /** «intitle:il nome della rosa inauthor:eco»: dell'autore basta il cognome (il primo autore, l'ultima parola). */
    fun titleQuery(title: String, authors: String): String {
        val surname = authors.split(',', ';').first().trim().split(' ').last().trim().takeIf { it.length > 1 }
        return "intitle:" + title.trim() + if (surname != null) " inauthor:$surname" else ""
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
