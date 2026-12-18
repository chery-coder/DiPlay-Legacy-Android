// SPDX-License-Identifier: AGPL-3.0-only
package com.shilapi.xcertplay

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import com.shilapi.xcertplay.DiPlayActivity.DiscoveredBluetoothDevice
import com.shilapi.xcertplay.bluetooth.BluetoothAddressResolver
import com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager
import com.shilapi.xcertplay.compat.BluetoothCompat
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.usbbt.UsbBtDongleDetector

@android.annotation.SuppressLint("MissingPermission")
internal fun DiPlayActivity.choosePhone() {
    if (permissions.requestBluetoothIfNeeded()) return
    // No early manual-input fallback: units without a system Bluetooth
    // adapter (vendor-managed stacks, e.g. ANW) still have saved phones
    // to pick from, and the dialog below falls back to manual input when
    // both the saved list and the discovered devices are empty (IKUZ2R).
    val adapter = BluetoothCompat.getAdapter(this)
    if (adapter != null && !adapter.isEnabled) {
        runCatching { adapter.enable() }
    }

    bluetoothExecutor.execute {
        val devices = fetchSystemBluetoothDevices(adapter)
        runOnUiThread {
            if (isFinishing || (Build.VERSION.SDK_INT >= 17 && isDestroyed)) return@runOnUiThread
            showChoosePhoneDialog(devices)
        }
    }
}

@android.annotation.SuppressLint("MissingPermission")
internal fun DiPlayActivity.fetchSystemBluetoothDevices(adapter: BluetoothAdapter?): List<DiscoveredBluetoothDevice> {
    val result = LinkedHashMap<String, DiscoveredBluetoothDevice>()

    if (adapter != null) {
    // 1. Bonded devices from adapter
    val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
    for (device in bonded) {
        val addr = device.address?.uppercase(java.util.Locale.US) ?: continue
        val connected = isBluetoothDeviceConnected(device)
        val name = device.name?.takeIf { it.isNotBlank() } ?: getString(R.string.paired_device)
        result[addr] = DiscoveredBluetoothDevice(addr, name, connected)
    }

    // 2. Query GATT connected devices via BluetoothManager if available
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) {
        val gattDevices = BluetoothCompat.getConnectedGattDevices(this)
        for (device in gattDevices) {
            val addr = device.address?.uppercase(java.util.Locale.US) ?: continue
            val existing = result[addr]
            val name = device.name?.takeIf { it.isNotBlank() }
                ?: existing?.name
                ?: getString(R.string.paired_device)
            result[addr] = DiscoveredBluetoothDevice(addr, name, isConnected = true)
        }
    }

    // 3. Query A2DP & HEADSET profile proxies for connected devices
    runCatching {
        val profileConnected = queryConnectedProfileDevices(adapter)
        for (device in profileConnected) {
            val addr = device.address?.uppercase(java.util.Locale.US) ?: continue
            val existing = result[addr]
            val name = device.name?.takeIf { it.isNotBlank() }
                ?: existing?.name
                ?: getString(R.string.paired_device)
            result[addr] = DiscoveredBluetoothDevice(addr, name, isConnected = true)
        }
    }
    }

    // 4. Query USB Bluetooth dongle paired & connected devices
    runCatching {
        val dongle = CarPlayBluetoothManager.get(this).usbDongle
        if (dongle != null && dongle.isSupported()) {
            val dongleConnected = dongle.getConnectedDevice()
            if (dongleConnected != null) {
                val addr = dongleConnected.address.uppercase(java.util.Locale.US)
                result[addr] = DiscoveredBluetoothDevice(addr, "${dongleConnected.name} (USB BT)", isConnected = true)
            }
            for (dev in dongle.getPairedDevices()) {
                val addr = dev.address.uppercase(java.util.Locale.US)
                if (!result.containsKey(addr)) {
                    result[addr] = DiscoveredBluetoothDevice(addr, "${dev.name} (USB BT)", isConnected = false)
                }
            }
        }
    }

    return result.values.sortedWith(
        compareByDescending<DiscoveredBluetoothDevice> { it.isConnected }
            .thenByDescending { it.name.contains("iPhone", ignoreCase = true) }
            .thenBy { it.name }
    )
}

internal fun DiPlayActivity.isBluetoothDeviceConnected(device: BluetoothDevice): Boolean = try {
    val method = BluetoothDevice::class.java.getMethod("isConnected")
    method.invoke(device) as? Boolean == true
} catch (_: Throwable) {
    false
}

