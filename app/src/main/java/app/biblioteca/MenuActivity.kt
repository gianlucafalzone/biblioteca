package app.biblioteca

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Il menu dell'omino, come quello degli Effemeridi: l'aggiornamento se ce n'è uno, il catalogo comune sul NAS (Sync),
 * il catalogo (aggiungere a mano, completare da Google, numerazione), Excel (esportare e importare) e l'app
 * (versione, altro telefono, informazioni). Apre anche il link biblioteca://collega del sito del catalogo comune.
 */
class MenuActivity : Activity() {
    companion object {
        private const val EXPORT = 1
        private const val IMPORT = 2
        private const val QR = 3
    }

    private lateinit var ui: Ui
    private lateinit var page: Ui.Page
    private lateinit var db: Db
    private val io = Executors.newSingleThreadExecutor()
    private var checking = false
    /** Quanti libri aspettano i dati di Google (null finché non si è contato). */
    private var waiting: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        db = Db.get(this)
        page = ui.page("Biblioteca", "Menu")
        openLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openLink(intent)
    }

    /** Il link del sito: biblioteca://collega?server=…&chiave=…&nome=… */
    private fun openLink(intent: Intent?) {
        if (intent == null) return
        val data = intent.data ?: return
        if (data.scheme != "biblioteca" || data.host != "collega") return
        intent.data = null
        val server = data.getQueryParameter("server").orEmpty()
        val key = data.getQueryParameter("chiave").orEmpty()
        val name = data.getQueryParameter("nome").orEmpty()
        if (server.isEmpty() || key.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Collegare il catalogo comune?")
            .setMessage("Questo telefono${if (name.isNotEmpty()) " («$name»)" else ""} manderà il suo catalogo a\n$server\n" +
                "e riceverà i libri degli altri telefoni collegati. Collega solo se il link viene dal sito della " +
                "tua biblioteca.")
            .setPositiveButton("Collega") { _, _ -> link(server, key) }
            .setNegativeButton("Annulla", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        render()
        count()
        check()
    }

    private fun count() {
        io.execute {
            val n = db.books().count { it.waitsForGoogle }
            runOnUiThread {
                waiting = n
                if (!isFinishing && !isDestroyed) render()
            }
        }
    }

    private fun check() {
        checking = true
        Updater.check(this) {
            checking = false
            if (!isFinishing && !isDestroyed) render()
        }
    }

    private fun render() {
        val body = page.body
        body.removeAllViews()
        val installed = Updater.installed(this)
        val offer = Updater.last

        offer?.let { o ->
            val card = ui.card(body, "Aggiorna l'app")
            card.addView(ui.text("È uscita la versione ${o.version} (sul telefono hai la $installed). Tocca Aggiorna: la " +
                "scarico io da GitHub e Android ti chiede solo «Installa».", 14f, ui.color(R.color.muted)))
            card.addView(ui.button("Aggiorna alla ${o.version}") { Updater.start(this, o) }, ui.lp(top = 12, bottom = 6))
        }

        shared(body)

        val catalog = ui.card(body, "Catalogo")
        ui.menuRow(catalog, "Aggiungi un libro a mano", "Senza codice a barre né foto", R.drawable.ic_add) {
            BookActivity.openNew(this, isbn = "", info = null)
        }
        val n = waiting
        ui.menuRow(catalog, "Completa i dati da Google", when {
            n == null -> "Conto i libri…"
            n == 0 -> "Nessun libro da completare"
            n == 1 -> "1 libro aspetta i dati di Google"
            else -> "$n libri aspettano i dati di Google"
        }, R.drawable.ic_search, divider = true, subtitleColor = ui.color(if ((n ?: 0) > 0) R.color.warn else R.color.muted),
            onClick = if ((n ?: 0) > 0) ({ complete() }) else null)
        ui.menuRow(catalog, "Numerazione dell'inventario", "Su questo telefono parti da ${MainActivity.inventoryStart(this)}",
            R.drawable.ic_book, divider = true) { numbering() }

        val excel = ui.card(body, "Excel")
        ui.menuRow(excel, "Esporta il catalogo", "Un file CSV da aprire con Excel: è anche la copia di sicurezza",
            R.drawable.ic_upload) { exportFile() }
        ui.menuRow(excel, "Importa da un file CSV", "Da un altro telefono o da un elenco fatto con Excel",
            R.drawable.ic_download, divider = true) { importFile() }

        val app = ui.card(body, "L'app")
        ui.menuRow(app, "Versione $installed", when {
            checking && offer == null -> "Controllo se ce n'è una nuova…"
            offer != null -> "C'è la ${offer.version}"
            else -> "È la più recente"
        }, R.drawable.ic_refresh, subtitleColor = ui.color(if (offer != null) R.color.badge else R.color.muted)) {
            if (offer != null) {
                Updater.start(this, offer)
            } else {
                check()
                render()
            }
        }
        ui.menuRow(app, "Installa su un altro telefono", "Manda il link per scaricare l'app", R.drawable.ic_share,
            divider = true) { share() }
        ui.menuRow(app, "Informazioni", "Da dove arrivano i dati, dove resta il catalogo", R.drawable.ic_info,
            divider = true) { about() }
    }

    /** La scheda del catalogo comune: collegare, sincronizzare, i numeri doppi, scollegare. */
    private fun shared(body: android.widget.LinearLayout) {
        val card = ui.card(body, "Catalogo comune")
        if (!Sync.linked(this)) {
            ui.menuRow(card, "Collega al catalogo comune", "Inquadra il QR del sito: il catalogo sul NAS, condiviso " +
                "fra i telefoni", R.drawable.ic_cloud) {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(this, QrActivity::class.java), QR)
            }
            return
        }
        val error = Sync.lastError(this)
        val last = Sync.last(this)
        val status = when {
            Sync.busy() -> "Sincronizzo…"
            error.isNotEmpty() -> error
            last == 0L -> "Non ancora sincronizzato"
            else -> "Sincronizzato " + SimpleDateFormat("d/M 'alle' HH:mm", Locale.ITALIAN).format(Date(last))
        }
        val who = Sync.name(this).ifEmpty { "Collegato" }
        ui.menuRow(card, "$who · sincronizza ora", status, R.drawable.ic_cloud,
            subtitleColor = ui.color(if (error.isNotEmpty() && !Sync.busy()) R.color.badge else R.color.muted)) { syncNow() }
        val clashes = Sync.clashes(this)
        if (clashes.isNotEmpty()) {
            ui.menuRow(card, "Numeri di inventario doppi", clashes.take(12).joinToString(", ") +
                (if (clashes.size > 12) "…" else "") + ": cambia il numero a una delle copie", R.drawable.ic_book,
                divider = true, subtitleColor = ui.color(R.color.warn))
        }
        ui.menuRow(card, "Scollega", Sync.server(this).removePrefix("https://"), R.drawable.ic_close, divider = true) {
            AlertDialog.Builder(this)
                .setTitle("Scollegare il catalogo comune?")
                .setMessage("Il catalogo resta su questo telefono, ma non si sincronizza più con gli altri.")
                .setPositiveButton("Scollega") { _, _ ->
                    Sync.unlink(this)
                    render()
                }
                .setNegativeButton("Annulla", null)
                .show()
        }
    }

    private fun syncNow() {
        if (Sync.busy()) return
        Sync.start(this) { result ->
            if (isFinishing || isDestroyed) return@start
            render()
            val message = result.error ?: when {
                result.sent == 0 && result.received == 0 -> "Già tutto sincronizzato"
                else -> "Mandate ${result.sent} schede, ricevute ${result.received}"
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
        render()
    }

    private fun linkDialog() {
        val box = ui.column().apply { setPadding(ui.dp(24), ui.dp(8), ui.dp(24), 0) }
        box.addView(ui.text("Sul sito del catalogo comune (Telefoni › Aggiungi un telefono) ci sono l'indirizzo e la " +
            "chiave di questo telefono.", 14f, ui.color(R.color.muted)))
        val server = ui.field(box, "Indirizzo", "", hint = "https://…ts.net:10000")
        server.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        val key = ui.field(box, "Chiave", "")
        key.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        AlertDialog.Builder(this)
            .setTitle("Collega al catalogo comune")
            .setView(box)
            .setPositiveButton("Collega") { _, _ -> link(server.text.toString(), key.text.toString()) }
            .setNegativeButton("Annulla", null)
            .show()
    }

    /** Prova indirizzo e chiave e, se vanno, sincronizza subito: il catalogo del telefono va al NAS. */
    private fun link(server: String, key: String) {
        val wait = AlertDialog.Builder(this).setTitle("Collego il catalogo comune").setMessage("Un momento…")
            .setCancelable(false).show()
        io.execute {
            val error = Sync.link(this, server, key)
            runOnUiThread {
                runCatching { wait.dismiss() }
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (error != null) {
                    AlertDialog.Builder(this).setTitle("Non collegato").setMessage(error)
                        .setPositiveButton("OK", null).show()
                } else {
                    syncNow()
                }
                render()
            }
        }
    }

    private fun share() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Biblioteca")
            putExtra(Intent.EXTRA_TEXT, "Biblioteca, l'app per catalogare i libri: scarica biblioteca.apk da ${Updater.PAGE}")
        }
        runCatching { startActivity(Intent.createChooser(send, "Manda il link")) }
    }

    /**
     * Chiede a Google, uno alla volta, i libri letti senza rete e quelli che hanno preso i dati solo da Open Library
     * perché quel giorno la quota di Google era finita. Si ferma quando Google smette di rispondere.
     */
    private fun complete() {
        io.execute {
            val todo = db.books().filter { it.waitsForGoogle }
            runOnUiThread { if (todo.isNotEmpty() && !isFinishing) complete(todo) }
        }
    }

    private fun complete(todo: List<Book>) {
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
                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this).setTitle("Dati completati").setMessage(message).setPositiveButton("OK", null).show()
                }
                count()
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
        if (requestCode == QR) {
            // il QR letto dall'app: si collega subito, l'ha inquadrato chi usa il telefono
            val scanned = data?.data
            when {
                resultCode == RESULT_FIRST_USER -> linkDialog()
                resultCode == RESULT_OK && scanned != null -> {
                    val server = scanned.getQueryParameter("server").orEmpty()
                    val key = scanned.getQueryParameter("chiave").orEmpty()
                    if (server.isNotEmpty() && key.isNotEmpty()) link(server, key) else linkDialog()
                }
            }
            return
        }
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
                count()
            }
        }
    }

    private fun numbering() {
        val box = ui.column().apply { setPadding(ui.dp(24), ui.dp(8), ui.dp(24), 0) }
        box.addView(ui.text("Il prossimo numero di inventario è uno dopo il più alto già usato. Se più telefoni " +
            "catalogano prima di essere collegati fra loro, dai a ciascuno un punto di partenza diverso (per esempio " +
            "1, 5001, 10001) così i numeri non si ripetono.", 14f, ui.color(R.color.muted)))
        val field = ui.field(box, "Su questo telefono parti da", MainActivity.inventoryStart(this).toString(), number = true)
        AlertDialog.Builder(this)
            .setTitle("Numerazione dell'inventario")
            .setView(box)
            .setPositiveButton("Salva") { _, _ ->
                field.text.toString().trim().toLongOrNull()?.takeIf { it > 0 }?.let {
                    MainActivity.prefs(this).edit().putLong("inventario_da", it).apply()
                    render()
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun about() {
        AlertDialog.Builder(this)
            .setTitle("Biblioteca ${Updater.installed(this)}")
            .setMessage("Catalogo della biblioteca scolastica: il codice a barre si legge sul telefono, i dati dei " +
                "libri arrivano da Google Books e Open Library.\n\n" +
                (if (Sync.linked(this)) "Il catalogo è su questo telefono e nel catalogo comune sul NAS, che lo " +
                    "condivide con gli altri telefoni collegati." else "Il catalogo è solo su questo telefono: " +
                    "collegalo al catalogo comune o esportalo ogni tanto come copia di sicurezza (Menu › Esporta " +
                    "il catalogo).") +
                "\n\nPer installare l'app su un altro telefono: ${Updater.PAGE}")
            .setPositiveButton("OK", null)
            .show()
    }
}
