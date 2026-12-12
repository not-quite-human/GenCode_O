package com.gencode.app.client.chat.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class DiffLineType { ADDED, REMOVED, CONTEXT, HUNK, META }

data class DiffLine(
    val type: DiffLineType,
    val text: String,
    val oldNo: Int? = null,
    val newNo: Int? = null,
)

/** Android'e bağımlı olmayan diff üretici/ayrıştırıcı. */
object Diffs {

    /** Çok büyük girdilerde O(n*m) tabloyu kurma; hepsini sil+ekle olarak göster. */
    private const val MAX_LCS_CELLS = 250_000

    /** İki metin arasındaki satır diff'i. Değişmeyen uzun bölgeler [context] satıra kısaltılır. */
    fun fromStrings(old: String, new: String, context: Int = 3): List<DiffLine> {
        val a = splitLines(old)
        val b = splitLines(new)

        var pre = 0
        while (pre < a.size && pre < b.size && a[pre] == b[pre]) pre++
        var suf = 0
        while (suf < a.size - pre && suf < b.size - pre && a[a.size - 1 - suf] == b[b.size - 1 - suf]) suf++

        val am = a.subList(pre, a.size - suf)
        val bm = b.subList(pre, b.size - suf)

        val out = ArrayList<DiffLine>()

        // Başta ortak satırlar: yalnızca son [context] tanesi.
        val preStart = maxOf(0, pre - context)
        if (preStart > 0) out += DiffLine(DiffLineType.HUNK, "@@ satır ${preStart + 1} @@")
        for (i in preStart until pre) out += DiffLine(DiffLineType.CONTEXT, a[i], i + 1, i + 1)

        diffMiddle(am, bm, pre, out)

        // Sonda ortak satırlar: yalnızca ilk [context] tanesi.
        val sufShown = minOf(suf, context)
        for (k in 0 until sufShown) {
            val ai = a.size - suf + k
            val bi = b.size - suf + k
            out += DiffLine(DiffLineType.CONTEXT, a[ai], ai + 1, bi + 1)
        }
        return out
    }

    /** Yeni dosya yazımı: tüm satırlar eklenmiş sayılır. */
    fun forNewContent(content: String): List<DiffLine> =
        splitLines(content).mapIndexed { i, l -> DiffLine(DiffLineType.ADDED, l, null, i + 1) }

    /** Unified diff (`@@ -a,b +c,d @@`) veya OpenCode'un `*** Begin Patch` biçimi. */
    fun parseUnified(text: String): List<DiffLine> {
        val out = ArrayList<DiffLine>()
        var oldNo = 0
        var newNo = 0
        var inHunk = false
        for (raw in text.replace("\r\n", "\n").split("\n")) {
            when {
                raw.startsWith("@@") -> {
                    inHunk = true
                    val m = HUNK_RE.find(raw)
                    oldNo = m?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    newNo = m?.groupValues?.get(2)?.toIntOrNull() ?: 0
                    out += DiffLine(DiffLineType.HUNK, raw)
                }
                raw.startsWith("*** ") -> { // *** Begin Patch / *** Update File: x / *** End Patch
                    inHunk = false
                    out += DiffLine(DiffLineType.META, raw)
                }
                !inHunk && (raw.startsWith("--- ") || raw.startsWith("+++ ") ||
                    raw.startsWith("diff ") || raw.startsWith("index ")) ->
                    out += DiffLine(DiffLineType.META, raw)
                raw.startsWith("\\") -> Unit // "\ No newline at end of file"
                raw.startsWith("+") -> out += DiffLine(DiffLineType.ADDED, raw.substring(1), null, newNo++.takeIf { inHunk })
                raw.startsWith("-") -> out += DiffLine(DiffLineType.REMOVED, raw.substring(1), oldNo++.takeIf { inHunk }, null)
                raw.startsWith(" ") ->
                    out += DiffLine(DiffLineType.CONTEXT, raw.substring(1), oldNo++.takeIf { inHunk }, newNo++.takeIf { inHunk })
                raw.isEmpty() -> if (inHunk) out += DiffLine(DiffLineType.CONTEXT, "", oldNo++, newNo++)
                else -> out += DiffLine(DiffLineType.META, raw)
            }
        }
        // Sondaki boş bağlam satırını at (split artığı).
        while (out.isNotEmpty() && out.last().type == DiffLineType.CONTEXT && out.last().text.isEmpty()) out.removeAt(out.lastIndex)
        return out
    }

    fun looksLikeUnified(text: String): Boolean =
        text.lineSequence().take(40).any { it.startsWith("@@ ") || it.startsWith("*** Begin Patch") } &&
            text.lineSequence().any { it.startsWith("+") || it.startsWith("-") }

    fun counts(lines: List<DiffLine>): Pair<Int, Int> =
        lines.count { it.type == DiffLineType.ADDED } to lines.count { it.type == DiffLineType.REMOVED }

    // ---- iç ----------------------------------------------------------------------------------

    private val HUNK_RE = Regex("""@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@""")

    private fun splitLines(s: String): List<String> {
        if (s.isEmpty()) return emptyList()
        val n = s.replace("\r\n", "\n")
        return n.removeSuffix("\n").split("\n")
    }

