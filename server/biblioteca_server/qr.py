"""Il QR code del collegamento di un telefono, disegnato in SVG senza librerie esterne: lo stesso codice di Casa
(casa/qr.py), cioè la parte QR di TaskPing (byte, correzione M, versioni 1-10, fino a circa 200 caratteri)."""

from __future__ import annotations

from markupsafe import Markup

# ---------- QR (byte, correzione M, versioni 1-10) ----------
# versione -> (codici di correzione per blocco, [(blocchi, dati per blocco), …])
_QR_BLOCKS = {1: (10, [(1, 16)]), 2: (16, [(1, 28)]), 3: (26, [(1, 44)]), 4: (18, [(2, 32)]), 5: (24, [(2, 43)]),
              6: (16, [(4, 27)]), 7: (18, [(4, 31)]), 8: (22, [(2, 38), (2, 39)]), 9: (22, [(3, 36), (2, 37)]),
              10: (26, [(4, 43), (1, 44)])}
_QR_ALIGN = {2: [6, 18], 3: [6, 22], 4: [6, 26], 5: [6, 30], 6: [6, 34], 7: [6, 22, 38], 8: [6, 24, 42],
             9: [6, 26, 46], 10: [6, 28, 50]}
_QR_MASKS = [lambda r, c: (r + c) % 2 == 0, lambda r, c: r % 2 == 0, lambda r, c: c % 3 == 0,
             lambda r, c: (r + c) % 3 == 0, lambda r, c: (r // 2 + c // 3) % 2 == 0,
             lambda r, c: r * c % 2 + r * c % 3 == 0, lambda r, c: (r * c % 2 + r * c % 3) % 2 == 0,
             lambda r, c: ((r + c) % 2 + r * c % 3) % 2 == 0]

_EXP = [0] * 512
_LOG = [0] * 256
_x = 1
for _i in range(255):
    _EXP[_i] = _x
    _LOG[_x] = _i
    _x <<= 1
    if _x & 0x100:
        _x ^= 0x11D
for _i in range(255, 512):
    _EXP[_i] = _EXP[_i - 255]


def _rs_remainder(data: list[int], count: int) -> list[int]:
    """Codici di correzione Reed-Solomon di un blocco."""
    generator = [1]
    for i in range(count):
        generator = [a ^ (_EXP[_LOG[b] + i] if b else 0) for a, b in zip(generator + [0], [0] + generator)]
    remainder = list(data) + [0] * count
    for i in range(len(data)):
        factor = remainder[i]
        if factor:
            for j, g in enumerate(generator):
                if g:
                    remainder[i + j] ^= _EXP[_LOG[g] + _LOG[factor]]
    return remainder[len(data):]


def _bch(value: int, generator: int, bits: int) -> int:
    rest = value << bits
    while rest.bit_length() > bits:
        rest ^= generator << (rest.bit_length() - generator.bit_length())
    return (value << bits) | rest


def _qr(code: str) -> list[list[bool]] | None:
    data = code.encode("utf-8")
    version = next((v for v, (_, groups) in _QR_BLOCKS.items()
                    if 4 + (8 if v < 10 else 16) + 8 * len(data) <= 8 * sum(n * k for n, k in groups)), None)
    if version is None:
        return None
    ec_count, groups = _QR_BLOCKS[version]
    capacity = sum(n * k for n, k in groups)
    bits = "0100" + format(len(data), "08b" if version < 10 else "016b") + "".join(format(b, "08b") for b in data)
    bits += "0" * min(4, 8 * capacity - len(bits))
    bits += "0" * (-len(bits) % 8)
    words = [int(bits[i:i + 8], 2) for i in range(0, len(bits), 8)]
    words += [0xEC, 0x11] * ((capacity - len(words)) // 2 + 1)
    words = words[:capacity]
    blocks = []
    for n, k in groups:
        for _ in range(n):
            blocks.append(words[:k])
            words = words[k:]
    ecs = [_rs_remainder(b, ec_count) for b in blocks]
    stream = [b[i] for i in range(max(map(len, blocks))) for b in blocks if i < len(b)]
    stream += [e[i] for i in range(ec_count) for e in ecs]

    size = 17 + 4 * version
    grid: list[list[bool | None]] = [[None] * size for _ in range(size)]

    def finder(top: int, left: int) -> None:
        for r in range(-1, 8):
            for c in range(-1, 8):
                if 0 <= top + r < size and 0 <= left + c < size:
                    ring = max(abs(r - 3), abs(c - 3))
                    grid[top + r][left + c] = ring != 2 and ring != 4

    finder(0, 0)
    finder(0, size - 7)
    finder(size - 7, 0)
    for i in range(8, size - 8):
        grid[6][i] = grid[i][6] = i % 2 == 0
    align = _QR_ALIGN.get(version, [])
    for r in align:
        for c in align:
            # non sopra i mirini (gli angoli), sì sopra la linea tratteggiata
            if (r, c) not in ((6, 6), (6, size - 7), (size - 7, 6)):
                for dr in range(-2, 3):
                    for dc in range(-2, 3):
                        grid[r + dr][c + dc] = max(abs(dr), abs(dc)) != 1
    grid[size - 8][8] = True
    # spazi del formato e della versione: riservati ora, scritti dopo la maschera
    # (riga, colonna) del bit 0, 1, … del formato, nelle due copie
    format_cells = [(i, 8) for i in range(6)] + [(7, 8), (8, 8), (8, 7)] + [(8, 14 - i) for i in range(9, 15)]
    format_cells2 = [(8, size - 1 - i) for i in range(8)] + [(size - 15 + i, 8) for i in range(8, 15)]
    version_cells = [(i // 3, size - 11 + i % 3) for i in range(18)] if version >= 7 else []
    for r, c in format_cells + format_cells2:
        grid[r][c] = False
    for r, c in version_cells:
        grid[r][c] = grid[c][r] = False
    reserved = [[cell is not None for cell in row] for row in grid]

    data_bits = "".join(format(w, "08b") for w in stream)
    index = 0
    upward = True
    col = size - 1
    while col > 0:
        if col == 6:
            col -= 1
        for step in range(size):
            row = size - 1 - step if upward else step
            for c in (col, col - 1):
                if not reserved[row][c]:
                    grid[row][c] = index < len(data_bits) and data_bits[index] == "1"
                    index += 1
        upward = not upward
        col -= 2

    def masked(mask: int) -> list[list[bool]]:
        out = [[bool(cell) ^ (not reserved[r][c] and _QR_MASKS[mask](r, c)) for c, cell in enumerate(row)]
               for r, row in enumerate(grid)]
        info = _bch((0b00 << 3) | mask, 0x537, 10) ^ 0x5412
        for i, (r, c) in enumerate(format_cells):
            out[r][c] = bool(info >> i & 1)
        for i, (r, c) in enumerate(format_cells2):
            out[r][c] = bool(info >> i & 1)
        if version >= 7:
            vinfo = _bch(version, 0x1F25, 12)
            for i, (r, c) in enumerate(version_cells):
                out[r][c] = out[c][r] = bool(vinfo >> i & 1)
        return out

    return min((masked(m) for m in range(8)), key=_penalty)


def _penalty(grid: list[list[bool]]) -> int:
    """Punteggio dello standard: si sceglie la maschera con meno file uguali, blocchi e motivi simili ai mirini."""
    size = len(grid)
    score = 0
    lines = grid + [list(col) for col in zip(*grid)]
    for line in lines:
        run = 1
        for a, b in zip(line, line[1:]):
            if a == b:
                run += 1
            else:
                score += run - 2 if run >= 5 else 0
                run = 1
        score += run - 2 if run >= 5 else 0
        text = "".join("1" if x else "0" for x in line)
        score += 40 * (text.count("10111010000") + text.count("00001011101"))
    for r in range(size - 1):
        for c in range(size - 1):
            if grid[r][c] == grid[r][c + 1] == grid[r + 1][c] == grid[r + 1][c + 1]:
                score += 3
    dark = sum(map(sum, grid))
    score += abs(dark * 20 // (size * size) - 10) * 10
    return score


def modules(text: str) -> list[list[bool]] | None:
    """La griglia del QR (True = nero), senza margine; None se il testo è troppo lungo. L'app la disegna da sé."""
    return _qr(text)


def svg(text: str) -> Markup | None:
    """Il QR del testo in SVG, nero su bianco col margine bianco che i lettori vogliono intorno; None se è troppo lungo."""
    drawn = _qr(text)
    if not drawn:
        return None
    quiet = 4
    size = len(drawn) + 2 * quiet
    path = "".join(f"M{c + quiet} {r + quiet}h1v1h-1z" for r, row in enumerate(drawn) for c, dark in enumerate(row) if dark)
    return Markup(f'<svg class="qr" viewBox="0 0 {size} {size}" shape-rendering="crispEdges" role="img"'
                  f' aria-label="QR code"><rect width="{size}" height="{size}" fill="#fff"/>'
                  f'<path d="{path}" fill="#000"/></svg>')
