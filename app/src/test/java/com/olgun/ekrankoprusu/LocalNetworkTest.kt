package com.olgun.ekrankoprusu

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class LocalNetworkTest {
    private fun ip(value: String) = InetAddress.getByName(value)
    @Test fun sameSubnetOnly() {
        val lan = LocalNetwork(ip("192.168.1.35") as Inet4Address, 24)
        assertTrue(lan.contains(ip("192.168.1.200")))
        assertFalse(lan.contains(ip("192.168.2.35")))
        assertFalse(lan.contains(ip("::1")))
    }
    @Test fun nonByteAlignedSubnet() {
        val lan = LocalNetwork(ip("10.0.0.70") as Inet4Address, 26)
        assertTrue(lan.contains(ip("10.0.0.127")))
        assertFalse(lan.contains(ip("10.0.0.63")))
        assertFalse(lan.contains(ip("10.0.0.128")))
    }
}
