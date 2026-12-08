"""Il sito del catalogo comune: password, catalogo con la ricerca, CSV per Excel, telefoni collegati e l'API di
sincronizzazione per l'app (`POST /api/sync`, con la chiave del telefono in `Authorization: Bearer`)."""

from __future__ import annotations

import hashlib
import secrets
import threading
import time
import unicodedata
from datetime import datetime
from functools import wraps
from pathlib import Path
from urllib.parse import urlencode

from flask import Flask, Response, g, jsonify, redirect, render_template, request, session, url_for
from werkzeug.security import check_password_hash, generate_password_hash

from . import data_dir, qr, site
from .store import Invalid, Store

MIN_PASSWORD = 8
MAX_FAILURES = 5
LOCK_SECONDS = 15 * 60
NAME_MAX = 40
# chi inoltra le richieste mettendo l'IP vero in X-Forwarded-For: Tailscale sul NAS (rete di Container Station)
TRUSTED_PROXIES = {"10.0.3.1"}
# il collegamento che apre l'app Android e le dà indirizzo e chiave (MenuActivity)
APP_LINK = "biblioteca://collega"
# le colonne del CSV, come quelle dell'app (Transfer.kt): il file si importa anche sul telefono
CSV_COLUMNS = ("Inventario", "Collocazione", "ISBN", "Titolo", "Autori", "Editore", "Anno", "Pagine", "Lingua",
               "Genere", "Note copia", "Note libro", "Trama", "Copertina", "ID libro", "ID copia")
ARTICLES = ("il ", "lo ", "la ", "i ", "gli ", "le ", "un ", "uno ", "una ", "l'", "un'", "the ")


class LoginGuard:
    """Dopo troppe password sbagliate dallo stesso indirizzo, blocca per un po'. In memoria: un solo processo."""

    def __init__(self):
        self._failures: dict[str, tuple[int, float]] = {}
        self._lock = threading.Lock()

    def locked(self, ip: str) -> bool:
        count, since = self._failures.get(ip, (0, 0.0))
        return count >= MAX_FAILURES and time.time() - since < LOCK_SECONDS

    def failed(self, ip: str) -> None:
        with self._lock:
            count, since = self._failures.get(ip, (0, 0.0))
            if time.time() - since >= LOCK_SECONDS:
                count = 0
            self._failures[ip] = (count + 1, time.time())

    def reset(self, ip: str) -> None:
        self._failures.pop(ip, None)


def norm(text: str) -> str:
    """Senza accenti e maiuscole, come Text.norm nell'app."""
    decomposed = unicodedata.normalize("NFD", text)
    return "".join(c for c in decomposed if unicodedata.category(c) != "Mn").lower()


def sort_key(title: str) -> str:
    """«Il nome della rosa» va sotto la N, come nell'app."""
    t = norm(title).strip()
    for article in ARTICLES:
        if t.startswith(article) and len(t) > len(article):
            return t[len(article):].lstrip()
    return t


def inventory_key(value: str) -> tuple:
    """Prima i numeri (per valore), poi il resto in ordine alfabetico, come Inventory.order nell'app."""
    v = value.strip()
    return (0, int(v), "") if v.isdigit() else (1, 0, v.lower())


def key_hash(key: str) -> str:
    return hashlib.sha256(key.encode()).hexdigest()


def csv_text(rows: list[list[str]]) -> str:
    """Il CSV per l'Excel italiano: punto e virgola e BOM davanti (Csv.kt nell'app)."""
    def quote(field: str) -> str:
        needs = any(c in field for c in ';"\n\r') or field.startswith(" ") or field.endswith(" ")
        return '"' + field.replace('"', '""') + '"' if needs else field
    return "﻿" + "".join(";".join(quote(f) for f in row) + "\r\n" for row in rows)


def catalog(store: Store) -> list[dict]:
    """I libri in ordine di titolo, ognuno con le sue copie in ordine di inventario."""
    copies: dict[str, list[dict]] = {}
    for c in store.copies():
        copies.setdefault(c["book_id"], []).append(c)
    out = []
    for b in store.books():
        mine = sorted(copies.get(b["id"], []), key=lambda c: inventory_key(c["inventory"]))
        haystack = norm(" ".join([b["title"], b["authors"], b["publisher"], b["isbn"], b["year"], b["subjects"],
                                  b["notes"]] + [c["inventory"] + " " + c["shelf"] for c in mine]))
        out.append({**b, "copies": mine, "haystack": haystack})
    out.sort(key=lambda b: sort_key(b["title"] or "~" + b["isbn"]))
    return out


