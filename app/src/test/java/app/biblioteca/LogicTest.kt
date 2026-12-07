package app.biblioteca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IsbnTest {
    @Test
    fun valid13() {
        // l'esempio di Wikipedia: 978-0-306-40615-7 ↔ 0-306-40615-2
        assertTrue(Isbn.valid13("9780306406157"))
        assertFalse(Isbn.valid13("9780306406158"))
        assertTrue(Isbn.isBook("9780306406157"))
        // un EAN valido che non è un libro (non comincia con 978/979)
        assertTrue(Isbn.valid13("4006381333931"))
        assertFalse(Isbn.isBook("4006381333931"))
    }

    @Test
    fun valid10() {
        assertTrue(Isbn.valid10("0306406152"))
        assertFalse(Isbn.valid10("0306406153"))
        // con la X finale
        assertTrue(Isbn.valid10("080442957X"))
    }

    @Test
    fun normalize() {
        assertEquals("9780306406157", Isbn.normalize("978-0-306-40615-7"))
        assertEquals("9780306406157", Isbn.normalize("0-306-40615-2"))
        assertEquals("9780306406157", Isbn.normalize(" ISBN 0 306 40615 2 "))
        assertEquals("9780804429573", Isbn.normalize("0-8044-2957-X"))
        assertNull(Isbn.normalize("12345"))
        assertNull(Isbn.normalize("9780306406158"))
        // il formato che scrive l'esportazione per Excel
        assertEquals("9780306406157", Isbn.normalize("=\"9780306406157\""))
    }

    @Test
    fun to10() {
        assertEquals("0306406152", Isbn.to10("9780306406157"))
        assertEquals("080442957X", Isbn.to10("9780804429573"))
        assertNull(Isbn.to10("9791032305690"))
    }
}

class InventoryAndTextTest {
    @Test
    fun next() {
        assertEquals("1", Inventory.next(emptyList(), 1))
        assertEquals("13", Inventory.next(listOf("12", "3", "A-7", ""), 1))
        // un telefono che parte da 5001 non tiene conto dei numeri bassi
        assertEquals("5001", Inventory.next(listOf("12", "3"), 5001))
        assertEquals("5003", Inventory.next(listOf("12", "5002", "5001"), 5001))
    }

    @Test
    fun order() {
        assertEquals(listOf("2", "10", "100", "A-1", "b"), listOf("b", "100", "A-1", "10", "2").sortedWith(Inventory.order))
    }

    @Test
    fun sortAndSearch() {
        assertEquals("nome della rosa", Text.sortKey("Il nome della rosa"))
        assertEquals("amica geniale", Text.sortKey("L'amica geniale"))
        assertEquals("i", Text.sortKey("I"))
        val hay = Text.norm("Perché i libri? Città di Calvino 9788804668237 B3")
        assertTrue(Text.matches(hay, "citta calvino"))
        assertTrue(Text.matches(hay, "PERCHE  b3"))
        assertFalse(Text.matches(hay, "calvino moravia"))
    }
}

class CsvTest {
    @Test
    fun roundTrip() {
        val rows = listOf(listOf("Titolo", "Note"), listOf("Uno; due", "con \"virgolette\"\ne a capo"), listOf("È così", ""))
        val text = Csv.write(rows)
        assertTrue(text.startsWith("﻿"))
        assertEquals(rows, Csv.parse(text))
    }

    @Test
    fun separators() {
        assertEquals(listOf(listOf("a", "b"), listOf("1", "2")), Csv.parse("a,b\n1,2\n"))
        assertEquals(listOf(listOf("a", "b"), listOf("1", "2")), Csv.parse("a\tb\r\n1\t2"))
        // le righe vuote in fondo (Excel) si saltano
        assertEquals(1, Csv.parse("a;b\r\n;\r\n\r\n").size)
    }
}

