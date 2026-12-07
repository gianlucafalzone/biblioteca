package app.biblioteca

/**
 * Esportare e importare il catalogo in CSV (si apre con Excel): una riga per copia, con i dati del libro ripetuti.
 * In importazione le colonne si riconoscono dal nome, anche con nomi diversi («Autore», «N. inventario», «Scaffale»…),
 * così si può caricare anche un registro già fatto in Excel (salvato come CSV).
 */
object Transfer {
    /** Una riga del file: un libro con (al più) una sua copia. */
    data class Row(
        val bookId: String = "", val copyId: String = "", val isbn: String = "", val title: String = "",
        val authors: String = "", val publisher: String = "", val year: String = "", val pages: String = "",
        val language: String = "", val subjects: String = "", val description: String = "", val bookNotes: String = "",
        val cover: String = "", val inventory: String = "", val shelf: String = "", val copyNotes: String = "",
    ) {
        val hasCopy: Boolean get() = copyId.isNotBlank() || inventory.isNotBlank() || shelf.isNotBlank() || copyNotes.isNotBlank()
    }

    private val columns: List<Pair<String, (Row) -> String>> = listOf(
        "Inventario" to { r -> r.inventory },
        "Collocazione" to { r -> r.shelf },
        // ="…": Excel lo tiene come testo, altrimenti scrive 9,78881E+12 e l'ISBN si perde
        "ISBN" to { r -> if (r.isbn.isEmpty()) "" else "=\"${r.isbn}\"" },
        "Titolo" to { r -> r.title },
        "Autori" to { r -> r.authors },
        "Editore" to { r -> r.publisher },
        "Anno" to { r -> r.year },
        "Pagine" to { r -> r.pages },
        "Lingua" to { r -> r.language },
        "Genere" to { r -> r.subjects },
        "Note copia" to { r -> r.copyNotes },
        "Note libro" to { r -> r.bookNotes },
        "Trama" to { r -> r.description },
        "Copertina" to { r -> r.cover },
        "ID libro" to { r -> r.bookId },
        "ID copia" to { r -> r.copyId },
    )

    fun rows(books: List<Book>, copies: List<Copy>): List<Row> {
        val byBook = copies.filter { !it.deleted }.groupBy { it.bookId }
        val out = ArrayList<Row>()
        for (b in books.filter { !it.deleted }.sortedBy { Text.sortKey(it.title) }) {
            val base = Row(
                bookId = b.id, isbn = b.isbn, title = b.title, authors = b.authors, publisher = b.publisher,
                year = b.year, pages = b.pages, language = b.language, subjects = b.subjects,
                description = b.description, bookNotes = b.notes, cover = b.cover,
            )
            val mine = byBook[b.id].orEmpty().sortedWith(compareBy(Inventory.order) { it.inventory })
            if (mine.isEmpty()) out.add(base)
            else mine.forEach { c -> out.add(base.copy(copyId = c.id, inventory = c.inventory, shelf = c.shelf, copyNotes = c.notes)) }
        }
        return out
    }

    fun toCsv(books: List<Book>, copies: List<Copy>): String =
        Csv.write(listOf(columns.map { it.first }) + rows(books, copies).map { r -> columns.map { it.second(r) } })

    /** I nomi di colonna riconosciuti (minuscoli, senza accenti, spazi e punteggiatura). */
    private val aliases: Map<String, String> = mapOf(
        "inventory" to "inventario ninventario numeroinventario numinventario ninv inv",
        "shelf" to "collocazione scaffale posizione segnatura",
        "isbn" to "isbn isbn13 isbn10 ean",
        "title" to "titolo title",
        "authors" to "autori autore author authors",
        "publisher" to "editore casaeditrice publisher",
        "year" to "anno annopubblicazione annodipubblicazione year",
        "pages" to "pagine npagine pages",
        "language" to "lingua language",
        "subjects" to "genere generi argomenti argomento soggetti soggetto categoria",
        "description" to "trama sinossi riassunto descrizione description",
        "bookNotes" to "notelibro note",
        "copyNotes" to "notecopia",
        "cover" to "copertina cover",
        "bookId" to "idlibro",
        "copyId" to "idcopia",
    ).flatMap { (field, names) -> names.split(' ').map { it to field } }.toMap()

    private fun key(header: String) = Text.norm(header).filter { it.isLetterOrDigit() }

