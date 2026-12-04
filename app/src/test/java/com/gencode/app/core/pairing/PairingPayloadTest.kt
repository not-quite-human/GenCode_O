package com.gencode.app.core.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingPayloadTest {
    private fun ok(r: PairingParseResult) = (r as PairingParseResult.Ok).payload

    @Test fun jsonHasSpecFieldsInOrder() {
        val p = PairingPayload(name = "Tablet", hosts = listOf("100.64.0.5", "192.168.1.20"), port = 8080, token = "abc")
        assertEquals("""{"v":1,"name":"Tablet","hosts":["100.64.0.5","192.168.1.20"],"port":8080,"token":"abc"}""", p.toJson())
    }

    @Test fun roundTrip() {
        val p = PairingPayload(name = "Tablet", hosts = listOf("100.64.0.5"), port = 9000, token = "t0k-en_")
        assertEquals(p, ok(PairingPayload.parse(p.toJson())))
    }

    @Test fun nonGenCodeContentIsRejected() {
        assertEquals(PairingParseResult.NotGenCode, PairingPayload.parse("https://example.com"))
        assertEquals(PairingParseResult.NotGenCode, PairingPayload.parse("""{"foo":1}"""))
        assertEquals(PairingParseResult.NotGenCode, PairingPayload.parse(null))
    }

    @Test fun newerVersionIsReported() {
        val r = PairingPayload.parse("""{"v":2,"name":"x","hosts":["1.2.3.4"],"port":1,"token":"t"}""")
        assertEquals(PairingParseResult.UnsupportedVersion(2), r)
    }

    @Test fun invalidValuesAreRejected() {
        fun reason(hosts: List<String>, port: Int, token: String) =
            (PairingPayload.validate("n", hosts, port, token) as PairingParseResult.Invalid).reason
        assertEquals(InvalidReason.HOSTS, reason(emptyList(), 8080, "t"))
        assertEquals(InvalidReason.HOST_FORMAT, reason(listOf("1.2.3.4/evil"), 8080, "t"))
        assertEquals(InvalidReason.HOST_FORMAT, reason(listOf("a b"), 8080, "t"))
        assertEquals(InvalidReason.PORT, reason(listOf("1.2.3.4"), 0, "t"))
        assertEquals(InvalidReason.PORT, reason(listOf("1.2.3.4"), 70000, "t"))
        assertEquals(InvalidReason.TOKEN, reason(listOf("1.2.3.4"), 8080, "  "))
    }

    @Test fun blankNameFallsBackAndHostsAreCleaned() {
        val p = ok(PairingPayload.validate(" ", listOf(" 1.2.3.4 ", "1.2.3.4", ""), 8080, " tok "))
        assertEquals(PairingPayload.DEFAULT_NAME, p.name)
        assertEquals(listOf("1.2.3.4"), p.hosts)
        assertEquals("tok", p.token)
        assertTrue(p.hosts.size == 1)
    }
}
