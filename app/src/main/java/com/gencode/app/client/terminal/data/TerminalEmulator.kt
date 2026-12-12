package com.gencode.app.client.terminal.data

/**
 * Küçük bir VT100/xterm öykünücüsü (Android'siz, birim test edilebilir). Kabuk, git, ls renkleri, less ve
 * basit tam ekran programlar için yeterli alt kümeyi uygular:
 *
 * - Yazdırılabilir karakterler, CR/LF/BS/TAB, satır sonunda ertelenmiş kaydırma (deferred wrap).
 * - CSI: imleç hareketi (A B C D E F G H f d), silme (J K X), satır/karakter ekle-sil (L M @ P), kaydırma (S T),
 *   kaydırma bölgesi (r), imleç kaydet/geri yükle (s u, ESC 7/8), SGR renkleri (16, 256 ve 24 bit), kalın,
 *   altı çizili, ters.
 * - Özel modlar: alternatif ekran (?1049 ?1047 ?47), imleç görünürlüğü (?25). Diğerleri yok sayılır.
 * - OSC (pencere başlığı vb.) ve karakter kümesi seçimleri okunup atlanır.
 *
 * Geniş (iki hücrelik) karakterler tek hücre sayılır. Tüm çağrılar [lock] ile sıralanır: çıktı ağ
 * iş parçacığından beslenir, ekran arayüzden okunur.
 */
class TerminalEmulator(cols: Int = 80, rows: Int = 24, private val maxScrollback: Int = 2_000) {

    /** Bir hücrenin biçimi. Renkler: -1 varsayılan, 0..255 palet, [RGB_FLAG] | 0xRRGGBB gerçek renk. */
    data class Style(
        val fg: Int = -1,
        val bg: Int = -1,
        val bold: Boolean = false,
        val underline: Boolean = false,
        val inverse: Boolean = false,
    )

    /** Aynı biçimli ardışık hücreler. [end] hariç. */
    data class Run(val start: Int, val end: Int, val style: Style)

    /** Bir satırın değişmez görüntüsü. */
    data class Row(val text: String, val runs: List<Run>)

    /** Arayüzün çizdiği değişmez anlık görüntü: önce kaydırma geçmişi, sonra ekran. */
    data class Snapshot(
        val rows: List<Row>,
        val cursorRow: Int,
        val cursorCol: Int,
        val cursorVisible: Boolean,
        val cols: Int,
        val screenRows: Int,
    )

    private class Line(cols: Int) {
        var chars = CharArray(cols) { ' ' }
        var styles = Array(cols) { DEFAULT }
        var cached: Row? = null

        fun clear(from: Int = 0, to: Int = chars.size, style: Style = DEFAULT) {
            for (i in from.coerceAtLeast(0) until to.coerceAtMost(chars.size)) {
                chars[i] = ' '
                styles[i] = style.copy(bold = false, underline = false, inverse = false, fg = -1)
            }
            cached = null
        }

        fun resize(cols: Int) {
            val c = CharArray(cols) { i -> if (i < chars.size) chars[i] else ' ' }
            val s = Array(cols) { i -> if (i < styles.size) styles[i] else DEFAULT }
            chars = c; styles = s; cached = null
        }

        fun row(): Row = cached ?: build().also { cached = it }

        private fun build(): Row {
            var len = chars.size
            while (len > 0 && chars[len - 1] == ' ' && styles[len - 1].bg == -1 && !styles[len - 1].inverse) len--
            val runs = ArrayList<Run>()
            var i = 0
            while (i < len) {
                val st = styles[i]
                var j = i + 1
                while (j < len && styles[j] == st) j++
                if (st != DEFAULT) runs += Run(i, j, st)
                i = j
            }
            return Row(String(chars, 0, len), runs)
        }
    }

    private val lock = Any()

    var cols: Int = cols.coerceAtLeast(MIN_COLS); private set
    var rows: Int = rows.coerceAtLeast(MIN_ROWS); private set

    private var main = MutableList(this.rows) { Line(this.cols) }
    private var alt: MutableList<Line>? = null
    private val scrollback = ArrayDeque<Line>()

    private val screen: MutableList<Line> get() = alt ?: main

