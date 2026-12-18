// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import android.widget.*
import com.shilapi.xcertplay.bluetooth.BluetoothAddressResolver
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.mirroring.PhoneTypePreference
import com.shilapi.xcertplay.mirroring.PrimaryPlatform
import com.shilapi.xcertplay.onboarding.PlatformSwitcherDialog
import com.shilapi.xcertplay.settings.ConnectionSettingsSection

internal fun DiPlayActivity.addConnectionSections(content: LinearLayout) {
    filteredSection(content, SettingsSection.CONNECTION_SETUP,
        getString(R.string.connection_setup), R.drawable.ic_dp_connection) { card ->
        card.addView(label(getString(R.string.choose_how_to_connect_follow_the_setup_steps_and_save_your), 16, MUTED))
        card.addView(button(getString(R.string.open_connection_setup), false, ::openConnectionSetupFromSettings), matchButton(12, 60))
        // IKTCRS §3: restart onboarding guide
        card.addView(button(getString(R.string.settings_restart_onboarding), false) { showOnboardingDialog() }, matchButton(12, 60))
        val customMac = AirPlayPersistence.loadCustomBluetoothMac(this)
        val detectedMac = BluetoothAddressResolver.resolve(this)
        val displayValue = when {
            !customMac.isNullOrBlank() -> customMac
            !detectedMac.isNullOrBlank() -> getString(R.string.settings_car_bluetooth_mac_auto, detectedMac)
            else -> getString(R.string.settings_car_bluetooth_mac_not_detected)
        }
        card.addView(
            button("${getString(R.string.settings_car_bluetooth_mac_title)} · $displayValue", false) {
                promptCarBluetoothMac()
            },
            matchButton(12, 60),
        )
        card.addView(label(getString(R.string.settings_car_bluetooth_mac_subtitle), 14, MUTED).apply { setPadding(0, dp(4), 0, 0) })

        val currentPlatform = DiPlayPreferences.primaryPlatform(this) ?: PrimaryPlatform.IOS
        val platformLabel = getString(if (currentPlatform == PrimaryPlatform.IOS) R.string.onboarding_ios_title else R.string.onboarding_android_title)
        card.addView(
            button("${getString(R.string.settings_primary_platform_label)} · $platformLabel", false) {
                com.shilapi.xcertplay.onboarding.PlatformSwitcherDialog(this) {
                    markReconnectNeeded()
                    render()
                }.show()
            },
            matchButton(12, 60),
        )
        card.addView(label(getString(R.string.settings_primary_platform_desc), 14, MUTED).apply { setPadding(0, dp(4), 0, 0) })

        // Which phone this head unit serves. Auto keeps today's behaviour: an iPhone starts
        // CarPlay as soon as it is plugged in.
        val phoneTypes = PhoneTypePreference.entries
        choice(
            card,
            getString(R.string.settings_phone_type_title),
            ConnectionSettingsSection.phoneTypeOptions(this),
            phoneTypes.indexOf(DiPlayPreferences.phoneType(this)),
            reconnects = false,
        ) { DiPlayPreferences.savePhoneType(this, phoneTypes[it]) }
        card.addView(label(getString(R.string.settings_phone_type_hint), 14, MUTED).apply {
            setPadding(0, dp(4), 0, 0)
        })
        // The self-written AAP head unit, as opposed to the merged DiAuto receiver that starts by
        // itself. The phone keeps drawing its own car UI and this unit only renders what it is
        // sent, so touches and keys travel back over the same link. Useful when the phone runs a
        // sender this unit can reach over adb forward (AARE over TCP) instead of USB AOA.
        if (isRealSdkAtLeast(17)) {
            card.addView(button(getString(R.string.aa_desktop_open), true) {
                startActivity(AndroidAutoActivity.intentForListening(this@addConnectionSections))
            }, matchButton(12, 60))
            card.addView(label(getString(R.string.aap_receiver_hint), 14, MUTED).apply {
                setPadding(0, dp(4), 0, 0)
            })
        } else {
            card.addView(label(getString(R.string.aap_receiver_needs_api), 14, MUTED).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }
        card.addView(button(getString(R.string.carlife_desktop_open), true) {
            startActivity(com.shilapi.xcertplay.carlife.CarLifeActivity.intentForWireless(this@addConnectionSections))
        }, matchButton(12, 60))
        card.addView(label(getString(R.string.carlife_desktop_hint), 14, MUTED).apply {
            setPadding(0, dp(4), 0, 0)
        })
        card.addView(button(getString(R.string.settings_samsung_carlink_open), true) {
            startActivity(com.shilapi.xcertplay.carlife.CarLifeActivity.intentForSamsungWireless(this@addConnectionSections))
        }, matchButton(12, 60))
        card.addView(label(getString(R.string.settings_samsung_carlink_desc), 14, MUTED).apply {
            setPadding(0, dp(4), 0, 0)
        })
        card.addView(button(getString(R.string.settings_browser_cast_open), false) {
            startActivity(com.shilapi.xcertplay.browsercast.BrowserCastActivity.intent(this@addConnectionSections))
        }, matchButton(12, 60))
        card.addView(label(getString(R.string.settings_browser_cast_desc), 14, MUTED).apply {
            setPadding(0, dp(4), 0, 0)
        })
    }
    filteredSection(content, SettingsSection.USB_BLUETOOTH,
        getString(R.string.settings_usb_bluetooth_title), R.drawable.ic_dp_connection, ::usbBluetoothSettings)
}

internal fun DiPlayActivity.addAutomaticConnectionSections(content: LinearLayout) {
    filteredSection(content, SettingsSection.AUTOMATIC_CONNECTION,
        getString(R.string.automatic_connection), R.drawable.ic_dp_automation) { card ->
        toggle(card, getString(R.string.connect_when_diplay_opens), getString(R.string.default_connection_description), DiPlayPreferences.autoConnect(this)) { DiPlayPreferences.saveAutoConnect(this, it) }
        toggle(card, getString(R.string.settings_usb_device_auto_launch), getString(R.string.settings_usb_device_auto_launch_description), DiPlayPreferences.usbDeviceAutoLaunch(this)) { DiPlayPreferences.saveUsbDeviceAutoLaunch(this, it) }
        val connectionModes = DefaultConnectionMode.entries
        choice(card, getString(R.string.default_connection_mode), listOf(
            getString(R.string.default_connection_last_used),
            getString(R.string.default_connection_wireless),
            getString(R.string.default_connection_usb)
        ), connectionModes.indexOf(DiPlayPreferences.defaultConnectionMode(this)), reconnects = false) {
            DiPlayPreferences.saveDefaultConnectionMode(this, connectionModes[it])
        }
        adbToggle(card, R.string.open_after_the_car_starts,
            R.string.availability_depends_on_your_head_unit_s_startup_settings,
            read = { AirPlayPersistence.loadAutoStartOnBoot(this) },
            needsAdb = { CarHotspotSetup.bootLaunchNeedsAdb(this) },
            permissions = { listOf(CarHotspotSetup.Permission.BOOT_LAUNCH) }) {
            AirPlayPersistence.saveAutoStartOnBoot(this, it)
        }
        toggle(
            card,
            getString(R.string.settings_wifi_foreground_trigger_title),
            getString(R.string.settings_wifi_foreground_trigger_description),
            AirPlayPersistence.loadWifiForegroundTrigger(this),
        ) { AirPlayPersistence.saveWifiForegroundTrigger(this, it) }
        val autoConfirmActive = UsbPermissionSetup.Permission.ACCESSIBILITY.granted(this)
        toggle(
            card,
            getString(R.string.usb_auto_confirm_title),
            getString(R.string.usb_auto_confirm_subtitle),
            autoConfirmActive,
        ) { enabled ->
            if (enabled) permissions.promptEnableUsbAutoConfirm()
            else {
                if (!UsbAutoConfirmService.openSettings(this)) toast(getString(R.string.wheel_keys_no_settings))
                render()
            }
        }
        if (!autoConfirmActive) {
            card.addView(
                button(
                    getString(R.string.btn_auto_apply_permissions),
                    true,
                ) {
                    permissions.autoApplyPermissions()
                },
                matchButton(8, 54),
            )
        } else {
            card.addView(label(getString(R.string.usb_auto_confirm_active_hint), 14, READY).apply {
                setPadding(0, dp(4), 0, dp(8))
            })
        }
        card.addView(button("${getString(R.string.choose_iphone_prefix)}${DiPlayPreferences.phoneName(this)}", false) { choosePhone() }, matchButton(12, 60))
    }
    if (settingsCatalog.includes(SettingsSection.BYD_ADB)) bydAdbSettings(content)
}
