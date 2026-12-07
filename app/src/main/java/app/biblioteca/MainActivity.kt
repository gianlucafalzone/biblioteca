package app.biblioteca

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Il catalogo: la ricerca in cima, l'elenco dei libri (con copertina, autori, numeri di inventario e collocazione) e
 * il pulsante per scansionare. Dal menu: aggiungere a mano, completare i dati mancanti, esportare e importare.
 */
class MainActivity : Activity() {

    /** Un libro dell'elenco con le sue copie e il testo in cui cercare. */
    class Entry(val book: Book, val copies: List<Copy>) {
        val haystack: String = Text.norm(
            listOf(book.title, book.authors, book.publisher, book.isbn, book.year, book.subjects, book.notes).joinToString(" ") +
                " " + copies.joinToString(" ") { it.inventory + " " + it.shelf }
        )
    }

    companion object {
        private const val EXPORT = 1
        private const val IMPORT = 2

        fun prefs(context: Context) = context.getSharedPreferences("biblioteca", Context.MODE_PRIVATE)

        /** Da quale numero parte l'inventario su questo telefono (Menu › Numerazione). */
        fun inventoryStart(context: Context): Long = prefs(context).getLong("inventario_da", 1L)
    }

    private lateinit var ui: Ui
    private lateinit var db: Db
    private val io = Executors.newSingleThreadExecutor()
    private var all: List<Entry> = emptyList()
    private var shown: List<Entry> = emptyList()
    private val adapter = BooksAdapter()
    private lateinit var search: EditText
    private lateinit var summary: TextView
    private lateinit var empty: TextView
    private lateinit var banner: LinearLayout
    private var offer: Release.Offer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        db = Db.get(this)
        Setup.init(this)
        ui.edgeToEdge()

