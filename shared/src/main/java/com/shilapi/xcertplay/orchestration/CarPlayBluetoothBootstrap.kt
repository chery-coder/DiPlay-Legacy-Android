package com.shilapi.xcertplay.orchestration

import android.Manifest
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.shilapi.xcertplay.bluetooth.BluetoothAddressResolver
import com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager
import com.shilapi.xcertplay.compat.BluetoothCompat
import com.shilapi.xcertplay.orchestration.WirelessCarPlayConnection.Companion.IAP2_IPHONE_UUID
import com.shilapi.xcertplay.transport.IphoneCarPlayConfiguration
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Platform adapter selection, diagnostics and native profile release during wireless bootstrap. */
internal class CarPlayBluetoothBootstrap(
    private val runtime: CarPlayController.TransportHost,
) {
    private val config = runtime.config
    private val appContext = runtime.appContext
    private val bluetoothAdapter = BluetoothCompat.getAdapter(appContext)

    fun awaitAdapter(stale: () -> Boolean) {
        // Issue #79: without a Bluetooth adapter, wireless CarPlay is impossible —
        // iPhone needs Bluetooth for discovery/pairing. Fail fast instead of waiting
        // 60s for a Wi-Fi connection that will never come.
        // Issue #138: gate on the hybrid adapter (vendor service + standard Android),
        // not the raw Android adapter alone — on some head units (e.g. ECARX E01)
        // Bluetooth only works through the vendor Bluetooth service while
        // getDefaultAdapter() reports null or disabled.
        val hybridBt = CarPlayBluetoothManager.get(appContext)
        runtime.wirelessChain(1, "Bluetooth adapter supported")
        if (!hybridBt.isSupported()) {
            runtime.debugLog(
                "wireless Bluetooth stacks hsaeService=${hybridBt.hsae.hasHsaeService()} " +
                    "anwPhoneLink=${hybridBt.hsae.hasAnwPhoneLink()} " +
                    "android=${hybridBt.android.isSupported()} " +
                    "usbDongle=${hybridBt.usbDongle?.isSupported() == true}",
            )
            // IKT54J: at cold boot a USB Bluetooth dongle can still be
            // enumerating when the first bring-up runs, so "no adapter"
            // here can be a race rather than a fact — the run used to
            // fail with "Use wired USB instead" and then heal itself
            // minutes later through host retries. Poll briefly for the
            // adapter to appear before failing; a stale run (newer
            // generation, stop latch, shutdown) aborts the wait at once.
            val adapterWaitDeadlineNanos = System.nanoTime() +
                BLUETOOTH_ADAPTER_WAIT_MILLIS * 1_000_000L
            var adapterWaitLogged = false
            while (!hybridBt.isSupported() &&
                !stale() &&
                System.nanoTime() < adapterWaitDeadlineNanos
            ) {
                if (!adapterWaitLogged) {
                    adapterWaitLogged = true
                    runtime.debugLog(
                        "wireless Bluetooth adapter not detected yet; waiting up to " +
                            "${BLUETOOTH_ADAPTER_WAIT_MILLIS}ms for USB enumeration (IKT54J)",
                    )
                }
                try {
                    Thread.sleep(500L)
                } catch (_: InterruptedException) {
                    break
                }
            }
            if (hybridBt.isSupported()) {
                runtime.debugLog("wireless Bluetooth adapter appeared during the enumeration wait")
            }
        }
        if (!hybridBt.isSupported()) {
            throw IOException(
                "No Bluetooth adapter on this head unit; wireless CarPlay requires Bluetooth " +
                    "for iPhone discovery. Use wired USB instead."
            )
        }
        // Issue #117: adapter present but switched off — the iPhone can never discover
        // the head unit, so fail fast with an actionable message instead of the 60s
        // Wi-Fi wait ending in "Timed out waiting for iPhone to connect over Wi-Fi hotspot".
        // Issue #165: try enabling Bluetooth first. The old code threw here
        // without ever calling enable(), so head units whose Bluetooth
        // starts off (e.g. Rockchip rkpx3, no BT switch in Android
        // settings) could never get past this check.
        if (!hybridBt.isEnabled()) {
            runCatching { hybridBt.enable() }
            val enableDeadlineNanos = System.nanoTime() + 3_000_000_000L
            while (!hybridBt.isEnabled() && System.nanoTime() < enableDeadlineNanos) {
                try {
                    Thread.sleep(200L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        runtime.wirelessChain(2, "Bluetooth enabled")
        if (!hybridBt.isEnabled()) {
            // Issue #157: some vendor stacks (e.g. YunOS on Roewe RX5) keep Bluetooth
            // on outside the Android framework, so the framework adapter reports
            // disabled while the phone is already paired in the car system. When the
            // user already entered the iPhone address manually, Bluetooth discovery
            // is not needed, so proceed with a warning instead of failing here; the
            // chain below already skips Bluetooth when no device is selected.
            val savedPhone = config.wirelessBluetoothDeviceAddress
            if (savedPhone.isNullOrBlank()) {
                throw IOException(
                    "Bluetooth is turned off on this head unit; wireless CarPlay requires Bluetooth " +
                        "for iPhone discovery. Turn on Bluetooth in the head unit system settings " +
                        "and retry, or use wired USB instead."
                )
            }
            runtime.debugLog(
                "wireless Bluetooth reported off by the framework; proceeding with the " +
                    "manually entered iPhone address (Bluetooth may be managed by a vendor stack)"
            )
        }
    }

    fun enableAdapter(): BluetoothAdapter? {
        val adapter = bluetoothAdapter
        if (adapter != null && !adapter.isEnabled) {
            try { adapter.enable() } catch (_: SecurityException) {
                runtime.connectionDiagnostic("Bluetooth enable denied")
            } catch (_: Exception) {
                // Continue through the vendor and USB stacks.
            }
            // Upstream #822: wait only while the adapter is actually turning on;
            // break early on other states instead of sleeping the full deadline.
            val enableDeadlineNanos = System.nanoTime() + 3_000_000_000L
            while (!adapter.isEnabled && System.nanoTime() < enableDeadlineNanos) {
                val state = runCatching { adapter.state }.getOrNull()
                if (state != BluetoothAdapter.STATE_TURNING_ON) break
                try {
                    Thread.sleep(200L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        return adapter
    }

    fun deviceName(device: BluetoothDevice): String? = try {
        device.name
    } catch (_: SecurityException) {
        runtime.connectionDiagnostic("Bluetooth name unavailable: permission revoked")
        null
    }

    fun selectWirelessBluetoothDevice(adapter: BluetoothAdapter): BluetoothDevice {
        val hybridBt = CarPlayBluetoothManager.get(appContext)
        val usbDongle = hybridBt.usbDongle
        val dongleActive = usbDongle != null && usbDongle.isEnabled()

        if (dongleActive) {
            val connected = usbDongle.getConnectedDevice()
            if (connected != null && BluetoothAdapter.checkBluetoothAddress(connected.address)) {
                Log.i(
                    IphoneCarPlayConfiguration.TAG,
                    "Using connected device from USB dongle: ${connected.name} (${connected.address})",
                )
                return adapter.getRemoteDevice(connected.address)
            }
            val paired = usbDongle.getPairedDevices()
            config.wirelessBluetoothDeviceAddress?.let { selected ->
                paired.firstOrNull { it.address.equals(selected, ignoreCase = true) }?.let {
                    return adapter.getRemoteDevice(it.address)
                }
            }
            if (paired.isNotEmpty()) {
                val pairedIPhones = paired.filter { it.name.contains("iPhone", ignoreCase = true) }
                if (pairedIPhones.size == 1 && BluetoothAdapter.checkBluetoothAddress(pairedIPhones.single().address)) {
                    return adapter.getRemoteDevice(pairedIPhones.single().address)
                }
                if (paired.size == 1 && BluetoothAdapter.checkBluetoothAddress(paired.first().address)) {
                    return adapter.getRemoteDevice(paired.first().address)
                }
            }
            // USB dongle is active and waiting for initial pairing/inbound connection from iPhone.
            // Do not pick an unrelated audio-only device from Android native Bluetooth, which would
            // cause continuous 5s Page Timeouts and block the USB dongle from answering inquiry scans.
            throw IOException("USB Bluetooth dongle active; waiting for initial iPhone pairing to ${usbDongle.getStatus().localBdAddr ?: "dongle"}")
        }

        val bonded = try {
            adapter.bondedDevices.orEmpty()
        } catch (denied: SecurityException) {
            throw IOException("Bluetooth pairing information is unavailable", denied)
        }
        config.wirelessBluetoothDeviceAddress?.let { selected ->
            bonded.firstOrNull { it.address.equals(selected, ignoreCase = true) }?.let { return it }
            if (BluetoothAdapter.checkBluetoothAddress(selected)) {
                runCatching { adapter.getRemoteDevice(selected) }.getOrNull()?.let { return it }
            }
            runtime.debugLog("saved wireless iPhone is no longer paired; falling back to current bonded devices")
        }
        val iPhones = bonded.filter { device ->
            deviceName(device)?.contains("iPhone", ignoreCase = true) == true
        }
        val directlyConnectedIPhones = iPhones.filter(::isBluetoothDeviceConnected)
        Log.i(
            IphoneCarPlayConfiguration.TAG,
            "wireless Bluetooth bondedIPhones=${iPhones.size} " +
                "directlyConnected=${directlyConnectedIPhones.size}",
        )
        val connectedIPhones = if (directlyConnectedIPhones.isNotEmpty()) {
            directlyConnectedIPhones
        } else {
            val connectedAddresses = connectedBluetoothDevices(adapter).mapTo(mutableSetOf()) {
                it.address
            }
            iPhones.filter { it.address in connectedAddresses }
        }
        if (connectedIPhones.size == 1) return connectedIPhones.single()
        if (connectedIPhones.size > 1) {
            throw IOException(
                "Multiple connected iPhones found: " +
                    connectedIPhones.joinToString { "${deviceName(it) ?: "iPhone"} (${it.address})" },
            )
        }
        if (iPhones.size == 1) return iPhones.single()
        if (iPhones.size > 1) {
            throw IOException(
                "Multiple bonded iPhones found and none is currently connected; " +
                    "connect one iPhone and retry",
            )
        }
        val connectedDevice = hybridBt.getConnectedDevice()
        if (connectedDevice != null && BluetoothAdapter.checkBluetoothAddress(connectedDevice.address)) {
            Log.i(
                IphoneCarPlayConfiguration.TAG,
                "Using connected device from ${hybridBt.getAdapterName()}: " +
                    "${connectedDevice.name} (${connectedDevice.address})",
            )
            return adapter.getRemoteDevice(connectedDevice.address)
        }
        val pairedDevices = hybridBt.getPairedDevices()
        val pairedIPhones = pairedDevices.filter { it.name.contains("iPhone", ignoreCase = true) }
        if (pairedIPhones.size == 1 && BluetoothAdapter.checkBluetoothAddress(pairedIPhones.single().address)) {
            Log.i(
                IphoneCarPlayConfiguration.TAG,
                "Using single paired iPhone from ${hybridBt.getAdapterName()}: " +
                    "${pairedIPhones.single().name} (${pairedIPhones.single().address})",
            )
            return adapter.getRemoteDevice(pairedIPhones.single().address)
        }
        if (pairedDevices.size == 1 && BluetoothAdapter.checkBluetoothAddress(pairedDevices.single().address)) {
            Log.i(
                IphoneCarPlayConfiguration.TAG,
                "Using single paired device from ${hybridBt.getAdapterName()}: " +
                    "${pairedDevices.single().name} (${pairedDevices.single().address})",
            )
            return adapter.getRemoteDevice(pairedDevices.single().address)
        }
        if (bonded.size == 1) return bonded.single()
        throw IOException(
            "No unambiguous bonded iPhone found; pair one iPhone and retry",
        )
    }

    /** Reads cached service metadata only; it does not start/cancel discovery or require SCAN. */
    fun logBluetoothConnectionSnapshot(device: BluetoothDevice, point: String) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                runtime.connectionDiagnostic("Bluetooth snapshot point=$point unavailable reason=connect-permission")
                return
            }
            val bondState = device.bondState
            val adapterState = bluetoothAdapterStateName()
            val bondName = when (bondState) {
                BluetoothDevice.BOND_NONE -> "NONE"
                BluetoothDevice.BOND_BONDING -> "BONDING"
                BluetoothDevice.BOND_BONDED -> "BONDED"
                else -> "UNKNOWN"
            }
            val cachedServices = runCatching { device.uuids }
            val uuids = cachedServices.getOrNull()
            val service = UUID.fromString(IAP2_IPHONE_UUID)
            runtime.connectionDiagnostic(
                "Bluetooth snapshot point=$point enabled=${bluetoothAdapter?.isEnabled} " +
                    "adapterState=$adapterState " +
                    "bondState=$bondState bondName=$bondName cachedServicesReadable=${cachedServices.isSuccess} " +
                    "cachedServiceCount=${uuids?.size ?: "unknown"} " +
                    "cachedIap2Service=${uuids?.any { it.uuid == service } ?: "unknown"}",
            )
        } catch (error: RuntimeException) {
            runtime.connectionDiagnostic("Bluetooth snapshot point=$point unavailable failureClass=${runtime.diagnosticFailureClass(error)}")
        }
    }

    private fun bluetoothAdapterStateName(): String =
        runCatching { bluetoothAdapter?.state }.getOrNull()?.let { state ->
            when (state) {
                BluetoothAdapter.STATE_OFF -> "OFF"
                BluetoothAdapter.STATE_TURNING_ON -> "TURNING_ON"
                BluetoothAdapter.STATE_ON -> "ON"
                BluetoothAdapter.STATE_TURNING_OFF -> "TURNING_OFF"
                else -> "UNKNOWN($state)"
            }
        } ?: "unknown"

    /**
     * Address-only snapshot variant for units without a framework
     * BluetoothDevice: bond state and cached services are unknowable there,
     * so the line records the address and the adapter state and marks the
     * rest unknown instead of inventing values (IKUZ2R).
     */
    fun logBluetoothConnectionSnapshot(address: String, point: String) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                runtime.connectionDiagnostic("Bluetooth snapshot point=$point unavailable reason=connect-permission")
                return
            }
            runtime.connectionDiagnostic(
                "Bluetooth snapshot point=$point address=$address frameworkDevice=false " +
                    "enabled=${bluetoothAdapter?.isEnabled} adapterState=${bluetoothAdapterStateName()} " +
                    "bondState=unknown bondName=unknown cachedServicesReadable=unknown " +
                    "cachedServiceCount=unknown cachedIap2Service=unknown",
            )
        } catch (error: RuntimeException) {
            runtime.connectionDiagnostic("Bluetooth snapshot point=$point unavailable failureClass=${runtime.diagnosticFailureClass(error)}")
        }
    }

    private fun isBluetoothDeviceConnected(device: BluetoothDevice): Boolean = try {
        val method = BluetoothDevice::class.java.getMethod("isConnected")
        method.invoke(device) as? Boolean == true
    } catch (error: Exception) {
        // ReflectiveOperationException is API 19 and Android 4.2's verifier rejects the
        // whole class when a catch type cannot be resolved, so keep this at Exception.
        Log.w(IphoneCarPlayConfiguration.TAG, "Could not read Bluetooth connection state", error)
        false
    }

    private fun connectedBluetoothDevices(adapter: BluetoothAdapter): Set<BluetoothDevice> =
        buildSet {
            addAll(connectedBluetoothDevices(adapter, BluetoothProfile.HEADSET, BluetoothHeadset::class.java))
            addAll(connectedBluetoothDevices(adapter, BluetoothProfile.A2DP, BluetoothA2dp::class.java))
        }

    fun <T : BluetoothProfile> connectedBluetoothDevices(
        adapter: BluetoothAdapter,
        profile: Int,
        profileClass: Class<T>,
    ): Set<BluetoothDevice> {
        val latch = CountDownLatch(1)
        val devices = java.util.Collections.synchronizedSet(mutableSetOf<BluetoothDevice>())
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profileId: Int, proxy: BluetoothProfile) {
                try {
                    if (profileClass.isInstance(proxy)) {
                        devices.addAll(proxy.connectedDevices.orEmpty())
                    }
                } catch (error: SecurityException) {
                    Log.w(IphoneCarPlayConfiguration.TAG, "Could not read connected Bluetooth devices", error)
                } finally {
                    adapter.closeProfileProxy(profileId, proxy)
                    latch.countDown()
                }
            }

            override fun onServiceDisconnected(profileId: Int) {
                latch.countDown()
            }
        }
        if (!adapter.getProfileProxy(appContext, listener, profile)) return emptySet()
        if (!latch.await(3, TimeUnit.SECONDS)) {
            Log.w(IphoneCarPlayConfiguration.TAG, "Timed out reading Bluetooth profile $profile")
        }
        return synchronized(devices) { devices.toSet() }
    }

    /**
     * Issue #343 / #372: drop the phone's native HFP and A2DP links (the car's native
     * call screen rides them, e.g. Honda DA+) over reflection instead of
     * turning the whole head-unit Bluetooth off. There is no public API for
     * this — BluetoothHeadset.disconnect and BluetoothA2dp.disconnect are hidden — so this is best-effort:
     * invoke it by reflection, verify the link is actually gone, and fall
     * back to the whole-adapter-off path on any failure. Returns true only
     * on a verified release.
     */
    fun releaseNativeBluetoothConnections(adapter: BluetoothAdapter, targets: Set<BluetoothDevice>): Boolean {
        val effectiveTargets = if (targets.isNotEmpty()) targets else {
            val addr = config.wirelessBluetoothDeviceAddress
            if (!addr.isNullOrBlank() && BluetoothAdapter.checkBluetoothAddress(addr)) {
                setOfNotNull(runCatching { adapter.getRemoteDevice(addr) }.getOrNull())
            } else emptySet()
        }
        if (effectiveTargets.isEmpty()) return false
        val latch = CountDownLatch(1)
        val released = AtomicBoolean(false)
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profileId: Int, proxy: BluetoothProfile) {
                try {
                    if (proxy is BluetoothHeadset) {
                        for (device in effectiveTargets) {
                            val invoked = runCatching {
                                val method = proxy.javaClass.getMethod("disconnect", BluetoothDevice::class.java)
                                method.invoke(proxy, device) as? Boolean == true
                            }.getOrDefault(false)
                            if (invoked) released.set(true)
                            runCatching {
                                val devMethod = device.javaClass.getMethod("disconnect")
                                devMethod.invoke(device)
                            }
                            var gone = false
                            for (attempt in 0 until 3) {
                                if (proxy.connectedDevices.orEmpty().none { it.address == device.address }) {
                                    gone = true
                                    break
                                }
                                try {
                                    Thread.sleep(300)
                                } catch (_: InterruptedException) {
                                    Thread.currentThread().interrupt()
                                    break
                                }
                            }
                            if (gone) released.set(true)
                        }
                    }
                } catch (error: SecurityException) {
                    Log.w(IphoneCarPlayConfiguration.TAG, "Could not release HFP link", error)
                } finally {
                    runCatching { adapter.closeProfileProxy(profileId, proxy) }
                    latch.countDown()
                }
            }

            override fun onServiceDisconnected(profileId: Int) {
                latch.countDown()
            }
        }
        val ok = runCatching { adapter.getProfileProxy(appContext, listener, BluetoothProfile.HEADSET) }.getOrDefault(false)

        // Issue #372: Also disconnect A2DP profile on Honda DA+ and similar head units
        val a2dpListener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profileId: Int, proxy: BluetoothProfile) {
                try {
                    for (device in effectiveTargets) {
                        runCatching {
                            val method = proxy.javaClass.getMethod("disconnect", BluetoothDevice::class.java)
                            method.invoke(proxy, device)
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    runCatching { adapter.closeProfileProxy(profileId, proxy) }
                }
            }
            override fun onServiceDisconnected(profileId: Int) {}
        }
        runCatching { adapter.getProfileProxy(appContext, a2dpListener, BluetoothProfile.A2DP) }

        if (ok) {
            latch.await(4, TimeUnit.SECONDS)
        }
        return released.get()
    }

    fun accessoryBluetoothMac(): String {
        val managerAddress = try {
            CarPlayBluetoothManager.get(appContext).localAddress(appContext)
        } catch (_: Throwable) {
            null
        }
        val address = managerAddress ?: BluetoothAddressResolver.resolve(appContext)
        return address ?: runtime.airPlayConfig.btMac
    }

    companion object {
        /** IKT54J: how long step 1 of wireless bring-up waits for a USB Bluetooth
         * dongle to finish enumerating at cold boot before reporting no adapter. */
        private const val BLUETOOTH_ADAPTER_WAIT_MILLIS = 30_000L
    }
}
