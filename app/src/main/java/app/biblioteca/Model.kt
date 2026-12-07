package app.biblioteca

import java.text.Normalizer
import java.util.UUID

/**
 * Un libro (un titolo in un'edizione). Ogni scheda ha un identificativo unico, la data dell'ultima modifica e il
 * segno di cancellazione invece di sparire: così più telefoni potranno sincronizzarsi (Firebase) senza perdere niente.
 */
data class Book(
    val id: String = UUID.randomUUID().toString(),
    val isbn: String = "",
    val title: String = "",
    val authors: String = "",
    val publisher: String = "",
    val year: String = "",
    val pages: String = "",
    val language: String = "",
    val subjects: String = "",
    val description: String = "",
    val cover: String = "",
    val notes: String = "",
    /** Da dove vengono i dati: Google Books, Open Library, a mano. */
    val source: String = "",
    val updated: Long = 0,
    val deleted: Boolean = false,
) {
    /** Letto col codice a barre ma ancora senza titolo (non trovato o senza rete). */
    val incomplete: Boolean get() = title.isBlank()

    /**
     * Da chiedere (di nuovo) a Google: letto senza rete, o con i dati presi solo da Open Library perché quel giorno
     * Google non rispondeva (quota finita). Quelli che Google non conosce sono segnati e non si richiedono.
     */
    val waitsForGoogle: Boolean get() = isbn.isNotBlank() && (incomplete || source == Lookup.OPEN_LIBRARY)

    /** I dati trovati online: con [overwrite] sostituiscono quelli che ci sono, altrimenti riempiono solo i vuoti. */
    fun with(info: Lookup.Info, overwrite: Boolean): Book {
        fun pick(old: String, new: String) = if (overwrite) new.ifBlank { old } else old.ifBlank { new }
        return copy(
            title = pick(title, info.title), authors = pick(authors, info.authors),
            publisher = pick(publisher, info.publisher), year = pick(year, info.year), pages = pick(pages, info.pages),
            language = pick(language, info.language), subjects = pick(subjects, info.subjects),
            description = pick(description, info.description), cover = pick(cover, info.cover),
            source = pick(source, info.source),
        )
    }
}

/** Una copia fisica di un libro: il numero di inventario e dove sta. */
data class Copy(
    val id: String = UUID.randomUUID().toString(),
    val bookId: String,
    val inventory: String = "",
    val shelf: String = "",
    val notes: String = "",
    val updated: Long = 0,
    val deleted: Boolean = false,
)

/** I numeri di inventario: di solito progressivi, ma si accetta anche testo («A-12»). */
object Inventory {
    /** In ordine: prima i numeri (per valore), poi il resto in ordine alfabetico. */
    val order: Comparator<String> = Comparator { a, b ->
        val x = a.trim().toLongOrNull()
        val y = b.trim().toLongOrNull()
        when {
            x != null && y != null -> x.compareTo(y)
            x != null -> -1
            y != null -> 1
            else -> a.compareTo(b, ignoreCase = true)
        }
    }

    /**
     * Il prossimo numero libero: uno dopo il più alto fra quelli da [start] in su, o [start] se non ce ne sono. Con
     * più telefoni non ancora collegati, dare a ciascuno un [start] diverso (1, 5001, 10001…) evita i doppioni.
     */
    fun next(existing: Collection<String>, start: Long): String {
        val top = existing.mapNotNull { it.trim().toLongOrNull() }.filter { it >= start }.maxOrNull()
        return ((top?.plus(1)) ?: start).toString()
    }
}

/** Testi per cercare e ordinare: senza accenti e maiuscole, i titoli senza l'articolo davanti. */
object Text {
    private val marks = Regex("\\p{Mn}+")
    private val spaces = Regex("\\s+")

    fun norm(text: String): String = marks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()

    private val articles = listOf("il ", "lo ", "la ", "i ", "gli ", "le ", "un ", "uno ", "una ", "l'", "un'", "the ")

    /** «Il nome della rosa» va sotto la N, come in ogni catalogo. */
    fun sortKey(title: String): String {
        val t = norm(title).trim()
        val article = articles.firstOrNull { t.startsWith(it) && t.length > it.length }
        return if (article != null) t.substring(article.length).trimStart() else t
    }

    /** Ogni parola cercata deve comparire in [haystack] (già passato da [norm]). */
    fun matches(haystack: String, query: String): Boolean =
        norm(query).split(spaces).filter { it.isNotEmpty() }.all { haystack.contains(it) }
}
