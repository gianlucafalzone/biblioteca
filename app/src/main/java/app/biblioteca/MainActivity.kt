package app.biblioteca

import android.app.Activity
import android.content.Context
import android.content.Intent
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
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Il catalogo: la ricerca in cima, l'elenco dei libri (con copertina, autori, numeri di inventario e collocazione) e
 * il pulsante per scansionare. L'omino apre il menu (MenuActivity): aggiungere a mano, completare i dati mancanti,
 * esportare e importare, l'aggiornamento.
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
    /** Il pallino rosso sull'omino: c'è un aggiornamento. */
    private lateinit var badge: View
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
        val (menu, dot) = ui.menuButton(ui.color(R.color.on_header), ui.color(R.color.on_header_chip)) {
            startActivity(Intent(this, MenuActivity::class.java))
        }
        badge = dot
        top.addView(menu)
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

        Updater.check(this) { found -> showOffer(found) }
    }

    private fun showOffer(found: Release.Offer?) {
        offer = found
        badge.visibility = if (found != null) View.VISIBLE else View.GONE
        banner.removeAllViews()
        if (found != null) {
            banner.addView(ui.text("È disponibile la versione ${found.version}: tocca per aggiornare.", 14f,
                ui.color(R.color.accent_text), bold = true))
            banner.visibility = View.VISIBLE
        } else {
            banner.visibility = View.GONE
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
        // il menu può aver controllato di nuovo
        if (Updater.last != offer) showOffer(Updater.last)
        // il catalogo comune sul NAS, se collegato: arrivano i libri degli altri telefoni
        Sync.auto(this) { if (it.changed && !isFinishing && !isDestroyed) reload() }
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
                "oppure importa un elenco da Excel dal menu dell'omino in alto."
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
}