class TransferTest {
    @Test
    fun exportAndRead() {
        val book = Book(id = "b1", isbn = "9780306406157", title = "Il libro", authors = "Rossi, Bianchi", year = "2001")
        val empty = Book(id = "b2", title = "Senza copie")
        val copies = listOf(Copy(id = "c2", bookId = "b1", inventory = "10", shelf = "B3"), Copy(id = "c1", bookId = "b1", inventory = "9"))
        val csv = Transfer.toCsv(listOf(book, empty), copies)
        // l'ISBN come testo per Excel
        assertTrue(csv.contains("\"=\"\"9780306406157\"\"\""))
        val rows = Transfer.fromCsv(csv)!!
        assertEquals(3, rows.size)
        assertEquals(listOf("9", "10", ""), rows.map { it.inventory })
        assertEquals("9780306406157", Isbn.normalize(rows[0].isbn))
        assertEquals("Rossi, Bianchi", rows[0].authors)
        assertEquals("B3", rows[1].shelf)
        assertEquals("c2", rows[1].copyId)
        assertFalse(rows[2].hasCopy)
        assertEquals("b2", rows[2].bookId)
    }

    @Test
    fun foreignRegister() {
        // un registro fatto a mano in Excel: altre colonne, altro ordine, virgole
        val csv = "N. inventario,Autore,Titolo,Scaffale,Anno di pubblicazione\n101,Calvino,Le città invisibili,Narrativa,1972\n"
        val rows = Transfer.fromCsv(csv)!!
        assertEquals(1, rows.size)
        val r = rows[0]
        assertEquals("101", r.inventory)
        assertEquals("Calvino", r.authors)
        assertEquals("Le città invisibili", r.title)
        assertEquals("Narrativa", r.shelf)
        assertEquals("1972", r.year)
        assertNull(Transfer.fromCsv("Nome;Cognome\nMario;Rossi"))
    }
}

class LookupTest {
    @Test
    fun google() {
        val json = """{"totalItems":2,"items":[
            {"volumeInfo":{"title":"Altro","industryIdentifiers":[{"type":"ISBN_13","identifier":"9781111111111"}]}},
            {"volumeInfo":{"title":"Le città invisibili","subtitle":"Romanzo","authors":["Italo Calvino"],
             "publisher":"Mondadori","publishedDate":"2016-05-10","pageCount":173,"language":"it",
             "categories":["Fiction"],"description":"Marco Polo racconta.",
             "imageLinks":{"thumbnail":"http://books.google.com/books/content?id=x&printsec=frontcover&img=1&zoom=1&edge=curl"},
             "industryIdentifiers":[{"type":"ISBN_10","identifier":"0306406152"}]}}]}"""
        val info = Lookup.parseGoogle(json, "9780306406157")!!
        assertEquals("Le città invisibili. Romanzo", info.title)
        assertEquals("Italo Calvino", info.authors)
        assertEquals("2016", info.year)
        assertEquals("173", info.pages)
        assertEquals("italiano", info.language)
        // la ricerca per ISBN dà solo «Fiction»: per ora Narrativa, poi la scheda del volume dice di più
        assertEquals("Narrativa", info.subjects)
        assertEquals("Marco Polo racconta.", info.description)
        assertEquals("https://books.google.com/books/content?id=x&printsec=frontcover&img=1&zoom=1", info.cover)
        assertNull(Lookup.parseGoogle("""{"totalItems":0}""", "9780306406157"))
    }

    @Test
    fun openLibraryAndMerge() {
        val json = """{"ISBN:9780306406157":{"title":"Il libro","authors":[{"name":"A. Rossi"}],
            "publishers":[{"name":"Einaudi"}],"publish_date":"marzo 1998","number_of_pages":240,
            "cover":{"small":"s.jpg","medium":"https://covers.openlibrary.org/b/id/1-M.jpg"}}}"""
        val open = Lookup.parseOpenLibrary(json, "9780306406157")!!
        assertEquals("Einaudi", open.publisher)
        assertEquals("1998", open.year)
        assertEquals("https://covers.openlibrary.org/b/id/1-M.jpg", open.cover)
        assertNull(Lookup.parseOpenLibrary("{}", "9780306406157"))

        val google = Lookup.Info(title = "Il libro", authors = "Anna Rossi", source = "Google Books")
        val merged = Lookup.merge(google, open)!!
        assertEquals("Anna Rossi", merged.authors)
        assertEquals("Einaudi", merged.publisher)
        assertEquals("Google Books + Open Library", merged.source)
        assertEquals("Google Books", Lookup.merge(google, null)!!.source)
        assertNotNull(Lookup.merge(null, open))
    }

