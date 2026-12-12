package com.gencode.app.client.connection

import com.gencode.app.core.pairing.BlobStorage
import com.gencode.app.core.pairing.PairedServer
import com.gencode.app.core.pairing.PairedServerRepository
import com.gencode.app.core.pairing.SecretBox
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeProbe(
    private val healthy: Set<String>,
    private val tokens: Map<String, TokenStatus> = emptyMap(),
    private val refused: Set<String> = emptySet(),
    var openCodeRunning: Boolean? = true,
) : ServerProbe {
    val healthCalls = mutableListOf<String>()
    var down = false
    override suspend fun health(host: String, port: Int): HealthResult {
        healthCalls += host
        return when {
            down -> HealthResult.UNREACHABLE
            host in healthy -> HealthResult.OK
            host in refused -> HealthResult.REFUSED
            else -> HealthResult.UNREACHABLE
        }
    }
    override suspend fun status(host: String, port: Int, token: String) =
        if (down) StatusResult(TokenStatus.ERROR) else StatusResult(tokens[host] ?: TokenStatus.VALID, openCodeRunning)
}

private class FakePhone(var online: Boolean = true, var tailscale: Boolean = true) : PhoneNetwork {
    override fun isOnline() = online
    override fun hasTailscale() = tailscale
}

class ConnectionManagerTest {
    private val storage = object : BlobStorage {
        var v: String? = null
        override fun read() = v
        override fun write(value: String) { v = value }
    }
    private val box = object : SecretBox {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(blob: ByteArray) = blob
    }
    private fun manager(probe: ServerProbe, phone: PhoneNetwork = PhoneNetwork.Unknown) =
        ConnectionManager(PairedServerRepository(storage, box, Dispatchers.Unconfined), probe, phone)

    private fun server(vararg hosts: String) = PairedServer("id", "Tablet", hosts.toList(), 8080, "tok", 0)

    @Test fun usesFirstWorkingHostInOrder() = runBlocking {
        val probe = FakeProbe(healthy = setOf("192.168.1.20", "10.0.0.9"))
        val r = manager(probe).connect(server("100.64.0.1", "192.168.1.20", "10.0.0.9"))
        assertEquals("192.168.1.20", (r as ConnectionState.Connected).host)
        assertEquals(listOf("100.64.0.1", "192.168.1.20"), probe.healthCalls) // üçüncüye hiç sıra gelmedi
        assertEquals("http://192.168.1.20:8080", r.baseUrl)
    }

    @Test fun noHostAnswersMeansTabletUnreachable() = runBlocking {
        val m = manager(FakeProbe(healthy = emptySet()))
        val r = m.connect(server("100.64.0.1", "192.168.1.20"))
        assertEquals(ConnectionState.Failed("id", ConnectionFailure.TABLET_UNREACHABLE), r)
        assertEquals(r, m.state.value)
    }

    @Test fun refusedPortMeansServerDown() = runBlocking {
        val r = manager(FakeProbe(healthy = emptySet(), refused = setOf("192.168.1.20")))
            .connect(server("100.64.0.1", "192.168.1.20"))
        assertEquals(ConnectionState.Failed("id", ConnectionFailure.SERVER_DOWN), r)
    }

    @Test fun phoneOfflineIsReported() = runBlocking {
        val r = manager(FakeProbe(emptySet()), FakePhone(online = false)).connect(server("100.64.0.1"))
        assertEquals(ConnectionState.Failed("id", ConnectionFailure.NO_NETWORK), r)
    }

    @Test fun phoneTailscaleOffIsReportedOnlyForTailscaleHosts() = runBlocking {
        val phone = FakePhone(tailscale = false)
        val ts = manager(FakeProbe(emptySet()), phone).connect(server("100.100.1.2", "192.168.1.20"))
        assertEquals(ConnectionState.Failed("id", ConnectionFailure.PHONE_TAILSCALE_OFF), ts)
        val lan = manager(FakeProbe(emptySet()), phone).connect(server("192.168.1.20"))
        assertEquals(ConnectionState.Failed("id", ConnectionFailure.TABLET_UNREACHABLE), lan)
    }

    @Test fun rejectedTokenStopsAndReportsIt() = runBlocking {
        val probe = FakeProbe(setOf("100.64.0.1", "192.168.1.20"), mapOf("100.64.0.1" to TokenStatus.REJECTED))
        val r = manager(probe).connect(server("100.64.0.1", "192.168.1.20"))
        assertEquals(ConnectionState.Failed("id", ConnectionFailure.TOKEN_REJECTED), r)
        assertEquals(listOf("100.64.0.1"), probe.healthCalls)
    }

