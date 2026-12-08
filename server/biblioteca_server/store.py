"""Il catalogo comune sul NAS (SQLite): libri, copie, telefoni collegati e impostazioni.

La sincronizzazione con i telefoni (`Store.sync`):

- ogni scheda (libro o copia) ha un identificativo unico, `updated` (millisecondi, dato dal telefono che l'ha
  cambiata) e `deleted` (niente si cancella davvero). Fra due versioni della stessa scheda vince quella con `updated`
  più grande;
- ogni scheda scritta qui prende un numero progressivo `seq`: il telefono si ricorda l'ultimo che ha visto (il
  «cursore») e la volta dopo riceve solo le schede con `seq` più grande;
- un libro nuovo con lo stesso ISBN di uno che c'è già (catalogato su due telefoni prima di collegarli) non si doppia:
  si uniscono (i campi vuoti del libro che c'era si riempiono con quelli del nuovo), il nuovo diventa cancellato con
  `merged_into` e le sue copie passano al libro che c'era. I telefoni lo ricevono come una modifica qualsiasi.
"""

from __future__ import annotations

import sqlite3
import threading
import time
from pathlib import Path

BOOK_FIELDS = ("isbn", "title", "authors", "publisher", "year", "pages", "language", "subjects", "description",
               "cover", "notes", "source")
COPY_FIELDS = ("book_id", "inventory", "shelf", "notes")
# lunghezze massime: una trama lunga, il resto corto
MAX_ID = 64
MAX_TEXT = 20_000
MAX_FIELD = 2_000
# quante schede al massimo in una sincronizzazione (il telefono manda il resto la volta dopo)
MAX_BATCH = 5_000

SCHEMA = """
CREATE TABLE IF NOT EXISTS books (
    id TEXT PRIMARY KEY, isbn TEXT NOT NULL DEFAULT '', title TEXT NOT NULL DEFAULT '',
    authors TEXT NOT NULL DEFAULT '', publisher TEXT NOT NULL DEFAULT '', year TEXT NOT NULL DEFAULT '',
    pages TEXT NOT NULL DEFAULT '', language TEXT NOT NULL DEFAULT '', subjects TEXT NOT NULL DEFAULT '',
    description TEXT NOT NULL DEFAULT '', cover TEXT NOT NULL DEFAULT '', notes TEXT NOT NULL DEFAULT '',
    source TEXT NOT NULL DEFAULT '', updated INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0,
    merged_into TEXT NOT NULL DEFAULT '', seq INTEGER NOT NULL DEFAULT 0, device TEXT NOT NULL DEFAULT '');
CREATE TABLE IF NOT EXISTS copies (
    id TEXT PRIMARY KEY, book_id TEXT NOT NULL, inventory TEXT NOT NULL DEFAULT '', shelf TEXT NOT NULL DEFAULT '',
    notes TEXT NOT NULL DEFAULT '', updated INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0,
    seq INTEGER NOT NULL DEFAULT 0, device TEXT NOT NULL DEFAULT '');
CREATE INDEX IF NOT EXISTS books_seq ON books(seq);
CREATE INDEX IF NOT EXISTS books_isbn ON books(isbn);
CREATE INDEX IF NOT EXISTS copies_seq ON copies(seq);
CREATE INDEX IF NOT EXISTS copies_book ON copies(book_id);
CREATE TABLE IF NOT EXISTS devices (
    id TEXT PRIMARY KEY, name TEXT NOT NULL, key_hash TEXT NOT NULL UNIQUE, created INTEGER NOT NULL,
    seen INTEGER NOT NULL DEFAULT 0, synced INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL);
"""


def now_ms() -> int:
    return int(time.time() * 1000)


class Invalid(ValueError):
    """Una scheda mandata dal telefono che non va bene (manca l'id, un campo non è testo…)."""


def _text(value: object, name: str, limit: int) -> str:
    if value is None:
        return ""
    if not isinstance(value, str):
        raise Invalid(name)
    return value[:limit]


def _clean(row: object, fields: tuple[str, ...]) -> dict:
    if not isinstance(row, dict):
        raise Invalid("scheda")
    ident = row.get("id")
    if not isinstance(ident, str) or not ident or len(ident) > MAX_ID:
        raise Invalid("id")
    updated = row.get("updated")
    if not isinstance(updated, int) or isinstance(updated, bool) or updated < 0:
        raise Invalid("updated")
    deleted = row.get("deleted", False)
    if not isinstance(deleted, bool):
        raise Invalid("deleted")
    out = {"id": ident, "updated": updated, "deleted": deleted}
    for name in fields:
        if name == "description":
            out[name] = _text(row.get(name), name, MAX_TEXT)
        else:
            out[name] = _text(row.get(name), name, MAX_FIELD).strip()
    if "book_id" in fields and (not out["book_id"] or len(out["book_id"]) > MAX_ID):
        raise Invalid("book_id")
    return out


