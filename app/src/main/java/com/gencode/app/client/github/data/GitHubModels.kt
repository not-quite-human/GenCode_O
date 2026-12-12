package com.gencode.app.client.github.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** GitHub REST API yanıtlarının GenCode'un kullandığı kısmı. Bilinmeyen alanlar yok sayılır. */

@Serializable
data class GhUser(
    val login: String,
    val name: String? = null,
)

@Serializable
data class GhOwner(val login: String)

@Serializable
data class GhRepo(
    val id: Long,
    val name: String,
    @SerialName("full_name") val fullName: String,
    val owner: GhOwner,
    @SerialName("private") val isPrivate: Boolean = false,
    @SerialName("default_branch") val defaultBranch: String? = null,
    @SerialName("html_url") val htmlUrl: String,
    val description: String? = null,
    @SerialName("pushed_at") val pushedAt: String? = null,
)

@Serializable
data class GhWorkflow(
    val id: Long,
    val name: String,
    val path: String,
    /** `active`, `disabled_manually`, `disabled_inactivity`... */
    val state: String,
    @SerialName("html_url") val htmlUrl: String? = null,
)

@Serializable
data class GhWorkflowList(
    @SerialName("total_count") val totalCount: Int = 0,
    val workflows: List<GhWorkflow> = emptyList(),
)

@Serializable
internal data class GhError(val message: String? = null)

/** Token doğrulamasının sonucu. */
data class GitHubAccount(
    val user: GhUser,
    /** Token'ın son kullanma zamanı (epoch ms); GitHub bildirmediyse (süresiz token) null. */
    val expiresAtMillis: Long?,
)

/** Seçili repoda OpenCode workflow'unun durumu. */
sealed interface WorkflowStatus {
    data object Checking : WorkflowStatus

    /** `.github/workflows/opencode.yml` var. [active] false ise workflow GitHub'da kapatılmış. */
    data class Found(val workflow: GhWorkflow, val active: Boolean) : WorkflowStatus

    /** Repoda OpenCode workflow'u yok: kurulum adımları gösterilir. */
    data object Missing : WorkflowStatus

    /** Token'ın bu repoda Actions okuma izni yok. */
    data object NoActionsPermission : WorkflowStatus

    data class Failed(val message: String) : WorkflowStatus
}

/** GitHub'dan gelen, kullanıcıya gösterilebilir hata. [status] 0 ise ağ hatasıdır. */
class GitHubException(
    val status: Int,
    val userMessage: String,
    /** true: GitHub istek sınırı doldu (izin sorunu değil). */
    val rateLimited: Boolean = false,
) : Exception(userMessage)

/** `pull_request` alanı yalnızca issue listesindeki PR'larda bulunur. */
@Serializable
data class GhPullRef(@SerialName("html_url") val htmlUrl: String? = null)

/** Açık issue ya da PR (`GET /repos/{o}/{r}/issues` ikisini birlikte döndürür). */
@Serializable
data class GhIssue(
    val id: Long,
    val number: Int,
    val title: String,
    @SerialName("html_url") val htmlUrl: String,
    val state: String = "open",
    val user: GhOwner? = null,
    @SerialName("pull_request") val pullRequest: GhPullRef? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
) {
    val isPullRequest: Boolean get() = pullRequest != null
}

@Serializable
data class GhComment(
    val id: Long,
    @SerialName("html_url") val htmlUrl: String,
    @SerialName("created_at") val createdAt: String,
    val body: String? = null,
)

@Serializable
internal data class GhCommentRequest(val body: String)

@Serializable
data class GhWorkflowRun(
    val id: Long,
    /** `queued`, `in_progress`, `completed`, `waiting`, `requested`, `pending`. */
    val status: String? = null,
    /** `success`, `failure`, `cancelled`, `skipped`, `timed_out`... (yalnızca `completed` iken). */
    val conclusion: String? = null,
    @SerialName("html_url") val htmlUrl: String,
    @SerialName("created_at") val createdAt: String,
    val event: String? = null,
)

@Serializable
data class GhWorkflowRunList(
    @SerialName("total_count") val totalCount: Int = 0,
    @SerialName("workflow_runs") val workflowRuns: List<GhWorkflowRun> = emptyList(),
)

@Serializable
data class GhBranchRef(val ref: String)

@Serializable
data class GhPull(
    val id: Long,
    val number: Int,
    val title: String,
    @SerialName("html_url") val htmlUrl: String,
    /** `open` ya da `closed`. */
    val state: String,
    val user: GhOwner? = null,
    val head: GhBranchRef? = null,
    val body: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("merged_at") val mergedAt: String? = null,
)

/** OpenCode Actions çalışmasının kullanıcıya gösterilen durumu. */
@Serializable
enum class RunState { WAITING, RUNNING, SUCCESS, FAILED }

/**
 * Kullanıcının bir issue/PR'a gönderdiği talimat ve izlenen sonucu. Telefonda saklanır (token değil, yalnızca
 * herkese açık GitHub bağlantıları ve durum).
 */
@Serializable
data class GitHubTask(
    /** `owner/name`. */
    val repo: String,
    val number: Int,
    val title: String,
    val isPullRequest: Boolean,
    val instruction: String,
    val commentId: Long,
    val commentUrl: String,
    /** Yorumun GitHub'daki oluşturulma zamanı (ISO-8601). */
    val commentedAt: String,
    val runId: Long? = null,
    val runUrl: String? = null,
    val runState: RunState = RunState.WAITING,
    /** "failure", "cancelled", "timed_out"... yalnızca [RunState.FAILED] iken. */
    val runConclusion: String? = null,
    val prNumber: Int? = null,
    val prUrl: String? = null,
)
