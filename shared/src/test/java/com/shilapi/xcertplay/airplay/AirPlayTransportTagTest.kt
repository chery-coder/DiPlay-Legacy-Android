package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

class AirPlayTransportTagTest {

    @Test
    fun loopbackAddressIsWired() {
        assertEquals(AirPlayTransportTag.WIRED, AirPlayTransportTag.fromAddress(InetAddress.getByName("127.0.0.1")))
        assertEquals(AirPlayTransportTag.WIRED, AirPlayTransportTag.fromAddress(InetAddress.getByName("::1")))
    }

    @Test
    fun canonicalWiredTunLinkLocalIsWired() {
        assertEquals(AirPlayTransportTag.WIRED, AirPlayTransportTag.fromAddress(InetAddress.getByName("fe80::2")))
    }

    @Test
    fun wifiLinkLocalIpv6IsWireless() {
        assertEquals(
            AirPlayTransportTag.WIRELESS,
            AirPlayTransportTag.fromAddress(InetAddress.getByName("fe80::1a2b:3cff:fe4d:5e6f")),
        )
    }

    @Test
    fun ipv4HotspotAddressIsWireless() {
        assertEquals(AirPlayTransportTag.WIRELESS, AirPlayTransportTag.fromAddress(InetAddress.getByName("192.168.43.1")))
    }

    @Test
    fun nullAddressIsUnknown() {
        assertEquals(AirPlayTransportTag.UNKNOWN, AirPlayTransportTag.fromAddress(null))
    }
}
