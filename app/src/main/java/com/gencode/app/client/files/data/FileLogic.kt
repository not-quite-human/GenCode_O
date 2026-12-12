package com.gencode.app.client.files.data

import com.gencode.app.core.api.FileEntry
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/*
 * Dosyalar ekranının Android'den bağımsız (düz JVM'de test edilen) mantığı: sıralama, arama, ad üretme,
 * yol çubuğu, çöp adı çözme, boyut/tarih biçimi.
 *
 * Arayüz akışı için MaterialFiles (GPL-3.0) yalnızca FİKİR referansıydı; kod kopyalanmadı.
 */

enum class FileKind { DIR, IMAGE, TEXT, OTHER }

enum class SortKey { NAME, DATE, SIZE }

data class SortOrder(val key: SortKey = SortKey.NAME, val ascending: Boolean = true) {
    /** Aynı ölçüte tekrar dokunmak yönü çevirir; yeni ölçüt makul yönle başlar (ad: A→Z, tarih/boyut: büyükten küçüğe). */
    fun tapped(k: SortKey): SortOrder =
        if (k == key) copy(ascending = !ascending) else SortOrder(k, ascending = k == SortKey.NAME)
}

/** Yol çubuğundaki bir parça. [path] boşsa "kökler" listesidir (etiket boş). */
data class Crumb(val label: String, val path: String)

/** Çöp klasöründeki bir adın çözümü: `20261203-141500_b.txt` → (silinme zamanı, "b.txt"). */
data class ParsedTrashName(val trashedAtMillis: Long?, val originalName: String)

object FileLogic {
    const val TRASH_DIR_NAME = ".gencode_trash"
    const val INTERNAL_STORAGE = "/storage/emulated/0"

    private const val PART_SUFFIX = ".gencode-part"

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

    private val TEXT_EXT = setOf(
        "txt", "md", "markdown", "json", "xml", "yaml", "yml", "toml", "ini", "cfg", "conf", "log", "csv", "tsv",
        "kt", "kts", "java", "py", "js", "mjs", "ts", "tsx", "jsx", "html", "htm", "css", "scss", "sh", "bash", "zsh",
        "gradle", "properties", "c", "cc", "cpp", "h", "hpp", "rs", "go", "rb", "php", "sql", "dart", "swift", "lua",
        "tex", "bat", "ps1", "gitignore", "gitattributes", "editorconfig", "env", "lock", "toml", "rst", "srt",
    )

    private val TEXT_NAMES = setOf("readme", "license", "licence", "notice", "makefile", "dockerfile", "changelog", "authors")

    // ---- Gizli / dahili adlar -------------------------------------------------------------------

    /** Kullanıcıya gösterilmeyen dahili öğeler: çöp klasörü ve yarım kalmış yükleme geçici dosyaları. */
    fun isInternalName(name: String): Boolean = name == TRASH_DIR_NAME || name.endsWith(PART_SUFFIX)

    // ---- Tür -----------------------------------------------------------------------------------

    fun kindOf(entry: FileEntry): FileKind =
        if (entry.type == "dir") FileKind.DIR else kindOfName(entry.name)

    fun kindOfName(name: String): FileKind {
        val lower = name.lowercase(Locale.ROOT)
        val ext = lower.substringAfterLast('.', "")
        return when {
            ext in IMAGE_EXT -> FileKind.IMAGE
            ext in TEXT_EXT -> FileKind.TEXT
            lower in TEXT_NAMES -> FileKind.TEXT
            // ".gitignore" gibi yalnızca nokta ile başlayan adların "uzantısı" adın kendisidir.
            lower.startsWith(".") && lower.removePrefix(".") in TEXT_EXT -> FileKind.TEXT
            else -> FileKind.OTHER
        }
    }

    // ---- Sıralama + arama ------------------------------------------------------------------------

