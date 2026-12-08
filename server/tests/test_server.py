"""Il catalogo comune: sincronizzazione, telefoni, password e CSV."""

from __future__ import annotations

import re

import pytest

from biblioteca_server.store import Invalid, Store
from biblioteca_server.web import create_app, key_hash


def book(ident, updated, **fields):
    return {"id": ident, "updated": updated, "deleted": False, **fields}


def copy(ident, book_id, updated, **fields):
    return {"id": ident, "book_id": book_id, "updated": updated, "deleted": False, **fields}


@pytest.fixture
def store(tmp_path):
    return Store(tmp_path / "db.sqlite3")


# ---------- sincronizzazione ----------

def test_first_sync_returns_everything_with_cursor(store):
    out = store.sync("a", 0, [book("b1", 10, title="Il nome della rosa", isbn="9788845292613")],
                     [copy("c1", "b1", 10, inventory="1")])
    assert out["cursor"] == 2
    assert [b["id"] for b in out["books"]] == ["b1"]
    assert out["books"][0]["title"] == "Il nome della rosa"
    assert out["copies"][0]["inventory"] == "1"
    # la volta dopo, niente di nuovo
    again = store.sync("a", out["cursor"], [], [])
    assert again["books"] == [] and again["copies"] == [] and again["cursor"] == 2


def test_newest_wins_and_loser_gets_winner_back(store):
    store.sync("a", 0, [book("b1", 20, title="Nuovo")], [])
    out = store.sync("b", 1, [book("b1", 10, title="Vecchio")], [])
    assert store.books()[0]["title"] == "Nuovo"
    # chi ha mandato la versione vecchia riceve quella che vince, anche se l'aveva già vista
    assert [b["title"] for b in out["books"]] == ["Nuovo"]
    store.sync("b", 1, [book("b1", 30, title="Più nuovo")], [])
    assert store.books()[0]["title"] == "Più nuovo"


def test_other_phone_receives_changes_after_its_cursor(store):
    first = store.sync("a", 0, [book("b1", 10, title="Uno")], [])
    store.sync("b", 0, [book("b2", 11, title="Due")], [])
    out = store.sync("a", first["cursor"], [], [])
    assert [b["id"] for b in out["books"]] == ["b2"]


def test_same_isbn_from_two_phones_is_merged(store):
    store.sync("a", 0, [book("b1", 10, isbn="9788804668237", title="Uno, nessuno e centomila")],
               [copy("c1", "b1", 10, inventory="1")])
    out = store.sync("b", 0, [book("b2", 12, isbn="9788804668237", title="Altro titolo", publisher="Mondadori")],
                     [copy("c2", "b2", 12, inventory="5001", shelf="B3")])
    books = store.books()
    assert [b["id"] for b in books] == ["b1"]
    # il titolo che c'era resta, i vuoti si riempiono
    assert books[0]["title"] == "Uno, nessuno e centomila" and books[0]["publisher"] == "Mondadori"
    copies = {c["id"]: c for c in store.copies()}
    assert copies["c2"]["book_id"] == "b1"
    # il telefono b riceve il suo libro cancellato e la copia spostata
    sent = {b["id"]: b for b in out["books"]}
    assert sent["b2"]["deleted"] is True
    assert {c["id"]: c["book_id"] for c in out["copies"]}["c2"] == "b1"
    # e la cancellazione vince sulla sua versione locale
    assert sent["b2"]["updated"] > 12


def test_copy_sent_later_for_merged_book_follows_it(store):
    store.sync("a", 0, [book("b1", 10, isbn="9788804668237", title="Uno")], [])
    store.sync("b", 0, [book("b2", 12, isbn="9788804668237", title="Uno")], [])
    store.sync("b", 0, [], [copy("c9", "b2", 13, inventory="7")])
    assert {c["id"]: c["book_id"] for c in store.copies()}["c9"] == "b1"


def test_merged_book_edited_again_stays_merged(store):
    store.sync("a", 0, [book("b1", 10, isbn="9788804668237", title="Uno")], [])
    store.sync("b", 0, [book("b2", 12, isbn="9788804668237", title="Uno")], [])
    store.sync("b", 0, [book("b2", 99_999_999_999_999, isbn="9788804668237", title="Uno", year="1926")], [])
    assert [b["id"] for b in store.books()] == ["b1"]
    assert store.books()[0]["year"] == "1926"


def test_deleted_book_is_not_merged(store):
    store.sync("a", 0, [book("b1", 10, isbn="9788804668237", title="Uno")], [])
    store.sync("b", 0, [{**book("b2", 12, isbn="9788804668237"), "deleted": True}], [])
    assert len(store.books()) == 1


def test_clashes_list_duplicate_inventory(store):
    store.sync("a", 0, [book("b1", 10, title="Uno"), book("b2", 10, title="Due")],
               [copy("c1", "b1", 10, inventory="12"), copy("c2", "b2", 10, inventory="12"),
                copy("c3", "b2", 10, inventory="2")])
    assert store.clashes() == ["12"]


