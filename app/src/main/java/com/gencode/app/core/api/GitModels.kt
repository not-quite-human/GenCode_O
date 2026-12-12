package com.gencode.app.core.api

import kotlinx.serialization.Serializable

/**
 * Git ekranı (`/api/git/...`). Tüm istekler sunucudaki deponun mutlak yolunu ([dir]) taşır; yol
 * sunucunun Linux ortamındaki (proot Ubuntu) yoldur, ör. `/root/proje`.
 */

/** `git status --porcelain` satırı. [index] / [worktree] tek harflik durum kodlarıdır (M, A, D, R, ?, U, boşluk). */
@Serializable
data class GitFile(
    val path: String,
    val index: String,
    val worktree: String,
    /** Yeniden adlandırmada eski yol. */
    val origPath: String? = null,
) {
    val untracked: Boolean get() = index == "?"
    val staged: Boolean get() = index != " " && index != "?"
    val conflicted: Boolean get() = index == "U" || worktree == "U" || (index == "A" && worktree == "A") || (index == "D" && worktree == "D")
}

@Serializable
data class GitStatusResponse(
    val dir: String,
    /** Geçerli dal; ayrık HEAD'de null. */
    val branch: String? = null,
    /** İzlenen uzak dal (ör. origin/main); yoksa null. */
    val upstream: String? = null,
    val ahead: Int = 0,
    val behind: Int = 0,
    val files: List<GitFile> = emptyList(),
)

@Serializable
data class GitBranch(val name: String, val current: Boolean = false, val remote: Boolean = false)

@Serializable
data class GitBranchesResponse(val branches: List<GitBranch>)

@Serializable
data class GitDiffResponse(val path: String, val diff: String)

@Serializable
data class GitDirRequest(val dir: String)

/** [paths] null ise tüm değişiklikler (`git add -A`) commit edilir. */
@Serializable
data class GitCommitRequest(val dir: String, val message: String, val paths: List<String>? = null)

@Serializable
data class GitCheckoutRequest(val dir: String, val branch: String, val create: Boolean = false)

/** Commit / push / pull / dal değiştirme sonucu: git'in çıktısı (kullanıcıya gösterilir). */
@Serializable
data class GitActionResponse(val ok: Boolean, val output: String)
