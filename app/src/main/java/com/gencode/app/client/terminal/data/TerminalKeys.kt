package com.gencode.app.client.terminal.data

/** Ek tuş satırının ve klavye girdisinin terminale giden baytları (Android'siz, test edilebilir). */
object TerminalKeys {
    const val ESC = "\u001b"
    const val TAB = "\t"
    const val ENTER = "\r"
    const val BACKSPACE = "\u007f"
    const val UP = "\u001b[A"
    const val DOWN = "\u001b[B"
    const val RIGHT = "\u001b[C"
    const val LEFT = "\u001b[D"
    const val HOME = "\u001b[H"
    const val END = "\u001b[F"
    const val PAGE_UP = "\u001b[5~"
    const val PAGE_DOWN = "\u001b[6~"

    /** Ctrl + karakter: harfler 1..26 (Ctrl+C = 0x03), `[`=ESC, `@`/boşluk=NUL, `\`, `]`, `^`, `_`, `?`=DEL. */
    fun ctrl(c: Char): String? {
        val u = c.uppercaseChar()
        return when {
            u in 'A'..'Z' -> (u.code - 'A'.code + 1).toChar().toString()
            u == '@' || u == ' ' -> "\u0000"
            u == '[' -> ESC
            u == '\\' -> "\u001c"
            u == ']' -> "\u001d"
            u == '^' -> "\u001e"
            u == '_' -> "\u001f"
            u == '?' -> BACKSPACE
            else -> null
        }
    }

    /**
     * Yazı kutusu her değiştiğinde terminale gidecek baytlar: ortak önekten sonrası silindiyse o kadar DEL,
     * sonra yeni yazılanlar. Satır sonları Enter'a (CR) çevrilir. Böylece otomatik tamamlama ve düzeltme
     * yapan klavyelerde de terminal kutudaki metinle aynı kalır.
     */
    fun diff(old: String, new: String): String {
        var p = 0
        val max = minOf(old.length, new.length)
        while (p < max && old[p] == new[p]) p++
        val deleted = old.length - p
        return BACKSPACE.repeat(deleted) + new.substring(p).replace("\r\n", ENTER).replace('\n', '\r')
    }
}
