// SPDX-License-Identifier: AGPL-3.0-only
package com.shilapi.xcertplay

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import com.shilapi.xcertplay.DiPlayActivity.Companion.HOTSPOT_BOOT_RETRY_DELAY_MILLIS
import com.shilapi.xcertplay.adb.LocalAdb
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.hud.BydAdbAccess
import com.shilapi.xcertplay.hud.BydNavigationOutputs
import com.shilapi.xcertplay.hud.BydOutputSettings
import com.shilapi.xcertplay.network.CarHotspotSettings
import com.shilapi.xcertplay.network.CarHotspotTethering
import com.shilapi.xcertplay.network.WifiP2pChannels
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode

// An opted-in connection prepares the hotspot in the controller instead of stopping at this reminder.
internal fun DiPlayActivity.carHotspotOff(): Boolean =
    AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
        CarHotspotSettings.reportedOff(this, com.shilapi.xcertplay.network.CarHotspotStatus.isEnabled(this)) &&
        !(CarHotspotSettings.enabled(this) && CarHotspotTethering.permitted(this))

internal fun DiPlayActivity.bydAdbSettings(parent: LinearLayout) {
    if (AirPlayPersistence.loadWirelessHotspotMode(this) != WirelessHotspotMode.MANUAL) return
    if (CarHotspotSetup.isDirectHotspotSupported(this)) {
        val title = if (CarHotspotSetup.isLegacyEcarxHeadUnit(this)) {
            getString(R.string.settings_ecarx_hotspot_title)
        } else {
            getString(R.string.settings_legacy_hotspot_title)
        }
        val desc = if (CarHotspotSetup.isLegacyEcarxHeadUnit(this)) {
            getString(R.string.settings_ecarx_hotspot_description)
        } else {
            getString(R.string.settings_legacy_hotspot_description)
        }
        filteredSection(parent, SettingsSection.BYD_ADB, title, R.drawable.ic_dp_permissions) { card ->
            toggle(card, getString(R.string.auto_car_hotspot_title), desc, CarHotspotSettings.enabled(this)) {
                CarHotspotSettings.setEnabled(this, it)
                if (!it) {
                    startupHotspotCancelled = true
                } else {
                    startupHotspotCancelled = false
                    if (isRealSdkAtLeast(Build.VERSION_CODES.M) && !CarHotspotTethering.permitted(this)) {
                        runCatching {
                            startActivity(
                                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")),
                            )
                        }.recoverCatching {
                            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS))
                        }.onFailure { error ->
                            Log.w("DiPlay-Hotspot", "Could not open WRITE_SETTINGS screen", error)
                        }
                    }
                }
                markReconnectNeeded()
            }
        }
        return
    }
    if (!CarHotspotSetup.isBydHeadUnit(this)) {
        Log.i("DiPlay-Hotspot", "settings hidden: BYD head unit not detected")
        return
    }
    if (settingsCatalog.searchIndexSink != null) {
        // Index discoverable names without starting the asynchronous permission probe.
        settingsCatalog.searchIndexSink?.addAll(listOf(
            getString(R.string.byd_adb_features),
            getString(R.string.auto_car_hotspot_title),
            getString(R.string.btn_auto_apply_permissions),
        ))
        return
    }
    val controls = column().apply { visibility = View.GONE }
    bydAdbControls = controls
    parent.addView(controls)
    Thread({
        val access = runCatching { CarHotspotSetup.check(applicationContext) }
            .onFailure { Log.w("DiPlay-Hotspot", "settings ADB check failed", it) }
            .getOrDefault(LocalAdb.Access.UNREACHABLE)
        Log.i("DiPlay-Hotspot", "settings eligibility: byd=true adb=$access visible=${CarHotspotSettings.visible(true, access)}")
        runOnUiThread {
            if (bydAdbControls !== controls || isFinishing || isDestroyed) return@runOnUiThread
            if (CarHotspotSettings.visible(true, access)) {
                controls.visibility = View.VISIBLE
                renderBydAdbControls(controls, access)
            }
        }
    }, "diplay-hotspot-adb-check").start()
}

