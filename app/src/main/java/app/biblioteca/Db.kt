package app.biblioteca

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Il catalogo sul telefono (SQLite): i libri e le loro copie. Niente si cancella davvero: si segna «deleted» e si
 * aggiorna «updated», così la sincronizzazione futura (Firebase) saprà cosa è cambiato e cosa è stato tolto.
 */
class Db private constructor(context: Context) : SQLiteOpenHelper(context, "biblioteca.db", null, 1) {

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
                source TEXT NOT NULL DEFAULT '', updated INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL(
            """CREATE TABLE copies (
                id TEXT PRIMARY KEY, book_id TEXT NOT NULL, inventory TEXT NOT NULL DEFAULT '',
                shelf TEXT NOT NULL DEFAULT '', notes TEXT NOT NULL DEFAULT '', updated INTEGER NOT NULL DEFAULT 0,
                deleted INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL("CREATE INDEX books_isbn ON books(isbn)")
        db.execSQL("CREATE INDEX copies_book ON copies(book_id)")
        db.execSQL("CREATE INDEX copies_inventory ON copies(inventory)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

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
            put("updated", saved.updated); put("deleted", if (saved.deleted) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return saved
    }

    fun save(copy: Copy): Copy {
        val saved = copy.copy(updated = System.currentTimeMillis())
        writableDatabase.insertWithOnConflict("copies", null, ContentValues().apply {
            put("id", saved.id); put("book_id", saved.bookId); put("inventory", saved.inventory.trim())
            put("shelf", saved.shelf.trim()); put("notes", saved.notes); put("updated", saved.updated)
            put("deleted", if (saved.deleted) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return saved
    }

    /** Toglie il libro e tutte le sue copie (restano segnati come cancellati). */
    fun delete(book: Book) = transaction {
        save(book.copy(deleted = true))
        copiesOf(book.id).forEach { save(it.copy(deleted = true)) }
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
