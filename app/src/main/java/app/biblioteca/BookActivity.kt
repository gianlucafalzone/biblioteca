package app.biblioteca

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * La scheda di un libro: i dati (modificabili) e le copie con inventario e collocazione. Per un libro nuovo arriva
 * già compilata con quello trovato online e con una prima copia; si salva tutto insieme con «Salva».
 */
class BookActivity : Activity() {

    companion object {
        private const val ID = "id"
        private const val ISBN = "isbn"
        private const val SHELF = "shelf"
        private const val OCR = "ocr"
        private const val READ_PAGE = 1
        private val INFO = arrayOf("title", "authors", "publisher", "year", "pages", "language", "subjects",
            "description", "cover", "source")

        fun open(context: Context, id: String) {
            context.startActivity(Intent(context, BookActivity::class.java).putExtra(ID, id))
        }

        /** Un libro nuovo: con l'ISBN letto, i dati trovati online (se ci sono) e la collocazione della scansione. */
        /** [titlePage]: un libro senza ISBN, si comincia subito dalla foto del frontespizio. */
        fun openNew(context: Context, isbn: String, info: Lookup.Info?, shelf: String = "", titlePage: Boolean = false) {
            val intent = Intent(context, BookActivity::class.java).putExtra(ISBN, isbn).putExtra(SHELF, shelf)
                .putExtra(OCR, titlePage)
            if (info != null) {
                val values = listOf(info.title, info.authors, info.publisher, info.year, info.pages, info.language,
                    info.subjects, info.description, info.cover, info.source)
                INFO.forEachIndexed { i, key -> intent.putExtra(key, values[i]) }
            }
            context.startActivity(intent)
        }
    }

    private lateinit var ui: Ui
    private lateinit var db: Db
    private val io = Executors.newSingleThreadExecutor()

    private var book = Book()
    private var isNew = true
    private val copies = mutableListOf<Copy>()
    private val removed = mutableListOf<Copy>()
    private var dirty = false