internal fun DiPlayActivity.renderBydAdbControlsInternal(controls: LinearLayout, access: LocalAdb.Access) {
    controls.removeAllViews()
    adbSwitches.keys.retainAll(setOf(R.string.open_after_the_car_starts))
    adbStatus = null
    controls.visibility = if (CarHotspotSettings.visible(true, access)) View.VISIBLE else View.GONE
    if (controls.visibility == View.GONE) return
    if (AirPlayPersistence.loadWirelessHotspotMode(this) != WirelessHotspotMode.MANUAL) {
        controls.visibility = View.GONE
        return
    }
    section(controls, getString(R.string.byd_adb_features), R.drawable.ic_dp_permissions) { card ->
        if (AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL) {
            adbToggle(card, R.string.auto_car_hotspot_title, R.string.auto_car_hotspot_description,
                read = { CarHotspotSettings.enabled(this) },
                permissions = {
                    buildList {
                        add(CarHotspotSetup.Permission.HOTSPOT)
                        if (AirPlayPersistence.loadAutoStartOnBoot(this@renderBydAdbControlsInternal)) {
                            add(CarHotspotSetup.Permission.BOOT_LAUNCH)
                        }
                    }
                }) {
                CarHotspotSettings.setEnabled(this, it)
                if (!it) startupHotspotCancelled = true
            }
        }
        adbStatus = label(getString(if (access == LocalAdb.Access.READY)
            R.string.adb_access_ready else R.string.adb_not_approved), 14, MUTED).also(card::addView)
        val allReady = UsbPermissionSetup.snapshot(this).values.all { it }
        if (!allReady) {
            card.addView(button(getString(R.string.btn_auto_apply_permissions), false) { autoApplyPermissions() }, matchButton(8, 54))
        } else {
            card.addView(label(getString(R.string.btn_permissions_ready), 14, READY).apply {
                setPadding(0, dp(6), 0, dp(4))
            })
        }
    }
}

internal fun DiPlayActivity.adbToggle(parent: LinearLayout, title: Int, description: Int, read: () -> Boolean,
    needsAdb: () -> Boolean = { true },
    permissions: () -> List<CarHotspotSetup.Permission> = { emptyList() }, save: (Boolean) -> Unit) {
    val control = toggle(parent, getString(title), getString(description), read(),
        enabled = !adbSwitchChangePending && !vehicleAdbWorkInProgress()) { enabled ->
        if (updatingAdbSwitches || adbSwitchChangePending) return@toggle
        if (enabled && needsAdb()) requestAdbSwitchChange(permissions()) { save(true) }
        else save(enabled)
    }
    adbSwitches[title] = control to read
}

internal fun DiPlayActivity.requestAdbSwitchChange(permissions: List<CarHotspotSetup.Permission>, save: () -> Unit) {
    if (adbSwitchChangePending || vehicleAdbWorkInProgress()) {
        updateAdbSwitches()
        return
    }
    cancelAutomaticVehicleValidationForUserOperation(
        resumeAfter = automaticVehicleValidationInProgress || automaticVehicleValidationPending,
    )
    val app = applicationContext
    adbSwitchChangePending = true
    updateAdbSwitches()
    adbStatus?.setText(R.string.adb_checking_may_ask)
    if (page == "settings" && bydVehicleAdvancedExpanded) render()
    Thread({
        var access = LocalAdb.Access.UNREACHABLE
        val ready = runCatching {
            access = CarHotspotSetup.grant(app, permissions)
            access == LocalAdb.Access.READY && permissions.all { it.granted(app) }
        }.getOrDefault(false)
        runOnUiThread {
            adbSwitchChangePending = false
            if (isFinishing || isDestroyed) return@runOnUiThread
            val message = if (ready) {
                if (permissions.isEmpty()) R.string.adb_access_ready else R.string.hotspot_permission_granted
            } else when (access) {
                LocalAdb.Access.NOT_APPROVED -> R.string.adb_not_approved
                LocalAdb.Access.UNREACHABLE -> R.string.adb_off
                LocalAdb.Access.UNSUPPORTED -> R.string.adb_pairing_only
                else -> R.string.hotspot_permission_failed
            }
            adbStatus?.setText(if (ready) R.string.adb_access_ready else message)
            if (ready) save()
            updateAdbSwitches()
            toast(getString(message))
            runPendingAutomaticVehicleValidation()
            // Re-enable the vehicle controls disabled while this authorization was outstanding.
            if (page == "settings" && bydVehicleAdvancedExpanded) render()
        }
    }, "diplay-adb-switch").start()
}

internal fun DiPlayActivity.updateAdbSwitchesInternal() {
    updatingAdbSwitches = true
    for ((control, read) in adbSwitches.values) {
        control.isChecked = read()
        control.isEnabled = !adbSwitchChangePending && !vehicleAdbWorkInProgress()
    }
    updatingAdbSwitches = false
}

