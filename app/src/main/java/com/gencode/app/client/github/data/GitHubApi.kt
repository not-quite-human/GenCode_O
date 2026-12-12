package com.gencode.app.client.github.data

import com.gencode.app.client.files.data.awaitUseResponse
import com.gencode.app.core.api.GenCodeJson
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * GitHub REST API istemcisi. Kumanda doğrudan api.github.com ile konuşur; GenCode sunucusu (tablet) aradan çıkmaz.
 * Token yalnızca `Authorization` başlığında gider, asla loglanmaz.
 */
class GitHubApi(
    private val client: OkHttpClient = defaultClient(),
    baseUrl: String = "https://api.github.com",
    private val json: Json = GenCodeJson.instance,
) {
    private val base = baseUrl.trimEnd('/')

    /** Token'ı doğrular: sahibini ve (varsa) son kullanma tarihini döndürür. */
    suspend fun account(token: String): GitHubAccount =
        call(token, url("/user"), forRepo = false) { response, body ->
            GitHubAccount(
                user = decode(GhUser.serializer(), body),
                expiresAtMillis = GitHubLogic.parseExpiry(response.header(EXPIRY_HEADER)),
            )
        }

    /**
     * Token'ın erişebildiği repolar. Fine-grained token'da bu, token oluşturulurken seçilen repolardır.
     * En fazla [maxPages] sayfa (sayfa başına 100) okunur.
     */
    suspend fun repos(token: String, maxPages: Int = 10): List<GhRepo> {
        val out = ArrayList<GhRepo>()
        var next: HttpUrl? = url("/user/repos", "per_page" to "100", "sort" to "pushed")
        var pages = 0
        while (next != null && pages < maxPages) {
            val (items, link) = call(token, next, forRepo = false) { response, body ->
                decode(ListSerializer(GhRepo.serializer()), body) to response.header("Link")
            }
            out += items
            pages++
            next = GitHubLogic.nextPageUrl(link)?.toHttpUrl()
        }
        return GitHubLogic.sortRepos(out)
    }

    /** Repodaki workflow'lar (Actions okuma izni gerekir; Contents izni gerekmez). */
    suspend fun workflows(token: String, owner: String, repo: String): List<GhWorkflow> =
        call(token, url("/repos/$owner/$repo/actions/workflows", "per_page" to "100"), forRepo = true) { _, body ->
            decode(GhWorkflowList.serializer(), body).workflows
        }

    /**
     * Seçili repodaki OpenCode workflow durumu. 403 "izin yok" ayrı bir durumdur: kullanıcıya token'a
     * Actions okuma izni vermesi söylenir.
     */
    suspend fun openCodeWorkflowStatus(token: String, owner: String, repo: String): WorkflowStatus = try {
        GitHubLogic.workflowStatus(workflows(token, owner, repo))
    } catch (e: GitHubException) {
        if (e.status == 403 && !e.rateLimited) WorkflowStatus.NoActionsPermission else WorkflowStatus.Failed(e.userMessage)
    }

    /**
     * Repodaki açık issue ve PR'lar (en son güncellenen önce). GitHub bu uçta PR'ları da issue olarak döndürür;
     * [GhIssue.isPullRequest] ayırır.
     */
    suspend fun openItems(token: String, owner: String, repo: String, perPage: Int = 50): List<GhIssue> =
        call(
            token,
            url("/repos/$owner/$repo/issues", "state" to "open", "sort" to "updated", "direction" to "desc", "per_page" to perPage.toString()),
            forRepo = true,
        ) { _, body -> decode(ListSerializer(GhIssue.serializer()), body) }

    /** Issue ya da PR'a yorum atar (Issues/Pull requests yazma izni gerekir). */
    suspend fun postComment(token: String, owner: String, repo: String, number: Int, body: String): GhComment =
        call(
            token,
            url("/repos/$owner/$repo/issues/$number/comments"),
            forRepo = true,
            post = json.encodeToString(GhCommentRequest.serializer(), GhCommentRequest(body)),
        ) { _, text -> decode(GhComment.serializer(), text) }

    /**
     * Workflow'un yorumla tetiklenen çalışmaları, [createdSince] (ISO-8601) ve sonrası. En yeni önce gelir.
     */
    suspend fun workflowRuns(
        token: String,
        owner: String,
        repo: String,
        workflowId: Long,
        createdSince: String?,
        perPage: Int = 30,
    ): List<GhWorkflowRun> {
        val query = buildList {
            add("event" to "issue_comment")
            add("per_page" to perPage.toString())
            createdSince?.let { add("created" to ">=$it") }
        }
        return call(token, url("/repos/$owner/$repo/actions/workflows/$workflowId/runs", *query.toTypedArray()), forRepo = true) { _, body ->
            decode(GhWorkflowRunList.serializer(), body).workflowRuns
        }
    }

    /** Repodaki son PR'lardan OpenCode'un açtıkları (en yeni önce). */
    suspend fun openCodePulls(token: String, owner: String, repo: String, perPage: Int = 30): List<GhPull> =
        call(
            token,
            url("/repos/$owner/$repo/pulls", "state" to "all", "sort" to "created", "direction" to "desc", "per_page" to perPage.toString()),
            forRepo = true,
        ) { _, body -> decode(ListSerializer(GhPull.serializer()), body).filter(GitHubLogic::isOpenCodePull) }

    private fun url(path: String, vararg query: Pair<String, String>): HttpUrl =
        (base + path).toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()

    private fun <T> decode(strategy: DeserializationStrategy<T>, body: String): T = try {
        json.decodeFromString(strategy, body)
    } catch (e: SerializationException) {
        throw GitHubException(-1, "GitHub'ın yanıtı okunamadı.")
    } catch (e: IllegalArgumentException) {
        throw GitHubException(-1, "GitHub'ın yanıtı okunamadı.")
    }

    private suspend fun <T> call(
        token: String,
        url: HttpUrl,
        forRepo: Boolean,
        post: String? = null,
        read: (Response, String) -> T,
    ): T {
        val request = Request.Builder()
            .url(url)
            .apply { if (post != null) post(post.toRequestBody(JSON_TYPE)) }
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", API_VERSION)
            .build()
        return try {
            client.newCall(request).awaitUseResponse { response ->
                val body = response.body.string()
                if (!response.isSuccessful) {
                    val ghMessage = try {
                        json.decodeFromString(GhError.serializer(), body).message
                    } catch (_: Exception) {
                        null
                    }
                    val remaining = response.header("x-ratelimit-remaining")
                    throw GitHubException(
                        response.code,
                        GitHubLogic.errorMessage(response.code, ghMessage, remaining, forRepo),
                        rateLimited = remaining == "0",
                    )
                }
                read(response, body)
            }
        } catch (e: IOException) {
            throw GitHubException(0, "GitHub'a ulaşılamadı. İnternet bağlantını kontrol et.")
        }
    }

    companion object {
        const val API_VERSION = "2022-11-28"
        const val EXPIRY_HEADER = "github-authorization-token-expiration"
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}
