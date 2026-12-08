package app.biblioteca

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Il catalogo sul telefono (SQLite): i libri e le loro copie. Niente si cancella davvero: si segna «deleted» e si
 * aggiorna «updated», così la sincronizzazione col catalogo comune (Sync) sa cosa è cambiato e cosa è stato tolto.
 * «dirty» segna le schede cambiate qui e non ancora mandate al catalogo comune.
 */
class Db private constructor(context: Context) : SQLiteOpenHelper(context, "biblioteca.db", null, 2) {

    companion object {
        @Volatile private var instance: Db? = null

        fun get(context: Context): Db = instance ?: synchronized(this) {
            instance ?: Db(context.applicationContext).also { instance = it }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE books (
                id TEXT PRIMARY KEY, isbn TEXT NOT NULL DEFAULT '', title TEXT NOT NULL DEFAULT '',
                authors TEXT NOT NULL DEFAULT '', publisher TEXT NOT NULL DEFAULT '', year TEXT NOT NULL DEFAULT '',
                pages TEXT NOT NULL DEFAULT '', language TEXT NOT NULL DEFAULT '', subjects TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '', cover TEXT NOT NULL DEFAULT '', notes TEXT NOT NULL DEFAULT '',
                source TEXT NOT NULL DEFAULT '', updated INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0,
                dirty INTEGER NOT NULL DEFAULT 1)"""
        )
        db.execSQL(
            """CREATE TABLE copies (
                id TEXT PRIMARY KEY, book_id TEXT NOT NULL, inventory TEXT NOT NULL DEFAULT '',
                shelf TEXT NOT NULL DEFAULT '', notes TEXT NOT NULL DEFAULT '', updated INTEGER NOT NULL DEFAULT 0,
                deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 1)"""
        )
        db.execSQL("CREATE INDEX books_isbn ON books(isbn)")
        db.execSQL("CREATE INDEX copies_book ON copies(book_id)")
        db.execSQL("CREATE INDEX copies_inventory ON copies(inventory)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 2: il segno «da mandare» per la sincronizzazione; tutto quello che c'era è da mandare
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE books ADD COLUMN dirty INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE copies ADD COLUMN dirty INTEGER NOT NULL DEFAULT 1")
        }
    }

    private fun Cursor.str(name: String): String = getString(getColumnIndexOrThrow(name)) ?: ""
    private fun Cursor.long(name: String): Long = getLong(getColumnIndexOrThrow(name))

    private fun Cursor.book() = Book(
        id = str("id"), isbn = str("isbn"), title = str("title"), authors = str("authors"), publisher = str("publisher"),
        year = str("year"), pages = str("pages"), language = str("language"), subjects = str("subjects"),
        description = str("description"), cover = str("cover"), notes = str("notes"), source = str("source"),
        updated = long("updated"), deleted = long("deleted") != 0L,
    )

    private fun Cursor.copy() = Copy(
        id = str("id"), bookId = str("book_id"), inventory = str("inventory"), shelf = str("shelf"),
        notes = str("notes"), updated = long("updated"), deleted = long("deleted") != 0L,
    )

    private fun <T> query(sql: String, args: Array<String>, read: Cursor.() -> T): List<T> =
        readableDatabase.rawQuery(sql, args).use { c ->
            val out = ArrayList<T>(c.count)
            while (c.moveToNext()) out.add(c.read())
            out
        }

    fun books(): List<Book> = query("SELECT * FROM books WHERE deleted = 0", emptyArray()) { book() }

    fun copies(): List<Copy> = query("SELECT * FROM copies WHERE deleted = 0", emptyArray()) { copy() }

    fun book(id: String): Book? = query("SELECT * FROM books WHERE id = ? AND deleted = 0", arrayOf(id)) { book() }.firstOrNull()

    fun bookByIsbn(isbn: String): Book? =
        query("SELECT * FROM books WHERE isbn = ? AND deleted = 0 ORDER BY updated LIMIT 1", arrayOf(isbn)) { book() }.firstOrNull()

    fun copiesOf(bookId: String): List<Copy> =
        query("SELECT * FROM copies WHERE book_id = ? AND deleted = 0", arrayOf(bookId)) { copy() }
            .sortedWith(compareBy(Inventory.order) { it.inventory })

    fun copy(id: String): Copy? = query("SELECT * FROM copies WHERE id = ? AND deleted = 0", arrayOf(id)) { copy() }.firstOrNull()

    /** La copia che ha già quel numero di inventario, se c'è. */
    fun copyWithInventory(inventory: String): Copy? =
        query("SELECT * FROM copies WHERE inventory = ? AND deleted = 0 LIMIT 1", arrayOf(inventory.trim())) { copy() }.firstOrNull()

    fun inventories(): List<String> = query("SELECT inventory FROM copies WHERE deleted = 0", emptyArray()) { getString(0) ?: "" }

    fun nextInventory(start: Long): String = Inventory.next(inventories(), start)

    fun incompleteCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM books WHERE deleted = 0 AND title = '' AND isbn != ''", null).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }

    fun save(book: Book): Book {
        val saved = book.copy(updated = System.currentTimeMillis())
        writableDatabase.insertWithOnConflict("books", null, ContentValues().apply {
            put("id", saved.id); put("isbn", saved.isbn); put("title", saved.title); put("authors", saved.authors)
            put("publisher", saved.publisher); put("year", saved.year); put("pages", saved.pages)
            put("language", saved.language); put("subjects", saved.subjects); put("description", saved.description)
            put("cover", saved.cover); put("notes", saved.notes); put("source", saved.source)
            put("updated", saved.updated); put("deleted", if (saved.deleted) 1 else 0); put("dirty", 1)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return saved
    }

    fun save(copy: Copy): Copy {
        val saved = copy.copy(updated = System.currentTimeMillis())
        writableDatabase.insertWithOnConflict("copies", null, ContentValues().apply {
            put("id", saved.id); put("book_id", saved.bookId); put("inventory", saved.inventory.trim())
            put("shelf", saved.shelf.trim()); put("notes", saved.notes); put("updated", saved.updated)
            put("deleted", if (saved.deleted) 1 else 0); put("dirty", 1)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return saved
    }

    /** Toglie il libro e tutte le sue copie (restano segnati come cancellati). */
    fun delete(book: Book) = transaction {
        save(book.copy(deleted = true))
        copiesOf(book.id).forEach { save(it.copy(deleted = true)) }
    }

    // ---- la sincronizzazione (Sync) ----

    /** Le schede cambiate qui e non ancora mandate (anche quelle cancellate), al più [limit]. */
    fun dirtyBooks(limit: Int): List<Book> =
        query("SELECT * FROM books WHERE dirty = 1 LIMIT $limit", emptyArray()) { book() }

    fun dirtyCopies(limit: Int): List<Copy> =
        query("SELECT * FROM copies WHERE dirty = 1 LIMIT $limit", emptyArray()) { copy() }

    /** Mandata: non più da mandare, se nel frattempo non è stata cambiata di nuovo (stesso «updated»). */
    fun sent(book: Book) {
        writableDatabase.execSQL("UPDATE books SET dirty = 0 WHERE id = ? AND updated = ?", arrayOf<Any>(book.id, book.updated))
    }

    fun sent(copy: Copy) {
        writableDatabase.execSQL("UPDATE copies SET dirty = 0 WHERE id = ? AND updated = ?", arrayOf<Any>(copy.id, copy.updated))
    }

    /** Tutto da mandare di nuovo (collegando un catalogo comune). */
    fun allDirty() {
        writableDatabase.execSQL("UPDATE books SET dirty = 1")
        writableDatabase.execSQL("UPDATE copies SET dirty = 1")
    }

    /** «updated» della scheda qui, se è da mandare (null se non c'è o è già mandata). */
    private fun pendingUpdated(table: String, id: String): Long? =
        readableDatabase.rawQuery("SELECT updated FROM $table WHERE id = ? AND dirty = 1", arrayOf(id)).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }

    /**
     * Una scheda arrivata dal catalogo comune, così com'è (non da mandare). Non tocca una modifica fatta qui dopo e
     * non ancora mandata: vince la più recente, come sul server. true se è stata scritta.
     */
    fun received(book: Book): Boolean {
        val mine = pendingUpdated("books", book.id)
        if (mine != null && mine > book.updated) return false
        writableDatabase.insertWithOnConflict("books", null, ContentValues().apply {
            put("id", book.id); put("isbn", book.isbn); put("title", book.title); put("authors", book.authors)
            put("publisher", book.publisher); put("year", book.year); put("pages", book.pages)
            put("language", book.language); put("subjects", book.subjects); put("description", book.description)
            put("cover", book.cover); put("notes", book.notes); put("source", book.source)
            put("updated", book.updated); put("deleted", if (book.deleted) 1 else 0); put("dirty", 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    fun received(copy: Copy): Boolean {
        val mine = pendingUpdated("copies", copy.id)
        if (mine != null && mine > copy.updated) return false
        writableDatabase.insertWithOnConflict("copies", null, ContentValues().apply {
            put("id", copy.id); put("book_id", copy.bookId); put("inventory", copy.inventory)
            put("shelf", copy.shelf); put("notes", copy.notes); put("updated", copy.updated)
            put("deleted", if (copy.deleted) 1 else 0); put("dirty", 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    fun <T> transaction(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }
}
