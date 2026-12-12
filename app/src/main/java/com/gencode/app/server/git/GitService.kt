package com.gencode.app.server.git

import com.gencode.app.core.api.GitActionResponse
import com.gencode.app.core.api.GitBranch
import com.gencode.app.core.api.GitBranchesResponse
import com.gencode.app.core.api.GitDiffResponse
import com.gencode.app.core.api.GitFile
import com.gencode.app.core.api.GitStatusResponse

/** Bir git çağrısının sonucu. */
data class GitExec(val exitCode: Int, val stdout: String, val stderr: String) {
    val ok: Boolean get() = exitCode == 0

    /** Kullanıcıya gösterilecek birleşik çıktı. */
    val combined: String get() = listOf(stdout.trim(), stderr.trim()).filter { it.isNotEmpty() }.joinToString("\n")
}

/**
 * `git -C <dir> <args>` çalıştırır. Üretimde Termux üzerinden proot içinde ([TermuxGitRunner]); testlerde sahte.
 * Git'in kendisine ulaşılamazsa (Termux yanıt vermedi vb.) [GitException] fırlatır.
 */
fun interface GitRunner {
    suspend fun git(dir: String, args: List<String>, timeoutMs: Long): GitExec
}

/** Kullanıcıya Türkçe mesajla dönen git hatası. [httpStatus] yanıt kodu. */
class GitException(val code: String, override val message: String, val httpStatus: Int = 400, val detail: String? = null) :
    RuntimeException(message)

/**
 * Git ekranının sunucu tarafı. Android'e bağımlı değildir: girdileri doğrular, git komutlarını [runner] ile
 * çalıştırır ve çıktıları ayrıştırır. Komutlar her zaman argüman listesi olarak verilir; yollardan önce `--`
 * konur, dal adları doğrulanır (seçenek gibi görünen girdi git'e ulaşmaz).
 */
class GitService(private val runner: GitRunner) {

    suspend fun status(dir: String): GitStatusResponse {
        checkDir(dir)
        val r = run(dir, listOf("status", "--porcelain=v1", "-b", "-z", "--untracked-files=all"))
        return parseStatus(dir, r.stdout)
    }

    suspend fun branches(dir: String): GitBranchesResponse {
        checkDir(dir)
        val r = run(dir, listOf("branch", "-a", "--no-color", "--format=%(HEAD)%09%(refname)"))
        return GitBranchesResponse(parseBranches(r.stdout))
    }

    /** Tek dosyanın HEAD'e göre farkı (izlenmeyen dosyada boş). */
    suspend fun diff(dir: String, path: String): GitDiffResponse {
        checkDir(dir)
        checkPath(path)
        // Henüz hiç commit yoksa HEAD yoktur; o zaman sahnelenmiş + çalışma ağacı farkı gösterilir.
        val head = runner.git(dir, listOf("rev-parse", "--verify", "-q", "HEAD"), SHORT_TIMEOUT_MS).ok
        val args = if (head) listOf("diff", "--no-color", "HEAD", "--", path) else listOf("diff", "--no-color", "--cached", "--", path)
        val r = run(dir, args)
        return GitDiffResponse(path, r.stdout)
    }

    /** [paths] null ise tüm değişiklikler sahnelenir. Kimlik ayarlı değilse git'in hata mesajı aynen döner. */
    suspend fun commit(dir: String, message: String, paths: List<String>?): GitActionResponse {
        checkDir(dir)
        val msg = message.trim()
        if (msg.isEmpty()) throw GitException("bad_request", "Commit mesajı boş olamaz.")
        if (msg.length > MAX_MESSAGE) throw GitException("bad_request", "Commit mesajı çok uzun (en fazla $MAX_MESSAGE karakter).")
        if (msg.contains('\u0000')) throw GitException("bad_request", "Commit mesajı geçersiz karakter içeriyor.")
        if (paths != null) {
            if (paths.isEmpty()) throw GitException("bad_request", "Commit edilecek dosya seçilmedi.")
            paths.forEach(::checkPath)
            run(dir, listOf("add", "-A", "--") + paths)
        } else {
            run(dir, listOf("add", "-A"))
        }
        val r = runner.git(dir, listOf("commit", "-m", msg), DEFAULT_TIMEOUT_MS)
        if (!r.ok) {
            val text = r.combined
            when {
                "nothing to commit" in text || "no changes added" in text ->
                    throw GitException("nothing_to_commit", "Commit edilecek değişiklik yok.", 409, text)
                "Please tell me who you are" in text || "user.email" in text ->
                    throw GitException(
                        "git_identity",
                        "Git kimliği ayarlı değil. Sunucuda bir kez: git config --global user.name \"Ad\" ve " +
                            "git config --global user.email \"posta@ornek.com\"",
                        409,
                        text,
                    )
                else -> throw failure("Commit yapılamadı.", r)
            }
        }
        return GitActionResponse(true, r.combined)
    }

