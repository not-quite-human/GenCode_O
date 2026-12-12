package com.gencode.app.server.team

import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.HistoryEntry
import com.gencode.app.core.api.ModelEntry
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.SessionHistoryResponse
import com.gencode.app.core.api.SessionInfo
import com.gencode.app.core.api.SessionRunState
import com.gencode.app.core.api.TeamConfig
import com.gencode.app.core.api.TeamMember
import com.gencode.app.core.api.TeamMessage
import com.gencode.app.core.api.TeamRunState
import com.gencode.app.core.api.TeamStopReason
import com.gencode.app.server.proxy.FakeGateway
import com.gencode.app.server.proxy.OpenCodeUnavailableException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TeamRelayTest {

    private val coder = TeamMember("Kod yazan", instructions = "Kotlin yaz.", model = ModelRef("google", "gemini-2.5-pro"))
    private val reviewer = TeamMember("İnceleyen")
    private val tester = TeamMember("Test eden", model = ModelRef("groq", "llama"))

    private val gateway = FakeGateway().apply {
        var n = 0
        createSession = { SessionInfo(id = "ses_${++n}", title = it.title) }
    }
    private val published = mutableListOf<GenCodeEvent>()
    private var now = 1_000L
    private val store = InMemoryTeamStore(TeamConfig(listOf(coder, reviewer, tester), maxRounds = 2, stopWord = "BİTTİ"))
    private var failover = false
    private val relay = TeamRelay(
        store = store,
        gateway = gateway,
        publish = { published += it },
        failoverEnabled = { failover },
        clock = { now },
    )

    /** [sid] oturumu çalışır, [text] cevabını verir ve boşta kalır. */
    private suspend fun answer(sid: String, text: String, messageId: String = "msg_$sid") {
        relay.onEvent(GenCodeEvent.SessionState(sid, SessionRunState.BUSY))
        relay.onEvent(GenCodeEvent.TextDelta(sid, messageId, 0, text.take(3)))
        relay.onEvent(GenCodeEvent.TextEnd(sid, messageId, 0, text))
        relay.onEvent(GenCodeEvent.SessionState(sid, SessionRunState.IDLE))
    }

    @Test
    fun startCreatesSessionPerMemberAndSendsPromptToFirst() = runBlocking {
        val status = relay.start("Bir hesap makinesi yaz")
        assertEquals(TeamRunState.RUNNING, status.state)
        assertEquals(listOf("ses_1", "ses_2", "ses_3"), status.members.map { it.sessionId })
        assertEquals(0, status.currentIndex)
        assertTrue(status.members[0].active)

        val (sid, req) = gateway.prompted.single()
        assertEquals("ses_1", sid)
        assertEquals(coder.model, req.model)
        assertTrue(req.text.contains("Rolün: Kod yazan."))
        assertTrue(req.text.contains("Kotlin yaz."))
        assertTrue(req.text.contains("1) Kod yazan, 2) İnceleyen, 3) Test eden"))
        assertTrue(req.text.contains("\"BİTTİ\""))
        assertTrue(req.text.endsWith("Görev:\nBir hesap makinesi yaz"))

        val first = status.messages.single()
        assertEquals(TeamMessage.USER_INDEX, first.fromIndex)
        assertEquals(0, first.toIndex)
        assertEquals("Bir hesap makinesi yaz", first.text)
        assertTrue(published.any { it is GenCodeEvent.TeamUpdated && it.state == TeamRunState.RUNNING })
    }

    @Test
    fun replyIsRelayedToNextMemberWithIntroOnlyOnce() = runBlocking {
        relay.start("Görev")
        answer("ses_1", "fun topla() = 1")
        val (sid, req) = gateway.prompted[1]
        assertEquals("ses_2", sid)
        assertNull("modeli olmayan üyede model seçilmez", req.model)
        assertTrue(req.text.contains("Rolün: İnceleyen."))
        assertTrue(req.text.endsWith("Kod yazan şunu yazdı:\n\nfun topla() = 1"))

        answer("ses_2", "Güzel")
        answer("ses_3", "Testler geçti")
        // Tur başa döndü: ilk üye tanıtımı ikinci kez almaz.
        val (sid4, req4) = gateway.prompted[3]
        assertEquals("ses_1", sid4)
        assertEquals("Test eden şunu yazdı:\n\nTestler geçti", req4.text)

        val s = relay.snapshot()
        assertEquals(1, s.round)
        assertEquals(3, s.turns)
        assertEquals(0, s.currentIndex)
        assertEquals(listOf(1, 1, 1), s.members.map { it.replies })
        assertEquals(listOf("Sen", "Kod yazan", "İnceleyen", "Test eden"), s.messages.map { it.fromRole })
    }

    @Test
    fun stopsAtRoundLimit() = runBlocking {
        relay.start("Görev")
        repeat(2) {
            answer("ses_1", "kod $it")
            answer("ses_2", "inceleme $it")
            answer("ses_3", "test $it")
        }
        val s = relay.snapshot()
        assertEquals(TeamRunState.FINISHED, s.state)
        assertEquals(TeamStopReason.ROUND_LIMIT, s.stopReason)
        assertEquals(2, s.round)
        assertEquals(6, s.turns)
        assertNull(s.currentIndex)
        assertEquals("İlk yönerge + 5 aktarım", 6, gateway.prompted.size)
        val last = s.messages.last()
        assertEquals("test 1", last.text)
        assertNull("son cevap kimseye gitmedi", last.toIndex)
    }

    @Test
    fun stopsOnStopWordIgnoringCaseAndDottedI() = runBlocking {
        relay.start("Görev")
        answer("ses_1", "kod")
        answer("ses_2", "Her şey tamam.\nbitti")
        val s = relay.snapshot()
        assertEquals(TeamRunState.FINISHED, s.state)
        assertEquals(TeamStopReason.STOP_WORD, s.stopReason)
        assertEquals(2, gateway.prompted.size)
        assertTrue(s.message!!.contains("İnceleyen"))
    }

    @Test
    fun stopWordMatchesWholeWordsOnly() {
        assertTrue(TeamRelay.containsStopWord("İş BİTTİ.", "BİTTİ"))
        assertTrue(TeamRelay.containsStopWord("is BITTI", "bitti"))
        assertTrue(TeamRelay.containsStopWord("Bitti!", "BİTTİ"))
        assertFalse(TeamRelay.containsStopWord("bittiğinde yazarım", "BİTTİ"))
        assertFalse(TeamRelay.containsStopWord("anything", " "))
        assertTrue(TeamRelay.containsStopWord("All DONE", "done"))
    }

    @Test
    fun idleBeforeBusyIsIgnored() = runBlocking {
        relay.start("Görev")
        // Önceki işin gecikmiş "idle" olayı: henüz bu yönerge çalışmadı.
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.IDLE))
        assertEquals(1, gateway.prompted.size)
        assertEquals(0, relay.snapshot().currentIndex)
    }

    @Test
    fun eventsOfOtherSessionsAreIgnored() = runBlocking {
        relay.start("Görev")
        answer("ses_2", "sırası değil")
        answer("ses_baska", "ilgisiz")
        assertEquals(1, gateway.prompted.size)
        assertEquals(0, relay.snapshot().turns)
    }

    @Test
    fun multiPartAndLastMessageOnly() = runBlocking {
        relay.start("Görev")
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.BUSY))
        relay.onEvent(GenCodeEvent.TextEnd("ses_1", "msg_a", 0, "araç çağırıyorum"))
        relay.onEvent(GenCodeEvent.TextEnd("ses_1", "msg_b", 1, "ikinci"))
        relay.onEvent(GenCodeEvent.TextEnd("ses_1", "msg_b", 0, "birinci"))
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.IDLE))
        assertTrue(gateway.prompted[1].second.text.endsWith("birinci\n\nikinci"))
    }

    @Test
    fun fallsBackToHistoryWhenTextEventsWereMissed() = runBlocking {
        gateway.history = { id, _ ->
            SessionHistoryResponse(
                id,
                listOf(
                    HistoryEntry.User("u1", "Görev"),
                    HistoryEntry.Event(GenCodeEvent.TextEnd(id, "m1", 0, "eski")),
                    HistoryEntry.Event(GenCodeEvent.TextEnd(id, "m2", 0, "geçmişten cevap")),
                ),
            )
        }
        relay.start("Görev")
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.BUSY))
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.IDLE))
        assertTrue(gateway.prompted[1].second.text.endsWith("geçmişten cevap"))
    }

    @Test
    fun emptyReplyFailsTeam() = runBlocking {
        relay.start("Görev")
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.BUSY))
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.IDLE))
        val s = relay.snapshot()
        assertEquals(TeamRunState.FAILED, s.state)
        assertEquals(TeamStopReason.ERROR, s.stopReason)
    }

    @Test
    fun userStopAbortsCurrentSession() = runBlocking {
        relay.start("Görev")
        answer("ses_1", "kod")
        val s = relay.stop()
        assertEquals(TeamRunState.STOPPED, s.state)
        assertEquals(TeamStopReason.USER, s.stopReason)
        assertEquals(listOf("ses_2"), gateway.aborted)
        // Durduktan sonra gelen cevap iletilmez.
        answer("ses_2", "geç cevap")
        assertEquals(2, gateway.prompted.size)
    }

    @Test
    fun nonQuotaFailureStopsTeam() = runBlocking {
        relay.start("Görev")
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.BUSY))
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.FAILED, message = "API anahtarı geçersiz"))
        val s = relay.snapshot()
        assertEquals(TeamRunState.FAILED, s.state)
        assertTrue(s.message!!.contains("API anahtarı geçersiz"))
    }

    @Test
    fun quotaFailureWaitsForFailoverResend() = runBlocking {
        failover = true
        relay.start("Görev")
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.BUSY))
        relay.onEvent(GenCodeEvent.TextEnd("ses_1", "msg_old", 0, "yarım"))
        relay.onEvent(
            GenCodeEvent.SessionState(
                "ses_1", SessionRunState.FAILED, message = "You exceeded your current quota", errorKind = "provider.quota", errorStatus = 429,
            ),
        )
        assertEquals(TeamRunState.RUNNING, relay.snapshot().state)
        relay.onEvent(
            GenCodeEvent.ProviderSwitched(
                "ses_1", ModelEntry("google", "a"), ModelEntry("groq", "b"), "quota", "Gemini kotası doldu", resent = true,
            ),
        )
        answer("ses_1", "yeni modelle cevap", messageId = "msg_new")
        assertTrue(gateway.prompted[1].second.text.endsWith("yeni modelle cevap"))
        assertEquals(TeamRunState.RUNNING, relay.snapshot().state)
    }

    @Test
    fun rateLimitInterruptByFailoverDoesNotStopTeam() = runBlocking {
        failover = true
        relay.start("Görev")
        relay.onEvent(
            GenCodeEvent.SessionState(
                "ses_1", SessionRunState.RETRYING, attempt = 3, errorKind = "provider.rate-limit", errorStatus = 429,
                message = "Rate limit reached",
            ),
        )
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.INTERRUPTED, message = "user"))
        assertEquals(TeamRunState.RUNNING, relay.snapshot().state)
    }

    @Test
    fun quotaFailureWithoutFailoverListStopsTeam() = runBlocking {
        relay.start("Görev")
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.BUSY))
        relay.onEvent(
            GenCodeEvent.SessionState("ses_1", SessionRunState.FAILED, message = "quota exceeded", errorKind = "provider.quota", errorStatus = 429),
        )
        assertEquals(TeamRunState.FAILED, relay.snapshot().state)
    }

    @Test
    fun externalInterruptStopsTeam() = runBlocking {
        relay.start("Görev")
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.BUSY))
        relay.onEvent(GenCodeEvent.SessionState("ses_1", SessionRunState.INTERRUPTED, message = "user"))
        val s = relay.snapshot()
        assertEquals(TeamRunState.STOPPED, s.state)
        assertEquals(TeamStopReason.USER, s.stopReason)
    }

    @Test
    fun providersExhaustedStopsTeam() = runBlocking {
        failover = true
        relay.start("Görev")
        relay.onEvent(GenCodeEvent.ProvidersExhausted("ses_1", "Listedeki tüm sağlayıcıların kotası doldu."))
        assertEquals(TeamRunState.FAILED, relay.snapshot().state)
    }

    @Test
    fun cannotStartOrReconfigureWhileRunning() = runBlocking {
        relay.start("Görev")
        try {
            relay.start("tekrar")
            fail("çalışırken yeniden başlatılmamalı")
        } catch (_: TeamBusyException) {
        }
        try {
            relay.setConfig(TeamConfig(listOf(coder, reviewer)))
            fail("çalışırken ayar değişmemeli")
        } catch (_: TeamBusyException) {
        }
        relay.stop()
        val s = relay.setConfig(TeamConfig(listOf(coder, reviewer), maxRounds = 5))
        assertEquals(5, s.config.maxRounds)
        assertEquals(5, store.config.maxRounds)
        assertEquals("ayar değişince üyeler yeni ayardan", listOf("Kod yazan", "İnceleyen"), s.members.map { it.member.role })
    }

    @Test
    fun needsAtLeastTwoMembers() = runBlocking {
        try {
            relay.start("Görev", TeamConfig(listOf(coder)))
            fail("tek üyeyle başlamamalı")
        } catch (_: InvalidTeamException) {
        }
    }

    @Test
    fun sessionCreationFailureMarksFailed() = runBlocking {
        gateway.createSession = { throw OpenCodeUnavailableException() }
        try {
            relay.start("Görev")
            fail("istisna beklenirdi")
        } catch (_: OpenCodeUnavailableException) {
        }
        assertEquals(TeamRunState.FAILED, relay.snapshot().state)
        assertTrue(gateway.prompted.isEmpty())
    }

    @Test
    fun promptFailureMarksFailed() = runBlocking {
        gateway.promptFailure = OpenCodeUnavailableException()
        relay.start("Görev")
        assertEquals(TeamRunState.FAILED, relay.snapshot().state)
    }

    @Test
    fun promptsGoThroughBeforePromptHook() = runBlocking {
        val seen = mutableListOf<String>()
        val r = TeamRelay(store, gateway, { }, beforePrompt = { sid, req ->
            seen += sid
            req.copy(model = req.model ?: ModelRef("openrouter", "aktif"))
        })
        r.start("Görev")
        answer2(r, "ses_1", "kod")
        assertEquals(listOf("ses_1", "ses_2"), seen)
        assertEquals(ModelRef("openrouter", "aktif"), gateway.prompted[1].second.model)
    }

    private suspend fun answer2(r: TeamRelay, sid: String, text: String) {
        r.onEvent(GenCodeEvent.SessionState(sid, SessionRunState.BUSY))
        r.onEvent(GenCodeEvent.TextEnd(sid, "m", 0, text))
        r.onEvent(GenCodeEvent.SessionState(sid, SessionRunState.IDLE))
    }

    @Test
    fun deletedTeamSessionFailsTeam() = runBlocking {
        relay.start("Görev")
        relay.onEvent(GenCodeEvent.SessionDeleted("ses_3"))
        assertEquals(TeamRunState.FAILED, relay.snapshot().state)
    }

    @Test
    fun longRepliesAreTruncatedInStatus() = runBlocking {
        relay.start("Görev")
        answer("ses_1", "x".repeat(TeamMessage.MAX_TEXT_CHARS + 10))
        val m = relay.snapshot().messages.last()
        assertTrue(m.truncated)
        assertEquals(TeamMessage.MAX_TEXT_CHARS, m.text.length)
        assertEquals("aktarılan yönerge kısaltılmaz", TeamMessage.MAX_TEXT_CHARS + 10, gateway.prompted[1].second.text.substringAfter("şunu yazdı:\n\n").length)
    }
}
