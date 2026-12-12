package com.gencode.app.client.git.data

import com.gencode.app.core.api.GitFile
import com.gencode.app.core.api.GitStatusResponse

/** Git ekranının Android'siz (birim test edilebilir) mantığı. */
object GitLogic {

    /**
     * Yenilemeden sonra seçim: önceden seçili olup hâlâ değişmiş dosyalar seçili kalır, yeni çıkan
     * dosyalar varsayılan olarak seçilir. İlk yüklemede her şey seçilidir.
     */
    fun keepSelection(old: GitStatusResponse?, selected: Set<String>, new: GitStatusResponse): Set<String> {
        val now = new.files.map { it.path }
        if (old == null) return now.toSet()
        val before = old.files.map { it.path }.toSet()
        return now.filter { it in selected || it !in before }.toSet()
    }

    /**
     * Commit'e gidecek yollar: hiçbiri seçili değilse null (commit yapılamaz); hepsi seçiliyse boş liste
     * (sunucu `git add -A` yapar); aksi halde seçilenler. Yeniden adlandırmada eski yol da eklenir ki silinme
     * de commit'e girsin.
     */
    fun commitPaths(files: List<GitFile>, selected: Set<String>): List<String>? {
        val chosen = files.filter { it.path in selected }
        if (chosen.isEmpty()) return null
        if (chosen.size == files.size) return emptyList()
        return chosen.flatMap { listOfNotNull(it.path, it.origPath) }.distinct()
    }

    /** Dosya satırında gösterilecek tek harf ve anlamı. */
    fun badge(f: GitFile): Char = when {
        f.conflicted -> 'U'
        f.untracked -> '?'
        f.index == "A" || f.worktree == "A" -> 'A'
        f.index == "D" || f.worktree == "D" -> 'D'
        f.index == "R" || f.worktree == "R" -> 'R'
        else -> 'M'
    }

    /** "main ↑2 ↓1" gibi dal özeti. */
    fun trackingSummary(st: GitStatusResponse): String = buildString {
        append(st.branch ?: "HEAD")
        if (st.ahead > 0) append(" ↑").append(st.ahead)
        if (st.behind > 0) append(" ↓").append(st.behind)
    }
}
