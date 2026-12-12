package com.gencode.app.server.proxy

import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.CreateSessionRequest
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.ProviderInfo
import com.gencode.app.core.api.PromptDelivery
import com.gencode.app.core.api.PromptRequest
import com.gencode.app.core.api.PromptResponse
import com.gencode.app.core.api.FileChange
import com.gencode.app.core.api.SessionHistoryResponse
import com.gencode.app.core.api.SessionInfo
import com.gencode.app.core.api.SessionUsage
import com.gencode.app.core.api.TokenUsage
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.accept
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.io.IOException
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * [OpenCodeGateway]'in OpenCode v2 HTTP API'si karşılığı.
 *
 * Kullanılan uçlar (kaynak: opencode `packages/protocol/openapi.json`; `opencode serve` v2 API'sini sunar):
 *
 * | GenCode işlemi    | OpenCode                                                   |
 * |-------------------|------------------------------------------------------------|
 * | listSessions      | `GET  /api/session?limit&directory&search`                 |
 * | createSession     | `POST /api/session`                                        |
 * | prompt (model)    | `POST /api/session/{id}/model` → 204                       |
 * | prompt            | `POST /api/session/{id}/prompt` (ajanı başlatır, kuyruğa alınca döner) |
 * | sessionHistory    | `GET  /api/session/{id}/message?limit&order=desc`          |
 * | sessionDiff       | `GET  /api/session/{id}/diff?from&to&context`              |
 * | sessionUsage      | `GET  /api/session/{id}` + `GET /api/experimental/session/{id}/context/usage` |
 * | abort             | `POST /api/session/{id}/interrupt` → `{interrupted}`       |
 * | replyPermission   | `POST /api/session/{id}/permission/{requestID}/reply`      |
 * | pending izinler   | `GET  /api/permission/request`                             |
 * | replyForm         | `POST /api/session/{id}/form/{formID}/reply` `{answer}`     |
 * | cancelForm        | `DELETE /api/session/{id}/form/{formID}`                   |
 * | bekleyen sorular  | `GET  /api/form`                                           |
 * | saveApiKey        | `POST /api/credential` `{integrationID, value:{type:key}}` |
 * | listModels        | `GET  /api/model` + `GET /api/provider` (sağlayıcı adları)  |
 */
private const val DIFF_CONTEXT_LINES = 3

class HttpOpenCodeGateway(
    private val client: HttpClient,
    private val endpoint: OpenCodeEndpoint,
) : OpenCodeGateway {

    override suspend fun listSessions(limit: Int?, directory: String?, search: String?): List<SessionInfo> {
        val query = buildList {
            limit?.let { add("limit" to it.toString()) }
            directory?.let { add("directory" to it) }
            search?.let { add("search" to it) }
        }
        val data = envelopeData(call(HttpMethod.Get, "/api/session", query)) as? JsonArray
            ?: throw OpenCodeProtocolException("Oturum listesi beklenen biçimde değil")
        return data.mapNotNull { (it as? JsonObject)?.let(OpenCodeMapper::session) }
    }

    override suspend fun createSession(request: CreateSessionRequest): SessionInfo {
        val body = buildJsonObject {
            request.title?.let { put("title", it) }
            request.agent?.let { put("agent", it) }
            request.parentId?.let { put("parentID", it) }
            request.model?.let { put("model", OpenCodeMapper.modelBody(it)) }
            request.directory?.let { dir -> put("location", buildJsonObject { put("directory", dir) }) }
        }
        val data = envelopeData(call(HttpMethod.Post, "/api/session", body = body)) as? JsonObject
        return data?.let(OpenCodeMapper::session)
            ?: throw OpenCodeProtocolException("Yeni oturum yanıtı beklenen biçimde değil")
    }

    override suspend fun prompt(sessionId: String, request: PromptRequest): PromptResponse {
        val sid = seg(sessionId)
        request.model?.let { model ->
            call(HttpMethod.Post, "/api/session/$sid/model", body = buildJsonObject { put("model", OpenCodeMapper.modelBody(model)) })
        }
        val body = buildJsonObject {
            put("text", request.text)
            request.delivery?.let { put("delivery", if (it == PromptDelivery.STEER) "steer" else "queue") }
        }
        val data = envelopeData(call(HttpMethod.Post, "/api/session/$sid/prompt", body = body)) as? JsonObject
        val messageId = data?.str("id") ?: throw OpenCodeProtocolException("Yönerge yanıtı beklenen biçimde değil")
        return PromptResponse(sessionId = sessionId, messageId = messageId)
    }

    override suspend fun sessionHistory(sessionId: String, limit: Int): SessionHistoryResponse {
        val root = call(
            HttpMethod.Get, "/api/session/${seg(sessionId)}/message",
            query = listOf("limit" to limit.toString(), "order" to "desc"),
        ) as? JsonObject
        val data = root?.get("data") as? JsonArray
            ?: throw OpenCodeProtocolException("Mesaj listesi beklenen biçimde değil")
        // order=desc: ilk sayfa en yeni mesajlardır; `cursor.next` daha eskilerin olduğunu söyler.
        val hasMore = root.obj("cursor")?.str("next") != null
        return SessionHistoryResponse(sessionId, OpenCodeHistory.entries(sessionId, data), hasMore)
    }

    override suspend fun sessionDiff(sessionId: String, wholeSession: Boolean): List<FileChange> {
        val sid = seg(sessionId)
        val query = mutableListOf("context" to DIFF_CONTEXT_LINES.toString())
        if (wholeSession) {
            // Oturumun ilk ve son yönergesi arasındaki tüm turlar.
            val first = firstUserMessageId(sid, "asc") ?: return emptyList()
            val last = firstUserMessageId(sid, "desc") ?: first
            query += "from" to first
            if (last != first) query += "to" to last
        }
        val data = envelopeData(call(HttpMethod.Get, "/api/session/$sid/diff", query)) as? JsonArray
            ?: throw OpenCodeProtocolException("Değişiklik listesi beklenen biçimde değil")
        return data.mapNotNull { (it as? JsonObject)?.let(OpenCodeMapper::fileChange) }
    }

    /** [order] `asc`: oturumun ilk, `desc`: son kullanıcı yönergesinin kimliği. */
    private suspend fun firstUserMessageId(sid: String, order: String): String? {
        val data = envelopeData(
            call(HttpMethod.Get, "/api/session/$sid/message", listOf("type" to "user", "order" to order, "limit" to "1")),
        ) as? JsonArray
        return (data?.firstOrNull() as? JsonObject)?.str("id")
    }

    override suspend fun sessionUsage(sessionId: String): SessionUsage {
        val sid = seg(sessionId)
        val info = envelopeData(call(HttpMethod.Get, "/api/session/$sid")) as? JsonObject
            ?: throw OpenCodeProtocolException("Oturum bilgisi beklenen biçimde değil")
        // Bağlam penceresi deneysel bir uçtan gelir: yoksa / değişirse yalnızca maliyet ve token'lar gösterilir.
        val window = try {
            (envelopeData(call(HttpMethod.Get, "/api/experimental/session/$sid/context/usage")) as? JsonObject)?.obj("window")
        } catch (e: CancellationException) {
            throw e
        } catch (_: OpenCodeHttpException) {
            null
        } catch (_: OpenCodeProtocolException) {
            null
        }
        return SessionUsage(
            sessionId = sessionId,
            contextTokens = window?.long("measured"),
            contextLimit = window?.long("limit")?.takeIf { it > 0 },
            cost = info.double("cost"),
            tokens = info.obj("tokens")?.let(OpenCodeMapper::tokens),
            model = window?.obj("model")?.let(OpenCodeMapper::modelRef) ?: info.obj("model")?.let(OpenCodeMapper::modelRef),
        )
    }

    override suspend fun deleteSession(sessionId: String) {
        call(HttpMethod.Delete, "/api/session/${seg(sessionId)}")
    }

    override suspend fun abort(sessionId: String): Boolean {
        val result = call(HttpMethod.Post, "/api/session/${seg(sessionId)}/interrupt") as? JsonObject
        return (result?.get("interrupted") as? JsonPrimitive)?.booleanOrNull ?: false
    }

    override suspend fun replyPermission(sessionId: String, permissionId: String, decision: PermissionDecision) {
        val reply = when (decision) {
            PermissionDecision.ONCE -> "once"
            PermissionDecision.ALWAYS -> "always"
            PermissionDecision.REJECT -> "reject"
        }
        call(
            HttpMethod.Post,
            "/api/session/${seg(sessionId)}/permission/${seg(permissionId)}/reply",
            body = buildJsonObject { put("decision", reply) },
        )
    }

    override suspend fun listPendingPermissions(): List<GenCodeEvent.PermissionAsked> {
        val data = envelopeData(call(HttpMethod.Get, "/api/permission/request")) as? JsonArray ?: return emptyList()
        return data.mapNotNull { (it as? JsonObject)?.let(OpenCodeMapper::pendingPermission) }
    }

    override suspend fun replyForm(sessionId: String, formId: String, answer: JsonObject) {
        call(
            HttpMethod.Post,
            "/api/session/${seg(sessionId)}/form/${seg(formId)}/reply",
            body = buildJsonObject { put("answer", answer) },
        )
    }

    override suspend fun cancelForm(sessionId: String, formId: String) {
        call(HttpMethod.Delete, "/api/session/${seg(sessionId)}/form/${seg(formId)}")
    }

    override suspend fun listPendingForms(): List<GenCodeEvent.FormAsked> {
        val data = envelopeData(call(HttpMethod.Get, "/api/form")) as? JsonArray ?: return emptyList()
        return data.mapNotNull { (it as? JsonObject)?.let(OpenCodeForms::asked) }
    }

    override suspend fun listProviders(): List<ProviderInfo> {
        val data = envelopeData(call(HttpMethod.Get, "/api/provider")) as? JsonArray
            ?: throw OpenCodeProtocolException("Sağlayıcı listesi beklenen biçimde değil")
        return data.mapNotNull { (it as? JsonObject)?.let(OpenCodeMapper::provider) }
            .distinctBy { it.id }
            .sortedBy { it.name.lowercase() }
    }

    override suspend fun saveApiKey(providerId: String, apiKey: String, label: String?): String {
        // Kimlik bilgisi entegrasyona bağlıdır; çoğu sağlayıcıda kimlikler aynıdır, değilse sağlayıcı kaydından bul.
        val integrationId = try {
            (envelopeData(call(HttpMethod.Get, "/api/provider")) as? JsonArray)
                ?.mapNotNull { it as? JsonObject }
                ?.firstOrNull { it.str("id") == providerId }
                ?.str("integrationID")
        } catch (e: CancellationException) {
            throw e
        } catch (_: OpenCodeException) {
            null
        } ?: providerId
        call(
            HttpMethod.Post,
            "/api/credential",
            body = buildJsonObject {
                put("integrationID", integrationId)
                label?.let { put("label", it) }
                put("value", buildJsonObject {
                    put("type", "key")
                    put("key", apiKey)
                })
                put("activate", true)
            },
        )
        return integrationId
    }

    override suspend fun listModels(): List<AvailableModel> {
        val models = envelopeData(call(HttpMethod.Get, "/api/model")) as? JsonArray
            ?: throw OpenCodeProtocolException("Model listesi beklenen biçimde değil")
        // Sağlayıcı adları yalnızca görünüm içindir: alınamazsa kimlikle yetin.
        val providerNames = try {
            (envelopeData(call(HttpMethod.Get, "/api/provider")) as? JsonArray)
                ?.mapNotNull { it as? JsonObject }
                ?.mapNotNull { p -> p.str("id")?.let { id -> id to (p.str("name") ?: id) } }
                ?.toMap()
                .orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: OpenCodeException) {
            emptyMap()
        }
        return models.mapNotNull { (it as? JsonObject)?.let { o -> OpenCodeMapper.availableModel(o, providerNames) } }
    }

    // ---- iç yardımcılar ------------------------------------------------------------------------

    /** Yol parçasını güvenle kodlar (kimlikler istemciden geldiği için `../` gibi girdiler yolu bozamaz). */
    private fun seg(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun envelopeData(element: JsonElement?): JsonElement? = (element as? JsonObject)?.get("data")?.takeIf { it !is JsonNull }

    /** İsteği yapar; 2xx ise gövdeyi (yoksa null) döndürür, değilse uygun [OpenCodeException]'ı fırlatır. */
    private suspend fun call(
        httpMethod: HttpMethod,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        body: JsonObject? = null,
    ): JsonElement? {
        val response = try {
            client.request(endpoint.url(path)) {
                method = httpMethod
                query.forEach { (k, v) -> parameter(k, v) }
                endpoint.authorization()?.let { header(HttpHeaders.Authorization, it) }
                accept(ContentType.Application.Json)
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(GenCodeJson.instance.encodeToString(JsonObject.serializer(), body))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpRequestTimeoutException) {
            throw OpenCodeUnavailableException(e)
        } catch (e: IOException) {
            throw OpenCodeUnavailableException(e)
        }
        val text = response.bodyAsText()
        if (response.status.isSuccess()) {
            if (text.isBlank()) return null
            return try {
                GenCodeJson.instance.parseToJsonElement(text)
            } catch (e: IllegalArgumentException) {
                throw OpenCodeProtocolException("OpenCode geçersiz JSON döndürdü", e)
            }
        }
        throw errorFor(response.status.value, text)
    }

    private fun errorFor(status: Int, text: String): OpenCodeException {
        if (status == 401) return OpenCodeAuthException()
        val obj = try {
            GenCodeJson.instance.parseToJsonElement(text) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
        val message = obj?.str("message") ?: text.take(300).ifBlank { "HTTP $status" }
        return OpenCodeHttpException(status, obj?.str("_tag"), message)
    }
}

/** OpenCode JSON'u ↔ GenCode modelleri eşleştirmesi. Alan adları `openapi.json` şemalarından alınmıştır. */
internal object OpenCodeMapper {

    /** `Session.Info` → [SessionInfo]. Kimliği olmayan kayıt null döner. */
    fun session(o: JsonObject): SessionInfo? {
        val id = o.str("id") ?: return null
        val time = o.obj("time")
        return SessionInfo(
            id = id,
            title = o.str("title"),
            directory = o.obj("location")?.str("directory"),
            projectId = o.str("projectID"),
            parentId = o.str("parentID"),
            agent = o.str("agent"),
            model = o.obj("model")?.let(::modelRef),
            createdAt = time?.long("created") ?: 0,
            updatedAt = time?.long("updated") ?: 0,
            cost = o.double("cost"),
            tokens = o.obj("tokens")?.let(::tokens),
        )
    }

    /** `TokenUsage.Info` ({input, output, reasoning, cache:{read, write}}) → [TokenUsage]. */
    fun tokens(o: JsonObject): TokenUsage = TokenUsage(
        input = o.long("input") ?: 0,
        output = o.long("output") ?: 0,
        reasoning = o.long("reasoning") ?: 0,
        cacheRead = o.obj("cache")?.long("read") ?: 0,
        cacheWrite = o.obj("cache")?.long("write") ?: 0,
    )

    /** `Model.Ref` ({id, providerID, variant}) → [ModelRef]. */
    fun modelRef(o: JsonObject): ModelRef? {
        val id = o.str("id") ?: return null
        val provider = o.str("providerID") ?: return null
        return ModelRef(providerId = provider, modelId = id, variant = o.str("variant"))
    }

    /** [ModelRef] → `Model.Ref` gövdesi. */
    fun modelBody(m: ModelRef): JsonObject = buildJsonObject {
        put("id", m.modelId)
        put("providerID", m.providerId)
        m.variant?.let { put("variant", it) }
    }

    /** `FileDiff.Info` → [FileChange]. Çok büyük yamalar mobil için kısaltılır. */
    fun fileChange(o: JsonObject): FileChange? {
        val file = o.str("file") ?: return null
        val patch = o.str("patch") ?: ""
        val tooLong = patch.length > MAX_PATCH_CHARS
        return FileChange(
            path = file,
            status = o.str("status") ?: "modified",
            additions = o.int("additions") ?: 0,
            deletions = o.int("deletions") ?: 0,
            patch = if (tooLong) patch.take(MAX_PATCH_CHARS) else patch,
            truncated = tooLong || (o["more"] as? JsonPrimitive)?.booleanOrNull == true,
        )
    }

    const val MAX_PATCH_CHARS = 200_000

    /** `Provider.Info` → [ProviderInfo]. */
    fun provider(o: JsonObject): ProviderInfo? {
        val id = o.str("id") ?: return null
        return ProviderInfo(id, o.str("name") ?: id)
    }

    /** `Model.Info` → [AvailableModel]. Devre dışı (`enabled: false`) modeller atlanır. */
    fun availableModel(o: JsonObject, providerNames: Map<String, String>): AvailableModel? {
        val id = o.str("id") ?: return null
        val provider = o.str("providerID") ?: return null
        if ((o["enabled"] as? JsonPrimitive)?.booleanOrNull == false) return null
        return AvailableModel(providerId = provider, modelId = id, name = o.str("name"), providerName = providerNames[provider])
    }

    /** `Permission.Request` → bekleyen izin olayı. */
    fun pendingPermission(o: JsonObject): GenCodeEvent.PermissionAsked? {
        val id = o.str("id") ?: return null
        val sid = o.str("sessionID") ?: return null
        return GenCodeEvent.PermissionAsked(
            permissionId = id,
            sessionId = sid,
            action = o.str("action") ?: "unknown",
            resources = (o["resources"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: emptyList(),
            message = o.str("message"),
            metadata = o.obj("metadata"),
        )
    }
}