    /** Le righe di un CSV; null se nella prima riga non c'è né una colonna Titolo né una ISBN. */
    fun fromCsv(text: String): List<Row>? {
        val table = Csv.parse(text)
        if (table.isEmpty()) return null
        val index = mutableMapOf<String, Int>()
        table[0].forEachIndexed { i, h -> aliases[key(h)]?.let { index.putIfAbsent(it, i) } }
        if ("title" !in index && "isbn" !in index) return null
        return table.drop(1).map { cells ->
            fun f(field: String): String = index[field]?.let { cells.getOrNull(it) }?.trim() ?: ""
            Row(
                bookId = f("bookId"), copyId = f("copyId"),
                // ="978…" scritto da noi, o il numero com'è
                isbn = f("isbn").removePrefix("=").trim('"'),
                title = f("title"), authors = f("authors"), publisher = f("publisher"), year = f("year"),
                pages = f("pages"), language = f("language"), subjects = f("subjects"), description = f("description"),
                bookNotes = f("bookNotes"), cover = f("cover"), inventory = f("inventory"), shelf = f("shelf"),
                copyNotes = f("copyNotes"),
            )
        }
    }

    class Report {
        var newBooks = 0
        var updatedBooks = 0
        var newCopies = 0
        var updatedCopies = 0
        var skipped = 0
        /** Numeri di inventario che nel catalogo appartengono già a un altro libro: la copia non si aggiunge. */
        val clashes = mutableListOf<String>()
    }

    /**
     * Mette le righe nel catalogo. Il libro si riconosce dall'ID, poi dall'ISBN, poi da titolo e autori; la copia
     * dall'ID, poi dal numero di inventario. I campi vuoti del file non cancellano quelli del catalogo.
     */
    fun import(db: Db, rows: List<Row>): Report {
        val report = Report()
        db.transaction {
            val books = db.books()
            val byTitle = books.associateBy { Text.norm(it.title) + "|" + Text.norm(it.authors) }.toMutableMap()
            for (r in rows) {
                val isbn = Isbn.normalize(r.isbn) ?: ""
                if (r.title.isBlank() && isbn.isEmpty()) {
                    report.skipped++
                    continue
                }
                val titleKey = Text.norm(r.title) + "|" + Text.norm(r.authors)
                val found = r.bookId.takeIf { it.isNotBlank() }?.let { db.book(it) }
                    ?: isbn.takeIf { it.isNotEmpty() }?.let { db.bookByIsbn(it) }
                    ?: (if (isbn.isEmpty() && r.title.isNotBlank()) byTitle[titleKey] else null)
                val old = found ?: Book(id = r.bookId.ifBlank { java.util.UUID.randomUUID().toString() }, source = "Importato")
                fun pick(was: String, now: String) = now.ifBlank { was }
                val merged = old.copy(
                    isbn = pick(old.isbn, isbn), title = pick(old.title, r.title), authors = pick(old.authors, r.authors),
                    publisher = pick(old.publisher, r.publisher), year = pick(old.year, r.year), pages = pick(old.pages, r.pages),
                    language = pick(old.language, r.language), subjects = pick(old.subjects, r.subjects),
                    description = pick(old.description, r.description), notes = pick(old.notes, r.bookNotes),
                    cover = pick(old.cover, r.cover),
                )
                val book = if (found == null || merged != found) db.save(merged) else found
                when {
                    found == null -> report.newBooks++
                    merged != found -> report.updatedBooks++
                }
                if (isbn.isEmpty()) byTitle[titleKey] = book
                // un registro fatto a mano ha una riga per copia anche senza numero; un nostro export senza copie no
                if (!r.hasCopy && !(found == null && r.bookId.isBlank())) continue
                val existing = r.copyId.takeIf { it.isNotBlank() }?.let { db.copy(it) }
                    ?: r.inventory.takeIf { it.isNotBlank() }?.let { db.copyWithInventory(it) }
                if (existing != null && existing.bookId != book.id) {
                    report.clashes.add(r.inventory.ifBlank { existing.inventory })
                    continue
                }
                val copy = (existing ?: Copy(id = r.copyId.ifBlank { java.util.UUID.randomUUID().toString() }, bookId = book.id))
                val updated = copy.copy(
                    inventory = pick(copy.inventory, r.inventory), shelf = pick(copy.shelf, r.shelf),
                    notes = pick(copy.notes, r.copyNotes),
                )
                if (existing == null) {
                    db.save(updated)
                    report.newCopies++
                } else if (updated != existing) {
                    db.save(updated)
                    report.updatedCopies++
                }
            }
        }
        return report
    }
}