    private var x = 0
    private var y = 0
    private var wrapPending = false
    private var style = DEFAULT
    private var savedX = 0
    private var savedY = 0
    private var savedStyle = DEFAULT
    private var top = 0
    private var bottom = this.rows - 1
    private var cursorVisible = true

    // Ayrıştırıcı durumu
    private enum class State { GROUND, ESC, CSI, OSC, OSC_ESC, CHARSET }
    private var state = State.GROUND
    private val params = StringBuilder()
    private var privateMarker: Char? = null

    /** Her değişiklikte artar (arayüz yeniden çizim için izler). */
    var version: Long = 0; private set

    fun feed(text: String) = synchronized(lock) {
        for (ch in text) process(ch)
        version++
    }

    fun resize(newCols: Int, newRows: Int) = synchronized(lock) {
        val c = newCols.coerceAtLeast(MIN_COLS)
        val r = newRows.coerceAtLeast(MIN_ROWS)
        if (c == cols && r == rows) return@synchronized
        fun fit(lines: MutableList<Line>, keepHistory: Boolean): MutableList<Line> {
            lines.forEach { it.resize(c) }
            // Satır azaldıysa üstten kırp (ana ekranda geçmişe at), arttıysa alta boş satır ekle.
            while (lines.size > r) {
                val removed = lines.removeAt(0)
                if (keepHistory) pushHistory(removed)
                if (y > 0) y--
            }
            while (lines.size < r) lines.add(Line(c))
            return lines
        }
        main = fit(main, keepHistory = true)
        alt = alt?.let { fit(it, keepHistory = false) }
        scrollback.forEach { it.resize(c) }
        cols = c
        rows = r
        top = 0
        bottom = r - 1
        x = x.coerceIn(0, c - 1)
        y = y.coerceIn(0, r - 1)
        wrapPending = false
        version++
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        val list = ArrayList<Row>(scrollback.size + rows)
        if (alt == null) scrollback.forEach { list += it.row() }
        val offset = list.size
        screen.forEach { list += it.row() }
        Snapshot(list, offset + y, x, cursorVisible, cols, rows)
    }

    /** Ekranın düz metni (testler ve kopyalama için). */
    fun screenText(): String = synchronized(lock) { screen.joinToString("\n") { it.row().text } }

    fun reset() = synchronized(lock) {
        main = MutableList(rows) { Line(cols) }
        alt = null
        scrollback.clear()
        x = 0; y = 0; wrapPending = false; style = DEFAULT
        top = 0; bottom = rows - 1; cursorVisible = true
        state = State.GROUND
        version++
    }

    // ---- ayrıştırıcı ---------------------------------------------------------------------------

    private fun process(ch: Char) {
        when (state) {
            State.GROUND -> ground(ch)
            State.ESC -> escape(ch)
            State.CSI -> csiChar(ch)
            State.OSC -> when (ch) {
                '\u0007' -> state = State.GROUND
                '\u001b' -> state = State.OSC_ESC
                else -> Unit
            }
            State.OSC_ESC -> state = if (ch == '\\') State.GROUND else State.OSC
            State.CHARSET -> state = State.GROUND
        }
    }

    private fun ground(ch: Char) {
        when (ch) {
            '\u001b' -> state = State.ESC
            '\r' -> { x = 0; wrapPending = false }
            '\n', '\u000b', '\u000c' -> { lineFeed(); wrapPending = false }
            '\b' -> { if (x > 0) x--; wrapPending = false }
            '\t' -> { x = ((x / 8) + 1) * 8; if (x >= cols) x = cols - 1; wrapPending = false }
            '\u0007', '\u0000', '\u000e', '\u000f' -> Unit
            else -> if (ch >= ' ' && ch != '\u007f') put(ch)
        }
    }

    private fun escape(ch: Char) {
        state = State.GROUND
        when (ch) {
            '[' -> { state = State.CSI; params.setLength(0); privateMarker = null }
            ']' -> state = State.OSC
            '(', ')', '*', '+' -> state = State.CHARSET
            '7' -> saveCursor()
            '8' -> restoreCursor()
            'D' -> lineFeed()
            'E' -> { x = 0; lineFeed() }
            'M' -> reverseIndex()
            'c' -> reset()
            else -> Unit // ESC = / ESC > (tuş takımı modu) vb. yok sayılır
        }
    }

