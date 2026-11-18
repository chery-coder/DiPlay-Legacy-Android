package com.shilapi.xcertplay.orchestration

/**
 * Pure resolution of the Bluetooth addresses the wireless bootstrap pages
 * (IKUZ2R). Units whose Bluetooth is vendor-managed (e.g. ANW-only head
 * units) expose no system BluetoothAdapter, so no framework BluetoothDevice
 * can ever be selected for them — yet the known phones and the manually
 * entered address are still page-able through the hybrid stacks. The
 * bootstrap therefore runs on addresses, not on framework devices.
 *
 * Priority: known-phone candidates first, then the selected framework
 * device, then the manually entered address. Only the first non-empty
 * source is used; every address is validated before it is returned.
 *
 * Framework-free on purpose: the address check replicates
 * BluetoothAdapter.checkBluetoothAddress (17 chars, six hex pairs,
 * colon-separated) so this file stays unit-testable on the JVM.
 */
internal object WirelessBootstrapTargets {

    private val ADDRESS_REGEX = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")

    fun isBluetoothAddress(value: String?): Boolean =
        value != null && ADDRESS_REGEX.matches(value)

    fun resolve(
        deviceAddress: String?,
        candidateAddresses: List<String>,
        manualAddress: String?,
    ): List<String> {
        val candidates = candidateAddresses.filter { isBluetoothAddress(it) }
        if (candidates.isNotEmpty()) return candidates
        val device = deviceAddress?.takeIf { isBluetoothAddress(it) }
        if (device != null) return listOf(device)
        val manual = manualAddress?.takeIf { isBluetoothAddress(it) }
        if (manual != null) return listOf(manual)
        return emptyList()
    }
}
