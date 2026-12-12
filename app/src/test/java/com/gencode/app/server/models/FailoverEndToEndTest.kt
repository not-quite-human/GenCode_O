package com.gencode.app.server.models

import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.ModelStatus
import com.gencode.app.core.api.ModelsResponse
import com.gencode.app.server.api.ApiDeps
import com.gencode.app.server.api.OpenCodeSnapshot
import com.gencode.app.server.api.gencodeModule
import com.gencode.app.server.proxy.FakeGateway
import com.gencode.app.server.proxy.FakeLauncher
import com.gencode.app.server.proxy.FakeSource
import com.gencode.app.server.proxy.OpenCodeEventHub
import com.gencode.app.server.proxy.OpenCodeSupervisor
import com.gencode.app.server.proxy.OpenCodeUnavailableException
import com.gencode.app.server.proxy.ProxyDeps
import com.gencode.app.server.proxy.Raw
import com.gencode.app.server.proxy.awaitUntil
import com.gencode.app.server.proxy.launchFailover
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sahte 429 ile uçtan uca geçiş: kumanda yönerge yollar → OpenCode (sahte olay akışı) Gemini için 429 kota hatası
 * üretir → GenCode Gemini'yi dolu işaretler, OpenRouter'a geçer, `provider_switched` yayınlar ve yönergeyi yeniden gönderir.
 * Ayrıca `/api/models` uçlarının doğrulaması.
 */
class FailoverEndToEndTest {
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val gateway = FakeGateway()
    private val upstream = Channel<String>(Channel.UNLIMITED)
    private val hub = OpenCodeEventHub(
        FakeSource(flow { emit(Raw.CONNECTED); for (raw in upstream) emit(raw) }),
        gateway,
        OpenCodeSupervisor(FakeLauncher(), scope),
        retryDelayMillis = { 0 },
    )
    private val store = InMemoryProviderStore()
    private val manager = ProviderManager(store, gateway, publish = hub::publish)
    private val proxy = ProxyDeps(gateway, hub, OpenCodeSupervisor(FakeLauncher(), scope), manager)
    private val deps = ApiDeps(
        token = "t", version = "test", deviceName = "d", startedAtMillis = 0,
        snapshot = { OpenCodeSnapshot(true, null) },
        proxy = proxy,
    )
    private val json = GenCodeJson.instance

    @After fun tearDown() = scope.cancel()

    private fun api(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { gencodeModule(deps) }
        block()
    }

    private suspend fun ApplicationTestBuilder.send(method: String, path: String, body: String? = null) = when (method) {
        "GET" -> client.get(path) { header(HttpHeaders.Authorization, "Bearer t") }
        "PUT" -> client.put(path) {
            header(HttpHeaders.Authorization, "Bearer t")
            contentType(ContentType.Application.Json)
            setBody(body ?: "")
        }
        else -> client.post(path) {
            header(HttpHeaders.Authorization, "Bearer t")
            contentType(ContentType.Application.Json)
            setBody(body ?: "")
        }
    }

    private val order = """{"entries":[
        {"providerId":"google","modelId":"gemini-2.5-flash"},
        {"providerId":"openrouter","modelId":"deepseek/deepseek-chat-v3:free"},
        {"providerId":"groq","modelId":"llama-3.3-70b-versatile"}]}"""

    @Test
    fun fake429SwitchesProviderAndResendsPrompt() = api {
        val events = Collections.synchronizedList(mutableListOf<GenCodeEvent>())
        scope.launch(start = CoroutineStart.UNDISPATCHED) { hub.events.collect { events += it.event } }
        proxy.launchFailover(scope)
        hub.start(scope)

        assertEquals(HttpStatusCode.OK, send("PUT", "/api/models/order", order).status)

        // 1) Yönerge aktif modelle (Gemini) gider.
        val r = send("POST", "/api/sessions/ses_1/prompt", """{"text":"Testleri çalıştır"}""")
        assertEquals(HttpStatusCode.Accepted, r.status)
        assertEquals(ModelRef("google", "gemini-2.5-flash"), gateway.prompted.single().second.model)

        // 2) OpenCode sahte 429 kota hatası üretir (step.failed + execution.failed).
        upstream.send(Raw.STEP_FAILED_QUOTA_429)
        upstream.send(Raw.EXEC_FAILED_QUOTA_429)

        // 3) GenCode OpenRouter'a geçip yönergeyi yeniden gönderir.
        awaitUntil(message = "yönerge yeniden gönderilmedi") { gateway.prompted.size == 2 }
        val (sid, resent) = gateway.prompted[1]
        assertEquals("ses_1", sid)
        assertEquals("Testleri çalıştır", resent.text)
        assertEquals(ModelRef("openrouter", "deepseek/deepseek-chat-v3:free"), resent.model)

        awaitUntil { events.any { it is GenCodeEvent.ProviderSwitched } }
        val switched = events.filterIsInstance<GenCodeEvent.ProviderSwitched>().single()
        assertEquals("Gemini kotası doldu, OpenRouter'a geçildi", switched.message)

        // SSE'de olay adı "provider_switched".
        val wire = json.encodeToString(GenCodeEvent.serializer(), switched)
        assertTrue(wire, wire.contains("\"type\":\"provider_switched\""))

        // 4) GET /api/models: Gemini dolu (açılış saatiyle), OpenRouter aktif.
        val snap = json.decodeFromString(ModelsResponse.serializer(), send("GET", "/api/models").bodyAsText())
        assertEquals(ModelStatus.EXHAUSTED, snap.entries[0].status)
        assertTrue(snap.entries[0].reopensAtMillis!! > System.currentTimeMillis())
        assertEquals(ModelStatus.ACTIVE, snap.entries[1].status)
        assertEquals(ModelStatus.READY, snap.entries[2].status)
        hub.stop()
    }

