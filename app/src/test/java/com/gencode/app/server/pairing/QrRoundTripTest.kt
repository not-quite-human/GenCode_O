package com.gencode.app.server.pairing

import com.gencode.app.core.pairing.PairingParseResult
import com.gencode.app.core.pairing.PairingPayload
import com.gencode.app.server.net.DeviceAddress
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrRoundTripTest {
    private val addrs = listOf(
        DeviceAddress("wlan0", "192.168.1.20", false),
        DeviceAddress("tun0", "100.101.102.103", true),
    )

    @Test fun tailscaleIpComesFirst() {
        val p = buildPairingPayload("Tablet", addrs, 8080, "tok")!!
        assertEquals(listOf("100.101.102.103", "192.168.1.20"), p.hosts)
    }

    @Test fun noAddressOrTokenMeansNoQr() {
        assertNull(buildPairingPayload("Tablet", emptyList(), 8080, "tok"))
        assertNull(buildPairingPayload("Tablet", addrs, 8080, null))
    }

    @Test fun generatedQrDecodesBackToSamePayload() {
        val payload = buildPairingPayload("Xiaomi Pad", addrs, 8080, "A".repeat(43))!!
        val m = QrCodeGenerator.matrix(payload.toJson())
        val source = RGBLuminanceSource(m.width, m.height, QrCodeGenerator.pixels(m))
        val text = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
        assertEquals(PairingParseResult.Ok(payload), PairingPayload.parse(text))
    }
}