internal fun DiPlayActivity.vehicleAdbWorkInProgress(): Boolean =
    adbCheckInProgress || vehicleProbeAuthorizationInProgress || vehicleProbeInProgress

internal fun DiPlayActivity.startCarHotspotOnLaunch() {
    if (!startupHotspotEligible()) return
    val app = applicationContext
    Thread({
        var result = enableCarHotspot(app)
        // Issue #172: 开机自启动时系统网络服务可能还没就绪，开启热点会直接失败；
        // 手动稍后开热点能成功，说明只是时机问题，等系统稳定后补试一次。
        if (result == CarHotspotTethering.Result.FAILED ||
            result == CarHotspotTethering.Result.TIMED_OUT
        ) {
            Log.i("DiPlay-Hotspot",
                "car hotspot auto-start failed ($result); retrying once in ${HOTSPOT_BOOT_RETRY_DELAY_MILLIS / 1000}s")
            val deadline = SystemClock.uptimeMillis() + HOTSPOT_BOOT_RETRY_DELAY_MILLIS
            while (SystemClock.uptimeMillis() < deadline &&
                !startupHotspotCancelled && startupHotspotEligible()
            ) {
                try {
                    Thread.sleep(1000L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
            if (!startupHotspotCancelled && startupHotspotEligible()) {
                result = enableCarHotspot(app)
            }
        }
        runOnUiThread {
            if (isFinishing || isDestroyed || result == CarHotspotTethering.Result.CANCELLED) return@runOnUiThread
            hotspotStartupResult = result
            if (page == "home") render()
        }
    }, "diplay-hotspot-startup").start()
}

internal fun DiPlayActivity.enableCarHotspot(app: Context): CarHotspotTethering.Result =
    CarHotspotTethering.enable(app,
        isCancelled = { startupHotspotCancelled || !startupHotspotEligible() },
        log = { Log.i("DiPlay-Hotspot", it) },
    )

internal fun DiPlayActivity.startupHotspotEligible(): Boolean =
    CarHotspotSetup.shouldStartOnLaunch(applicationContext, CarPlayBackgroundSession.hasSession())

internal fun DiPlayActivity.hotspotResultText(result: CarHotspotTethering.Result): String = getString(when (result) {
    CarHotspotTethering.Result.READY -> R.string.hotspot_control_on
    CarHotspotTethering.Result.PERMISSION_REQUIRED -> R.string.hotspot_control_missing
    CarHotspotTethering.Result.UNSUPPORTED -> R.string.hotspot_control_unsupported
    CarHotspotTethering.Result.TIMED_OUT -> R.string.hotspot_control_timeout
    else -> R.string.hotspot_control_failed
})

internal fun DiPlayActivity.carHotspotOffDialog() {
    themedAlertDialogBuilder().setTitle(getString(R.string.car_hotspot_is_off))
        .setMessage(getString(R.string.msg_car_hotspot_connect, AirPlayPersistence.loadManualHotspotSsid(this)))
        .setPositiveButton(getString(R.string.open_car_settings)) { _, _ -> openCarWifiSettings() }
        .setNeutralButton(getString(R.string.connect)) { _, _ ->
            // Port of upstream #789: the driver sees the hotspot on; trust that over Android's
            // report, or this dialog would come back on every tap.
            CarHotspotSettings.setOffReportIgnored(this, true)
            connect(true)
        }
        .setNegativeButton(getString(R.string.cancel), null).show()
}

// BYD maps the AOSP tether action to its own hotspot screen; other firmware falls back to Wi-Fi settings.
// BYD shows that screen as a dialog and closes it unless its own settings or the car home screen is on top,
// so the home screen goes first.
internal fun DiPlayActivity.openCarWifiSettings() {
    // Issues #200 & #207: on custom/legacy head unit ROMs (e.g. Android 4.2/4.4/8.1 Zhangxun, FYT,
    // Allwinner, Neusoft), generic WIFI_TETHER_SETTINGS actions often resolve to normal Wi-Fi client
    // settings instead of the portable hotspot screen. Check resolved activity names to avoid opening
    // the client Wi-Fi screen when the driver tapped "Hotspot settings".
    fun isRealHotspotTarget(className: String): Boolean {
        val lower = className.lowercase(java.util.Locale.ROOT)
        if (lower.contains("tether") || lower.contains("hotspot") ||
            lower.contains("wifiap") || lower.contains("apsettings") || lower.contains("softap")) {
            return true
        }
        if (lower.contains("wifisettings") || lower.contains("wifipicker")) {
            return false
        }
        return true
    }

    val candidates = listOf(
        Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
        Intent().setClassName("com.android.settings", "com.android.settings.Settings\$TetherSettingsActivity"),
        Intent().setClassName("com.android.settings", "com.android.settings.wifi.tether.WifiTetherSettings"),
        Intent().setClassName("com.android.settings", "com.android.settings.Settings\$WifiTetherSettingsActivity"),
        Intent().setClassName("com.android.settings", "com.android.settings.wifi.WifiApSettings"),
        Intent().setClassName("com.android.settings", "com.android.settings.wifi.WifiApEditDialog"),
        Intent().setClassName("com.android.settings", "com.android.settings.SubSettings")
            .putExtra(":settings:show_fragment", "com.android.settings.TetherSettings"),
        Intent().setClassName("com.android.settings", "com.android.settings.SubSettings")
            .putExtra(":settings:show_fragment", "com.android.settings.wifi.tether.WifiTetherSettings"),
        Intent("android.settings.TETHER_SETTINGS"),
        Intent("com.android.settings.TETHER_SETTINGS"),
        Intent("com.android.settings.WIFI_TETHER_SETTINGS"),
    )

    for (candidate in candidates) {
        val resolved = packageManager.resolveActivity(candidate, 0) ?: continue
        val className = resolved.activityInfo?.name.orEmpty()
        if (!isRealHotspotTarget(className)) continue
        val target = resolved.activityInfo?.packageName
        if (target == "com.byd.carsettings") {
            runCatching { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) }
        }
        if (runCatching { startActivity(candidate) }.isSuccess) return
    }

    openSystem(Intent(Settings.ACTION_WIRELESS_SETTINGS))
}

internal fun DiPlayActivity.openCarClientWifiSettings() {
    val wifi = Intent(Settings.ACTION_WIFI_SETTINGS)
    if (packageManager.resolveActivity(wifi, 0)?.activityInfo?.packageName == "com.byd.carsettings") {
        runCatching { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) }
    }
    openSystem(wifi)
}

internal fun DiPlayActivity.connectionSetup(content: LinearLayout) {
    content.addView(label(getString(R.string.connection_setup), 34, TEXT, true))
    content.addView(label(getString(R.string.set_up_once_your_details_stay_saved_for_the_next_drive_cha), 17, MUTED).apply { setPadding(0, dp(8), 0, dp(24)) })
    section(content, getString(R.string.s_1_choose_your_connection)) { card -> wirelessLinkControls(card) }
    section(content, getString(R.string.s_2_pair_your_iphone)) { card ->
        card.addView(label(getString(R.string.keep_bluetooth_and_wi_fi_on_your_iphone_pair_with_the_car), 16, MUTED))
        card.addView(button("${getString(R.string.choose_iphone_prefix)}${DiPlayPreferences.phoneName(this)}", false) { choosePhone() }, matchButton(12, 60))
        card.addView(button(getString(R.string.review_app_permissions), false) {
            openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }, matchButton(12, 60))
    }
    section(content, getString(R.string.s_3_connect)) { card ->
        card.addView(label(getString(R.string.return_from_car_settings_to_diplay_then_connect_accept_the), 16, MUTED))
        card.addView(button(getString(R.string.connect_phone), true) { connect(true) }, matchButton(12, 60))
    }
    section(content, getString(R.string.prefer_a_cable)) { card ->
        card.addView(label(getString(R.string.use_a_usb_data_cable_and_the_car_s_usb_data_port_unlock_yo), 16, MUTED))
        card.addView(button(getString(R.string.connect_with_usb), false) { connect(false) }, matchButton(12, 60))
    }
}

internal fun DiPlayActivity.wirelessLinkControlsInternal(parent: LinearLayout) {
    val mode = if (pendingCarHotspotSetup) WirelessHotspotMode.MANUAL else AirPlayPersistence.loadWirelessHotspotMode(this)
    val modes = buildList {
        add(WirelessHotspotMode.MANUAL)
        add(WirelessHotspotMode.WIFI_P2P)
        add(WirelessHotspotMode.EXISTING_WIFI)
        if (AirPlayPersistence.loadRootHotspotEnabled(this@wirelessLinkControlsInternal)) {
            add(WirelessHotspotMode.HOSTAPD)
        }
    }
    val titles = modes.map { candidate ->
        when (candidate) {
            WirelessHotspotMode.MANUAL -> getString(R.string.built_in_car_hotspot)
            WirelessHotspotMode.WIFI_P2P -> getString(R.string.wifi_direct)
            WirelessHotspotMode.EXISTING_WIFI -> getString(R.string.existing_wifi_title)
            WirelessHotspotMode.HOSTAPD -> getString(R.string.hotspot_mode_hostapd)
            WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> getString(R.string.localonlyhotspot)
        }
    }
    val descriptions = modes.map { candidate ->
        when (candidate) {
            WirelessHotspotMode.MANUAL -> getString(R.string.hotspot_mode_manual_desc)
            WirelessHotspotMode.WIFI_P2P -> getString(R.string.hotspot_mode_p2p_desc)
            WirelessHotspotMode.EXISTING_WIFI -> getString(R.string.existing_wifi_description)
            WirelessHotspotMode.HOSTAPD -> getString(R.string.hotspot_mode_hostapd_desc)
            WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> getString(R.string.hotspot_mode_p2p_desc)
        }
    }
    val wide = resources.configuration.screenWidthDp >= 850
    val choices = if (wide) row().apply { gravity = Gravity.TOP } else column()
    parent.addView(choices)
    modes.forEachIndexed { index, candidate ->
        val option = column()
        choices.addView(option, if (wide) LinearLayout.LayoutParams(0, -2, 1f).apply {
            if (index > 0) marginStart = dp(16)
        } else LinearLayout.LayoutParams(-1, -2))
        option.addView(button("${if (mode == candidate) "✓  " else ""}${titles[index]}", mode == candidate) {
            if (candidate == WirelessHotspotMode.MANUAL) {
                pendingCarHotspotSetup = true
                render()
            } else if (candidate == WirelessHotspotMode.EXISTING_WIFI) {
                askHotspotCredentials(existingWifi = true) { ssid, password, _ ->
                    AirPlayPersistence.saveExistingWifiCredentials(this, ssid, password)
                    pendingCarHotspotSetup = false
                    applyWirelessLink(candidate)
                }
            } else if (candidate == WirelessHotspotMode.HOSTAPD) {
                pendingCarHotspotSetup = false
                if (AirPlayPersistence.loadHostapdPassphrase(this).isEmpty()) {
                    askHostapdCredentials { applyWirelessLink(candidate) }
                } else {
                    applyWirelessLink(candidate)
                }
            } else {
                pendingCarHotspotSetup = false
                applyWirelessLink(candidate)
            }
        }, matchButton(12, 60))
        option.addView(label(descriptions[index], 15, MUTED).apply { setPadding(0, dp(6), 0, dp(12)) })
    }
    if (mode == WirelessHotspotMode.MANUAL) {
        parent.addView(label(getString(R.string.hotspot_setup), 22, TEXT, true))
        parent.addView(label(getString(R.string.s_1_open_car_hotspot_settings_turn_the_hotspot_on_and_sele), 16, MUTED).apply { setPadding(0, dp(8), 0, dp(12)) })
        parent.addView(button(getString(R.string.open_car_hotspot_settings), false) { openCarWifiSettings() }, matchButton(0, 60))
        parent.addView(button(if (pendingCarHotspotSetup) getString(R.string.save_hotspot_details_and_use_this_mode) else "${getString(R.string.edit_saved_hotspot_prefix)}${storedSsid()}", false) {
            askHotspotCredentials { ssid, password, interfaceName ->
                saveHotspotCredentials(ssid, password, interfaceName)
                pendingCarHotspotSetup = false
                applyWirelessLink(WirelessHotspotMode.MANUAL)
            }
        }, matchButton(12, 60))
        parent.addView(label(if (pendingCarHotspotSetup) getString(R.string.finish_setup_save_your_hotspot_details_to_use_this_mode) else if (carHotspotOff()) getString(R.string.hotspot_details_off) else getString(R.string.hotspot_details_saved), 15, if (carHotspotOff()) WARNING else MUTED).apply { setPadding(0, dp(12), 0, 0) })
        val join = hotspotJoinControls ?: HotspotJoinControls(this,
            { CarPlayBackgroundSession.hasSession() }, beforeAction = { startupHotspotCancelled = true },
            labelFactory = { label(it, 15, MUTED) }, buttonFactory = { title, click -> button(title, false, click) })
            .also { hotspotJoinControls = it }
        parent.addView(join.build())
    } else if (mode == WirelessHotspotMode.EXISTING_WIFI) {
        parent.addView(label(getString(R.string.existing_wifi_instructions), 16, MUTED))
        parent.addView(button(getString(R.string.open_car_wi_fi_settings), false) { openCarClientWifiSettings() }, matchButton(12, 60))
        parent.addView(button(getString(R.string.existing_wifi_details), false) {
            askHotspotCredentials(existingWifi = true) { ssid, password, _ ->
                AirPlayPersistence.saveExistingWifiCredentials(this, ssid, password)
                toast(getString(R.string.saved_for_your_next_connection))
            }
        }, matchButton(12, 60))
    } else if (mode == WirelessHotspotMode.HOSTAPD) {
        parent.addView(label(getString(R.string.hotspot_mode_hostapd_desc), 16, MUTED))
        parent.addView(button("${getString(R.string.edit_saved_hotspot_prefix)}${AirPlayPersistence.loadHostapdSsid(this)}", false) {
            askHostapdCredentials { toast(getString(R.string.saved_for_your_next_connection)) }
        }, matchButton(12, 60))
        hostapdChannelControl(parent)
    } else {
        parent.addView(label(getString(R.string.turn_the_car_s_wi_fi_switch_on_allow_location_nearby_devic), 16, MUTED))
        wifiDirectChannelControl(parent)
        parent.addView(button(getString(R.string.open_car_wi_fi_settings), false) { openCarClientWifiSettings() }, matchButton(12, 60))
    }
}

internal fun DiPlayActivity.wifiDirectChannelLabel(channel: Int): String = if (channel == WifiP2pChannels.AUTO) {
    getString(R.string.auto)
} else {
    getString(R.string.wifi_direct_channel_choice, channel,
        getString(if (channel < 36) R.string.s_2_4_ghz else R.string.s_5_ghz))
}

internal fun DiPlayActivity.wifiDirectChannelControl(parent: LinearLayout) {
    val summary: (Int) -> String = {
        getString(R.string.wifi_direct_channel_summary, wifiDirectChannelLabel(it))
    }
    val control = button(summary(AirPlayPersistence.loadWifiP2pPreferredChannel(this)), false) {}
    control.setOnClickListener {
        val choices = listOf(WifiP2pChannels.AUTO) + WifiP2pChannels.channels
        val current = AirPlayPersistence.loadWifiP2pPreferredChannel(this)
        var selection = current
        themedAlertDialogBuilder().setTitle(R.string.wifi_direct_channel_title)
            .setSingleChoiceItems(choices.map(::wifiDirectChannelLabel).toTypedArray(),
                choices.indexOf(current)) { _, which -> selection = choices[which] }
            .setPositiveButton(R.string.save) { _, _ ->
                if (selection != current) {
                    AirPlayPersistence.saveWifiP2pPreferredChannel(this, selection)
                    control.text = summary(selection)
                    toast(getString(R.string.saved_for_your_next_connection))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
    parent.addView(control, matchButton(12, 60))
    parent.addView(label(getString(R.string.wifi_direct_channel_description), 15, MUTED).apply {
        setPadding(0, dp(6), 0, dp(12))
    })
}

internal fun DiPlayActivity.hostapdChannelControl(parent: LinearLayout) {
    val summary: (Int) -> String = {
        getString(R.string.contrib_audio_home_choice_summary, getString(R.string.settings_hostapd_channel), it.toString())
    }
    val control = button(summary(AirPlayPersistence.loadHostapdChannel(this)), false) {}
    control.setOnClickListener {
        val choices = (com.shilapi.xcertplay.network.HostapdConfig.MIN_CHANNEL..com.shilapi.xcertplay.network.HostapdConfig.MAX_CHANNEL).toList()
        val current = AirPlayPersistence.loadHostapdChannel(this)
        var selection = current
        themedAlertDialogBuilder().setTitle(R.string.settings_hostapd_channel)
            .setSingleChoiceItems(choices.map { it.toString() }.toTypedArray(),
                choices.indexOf(current)) { _, which -> selection = choices[which] }
            .setPositiveButton(R.string.save) { _, _ ->
                if (selection != current) {
                    AirPlayPersistence.saveHostapdChannel(this, selection)
                    control.text = summary(selection)
                    toast(getString(R.string.saved_for_your_next_connection))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
    parent.addView(control, matchButton(12, 60))
    parent.addView(label(getString(R.string.settings_hostapd_channel_description), 15, MUTED).apply {
        setPadding(0, dp(6), 0, dp(12))
    })
}

internal fun DiPlayActivity.askHostapdCredentials(done: () -> Unit) {
    val fields = column().apply { setPadding(dp(20), dp(8), dp(20), dp(8)) }
    fields.addView(label(getString(R.string.hotspot_mode_hostapd_desc), 14, MUTED).apply {
        setPadding(0, 0, 0, dp(8))
    })
    val ssid = dialogEditText {
        hint = getString(R.string.hotspot_name)
        setText(AirPlayPersistence.loadHostapdSsid(this@askHostapdCredentials))
        setSingleLine()
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_NEXT or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }
    val password = dialogEditText {
        hint = getString(R.string.hotspot_password)
        setText(AirPlayPersistence.loadHostapdPassphrase(this@askHostapdCredentials))
        setSingleLine()
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }
    ssid.setOnEditorActionListener { _, action, _ ->
        if (action == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT) { password.requestFocus(); true } else false
    }
    addCredentialFieldsRow(fields, ssid, password)
    fields.addView(dialogCheckBox(getString(R.string.show_password)) { checked ->
        password.transformationMethod = if (checked) null else android.text.method.PasswordTransformationMethod.getInstance()
        password.setSelection(password.text.length)
    }.apply {
        setPadding(0, dp(4), 0, 0)
    })
    val error = label("", 14, WARNING)
    fields.addView(error)
    val dialog = themedAlertDialogBuilder().setTitle(getString(R.string.hotspot_mode_hostapd))
        .setView(ScrollView(themedDialogContext()).apply {
            isScrollbarFadingEnabled = false
            addView(fields)
        })
        .setPositiveButton(getString(R.string.save_details), null)
        .setNegativeButton(getString(R.string.cancel), null)
        .create()
    dialog.setOnShowListener {
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = ssid.text.toString().trim()
            val secret = password.text.toString()
            val problem = com.shilapi.xcertplay.orchestration.ManualHotspotValidation.error(name, secret)
                ?.let { getString(it.messageResource()) }
                ?: if (secret.isEmpty()) getString(R.string.wpa2_wpa3_password_must_be_8_63_characters) else null
            if (problem != null) {
                error.text = problem
            } else {
                AirPlayPersistence.saveHostapdSsid(this, name)
                AirPlayPersistence.saveHostapdPassphrase(this, secret)
                dialog.dismiss()
                done()
            }
        }
    }
    dialog.show()
}

internal fun DiPlayActivity.storedSsid() = AirPlayPersistence.loadManualHotspotSsid(this)
internal fun DiPlayActivity.storedInterface() = AirPlayPersistence.loadManualHotspotInterface(this)
internal fun DiPlayActivity.storedPassword() = AirPlayPersistence.loadManualHotspotPassphrase(this)
internal fun DiPlayActivity.hotspotError(ssid: String, password: String) =
    com.shilapi.xcertplay.orchestration.ManualHotspotValidation.error(ssid, password)?.let { getString(it.messageResource()) }

internal fun DiPlayActivity.saveHotspotCredentials(
    ssid: String,
    password: String,
    interfaceName: String = storedInterface(),
) {
    AirPlayPersistence.saveManualHotspotSsid(this, ssid)
    AirPlayPersistence.saveManualHotspotPassphrase(this, password)
    AirPlayPersistence.saveManualHotspotSecurity(this,
        com.shilapi.xcertplay.orchestration.ManualHotspotValidation.securityFor(password))
    AirPlayPersistence.saveManualHotspotBand(this, com.shilapi.xcertplay.orchestration.ManualHotspotBand.AUTO)
    AirPlayPersistence.saveManualHotspotChannel(this, 0)
    AirPlayPersistence.saveManualHotspotInterface(this, interfaceName)
}

/**
 * Places SSID and password side-by-side on wide landscape head-unit screens so both fields stay
 * simultaneously visible above the soft keyboard; stacks vertically on narrow portrait screens.
 */
private fun DiPlayActivity.addCredentialFieldsRow(
    parent: LinearLayout,
    ssid: EditText,
    password: EditText,
) {
    if (resources.configuration.screenWidthDp >= 560) {
        val row = LinearLayout(themedDialogContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ssid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            })
            addView(password, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    } else {
        parent.addView(ssid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })
        parent.addView(password, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}

internal fun DiPlayActivity.askHotspotCredentials(existingWifi: Boolean = false, done: (String, String, String) -> Unit) {
    val fields = column().apply { setPadding(dp(20), dp(8), dp(20), dp(8)) }
    fields.addView(label(getString(if (existingWifi) R.string.existing_wifi_instructions else R.string.copy_these_from_the_car_s_hotspot_settings_use_5_ghz_if_av), 14, MUTED).apply {
        setPadding(0, 0, 0, dp(8))
    })
    val ssid = dialogEditText {
        hint = getString(if (existingWifi) R.string.existing_wifi_ssid else R.string.hotspot_name)
        setText(if (existingWifi) AirPlayPersistence.loadExistingWifiSsid(this@askHotspotCredentials) else storedSsid())
        setSingleLine()
    }
    val password = dialogEditText {
        hint = getString(if (existingWifi) R.string.existing_wifi_password else R.string.hotspot_password)
        setText(if (existingWifi) AirPlayPersistence.loadExistingWifiPassphrase(this@askHotspotCredentials) else storedPassword())
        setSingleLine()
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
    // Optional hotspot interface override for VM / VLAN head units (DiPlay #573 / #1400).
    val hotspotInterface = if (existingWifi) null else dialogEditText {
        hint = getString(R.string.settings_hotspot_interface)
        setText(storedInterface())
        setSingleLine()
        inputType = android.text.InputType.TYPE_CLASS_TEXT
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }
    ssid.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_NEXT or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
    password.imeOptions = (if (hotspotInterface != null) android.view.inputmethod.EditorInfo.IME_ACTION_NEXT else android.view.inputmethod.EditorInfo.IME_ACTION_DONE) or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
    fun hideKeyboard() {
        val token = hotspotInterface?.windowToken ?: password.windowToken ?: ssid.windowToken
        (this.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(token, 0)
        ssid.clearFocus(); password.clearFocus(); hotspotInterface?.clearFocus()
    }
    ssid.setOnEditorActionListener { _, action, _ ->
        if (action == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT) { password.requestFocus(); true } else false
    }
    password.setOnEditorActionListener { _, action, _ ->
        if (hotspotInterface != null && action == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT) {
            hotspotInterface.requestFocus(); true
        } else if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
            hideKeyboard(); true
        } else false
    }
    hotspotInterface?.setOnEditorActionListener { _, action, _ ->
        if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { hideKeyboard(); true } else false
    }
    addCredentialFieldsRow(fields, ssid, password)
    if (hotspotInterface != null) {
        fields.addView(hotspotInterface, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        fields.addView(label(getString(R.string.settings_hotspot_interface_description), 13, MUTED).apply {
            setPadding(0, dp(4), 0, 0)
        })
    }
    fields.addView(dialogCheckBox(getString(R.string.show_password)) { checked ->
        password.transformationMethod = if (checked) null else android.text.method.PasswordTransformationMethod.getInstance()
        password.setSelection(password.text.length)
    }.apply {
        setPadding(0, dp(4), 0, 0)
    })
    val error = label("", 14, WARNING)
    // View.setAccessibilityLiveRegion is API 19+; on real API 17 (e.g. 4.2.2 head units)
    // the call below would throw NoSuchMethodError and crash the settings dialog.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
        error.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    fields.addView(error)
    val dialog = themedAlertDialogBuilder().setTitle(getString(if (existingWifi) R.string.existing_wifi_details else R.string.car_hotspot_details))
        .setView(ScrollView(themedDialogContext()).apply {
            isScrollbarFadingEnabled = false
            addView(fields)
        })
        .setPositiveButton(getString(R.string.save_details), null).setNegativeButton(getString(R.string.cancel)) { _, _ -> hideKeyboard() }
        .setNeutralButton(getString(R.string.hide_keyboard), null).create()
    dialog.setOnShowListener {
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener { hideKeyboard() }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = if (existingWifi) ssid.text.toString() else ssid.text.toString().trim()
            val secret = password.text.toString()
            val problem = hotspotError(name, secret)
            if (problem != null) error.text = problem
            else {
                val interfaceName = hotspotInterface?.text?.toString()?.trim().orEmpty()
                hideKeyboard(); dialog.dismiss(); done(name, secret, interfaceName)
            }
        }
    }
    dialog.show()
}

internal fun DiPlayActivity.applyWirelessLink(mode: WirelessHotspotMode) {
    startupHotspotCancelled = true
    AirPlayPersistence.saveWirelessHotspotMode(this, mode)
    render()
    toast(getString(R.string.saved_for_your_next_connection))
}