    private fun csiChar(ch: Char) {
        when {
            ch in '0'..'9' || ch == ';' || ch == ':' -> params.append(ch)
            (ch == '?' || ch == '>' || ch == '<' || ch == '=') && params.isEmpty() -> privateMarker = ch
            ch in ' '..'/' -> Unit // ara karakterler (ör. "CSI 2 SP q" imleç biçimi): yok say
            ch in '@'..'~' -> { state = State.GROUND; csi(ch) }
            ch == '\u001b' -> state = State.ESC
            else -> state = State.GROUND
        }
    }

    private fun intParams(): List<Int> =
        if (params.isEmpty()) emptyList() else params.split(';').map { p -> p.substringBefore(':').toIntOrNull() ?: 0 }

    private fun csi(final: Char) {
        val p = intParams()
        fun arg(i: Int, def: Int = 1): Int = p.getOrNull(i)?.takeIf { it != 0 } ?: def
        if (privateMarker == '?') {
            if (final == 'h' || final == 'l') p.forEach { setPrivateMode(it, final == 'h') }
            return
        }
        if (privateMarker != null) return // CSI > c gibi sorgular
        wrapPending = when (final) { 'm', 'n', 'c', 't', 'r', 's', 'u' -> wrapPending; else -> false }
        when (final) {
            'A' -> y = (y - arg(0)).coerceAtLeast(if (y >= top) top else 0)
            'B' -> y = (y + arg(0)).coerceAtMost(if (y <= bottom) bottom else rows - 1)
            'C' -> x = (x + arg(0)).coerceAtMost(cols - 1)
            'D' -> x = (x - arg(0)).coerceAtLeast(0)
            'E' -> { y = (y + arg(0)).coerceAtMost(rows - 1); x = 0 }
            'F' -> { y = (y - arg(0)).coerceAtLeast(0); x = 0 }
            'G', '`' -> x = (arg(0) - 1).coerceIn(0, cols - 1)
            'd' -> y = (arg(0) - 1).coerceIn(0, rows - 1)
            'H', 'f' -> { y = (arg(0) - 1).coerceIn(0, rows - 1); x = (arg(1) - 1).coerceIn(0, cols - 1) }
            'J' -> eraseDisplay(p.getOrNull(0) ?: 0)
            'K' -> eraseLine(p.getOrNull(0) ?: 0)
            'X' -> screen[y].clear(x, x + arg(0), style)
            'L' -> if (y in top..bottom) repeat(arg(0)) { insertLineAt(y) }
            'M' -> if (y in top..bottom) repeat(arg(0)) { deleteLineAt(y) }
            '@' -> insertChars(arg(0))
            'P' -> deleteChars(arg(0))
            'S' -> repeat(arg(0)) { scrollUp() }
            'T' -> repeat(arg(0)) { scrollDown() }
            'm' -> sgr(p)
            'r' -> {
                val t = (arg(0) - 1).coerceIn(0, rows - 1)
                val b = (arg(1, rows) - 1).coerceIn(0, rows - 1)
                if (t < b) { top = t; bottom = b; x = 0; y = 0 }
            }
            's' -> saveCursor()
            'u' -> restoreCursor()
            else -> Unit
        }
    }

    private fun setPrivateMode(mode: Int, on: Boolean) {
        when (mode) {
            25 -> cursorVisible = on
            1049, 1047, 47 -> {
                if (on && alt == null) {
                    if (mode == 1049) saveCursor()
                    alt = MutableList(rows) { Line(cols) }
                    x = 0; y = 0
                } else if (!on && alt != null) {
                    alt = null
                    if (mode == 1049) restoreCursor()
                }
                top = 0; bottom = rows - 1
            }
            else -> Unit
        }
    }

