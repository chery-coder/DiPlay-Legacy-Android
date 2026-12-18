package com.shilapi.xcertplay.compat

import android.os.Build
import java.io.File
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Enumeration

/** NetworkInterface.getIndex() only entered the Android API in KitKat. */
internal fun NetworkInterface.compatIndex(): Int {
    if (isRealSdkAtLeast(Build.VERSION_CODES.KITKAT)) {
        try {
            // Reserve zero for the legacy fallback below. Preserve an invalid framework
            // index as unavailable so it cannot qualify for that fallback.
            return index.takeIf { it > 0 } ?: -1
        } catch (_: NoSuchMethodError) {
            // Some vendor libcores also omit this method on KitKat.
        }
    }
    return legacyInterfaceIndex(inetAddresses) { File("/sys/class/net/$name/ifindex").readText() }
}

internal fun legacyInterfaceIndex(addresses: Enumeration<InetAddress>, readIndex: () -> String): Int {
    // The kernel's link-local scope is the interface index; use it even when sysfs is restricted.
    for (address in addresses) {
        if (address is Inet6Address && address.isLinkLocalAddress && address.scopeId > 0) {
            return address.scopeId
        }
    }
    return runCatching { readIndex().trim().toIntOrNull()?.takeIf { it > 0 } }.getOrNull() ?: 0
}