internal fun DiPlayActivity.queryConnectedProfileDevices(adapter: BluetoothAdapter): Set<BluetoothDevice> {
    val connected = java.util.Collections.synchronizedSet(mutableSetOf<BluetoothDevice>())
    val latch = java.util.concurrent.CountDownLatch(2)

    val listener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            try {
                proxy.connectedDevices?.let { connected.addAll(it) }
            } catch (_: Throwable) {
            } finally {
                runCatching { adapter.closeProfileProxy(profile, proxy) }
                latch.countDown()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            latch.countDown()
        }
    }

    val hasHeadset = runCatching { adapter.getProfileProxy(this, listener, BluetoothProfile.HEADSET) }.getOrDefault(false)
    if (!hasHeadset) latch.countDown()

    val hasA2dp = runCatching { adapter.getProfileProxy(this, listener, BluetoothProfile.A2DP) }.getOrDefault(false)
    if (!hasA2dp) latch.countDown()

    runCatching { latch.await(600, java.util.concurrent.TimeUnit.MILLISECONDS) }
    return synchronized(connected) { connected.toSet() }
}

internal fun DiPlayActivity.showChoosePhoneDialog(devices: List<DiscoveredBluetoothDevice>) {
    val knownPhones = DiPlayPreferences.knownPhones(this)
    val knownAddresses = knownPhones.map { it.address.uppercase(java.util.Locale.US) }.toSet()
    val newDiscovered = devices.filterNot { it.address.uppercase(java.util.Locale.US) in knownAddresses }

    data class DialogEntry(
        val label: String,
        val known: com.shilapi.xcertplay.bluetooth.KnownPhone?,
        val discovered: DiscoveredBluetoothDevice?,
    )

    val entries = mutableListOf<DialogEntry>()
    for ((idx, phone) in knownPhones.withIndex()) {
        val match = devices.firstOrNull { it.address.equals(phone.address, ignoreCase = true) }
        val status = if (match?.isConnected == true) " · ${getString(R.string.bluetooth_device_connected)}" else ""
        val prefix = if (idx == 0) "★ " else "   "
        val aliasSuffix = if (phone.alias != null) " (${phone.name})" else ""
        val text = "$prefix${phone.displayName()}$aliasSuffix (${phone.address.takeLast(5)})$status"
        entries.add(DialogEntry(text, phone, match))
    }
    for (dev in newDiscovered) {
        val status = if (dev.isConnected) " · ${getString(R.string.bluetooth_device_connected)}" else ""
        val text = "[+] ${dev.name} (${dev.address.takeLast(5)})$status"
        entries.add(DialogEntry(text, null, dev))
    }

    if (entries.isEmpty()) {
        promptManualBluetoothInput()
        return
    }

    val items = entries.map { it.label }.toTypedArray()
    themedAlertDialogBuilder()
        .setTitle(getString(R.string.choose_your_iphone))
        .setItems(items) { _, index ->
            val entry = entries[index]
            if (entry.known != null) {
                showManageKnownPhoneDialog(entry.known)
            } else if (entry.discovered != null) {
                DiPlayPreferences.savePhone(this, entry.discovered.address, entry.discovered.name)
                val start = pendingWireless
                pendingWireless = false
                render()
                if (start) connect(true)
            }
        }
        .setNeutralButton(getString(R.string.manual_input_mac)) { _, _ -> promptManualBluetoothInput() }
        .setNegativeButton(getString(R.string.cancel)) { _, _ -> pendingWireless = false }
        .show()
}

internal fun DiPlayActivity.showManageKnownPhoneDialog(phone: com.shilapi.xcertplay.bluetooth.KnownPhone) {
    val options = arrayOf(
        getString(R.string.settings_phone_connect_action),
        getString(R.string.settings_rename_phone),
        getString(R.string.settings_delete_phone),
    )
    themedAlertDialogBuilder()
        .setTitle(phone.displayName())
        .setItems(options) { _, optionIndex ->
            when (optionIndex) {
                0 -> {
                    DiPlayPreferences.selectPrimaryPhone(this, phone.address)
                    val start = pendingWireless
                    pendingWireless = false
                    render()
                    if (start) connect(true)
                }
                1 -> promptRenamePhone(phone)
                2 -> {
                    DiPlayPreferences.removeKnownPhone(this, phone.address)
                    render()
                }
            }
        }
        .setNegativeButton(getString(R.string.cancel), null)
        .show()
}