    /** İzlenen dal yoksa `push -u origin HEAD` ile ilk kez gönderir. */
    suspend fun push(dir: String): GitActionResponse {
        val st = status(dir)
        val args = if (st.upstream == null) listOf("push", "-u", "origin", "HEAD") else listOf("push")
        val r = runner.git(dir, args, NETWORK_TIMEOUT_MS)
        if (!r.ok) throw networkFailure("Push yapılamadı.", r)
        return GitActionResponse(true, r.combined)
    }

    /** Yalnızca ileri sarma (fast-forward): birleştirme commit'i ya da çakışma oluşturmaz. */
    suspend fun pull(dir: String): GitActionResponse {
        checkDir(dir)
        val r = runner.git(dir, listOf("pull", "--ff-only"), NETWORK_TIMEOUT_MS)
        if (!r.ok) {
            if ("Not possible to fast-forward" in r.combined || "diverged" in r.combined) {
                throw GitException(
                    "diverged",
                    "Yerel ve uzak dal ayrışmış; otomatik birleştirilemez. Sunucuda terminalden birleştir ya da rebase yap.",
                    409,
                    r.combined,
                )
            }
            throw networkFailure("Pull yapılamadı.", r)
        }
        return GitActionResponse(true, r.combined)
    }

    /**
     * Dal değiştirir. Uzak dal adı verilirse (ör. origin/ozellik) aynı adlı yerel izleyen dal oluşturulur.
     * [create] true ise geçerli konumdan yeni dal açılır.
     */
    suspend fun checkout(dir: String, branch: String, create: Boolean): GitActionResponse {
        checkDir(dir)
        checkBranch(branch)
        val args = when {
            create -> listOf("switch", "-c", branch)
            else -> listOf("switch", branch)
        }
        var r = runner.git(dir, args, DEFAULT_TIMEOUT_MS)
        if (!r.ok && !create && '/' in branch) {
            // "origin/ozellik" gibi uzak dal: yerel izleyen dal oluştur (ya da varsa ona geç).
            val local = branch.substringAfter('/')
            checkBranch(local)
            r = runner.git(dir, listOf("switch", local), DEFAULT_TIMEOUT_MS)
            if (!r.ok) r = runner.git(dir, listOf("switch", "-c", local, "--track", branch), DEFAULT_TIMEOUT_MS)
        }
        if (!r.ok) {
            if ("would be overwritten" in r.combined) {
                throw GitException(
                    "dirty_worktree",
                    "Kaydedilmemiş değişiklikler dal değiştirmeyi engelliyor. Önce commit et.",
                    409,
                    r.combined,
                )
            }
            if ("already exists" in r.combined) throw GitException("branch_exists", "Bu adda bir dal zaten var.", 409, r.combined)
            throw failure("Dal değiştirilemedi.", r)
        }
        return GitActionResponse(true, r.combined)
    }

    // ---- iç yardımcılar ------------------------------------------------------------------------

    private suspend fun run(dir: String, args: List<String>): GitExec {
        val r = runner.git(dir, args, DEFAULT_TIMEOUT_MS)
        if (!r.ok) throw failure("Git komutu başarısız oldu.", r)
        return r
    }

    private fun failure(prefix: String, r: GitExec): GitException {
        val text = r.combined
        return when {
            "not a git repository" in text ->
                GitException("not_a_repo", "Bu klasör bir Git deposu değil.", 404, text)
            "cannot change to" in text || "No such file or directory" in text ->
                GitException("not_found", "Klasör bulunamadı.", 404, text)
            "command not found" in text || r.exitCode == 127 ->
                GitException("git_missing", "Sunucuda git kurulu değil. Ubuntu'da: apt install git", 503, text)
            else -> GitException("git_error", "$prefix ${firstLine(text)}".trim(), 409, text)
        }
    }