    @Test
    fun fake429RateLimitRetryInterruptsAndSwitches() = api {
        proxy.launchFailover(scope)
        hub.start(scope)
        send("PUT", "/api/models/order", order)
        send("POST", "/api/sessions/ses_1/prompt", """{"text":"a"}""")

        upstream.send(Raw.RETRY_RATE_LIMIT_429) // deneme 3, Retry-After 30 sn

        awaitUntil { gateway.prompted.size == 2 }
        assertEquals(listOf("ses_1"), gateway.aborted)
        val snap = json.decodeFromString(ModelsResponse.serializer(), send("GET", "/api/models").bodyAsText())
        val reopens = snap.entries[0].reopensAtMillis!!
        assertTrue("30 sn bekleme kullanılmalı", reopens - System.currentTimeMillis() in 1..31_000)
        hub.stop()
    }

    @Test
    fun promptIsRejectedWhenEveryProviderIsFull() = api {
        send("PUT", "/api/models/order", """{"entries":[{"providerId":"google","modelId":"g"}]}""")
        send("POST", "/api/sessions/ses_1/prompt", """{"text":"a"}""")
        manager.onEvent(
            GenCodeEvent.SessionState(
                "ses_1", com.gencode.app.core.api.SessionRunState.FAILED, "quota",
                errorKind = "provider.quota", errorStatus = 429, retryAfterMs = 600_000,
            ),
        )
        val r = send("POST", "/api/sessions/ses_1/prompt", """{"text":"b"}""")
        assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
        val body = r.bodyAsText()
        assertTrue(body, body.contains("providers_exhausted"))
        assertTrue(body, body.contains("Gemini"))
        val retryAfter = r.headers[HttpHeaders.RetryAfter]!!.toInt()
        assertTrue("$retryAfter", retryAfter in 590..600)
    }

    @Test
    fun modelsEndpointListsAvailableModelsAndSurvivesOpenCodeDown() = api {
        gateway.models = { listOf(AvailableModel("groq", "llama", "Llama", "Groq")) }
        val ok = json.decodeFromString(ModelsResponse.serializer(), send("GET", "/api/models").bodyAsText())
        assertEquals("llama", ok.available.single().modelId)

        gateway.models = { throw OpenCodeUnavailableException() }
        val r = send("GET", "/api/models")
        assertEquals(HttpStatusCode.OK, r.status)
        val down = json.decodeFromString(ModelsResponse.serializer(), r.bodyAsText())
        assertTrue(down.available.isEmpty())
        assertTrue(down.availableError!!.contains("alınamadı"))
    }

    @Test
    fun orderValidation() = api {
        assertEquals(HttpStatusCode.BadRequest, send("PUT", "/api/models/order", """{"entries":[{"providerId":"go ogle","modelId":"x"}]}""").status)
        assertEquals(HttpStatusCode.BadRequest, send("PUT", "/api/models/order", """{"entries":[],"resetHour":24}""").status)
        assertEquals(HttpStatusCode.BadRequest, send("PUT", "/api/models/order", "").status)
        val big = (1..51).joinToString(",", "{\"entries\":[", "]}") { """{"providerId":"p$it","modelId":"m"}""" }
        assertEquals(HttpStatusCode.BadRequest, send("PUT", "/api/models/order", big).status)

        val r = send("PUT", "/api/models/order", """{"entries":[{"providerId":"openrouter","modelId":"meta-llama/llama-4:free"}],"resetHour":5}""")
        assertEquals(HttpStatusCode.OK, r.status)
        val snap = json.decodeFromString(ModelsResponse.serializer(), r.bodyAsText())
        assertEquals(5, snap.resetHour)
        assertEquals("meta-llama/llama-4:free", snap.active!!.modelId)
    }

    @Test
    fun activateEndpoint() = api {
        send("PUT", "/api/models/order", order)
        val r = send("POST", "/api/models/active", """{"providerId":"groq","modelId":"llama-3.3-70b-versatile"}""")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("groq", json.decodeFromString(ModelsResponse.serializer(), r.bodyAsText()).active!!.providerId)

        assertEquals(HttpStatusCode.NotFound, send("POST", "/api/models/active", """{"providerId":"mistral","modelId":"x"}""").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/models").status)
    }
}