    private lateinit var body: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var cover: ImageView
    private lateinit var copiesBox: LinearLayout
    private val fields = mutableMapOf<String, EditText>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        db = Db.get(this)
        Setup.init(this)
        val id = intent.getStringExtra(ID)
        if (id != null) {
            io.execute {
                val found = db.book(id)
                val list = found?.let { db.copiesOf(it.id) }.orEmpty()
                runOnUiThread {
                    if (found == null) {
                        finish()
                    } else {
                        book = found
                        isNew = false
                        copies.addAll(list)
                        build()
                    }
                }
            }
        } else {
            val e = intent
            book = Book(
                isbn = e.getStringExtra(ISBN) ?: "", title = e.getStringExtra("title") ?: "",
                authors = e.getStringExtra("authors") ?: "", publisher = e.getStringExtra("publisher") ?: "",
                year = e.getStringExtra("year") ?: "", pages = e.getStringExtra("pages") ?: "",
                language = e.getStringExtra("language") ?: "", subjects = e.getStringExtra("subjects") ?: "",
                description = e.getStringExtra("description") ?: "", cover = e.getStringExtra("cover") ?: "",
                source = e.getStringExtra("source") ?: "A mano",
            )
            val shelf = e.getStringExtra(SHELF) ?: ""
            io.execute {
                val next = db.nextInventory(MainActivity.inventoryStart(this))
                runOnUiThread {
                    copies.add(Copy(bookId = book.id, inventory = next, shelf = shelf))
                    dirty = book.isbn.isNotEmpty() || book.title.isNotEmpty()
                    build()
                    if (savedInstanceState == null && e.getBooleanExtra(OCR, false)) readTitlePage()
                }
            }
        }
    }

    private fun build() {
        val (page, bar, title) = ui.pageWithBar(
            if (isNew) "Nuovo libro" else book.title.ifBlank { "Libro da completare" },
            if (isNew) (if (book.title.isEmpty()) "Scrivi i dati o cercali dall'ISBN" else "Trovato su ${book.source}: controlla e salva")
            else listOf(book.authors, book.year).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "ISBN ${book.isbn}" },
        )
        titleView = title
        body = page.body
        if (!isNew) {
            val top = page.header.getChildAt(0) as LinearLayout
            top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            var more: View? = null
            more = ui.iconButton(R.drawable.ic_more, ui.color(R.color.on_header), null) { more?.let { menu(it) } }
            top.addView(more)
        }

        // la copertina e i pulsanti per cercare online
        val coverRow = ui.row().apply { gravity = Gravity.TOP }
        cover = ImageView(this).apply {
            background = ui.rounded(ui.color(R.color.cover_bg), 8)
            scaleType = ImageView.ScaleType.FIT_CENTER
            clipToOutline = true
        }
        Covers.show(cover, book.cover)
        coverRow.addView(cover, LinearLayout.LayoutParams(ui.dp(90), ui.dp(130)).apply { rightMargin = ui.dp(16) })
        val side = ui.column()
        if (book.source.isNotBlank()) side.addView(ui.text("Dati: ${book.source}", 13f, ui.color(R.color.muted)))
        if (book.isbn.isNotBlank()) side.addView(ui.text("ISBN ${book.isbn}", 13f, ui.color(R.color.muted)), ui.lp(top = 2))
        if (book.incomplete && !isNew) {
            side.addView(ui.text("Letto col codice a barre ma ancora senza dati: cercali online o scrivili.", 13.5f,
                ui.color(R.color.warn)), ui.lp(top = 8))
        }
        side.addView(ui.chip("Cerca i dati online", ui.color(R.color.on_header), ui.color(R.color.header_end)) {
            searchOnline(overwrite = false)
        }.apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(ui.wrap, ui.wrap).apply { topMargin = ui.dp(10) })
        side.addView(ui.chip("Leggi il frontespizio", ui.color(R.color.accent_text), ui.color(R.color.selected)) {
            readTitlePage()
        }.apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(ui.wrap, ui.wrap).apply { topMargin = ui.dp(8) })
        coverRow.addView(side, LinearLayout.LayoutParams(0, ui.wrap, 1f))
        body.addView(coverRow, ui.lp(bottom = 16))

        // le copie
        val copiesCard = ui.card(body, "Copie")
        copiesBox = ui.column()
        copiesCard.addView(copiesBox, ui.lp())
        ui.menuRow(copiesCard, "Aggiungi una copia", "Con il prossimo numero di inventario", R.drawable.ic_add,
            divider = true) { addCopy() }
        showCopies()

        // i dati del libro
        val card = ui.card(body, "Dati del libro")
        fun add(key: String, label: String, value: String, multiline: Boolean = false, number: Boolean = false) {
            val edit = ui.field(card, label, value, multiline, number)
            edit.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    dirty = true
                }
            })
            fields[key] = edit
        }
        add("title", "Titolo", book.title)
        add("authors", "Autori", book.authors)
        add("subjects", "Genere (tocca per scegliere)", book.subjects)
        fields["subjects"]?.apply {
            // il genere si sceglie dall'elenco, così il catalogo resta uniforme
            isFocusable = false
            isCursorVisible = false
            hint = "Narrativa, Giallo, Fantasy…"
            setOnClickListener { chooseGenre() }
        }
        add("description", "Trama", book.description, multiline = true)
        add("publisher", "Editore", book.publisher)
        add("year", "Anno", book.year, number = true)
        add("isbn", "ISBN", book.isbn, number = true)
        add("pages", "Pagine", book.pages, number = true)
        add("language", "Lingua", book.language)
        add("notes", "Note", book.notes, multiline = true)
        card.addView(View(this), ui.lp(height = ui.dp(8)))

        bar.addView(ui.button(if (isNew) "Salva il libro" else "Salva le modifiche") { save() },
            LinearLayout.LayoutParams(0, ui.wrap, 1f))
        pendingPage?.let {
            pendingPage = null
            applyTitlePage(it)
        }
    }

    private fun showCopies() {
        copiesBox.removeAllViews()
        if (copies.isEmpty()) {
            copiesBox.addView(ui.text("Nessuna copia: aggiungine una per dargli un numero di inventario e una collocazione.",
                14f, ui.color(R.color.muted)), ui.lp(top = 4, bottom = 8))
        }
        copies.forEachIndexed { i, c ->
            val title = if (c.inventory.isBlank()) "Senza numero di inventario" else "Inventario ${c.inventory}"
            val subtitle = listOf(c.shelf.ifBlank { "collocazione da scrivere" }, c.notes).filter { it.isNotBlank() }.joinToString(" · ")
            ui.menuRow(copiesBox, title, subtitle, R.drawable.ic_book, divider = i > 0) { editCopy(c) }
        }
    }

    private fun lastShelf(): String =
        copies.lastOrNull()?.shelf?.takeIf { it.isNotBlank() } ?: getSharedPreferences("scansione", MODE_PRIVATE).getString("collocazione", "") ?: ""

    private fun addCopy() {
        io.execute {
            // il prossimo libero contando anche le copie non ancora salvate di questa scheda
            val next = Inventory.next(db.inventories() + copies.map { it.inventory }, MainActivity.inventoryStart(this))
            runOnUiThread { editCopy(Copy(bookId = book.id, inventory = next, shelf = lastShelf()), adding = true) }
        }
    }

    private fun editCopy(copy: Copy, adding: Boolean = false) {
        val box = ui.column().apply { setPadding(ui.dp(24), 0, ui.dp(24), 0) }
        val inventory = ui.field(box, "Numero di inventario", copy.inventory)
        val shelf = ui.field(box, "Collocazione (scaffale, sezione…)", copy.shelf)
        val notes = ui.field(box, "Note (stato, donazione…)", copy.notes)
        val builder = AlertDialog.Builder(this)
            .setTitle(if (adding) "Nuova copia" else "Copia")
            .setView(box)
            .setPositiveButton("OK", null)
            .setNegativeButton("Annulla", null)
        if (!adding) builder.setNeutralButton("Elimina") { _, _ ->
            AlertDialog.Builder(this).setMessage("Eliminare la copia ${copy.inventory}?")
                .setPositiveButton("Elimina") { _, _ ->
                    copies.remove(copy)
                    removed.add(copy)
                    dirty = true
                    showCopies()
                }
                .setNegativeButton("Annulla", null).show()
        }
        val dialog = builder.show()
        // OK si controlla prima di chiudere: un numero già usato da un'altra copia non va
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val number = inventory.text.toString().trim()
            val clash = number.isNotEmpty() && (copies.any { it.id != copy.id && it.inventory.trim() == number } ||
                db.copyWithInventory(number)?.let { other -> other.id != copy.id && removed.none { it.id == other.id } } == true)
            if (clash) {
                inventory.error = "Il numero $number è già usato"
                return@setOnClickListener
            }
            val updated = copy.copy(inventory = number, shelf = shelf.text.toString().trim(), notes = notes.text.toString().trim())
            val index = copies.indexOfFirst { it.id == copy.id }
            if (index >= 0) copies[index] = updated else copies.add(updated)
            if (updated.shelf.isNotBlank()) {
                getSharedPreferences("scansione", MODE_PRIVATE).edit().putString("collocazione", updated.shelf).apply()
            }
            dirty = true
            showCopies()
            dialog.dismiss()
        }
    }

    /** L'elenco dei generi (se ne possono scegliere più d'uno), più quelli scritti a mano già presenti. */
    private fun chooseGenre() {
        val field = fields["subjects"] ?: return
        val current = field.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val names = (Genres.all + current.filter { it !in Genres.all }).toTypedArray()
        val checked = BooleanArray(names.size) { names[it] in current }
        AlertDialog.Builder(this)
            .setTitle("Genere")
            .setMultiChoiceItems(names, checked) { _, which, on -> checked[which] = on }
            .setPositiveButton("OK") { _, _ ->
                field.setText(names.filterIndexed { i, _ -> checked[i] }.joinToString(", "))
            }
            .setNeutralButton("Scrivine un altro") { _, _ ->
                val box = ui.column().apply { setPadding(ui.dp(24), 0, ui.dp(24), 0) }
                val other = ui.field(box, "Genere", "")
                AlertDialog.Builder(this)
                    .setTitle("Un altro genere")
                    .setView(box)
                    .setPositiveButton("Aggiungi") { _, _ ->
                        val chosen = names.filterIndexed { i, _ -> checked[i] } + other.text.toString().trim()
                        field.setText(chosen.filter { it.isNotEmpty() }.distinct().joinToString(", "))
                    }
                    .setNegativeButton("Annulla", null)
                    .show()
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    /** La foto del frontespizio (OcrActivity): titolo, autori, editore e anno tornano in [onActivityResult]. */
    private fun readTitlePage() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, OcrActivity::class.java), READ_PAGE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != READ_PAGE || resultCode != RESULT_OK || data == null) return
        // fields si riempie in build(): se la scheda è stata ricreata nel frattempo, i dati arrivano dopo
        if (fields.isEmpty()) {
            pendingPage = data
            return
        }
        applyTitlePage(data)
    }

    private var pendingPage: Intent? = null

    private fun applyTitlePage(data: Intent) {
        mapOf("title" to OcrActivity.TITLE, "authors" to OcrActivity.AUTHORS, "publisher" to OcrActivity.PUBLISHER,
            "year" to OcrActivity.YEAR).forEach { (field, key) ->
            val v = data.getStringExtra(key)?.trim() ?: ""
            if (v.isNotEmpty()) fields[field]?.setText(v)
        }
        if (book.source.isBlank() || book.source == "A mano") book = book.copy(source = "Frontespizio")
        value("title").takeIf { it.isNotEmpty() }?.let { titleView.text = it }
        dirty = true
        // con il titolo letto si cerca subito il libro su Google Books
        if (value("title").isNotEmpty() && value("isbn").isEmpty()) searchByTitle()
    }

    private fun value(key: String) = fields[key]?.text?.toString()?.trim() ?: ""

    /** Senza ISBN: cerca su Google Books per titolo e autore e fa scegliere il libro giusto fra quelli trovati. */
    private fun searchByTitle() {
        val title = value("title")
        val authors = value("authors")
        Toast.makeText(this, "Cerco «$title» su Google Books e Open Library…", Toast.LENGTH_SHORT).show()
        io.execute {
            val found = runCatching { Lookup.searchTitle(title, authors) }.getOrNull()
            runOnUiThread {
                when {
                    isFinishing -> {}
                    found == null -> Toast.makeText(this, "Nessuna risposta: controlla la rete. Restano i dati della foto",
                        Toast.LENGTH_LONG).show()
                    found.isEmpty() -> Toast.makeText(this, "Non trovato: correggi il titolo e tocca «Cerca i dati " +
                        "online», o tieni i dati della foto", Toast.LENGTH_LONG).show()
                    else -> chooseFound(found)
                }
            }
        }
    }

    /** I libri trovati per titolo, con la copertina: si tocca quello giusto. */
    private fun chooseFound(list: List<Lookup.Info>) {
        val box = ui.column().apply { setPadding(ui.dp(20), ui.dp(4), ui.dp(20), ui.dp(8)) }
        box.addView(ui.text("Tocca il tuo libro. Un'altra edizione va bene lo stesso: editore e anno restano quelli " +
            "letti dal tuo libro.", 13.5f, ui.color(R.color.muted)), ui.lp(bottom = 6))
        var dialog: AlertDialog? = null
        for (info in list) {
            val row = ui.row().apply {
                gravity = Gravity.TOP
                setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(8))
            }
            val image = ImageView(this).apply {
                background = ui.rounded(ui.color(R.color.cover_bg), 6)
                scaleType = ImageView.ScaleType.FIT_CENTER
                clipToOutline = true
            }
            Covers.show(image, info.cover)
            row.addView(image, LinearLayout.LayoutParams(ui.dp(40), ui.dp(58)).apply { rightMargin = ui.dp(12) })
            val texts = ui.column()
            texts.addView(ui.text(info.title, 15f, bold = true))
            if (info.authors.isNotBlank()) texts.addView(ui.text(info.authors, 13f, ui.color(R.color.muted)))
            val edition = listOf(info.publisher, info.year, info.language).filter { it.isNotBlank() }.joinToString(" · ")
            if (edition.isNotEmpty()) texts.addView(ui.text(edition, 13f, ui.color(R.color.accent_text)))
            row.addView(texts, LinearLayout.LayoutParams(0, ui.wrap, 1f))
            ui.touchable(row, 10)
            row.setOnClickListener {
                dialog?.dismiss()
                pickFound(info)
            }
            box.addView(row, ui.lp())
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("Libri trovati")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setNegativeButton("Nessuno di questi", null)
            .show()
    }

    /**
     * Il libro scelto: titolo, autori, genere, trama e copertina da Google; editore, anno e pagine restano quelli
     * del libro che si ha in mano (se scritti), perché Google può avere un'altra edizione. L'ISBN non si prende.
     */
    private fun pickFound(info: Lookup.Info) {
        io.execute {
            val full = Lookup.withDetail(info)
            runOnUiThread {
                val current = collect()
                val mine = current.publisher.isNotBlank() || current.year.isNotBlank()
                book = current.copy(
                    title = full.title.ifBlank { current.title },
                    authors = full.authors.ifBlank { current.authors },
                    subjects = current.subjects.ifBlank { full.subjects },
                    description = current.description.ifBlank { full.description },
                    cover = full.cover.ifBlank { current.cover },
                    language = current.language.ifBlank { full.language },
                    publisher = current.publisher.ifBlank { full.publisher },
                    year = current.year.ifBlank { full.year },
                    pages = current.pages.ifBlank { if (mine) "" else full.pages },
                    source = full.source.substringBefore(" ·") + " (per titolo)",
                )
                fill(book)
                Covers.show(cover, book.cover)
                dirty = true
            }
        }
    }

    /** Cerca l'ISBN scritto nella scheda (o, senza ISBN, il titolo): riempie i campi vuoti, o con [overwrite] li sostituisce. */
    private fun searchOnline(overwrite: Boolean) {
        if (value("isbn").isEmpty() && value("title").isNotEmpty()) {
            searchByTitle()
            return
        }
        val isbn = Isbn.normalize(value("isbn"))
        if (isbn == null) {
            fields["isbn"]?.error = "Scrivi l'ISBN (10 o 13 cifre), o il titolo per cercare senza ISBN"
            fields["isbn"]?.requestFocus()
            return
        }
        Toast.makeText(this, "Cerco l'ISBN $isbn…", Toast.LENGTH_SHORT).show()
        io.execute {
            val result = Lookup.find(isbn)
            runOnUiThread {
                val info = result.info
                when {
                    info != null -> {
                        val current = collect().copy(isbn = isbn)
                        book = current.with(info, overwrite)
                        fill(book)
                        Covers.show(cover, book.cover)
                        dirty = true
                        Toast.makeText(this, "Dati da ${info.source}", Toast.LENGTH_SHORT).show()
                    }
                    result.offline -> Toast.makeText(this, "Nessuna risposta: controlla la rete", Toast.LENGTH_LONG).show()
                    else -> Toast.makeText(this, "Libro non trovato: scrivi i dati a mano", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun fill(b: Book) {
        val values = mapOf("title" to b.title, "authors" to b.authors, "publisher" to b.publisher, "year" to b.year,
            "isbn" to b.isbn, "pages" to b.pages, "language" to b.language, "subjects" to b.subjects,
            "description" to b.description, "notes" to b.notes)
        values.forEach { (key, v) -> fields[key]?.let { if (it.text.toString() != v) it.setText(v) } }
        if (b.title.isNotBlank()) titleView.text = b.title
    }

    private fun collect(): Book = book.copy(
        title = value("title"), authors = value("authors"), publisher = value("publisher"), year = value("year"),
        isbn = value("isbn"), pages = value("pages"), language = value("language"), subjects = value("subjects"),
        description = value("description"), notes = value("notes"),
    )

    private fun save() {
        var edited = collect()
        if (edited.isbn.isNotEmpty()) {
            val isbn = Isbn.normalize(edited.isbn)
            if (isbn == null) {
                fields["isbn"]?.error = "ISBN non valido: correggilo o lascialo vuoto"
                fields["isbn"]?.requestFocus()
                return
            }
            edited = edited.copy(isbn = isbn)
        }
        if (edited.title.isEmpty() && edited.isbn.isEmpty()) {
            fields["title"]?.error = "Scrivi almeno il titolo"
            fields["title"]?.requestFocus()
            return
        }
        val final = edited
        io.execute {
            val twin = final.isbn.takeIf { it.isNotEmpty() }?.let { db.bookByIsbn(it) }?.takeIf { it.id != final.id }
            runOnUiThread {
                if (twin != null) {
                    AlertDialog.Builder(this)
                        .setTitle("Questo ISBN è già in catalogo")
                        .setMessage("«${twin.title.ifBlank { twin.isbn }}» ha lo stesso ISBN. Se è un'altra copia dello " +
                            "stesso libro, aprilo e aggiungi lì la copia.")
                        .setPositiveButton("Apri quello") { _, _ ->
                            open(this, twin.id)
                            finish()
                        }
                        .setNeutralButton("Salva lo stesso") { _, _ -> store(final) }
                        .setNegativeButton("Annulla", null)
                        .show()
                } else {
                    store(final)
                }
            }
        }
    }

    private fun store(edited: Book) {
        io.execute {
            db.transaction {
                db.save(edited)
                copies.forEach { db.save(it.copy(bookId = edited.id)) }
                removed.forEach { db.save(it.copy(deleted = true)) }
            }
            runOnUiThread {
                dirty = false
                Toast.makeText(this, if (isNew) "Libro salvato" else "Modifiche salvate", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    private fun menu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Sostituisci i dati con quelli online")
        popup.menu.add(0, 2, 1, "Elimina il libro")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> searchOnline(overwrite = true)
                2 -> AlertDialog.Builder(this)
                    .setTitle("Eliminare il libro?")
                    .setMessage("«${book.title.ifBlank { book.isbn }}» e le sue ${copies.size} copie escono dal catalogo.")
                    .setPositiveButton("Elimina") { _, _ ->
                        io.execute {
                            db.delete(book)
                            runOnUiThread { finish() }
                        }
                    }
                    .setNegativeButton("Annulla", null)
                    .show()
            }
            true
        }
        popup.show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!dirty) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(if (isNew) "Il libro non è salvato" else "Modifiche non salvate")
            .setPositiveButton("Salva") { _, _ -> save() }
            .setNegativeButton("Esci senza salvare") { _, _ -> finish() }
            .setNeutralButton("Annulla", null)
            .show()
    }
}