def test_invalid_rows_write_nothing(store):
    with pytest.raises(Invalid):
        store.sync("a", 0, [book("b1", 10, title="Uno"), {"id": "", "updated": 1}], [])
    with pytest.raises(Invalid):
        store.sync("a", 0, [book("b1", 10, title=5)], [])
    with pytest.raises(Invalid):
        store.sync("a", 0, [], [copy("c1", "", 10)])
    assert store.books() == []


# ---------- sito e API ----------

@pytest.fixture
def app(tmp_path):
    app = create_app(tmp_path)
    app.config.update(TESTING=True)
    return app


@pytest.fixture
def client(app):
    return app.test_client()


def csrf(client, path):
    html = client.get(path).get_data(as_text=True)
    return re.search(r'name="csrf" value="([0-9a-f]+)"', html).group(1)


def setup_password(client, password="segreta123"):
    token = csrf(client, "/setup")
    return client.post("/setup", data={"csrf": token, "password": password, "again": password})


def add_device(client, name="Telefono di Anna"):
    token = csrf(client, "/telefoni")
    html = client.post("/telefoni", data={"csrf": token, "name": name}).get_data(as_text=True)
    return re.search(r"Chiave: <code>([^<]+)</code>", html).group(1)


def test_setup_then_login(client):
    assert client.get("/").headers["Location"].endswith("/setup")
    assert setup_password(client, "corta").status_code == 200
    assert setup_password(client).status_code == 302
    assert client.get("/").status_code == 200
    client.post("/logout", data={"csrf": csrf(client, "/")})
    assert client.get("/").status_code == 302
    token = csrf(client, "/login")
    assert "sbagliata" in client.post("/login", data={"csrf": token, "password": "no"}).get_data(as_text=True)
    assert client.post("/login", data={"csrf": token, "password": "segreta123"}).status_code == 302


def test_form_without_csrf_is_refused(client):
    setup_password(client)
    html = client.post("/telefoni", data={"name": "X"}).get_data(as_text=True)
    assert "scaduta" in html


def test_device_key_and_sync(client, app):
    setup_password(client)
    key = add_device(client)
    api = app.test_client()
    assert api.post("/api/sync", json={}).status_code == 401
    assert api.post("/api/sync", json={}, headers={"Authorization": "Bearer sbagliata"}).status_code == 401
    auth = {"Authorization": f"Bearer {key}"}
    assert api.get("/api/hello", headers=auth).get_json()["name"] == "Telefono di Anna"
    out = api.post("/api/sync", headers=auth, json={
        "since": 0, "books": [book("b1", 10, title="Il Gattopardo", isbn="9788807900068")],
        "copies": [copy("c1", "b1", 10, inventory="1", shelf="A1")]}).get_json()
    assert out["cursor"] == 2 and out["name"] == "Telefono di Anna"
    assert api.post("/api/sync", headers=auth, json={"books": [{"id": 3}]}).status_code == 400
    assert api.post("/api/sync", headers=auth, data="x").status_code == 400
    page = client.get("/?q=gattopardo").get_data(as_text=True)
    assert "Il Gattopardo" in page and "Inv. 1" in page
    assert "Il Gattopardo" not in client.get("/?q=rosa").get_data(as_text=True)
    # il telefono tolto non sincronizza più
    store = app.extensions["store"]
    ident = store.device_by_key(key_hash(key))["id"]
    client.post(f"/telefoni/{ident}/togli", data={"csrf": csrf(client, "/telefoni")})
    assert api.post("/api/sync", headers=auth, json={}).status_code == 401


def test_link_uses_public_site(client, monkeypatch):
    monkeypatch.setenv("BIBLIOTECA_SITE", "https://nas.example:10000/")
    setup_password(client)
    token = csrf(client, "/telefoni")
    html = client.post("/telefoni", data={"csrf": token, "name": "Uno"}).get_data(as_text=True)
    assert "biblioteca://collega?server=https%3A%2F%2Fnas.example%3A10000&amp;chiave=" in html
    assert "<svg" in html


def test_csv_like_the_app(client, app):
    setup_password(client)
    app.extensions["store"].sync("a", 0, [book("b1", 10, title="Il Gattopardo", isbn="9788807900068"),
                                          book("b2", 10, title="Abc; con punto e virgola")],
                                 [copy("c1", "b1", 10, inventory="2"), copy("c0", "b1", 10, inventory="1")])
    response = client.get("/catalogo.csv")
    text = response.get_data(as_text=True)
    assert text.startswith("﻿Inventario;Collocazione;ISBN;Titolo")
    lines = text.split("\r\n")
    # in ordine di titolo, le copie in ordine di inventario; l'ISBN come ="…" resta testo per Excel (virgolette
    # raddoppiate come in Csv.kt)
    assert lines[1].startswith(';;;"Abc; con punto e virgola"')
    assert lines[2].startswith('1;;"=""9788807900068""";Il Gattopardo')
    assert lines[3].startswith("2;")