internal fun DiPlayActivity.promptRenamePhone(phone: com.shilapi.xcertplay.bluetooth.KnownPhone) {
    val input = dialogEditText {
        hint = getString(R.string.settings_phone_alias_hint)
        setText(phone.alias ?: "")
        setSingleLine()
    }
    val box = column().apply {
        setPadding(dp(20), dp(8), dp(20), dp(8))
        addView(input)
    }
    themedAlertDialogBuilder()
        .setTitle(getString(R.string.settings_rename_phone))
        .setView(box)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            val newAlias = input.text.toString().trim()
            DiPlayPreferences.updatePhoneAlias(this, phone.address, newAlias)
            render()
        }
        .setNegativeButton(getString(R.string.cancel), null)
        .show()
}

internal fun DiPlayActivity.promptManualBluetoothInput() {
    val fields = column().apply { setPadding(dp(20), dp(8), dp(20), dp(8)) }
    fields.addView(label(getString(R.string.manual_bluetooth_input_mac_label), 14, MUTED).apply {
        setPadding(0, 0, 0, dp(4))
    })
    val input = dialogEditText {
        hint = "00:11:22:33:44:55"
        setText(DiPlayPreferences.phoneAddress(this@promptManualBluetoothInput) ?: "")
        setSingleLine()
    }
    val nameInput = dialogEditText {
        hint = "iPhone"
        setText(DiPlayPreferences.phoneName(this@promptManualBluetoothInput))
        setSingleLine()
    }
    fields.addView(input)
    fields.addView(label(getString(R.string.manual_bluetooth_input_name_label), 14, MUTED).apply {
        setPadding(0, dp(8), 0, dp(4))
    })
    fields.addView(nameInput)
    val error = label("", 14, WARNING)
    fields.addView(error)

    val dialog = themedAlertDialogBuilder()
        .setTitle(getString(R.string.choose_your_iphone))
        .setView(ScrollView(themedDialogContext()).apply {
            isScrollbarFadingEnabled = false
            addView(fields)
        })
        .setPositiveButton(getString(R.string.save_details), null)
        .setNegativeButton(getString(R.string.cancel)) { _, _ -> pendingWireless = false }
        .create()

    dialog.setOnShowListener {
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val rawMac = input.text.toString().trim().uppercase(java.util.Locale.US)
            val name = nameInput.text.toString().trim().ifEmpty { "iPhone" }
            if (BluetoothAdapter.checkBluetoothAddress(rawMac)) {
                DiPlayPreferences.savePhone(this@promptManualBluetoothInput, rawMac, name)
                val start = pendingWireless
                pendingWireless = false
                dialog.dismiss()
                render()
                if (start) connect(true)
            } else {
                error.text = getString(R.string.manual_bluetooth_input_invalid_mac)
            }
        }
    }
    dialog.show()
}

internal fun DiPlayActivity.promptCarBluetoothMac() {
    val input = dialogEditText {
        hint = "AA:BB:CC:DD:EE:FF"
        setText(AirPlayPersistence.loadCustomBluetoothMac(this@promptCarBluetoothMac).orEmpty())
        setSingleLine()
        setSelection(text.length)
    }
    val dialogView = column().apply {
        setPadding(dp(24), dp(12), dp(24), dp(12))
        addView(label(getString(R.string.settings_car_bluetooth_mac_dialog_message), 14, MUTED))
        addView(input)
    }
    themedAlertDialogBuilder()
        .setTitle(getString(R.string.settings_car_bluetooth_mac_dialog_title))
        .setView(dialogView)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            val entered = input.text.toString().trim()
            if (entered.isBlank()) {
                AirPlayPersistence.saveCustomBluetoothMac(this, null)
                markReconnectNeeded()
                render()
            } else {
                val normalized = BluetoothAddressResolver.normalize(entered)
                if (normalized != null) {
                    AirPlayPersistence.saveCustomBluetoothMac(this, normalized)
                    markReconnectNeeded()
                    render()
                } else {
                    toast(getString(R.string.settings_car_bluetooth_mac_invalid))
                }
            }
        }
        .setNeutralButton(getString(R.string.settings_car_bluetooth_mac_clear)) { _, _ ->
            AirPlayPersistence.saveCustomBluetoothMac(this, null)
            markReconnectNeeded()
            render()
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}

