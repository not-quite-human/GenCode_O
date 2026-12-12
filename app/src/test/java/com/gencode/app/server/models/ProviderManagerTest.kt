package com.gencode.app.server.models

import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.ModelEntry
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.ModelStatus
import com.gencode.app.core.api.PromptRequest
import com.gencode.app.core.api.SessionRunState
import com.gencode.app.server.proxy.FakeGateway
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProviderManagerTest {

    private val zone = ZoneId.of("Europe/Istanbul")

    /** 2026-12-04 14:00 (İstanbul). */
    private var now = LocalDateTime.of(2026, 12, 4, 14, 0).atZone(zone).toInstant().toEpochMilli()

    private val gemini = ModelEntry("google", "gemini-2.5-flash")
    private val geminiPro = ModelEntry("google", "gemini-2.5-pro")
    private val openrouter = ModelEntry("openrouter", "deepseek/deepseek-chat-v3:free")
    private val groq = ModelEntry("groq", "llama-3.3-70b-versatile")

    private val gateway = FakeGateway()
    private val published = mutableListOf<GenCodeEvent>()
    private val store = InMemoryProviderStore(ProviderState(entries = listOf(gemini, geminiPro, openrouter, groq)))
    private val manager = ProviderManager(
        store = store,
        gateway = gateway,
        publish = { published += it },
        clock = { now },
        zone = { zone },
    )

    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun quotaFailed(sid: String = "ses_1", retryAfterMs: Long? = null) = GenCodeEvent.SessionState(
        sessionId = sid,
        state = SessionRunState.FAILED,
        message = "You exceeded your current quota",
        errorKind = "provider.quota",
        errorStatus = 429,
        retryAfterMs = retryAfterMs,
    )

    @Test
    fun promptUsesFirstModelAndIsRemembered() = runBlocking {
        val req = manager.beforePrompt("ses_1", PromptRequest("merhaba"))
        assertEquals(gemini.ref, req.model)
    }

    @Test
    fun clientChosenModelIsKept() = runBlocking {
        val chosen = ModelRef("groq", "x")
        assertEquals(chosen, manager.beforePrompt("ses_1", PromptRequest("a", model = chosen)).model)
    }

    @Test
    fun emptyListLeavesModelToOpenCode() = runBlocking {
        val m = ProviderManager(InMemoryProviderStore(), gateway, { published += it }, { now }, { zone })
        assertNull(m.beforePrompt("ses_1", PromptRequest("a")).model)
        m.onEvent(quotaFailed())
        assertTrue("liste boşken geçiş yapılmaz", published.isEmpty())
    }

    @Test
    fun quotaErrorMarksProviderSwitchesAndResendsLastPrompt() = runBlocking {
        manager.beforePrompt("ses_1", PromptRequest("README'yi düzelt"))
        manager.onEvent(quotaFailed())

        // Aynı sağlayıcının diğer modeli (gemini-pro) de atlanır: hesap döndürme yok, sağlayıcı birlikte dolar.
        val switched = published.single() as GenCodeEvent.ProviderSwitched
        assertEquals(gemini, switched.from)
        assertEquals(openrouter, switched.to)
        assertEquals("quota", switched.reason)
        assertEquals("Gemini kotası doldu, OpenRouter'a geçildi", switched.message)
        assertTrue(switched.resent)
        assertEquals("ses_1", switched.sessionId)

        val (sid, resent) = gateway.prompted.single()
        assertEquals("ses_1", sid)
        assertEquals("README'yi düzelt", resent.text)
        assertEquals(openrouter.ref, resent.model)

        // Hatada süre yok → bir sonraki 03:00 (yarın).
        assertEquals(at(5, 3), switched.reopensAtMillis)
        val snap = manager.snapshot()
        assertEquals(openrouter, snap.active)
        assertEquals(ModelStatus.EXHAUSTED, snap.entries[0].status)
        assertEquals(ModelStatus.EXHAUSTED, snap.entries[1].status)
        assertEquals(ModelStatus.ACTIVE, snap.entries[2].status)
        assertEquals(ModelStatus.READY, snap.entries[3].status)
        assertEquals(at(5, 3), snap.entries[0].reopensAtMillis)
        assertTrue("DataStore'a yazıldı", store.state.exhausted.containsKey("google"))
    }

    @Test
    fun retryAfterFromErrorIsUsedAsCooldown() = runBlocking {
        manager.beforePrompt("ses_1", PromptRequest("a"))
        manager.onEvent(quotaFailed(retryAfterMs = 120_000))
        val switched = published.single() as GenCodeEvent.ProviderSwitched
        assertEquals(now + 120_000, switched.reopensAtMillis)

        // Süre dolunca Gemini yeniden en öncelikli ve aktif olur.
        now += 121_000
        val snap = manager.snapshot()
        assertEquals(gemini, snap.active)
        assertEquals(ModelStatus.ACTIVE, snap.entries[0].status)
        assertEquals(gemini.ref, manager.beforePrompt("ses_1", PromptRequest("b")).model)
    }

    @Test
    fun configurableResetHour() = runBlocking {
        manager.setOrder(listOf(gemini, openrouter), resetHour = 16)
        manager.beforePrompt("ses_1", PromptRequest("a"))
        manager.onEvent(quotaFailed())
        // 14:00'te hata, sıfırlama 16:00 → bugün 16:00.
        assertEquals(at(4, 16), (published.single() as GenCodeEvent.ProviderSwitched).reopensAtMillis)
    }

    @Test
    fun stepFailedAndExecutionFailedSwitchOnlyOnce() = runBlocking {
        manager.beforePrompt("ses_1", PromptRequest("a"))
        // step.failed (Error) önce gelir; execution.failed hem durum hem hata üretir.
        manager.onEvent(GenCodeEvent.Error("ses_1", "msg_2", "provider.quota", "quota", status = 429))
        manager.onEvent(quotaFailed())
        manager.onEvent(GenCodeEvent.Error("ses_1", null, "provider.quota", "quota", status = 429))
        assertEquals(1, published.count { it is GenCodeEvent.ProviderSwitched })
        assertEquals(1, gateway.prompted.size)
    }

    @Test
    fun failedStateWithoutDetailsUsesEarlierStepError() = runBlocking {
        manager.beforePrompt("ses_1", PromptRequest("a"))
        manager.onEvent(GenCodeEvent.Error("ses_1", "msg_2", "unknown", "429 Too Many Requests: rate limit", status = 429))
        manager.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.FAILED, message = "failed"))
        val switched = published.single() as GenCodeEvent.ProviderSwitched
        assertEquals("rate_limit", switched.reason)
        assertEquals("Gemini hız sınırına takıldı, OpenRouter'a geçildi", switched.message)
    }

    @Test
    fun rateLimitRetriesSwitchOnlyAfterThreshold() = runBlocking {
        manager.beforePrompt("ses_1", PromptRequest("a"))
        fun retry(attempt: Int, after: Long? = null) = GenCodeEvent.SessionState(
            "ses_1", SessionRunState.RETRYING, "Rate limit reached", attempt = attempt,
            errorKind = "provider.rate-limit", errorStatus = 429, retryAfterMs = after,
        )
        manager.onEvent(retry(2, after = 2_000))
        assertTrue("ilk yeniden denemede OpenCode'a fırsat ver", published.isEmpty())
        manager.onEvent(retry(3, after = 2_000))
        assertEquals(listOf("ses_1"), gateway.aborted)
        val switched = published.single() as GenCodeEvent.ProviderSwitched
        assertEquals(now + 2_000, switched.reopensAtMillis)
        assertEquals(openrouter.ref, gateway.prompted.single().second.model)
    }

    @Test
    fun lateRetryFromInterruptedRunIsIgnored() = runBlocking {
        manager.beforePrompt("ses_1", PromptRequest("a"))
        fun retry(attempt: Int, mid: String) = GenCodeEvent.SessionState(
            "ses_1", SessionRunState.RETRYING, "Rate limit reached", attempt = attempt,
            errorKind = "provider.rate-limit", errorStatus = 429, retryAfterMs = 2_000, messageId = mid,
        )
        manager.onEvent(retry(3, "msg_old")) // Gemini → OpenRouter
        manager.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.BUSY))
        // Kesilen Gemini çalışmasından gecikmeli olay: OpenRouter'ı dolu saydırmamalı.
        manager.onEvent(retry(4, "msg_old"))
        assertEquals(1, published.size)
        assertEquals(openrouter, manager.snapshot().active)
    }

    @Test
    fun longRetryAfterSwitchesImmediately() = runBlocking {
        manager.beforePrompt("ses_1", PromptRequest("a"))
        manager.onEvent(
            GenCodeEvent.SessionState(
                "ses_1", SessionRunState.RETRYING, "Rate limit", attempt = 2,
                errorKind = "provider.rate-limit", errorStatus = 429, retryAfterMs = 600_000,
            ),
        )
        assertEquals(1, published.size)
    }

    @Test
    fun nonQuotaErrorsDoNotSwitch() = runBlocking {
        manager.beforePrompt("ses_1", PromptRequest("a"))
        manager.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.FAILED, "Invalid API key", errorKind = "provider.auth", errorStatus = 401))
        manager.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.FAILED, "boom", errorKind = "unknown", errorStatus = 500))
        assertTrue(published.isEmpty())
        assertTrue(gateway.prompted.isEmpty())
    }

    @Test
    fun allExhaustedReportsEarliestReopening() = runBlocking {
        manager.setOrder(listOf(gemini, openrouter))
        manager.beforePrompt("ses_1", PromptRequest("a"))
        manager.onEvent(quotaFailed()) // gemini → yarın 03:00, openrouter'a geçti
        published.clear()
        manager.onEvent(quotaFailed(retryAfterMs = 3_600_000)) // openrouter → 15:00

        val exhausted = published.single() as GenCodeEvent.ProvidersExhausted
        assertEquals(now + 3_600_000, exhausted.earliestReopenAtMillis)
        assertEquals("OpenRouter", exhausted.earliestProvider)
        assertTrue(exhausted.message, exhausted.message.contains("bugün 15:00"))
        assertEquals("yalnızca ilk geçişte yeniden gönderildi", 1, gateway.prompted.size)

        val snap = manager.snapshot()
        assertTrue(snap.allExhausted)
        assertNull(snap.active)
        assertEquals(now + 3_600_000, snap.earliestReopenAtMillis)

        // Yeni yönerge reddedilir ve en erken açılış bildirilir.
        try {
            manager.beforePrompt("ses_1", PromptRequest("b"))
            fail("hepsi doluyken yönerge reddedilmeli")
        } catch (e: AllProvidersExhaustedException) {
            assertEquals(now + 3_600_000, e.earliestReopenAtMillis)
        }
    }

    @Test
    fun manualActivationPinsAndClearsExhaustion() = runBlocking {
        manager.beforePrompt("ses_1", PromptRequest("a"))
        manager.onEvent(quotaFailed())
        manager.activate(groq.ref)
        assertEquals(groq, manager.snapshot().active)
        assertEquals(groq.ref, manager.beforePrompt("ses_2", PromptRequest("b")).model)

        // Dolu Gemini'yi elle aktif yapmak işareti kaldırır.
        manager.activate(gemini.ref)
        val snap = manager.snapshot()
        assertEquals(gemini, snap.active)
        assertFalse(store.state.exhausted.containsKey("google"))
    }

    @Test(expected = ModelNotInListException::class)
    fun activatingUnknownModelFails(): Unit = runBlocking {
        manager.activate(ModelRef("mistral", "x"))
    }

    @Test
    fun orderChangeIsPersistedAndDeduplicated() = runBlocking {
        manager.setOrder(listOf(groq, openrouter, groq))
        assertEquals(listOf(groq, openrouter), store.state.entries)
        assertEquals(groq, manager.snapshot().active)

        // Yeni örnek aynı depodan okur (servis yeniden başlatıldı).
        val again = ProviderManager(store, gateway, {}, { now }, { zone })
        assertEquals(listOf(groq, openrouter), again.snapshot().entries.map { it.entry })
    }

    @Test
    fun resendIsBoundedPerPrompt() = runBlocking {
        val many = (1..8).map { ModelEntry("p$it", "m") }
        manager.setOrder(many)
        manager.beforePrompt("ses_1", PromptRequest("a"))
        repeat(7) { manager.onEvent(quotaFailed()) }
        // varsayılan en fazla 5 otomatik yeniden gönderim
        assertEquals(5, gateway.prompted.size)
        val last = published.filterIsInstance<GenCodeEvent.ProviderSwitched>().last()
        assertFalse(last.resent)
        assertTrue(last.message, last.message.endsWith("yönergeni yeniden gönder"))
    }

    @Test
    fun newSessionGetsActiveModel() = runBlocking {
        val req = manager.beforeCreate(com.gencode.app.core.api.CreateSessionRequest(title = "t"))
        assertEquals(gemini.ref, req.model)
    }
}
