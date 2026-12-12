package com.gencode.app.client.chat.data

import com.gencode.app.core.api.AbortResponse
import com.gencode.app.core.api.ApiError
import com.gencode.app.core.api.ApiPaths
import com.gencode.app.core.api.CreateSessionRequest
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.FormReplyRequest
import com.gencode.app.core.api.FormReplyResponse
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.PermissionReplyRequest
import com.gencode.app.core.api.PermissionReplyResponse
import com.gencode.app.core.api.PromptRequest
import com.gencode.app.core.api.PromptResponse
import com.gencode.app.core.api.DiffScope
import com.gencode.app.core.api.SessionDiffResponse
import com.gencode.app.core.api.SessionHistoryResponse
import com.gencode.app.core.api.SessionInfo
import com.gencode.app.core.api.SessionListResponse
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.SerializationException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Sunucu hatası ya da ağ hatası. [userMessage] kullanıcıya gösterilebilir (sunucunun Türkçe mesajı ya da genel metin).
 * [code] HTTP durumu; ağ hatasında null.
 */
class ApiException(
    val code: Int?,
    val userMessage: String,
    val retryAfterSeconds: Int? = null,
    cause: Throwable? = null,
) : IOException(userMessage, cause)

/** GenCode REST API'sinin sohbetle ilgili uçları (Bearer token ile). */
class ChatApi(baseClient: OkHttpClient = OkHttpClient(), callTimeoutSeconds: Long = 30) {

    private val client = baseClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(maxOf(20, callTimeoutSeconds), TimeUnit.SECONDS)
        .callTimeout(callTimeoutSeconds, TimeUnit.SECONDS)
        .build()

    private val json = GenCodeJson.instance
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun listSessions(ep: ChatEndpoint, limit: Int = 100): List<SessionInfo> =
        get(ep, "${ApiPaths.SESSIONS}?limit=$limit", SessionListResponse.serializer()).sessions

    suspend fun createSession(ep: ChatEndpoint, title: String? = null, directory: String? = null): SessionInfo =
        post(ep, ApiPaths.SESSIONS, CreateSessionRequest.serializer(), CreateSessionRequest(title = title, directory = directory), SessionInfo.serializer())

    suspend fun prompt(ep: ChatEndpoint, sessionId: String, text: String, model: ModelRef? = null): PromptResponse =
        post(ep, ApiPaths.prompt(sessionId), PromptRequest.serializer(), PromptRequest(text = text, model = model), PromptResponse.serializer())

    /** Oturumun geçmişi (OpenCode'da saklanan son [limit] mesaj + bekleyen soru/izinler). */
    suspend fun history(ep: ChatEndpoint, sessionId: String, limit: Int = 200): SessionHistoryResponse =
        get(ep, "${ApiPaths.messages(sessionId)}?limit=$limit", SessionHistoryResponse.serializer())

    /** Yapay zekânın oturumda (ya da son turda) değiştirdiği dosyalar. */
    suspend fun diff(ep: ChatEndpoint, sessionId: String, scope: DiffScope): SessionDiffResponse {
        val q = if (scope == DiffScope.TURN) "turn" else "session"
        return get(ep, "${ApiPaths.diff(sessionId)}?scope=$q", SessionDiffResponse.serializer())
    }

    /** Bağlam doluluğu, token ve maliyet. */
    suspend fun usage(ep: ChatEndpoint, sessionId: String): com.gencode.app.core.api.SessionUsage =
        get(ep, ApiPaths.usage(sessionId), com.gencode.app.core.api.SessionUsage.serializer())

    suspend fun deleteSession(ep: ChatEndpoint, sessionId: String) {
        val req = request(ep, "${ApiPaths.SESSIONS}/$sessionId").delete().build()
        try {
            client.newCall(req).awaitUse { response ->
                val text = response.body.string()
                if (!response.isSuccessful) throw toApiException(response, text)
            }
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            throw ApiException(null, "Sunucuya ulaşılamadı. Sunucu açık mı, Tailscale bağlı mı?", cause = e)
        }
    }

    /** @return false: çalışan bir iş yoktu. */
    suspend fun abort(ep: ChatEndpoint, sessionId: String): Boolean =
        postEmpty(ep, ApiPaths.abort(sessionId), AbortResponse.serializer()).aborted

