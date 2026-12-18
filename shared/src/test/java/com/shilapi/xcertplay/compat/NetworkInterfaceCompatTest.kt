package com.shilapi.xcertplay.compat

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Collections

class NetworkInterfaceCompatTest {
    private fun addresses(vararg values: InetAddress) = Collections.enumeration(values.toList())

    @Test fun scopedLinkLocalAddressProvidesTheKernelIndexWithoutReadingSysfs() {
        val bytes = InetAddress.getByName("fe80::1").address
        val ipv6 = Inet6Address.getByAddress(null, bytes, 37)
        val result = legacyInterfaceIndex(addresses(InetAddress.getByName("10.1.2.3"), ipv6)) {
            error("a scoped address already provides the index")
        }
        assertEquals(37, result)
    }

    @Test fun ipv4AndScopelessLinksReadTheInterfaceIndexAndTrimKernelNewlines() {
        for (host in listOf("10.1.2.3", "fe80::1")) {
            assertEquals(9, legacyInterfaceIndex(addresses(InetAddress.getByName(host))) { "9\n" })
        }
    }

    @Test fun unavailableOrMalformedIndexDoesNotInventAScope() {
        for (value in listOf("", "-1", "0", "not an index", "2147483648")) {
            assertEquals(0, legacyInterfaceIndex(addresses()) { value })
        }
        assertEquals(0, legacyInterfaceIndex(addresses()) { throw SecurityException() })
        assertEquals(0, legacyInterfaceIndex(addresses()) { throw java.io.IOException() })
    }
}