    private fun networkFailure(prefix: String, r: GitExec): GitException {
        val text = r.combined
        return when {
            "terminal prompts disabled" in text || "could not read Username" in text || "Permission denied (publickey)" in text ||
                "Authentication failed" in text ->
                GitException(
                    "git_auth",
                    "$prefix Uzak depo kimlik doğrulaması istiyor. Sunucuda bir kez SSH anahtarı ya da kimlik bilgisi kaydedici ayarla.",
                    409,
                    text,
                )
            "rejected" in text && ("fetch first" in text || "non-fast-forward" in text) ->
                GitException("push_rejected", "$prefix Uzak dalda yeni commit'ler var; önce pull yap.", 409, text)
            "No configured push destination" in text || "'origin' does not appear" in text ->
                GitException("no_remote", "$prefix Bu depoda 'origin' adlı uzak depo yok.", 409, text)
            "Could not resolve host" in text || "unable to access" in text ->
                GitException("network", "$prefix Sunucu uzak depoya ulaşamadı (internet bağlantısı?).", 502, text)
            else -> failure(prefix, r)
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 60_000L
        const val SHORT_TIMEOUT_MS = 30_000L
        const val NETWORK_TIMEOUT_MS = 120_000L
        const val MAX_MESSAGE = 5_000

        private val BRANCH_NAME = Regex("^[A-Za-z0-9._/+-]+$")

        internal fun checkDir(dir: String) {
            if (!dir.startsWith("/") || dir.contains('\u0000') || dir.contains('\n')) {
                throw GitException("bad_request", "Depo klasörü mutlak bir yol olmalı (ör. /root/proje).")
            }
        }

        internal fun checkPath(path: String) {
            if (path.isEmpty() || path.contains('\u0000') || path.contains('\n')) {
                throw GitException("bad_request", "Geçersiz dosya yolu.")
            }
        }

        internal fun checkBranch(name: String) {
            if (!BRANCH_NAME.matches(name) || name.startsWith("-") || name.contains("..") || name.endsWith("/") ||
                name.endsWith(".lock") || name.length > 200
            ) {
                throw GitException("bad_request", "Geçersiz dal adı: $name")
            }
        }

        private fun firstLine(text: String) = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        /** `git status --porcelain=v1 -b -z` çıktısı. */
        internal fun parseStatus(dir: String, out: String): GitStatusResponse {
            val parts = out.split('\u0000')
            var branch: String? = null
            var upstream: String? = null
            var ahead = 0
            var behind = 0
            val files = ArrayList<GitFile>()
            var i = 0
            while (i < parts.size) {
                val p = parts[i]
                if (p.isEmpty()) { i++; continue }
                if (p.startsWith("## ")) {
                    val h = parseHeader(p.removePrefix("## "))
                    branch = h.branch; upstream = h.upstream; ahead = h.ahead; behind = h.behind
                    i++
                    continue
                }
                if (p.length < 4) { i++; continue }
                val x = p.substring(0, 1)
                val y = p.substring(1, 2)
                val path = p.substring(3)
                if (x == "R" || x == "C" || y == "R" || y == "C") {
                    // Yeniden adlandırmada eski yol sonraki NUL alanındadır.
                    files += GitFile(path, x, y, parts.getOrNull(i + 1)?.takeIf { it.isNotEmpty() })
                    i += 2
                } else {
                    files += GitFile(path, x, y)
                    i++
                }
            }
            return GitStatusResponse(dir, branch, upstream, ahead, behind, files)
        }

        private data class Header(val branch: String?, val upstream: String?, val ahead: Int, val behind: Int)

        private fun parseHeader(h: String): Header {
            // "No commits yet on main" / "Initial commit on main"
            listOf("No commits yet on ", "Initial commit on ").forEach { prefix ->
                if (h.startsWith(prefix)) return Header(h.removePrefix(prefix).substringBefore("...").trim(), null, 0, 0)
            }
            if (h.startsWith("HEAD (no branch)")) return Header(null, null, 0, 0)
            val track = h.substringAfter(" [", "").removeSuffix("]")
            val names = h.substringBefore(" [")
            val branch = names.substringBefore("...")
            val upstream = names.substringAfter("...", "").takeIf { it.isNotEmpty() }
            val ahead = Regex("ahead (\\d+)").find(track)?.groupValues?.get(1)?.toInt() ?: 0
            val behind = Regex("behind (\\d+)").find(track)?.groupValues?.get(1)?.toInt() ?: 0
            return Header(branch, if (track.contains("gone")) null else upstream, ahead, behind)
        }

        /** `git branch -a --format=%(HEAD)%09%(refname)` çıktısı. `origin/HEAD` gibi simgesel başvurular atlanır. */
        internal fun parseBranches(out: String): List<GitBranch> = out.lineSequence()
            .mapNotNull { line ->
                val tab = line.indexOf('\t')
                if (tab < 0) return@mapNotNull null
                val current = line.substring(0, tab).trim() == "*"
                val ref = line.substring(tab + 1).trim()
                when {
                    ref.startsWith("refs/heads/") -> GitBranch(ref.removePrefix("refs/heads/"), current, remote = false)
                    ref.startsWith("refs/remotes/") && !ref.endsWith("/HEAD") ->
                        GitBranch(ref.removePrefix("refs/remotes/"), current = false, remote = true)
                    else -> null
                }
            }
            .toList()
    }
}
