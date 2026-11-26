package com.shilapi.xcertplay.airplay

import java.net.Inet6Address
import java.net.InetAddress

/**
 * Identifies the physical/network transport over which an AirPlay session was established.
 * Used for dual-link stream routing and diagnostic logging.
 */
enum class AirPlayTransportTag {
    WIRED,
    WIRELESS,
    UNKNOWN;

    companion object {
        private val WIRED_IFACE_PREFIXES = listOf("tun", "usb", "ncm", "rndis", "eth")
        private val WIRELESS_IFACE_PREFIXES = listOf("wlan", "ap", "p2p", "swlan", "wifi", "softap")

        fun fromAddress(localAddress: InetAddress?): AirPlayTransportTag {
            if (localAddress == null) return UNKNOWN
            if (localAddress.isLoopbackAddress) return WIRED
            if (localAddress is Inet6Address && localAddress.isLinkLocalAddress) {
                val iface = extractInterfaceName(localAddress)
                if (iface != null) {
                    if (WIRELESS_IFACE_PREFIXES.any { iface.startsWith(it) }) return WIRELESS
                    if (WIRED_IFACE_PREFIXES.any { iface.startsWith(it) }) return WIRED
                }
                // IKTCRS Q6: Wi-Fi hotspot/P2P also uses IPv6 link-local (fe80::...)
                // addresses. Only treat the canonical wired TUN link-local address
                // (fe80::2) as WIRED when no interface scope disambiguates it.
                return if (isWiredTunLinkLocal(localAddress)) WIRED else WIRELESS
            }
            return WIRELESS
        }

        private fun extractInterfaceName(address: Inet6Address): String? {
            address.scopedInterface?.name?.takeIf { it.isNotBlank() }?.let { return it.lowercase() }
            val host = address.hostAddress ?: return null
            val pct = host.indexOf('%')
            return if (pct >= 0 && pct + 1 < host.length) host.substring(pct + 1).lowercase() else null
        }

        private fun isWiredTunLinkLocal(address: Inet6Address): Boolean {
            val bytes = address.address
            if (bytes.size != 16) return false
            // fe80::2 -> [0xfe, 0x80, 0, ..., 0, 0x02]
            if ((bytes[0].toInt() and 0xFF) != 0xFE || (bytes[1].toInt() and 0xFF) != 0x80) return false
            for (i in 2..14) {
                if (bytes[i].toInt() != 0) return false
            }
            return (bytes[15].toInt() and 0xFF) == 0x02
        }
    }
}
