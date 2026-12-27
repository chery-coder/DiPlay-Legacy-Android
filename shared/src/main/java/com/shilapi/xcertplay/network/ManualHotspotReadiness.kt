package com.shilapi.xcertplay.network

import java.io.InterruptedIOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

internal data class HotspotInterfaceSnapshot(
    val name: String,
    val index: Int,
    val up: Boolean,
    val addresses: List<InetAddress>,
    val wireless: Boolean,
)

internal data class HotspotNetworkSnapshot(
    val interfaces: List<HotspotInterfaceSnapshot>,
    val apInterfaces: Set<String>?,
    val wifiUpstreams: Set<String>?,
    val defaultInterface: String?,
    val consistent: Boolean = true,
    val apEnabled: Boolean? = true,
)

internal data class HotspotSelection(val name: String, val index: Int, val address: InetAddress) {
    fun sameAddress(other: HotspotSelection): Boolean = name == other.name && index == other.index &&
        address.address.contentEquals(other.address.address) &&
        (address as? Inet6Address)?.scopeId == (other.address as? Inet6Address)?.scopeId
}

internal fun selectHotspotInterface(snapshot: HotspotNetworkSnapshot, log: (String) -> Unit): HotspotSelection? {
    if (!snapshot.consistent || snapshot.apEnabled == false) {
        log("hotspot sample rejected: network_changed=${!snapshot.consistent} apEnabled=${snapshot.apEnabled}")
        return null
    }
    return snapshot.interfaces.mapNotNull { iface ->
        val owned = snapshot.apInterfaces?.contains(iface.name) == true
        val upstream = snapshot.wifiUpstreams?.contains(iface.name) == true
        val hotspotAddress = wirelessHostAddress(iface.addresses.filter {
            it is Inet6Address && it.isLinkLocalAddress || publishesHotspotAddress(it)
        }, iface.index)
        // A vendor AP interface may publish a non-private subnet (e.g. 198.18.34.x on a VLAN);
        // the wider rule applies only to an interface already named as the hotspot.
        val address = if (owned) hotspotAddress else hotspotAddress?.takeIf {
            it !is Inet4Address || it.isSiteLocalAddress
        }
        // On Android 4.2 the kernel index can be unreadable even on a working IPv4 AP.
        // IPv4 needs no scope, but give up that identity check only with independent evidence.
        val verifiedLegacyIpv4 = iface.index == 0 && owned && snapshot.apEnabled == true &&
            snapshot.wifiUpstreams != null && !upstream && snapshot.defaultInterface != iface.name &&
            address is Inet4Address && address.isSiteLocalAddress
        val reason = when {
            !iface.up -> "interface_down"
            iface.index <= 0 && !verifiedLegacyIpv4 -> "index_unavailable"
            address == null -> "address_unavailable"
            owned -> "platform_ap"
            snapshot.apInterfaces != null -> "not_platform_ap"
            upstream -> "wifi_upstream"
            snapshot.defaultInterface == iface.name -> "default_network_without_ap_evidence"
            snapshot.wifiUpstreams == null -> "upstream_unobservable"
            !iface.wireless -> "no_ap_evidence"
            else -> "wireless_non_upstream"
        }
        log("hotspot candidate iface=${iface.name} index=${iface.index} " +
            "family=${if (address is Inet6Address) "IPv6" else if (address != null) "IPv4" else "none"} " +
            "scope=${(address as? Inet6Address)?.scopeId ?: 0} evidence=$reason " +
            "ap=${snapshot.apInterfaces?.let { if (owned) "yes" else "no" } ?: "unobservable"} " +
            "defaultConflict=${owned && (upstream || snapshot.defaultInterface == iface.name)}")
        if (reason != "platform_ap" && reason != "wireless_non_upstream") null
        else {
            val priority = when {
                verifiedLegacyIpv4 -> 90
                owned -> 100
                else -> 0
            }
            priority to HotspotSelection(iface.name, iface.index, address!!)
        }
    }.sortedWith(compareByDescending<Pair<Int, HotspotSelection>> { it.first }.thenBy { it.second.name })
        .firstOrNull()?.second
}

internal class ManualHotspotReadiness(
    private val sample: () -> HotspotNetworkSnapshot,
    private val cancelled: () -> Boolean,
    private val pause: (Long) -> Unit,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val log: (String) -> Unit = {},
    private val configuredInterface: String? = null,
    /** False when Android has no Wi-Fi service (DiPlay #1400), which changes only what a timeout says. */
    private val wifiServicePresent: Boolean = true,
) {
    fun await(timeoutMillis: Long): HotspotSelection {
        val deadline = nowMillis() + timeoutMillis
        var previous: HotspotSelection? = null
        var stable = 0
        var last: HotspotNetworkSnapshot? = null
        while (true) {
            if (cancelled()) throw InterruptedIOException("Hotspot readiness cancelled")
            if (nowMillis() >= deadline) throw notReady(last)
            last = sample()
            val selected = selectHotspotInterface(last, log)
            if (cancelled()) throw InterruptedIOException("Hotspot readiness cancelled")
            stable = if (selected != null && previous?.sameAddress(selected) == true) stable + 1 else 1
            previous = selected
            if (selected != null && stable >= WirelessStartupPolicy.STABLE_SAMPLES && nowMillis() < deadline) {
                log("hotspot interface confirmed iface=${selected.name} index=${selected.index} atMs=${nowMillis()}")
                return selected
            }
            pause(minOf(WirelessStartupPolicy.INTERFACE_POLL_MILLIS, (deadline - nowMillis()).coerceAtLeast(1)))
        }
    }

    private fun notReady(last: HotspotNetworkSnapshot?): WirelessStartupException {
        // Without a Wi-Fi service Android names no hotspot interface, and the search by interface kind found
        // none either. Only the driver can name it, so the failure says where (DiPlay #1400).
        if (!wifiServicePresent && configuredInterface.isNullOrBlank()) return WirelessStartupException(
            WirelessStartupFailure.HOTSPOT_NOT_READY, ManualHotspotLines.interfaceRequired(),
            HotspotFailureCause.HOTSPOT_INTERFACE_REQUIRED,
        )
        return WirelessStartupException(
            WirelessStartupFailure.HOTSPOT_NOT_READY, "Hotspot network is not ready",
            if (last != null && lacksConfiguredInterface(last)) HotspotFailureCause.HOTSPOT_INTERFACE_NOT_FOUND else null,
        )
    }

    private fun lacksConfiguredInterface(snapshot: HotspotNetworkSnapshot): Boolean {
        val name = configuredInterface?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return snapshot.apEnabled == true && snapshot.interfaces.isNotEmpty() && snapshot.interfaces.none { it.name == name }
    }
}