    @Test
    fun fillBook() {
        val info = Lookup.Info(title = "Nuovo", authors = "X", publisher = "Y", source = "Google Books")
        val book = Book(isbn = "9780306406157", title = "Mio titolo")
        val filled = book.with(info, overwrite = false)
        assertEquals("Mio titolo", filled.title)
        assertEquals("Y", filled.publisher)
        assertEquals("Nuovo", book.with(info, overwrite = true).title)
    }
}

class ReleaseTest {
    @Test
    fun parseAndCompare() {
        val json = """{"tag_name":"biblioteca-12","assets":[{"name":"biblioteca.apk",
            "browser_download_url":"https://github.com/x/biblioteca/releases/download/biblioteca-12/biblioteca.apk"}]}"""
        val offer = Release.parse(json)!!
        assertEquals("1.12", offer.version)
        assertTrue(offer.apk.endsWith("/biblioteca.apk"))
        assertTrue(Release.newer("1.12", "1.9"))
        assertFalse(Release.newer("1.9", "1.9"))
        assertFalse(Release.newer("1.8", "1.10"))
    }
}

class GenresTest {
    @Test
    fun fromGoogleCategories() {
        assertEquals("Narrativa", Genres.fromCategories(listOf("Fiction")))
        assertEquals("Giallo", Genres.fromCategories(listOf("Fiction / Mystery & Detective / General")))
        assertEquals("Thriller", Genres.fromCategories(listOf("Fiction / Thrillers / Crime")))
        assertEquals("Fantascienza", Genres.fromCategories(listOf("Fiction / Science Fiction / Action & Adventure")))
        assertEquals("Fantasy, Ragazzi", Genres.fromCategories(listOf("Juvenile Fiction / Fantasy & Magic")))
        assertEquals("Horror, Young adult", Genres.fromCategories(listOf("Young Adult Fiction / Horror")))
        assertEquals("Rosa", Genres.fromCategories(listOf("Fiction / Romance / Historical / General")))
        // «Narrativa» sparisce se c'è un genere più preciso
        assertEquals("Fantasy", Genres.fromCategories(listOf("Fiction / General", "Fiction / Fantasy / Epic")))
        assertEquals("Storia", Genres.fromCategories(listOf("History")))
        assertEquals("Scienze, Ragazzi", Genres.fromCategories(listOf("Juvenile Nonfiction / Science & Nature / General")))
        assertEquals("", Genres.fromCategories(listOf("Something Else")))
        assertEquals("", Genres.fromCategories(emptyList()))
    }

    @Test
    fun detailOnlyForNovels() {
        assertTrue(Genres.needsDetail(listOf("Fiction")))
        assertTrue(Genres.needsDetail(listOf("Juvenile Fiction")))
        assertTrue(Genres.needsDetail(emptyList()))
        assertFalse(Genres.needsDetail(listOf("History")))
        assertFalse(Genres.needsDetail(listOf("Fiction / Fantasy / Epic")))
    }

    @Test
    fun synopsis() {
        assertEquals("Un <b>giallo</b> & altro: \"bello\".",
            Genres.synopsis("<p>Un &lt;b&gt;giallo&lt;/b&gt; &amp; altro: &quot;bello&quot;.</p>"))
        assertEquals("Prima riga.\nSeconda riga, è così.", Genres.synopsis("<p>Prima  riga.</p><p><i>Seconda</i> riga, &#232; così.</p>"))
        val long = "Frase uno è breve. " + "Parole ".repeat(30) + "fine. " + "Altro ".repeat(200)
        val short = Genres.synopsis(long, max = 300)
        assertTrue(short.length <= 300)
        assertTrue(short.endsWith("fine."))
        // senza punti: si taglia a una parola intera con i puntini
        val words = Genres.synopsis("parola ".repeat(200), max = 100)
        assertTrue(words.endsWith("parola…"))
    }

    @Test
    fun googleVolumeDetail() {
        val json = """{"id":"abc123","volumeInfo":{"title":"Il segreto","authors":["A"],
            "categories":["Fiction / Mystery & Detective / Traditional","Fiction / Historical / General"],
            "description":"<p>Una <b>indagine</b> nella Firenze del Trecento.</p>"}}"""
        val info = Lookup.parseGoogleVolume(json)!!
        assertEquals("Giallo, Romanzo storico", info.subjects)
        assertEquals("Una indagine nella Firenze del Trecento.", info.description)
        assertEquals("abc123", info.ref)
    }
}