internal fun DiPlayActivity.usbBluetoothSettings(card: LinearLayout) {
    val appContext = applicationContext
    val usbDongle = CarPlayBluetoothManager.get(appContext).usbDongle

    val statusLabel = label("", 15, TEXT).apply {
        setPadding(0, dp(8), 0, dp(4))
    }
    val actionLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }

    fun refreshCard() {
        if (isFinishing || isDestroyed) return
        actionLayout.removeAllViews()
        val currentSource = AirPlayPersistence.loadBluetoothSource(this)
        val status = usbDongle?.getStatus()
        val dev = status?.device
        val isSupported = status?.isSupported == true
        val hasPerm = status?.hasPermission == true
        val isEnabled = status?.isEnabled == true
        val bdAddr = status?.localBdAddr

        if (currentSource == com.shilapi.xcertplay.bluetooth.BluetoothSource.BUILTIN) {
            statusLabel.text = "${getString(R.string.settings_bluetooth_source_title)}: ${getString(R.string.settings_bluetooth_source_builtin)}"
            return
        }

        if (!isSupported || dev == null) {
            statusLabel.text = getString(R.string.settings_usb_bluetooth_not_detected)
            return
        }

        val labelText = getString(R.string.settings_usb_bluetooth_detected, status.vendorLabel ?: "USB Dongle")
        val vidHex = "%04x".format(dev.vendorId)
        val pidHex = "%04x".format(dev.productId)
        statusLabel.text = "$labelText (VID:0x$vidHex PID:0x$pidHex)"

        if (!hasPerm) {
            val permNotice = label(getString(R.string.settings_usb_bluetooth_needs_permission), 14, WARNING).apply {
                setPadding(0, dp(2), 0, dp(4))
            }
            actionLayout.addView(permNotice)
            val reqBtn = button(getString(R.string.settings_usb_bluetooth_request_permission), false) {
                AirPlayPersistence.saveUsbBtAutoStart(applicationContext, true)
                val mgr = getSystemService(Context.USB_SERVICE) as? UsbManager
                if (mgr != null) {
                    UsbBtDongleDetector(applicationContext).ensurePermission(
                        mgr,
                        UsbBtDongleDetector.Dongle(dev, status.vendorLabel ?: "", false)
                    )
                }
            }
            actionLayout.addView(reqBtn, matchButton(8, 60))
        } else {
            if (isEnabled) {
                val runText = getString(
                    R.string.settings_usb_bluetooth_running,
                    bdAddr ?: "Unknown",
                    "DiPlay-${bdAddr?.takeLast(5)?.replace(":", "") ?: "BT"}"
                )
                actionLayout.addView(label(runText, 14, READY).apply {
                    setPadding(0, dp(2), 0, dp(4))
                })
                val stopBtn = button(getString(R.string.settings_usb_bluetooth_stop), false) {
                    AirPlayPersistence.saveUsbBtAutoStart(applicationContext, false)
                    Thread({
                        usbDongle.shutdown()
                        runOnUiThread { refreshCard() }
                    }, "diplay-stop-usbbt").start()
                }
                actionLayout.addView(stopBtn, matchButton(8, 60))
            } else {
                val startBtn = button(getString(R.string.settings_usb_bluetooth_start), false) {
                    AirPlayPersistence.saveUsbBtAutoStart(applicationContext, true)
                    Thread({
                        usbDongle.enable()
                        runOnUiThread { refreshCard() }
                    }, "diplay-start-usbbt").start()
                }
                actionLayout.addView(startBtn, matchButton(8, 60))
            }
        }
    }

    val sources = com.shilapi.xcertplay.bluetooth.BluetoothSource.entries
    val sourceTitles = listOf(
        getString(R.string.settings_bluetooth_source_auto),
        getString(R.string.settings_bluetooth_source_builtin),
        getString(R.string.settings_bluetooth_source_usb_dongle),
    )
    choice(
        card,
        getString(R.string.settings_bluetooth_source_title),
        sourceTitles,
        sources.indexOf(AirPlayPersistence.loadBluetoothSource(this)),
        reconnects = true,
    ) { index ->
        AirPlayPersistence.saveBluetoothSource(this, sources[index])
        CarPlayBluetoothManager.sourceModeProvider = { sources[index] }
        markReconnectNeeded()
        refreshCard()
    }
    card.addView(label(getString(R.string.settings_bluetooth_source_description), 14, MUTED).apply {
        setPadding(0, dp(4), 0, dp(8))
    })

    card.addView(label(getString(R.string.settings_usb_bluetooth_subtitle), 14, MUTED))
    card.addView(statusLabel)
    card.addView(actionLayout)

    refreshCard()
    val refresh = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || card.windowToken == null) return
            refreshCard()
            card.postDelayed(this, 1_000L)
        }
    }
    card.postDelayed(refresh, 1_000L)
}

