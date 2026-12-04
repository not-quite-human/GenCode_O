package com.gencode.app.server.proxy

import com.gencode.app.core.api.CreateSessionRequest
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.PermissionDecision
import com.gencode.app.core.api.PromptDelivery
import com.gencode.app.core.api.PromptRequest
import com.gencode.app.core.api.PromptResponse
import com.gencode.app.core.api.SessionInfo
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
 * | abort             | `POST /api/session/{id}/interrupt` → `{interrupted}`       |
 * | replyPermission   | `POST /api/session/{id}/permission/{requestID}/reply`      |
 * | pending izinler   | `GET  /api/permission/request`                             |
 */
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
        )
    }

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