class TitlePageTest {
    private fun line(text: String, top: Int, height: Int) = TitlePage.Line(text, top, height)

    @Test
    fun classicLayout() {
        // autore in alto, titolo grande su due righe, editore e anno in fondo; più qualche segno sparso
        val guess = TitlePage.guess(listOf(
            line("UMBERTO ECO", 100, 30),
            line("IL NOME", 300, 80),
            line("DELLA ROSA", 390, 78),
            line("romanzo", 520, 25),
            line("•", 600, 10),
            line("MILANO, BOMPIANI, 1980", 900, 22),
        ))
        assertEquals("Il nome della rosa", guess.title)
        assertEquals("Umberto Eco", guess.authors)
        assertEquals("Bompiani", guess.publisher)
        assertEquals("1980", guess.year)
    }

    @Test
    fun authorBelowAndPublisherWithCity() {
        val guess = TitlePage.guess(listOf(
            line("Le avventure di Pinocchio", 200, 60),
            line("Carlo Collodi", 320, 30),
            line("Giulio Einaudi editore - Torino", 800, 20),
        ))
        assertEquals("Le avventure di Pinocchio", guess.title)
        assertEquals("Carlo Collodi", guess.authors)
        assertEquals("Giulio Einaudi editore", guess.publisher)
        assertEquals("", guess.year)
    }

    @Test
    fun skipsRolesAndFindsKnownPublisher() {
        // collana in alto, traduttore e illustratore sotto: non sono né autore né editore
        val guess = TitlePage.guess(listOf(
            line("OSCAR MONDADORI", 50, 20),
            line("Jules Verne", 150, 30),
            line("Ventimila leghe", 300, 70),
            line("sotto i mari", 380, 68),
            line("Traduzione di Mario Rossi", 520, 18),
            line("Illustrazioni di Anna Bianchi", 560, 18),
            line("Arnoldo Mondadori Editore", 900, 22),
        ))
        assertEquals("Ventimila leghe sotto i mari", guess.title)
        assertEquals("Jules Verne", guess.authors)
        assertEquals("Arnoldo Mondadori Editore", guess.publisher)
    }

    @Test
    fun wordsInsideTitlesAreNotPublishers() {
        assertFalse(TitlePage.isPublisher("Piccoli brividi"))
        assertFalse(TitlePage.isPublisher("Storia di un burattino"))
        assertTrue(TitlePage.isPublisher("BUR"))
        assertTrue(TitlePage.isPublisher("Edizioni EL"))
        assertTrue(TitlePage.looksLikeName("EDMONDO DE AMICIS"))
        assertTrue(TitlePage.looksLikeName("di Italo Calvino"))
        assertFalse(TitlePage.looksLikeName("il giro del mondo in 80 giorni"))
        assertFalse(TitlePage.looksLikeName("Romanzo"))
    }

    @Test
    fun names() {
        assertEquals("Gabriele D'Annunzio", TitlePage.names("GABRIELE D'ANNUNZIO"))
        assertEquals("Mondadori", TitlePage.names("MONDADORI"))
        assertEquals("già Giusto", TitlePage.names("già Giusto"))
        assertEquals(TitlePage.Guess(), TitlePage.guess(listOf(line("·", 1, 5))))
    }
}

class WaitsForGoogleTest {
    @Test
    fun whichBooks() {
        assertTrue(Book(isbn = "9780306406157").waitsForGoogle)
        assertTrue(Book(isbn = "9780306406157", title = "T", source = Lookup.OPEN_LIBRARY).waitsForGoogle)
        assertFalse(Book(isbn = "9780306406157", title = "T", source = Lookup.OPEN_LIBRARY_ONLY).waitsForGoogle)
        assertFalse(Book(isbn = "9780306406157", title = "T", source = "Google Books").waitsForGoogle)
        assertFalse(Book(title = "Senza ISBN").waitsForGoogle)
    }
}

class TitleSearchTest {
    @Test
    fun queries() {
        assertEquals(listOf("intitle:Il nome della rosa inauthor:Eco", "Il nome della rosa Eco", "Il nome della rosa"),
            Lookup.titleQueries(" Il nome della rosa ", "Umberto Eco"))
        assertEquals("intitle:Cuore inauthor:Amicis", Lookup.titleQueries("Cuore", "Edmondo De Amicis, Altro")[0])
        assertEquals(listOf("intitle:Cuore", "Cuore"), Lookup.titleQueries("Cuore", ""))
        // il rumore dell'OCR (punteggiatura, lettere sparse) si toglie
        assertEquals("Il nome della rosa", Lookup.cleanTitle("Il nome , della . rosa ~ x"))
        assertTrue(Lookup.titleQueries("", "Eco").isEmpty())
    }

