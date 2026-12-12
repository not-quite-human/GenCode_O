package com.gencode.app.server.proxy

import com.gencode.app.core.api.GenCodeEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class OpenCodeEventHubTest {
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val gateway = FakeGateway()
    private val launcher = FakeLauncher()
    private val supervisor = OpenCodeSupervisor(launcher, scope, cooldownMs = 0)

    @After fun tearDown() = scope.cancel()

    private fun hub(source: OpenCodeEventSource) =
        OpenCodeEventHub(source, gateway, supervisor, retryDelayMillis = { 0 })

    /** Abonelik kurulana kadar bekleyerek olayları toplar (replay yok). */
    private fun collect(hub: OpenCodeEventHub): MutableList<GenCodeEvent> {
        val out = Collections.synchronizedList(mutableListOf<GenCodeEvent>())
        scope.launch(start = CoroutineStart.UNDISPATCHED) { hub.events.collect { out += it.event } }
        return out
    }

    @Test
    fun forwardsTranslatedEventsAfterConnectedStatus() = runBlocking {
        val hub = hub(FakeSource(FakeSource.staying(Raw.CONNECTED, Raw.TEXT_DELTA)))
        val events = collect(hub)
        hub.start(scope)

        awaitUntil { events.size >= 2 }
        assertEquals(GenCodeEvent.OpenCodeStatus(true, "OpenCode bağlantısı kuruldu.", resync = true), events[0])
        assertEquals(GenCodeEvent.TextDelta("ses_1", "msg_1", 0, "Merhaba"), events[1])
        assertTrue(hub.connected.value)
        hub.stop()
    }

    @Test
    fun sequenceNumbersIncrease() = runBlocking {
        val hub = hub(FakeSource(FakeSource.staying(Raw.CONNECTED, Raw.TEXT_DELTA, Raw.TEXT_ENDED)))
        val seqs = Collections.synchronizedList(mutableListOf<Long>())
        scope.launch(start = CoroutineStart.UNDISPATCHED) { hub.events.collect { seqs += it.seq } }
        hub.start(scope)
        awaitUntil { seqs.size >= 3 }
        val snap = synchronized(seqs) { seqs.toList() }
        assertEquals(snap.sorted(), snap)
        assertEquals(snap.size, snap.toSet().size)
        hub.stop()
    }

    @Test
    fun remembersPendingPermissionUntilReplied() = runBlocking {
        val hub = hub(FakeSource(FakeSource.staying(Raw.PERMISSION_ASKED)))
        val events = collect(hub)
        hub.start(scope)

        awaitUntil { hub.sessionIdForPermission("per_1") != null }
        assertEquals("ses_1", hub.sessionIdForPermission("per_1"))
        // İzin önce hafızaya kaydedilir, olay hemen ardından yayınlanır: toplayıcıya ulaşmasını da bekle.
        awaitUntil { synchronized(events) { events.any { it is GenCodeEvent.PermissionAsked } } }
        hub.stop()
    }

    @Test
    fun reconnectsAnnouncesStatusAndAsksSupervisorToRestart() = runBlocking {
        val source = FakeSource(
            FakeSource.failing(OpenCodeUnavailableException()),
            FakeSource.staying(Raw.CONNECTED),
        )
        val hub = hub(source)
        val events = collect(hub)
        hub.start(scope)

        awaitUntil { hub.connected.value }
        // `connected` olay toplayıcıya ulaşmadan true olabilir: "bağlandı" durum olayının da gelmesini bekle.
        awaitUntil { synchronized(events) { events.any { it is GenCodeEvent.OpenCodeStatus && it.running } } }
        val statuses = synchronized(events) { events.filterIsInstance<GenCodeEvent.OpenCodeStatus>().map { it.running } }
        assertEquals(listOf(false, true), statuses)
        awaitUntil { launcher.starts.get() >= 1 }
        assertTrue(source.opened >= 2)
        hub.stop()
    }

    @Test
    fun authFailureForcesRestart() = runBlocking {
        val hub = hub(FakeSource(FakeSource.failing(OpenCodeAuthException())))
        hub.start(scope)
        awaitUntil { launcher.restarts.get() >= 1 }
        hub.stop()
    }

    @Test
    fun pendingPermissionsAreSeededOnConnect() = runBlocking {
        gateway.pending = listOf(GenCodeEvent.PermissionAsked("per_9", "ses_9", "bash", listOf("ls")))
        val hub = hub(FakeSource(FakeSource.staying(Raw.CONNECTED)))
        val events = collect(hub)
        hub.start(scope)

        awaitUntil { synchronized(events) { events.any { it is GenCodeEvent.PermissionAsked } } }
        assertEquals("ses_9", hub.sessionIdForPermission("per_9"))
        hub.stop()
    }
}
