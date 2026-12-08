package app.biblioteca

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Il catalogo comune sul NAS (cartella server/ del repository). Il telefono tiene il suo catalogo e funziona anche
 * senza rete; quando può manda al NAS le schede cambiate qui (Db «dirty») e riceve quelle cambiate dagli altri
 * telefoni dopo l'ultimo «cursore» visto. Fra due versioni della stessa scheda vince la più recente.
 * Si collega dal menu dell'omino (indirizzo e chiave) o col link biblioteca://collega del sito.
 */
object Sync {
    private const val PREFS = "catalogo_comune"
    /** Quante schede al più per volta: il resto va nel giro dopo. */
    private const val BATCH = 400
    /** Ogni quanto, al più, sincronizzare da solo (aprendo il catalogo). */
    private const val AUTO_EVERY = 20_000L

    private val main = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    @Volatile private var lastTry = 0L

    /** Com'è andata: quante schede mandate e ricevute, o l'errore da mostrare. */
    class Result(val sent: Int = 0, val received: Int = 0, val error: String? = null) {
        val changed: Boolean get() = received > 0
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun server(context: Context): String = prefs(context).getString("server", "") ?: ""
    private fun key(context: Context): String = prefs(context).getString("key", "") ?: ""
    fun name(context: Context): String = prefs(context).getString("name", "") ?: ""
    fun linked(context: Context): Boolean = server(context).isNotEmpty() && key(context).isNotEmpty()
    /** Quando è riuscita l'ultima volta (millisecondi, 0 = mai). */
    fun last(context: Context): Long = prefs(context).getLong("last", 0L)
    /** L'errore dell'ultima volta, se non è riuscita. */
    fun lastError(context: Context): String = prefs(context).getString("error", "") ?: ""
    /** I numeri di inventario doppi nel catalogo comune (due telefoni senza rete hanno dato lo stesso numero). */
    fun clashes(context: Context): List<String> =
        (prefs(context).getString("clashes", "") ?: "").split('\n').filter { it.isNotEmpty() }
    fun busy(): Boolean = running.get()

    /** «https://nas…:10000/» o «nas…:10000» → «https://nas…:10000»; null se non sembra un indirizzo. */
    fun cleanServer(text: String): String? {
        var s = text.trim().trimEnd('/')
        if (s.isEmpty() || s.contains(' ')) return null
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
        return runCatching { URL(s) }.getOrNull()?.takeIf { !it.host.isNullOrEmpty() }?.let { s }
    }

    /**
     * Prova indirizzo e chiave (GET /api/hello) e, se vanno, li salva: tutto il catalogo del telefono è da mandare
     * e si ricevono tutte le schede del NAS. Va chiamato fuori dal thread principale; restituisce l'errore o null.
     */
    fun link(context: Context, server: String, key: String): String? {
        val address = cleanServer(server) ?: return "L'indirizzo non va: per esempio https://nome-del-nas.ts.net:10000"
        val answer = try {
            JSONObject(request("$address/api/hello", key.trim(), null))
        } catch (e: HttpError) {
            return if (e.code == 401) "La chiave non va: controlla di averla copiata tutta, o aggiungi di nuovo il telefono dal sito."
            else "Il NAS ha risposto con l'errore ${e.code}."
        } catch (e: Exception) {
            return "Il NAS non risponde a quell'indirizzo: controlla l'indirizzo e la rete."
        }
        Db.get(context).allDirty()
        prefs(context).edit()
            .putString("server", address).putString("key", key.trim()).putString("name", answer.optString("name"))
            .putLong("cursor", 0L).putLong("last", 0L).putString("error", "").putString("clashes", "")
            .apply()
        return null
    }

    /** Scollega: il catalogo resta sul telefono, non si sincronizza più. */
    fun unlink(context: Context) {
        prefs(context).edit().clear().apply()
    }

    /** Sincronizza in un altro thread, se collegato e non già in corso; [done] sul thread principale. */
    fun start(context: Context, done: (Result) -> Unit = {}) {
        val app = context.applicationContext
        if (!linked(app) || !running.compareAndSet(false, true)) return
        lastTry = System.currentTimeMillis()
        Thread {
            val result = try { run(app) } finally { running.set(false) }
            main.post { done(result) }
        }.start()
    }