def create_app(data: Path | None = None) -> Flask:
    data = data or data_dir()
    store = Store(data / "biblioteca.sqlite3")
    app = Flask(__name__)
    secret = store.get("secret")
    if not secret:
        secret = secrets.token_hex(32)
        store.put("secret", secret)
    app.secret_key = secret
    app.config.update(SESSION_COOKIE_SAMESITE="Lax", SESSION_COOKIE_HTTPONLY=True,
                      PERMANENT_SESSION_LIFETIME=365 * 24 * 3600, MAX_CONTENT_LENGTH=32 * 1024 * 1024)
    app.extensions["store"] = store
    guard = LoginGuard()

    def client_ip() -> str:
        if request.remote_addr in TRUSTED_PROXIES:
            forwarded = request.headers.get("X-Forwarded-For", "").split(",")[0].strip()
            if forwarded:
                return forwarded
        return request.remote_addr or ""

    def login_required(view):
        @wraps(view)
        def wrapper(*args, **kwargs):
            if not store.get("password"):
                return redirect(url_for("setup"))
            if not session.get("in"):
                return redirect(url_for("login"))
            return view(*args, **kwargs)
        return wrapper

    def csrf_ok() -> bool:
        token = session.get("csrf")
        return bool(token) and secrets.compare_digest(token, request.form.get("csrf", ""))

    @app.context_processor
    def common():
        if "csrf" not in session:
            session["csrf"] = secrets.token_hex(16)
        return {"csrf": session["csrf"]}

    def device_required(view):
        @wraps(view)
        def wrapper(*args, **kwargs):
            header = request.headers.get("Authorization", "")
            if not header.startswith("Bearer "):
                return jsonify(error="chiave mancante"), 401
            device = store.device_by_key(key_hash(header[7:].strip()))
            if device is None:
                return jsonify(error="telefono non collegato"), 401
            g.device = device
            return view(*args, **kwargs)
        return wrapper

    # ---------- accesso ----------

    @app.route("/setup", methods=["GET", "POST"])
    def setup():
        if store.get("password"):
            return redirect(url_for("index"))
        error = None
        if request.method == "POST":
            password = request.form.get("password", "")
            if not csrf_ok():
                error = "La pagina era scaduta: riprova."
            elif len(password) < MIN_PASSWORD:
                error = f"Almeno {MIN_PASSWORD} caratteri."
            elif password != request.form.get("again", ""):
                error = "Le due password non sono uguali."
            else:
                store.put("password", generate_password_hash(password))
                session.permanent = True
                session["in"] = True
                return redirect(url_for("index"))
        return render_template("setup.html", error=error, min=MIN_PASSWORD)

    @app.route("/login", methods=["GET", "POST"])
    def login():
        if not store.get("password"):
            return redirect(url_for("setup"))
        error = None
        if request.method == "POST":
            ip = client_ip()
            if guard.locked(ip):
                error = "Troppe password sbagliate: riprova fra un quarto d'ora."
            elif not csrf_ok():
                error = "La pagina era scaduta: riprova."
            elif check_password_hash(store.get("password"), request.form.get("password", "")):
                guard.reset(ip)
                session.permanent = True
                session["in"] = True
                return redirect(url_for("index"))
            else:
                guard.failed(ip)
                error = "Password sbagliata."
        return render_template("login.html", error=error)

    @app.post("/logout")
    def logout():
        if csrf_ok():
            session.clear()
        return redirect(url_for("login"))

    # ---------- catalogo ----------

    @app.get("/")
    @login_required
    def index():
        books = catalog(store)
        q = request.args.get("q", "").strip()
        words = [w for w in norm(q).split() if w]
        shown = [b for b in books if all(w in b["haystack"] for w in words)] if words else books
        return render_template("catalog.html", books=shown, total=len(books), counts=store.counts(), q=q,
                               clashes=store.clashes(), devices=store.devices())

    @app.get("/catalogo.csv")
    @login_required
    def export():
        rows = [list(CSV_COLUMNS)]
        for b in catalog(store):
            base = ["", "", f'="{b["isbn"]}"' if b["isbn"] else "", b["title"], b["authors"], b["publisher"], b["year"],
                    b["pages"], b["language"], b["subjects"], "", b["notes"], b["description"], b["cover"], b["id"], ""]
            if not b["copies"]:
                rows.append(base)
            for c in b["copies"]:
                row = list(base)
                row[0], row[1], row[10], row[15] = c["inventory"], c["shelf"], c["notes"], c["id"]
                rows.append(row)
        name = f"biblioteca-{datetime.now():%Y-%m-%d}.csv"
        return Response(csv_text(rows), mimetype="text/csv; charset=utf-8",
                        headers={"Content-Disposition": f'attachment; filename="{name}"'})

    # ---------- telefoni ----------

    def link_for(name: str, key: str) -> str:
        return APP_LINK + "?" + urlencode({"server": site() or request.url_root.rstrip("/"), "chiave": key, "nome": name})

    @app.route("/telefoni", methods=["GET", "POST"])
    @login_required
    def devices():
        added = None
        error = None
        if request.method == "POST":
            name = " ".join(request.form.get("name", "").split())[:NAME_MAX]
            if not csrf_ok():
                error = "La pagina era scaduta: riprova."
            elif not name:
                error = "Scrivi un nome per il telefono (per esempio «Telefono di Anna»)."
            else:
                key = secrets.token_urlsafe(24)
                store.add_device(secrets.token_hex(4), name, key_hash(key))
                link = link_for(name, key)
                added = {"name": name, "key": key, "link": link, "qr": qr.svg(link),
                         "server": site() or request.url_root.rstrip("/")}
        return render_template("devices.html", devices=store.devices(), added=added, error=error)

    @app.post("/telefoni/<ident>/togli")
    @login_required
    def remove_device(ident: str):
        if csrf_ok():
            store.remove_device(ident)
        return redirect(url_for("devices"))

    @app.template_filter("when")
    def when(ms: int) -> str:
        if not ms:
            return "mai"
        return datetime.fromtimestamp(ms / 1000).strftime("%d/%m/%Y %H:%M")

    # ---------- API per l'app ----------

    @app.get("/api/hello")
    @device_required
    def hello():
        store.device_seen(g.device["id"])
        return jsonify(name=g.device["name"], **store.counts())

    @app.post("/api/sync")
    @device_required
    def sync():
        body = request.get_json(silent=True)
        if not isinstance(body, dict):
            return jsonify(error="serve un JSON"), 400
        try:
            result = store.sync(g.device["id"], body.get("since", 0), body.get("books", []), body.get("copies", []))
        except Invalid as e:
            return jsonify(error=f"scheda non valida: {e}"), 400
        store.device_seen(g.device["id"], synced=True)
        return jsonify(name=g.device["name"], **result)

    @app.get("/salute")
    def health():
        return jsonify(ok=True)

    return app
