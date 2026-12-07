package app.biblioteca

/**
 * L'ISBN. Quello a 13 cifre è anche il codice a barre (EAN-13) stampato sul retro dei libri e comincia con 978 o 979;
 * i libri fino al 2006 hanno spesso anche (o solo) quello a 10 cifre, che si converte aggiungendo 978 davanti e
 * ricalcolando l'ultima cifra.
 */
object Isbn {
    /** Solo le cifre (e la X finale degli ISBN a 10), senza trattini, spazi o altro. */
    fun clean(text: String): String = text.uppercase().filter { it.isDigit() || it == 'X' }

    private fun sum13(digits: String): Int = digits.mapIndexed { i, c -> (c - '0') * if (i % 2 == 0) 1 else 3 }.sum()

    /** La cifra di controllo di un EAN-13, dalle prime 12. */
    fun check13(first12: String): Char = '0' + (10 - sum13(first12) % 10) % 10

    fun valid13(code: String): Boolean =
        code.length == 13 && code.all { it.isDigit() } && sum13(code) % 10 == 0

    fun valid10(code: String): Boolean {
        if (code.length != 10 || !code.substring(0, 9).all { it.isDigit() }) return false
        if (!code[9].isDigit() && code[9] != 'X') return false
        val sum = code.mapIndexed { i, c -> (if (c == 'X') 10 else c - '0') * (10 - i) }.sum()
        return sum % 11 == 0
    }

    /** Il codice a barre di un libro: un EAN-13 valido che comincia con 978 o 979 (gli altri sono prodotti qualsiasi). */
    fun isBook(ean: String): Boolean = valid13(ean) && (ean.startsWith("978") || ean.startsWith("979"))

    /** L'ISBN-13 da quello che si è scritto o letto, a 13 cifre o a 10; null se non è un ISBN valido. */
    fun normalize(text: String): String? {
        val code = clean(text)
        return when {
            code.length == 13 && isBook(code) -> code
            code.length == 10 && valid10(code) -> "978" + code.substring(0, 9) + check13("978" + code.substring(0, 9))
            else -> null
        }
    }

    /** L'ISBN-10 corrispondente (esiste solo per quelli che cominciano con 978). */
    fun to10(isbn13: String): String? {
        if (!isBook(isbn13) || !isbn13.startsWith("978")) return null
        val body = isbn13.substring(3, 12)
        val check = (11 - body.mapIndexed { i, c -> (c - '0') * (10 - i) }.sum() % 11) % 11
        return body + if (check == 10) 'X' else '0' + check
    }
}