    private fun sgr(p: List<Int>) {
        if (p.isEmpty()) { style = DEFAULT; return }
        var i = 0
        while (i < p.size) {
            when (val c = p[i]) {
                0 -> style = DEFAULT
                1 -> style = style.copy(bold = true)
                4 -> style = style.copy(underline = true)
                7 -> style = style.copy(inverse = true)
                22 -> style = style.copy(bold = false)
                24 -> style = style.copy(underline = false)
                27 -> style = style.copy(inverse = false)
                in 30..37 -> style = style.copy(fg = c - 30)
                39 -> style = style.copy(fg = -1)
                in 40..47 -> style = style.copy(bg = c - 40)
                49 -> style = style.copy(bg = -1)
                in 90..97 -> style = style.copy(fg = c - 90 + 8)
                in 100..107 -> style = style.copy(bg = c - 100 + 8)
                38, 48 -> {
                    val color: Int? = when (p.getOrNull(i + 1)) {
                        5 -> p.getOrNull(i + 2)?.coerceIn(0, 255).also { i += 2 }
                        2 -> {
                            val r = p.getOrNull(i + 2) ?: 0
                            val g = p.getOrNull(i + 3) ?: 0
                            val b = p.getOrNull(i + 4) ?: 0
                            i += 4
                            RGB_FLAG or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
                        }
                        else -> null
                    }
                    if (color != null) style = if (c == 38) style.copy(fg = color) else style.copy(bg = color)
                }
                else -> Unit
            }
            i++
        }
    }

    // ---- ekran işlemleri -----------------------------------------------------------------------

    private fun put(ch: Char) {
        if (wrapPending) {
            x = 0
            lineFeed()
            wrapPending = false
        }
        val line = screen[y]
        line.chars[x] = ch
        line.styles[x] = style
        line.cached = null
        if (x == cols - 1) wrapPending = true else x++
    }

    private fun lineFeed() {
        if (y == bottom) scrollUp() else if (y < rows - 1) y++
    }

    private fun reverseIndex() {
        if (y == top) scrollDown() else if (y > 0) y--
    }

    private fun scrollUp() {
        val removed = screen.removeAt(top)
        if (top == 0 && alt == null) pushHistory(removed)
        screen.add(bottom, Line(cols))
    }

    private fun scrollDown() {
        screen.removeAt(bottom)
        screen.add(top, Line(cols))
    }

    private fun insertLineAt(row: Int) {
        screen.removeAt(bottom)
        screen.add(row, Line(cols))
    }

    private fun deleteLineAt(row: Int) {
        screen.removeAt(row)
        screen.add(bottom, Line(cols))
    }

    private fun pushHistory(line: Line) {
        scrollback.addLast(line)
        while (scrollback.size > maxScrollback) scrollback.removeFirst()
    }

    private fun insertChars(n: Int) {
        val line = screen[y]
        val count = n.coerceAtMost(cols - x)
        for (i in cols - 1 downTo x + count) {
            line.chars[i] = line.chars[i - count]; line.styles[i] = line.styles[i - count]
        }
        line.clear(x, x + count, style)
    }

    private fun deleteChars(n: Int) {
        val line = screen[y]
        val count = n.coerceAtMost(cols - x)
        for (i in x until cols - count) {
            line.chars[i] = line.chars[i + count]; line.styles[i] = line.styles[i + count]
        }
        line.clear(cols - count, cols, style)
    }

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> { screen[y].clear(x, cols, style); for (r in y + 1 until rows) screen[r].clear(style = style) }
            1 -> { for (r in 0 until y) screen[r].clear(style = style); screen[y].clear(0, x + 1, style) }
            2 -> screen.forEach { it.clear(style = style) }
            3 -> if (alt == null) scrollback.clear()
        }
    }

    private fun eraseLine(mode: Int) {
        when (mode) {
            0 -> screen[y].clear(x, cols, style)
            1 -> screen[y].clear(0, x + 1, style)
            2 -> screen[y].clear(style = style)
        }
    }

    private fun saveCursor() { savedX = x; savedY = y; savedStyle = style }

    private fun restoreCursor() {
        x = savedX.coerceIn(0, cols - 1); y = savedY.coerceIn(0, rows - 1); style = savedStyle; wrapPending = false
    }

    companion object {
        val DEFAULT = Style()
        const val RGB_FLAG = 0x01000000
        const val MIN_COLS = 10
        const val MIN_ROWS = 4
    }
}
