"""Il catalogo comune della Biblioteca sul NAS: i telefoni ci sincronizzano libri e copie."""

from __future__ import annotations

import os
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def data_dir() -> Path:
    return Path(os.environ.get("BIBLIOTECA_DATA", ROOT / "data"))


def site() -> str:
    """L'indirizzo pubblico (Tailscale Funnel) da dare ai telefoni, anche se la pagina è aperta dalla rete di casa."""
    return os.environ.get("BIBLIOTECA_SITE", "").rstrip("/")