    private fun diffMiddle(a: List<String>, b: List<String>, offset: Int, out: MutableList<DiffLine>) {
        val n = a.size
        val m = b.size
        if (n == 0 && m == 0) return
        if (n.toLong() * m > MAX_LCS_CELLS) {
            a.forEachIndexed { i, l -> out += DiffLine(DiffLineType.REMOVED, l, offset + i + 1, null) }
            b.forEachIndexed { j, l -> out += DiffLine(DiffLineType.ADDED, l, null, offset + j + 1) }
            return
        }
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> {
                    out += DiffLine(DiffLineType.CONTEXT, a[i], offset + i + 1, offset + j + 1)
                    i++; j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> out += DiffLine(DiffLineType.REMOVED, a[i], offset + ++i, null)
                else -> out += DiffLine(DiffLineType.ADDED, b[j], null, offset + ++j)
            }
        }
        while (i < n) out += DiffLine(DiffLineType.REMOVED, a[i], offset + ++i, null)
        while (j < m) out += DiffLine(DiffLineType.ADDED, b[j], null, offset + ++j)
    }
}

enum class ToolKind { READ, WRITE, EDIT, SHELL, SEARCH, QUESTION, OTHER }

/** Bir araç çağrısının kart başlığı/özeti ve (varsa) diff'i. */
data class ToolView(
    val kind: ToolKind,
    /** Küçük harfli araç adı ya da "araç". */
    val label: String,
    /** Dosya yolu, komut ya da arama ifadesi gibi tek satırlık özet. */
    val summary: String?,
    val command: String?,
    val diff: List<DiffLine>?,
    /** Ham JSON yerine gösterilecek okunur ayrıntı (ör. `question` aracının soruları ve seçenekleri). */
    val details: String? = null,
)

object ToolPresentation {

    fun from(name: String?, input: JsonObject, output: String?): ToolView {
        val n = name?.lowercase().orEmpty()
        val kind = when (n) {
            "read", "view", "cat" -> ToolKind.READ
            "write", "create" -> ToolKind.WRITE
            "edit", "multiedit", "patch", "apply_patch", "str_replace" -> ToolKind.EDIT
            "bash", "shell", "run", "command", "exec" -> ToolKind.SHELL
            "grep", "glob", "list", "ls", "find", "search" -> ToolKind.SEARCH
            "question" -> ToolKind.QUESTION
            else -> ToolKind.OTHER
        }
        if (kind == ToolKind.QUESTION) return question(name ?: "question", input)
        val path = input.string("filePath", "file_path", "path", "filename", "file")
        val command = input.string("command", "cmd")
        val pattern = input.string("pattern", "query")

        val diff: List<DiffLine>? = when (kind) {
            ToolKind.EDIT -> editDiff(input, output)
            ToolKind.WRITE -> input.string("content", "text")?.let { Diffs.forNewContent(it) }
            else -> null
        }
        val summary = when (kind) {
            ToolKind.SHELL -> input.string("description") ?: command?.lineSequence()?.firstOrNull()
            ToolKind.SEARCH -> listOfNotNull(pattern, path).joinToString("  ").ifEmpty { null }
            else -> path
        }
        return ToolView(kind, name ?: "araç", summary, if (kind == ToolKind.SHELL) command else null, diff)
    }

    /**
     * OpenCode `question` aracı: `{questions: [{question, header, options: [{label, description}], multiple}]}`.
     * Soru kartı ayrıca gösterildiği için burada yalnızca okunur bir özet verilir, ham JSON değil.
     */
    private fun question(name: String, input: JsonObject): ToolView {
        val questions = (input["questions"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        val summary = questions.firstOrNull()?.let { it.string("header") ?: it.string("question") }
            ?.let { if (questions.size > 1) "$it (+${questions.size - 1})" else it }
        val details = questions.mapIndexed { i, q ->
            buildString {
                append(i + 1).append(". ")
                q.string("header")?.takeIf { it.isNotBlank() }?.let { append("[").append(it).append("] ") }
                append(q.string("question").orEmpty())
                (q["options"] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEach { o ->
                    append("\n   • ").append(o.string("label").orEmpty())
                    o.string("description")?.takeIf { it.isNotBlank() }?.let { append(" — ").append(it) }
                }
            }
        }.joinToString("\n\n").ifBlank { null }
        return ToolView(ToolKind.QUESTION, name, summary, null, null, details)
    }

    private fun editDiff(input: JsonObject, output: String?): List<DiffLine>? {
        val old = input.string("oldString", "old_string", "oldText")
        val new = input.string("newString", "new_string", "newText")
        if (old != null && new != null) return Diffs.fromStrings(old, new)

        (input["edits"] as? JsonArray)?.let { arr ->
            val all = arr.filterIsInstance<JsonObject>().flatMap { e ->
                val o = e.string("oldString", "old_string") ?: return@flatMap emptyList()
                val nw = e.string("newString", "new_string") ?: return@flatMap emptyList()
                Diffs.fromStrings(o, nw)
            }
            if (all.isNotEmpty()) return all
        }
        input.string("patchText", "patch", "diff")?.takeIf { Diffs.looksLikeUnified(it) }
            ?.let { return Diffs.parseUnified(it) }
        output?.takeIf { Diffs.looksLikeUnified(it) }?.let { return Diffs.parseUnified(it) }
        return null
    }
}

/** İzin isteğinin metadata'sından diff çıkarır (OpenCode `diff` alanı koyarsa). */
fun JsonObject.permissionDiff(): List<DiffLine>? {
    string("diff", "patch")?.takeIf { Diffs.looksLikeUnified(it) }?.let { return Diffs.parseUnified(it) }
    val old = string("oldString", "old_string")
    val new = string("newString", "new_string")
    if (old != null && new != null) return Diffs.fromStrings(old, new)
    return null
}

fun JsonObject.string(vararg keys: String): String? {
    for (k in keys) {
        val p = this[k] as? JsonPrimitive ?: continue
        if (p.isString) return p.content
    }
    return null
}