    /** Önce klasörler; sonra seçilen ölçüte göre. [query] doluysa ada göre (büyük/küçük harf duyarsız) süzer. */
    fun arrange(entries: List<FileEntry>, sort: SortOrder, query: String): List<FileEntry> {
        val q = query.trim()
        val filtered = if (q.isEmpty()) entries else entries.filter { it.name.contains(q, ignoreCase = true) }
        val byName = Comparator<FileEntry> { a, b -> naturalCompare(a.name, b.name) }
        val key: Comparator<FileEntry> = when (sort.key) {
            SortKey.NAME -> byName
            SortKey.DATE -> compareBy<FileEntry> { it.modifiedAt }
            SortKey.SIZE -> compareBy<FileEntry> { it.size }
        }
        val directed = if (sort.ascending) key else key.reversed()
        val dirsFirst = compareBy<FileEntry> { it.type != "dir" }
        // Boyuta göre sıralarken klasörlerin boyutu 0'dır: kendi aralarında ada göre dizilsin.
        val dirOrder = if (sort.key == SortKey.SIZE) byName else directed
        return filtered.sortedWith { a, b ->
            val d = dirsFirst.compare(a, b)
            when {
                d != 0 -> d
                a.type == "dir" -> dirOrder.compare(a, b).takeIf { it != 0 } ?: byName.compare(a, b)
                else -> directed.compare(a, b).takeIf { it != 0 } ?: byName.compare(a, b)
            }
        }
    }