    /** Come [start], ma non più di una volta ogni tanto (aprendo il catalogo). */
    fun auto(context: Context, done: (Result) -> Unit = {}) {
        if (System.currentTimeMillis() - lastTry < AUTO_EVERY) return
        start(context, done)
    }

    private fun run(context: Context): Result {
        val db = Db.get(context)
        val p = prefs(context)
        val server = server(context)
        val key = key(context)
        var sent = 0
        var received = 0
        try {
            // giri finché c'è qualcosa da mandare (al più 50: un catalogo di 20.000 schede)
            for (round in 0 until 50) {
                val books = db.dirtyBooks(BATCH)
                val copies = db.dirtyCopies(BATCH)
                val body = JSONObject()
                    .put("since", p.getLong("cursor", 0L))
                    .put("books", JSONArray().apply { books.forEach { put(toJson(it)) } })
                    .put("copies", JSONArray().apply { copies.forEach { put(toJson(it)) } })
                val answer = JSONObject(request("$server/api/sync", key, body.toString()))
                val inBooks = answer.optJSONArray("books") ?: JSONArray()
                val inCopies = answer.optJSONArray("copies") ?: JSONArray()
                db.transaction {
                    books.forEach { db.sent(it) }
                    copies.forEach { db.sent(it) }
                    for (i in 0 until inBooks.length()) if (db.received(book(inBooks.getJSONObject(i)))) received++
                    for (i in 0 until inCopies.length()) if (db.received(copy(inCopies.getJSONObject(i)))) received++
                }
                sent += books.size + copies.size
                val clashes = answer.optJSONArray("clashes") ?: JSONArray()
                p.edit()
                    .putLong("cursor", answer.optLong("cursor", p.getLong("cursor", 0L)))
                    .putString("name", answer.optString("name", name(context)))
                    .putString("clashes", (0 until clashes.length()).joinToString("\n") { clashes.optString(it) })
                    .apply()
                if (books.size < BATCH && copies.size < BATCH) break
            }
            p.edit().putLong("last", System.currentTimeMillis()).putString("error", "").apply()
            return Result(sent, received)
        } catch (e: HttpError) {
            val message = if (e.code == 401) "Questo telefono è stato tolto dal catalogo comune: collegalo di nuovo."
            else "Il NAS ha risposto con l'errore ${e.code}."
            p.edit().putString("error", message).apply()
            return Result(sent, received, message)
        } catch (e: Exception) {
            val message = "Il NAS non risponde: riprovo più tardi."
            p.edit().putString("error", message).apply()
            return Result(sent, received, message)
        }
    }

    private class HttpError(val code: Int) : Exception("risposta $code")

    private fun request(url: String, key: String, body: String?): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("Authorization", "Bearer $key")
        connection.setRequestProperty("Accept", "application/json")
        try {
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            if (code != 200) throw HttpError(code)
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    // ---- le schede in JSON, coi nomi del server (store.py) ----

    private fun toJson(b: Book) = JSONObject()
        .put("id", b.id).put("isbn", b.isbn).put("title", b.title).put("authors", b.authors)
        .put("publisher", b.publisher).put("year", b.year).put("pages", b.pages).put("language", b.language)
        .put("subjects", b.subjects).put("description", b.description).put("cover", b.cover).put("notes", b.notes)
        .put("source", b.source).put("updated", b.updated).put("deleted", b.deleted)

    private fun toJson(c: Copy) = JSONObject()
        .put("id", c.id).put("book_id", c.bookId).put("inventory", c.inventory).put("shelf", c.shelf)
        .put("notes", c.notes).put("updated", c.updated).put("deleted", c.deleted)

    private fun book(j: JSONObject) = Book(
        id = j.getString("id"), isbn = j.optString("isbn"), title = j.optString("title"), authors = j.optString("authors"),
        publisher = j.optString("publisher"), year = j.optString("year"), pages = j.optString("pages"),
        language = j.optString("language"), subjects = j.optString("subjects"), description = j.optString("description"),
        cover = j.optString("cover"), notes = j.optString("notes"), source = j.optString("source"),
        updated = j.optLong("updated"), deleted = j.optBoolean("deleted"),
    )

    private fun copy(j: JSONObject) = Copy(
        id = j.getString("id"), bookId = j.getString("book_id"), inventory = j.optString("inventory"),
        shelf = j.optString("shelf"), notes = j.optString("notes"), updated = j.optLong("updated"),
        deleted = j.optBoolean("deleted"),
    )
}
