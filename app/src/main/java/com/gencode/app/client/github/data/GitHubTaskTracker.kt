package com.gencode.app.client.github.data

import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.pairing.BlobStorage
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Gönderilen talimatların Actions çalışmasını ve OpenCode'un açtığı PR'ı izler. Android'den bağımsızdır;
 * GitHubViewModel bunu belirli aralıklarla çağırır.
 */
class GitHubTaskTracker(private val api: GitHubApi) {

    data class Result(val tasks: List<GitHubTask>, val pulls: List<GhPull>?)

    /**
     * [tasks] tek bir repoya ([owner]/[repo]) aittir. İzlenmesi gereken görev yoksa GitHub'a hiç gidilmez ve
     * [Result.pulls] null döner. [workflowId] OpenCode workflow'unun kimliğidir; bilinmiyorsa çalışma aranmaz.
     */
    suspend fun refresh(
        token: String,
        owner: String,
        repo: String,
        workflowId: Long?,
        tasks: List<GitHubTask>,
        nowMillis: Long,
        alwaysLoadPulls: Boolean = false,
    ): Result {
        val pending = tasks.filter { GitHubLogic.needsPolling(it, nowMillis) }
        if (pending.isEmpty() && !alwaysLoadPulls) return Result(tasks, null)

        val runs = if (workflowId != null && pending.any { !GitHubLogic.isTerminal(it.runState) }) {
            val since = pending.filter { !GitHubLogic.isTerminal(it.runState) }
                .mapNotNull { GitHubLogic.runSearchSince(it.commentedAt) }
                .minOrNull()
            api.workflowRuns(token, owner, repo, workflowId, since)
        } else {
            emptyList()
        }
        val pulls = api.openCodePulls(token, owner, repo)

        // En eski görev önce eşleşir; bir çalışma tek bir göreve ait olabilir.
        val claimed = tasks.mapNotNull { it.runId }.toMutableSet()
        val updated = HashMap<Long, GitHubTask>()
        pending.sortedBy { it.commentedAt }.forEach { task ->
            val next = GitHubLogic.updateTask(task, runs, pulls, claimed - setOfNotNull(task.runId))
            next.runId?.let(claimed::add)
            updated[task.commentId] = next
        }
        return Result(tasks.map { updated[it.commentId] ?: it }, pulls)
    }
}

/** Görev listesi (tüm repolar, en yeni önce) düz JSON olarak saklanır; içinde gizli bilgi yoktur. */
class GitHubTaskStore(
    private val storage: BlobStorage,
    private val json: Json = GenCodeJson.instance,
) {
    private val serializer = ListSerializer(GitHubTask.serializer())

    fun read(): List<GitHubTask> = try {
        storage.read()?.takeIf { it.isNotBlank() }?.let { json.decodeFromString(serializer, it) } ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    fun write(tasks: List<GitHubTask>) {
        storage.write(json.encodeToString(serializer, tasks.take(GitHubLogic.MAX_TASKS)))
    }

    fun clear() = storage.write("")
}