class Store:
    def __init__(self, path: Path):
        path.parent.mkdir(parents=True, exist_ok=True)
        self._db = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self._db.row_factory = sqlite3.Row
        self._db.execute("PRAGMA journal_mode=WAL")
        self._db.executescript(SCHEMA)
        # una scrittura per volta: gunicorn ha più thread
        self._lock = threading.RLock()

    # ---------- impostazioni ----------

    def get(self, key: str, default: str = "") -> str:
        row = self._db.execute("SELECT value FROM meta WHERE key = ?", (key,)).fetchone()
        return row["value"] if row else default

    def put(self, key: str, value: str) -> None:
        with self._lock:
            self._db.execute("INSERT INTO meta(key, value) VALUES(?, ?) ON CONFLICT(key) DO UPDATE SET value = ?",
                             (key, value, value))

    # ---------- telefoni ----------

    def add_device(self, ident: str, name: str, key_hash: str) -> None:
        with self._lock:
            self._db.execute("INSERT INTO devices(id, name, key_hash, created) VALUES(?, ?, ?, ?)",
                             (ident, name, key_hash, now_ms()))

    def devices(self) -> list[dict]:
        return [dict(r) for r in self._db.execute("SELECT * FROM devices ORDER BY created")]

    def device_by_key(self, key_hash: str) -> dict | None:
        row = self._db.execute("SELECT * FROM devices WHERE key_hash = ?", (key_hash,)).fetchone()
        return dict(row) if row else None

    def remove_device(self, ident: str) -> bool:
        with self._lock:
            return self._db.execute("DELETE FROM devices WHERE id = ?", (ident,)).rowcount > 0

    def device_seen(self, ident: str, synced: bool = False) -> None:
        with self._lock:
            now = now_ms()
            if synced:
                self._db.execute("UPDATE devices SET seen = ?, synced = ? WHERE id = ?", (now, now, ident))
            else:
                self._db.execute("UPDATE devices SET seen = ? WHERE id = ?", (now, ident))

    # ---------- catalogo ----------

    def books(self) -> list[dict]:
        return [dict(r) for r in self._db.execute("SELECT * FROM books WHERE deleted = 0")]

    def copies(self) -> list[dict]:
        return [dict(r) for r in self._db.execute("SELECT * FROM copies WHERE deleted = 0")]

    def counts(self) -> dict:
        books = self._db.execute("SELECT COUNT(*) FROM books WHERE deleted = 0").fetchone()[0]
        copies = self._db.execute("SELECT COUNT(*) FROM copies WHERE deleted = 0").fetchone()[0]
        return {"books": books, "copies": copies}

    def cursor(self) -> int:
        return int(self.get("seq", "0"))

    def clashes(self) -> list[str]:
        """I numeri di inventario usati da più di una copia (due telefoni senza rete hanno dato lo stesso numero)."""
        rows = self._db.execute(
            "SELECT inventory FROM copies WHERE deleted = 0 AND inventory != '' GROUP BY inventory HAVING COUNT(*) > 1")
        return sorted((r["inventory"] for r in rows), key=lambda v: (not v.isdigit(), int(v) if v.isdigit() else 0, v))

    # ---------- sincronizzazione ----------

    def _next_seq(self) -> int:
        seq = self.cursor() + 1
        self._db.execute("INSERT INTO meta(key, value) VALUES('seq', ?) ON CONFLICT(key) DO UPDATE SET value = ?",
                         (str(seq), str(seq)))
        return seq

    def _book(self, ident: str) -> dict | None:
        row = self._db.execute("SELECT * FROM books WHERE id = ?", (ident,)).fetchone()
        return dict(row) if row else None

    def _copy(self, ident: str) -> dict | None:
        row = self._db.execute("SELECT * FROM copies WHERE id = ?", (ident,)).fetchone()
        return dict(row) if row else None

    def _write_book(self, book: dict, device: str) -> None:
        values = {name: book.get(name, "") for name in BOOK_FIELDS}
        self._db.execute(
            f"INSERT OR REPLACE INTO books(id, {', '.join(BOOK_FIELDS)}, updated, deleted, merged_into, seq, device) "
            f"VALUES(?, {', '.join('?' * len(BOOK_FIELDS))}, ?, ?, ?, ?, ?)",
            (book["id"], *values.values(), book["updated"], 1 if book["deleted"] else 0,
             book.get("merged_into", ""), self._next_seq(), device))

    def _write_copy(self, copy: dict, device: str) -> None:
        values = {name: copy.get(name, "") for name in COPY_FIELDS}
        self._db.execute(
            f"INSERT OR REPLACE INTO copies(id, {', '.join(COPY_FIELDS)}, updated, deleted, seq, device) "
            f"VALUES(?, {', '.join('?' * len(COPY_FIELDS))}, ?, ?, ?, ?)",
            (copy["id"], *values.values(), copy["updated"], 1 if copy["deleted"] else 0, self._next_seq(), device))

    def _same_isbn(self, isbn: str, ident: str) -> dict | None:
        row = self._db.execute("SELECT * FROM books WHERE isbn = ? AND deleted = 0 AND id != ? ORDER BY seq LIMIT 1",
                               (isbn, ident)).fetchone()
        return dict(row) if row else None

    def _target(self, book_id: str) -> str:
        """Il libro a cui va davvero una copia: se il suo è stato unito a un altro, quell'altro (anche a catena)."""
        seen = set()
        while book_id not in seen:
            seen.add(book_id)
            book = self._book(book_id)
            if not book or not book["merged_into"]:
                break
            book_id = book["merged_into"]
        return book_id

    def sync(self, device: str, since: int, books: list, copies: list) -> dict:
        """
        Mette nel catalogo le schede mandate dal telefono e restituisce quelle cambiate dopo [since], più la versione
        che vince di quelle mandate e scartate perché più vecchie. Invalid se una scheda non va: non si scrive niente.
        """
        if not isinstance(books, list) or not isinstance(copies, list) or len(books) + len(copies) > MAX_BATCH:
            raise Invalid("schede")
        if not isinstance(since, int) or isinstance(since, bool) or since < 0:
            raise Invalid("since")
        clean_books = [_clean(b, BOOK_FIELDS) for b in books]
        clean_copies = [_clean(c, COPY_FIELDS) for c in copies]
        resend_books: set[str] = set()
        resend_copies: set[str] = set()
        with self._lock:
            self._db.execute("BEGIN IMMEDIATE")
            try:
                for book in clean_books:
                    current = self._book(book["id"])
                    if current is not None and current["updated"] >= book["updated"]:
                        resend_books.add(book["id"])
                        continue
                    twin = None
                    if current is None and not book["deleted"] and book["isbn"]:
                        twin = self._same_isbn(book["isbn"], book["id"])
                    if twin is not None:
                        self._merge(book, twin, device)
                        continue
                    if current is not None and current["merged_into"]:
                        # già unito a un altro: resta cancellato, si riempiono solo i vuoti di quello vero
                        target = self._book(self._target(book["id"]))
                        if target is not None and not target["deleted"]:
                            self._fill(target, book, device)
                        resend_books.add(book["id"])
                        continue
                    self._write_book(book, device)
                for copy in clean_copies:
                    target = self._target(copy["book_id"])
                    if target != copy["book_id"]:
                        copy = {**copy, "book_id": target, "updated": max(now_ms(), copy["updated"] + 1)}
                    current = self._copy(copy["id"])
                    if current is not None and current["updated"] >= copy["updated"]:
                        resend_copies.add(copy["id"])
                        continue
                    self._write_copy(copy, device)
                self._db.execute("COMMIT")
            except BaseException:
                self._db.execute("ROLLBACK")
                raise
            cursor = self.cursor()
            out_books = {r["id"]: dict(r) for r in self._db.execute("SELECT * FROM books WHERE seq > ?", (since,))}
            out_copies = {r["id"]: dict(r) for r in self._db.execute("SELECT * FROM copies WHERE seq > ?", (since,))}
            for ident in resend_books - out_books.keys():
                out_books[ident] = self._book(ident)
            for ident in resend_copies - out_copies.keys():
                out_copies[ident] = self._copy(ident)
        return {
            "cursor": cursor,
            "books": [public_book(b) for b in out_books.values() if b],
            "copies": [public_copy(c) for c in out_copies.values() if c],
            "clashes": self.clashes(),
        }

    def _fill(self, target: dict, extra: dict, device: str) -> None:
        """Riempie i campi vuoti di [target] con quelli di [extra]; lo riscrive solo se è cambiato qualcosa."""
        merged = dict(target)
        changed = False
        for name in BOOK_FIELDS:
            if not merged[name] and extra.get(name):
                merged[name] = extra[name]
                changed = True
        if changed:
            merged["updated"] = max(now_ms(), target["updated"] + 1)
            merged["deleted"] = bool(merged["deleted"])
            self._write_book(merged, device)

    def _merge(self, book: dict, twin: dict, device: str) -> None:
        """[book] è arrivato ora con lo stesso ISBN di [twin]: si unisce a lui e resta cancellato."""
        self._fill(twin, book, device)
        gone = {**book, "deleted": True, "merged_into": twin["id"], "updated": max(now_ms(), book["updated"] + 1)}
        self._write_book(gone, device)
        # le copie che erano già qui (mandate prima) passano al libro che resta
        for row in self._db.execute("SELECT * FROM copies WHERE book_id = ?", (book["id"],)).fetchall():
            moved = {**dict(row), "book_id": twin["id"], "deleted": bool(row["deleted"]),
                     "updated": max(now_ms(), row["updated"] + 1)}
            self._write_copy(moved, device)


def public_book(row: dict) -> dict:
    out = {"id": row["id"], "updated": row["updated"], "deleted": bool(row["deleted"])}
    out.update({name: row[name] for name in BOOK_FIELDS})
    return out


def public_copy(row: dict) -> dict:
    out = {"id": row["id"], "updated": row["updated"], "deleted": bool(row["deleted"])}
    out.update({name: row[name] for name in COPY_FIELDS})
    return out