/** True when a USB Bluetooth dongle is plugged in; used to warn before audio is routed away. */
internal fun DiPlayActivity.usbBluetoothDonglePresent(): Boolean = runCatching {
    val usbManager = getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
    UsbBtDongleDetector(applicationContext).findDongles(usbManager).isNotEmpty()
}.getOrDefault(false)

internal fun DiPlayActivity.openBluetoothDiagnostics() {
    runCatching { startActivity(Intent(this, BluetoothDiagnosticActivity::class.java)) }
}

internal fun DiPlayActivity.wirelessHelp() {
    themedAlertDialogBuilder().setTitle(getString(R.string.wireless_connection_help))
        .setMessage(getString(R.string.pair_your_iphone_with_the_car_s_bluetooth_keep_wi_fi_on_an))
        .setPositiveButton(getString(R.string.got_it), null)
        .setNeutralButton(getString(R.string.reset_carplay_wi_fi)) { _, _ ->
            confirmWirelessReset()
        }.show()
}

internal fun DiPlayActivity.handleWirelessRecovery() {
    if (page != "wireless-recovery") return
    page = "home"; render()
    confirmWirelessReset()
}

internal fun DiPlayActivity.confirmWirelessReset() {
    themedAlertDialogBuilder().setTitle(getString(R.string.reset_carplay_wi_fi_2))
        .setMessage(getString(R.string.this_ends_the_existing_wi_fi_direct_connection_including_o))
        .setPositiveButton(getString(R.string.reset_and_connect)) { _, _ ->
            CarPlayBackgroundSession.stop { runOnUiThread { resetWirelessGroup() } }
        }.setNegativeButton(getString(R.string.cancel), null).show()
}

@SuppressLint("MissingPermission")
internal fun DiPlayActivity.resetWirelessGroup() {
    val manager = getSystemService(Context.WIFI_P2P_SERVICE) as? android.net.wifi.p2p.WifiP2pManager
    if (manager == null) { toast(getString(R.string.this_head_unit_does_not_support_wi_fi_direct)); return }
    val channel = manager.initialize(this, mainLooper, null)
    try {
        manager.requestGroupInfo(channel) { group ->
            if (group == null) { closeP2pChannel(channel); connect(true); return@requestGroupInfo }
            manager.removeGroup(channel, object : android.net.wifi.p2p.WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    val deadline = android.os.SystemClock.elapsedRealtime() + 4000
                    fun waitUntilRemoved() {
                        manager.requestGroupInfo(channel) { remaining ->
                            when {
                                remaining == null -> { closeP2pChannel(channel); if (!isFinishing && (Build.VERSION.SDK_INT < 17 || !isDestroyed)) connect(true) }
                                android.os.SystemClock.elapsedRealtime() >= deadline -> {
                                    closeP2pChannel(channel); toast(getString(R.string.wi_fi_direct_is_still_busy_close_the_other_projection_app))
                                }
                                else -> handler.postDelayed({ waitUntilRemoved() }, 200)
                            }
                        }
                    }
                    waitUntilRemoved()
                }
                override fun onFailure(reason: Int) { closeP2pChannel(channel); toast(getString(R.string.could_not_reset_wi_fi_direct_close_the_other_projection_ap)) }
            })
        }
    } catch (_: SecurityException) {
        closeP2pChannel(channel); permissions.permissionHelp(getString(R.string.wireless_permissions), getString(R.string.allow_nearby_devices_and_on_older_android_versions_locatio))
    }
}

internal fun DiPlayActivity.closeP2pChannel(channel: android.net.wifi.p2p.WifiP2pManager.Channel) {
    if (isRealSdkAtLeast(27)) WifiP2pChannelApi27.close(channel)
}

@androidx.annotation.RequiresApi(27)
private object WifiP2pChannelApi27 {
    fun close(channel: android.net.wifi.p2p.WifiP2pManager.Channel) = channel.close()
}