    /** "dosya2" < "dosya10": sayı dizilerini sayı olarak, kalanını büyük/küçük harf duyarsız karşılaştırır. */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ei
                j = ej
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }

    // ---- Yol / ad yardımcıları -------------------------------------------------------------------

    fun join(dir: String, name: String): String = dir.trimEnd('/') + "/" + name

    /** "/a/b/c.txt" → "/a/b". Üst yoksa boş metin. */
    fun parentOf(path: String): String = path.trimEnd('/').substringBeforeLast('/', "")

    /**
     * Arama sonucunun bulunduğu klasör, aramanın başladığı [base] klasörüne göre: "./" (aynı klasör),
     * "./a/b/" (alt klasör). [base] boşsa (tüm köklerde arandı) ya da yol onun altında değilse tam üst yol.
     */
    fun searchLocation(path: String, base: String): String {
        val parent = parentOf(path)
        val b = base.trimEnd('/')
        if (b.isEmpty()) return parent
        return when {
            parent == b -> "./"
            parent.startsWith("$b/") -> "./" + parent.removePrefix("$b/") + "/"
            else -> parent
        }
    }

    fun nameOf(path: String): String = path.trimEnd('/').substringAfterLast('/')

    /** "arşiv.tar.gz" → ("arşiv.tar", ".gz"); ".bashrc" → (".bashrc", ""). */
    fun splitExt(name: String): Pair<String, String> {
        val idx = name.lastIndexOf('.')
        return if (idx <= 0) name to "" else name.substring(0, idx) to name.substring(idx)
    }

    /** [taken] içinde olmayan bir ad üretir: "a.txt" → "a (1).txt" → "a (2).txt". Karşılaştırma büyük/küçük harf duyarsızdır. */
    fun uniqueName(name: String, taken: Set<String>): String {
        val lower = taken.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        if (name.lowercase(Locale.ROOT) !in lower) return name
        val (base, ext) = splitExt(name)
        var n = 1
        while (true) {
            val candidate = "$base ($n)$ext"
            if (candidate.lowercase(Locale.ROOT) !in lower) return candidate
            n++
        }
    }

    /** "rapor.pdf" + " (geri yüklendi)" → "rapor (geri yüklendi).pdf". */
    fun withSuffix(name: String, suffix: String): String {
        val (base, ext) = splitExt(name)
        return "$base$suffix$ext"
    }

    // ---- Yol çubuğu ------------------------------------------------------------------------------

    /**
     * [path] için yol çubuğu parçaları. İlk parça her zaman "kökler" (path = ""). İkincisi [path]'i içeren en özel
     * kökün kendisidir; sonrakiler köke göre bileşenlerdir. Kök etiketi klasör adıdır; "/storage/emulated/0" gibi
     * anlamsız adları arayüz kendi metniyle değiştirir ([INTERNAL_STORAGE]).
     */
    fun breadcrumbs(path: String, roots: List<String>): List<Crumb> {
        val out = mutableListOf(Crumb("", ""))
        if (path.isEmpty()) return out
        val root = roots
            .filter { path == it || path.startsWith(it.trimEnd('/') + "/") }
            .maxByOrNull { it.length }
        if (root == null) {
            var acc = ""
            path.split('/').filter { it.isNotEmpty() }.forEach { acc += "/$it"; out += Crumb(it, acc) }
            return out
        }
        out += Crumb(root.trimEnd('/').substringAfterLast('/'), root)
        var acc = root.trimEnd('/')
        path.removePrefix(root).split('/').filter { it.isNotEmpty() }.forEach { acc += "/$it"; out += Crumb(it, acc) }
        return out
    }

    // ---- Çöp -------------------------------------------------------------------------------------

    private val trashNameRegex = Regex("^(\\d{8}-\\d{6})_(\\d+_)?(.+)$")

    /**
     * Sunucunun çöpe verdiği ad: `<yyyyMMdd-HHmmss>_<ad>` (aynı saniyede çakışırsa `_<n>_` eklenir).
     * Özgün KLASÖR bu addan anlaşılamaz; kumanda onu kendi kaydından ([TrashOrigins]) bulur.
     */
    fun parseTrashName(name: String, zone: TimeZone = TimeZone.getDefault()): ParsedTrashName {
        val m = trashNameRegex.find(name) ?: return ParsedTrashName(null, name)
        val millis = runCatching {
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).apply { timeZone = zone; isLenient = false }
                .parse(m.groupValues[1])?.time
        }.getOrNull()
        return ParsedTrashName(millis, m.groupValues[3])
    }

    // ---- Metin önizleme ----------------------------------------------------------------------------

    /** İlk bölümde NUL baytı varsa ikili dosya sayılır. */
    fun looksBinary(bytes: ByteArray, sniffBytes: Int = 8000): Boolean {
        val n = minOf(bytes.size, sniffBytes)
        for (i in 0 until n) if (bytes[i].toInt() == 0) return true
        return false
    }

    /** UTF-8 çözer; kesilmişse sonda kalan yarım karakteri (U+FFFD) atar. */
    fun decodeText(bytes: ByteArray, truncated: Boolean): String {
        val s = String(bytes, Charsets.UTF_8)
        return if (truncated) s.trimEnd('\uFFFD') else s
    }

    // ---- Biçim -------------------------------------------------------------------------------------

    fun formatSize(bytes: Long, locale: Locale = Locale.getDefault()): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        var i = -1
        do {
            v /= 1024
            i++
        } while (v >= 1024 && i < units.lastIndex)
        return if (v >= 100) String.format(locale, "%.0f %s", v, units[i]) else String.format(locale, "%.1f %s", v, units[i])
    }

    /** Bugünse yalnızca saat, bu yılsa "3 Ara", değilse "3 Ara 2025". [ms] <= 0 ise boş. */
    fun formatDate(
        ms: Long,
        nowMs: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault(),
        zone: TimeZone = TimeZone.getDefault(),
    ): String {
        if (ms <= 0) return ""
        val then = Calendar.getInstance(zone).apply { timeInMillis = ms }
        val now = Calendar.getInstance(zone).apply { timeInMillis = nowMs }
        val sameYear = then.get(Calendar.YEAR) == now.get(Calendar.YEAR)
        val sameDay = sameYear && then.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
        val pattern = when {
            sameDay -> "HH:mm"
            sameYear -> "d MMM"
            else -> "d MMM yyyy"
        }
        return SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(ms)
    }
}

/**
 * OpenCode proot içinde çalışır ve tabletin dosya yollarını AYNI adla görmez. Önerilen kurulumda
 * `/storage/emulated/0/GenCode` klasörü proot'a `--bind ...:/root/projeler` ile bağlanır (bkz. DOSYA_API_TESTLERI.md).
 * "Bu klasörde OpenCode'a sor" kısayolu yönergeye bu OpenCode'un gördüğü yolu yazar.
 */
object OpenCodePaths {
    data class Bind(val tabletPath: String, val openCodePath: String)

    val DEFAULT_BINDS = listOf(Bind("/storage/emulated/0/GenCode", "/root/projeler"))

    /** Tablet yolunun OpenCode içindeki karşılığı; klasör hiçbir bağlamanın içinde değilse null (OpenCode göremez). */
    fun toOpenCodePath(tabletPath: String, binds: List<Bind> = DEFAULT_BINDS): String? {
        val b = binds.firstOrNull {
            tabletPath == it.tabletPath.trimEnd('/') || tabletPath.startsWith(it.tabletPath.trimEnd('/') + "/")
        } ?: return null
        return b.openCodePath.trimEnd('/') + tabletPath.removePrefix(b.tabletPath.trimEnd('/'))
    }
}
