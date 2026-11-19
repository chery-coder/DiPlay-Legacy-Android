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
        fun fromAddress(localAddress: InetAddress?): AirPlayTransportTag {
            if (localAddress == null) return UNKNOWN
            if (localAddress.isLoopbackAddress) return WIRED
            if (localAddress is Inet6Address && localAddress.isLinkLocalAddress) return WIRED
            return WIRELESS
        }
    }
}
