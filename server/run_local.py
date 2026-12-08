"""Il sito sul PC, per provarlo: http://127.0.0.1:5060 (i dati in server/data)."""

from biblioteca_server.web import create_app

if __name__ == "__main__":
    create_app().run(host="127.0.0.1", port=5060, debug=True)
