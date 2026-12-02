package com.gencode.app.server.net

import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class NetworkAddressesTest {
    @Test
    fun tailscaleRange_isCgnat() {
        assertTrue(NetworkAddresses.isTailscaleIp("100.64.0.1"))
        assertTrue(NetworkAddresses.isTailscaleIp("100.101.102.103"))
        assertTrue(NetworkAddresses.isTailscaleIp("100.127.255.254"))
    }

    @Test
    fun otherAddresses_areNotTailscale() {
        assertFalse(NetworkAddresses.isTailscaleIp("100.63.255.255"))
        assertFalse(NetworkAddresses.isTailscaleIp("100.128.0.1"))
        assertFalse(NetworkAddresses.isTailscaleIp("192.168.1.20"))
        assertFalse(NetworkAddresses.isTailscaleIp("10.0.0.5"))
        assertFalse(NetworkAddresses.isTailscaleIp("not-an-ip"))
    }
}