    @Test fun oddAnswerFallsThroughToNextHost() = runBlocking {
        val probe = FakeProbe(setOf("a.example", "b.example"), mapOf("a.example" to TokenStatus.ERROR))
        val r = manager(probe).connect(server("a.example", "b.example"))
        assertTrue(r is ConnectionState.Connected && r.host == "b.example")
    }

    @Test fun retryAfterFailureCarriesPreviousReason() = runBlocking {
        val probe = FakeProbe(emptySet())
        val m = manager(probe)
        m.connect(server("100.64.0.1"))
        val seen = mutableListOf<ConnectionState>()
        val job = launch(Dispatchers.Unconfined) { m.state.collect { seen += it } }
        m.connect(server("100.64.0.1"))
        job.cancel()
        assertTrue(seen.contains(ConnectionState.Connecting("id", ConnectionFailure.TABLET_UNREACHABLE)))
    }

    @Test fun heartbeatTracksOpenCodeAndDetectsDrop() = runBlocking {
        val probe = FakeProbe(setOf("100.64.0.1"))
        val m = manager(probe)
        m.connect(server("100.64.0.1"))
        assertEquals(RemoteStatus(openCodeRunning = true, paused = false), m.remote.value)

        probe.openCodeRunning = false
        assertTrue(m.checkAlive())
        assertEquals(false, m.remote.value?.openCodeRunning)

        probe.down = true
        assertFalse(m.checkAlive())
        // Tek bir kaçırılan kalp atışı bağlantıyı düşürmez; karar ViewModel'deki bekçide.
        assertTrue(m.state.value is ConnectionState.Connected)
        m.connect(server("100.64.0.1"))
        assertEquals(ConnectionState.Failed("id", ConnectionFailure.TABLET_UNREACHABLE), m.state.value)
        assertNull(m.remote.value)
    }

    @Test fun tailscaleHostDetection() {
        assertTrue(ConnectionManager.isTailscaleHost("100.64.0.1"))
        assertTrue(ConnectionManager.isTailscaleHost("100.127.255.255"))
        assertTrue(ConnectionManager.isTailscaleHost("tablet.tail1234.ts.net"))
        assertTrue(ConnectionManager.isTailscaleHost("[fd7a:115c:a1e0::1]"))
        assertFalse(ConnectionManager.isTailscaleHost("100.128.0.1"))
        assertFalse(ConnectionManager.isTailscaleHost("192.168.1.20"))
        assertFalse(ConnectionManager.isTailscaleHost("100.64.0"))
    }

    @Test fun networkErrorsAreClassified() {
        assertEquals(HealthResult.REFUSED, OkHttpServerProbe.classify(ConnectException("Failed to connect to /100.64.0.1:8080: ECONNREFUSED (Connection refused)")))
        assertEquals(HealthResult.UNREACHABLE, OkHttpServerProbe.classify(SocketTimeoutException("timeout")))
        assertEquals(HealthResult.UNREACHABLE, OkHttpServerProbe.classify(NoRouteToHostException("No route")))
        assertEquals(HealthResult.UNREACHABLE, OkHttpServerProbe.classify(IOException("x", ConnectException("connect timed out"))))
        assertEquals(HealthResult.REFUSED, OkHttpServerProbe.classify(IOException("x", ConnectException("Connection refused"))))
    }

    @Test fun statusBodyIsParsed() {
        val s = OkHttpServerProbe.parseStatus("""{"openCodeRunning":false,"activeModel":null,"deviceName":"t","version":"1","uptimeSeconds":3,"paused":true}""")
        assertEquals(StatusResult(TokenStatus.VALID, openCodeRunning = false, paused = true), s)
        assertEquals(StatusResult(TokenStatus.VALID, openCodeRunning = true, paused = false), OkHttpServerProbe.parseStatus("""{"openCodeRunning":true}"""))
    }

    @Test fun pingReportsOnlineAppOffAndOffline() = runBlocking {
        val probe = FakeProbe(healthy = setOf("10.0.0.1"), refused = setOf("10.0.0.2"))
        val m = manager(probe)
        assertEquals(Reachability.ONLINE, m.ping(server("100.64.0.9", "10.0.0.1")))
        assertEquals(Reachability.APP_OFF, m.ping(server("10.0.0.2")))
        assertEquals(Reachability.OFFLINE, m.ping(server("10.0.0.3")))
        // Yoklama bağlantı durumunu değiştirmez.
        assertEquals(ConnectionState.Idle, m.state.value)
    }
}
