package com.gencode.app.client.connection

import com.gencode.app.core.pairing.BlobStorage
import com.gencode.app.core.pairing.PairedServer
import com.gencode.app.core.pairing.PairedServerRepository
import com.gencode.app.core.pairing.SecretBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeProbe(
    private val healthy: Set<String>,
    private val tokens: Map<String, TokenStatus> = emptyMap(),
) : ServerProbe {
    val healthCalls = mutableListOf<String>()
    override suspend fun health(host: String, port: Int): Boolean { healthCalls += host; return host in healthy }
    override suspend fun tokenStatus(host: String, port: Int, token: String) = tokens[host] ?: TokenStatus.VALID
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
    private fun manager(probe: ServerProbe) =
        ConnectionManager(PairedServerRepository(storage, box, Dispatchers.Unconfined), probe)

    private fun server(vararg hosts: String) = PairedServer("id", "Tablet", hosts.toList(), 8080, "tok", 0)

    @Test fun usesFirstWorkingHostInOrder() = runBlocking {
        val probe = FakeProbe(healthy = setOf("192.168.1.20", "10.0.0.9"))
        val r = manager(probe).connect(server("100.64.0.1", "192.168.1.20", "10.0.0.9"))
        assertEquals("192.168.1.20", (r as ConnectionState.Connected).host)
        assertEquals(listOf("100.64.0.1", "192.168.1.20"), probe.healthCalls) // üçüncüye hiç sıra gelmedi
        assertEquals("http://192.168.1.20:8080", r.baseUrl)
    }

    @Test fun noHostAnswersMeansUnreachable() = runBlocking {
        val m = manager(FakeProbe(healthy = emptySet()))
        val r = m.connect(server("100.64.0.1", "192.168.1.20"))
        assertEquals(ConnectionState.Failed("id", ConnectionFailure.UNREACHABLE), r)
        assertEquals(r, m.state.value)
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
}