    suspend fun replyPermission(
        ep: ChatEndpoint,
        sessionId: String,
        permissionId: String,
        decision: PermissionDecision,
    ): PermissionReplyResponse = post(
        ep, ApiPaths.permission(permissionId),
        PermissionReplyRequest.serializer(), PermissionReplyRequest(decision, sessionId),
        PermissionReplyResponse.serializer(),
    )

    suspend fun replyForm(
        ep: ChatEndpoint,
        sessionId: String,
        formId: String,
        answer: JsonObject?,
    ): FormReplyResponse = post(
        ep, ApiPaths.form(formId),
        FormReplyRequest.serializer(), FormReplyRequest(answer = answer, cancel = answer == null, sessionId = sessionId),
        FormReplyResponse.serializer(),
    )

    // ---- iç (aynı modüldeki diğer API sarmalayıcıları da kullanır, ör. ModelsApi) -------------------

    internal suspend fun <T> get(ep: ChatEndpoint, path: String, res: KSerializer<T>): T =
        execute(request(ep, path).get().build(), res)

    internal suspend fun <B, T> post(ep: ChatEndpoint, path: String, req: KSerializer<B>, body: B, res: KSerializer<T>): T =
        execute(request(ep, path).post(json.encodeToString(req, body).toRequestBody(jsonType)).build(), res)

    internal suspend fun <B, T> put(ep: ChatEndpoint, path: String, req: KSerializer<B>, body: B, res: KSerializer<T>): T =
        execute(request(ep, path).put(json.encodeToString(req, body).toRequestBody(jsonType)).build(), res)

    /** Gövdesiz (204) yanıt bekleyen PUT. */
    internal suspend fun <B> putNoContent(ep: ChatEndpoint, path: String, req: KSerializer<B>, body: B) =
        executeNoContent(request(ep, path).put(json.encodeToString(req, body).toRequestBody(jsonType)).build())

    internal suspend fun deleteNoContent(ep: ChatEndpoint, path: String) = executeNoContent(request(ep, path).delete().build())

    private suspend fun executeNoContent(request: Request) {
        try {
            client.newCall(request).awaitUse { response ->
                val text = response.body.string()
                if (!response.isSuccessful) throw toApiException(response, text)
            }
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            throw ApiException(null, "Sunucuya ulaşılamadı. Sunucu açık mı, Tailscale bağlı mı?", cause = e)
        }
    }

    internal suspend fun <T> postEmpty(ep: ChatEndpoint, path: String, res: KSerializer<T>): T =
        execute(request(ep, path).post("{}".toRequestBody(jsonType)).build(), res)

    private fun request(ep: ChatEndpoint, path: String) = Request.Builder()
        .url(ep.baseUrl.trimEnd('/') + path)
        .header("Authorization", "Bearer ${ep.token}")
        .header("Accept", "application/json")

    private suspend fun <T> execute(request: Request, res: KSerializer<T>): T {
        try {
            return client.newCall(request).awaitUse { response ->
                val text = response.body.string()
                if (!response.isSuccessful) throw toApiException(response, text)
                try {
                    json.decodeFromString(res, text)
                } catch (e: SerializationException) {
                    throw ApiException(response.code, "Sunucudan beklenmeyen bir yanıt geldi.", cause = e)
                }
            }
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            throw ApiException(null, "Sunucuya ulaşılamadı. Sunucu açık mı, Tailscale bağlı mı?", cause = e)
        }
    }

    private fun toApiException(response: Response, body: String): ApiException {
        val err = try {
            json.decodeFromString(ApiError.serializer(), body)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        val retry = err?.retryAfterSeconds ?: response.header("Retry-After")?.toIntOrNull()
        val message = err?.message ?: when (response.code) {
            401 -> "Token reddedildi. Sunucuyu yeniden eşleştir."
            else -> "Sunucu hata döndürdü (HTTP ${response.code})."
        }
        return ApiException(response.code, message, retry)
    }
}

/** Çağrıyı askıya alarak bekler; iptal edilirse HTTP çağrısı da iptal olur. Yanıt her durumda kapatılır. */
private suspend fun <T> Call.awaitUse(block: (Response) -> T): T = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            val value = try {
                response.use(block)
            } catch (t: Throwable) {
                if (cont.isActive) cont.resumeWithException(t)
                return
            }
            if (cont.isActive) cont.resume(value)
        }
    })
}