    @Test
    fun openLibrarySearch() {
        val json = """{"numFound":2,"docs":[
            {"title":"Le avventure di Pinocchio","author_name":["Carlo Collodi"],"publisher":["Salani","Giunti"],
             "first_publish_year":1883,"cover_i":123,"language":["ita","eng"]},
            {"title":"Pinocchio","author_name":["C. Collodi"]}]}"""
        val found = Lookup.parseOpenLibrarySearch(json)
        assertEquals(2, found.size)
        assertEquals("Salani", found[0].publisher)
        assertEquals("1883", found[0].year)
        assertEquals("italiano", found[0].language)
        assertEquals("https://covers.openlibrary.org/b/id/123-M.jpg", found[0].cover)
        assertEquals("", found[1].cover)
    }

    @Test
    fun ranking() {
        // un titolo letto con due lettere sbagliate somiglia ancora a quello vero
        assertTrue(Lookup.similarity("Il nome delia rosa", "Il nome della rosa") > 0.7)
        assertTrue(Lookup.similarity("Il nome della rosa", "Guerra e pace") < 0.2)
        val found = listOf(
            Lookup.Info(title = "Guerra e pace", authors = "Tolstoj", language = "italiano"),
            Lookup.Info(title = "The Name of the Rose", authors = "Umberto Eco", language = "inglese"),
            Lookup.Info(title = "Il nome della rosa", authors = "Umberto Eco", publisher = "Bompiani", language = "italiano"),
            Lookup.Info(title = "Il nome della rosa", authors = "Umberto Eco", publisher = "Bompiani", language = "italiano"),
        )
        val ranked = Lookup.rank(found, "Il nome delia rosa", "Umberto Eco")
        assertEquals("Il nome della rosa", ranked[0].title)
        // il doppione e il libro che non c'entra spariscono; l'edizione inglese resta (stesso autore), dopo
        assertEquals(listOf("Il nome della rosa", "The Name of the Rose"), ranked.map { it.title })
    }

    @Test
    fun list() {
        val json = """{"items":[
            {"id":"a","volumeInfo":{"title":"Il nome della rosa","authors":["Umberto Eco"],"publisher":"Bompiani",
             "publishedDate":"1980","language":"it","categories":["Fiction"]}},
            {"id":"b","volumeInfo":{"title":""}},
            {"id":"c","volumeInfo":{"title":"The Name of the Rose","language":"en"}}]}"""
        val found = Lookup.parseGoogleList(json)
        assertEquals(listOf("a", "c"), found.map { it.ref })
        assertEquals("Bompiani", found[0].publisher)
        assertEquals(listOf("Fiction"), found[0].categories)
        assertTrue(Lookup.parseGoogleList("""{"totalItems":0}""").isEmpty())
    }
}

class OcrToleranceTest {
    @Test
    fun fixesCommonWords() {
        assertEquals("della", Lookup.fixWord("delia"))
        assertEquals("la", Lookup.fixWord("1a"))
        assertEquals("nel", Lookup.fixWord("ne1"))
        // «nome» non diventa «come»: n e c non si confondono
        assertEquals("nome", Lookup.fixWord("nome"))
        assertEquals("rosa", Lookup.fixWord("rosa"))
        assertEquals("Il nome della rosa", Lookup.cleanTitle("Il nome delia rosa"))
    }

    @Test
    fun openLibraryTries() {
        val tries = Lookup.openLibraryTries("Ventimila leghe sotto mari", "Jules Verne")
        assertEquals("Ventimila leghe sotto mari" to "Verne", tries[0])
        // poi una parola in meno alla volta, le lunghe per prime
        assertEquals("leghe sotto mari" to "Verne", tries[1])
        assertEquals(6, tries.size)
        assertEquals(listOf("Cuore" to null), Lookup.openLibraryTries("Cuore", ""))
        assertEquals("Cuore" to null, Lookup.openLibraryTries("Cuore", "De Amicis").last())
    }
}