        val header = ui.column().apply { background = ui.headerBackground() }
        val top = ui.row()
        top.addView(ui.text("Biblioteca", 26f, ui.color(R.color.on_header), bold = true), LinearLayout.LayoutParams(0, ui.wrap, 1f))
        var more: View? = null
        more = ui.iconButton(R.drawable.ic_more, ui.color(R.color.on_header), null) { more?.let { menu(it) } }
        top.addView(more)
        header.addView(top, ui.lp())
        summary = ui.text("", 14f, ui.color(R.color.on_header_muted))
        header.addView(summary, ui.lp(top = 2))
        val box = ui.row().apply {
            background = ui.rounded(ui.color(R.color.card), 14)
            setPadding(ui.dp(12), 0, ui.dp(4), 0)
        }
        box.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = android.content.res.ColorStateList.valueOf(ui.color(R.color.muted))
        }, LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)))
        search = EditText(this).apply {
            hint = "Titolo, autore, ISBN, inventario, scaffale…"
            textSize = 15f
            isSingleLine = true
            background = null
            setTextColor(ui.color(R.color.ink))
            setHintTextColor(ui.color(R.color.muted))
            setPadding(ui.dp(10), ui.dp(12), ui.dp(4), ui.dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) = filter()
            })
        }
        box.addView(search, LinearLayout.LayoutParams(0, ui.wrap, 1f))
        box.addView(ui.iconButton(R.drawable.ic_close, ui.color(R.color.muted), null, 36) { search.setText("") })
        header.addView(box, ui.lp(top = 14))

        banner = ui.row().apply {
            background = ui.rounded(ui.color(R.color.selected), 14)
            setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10))
            visibility = View.GONE
            setOnClickListener { offer?.let { Updater.start(this@MainActivity, it) } }
        }

        val list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            divider = null
            clipToPadding = false
            setOnItemClickListener { _, _, position, _ -> BookActivity.open(this@MainActivity, shown[position].book.id) }
        }
        empty = ui.text("", 15f, ui.color(R.color.muted)).apply {
            gravity = Gravity.CENTER
            setPadding(ui.dp(32), ui.dp(48), ui.dp(32), ui.dp(48))
        }
        val middle = FrameLayout(this).apply {
            addView(list, FrameLayout.LayoutParams(ui.match, ui.match))
            addView(empty, FrameLayout.LayoutParams(ui.match, ui.wrap, Gravity.TOP))
        }

        val bar = ui.row().apply {
            setBackgroundColor(ui.color(R.color.card))
            elevation = ui.dpf(8f)
        }
        val scan = ui.button("Scansiona un libro") { startActivity(Intent(this, ScanActivity::class.java)) }
        scan.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_barcode, 0, 0, 0)
        scan.compoundDrawablePadding = ui.dp(10)
        bar.addView(scan, LinearLayout.LayoutParams(0, ui.wrap, 1f))

        val root = ui.column().apply {
            setBackgroundColor(ui.color(R.color.bg))
            addView(header, ui.lp())
            addView(banner, ui.lp().apply {
                leftMargin = ui.dp(16); rightMargin = ui.dp(16); topMargin = ui.dp(12)
            })
            addView(middle, ui.lp(height = 0, weight = 1f))
            addView(bar, ui.lp())
        }
        setContentView(root)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val (statusBar, navBar) = ui.bars(insets)
            header.setPadding(ui.dp(20), ui.dp(12) + statusBar, ui.dp(12), ui.dp(18))
            bar.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10) + navBar)
            insets
        }
        list.setPadding(0, ui.dp(8), 0, ui.dp(8))

        Updater.check(this) { found ->
            offer = found
            banner.removeAllViews()
            if (found != null) {
                banner.addView(ui.text("È disponibile la versione ${found.version}: tocca per aggiornare.", 14f,
                    ui.color(R.color.accent_text), bold = true))
                banner.visibility = View.VISIBLE
            } else {
                banner.visibility = View.GONE
            }
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        io.execute {
            val copies = db.copies().groupBy { it.bookId }
            val entries = db.books()
                .map { b -> Entry(b, copies[b.id].orEmpty().sortedWith(compareBy(Inventory.order) { it.inventory })) }
                .sortedBy { Text.sortKey(it.book.title.ifBlank { "~" + it.book.isbn }) }
            val copyCount = copies.values.sumOf { it.size }
            runOnUiThread {
                all = entries
                val incomplete = entries.count { it.book.waitsForGoogle }
                summary.text = buildString {
                    append(count(entries.size, "libro", "libri")).append(" · ").append(count(copyCount, "copia", "copie"))
                    if (incomplete > 0) append(" · ").append(incomplete).append(" da completare")
                }
                filter()
            }
        }
    }

    private fun count(n: Int, one: String, many: String) =
        String.format(Locale.ITALIAN, "%,d", n).replace(',', '.') + " " + if (n == 1) one else many

    private fun filter() {
        val q = search.text.toString()
        shown = if (q.isBlank()) all else all.filter { Text.matches(it.haystack, q) }
        adapter.notifyDataSetChanged()
        empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        empty.text = when {
            all.isEmpty() -> "Il catalogo è vuoto.\n\nTocca «Scansiona un libro» e inquadra il codice a barre sul retro, " +
                "oppure importa un elenco da Excel dal menu in alto."
            else -> "Nessun libro trovato."
        }
    }

    private inner class BooksAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        private inner class Holder(val cover: ImageView, val title: TextView, val authors: TextView, val copies: TextView)

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView ?: make()
            val h = view.tag as Holder
            val e = shown[position]
            val b = e.book
            if (b.incomplete) {
                h.title.text = "ISBN ${b.isbn} · da completare"
                h.title.setTextColor(ui.color(R.color.warn))
            } else {
                h.title.text = b.title
                h.title.setTextColor(ui.color(R.color.ink))
            }
            h.authors.text = listOf(b.authors, b.publisher, b.year).filter { it.isNotBlank() }.joinToString(" · ")
            h.authors.visibility = if (h.authors.text.isEmpty()) View.GONE else View.VISIBLE
            h.copies.text = copiesLine(e.copies)
            Covers.show(h.cover, b.cover)
            return view
        }

        private fun make(): View {
            val row = ui.row().apply {
                setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8))
                gravity = Gravity.TOP
            }
            val cover = ImageView(this@MainActivity).apply {
                background = ui.rounded(ui.color(R.color.cover_bg), 6)
                scaleType = ImageView.ScaleType.FIT_CENTER
                clipToOutline = true
            }
            row.addView(cover, LinearLayout.LayoutParams(ui.dp(44), ui.dp(64)).apply { rightMargin = ui.dp(14) })
            val texts = ui.column()
            val title = ui.text("", 15.5f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
            val authors = ui.text("", 13f, ui.color(R.color.muted)).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            val copies = ui.text("", 13f, ui.color(R.color.accent_text)).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            texts.addView(title)
            texts.addView(authors, ui.lp(top = 2))
            texts.addView(copies, ui.lp(top = 4))
            row.addView(texts, LinearLayout.LayoutParams(0, ui.wrap, 1f))
            row.tag = Holder(cover, title, authors, copies)
            ui.touchable(row, 0)
            row.isClickable = false
            return row
        }
    }

    /** «Inv. 12, 13 · B3» o «Nessuna copia». */
    private fun copiesLine(copies: List<Copy>): String {
        if (copies.isEmpty()) return "Nessuna copia"
        val numbers = copies.map { it.inventory }.filter { it.isNotBlank() }
        val shelves = copies.map { it.shelf }.filter { it.isNotBlank() }.distinct()
        val parts = mutableListOf<String>()
        parts.add(if (numbers.isEmpty()) count(copies.size, "copia", "copie") else "Inv. " + numbers.joinToString(", "))
        if (shelves.isNotEmpty()) parts.add(shelves.joinToString(", "))
        return parts.joinToString(" · ")
    }

    // ---- il menu ----

    private fun menu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val waiting = all.count { it.book.waitsForGoogle }
        popup.menu.add(0, 1, 0, "Aggiungi un libro a mano")
        if (waiting > 0) popup.menu.add(0, 2, 1, "Completa i dati da Google ($waiting)")
        popup.menu.add(0, 3, 2, "Esporta il catalogo (Excel)")
        popup.menu.add(0, 4, 3, "Importa da un file CSV")
        popup.menu.add(0, 5, 4, "Numerazione dell'inventario")
        popup.menu.add(0, 6, 5, "Informazioni e aggiornamenti")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> BookActivity.openNew(this, isbn = "", info = null)
                2 -> complete()
                3 -> exportFile()
                4 -> importFile()
                5 -> numbering()
                6 -> about()
            }
            true
        }
        popup.show()
    }

    /**
     * Chiede a Google, uno alla volta, i libri letti senza rete e quelli che hanno preso i dati solo da Open Library
     * perché quel giorno la quota di Google era finita. Si ferma quando Google smette di rispondere.
     */
    private fun complete() {
        val todo = all.map { it.book }.filter { it.waitsForGoogle }
        if (todo.isEmpty()) return
        var stop = false
        val dialog = AlertDialog.Builder(this)
            .setTitle("Completo i dati da Google")
            .setMessage("Cerco ${todo.size} libri…")
            .setCancelable(false)
            .setNegativeButton("Ferma") { _, _ -> stop = true }
            .show()
        io.execute {
            var google = 0
            var openOnly = 0
            var unknown = 0
            var missing = 0
            var down: Lookup.Result? = null
            for ((i, book) in todo.withIndex()) {
                if (stop) break
                runOnUiThread { dialog.setMessage("Libro ${i + 1} di ${todo.size}: ${book.title.ifBlank { "ISBN " + book.isbn }}") }
                val result = Lookup.find(book.isbn)
                val info = result.info
                val fresh = db.book(book.id)
                if (info != null && fresh != null) {
                    val filled = fresh.with(info, overwrite = false)
                    // la fonte si aggiorna solo se Google ha risposto (con i dati o dicendo che non lo conosce)
                    db.save(if (result.googleDown) filled else filled.copy(source = info.source))
                    when {
                        info.source.contains("Google") -> google++
                        info.source == Lookup.OPEN_LIBRARY_ONLY -> unknown++
                        else -> openOnly++
                    }
                } else if (info == null) {
                    missing++
                }
                if (result.googleDown) {
                    down = result
                    break
                }
                Thread.sleep(250)
            }
            val stopped = down
            runOnUiThread {
                runCatching { dialog.dismiss() }
                val message = buildString {
                    append("Completati con Google: $google")
                    if (unknown > 0) append("\nGoogle non li conosce, restano i dati di Open Library: $unknown")
                    if (openOnly > 0) append("\nPer ora solo da Open Library: $openOnly")
                    if (missing > 0) append("\nNon trovati da nessuna parte: $missing (da completare a mano dalla scheda)")
                    when {
                        stopped == null -> {}
                        stopped.offline -> append("\n\nNessuna risposta: controlla la rete e riprova.")
                        else -> append("\n\nGoogle ha smesso di rispondere: probabilmente è finita la quota di oggi, " +
                            "che si azzera alle 9:00. Riprova domani: si riparte da dove si è fermato.")
                    }
                }
                AlertDialog.Builder(this).setTitle("Dati completati").setMessage(message).setPositiveButton("OK", null).show()
                reload()
            }
        }
    }

    private fun exportFile() {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.ITALIAN).format(Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, "biblioteca-$date.csv")
        }
        runCatching { startActivityForResult(intent, EXPORT) }
    }

    private fun importFile() {
        AlertDialog.Builder(this)
            .setTitle("Importa da un file CSV")
            .setMessage("Va bene un file esportato da questa app (anche da un altro telefono) o un elenco fatto con " +
                "Excel e salvato come «CSV UTF-8». La prima riga deve avere i nomi delle colonne: almeno Titolo o " +
                "ISBN, e se ci sono Autori, Editore, Anno, Inventario, Collocazione…\n\nI libri già in catalogo si " +
                "aggiornano, non si doppiano.")
            .setPositiveButton("Scegli il file") { _, _ ->
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                runCatching { startActivityForResult(intent, IMPORT) }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            EXPORT -> writeExport(uri)
            IMPORT -> readImport(uri)
        }
    }

    private fun writeExport(uri: Uri) {
        io.execute {
            val ok = runCatching {
                val csv = Transfer.toCsv(db.books(), db.copies())
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(csv.toByteArray(Charsets.UTF_8)) }
            }.isSuccess
            runOnUiThread {
                Toast.makeText(this, if (ok) "Catalogo esportato" else "Non sono riuscito a scrivere il file", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun readImport(uri: Uri) {
        io.execute {
            val text = runCatching {
                val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val utf8 = String(bytes, Charsets.UTF_8)
                // Excel «CSV (delimitato)» salva in Windows-1252: le lettere accentate in UTF-8 non tornano
                if (utf8.contains('�')) String(bytes, Charset.forName("windows-1252")) else utf8
            }.getOrNull()
            val rows = text?.let { Transfer.fromCsv(it) }
            if (rows == null) {
                runOnUiThread {
                    AlertDialog.Builder(this).setTitle("File non riconosciuto")
                        .setMessage("Nella prima riga non trovo una colonna «Titolo» o «ISBN». Da Excel: File › Salva con " +
                            "nome › «CSV UTF-8 (delimitato da virgole)».")
                        .setPositiveButton("OK", null).show()
                }
                return@execute
            }
            val report = Transfer.import(db, rows)
            runOnUiThread {
                val message = buildString {
                    append("Righe lette: ${rows.size}\n")
                    append("Libri nuovi: ${report.newBooks}, aggiornati: ${report.updatedBooks}\n")
                    append("Copie nuove: ${report.newCopies}, aggiornate: ${report.updatedCopies}")
                    if (report.skipped > 0) append("\nRighe saltate (senza titolo né ISBN): ${report.skipped}")
                    if (report.clashes.isNotEmpty()) {
                        append("\n\nNumeri di inventario già usati da un altro libro, copie non aggiunte: ")
                        append(report.clashes.take(20).joinToString(", "))
                        if (report.clashes.size > 20) append("…")
                    }
                }
                AlertDialog.Builder(this).setTitle("Importazione finita").setMessage(message).setPositiveButton("OK", null).show()
                reload()
            }
        }
    }

    private fun numbering() {
        val box = ui.column().apply { setPadding(ui.dp(24), ui.dp(8), ui.dp(24), 0) }
        box.addView(ui.text("Il prossimo numero di inventario è uno dopo il più alto già usato. Se più telefoni " +
            "catalogano prima di essere collegati fra loro, dai a ciascuno un punto di partenza diverso (per esempio " +
            "1, 5001, 10001) così i numeri non si ripetono.", 14f, ui.color(R.color.muted)))
        val field = ui.field(box, "Su questo telefono parti da", inventoryStart(this).toString(), number = true)
        AlertDialog.Builder(this)
            .setTitle("Numerazione dell'inventario")
            .setView(box)
            .setPositiveButton("Salva") { _, _ ->
                field.text.toString().trim().toLongOrNull()?.takeIf { it > 0 }?.let {
                    prefs(this).edit().putLong("inventario_da", it).apply()
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun about() {
        val version = Updater.installed(this)
        AlertDialog.Builder(this)
            .setTitle("Biblioteca $version")
            .setMessage("Catalogo della biblioteca scolastica: il codice a barre si legge sul telefono, i dati dei " +
                "libri arrivano da Google Books e Open Library.\n\nPer ora il catalogo è solo su questo telefono: " +
                "esportalo ogni tanto come copia di sicurezza (menu › Esporta).\n\nPer installare l'app su un altro " +
                "telefono: ${Updater.PAGE}")
            .setPositiveButton("OK", null)
            .setNeutralButton("Cerca aggiornamenti") { _, _ ->
                Updater.check(this) { found ->
                    if (found != null) Updater.start(this, found)
                    else Toast.makeText(this, "Hai già l'ultima versione", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }
}
